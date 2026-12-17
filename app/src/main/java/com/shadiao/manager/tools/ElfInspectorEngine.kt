package com.shadiao.manager.tools

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 纯 Kotlin ELF (.so) 静态信息解析器（无需外部库/Root）：
 * 解析架构 (arm64-v8a / armeabi-v7a / x86_64 / x86)、节区表、依赖库与可见符号/字符串。
 */
object ElfInspectorEngine {

    data class ElfSummary(
        val arch: String,
        val bits: Int,
        val endian: String,
        val fileType: String,
        val entryPointHex: String,
        val sections: List<String>,
        val symbols: List<String>,
        val neededLibs: List<String>
    ) {
        fun formatReport(): String = buildString {
            appendLine("架构：$arch (${bits}位 · $endian)")
            appendLine("类型：$fileType")
            appendLine("入口地址：$entryPointHex")
            appendLine()
            if (neededLibs.isNotEmpty()) {
                appendLine("依赖库 (${neededLibs.size})：")
                neededLibs.take(30).forEach { appendLine("  • $it") }
                appendLine()
            }
            if (sections.isNotEmpty()) {
                appendLine("节区表 (${sections.size})：")
                sections.take(30).forEach { appendLine("  • $it") }
                appendLine()
            }
            if (symbols.isNotEmpty()) {
                appendLine("导出/动态符号 (${symbols.size})：")
                symbols.take(80).forEach { appendLine("  • $it") }
                if (symbols.size > 80) appendLine("  ... 还有 ${symbols.size - 80} 个符号")
            }
        }
    }

    fun inspect(file: File): ElfSummary {
        require(file.isFile && file.length() >= 52L) { "不是有效的 ELF 文件" }
        val bytes = file.readBytes()
        require(bytes[0] == 0x7F.toByte() && bytes[1] == 'E'.code.toByte() &&
            bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte()) {
            "文件头不是 ELF (\\x7FELF)"
        }
        val is64 = bytes[4].toInt() == 2
        val littleEndian = bytes[5].toInt() == 1
        val order = if (littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val buf = ByteBuffer.wrap(bytes).order(order)

        val eType = buf.getShort(16).toInt() and 0xFFFF
        val eMachine = buf.getShort(18).toInt() and 0xFFFF
        val entry = if (is64) buf.getLong(24) else (buf.getInt(24).toLong() and 0xFFFFFFFFL)
        val shOff = if (is64) buf.getLong(40) else (buf.getInt(32).toLong() and 0xFFFFFFFFL)
        val shEntSize = (if (is64) buf.getShort(58) else buf.getShort(46)).toInt() and 0xFFFF
        val shNum = (if (is64) buf.getShort(60) else buf.getShort(48)).toInt() and 0xFFFF
        val shStrNdx = (if (is64) buf.getShort(62) else buf.getShort(50)).toInt() and 0xFFFF

        val arch = when (eMachine) {
            183 -> "arm64-v8a (AArch64)"
            40 -> "armeabi-v7a (ARM)"
            62 -> "x86_64"
            3 -> "x86"
            243 -> "RISC-V"
            else -> "Machine($eMachine)"
        }
        val fileType = when (eType) {
            2 -> "可执行文件 (ET_EXEC)"
            3 -> "共享动态库 (ET_DYN)"
            1 -> "可重定位目标 (ET_REL)"
            else -> "其他 ($eType)"
        }

        val sections = mutableListOf<String>()
        var dynStrOff = -1L
        var dynStrSize = 0L
        var dynSymOff = -1L
        var dynSymSize = 0L
        var dynSymEnt = 0L

        if (shOff > 0 && shNum in 1..2048 && shEntSize >= 40) {
            // 读取 shstrtab
            var shStrTabOff = -1L
            var shStrTabSize = 0L
            if (shStrNdx in 0 until shNum) {
                val hdrOff = (shOff + shStrNdx.toLong() * shEntSize).toInt()
                if (hdrOff + shEntSize <= bytes.size) {
                    shStrTabOff = if (is64) buf.getLong(hdrOff + 24) else (buf.getInt(hdrOff + 16).toLong() and 0xFFFFFFFFL)
                    shStrTabSize = if (is64) buf.getLong(hdrOff + 32) else (buf.getInt(hdrOff + 20).toLong() and 0xFFFFFFFFL)
                }
            }
            for (i in 0 until shNum) {
                val off = (shOff + i.toLong() * shEntSize).toInt()
                if (off + shEntSize > bytes.size) break
                val nameIdx = buf.getInt(off)
                val secType = buf.getInt(off + 4)
                val secOff = if (is64) buf.getLong(off + 24) else (buf.getInt(off + 16).toLong() and 0xFFFFFFFFL)
                val secSize = if (is64) buf.getLong(off + 32) else (buf.getInt(off + 20).toLong() and 0xFFFFFFFFL)
                val secEnt = if (is64) buf.getLong(off + 56) else (buf.getInt(off + 36).toLong() and 0xFFFFFFFFL)
                val secName = if (shStrTabOff >= 0 && nameIdx >= 0) {
                    readCString(bytes, (shStrTabOff + nameIdx).toInt(), (shStrTabOff + shStrTabSize).toInt())
                } else ""
                if (secName.isNotEmpty()) {
                    sections.add("$secName (${secSize} B)")
                }
                if (secName == ".dynstr") {
                    dynStrOff = secOff; dynStrSize = secSize
                } else if (secName == ".dynsym" || secType == 11) {
                    dynSymOff = secOff; dynSymSize = secSize; dynSymEnt = secEnt
                }
            }
        }

        val symbols = mutableListOf<String>()
        if (dynSymOff >= 0 && dynStrOff >= 0 && dynSymEnt >= 16) {
            val count = (dynSymSize / dynSymEnt).toInt().coerceAtMost(2000)
            for (i in 0 until count) {
                val entryOff = (dynSymOff + i.toLong() * dynSymEnt).toInt()
                if (entryOff + 4 > bytes.size) break
                val stName = buf.getInt(entryOff)
                if (stName > 0) {
                    val sym = readCString(bytes, (dynStrOff + stName).toInt(), (dynStrOff + dynStrSize).toInt())
                    if (sym.isNotEmpty()) symbols.add(sym)
                }
            }
        }

        val neededLibs = mutableListOf<String>()
        if (dynStrOff >= 0 && dynStrSize > 0) {
            var pos = dynStrOff.toInt()
            val end = (dynStrOff + dynStrSize).toInt().coerceAtMost(bytes.size)
            while (pos < end) {
                val s = readCString(bytes, pos, end)
                pos += s.length + 1
                if (s.endsWith(".so") || s.contains(".so.")) {
                    neededLibs.add(s)
                }
            }
        }

        return ElfSummary(
            arch = arch,
            bits = if (is64) 64 else 32,
            endian = if (littleEndian) "小端序" else "大端序",
            fileType = fileType,
            entryPointHex = "0x" + entry.toString(16),
            sections = sections,
            symbols = symbols.distinct(),
            neededLibs = neededLibs.distinct()
        )
    }

    private fun readCString(bytes: ByteArray, start: Int, limit: Int): String {
        if (start < 0 || start >= bytes.size || start >= limit) return ""
        val endLimit = limit.coerceAtMost(bytes.size)
        var end = start
        while (end < endLimit && bytes[end] != 0.toByte()) end++
        return String(bytes, start, end - start, Charsets.UTF_8)
    }
}
