package com.shadiao.manager.decompiler

import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import java.io.File
import java.io.StringWriter

enum class DexHitType {
    CLASS_NAME, METHOD_NAME, STRING_CONST
}

data class DexSearchHit(
    val dexName: String,
    val classDescriptor: String,
    val classFullName: String,
    val detail: String,
    val hitType: DexHitType
)

data class BatchReplaceResult(
    val patchedDexFiles: Map<String, File>,
    val modifiedClassCount: Int,
    val occurrenceCount: Int
)

class DexGlobalSearcher(private val decompiler: DecompilerEngine = DecompilerEngine()) {

    companion object {
        private val dexCache = java.util.concurrent.ConcurrentHashMap<String, com.android.tools.smali.dexlib2.iface.DexFile>()
        private fun getCachedDex(apkFile: File, dexName: String): com.android.tools.smali.dexlib2.iface.DexFile {
            val key = "${apkFile.absolutePath}|${apkFile.lastModified()}|$dexName"
            dexCache[key]?.let { return it }
            val loaded = DexFileFactory.loadDexEntry(apkFile, dexName, true, Opcodes.getDefault()).dexFile
            if (dexCache.size > 24) dexCache.clear()
            dexCache[key] = loaded
            return loaded
        }
    }

    fun searchAcrossDex(
        apkFile: File,
        query: String,
        ignoreCase: Boolean = true,
        maxResults: Int = 200
    ): List<DexSearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val hits = java.util.Collections.synchronizedList(mutableListOf<DexSearchHit>())
        val dexFiles = decompiler.listDexFiles(apkFile)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4.coerceAtMost(dexFiles.size.coerceAtLeast(1)))
        val futures = dexFiles.map { dexName ->
            pool.submit {
                if (hits.size >= maxResults) return@submit
                val dex = getCachedDex(apkFile, dexName)

                for (cls in dex.classes) {
                    if (hits.size >= maxResults) return@submit
                val fullName = decompiler.descriptorToJavaName(cls.type)

                if (fullName.contains(trimmed, ignoreCase = ignoreCase)) {
                    hits.add(DexSearchHit(dexName, cls.type, fullName, "类名匹配", DexHitType.CLASS_NAME))
                }

                for (method in cls.methods) {
                    if (hits.size >= maxResults) break
                    if (method.name.contains(trimmed, ignoreCase = ignoreCase)) {
                        hits.add(DexSearchHit(dexName, cls.type, fullName, "方法: ${method.name}()", DexHitType.METHOD_NAME))
                    }
                    val impl = method.implementation ?: continue
                    for (inst in impl.instructions) {
                        if (hits.size >= maxResults) break
                        val ref = (inst as? ReferenceInstruction)?.reference
                        if (ref is StringReference && ref.string.contains(trimmed, ignoreCase = ignoreCase)) {
                            val preview = ref.string.replace('\n', ' ').take(80)
                            hits.add(DexSearchHit(dexName, cls.type, fullName, "${method.name}(): \"$preview\"", DexHitType.STRING_CONST))
                        }
                    }
                }
                }
            }
        }
        futures.forEach { runCatching { it.get() } }
        pool.shutdown()
        return hits.take(maxResults)
    }

    /**
     * Batch-replaces string literals across matching classes in each DEX and outputs patched DEX files.
     */
    fun batchReplaceStrings(
        apkFile: File,
        searchStr: String,
        replaceStr: String,
        workDir: File,
        ignoreCase: Boolean = false
    ): BatchReplaceResult {
        require(searchStr.isNotEmpty()) { "查找内容不能为空" }
        val dexFiles = decompiler.listDexFiles(apkFile)
        val patchedMap = mutableMapOf<String, File>()
        var totalClasses = 0
        var totalOccurrences = 0

        for (dexName in dexFiles) {
            val origDex = DexFileFactory.loadDexEntry(apkFile, dexName, true, Opcodes.getDefault()).dexFile
            val matchingClasses = mutableListOf<ClassDef>()

            for (cls in origDex.classes) {
                if (classContainsString(cls, searchStr, ignoreCase)) {
                    matchingClasses.add(cls)
                }
            }
            if (matchingClasses.isEmpty()) continue

            val smaliOptsBak = BaksmaliOptions()
            val smaliTempFiles = mutableListOf<File>()
            val patchDexFile = File(workDir, "batch_patch_${dexName}_${System.currentTimeMillis()}.dex")

            try {
                for ((idx, cls) in matchingClasses.withIndex()) {
                    val sw = StringWriter()
                    val writer = BaksmaliWriter(sw)
                    ClassDefinition(smaliOptsBak, cls).writeTo(writer)
                    writer.flush()
                    val origSmali = sw.toString()

                    val (updatedSmali, count) = replaceInsideSmaliStrings(origSmali, searchStr, replaceStr, ignoreCase)
                    if (count > 0) {
                        totalOccurrences += count
                        totalClasses++
                        val sf = File(workDir, "batch_${idx}_${System.currentTimeMillis()}.smali")
                        sf.writeText(updatedSmali, Charsets.UTF_8)
                        smaliTempFiles.add(sf)
                    }
                }

                if (smaliTempFiles.isEmpty()) continue

                val smaliOpts = SmaliOptions().apply {
                    apiLevel = origDex.opcodes.api
                    outputDexFile = patchDexFile.absolutePath
                }
                val assembled = Smali.assemble(smaliOpts, smaliTempFiles.map { it.absolutePath })
                if (!assembled || !patchDexFile.exists()) {
                    throw IllegalStateException("批量回编 $dexName 失败")
                }

                val patchDex = DexFileFactory.loadDexFile(patchDexFile, origDex.opcodes)
                val patchedByType = patchDex.classes.associateBy { it.type }

                val mergedDex = File(workDir, "merged_${dexName}_${System.currentTimeMillis()}.dex")
                val dexPool = DexPool(origDex.opcodes)
                for (cls in origDex.classes) {
                    dexPool.internClass(patchedByType[cls.type] ?: cls)
                }
                dexPool.writeTo(FileDataStore(mergedDex))
                patchedMap[dexName] = mergedDex
            } finally {
                smaliTempFiles.forEach { it.delete() }
                patchDexFile.delete()
            }
        }

        return BatchReplaceResult(
            patchedDexFiles = patchedMap,
            modifiedClassCount = totalClasses,
            occurrenceCount = totalOccurrences
        )
    }

    private fun classContainsString(cls: ClassDef, query: String, ignoreCase: Boolean): Boolean {
        for (method in cls.methods) {
            val impl = method.implementation ?: continue
            for (inst in impl.instructions) {
                val ref = (inst as? ReferenceInstruction)?.reference
                if (ref is StringReference && ref.string.contains(query, ignoreCase = ignoreCase)) {
                    return true
                }
            }
        }
        return false
    }

    private fun replaceInsideSmaliStrings(
        smali: String,
        searchStr: String,
        replaceStr: String,
        ignoreCase: Boolean
    ): Pair<String, Int> {
        var count = 0
        val stringLiteralRegex = Regex(""""([^"\\]|\\.)*"""")
        val updated = stringLiteralRegex.replace(smali) { match ->
            val raw = match.value
            val inner = raw.substring(1, raw.length - 1)
            if (inner.contains(searchStr, ignoreCase = ignoreCase)) {
                val escapedRepl = replaceStr.replace("\\", "\\\\").replace("\"", "\\\"")
                val newInner = if (ignoreCase) {
                    Regex(Regex.escape(searchStr), RegexOption.IGNORE_CASE).replace(inner, Regex.escapeReplacement(escapedRepl))
                } else {
                    inner.replace(searchStr, escapedRepl)
                }
                count++
                "\"$newInner\""
            } else {
                raw
            }
        }
        return updated to count
    }
}
