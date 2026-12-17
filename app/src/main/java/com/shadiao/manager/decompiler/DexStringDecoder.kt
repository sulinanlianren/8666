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
import java.net.URLDecoder
import java.util.Base64

/** Heuristic decoder for common literal encodings; supports both reporting and optional DEX write-back. */
class DexStringDecoder(private val decompiler: DecompilerEngine = DecompilerEngine()) {
    data class DecodedString(val dexName: String, val className: String, val methodName: String, val original: String, val decoded: String, val codec: String)
    data class ApplyResult(val patchedDexFiles: Map<String, File>, val modifiedClasses: Int, val replacedStrings: Int)

    fun scan(apk: File, maxResults: Int = 1000): List<DecodedString> {
        val result = linkedMapOf<String, DecodedString>()
        for (dexName in decompiler.listDexFiles(apk)) {
            val dex = DexFileFactory.loadDexEntry(apk, dexName, true, Opcodes.getDefault()).dexFile
            for (cls in dex.classes) {
                for (method in cls.methods) {
                    val impl = method.implementation ?: continue
                    for (instruction in impl.instructions) {
                        val reference = (instruction as? ReferenceInstruction)?.reference as? StringReference ?: continue
                        val original = reference.string
                        val decoded = decodeCandidate(original) ?: continue
                        val key = "$dexName|${cls.type}|${method.name}|$original"
                        result.putIfAbsent(key, DecodedString(dexName, decompiler.descriptorToJavaName(cls.type), method.name, original, decoded.first, decoded.second))
                        if (result.size >= maxResults) return result.values.toList()
                    }
                }
            }
        }
        return result.values.toList()
    }

    fun writeReport(apk: File, output: File): Int {
        val rows = scan(apk)
        output.parentFile?.mkdirs()
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.appendLine("DEX 字符串编码候选报告")
            writer.appendLine("仅识别常见编码形式，不代表一定是运行时解密字符串。")
            writer.appendLine()
            rows.forEach {
                writer.appendLine("[${it.codec}] ${it.dexName} | ${it.className}.${it.methodName}")
                writer.appendLine("原文: ${it.original}")
                writer.appendLine("候选: ${it.decoded}")
                writer.appendLine()
            }
        }
        return rows.size
    }

    fun applyDecodedStrings(apk: File, workDir: File, maxPerDex: Int = 200): ApplyResult {
        workDir.mkdirs()
        val patchedMap = linkedMapOf<String, File>()
        var totalClasses = 0
        var totalReplaced = 0

        for (dexName in decompiler.listDexFiles(apk)) {
            val origDex = DexFileFactory.loadDexEntry(apk, dexName, true, Opcodes.getDefault()).dexFile
            val classReplacements = linkedMapOf<ClassDef, Map<String, String>>()

            for (cls in origDex.classes) {
                if (classReplacements.size >= maxPerDex) break
                val map = linkedMapOf<String, String>()
                for (method in cls.methods) {
                    val impl = method.implementation ?: continue
                    for (inst in impl.instructions) {
                        val ref = (inst as? ReferenceInstruction)?.reference as? StringReference ?: continue
                        val original = ref.string
                        val decoded = decodeCandidate(original)?.first ?: continue
                        map[original] = decoded
                    }
                }
                if (map.isNotEmpty()) {
                    classReplacements[cls] = map
                }
            }

            if (classReplacements.isEmpty()) continue

            val bakOpts = BaksmaliOptions()
            val smaliFiles = mutableListOf<File>()
            val patchDexFile = File(workDir, "str_patch_${dexName}_${System.currentTimeMillis()}.dex")
            val mergedDexFile = File(workDir, "str_merged_${dexName}_${System.currentTimeMillis()}.dex")

            try {
                var idx = 0
                for ((cls, replMap) in classReplacements) {
                    val sw = StringWriter()
                    val writer = BaksmaliWriter(sw)
                    ClassDefinition(bakOpts, cls).writeTo(writer)
                    writer.flush()
                    var smali = sw.toString()
                    var changedInClass = 0
                    for ((origStr, decodedStr) in replMap) {
                        val origLit = "\"${escapeSmali(origStr)}\""
                        val replLit = "\"${escapeSmali(decodedStr)}\""
                        if (smali.contains(origLit)) {
                            smali = smali.replace(origLit, replLit)
                            changedInClass++
                        }
                    }
                    if (changedInClass > 0) {
                        val sf = File(workDir, "str_${idx++}_${System.currentTimeMillis()}.smali")
                        sf.writeText(smali, Charsets.UTF_8)
                        smaliFiles.add(sf)
                        totalClasses++
                        totalReplaced += changedInClass
                    }
                }

                if (smaliFiles.isEmpty()) continue

                val smaliOpts = SmaliOptions().apply {
                    apiLevel = origDex.opcodes.api
                    outputDexFile = patchDexFile.absolutePath
                }
                if (!Smali.assemble(smaliOpts, smaliFiles.map { it.absolutePath }) || !patchDexFile.exists()) {
                    throw IllegalStateException("回编 $dexName 解密字符串失败")
                }

                val patchDex = DexFileFactory.loadDexFile(patchDexFile, origDex.opcodes)
                val byType = patchDex.classes.associateBy { it.type }
                val dexPool = DexPool(origDex.opcodes)
                for (cls in origDex.classes) {
                    dexPool.internClass(byType[cls.type] ?: cls)
                }
                dexPool.writeTo(FileDataStore(mergedDexFile))
                patchedMap[dexName] = mergedDexFile
            } finally {
                smaliFiles.forEach { it.delete() }
                patchDexFile.delete()
            }
        }

        return ApplyResult(patchedMap, totalClasses, totalReplaced)
    }

    private fun escapeSmali(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun decodeCandidate(value: String): Pair<String, String>? {
        if (value.length >= 8 && value.matches(Regex("[A-Za-z0-9+/]{8,}={0,2}"))) {
            runCatching { String(Base64.getDecoder().decode(value), Charsets.UTF_8) }.getOrNull()?.let {
                if (isReadable(it) && it != value) return it to "Base64"
            }
        }
        val hex = value.removePrefix("0x")
        if (hex.length >= 8 && hex.length % 2 == 0 && hex.matches(Regex("[0-9a-fA-F]+"))) {
            runCatching { hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray().toString(Charsets.UTF_8) }.getOrNull()?.let {
                if (isReadable(it) && it != value) return it to "Hex UTF-8"
            }
        }
        if (value.contains('%')) {
            runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull()?.let {
                if (it != value && isReadable(it)) return it to "URL 编码"
            }
        }
        if (value.contains("\\u")) {
            val decoded = Regex("\\\\u([0-9a-fA-F]{4})").replace(value) { it.groupValues[1].toInt(16).toChar().toString() }
            if (decoded != value && isReadable(decoded)) return decoded to "Unicode 转义"
        }
        return null
    }

    private fun isReadable(s: String): Boolean = s.isNotEmpty() && s.none { it == '\uFFFD' || (it.code < 0x20 && it !in "\n\r\t") }
}
