package com.shadiao.manager.tools

import java.io.File

/**
 * 轻量二进制字节差异对比器（对标 bindiff 基础字节对比）：
 * 优先调用 SDNative v2.0 C++ mmap 零拷贝全文件对比（无 8MB 上限），不支持时回退 Kotlin 实现。
 */
object BinaryDiffEngine {

    data class ByteDiff(
        val offset: Long,
        val leftByte: Int?,
        val rightByte: Int?
    )

    data class DiffSummary(
        val leftSize: Long,
        val rightSize: Long,
        val diffCount: Long,
        val similarityPercent: Double,
        val sampleDiffs: List<ByteDiff>
    ) {
        fun formatReport(leftName: String, rightName: String): String = buildString {
            appendLine("左侧：$leftName ($leftSize 字节)")
            appendLine("右侧：$rightName ($rightSize 字节)")
            appendLine("差异字节数：$diffCount 字节")
            appendLine("字节相似度：${"%.2f".format(similarityPercent)}%")
            appendLine()
            if (sampleDiffs.isEmpty()) {
                appendLine("两个文件字节内容完全一致。")
            } else {
                appendLine("前 ${sampleDiffs.size} 处差异偏移：")
                sampleDiffs.forEach { d ->
                    val lStr = d.leftByte?.let { "0x%02X".format(it) } ?: "EOF"
                    val rStr = d.rightByte?.let { "0x%02X".format(it) } ?: "EOF"
                    appendLine("  • 0x${d.offset.toString(16).padStart(6, '0')}: $lStr  ->  $rStr")
                }
            }
        }.trimEnd()
    }

    fun compare(left: File, right: File, maxSamples: Int = 80): DiffSummary {
        require(left.isFile && right.isFile) { "对比的左右两个文件必须都存在" }
        SdNativeEngine.binaryDiff(left.absolutePath, right.absolutePath, maxSamples)?.let { native ->
            val totalMax = maxOf(native.leftSize, native.rightSize, 1L)
            val sim = ((totalMax - native.diffCount).coerceAtLeast(0L).toDouble() / totalMax.toDouble()) * 100.0
            return DiffSummary(
                leftSize = native.leftSize,
                rightSize = native.rightSize,
                diffCount = native.diffCount,
                similarityPercent = sim,
                sampleDiffs = native.sampleDiffs.map { ByteDiff(it.offset, it.leftByte, it.rightByte) }
            )
        }
        val maxCompare = 8 * 1024 * 1024L
        val lBytes = left.inputStream().use { it.readNBytes(minOf(left.length(), maxCompare).toInt()) }
        val rBytes = right.inputStream().use { it.readNBytes(minOf(right.length(), maxCompare).toInt()) }
        return compareBytes(lBytes, rBytes, left.length(), right.length(), maxSamples)
    }

    fun compareBytes(
        left: ByteArray,
        right: ByteArray,
        leftTotalSize: Long = left.size.toLong(),
        rightTotalSize: Long = right.size.toLong(),
        maxSamples: Int = 80
    ): DiffSummary {
        val minLen = minOf(left.size, right.size)
        val maxLen = maxOf(left.size, right.size)
        var diffs = kotlin.math.abs(leftTotalSize - rightTotalSize)
        val samples = ArrayList<ByteDiff>()

        for (i in 0 until minLen) {
            val lb = left[i].toInt() and 0xFF
            val rb = right[i].toInt() and 0xFF
            if (lb != rb) {
                diffs++
                if (samples.size < maxSamples) {
                    samples.add(ByteDiff(i.toLong(), lb, rb))
                }
            }
        }
        if (samples.size < maxSamples && maxLen > minLen) {
            for (i in minLen until maxLen) {
                if (samples.size >= maxSamples) break
                val lb = if (i < left.size) left[i].toInt() and 0xFF else null
                val rb = if (i < right.size) right[i].toInt() and 0xFF else null
                samples.add(ByteDiff(i.toLong(), lb, rb))
            }
        }

        val totalMax = maxOf(leftTotalSize, rightTotalSize, 1L)
        val sim = ((totalMax - diffs).coerceAtLeast(0L).toDouble() / totalMax.toDouble()) * 100.0
        return DiffSummary(leftTotalSize, rightTotalSize, diffs, sim, samples)
    }
}
