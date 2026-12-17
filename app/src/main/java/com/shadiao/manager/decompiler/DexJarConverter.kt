package com.shadiao.manager.decompiler

import com.android.dx.command.dexer.Main as DxMain
import com.googlecode.d2j.dex.Dex2jar
import com.googlecode.d2j.dex.DexExceptionHandler
import org.objectweb.asm.MethodVisitor
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * DEX <-> JAR 双向转换引擎 (#5)
 * - DEX -> JAR: 基于 dex-translator (Dex2jar)，先输出到临时目录再用 ZipOutputStream 打包，避免 Android 缺少 zipfs 报错
 * - JAR / .class -> DEX: 基于 dalvik-dx
 */
object DexJarConverter {

    data class ConvertResult(
        val outputFile: File,
        val warningCount: Int,
        val entryCount: Int
    )

    fun dexToJar(dexFile: File, outJar: File): ConvertResult {
        require(dexFile.isFile) { "DEX 文件不存在: ${dexFile.absolutePath}" }
        outJar.parentFile?.mkdirs()
        if (outJar.exists()) outJar.delete()

        var warnings = 0
        val errHandler = object : DexExceptionHandler {
            override fun handleFileException(e: Exception?) {
                warnings++
            }

            override fun handleMethodTranslateException(
                method: com.googlecode.d2j.Method?,
                irMethod: com.googlecode.d2j.node.DexMethodNode?,
                mv: MethodVisitor?,
                e: Exception?
            ) {
                warnings++
            }
        }

        val tempClassDir = File(
            outJar.parentFile ?: dexFile.parentFile ?: File("."),
            ".d2j_tmp_${System.currentTimeMillis()}"
        ).apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        var classCount = 0
        try {
            Dex2jar.from(dexFile)
                .withExceptionHandler(errHandler)
                .topoLogicalSort(true)
                .skipDebug(false)
                .to(tempClassDir.toPath())

            ZipOutputStream(BufferedOutputStream(FileOutputStream(outJar))).use { zos ->
                tempClassDir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val relPath = f.relativeTo(tempClassDir).path.replace(File.separatorChar, '/')
                    if (relPath.endsWith(".class")) classCount++
                    zos.putNextEntry(ZipEntry(relPath))
                    f.inputStream().use { inp -> inp.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        } finally {
            tempClassDir.deleteRecursively()
        }

        return ConvertResult(outputFile = outJar, warningCount = warnings, entryCount = classCount)
    }

    fun apkDexToJar(apkFile: File, dexEntryName: String, outJar: File, workDir: File): ConvertResult {
        if (dexEntryName.isBlank() || apkFile.extension.equals("dex", ignoreCase = true)) {
            return dexToJar(apkFile, outJar)
        }
        workDir.mkdirs()
        val tempDex = File(workDir, "tmp_${System.currentTimeMillis()}_${File(dexEntryName).name}")
        return try {
            ZipFile(apkFile).use { zip ->
                val entry = zip.getEntry(dexEntryName)
                    ?: throw IllegalArgumentException("APK 中找不到 $dexEntryName")
                zip.getInputStream(entry).use { inp ->
                    tempDex.outputStream().use { out -> inp.copyTo(out) }
                }
            }
            dexToJar(tempDex, outJar)
        } finally {
            tempDex.delete()
        }
    }

    fun jarOrClassToDex(inputFile: File, outDex: File, minSdk: Int = 26): ConvertResult {
        require(inputFile.exists()) { "输入文件不存在: ${inputFile.absolutePath}" }
        outDex.parentFile?.mkdirs()
        if (outDex.exists()) outDex.delete()

        DxMain.clearInternTables()
        val args = DxMain.Arguments().apply {
            outName = outDex.absolutePath
            fileNames = arrayOf(inputFile.absolutePath)
            minSdkVersion = minSdk
            multiDex = false
            strictNameCheck = false
            verbose = false
        }
        val exitCode = DxMain.run(args)
        if (exitCode != 0 || !outDex.isFile || outDex.length() == 0L) {
            throw IllegalStateException("JAR/Class 转 DEX 失败 (dx exitCode=$exitCode)")
        }

        val dexClasses = com.android.tools.smali.dexlib2.DexFileFactory.loadDexFile(
            outDex,
            com.android.tools.smali.dexlib2.Opcodes.getDefault()
        ).classes.size
        return ConvertResult(outputFile = outDex, warningCount = 0, entryCount = dexClasses)
    }
}
