package com.shadiao.manager.repacker

import com.android.tools.smali.baksmali.Adaptors.ClassDefinition
import com.android.tools.smali.baksmali.BaksmaliOptions
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.writer.io.FileDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import com.android.tools.smali.smali.Smali
import com.android.tools.smali.smali.SmaliOptions
import com.shadiao.manager.decompiler.DecompilerEngine
import java.io.File
import java.io.StringWriter

/**
 * Safely injects `android.util.Log.d("ShadiaoLog", "<Class>.<method>()")` at the entry
 * of eligible methods in a target DEX class, then recompiles and merges the DEX.
 */
class DexLogInjector(private val decompiler: DecompilerEngine = DecompilerEngine()) {

    data class InjectionResult(
        val patchedDexFiles: Map<String, File>,
        val injectedMethodCount: Int,
        val targetClassName: String
    )

    fun injectIntoClass(
        apkFile: File,
        dexEntryName: String,
        classDescriptor: String,
        tag: String = "ShadiaoLog",
        workDir: File
    ): InjectionResult {
        require(apkFile.isFile) { "APK 文件不存在" }
        workDir.mkdirs()

        val origDex = DexFileFactory.loadDexEntry(apkFile, dexEntryName, true, Opcodes.getDefault()).dexFile
        val targetClass = origDex.classes.firstOrNull { it.type == classDescriptor }
            ?: throw IllegalArgumentException("在 $dexEntryName 中找不到类：$classDescriptor")

        val sw = StringWriter()
        val writer = BaksmaliWriter(sw)
        ClassDefinition(BaksmaliOptions().apply { localsDirective = true }, targetClass).writeTo(writer)
        writer.flush()
        val origSmali = sw.toString()

        val simpleClassName = decompiler.descriptorToJavaName(classDescriptor).substringAfterLast('.')
        val (patchedSmali, count) = injectIntoSmaliText(origSmali, simpleClassName, tag)
        require(count > 0) { "该类中没有可安全插桩的非抽象/非构造普通方法" }

        val smaliFile = File(workDir, "log_inject_${System.currentTimeMillis()}.smali")
        val patchDexFile = File(workDir, "log_inject_${System.currentTimeMillis()}.dex")
        val mergedDexFile = File(workDir, "log_merged_${System.currentTimeMillis()}.dex")

        try {
            smaliFile.writeText(patchedSmali, Charsets.UTF_8)
            val smaliOpts = SmaliOptions().apply {
                apiLevel = origDex.opcodes.api
                outputDexFile = patchDexFile.absolutePath
            }
            val ok = Smali.assemble(smaliOpts, smaliFile.absolutePath)
            if (!ok || !patchDexFile.exists()) {
                throw IllegalStateException("插桩后 Smali 编译失败")
            }

            val patchDex = DexFileFactory.loadDexFile(patchDexFile, origDex.opcodes)
            val newClassDef = patchDex.classes.firstOrNull { it.type == classDescriptor }
                ?: patchDex.classes.firstOrNull()
                ?: throw IllegalStateException("未在编译产物中找到类定义")

            val dexPool = DexPool(origDex.opcodes)
            for (cls in origDex.classes) {
                dexPool.internClass(if (cls.type == classDescriptor) newClassDef else cls)
            }
            dexPool.writeTo(FileDataStore(mergedDexFile))

            return InjectionResult(
                patchedDexFiles = mapOf(dexEntryName to mergedDexFile),
                injectedMethodCount = count,
                targetClassName = decompiler.descriptorToJavaName(classDescriptor)
            )
        } finally {
            smaliFile.delete()
            patchDexFile.delete()
        }
    }

    internal fun injectIntoSmaliText(
        smali: String,
        simpleClassName: String,
        tag: String
    ): Pair<String, Int> {
        val lines = smali.lines()
        val out = ArrayList<String>(lines.size + 64)
        var injectedCount = 0
        var i = 0
        val safeTag = escapeSmaliString(tag.ifBlank { "ShadiaoLog" })

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (!trimmed.startsWith(".method ")) {
                out.add(line)
                i++
                continue
            }

            // Collect full method block
            val methodLines = ArrayList<String>()
            while (i < lines.size) {
                methodLines.add(lines[i])
                if (lines[i].trim() == ".end method") {
                    i++
                    break
                }
                i++
            }

            val header = methodLines.first().trim()
            val isEligible = !header.contains(" abstract ") &&
                !header.contains(" native ") &&
                !header.contains(" <init>(") &&
                !header.contains(" <clinit>(")

            if (!isEligible) {
                out.addAll(methodLines)
                continue
            }

            val methodName = header.substringAfterLast(' ').substringBefore('(')
            val safeMsg = escapeSmaliString("$simpleClassName.$methodName()")

            var localsIdx = -1
            var hasRegistersDirective = false
            for (idx in 1 until methodLines.size - 1) {
                val t = methodLines[idx].trim()
                if (t.startsWith(".locals ")) {
                    localsIdx = idx
                    break
                }
                if (t.startsWith(".registers ")) {
                    hasRegistersDirective = true
                    break
                }
            }

            if (hasRegistersDirective || localsIdx < 0) {
                out.addAll(methodLines)
                continue
            }

            val origLocals = methodLines[localsIdx].trim().removePrefix(".locals ").trim().toIntOrNull() ?: 0
            if (origLocals < 2) {
                methodLines[localsIdx] = "    .locals 2"
            }

            // Find first executable body line after metadata (.locals, .param, .annotation, .prologue)
            var insertAt = localsIdx + 1
            var annotationDepth = 0
            var paramDepth = 0
            while (insertAt < methodLines.size - 1) {
                val t = methodLines[insertAt].trim()
                when {
                    t.startsWith(".annotation ") -> {
                        annotationDepth++
                        insertAt++
                    }
                    t == ".end annotation" -> {
                        if (annotationDepth > 0) annotationDepth--
                        insertAt++
                    }
                    t.startsWith(".param ") -> {
                        paramDepth++
                        insertAt++
                    }
                    t == ".end param" -> {
                        if (paramDepth > 0) paramDepth--
                        insertAt++
                    }
                    annotationDepth > 0 || paramDepth > 0 -> insertAt++
                    t.isEmpty() || t.startsWith("#") || t == ".prologue" || t.startsWith(".line ") -> insertAt++
                    else -> break
                }
            }

            val snippet = listOf(
                "    const-string v0, \"$safeTag\"",
                "    const-string v1, \"$safeMsg\"",
                "    invoke-static {v0, v1}, Landroid/util/Log;->d(Ljava/lang/String;Ljava/lang/String;)I"
            )
            methodLines.addAll(insertAt, snippet)
            injectedCount++
            out.addAll(methodLines)
        }

        return out.joinToString("\n") to injectedCount
    }

    private fun escapeSmaliString(value: String): String {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
    }
}
