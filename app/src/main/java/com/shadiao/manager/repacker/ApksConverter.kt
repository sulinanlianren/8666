package com.shadiao.manager.repacker

import android.content.Context
import com.reandroid.apk.ApkModule
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * 将 .apks / .xapk / .apkm 拆分包合并转换为单个可安装 .apk。
 */
object ApksConverter {

    data class ConvertResult(
        val outputApk: File,
        val mergedSplitCount: Int,
        val totalEntries: Int
    )

    fun convertToSingleApk(
        context: Context,
        bundleFile: File,
        outputApk: File,
        workDir: File
    ): ConvertResult {
        require(bundleFile.isFile) { "文件不存在: ${bundleFile.absolutePath}" }
        if (workDir.exists()) workDir.deleteRecursively()
        workDir.mkdirs()

        val splitApks = mutableListOf<File>()
        ZipFile(bundleFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (!e.isDirectory && e.name.endsWith(".apk", ignoreCase = true)) {
                    val out = File(workDir, e.name.substringAfterLast('/'))
                    zip.getInputStream(e).use { input ->
                        out.outputStream().use { output -> input.copyTo(output) }
                    }
                    splitApks.add(out)
                }
            }
        }
        require(splitApks.isNotEmpty()) { "压缩包内未找到任何 .apk 分包文件" }

        val baseApk = splitApks.firstOrNull {
            it.name.equals("base.apk", ignoreCase = true)
        } ?: splitApks.maxByOrNull { it.length() }!!

        val otherSplits = splitApks.filter { it != baseApk }
        val mergedUnsigned = File(workDir, "merged_unsigned.apk")
        val seenEntries = HashSet<String>()
        var totalEntries = 0

        ZipOutputStream(mergedUnsigned.outputStream().buffered()).use { zos ->
            fun copyZipEntries(src: File, onlyNonDexOrRes: Boolean) {
                ZipFile(src).use { zf ->
                    val en = zf.entries()
                    while (en.hasMoreElements()) {
                        val entry = en.nextElement()
                        val name = entry.name
                        if (entry.isDirectory) continue
                        if (name.startsWith("META-INF/") &&
                            (name.endsWith(".SF", true) || name.endsWith(".RSA", true) ||
                                name.endsWith(".DSA", true) || name.endsWith(".EC", true) ||
                                name.equals("META-INF/MANIFEST.MF", true))
                        ) {
                            continue
                        }
                        if (onlyNonDexOrRes && (name == "AndroidManifest.xml" || name == "resources.arsc")) {
                            continue
                        }
                        if (!seenEntries.add(name)) continue
                        val outEntry = ZipEntry(name)
                        zos.putNextEntry(outEntry)
                        zf.getInputStream(entry).use { it.copyTo(zos) }
                        zos.closeEntry()
                        totalEntries++
                    }
                }
            }
            copyZipEntries(baseApk, onlyNonDexOrRes = false)
            otherSplits.forEach { split -> copyZipEntries(split, onlyNonDexOrRes = true) }
        }

        // Remove split-required attributes from AndroidManifest.xml if present
        val cleanedUnsigned = File(workDir, "cleaned_unsigned.apk")
        runCatching {
            val module = ApkModule.loadApkFile(mergedUnsigned)
            try {
                val manifest = module.getAndroidManifest()
                if (manifest != null) {
                    val nodes = manifest.recursiveElements()
                    while (nodes.hasNext()) {
                        val el = nodes.next()
                        if (el.name == "manifest" || el.name == "application") {
                            val toRemove = mutableListOf<com.reandroid.arsc.chunk.xml.ResXmlAttribute>()
                            val attrs = el.attributes
                            while (attrs.hasNext()) {
                                val a = attrs.next()
                                val n = a.name.substringAfter(':')
                                if (n in setOf("isSplitRequired", "requiredSplitTypes", "splitTypes")) {
                                    toRemove.add(a)
                                }
                            }
                            toRemove.forEach { el.removeAttribute(it) }
                        }
                    }
                }
                module.writeApk(cleanedUnsigned)
            } finally {
                module.close()
            }
        }.onFailure {
            mergedUnsigned.copyTo(cleanedUnsigned, overwrite = true)
        }

        val finalUnsigned = if (cleanedUnsigned.isFile && cleanedUnsigned.length() > 0) cleanedUnsigned else mergedUnsigned
        val repacker = ApkRepacker()
        outputApk.parentFile?.mkdirs()
        repacker.openBundledKeystore(context).use { ks ->
            repacker.repackAndSign(finalUnsigned, outputApk, emptyMap(), ks)
        }
        workDir.deleteRecursively()

        return ConvertResult(
            outputApk = outputApk,
            mergedSplitCount = otherSplits.size,
            totalEntries = totalEntries
        )
    }
}
