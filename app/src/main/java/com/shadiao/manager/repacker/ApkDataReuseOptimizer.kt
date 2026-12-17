package com.shadiao.manager.repacker

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * APK Data Reuse & Alignment Optimizer:
 * - Audits duplicate payload entries (same size + SHA-256) and nested APKs.
 * - Rebuilds the APK with optimal STORED alignment (4096B for .so, 4B for resources.arsc & nested .apk)
 *   and re-signs via apksig v1/v2/v3.
 */
class ApkDataReuseOptimizer {

    data class OptimizationReport(
        val outputApk: File,
        val totalEntries: Int,
        val duplicateGroups: Int,
        val duplicateWastedBytes: Long,
        val nestedApkCount: Int,
        val storedAlignedEntries: Int,
        val originalBytes: Long,
        val optimizedBytes: Long,
        val verifiedSchemes: List<String>
    )

    fun optimize(
        sourceApk: File,
        outputApk: File,
        repacker: ApkRepacker,
        keystoreStream: InputStream
    ): OptimizationReport {
        require(sourceApk.isFile) { "源 APK 不存在：${sourceApk.absolutePath}" }

        var totalEntries = 0
        var nestedApkCount = 0
        var storedAlignedEntries = 0
        val hashGroups = HashMap<String, MutableList<Pair<String, Long>>>()

        ZipFile(sourceApk).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                totalEntries++
                val name = entry.name
                if (name.endsWith(".apk", ignoreCase = true)) {
                    nestedApkCount++
                }
                if (name == "resources.arsc" || name.endsWith(".so", true) ||
                    name.endsWith(".apk", true) || entry.method == ZipEntry.STORED
                ) {
                    storedAlignedEntries++
                }
                if (entry.size > 0L && !name.startsWith("META-INF/", ignoreCase = true)) {
                    val digest = sha256(zip.getInputStream(entry))
                    val key = "${entry.size}:$digest"
                    hashGroups.getOrPut(key) { mutableListOf() }.add(name to entry.size)
                }
            }
        }

        val dupGroups = hashGroups.values.filter { it.size > 1 }
        val wastedBytes = dupGroups.sumOf { group ->
            val singleSize = group.first().second
            singleSize * (group.size - 1)
        }

        val signResult = repacker.repackAndSign(
            sourceApk = sourceApk,
            outputApk = outputApk,
            replacements = emptyMap(),
            keystoreStream = keystoreStream
        )

        return OptimizationReport(
            outputApk = signResult.outputApk,
            totalEntries = totalEntries,
            duplicateGroups = dupGroups.size,
            duplicateWastedBytes = wastedBytes,
            nestedApkCount = nestedApkCount,
            storedAlignedEntries = storedAlignedEntries,
            originalBytes = sourceApk.length(),
            optimizedBytes = signResult.outputApk.length(),
            verifiedSchemes = signResult.verifiedSchemes
        )
    }

    private fun sha256(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        input.use { stream ->
            val buf = ByteArray(8192)
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
