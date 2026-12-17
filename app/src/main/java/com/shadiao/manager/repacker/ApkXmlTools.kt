package com.shadiao.manager.repacker

import com.shadiao.manager.decompiler.XmlResourceDecoder
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

/** Export/decode XML entries and safely replace text XML entries inside APKs. */
class ApkXmlTools {
    data class ExportResult(val outputDir: File, val exported: Int, val skipped: Int)
    data class ReplaceResult(val outputApk: File, val changedFiles: Int, val replacements: Int, val skippedBinary: Int)

    fun exportDecodedXml(apk: File, outputDir: File): ExportResult {
        require(apk.isFile) { "APK 文件不存在" }
        outputDir.mkdirs()
        val decoder = XmlResourceDecoder()
        val canonicalRoot = outputDir.canonicalFile
        var exported = 0
        var skipped = 0
        ZipFile(apk).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory || !entry.name.endsWith(".xml", true)) continue
                try {
                    val decoded = decoder.decodeXml(apk, entry.name)
                    val out = File(canonicalRoot, entry.name.replace('/', File.separatorChar)).canonicalFile
                    val rootPrefix = canonicalRoot.path + File.separator
                    if (!out.path.startsWith(rootPrefix)) {
                        skipped++
                        continue
                    }
                    out.parentFile?.mkdirs()
                    out.writeText(decoded, Charsets.UTF_8)
                    exported++
                } catch (_: Exception) {
                    skipped++
                }
            }
        }
        return ExportResult(outputDir, exported, skipped)
    }

    /** Only edits XML entries that are already UTF-8/plain XML; binary AXML is never corrupted. */
    fun replacePlainXml(
        apk: File,
        outputApk: File,
        search: String,
        replacement: String,
        workDir: File,
        repacker: ApkRepacker,
        keystore: java.io.InputStream
    ): ReplaceResult {
        require(search.isNotEmpty()) { "查找内容不能为空" }
        workDir.mkdirs()
        val replacements = linkedMapOf<String, File>()
        var changedFiles = 0
        var replacementCount = 0
        var skippedBinary = 0
        try {
            ZipFile(apk).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.endsWith(".xml", true)) continue
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    val text = try {
                        Charsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes)).toString()
                    } catch (_: Exception) {
                        skippedBinary++
                        continue
                    }
                    if (!text.removePrefix("\uFEFF").trimStart().startsWith("<")) {
                        skippedBinary++
                        continue
                    }
                    val count = Regex(Regex.escape(search)).findAll(text).count()
                    if (count == 0) continue
                    val out = File(workDir, "xml_${replacements.size}.xml")
                    out.writeText(text.replace(search, replacement), Charsets.UTF_8)
                    replacements[entry.name] = out
                    changedFiles++
                    replacementCount += count
                }
            }
            require(replacementCount > 0) {
                "没有找到可直接编辑的明文 XML。已跳过 $skippedBinary 个二进制 Android XML；请先使用 XML 翻译/导出模式处理。"
            }
            repacker.repackAndSign(apk, outputApk, replacements, keystore)
            return ReplaceResult(outputApk, changedFiles, replacementCount, skippedBinary)
        } finally {
            replacements.values.forEach { it.delete() }
        }
    }
}
