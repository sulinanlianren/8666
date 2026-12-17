package com.shadiao.manager.tools

import java.io.File

/**
 * 类 Binwalk 内嵌文件魔数扫描与提取器：
 * 扫描任意文件中内嵌的 ZIP/APK、PNG、JPEG、ELF、DEX、PDF、GZIP、7z 偏移并支持提取。
 */
object EmbeddedFileScanner {

    data class SignatureDef(
        val label: String,
        val ext: String,
        val magic: ByteArray
    )

    data class EmbeddedHit(
        val offset: Long,
        val label: String,
        val ext: String
    )

    private val SIGNATURES = listOf(
        SignatureDef("ZIP / APK 压缩包", "zip", byteArrayOf(0x50, 0x4B, 0x03, 0x04)),
        SignatureDef("PNG 图片", "png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)),
        SignatureDef("JPEG 图片", "jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())),
        SignatureDef("ELF 二进制 (.so)", "so", byteArrayOf(0x7F, 0x45, 0x4C, 0x46)),
        SignatureDef("Android DEX 字节码", "dex", byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33)),
        SignatureDef("PDF 文档", "pdf", byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D)),
        SignatureDef("GZIP 压缩流", "gz", byteArrayOf(0x1F, 0x8B.toByte(), 0x08)),
        SignatureDef("7-Zip 压缩包", "7z", byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C))
    )

    fun scan(file: File, maxHits: Int = 200): List<EmbeddedHit> {
        require(file.isFile) { "文件不存在" }
        val bytes = file.readBytes()
        val hits = mutableListOf<EmbeddedHit>()
        var i = 0
        while (i < bytes.size && hits.size < maxHits) {
            var matched = false
            for (sig in SIGNATURES) {
                if (i + sig.magic.size <= bytes.size && matchesAt(bytes, i, sig.magic)) {
                    hits.add(EmbeddedHit(offset = i.toLong(), label = sig.label, ext = sig.ext))
                    matched = true
                    i += sig.magic.size
                    break
                }
            }
            if (!matched) i++
        }
        return hits
    }

    fun extractSlice(source: File, offset: Long, outFile: File, maxBytes: Long = Long.MAX_VALUE): File {
        require(source.isFile && offset in 0 until source.length()) { "无效的提取偏移" }
        outFile.parentFile?.mkdirs()
        source.inputStream().use { inp ->
            inp.skip(offset)
            outFile.outputStream().use { out ->
                val buf = ByteArray(32768)
                var remaining = maxBytes
                while (remaining > 0) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = inp.read(buf, 0, toRead)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    remaining -= n
                }
            }
        }
        return outFile
    }

    private fun matchesAt(data: ByteArray, offset: Int, magic: ByteArray): Boolean {
        for (j in magic.indices) {
            if (data[offset + j] != magic[j]) return false
        }
        return true
    }
}
