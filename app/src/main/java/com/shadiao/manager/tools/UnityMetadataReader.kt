package com.shadiao.manager.tools

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Unity global-metadata.dat 静态只读查看器（类 Il2CppDumper 静态解析）：
 * 读取魔数、版本号、字符串常量数量与常见类/方法标识符预览。
 */
object UnityMetadataReader {

    data class MetadataSummary(
        val version: Int,
        val fileSizeBytes: Long,
        val stringLiteralCount: Int,
        val sampleIdentifiers: List<String>
    ) {
        fun formatReport(): String = buildString {
            appendLine("Unity Il2Cpp 元数据版本：v$version")
            appendLine("文件大小：$fileSizeBytes 字节")
            appendLine("字符串常量偏移记录：$stringLiteralCount 条")
            appendLine()
            appendLine("提取到的可见标识符 / 字符串（前 120 条）：")
            sampleIdentifiers.take(120).forEach { appendLine("  • $it") }
        }
    }

    fun inspect(file: File): MetadataSummary {
        require(file.isFile && file.length() >= 32L) { "文件太小，不是有效的 global-metadata.dat" }
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.getInt(0)
        require(magic == -0x54ee415 /* 0xFAB11BAF */) {
            "魔数不匹配 (0x${magic.toUInt().toString(16)})，不是 Unity global-metadata.dat"
        }
        val version = buf.getInt(4)
        val strLitSize = if (bytes.size >= 16) buf.getInt(12) else 0
        val literalCount = (strLitSize / 8).coerceAtLeast(0)

        // 从 stringOffset 区段及全文件提取可读标识符
        val identifiers = linkedSetOf<String>()
        val sb = StringBuilder()
        for (b in bytes) {
            val ch = b.toInt() and 0xFF
            if (ch in 32..126) {
                sb.append(ch.toChar())
            } else {
                if (sb.length >= 4) {
                    val s = sb.toString()
                    if (s.any { it.isLetter() }) identifiers.add(s)
                    if (identifiers.size >= 200) break
                }
                sb.setLength(0)
            }
        }
        return MetadataSummary(
            version = version,
            fileSizeBytes = file.length(),
            stringLiteralCount = literalCount,
            sampleIdentifiers = identifiers.toList()
        )
    }
}
