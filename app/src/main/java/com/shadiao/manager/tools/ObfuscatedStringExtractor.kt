package com.shadiao.manager.tools

import java.io.File
import java.util.Base64

/**
 * 混淆/隐藏字符串智能提取器（对标 Mandiant FLOSS）：
 * 1) 提取 ASCII 与 UTF-16LE（Windows 宽字符）可读字符串
 * 2) 自动识别并离线解码文本中隐藏的 Base64 片段
 * 3) 自动分类高亮 URL 网址、IP 地址与可疑路径
 */
object ObfuscatedStringExtractor {

    data class ExtractionReport(
        val asciiCount: Int,
        val utf16Count: Int,
        val urls: List<String>,
        val ips: List<String>,
        val decodedBase64: List<Pair<String, String>>,
        val interestingStrings: List<String>
    ) {
        fun formatReport(): String = buildString {
            appendLine("提取统计：ASCII $asciiCount 条 · UTF-16LE 宽字符 $utf16Count 条")
            appendLine("URL 网址：${urls.size} 条 · IP 地址：${ips.size} 条 · Base64 还原：${decodedBase64.size} 条")
            appendLine()
            if (decodedBase64.isNotEmpty()) {
                appendLine("=== Base64 自动还原 ===")
                decodedBase64.take(40).forEach { (raw, dec) ->
                    appendLine("  • $raw")
                    appendLine("    => $dec")
                }
                appendLine()
            }
            if (urls.isNotEmpty()) {
                appendLine("=== 发现 URL 网址 ===")
                urls.take(50).forEach { appendLine("  • $it") }
                appendLine()
            }
            if (ips.isNotEmpty()) {
                appendLine("=== 发现 IP 地址 ===")
                ips.take(30).forEach { appendLine("  • $it") }
                appendLine()
            }
            if (interestingStrings.isNotEmpty()) {
                appendLine("=== 高价值可读字符串 (前 80 条) ===")
                interestingStrings.take(80).forEach { appendLine("  • $it") }
            }
        }.trimEnd()
    }

    private val urlRegex = Regex("""https?://[^\s"'<>\\`]{4,200}""", RegexOption.IGNORE_CASE)
    private val ipRegex = Regex("""\b(?:(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\.){3}(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\b""")
    private val base64Regex = Regex("""[A-Za-z0-9+/]{16,}={0,2}""")

    fun extract(file: File, minLen: Int = 5): ExtractionReport {
        require(file.isFile) { "文件不存在" }
        val maxRead = minOf(file.length(), 4 * 1024 * 1024L).toInt()
        val bytes = ByteArray(maxRead)
        file.inputStream().use { it.read(bytes) }
        return extractFromBytes(bytes, minLen)
    }

    fun extractFromBytes(bytes: ByteArray, minLen: Int = 5): ExtractionReport {
        val ascii = extractAscii(bytes, minLen)
        val utf16 = extractUtf16Le(bytes, minLen)
        val all = (ascii + utf16).distinct()

        val urls = linkedSetOf<String>()
        val ips = linkedSetOf<String>()
        val decodedB64 = linkedSetOf<Pair<String, String>>()

        for (s in all) {
            urlRegex.findAll(s).forEach { urls.add(it.value) }
            ipRegex.findAll(s).forEach { ips.add(it.value) }
            base64Regex.findAll(s).forEach { m ->
                val candidate = m.value
                if (candidate.length % 4 == 0 && candidate.length <= 512) {
                    val decoded = tryDecodeReadableBase64(candidate)
                    if (decoded != null) {
                        decodedB64.add(candidate to decoded)
                        urlRegex.findAll(decoded).forEach { urls.add(it.value) }
                    }
                }
            }
        }

        val interesting = all.filter { str ->
            str.length in 6..180 && (
                str.contains("/") || str.contains("\\") || str.contains(".") ||
                    str.contains("key", true) || str.contains("token", true) ||
                    str.contains("http", true) || str.contains("api", true)
                )
        }

        return ExtractionReport(
            asciiCount = ascii.size,
            utf16Count = utf16.size,
            urls = urls.toList(),
            ips = ips.toList(),
            decodedBase64 = decodedB64.toList(),
            interestingStrings = interesting
        )
    }

    private fun extractAscii(bytes: ByteArray, minLen: Int): List<String> {
        val res = ArrayList<String>()
        val sb = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 0x20..0x7E) {
                sb.append(c.toChar())
            } else {
                if (sb.length >= minLen) res.add(sb.toString())
                sb.setLength(0)
            }
        }
        if (sb.length >= minLen) res.add(sb.toString())
        return res
    }

    private fun extractUtf16Le(bytes: ByteArray, minLen: Int): List<String> {
        val res = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < bytes.size) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt() and 0xFF
            if (hi == 0 && lo in 0x20..0x7E) {
                sb.append(lo.toChar())
                i += 2
            } else {
                if (sb.length >= minLen) res.add(sb.toString())
                sb.setLength(0)
                i += 2
            }
        }
        if (sb.length >= minLen) res.add(sb.toString())
        return res
    }

    private fun tryDecodeReadableBase64(b64: String): String? {
        return runCatching {
            val raw = Base64.getDecoder().decode(b64)
            if (raw.size < 6) return null
            var printable = 0
            for (b in raw) {
                val c = b.toInt() and 0xFF
                if (c in 0x20..0x7E || c == 0x0A || c == 0x0D || c == 0x09) printable++
            }
            if (printable * 100 / raw.size >= 90) {
                val text = raw.toString(Charsets.UTF_8).trim()
                if (text.length >= 6 && text.any { it.isLetterOrDigit() }) text else null
            } else null
        }.getOrNull()
    }
}
