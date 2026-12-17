package com.shadiao.manager.tools

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 跨平台二进制头静态解析器（对标 LIEF / pefile / Mach-O / wabt）：
 * 支持 Windows PE (.exe/.dll/.sys)、Apple Mach-O (含 Fat Binary) 与 WebAssembly (.wasm)。
 */
object CrossBinaryInspector {

    data class BinarySummary(
        val format: String,
        val arch: String,
        val details: List<String>,
        val sections: List<String>
    ) {
        fun formatReport(): String = buildString {
            appendLine("文件格式：$format")
            appendLine("目标架构：$arch")
            if (details.isNotEmpty()) {
                appendLine()
                appendLine("关键信息：")
                details.forEach { appendLine("  • $it") }
            }
            if (sections.isNotEmpty()) {
                appendLine()
                appendLine("节区 / 段列表 (${sections.size})：")
                sections.take(40).forEach { appendLine("  • $it") }
            }
        }.trimEnd()
    }

    fun inspect(file: File): BinarySummary {
        require(file.isFile && file.length() >= 8L) { "文件不存在或体积过小" }
        val maxRead = minOf(file.length(), 2 * 1024 * 1024L).toInt()
        val bytes = ByteArray(maxRead)
        file.inputStream().use { it.read(bytes) }
        return inspectBytes(bytes)
    }

    fun inspectBytes(bytes: ByteArray): BinarySummary {
        require(bytes.size >= 8) { "数据长度不足 8 字节" }
        // 1. WebAssembly: \0asm
        if (bytes[0] == 0x00.toByte() && bytes[1] == 0x61.toByte() &&
            bytes[2] == 0x73.toByte() && bytes[3] == 0x6D.toByte()
        ) {
            return parseWasm(bytes)
        }
        // 2. Windows PE: MZ
        if (bytes[0] == 0x4D.toByte() && bytes[1] == 0x5A.toByte()) {
            return parsePe(bytes)
        }
        // 3. Mach-O (32/64 LE/BE or Fat)
        val beMagic = ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        val leMagic = ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (beMagic == 0xCAFEBABE.toInt() || leMagic == 0xFEEDFACE.toInt() ||
            leMagic == 0xFEEDFACF.toInt() || beMagic == 0xFEEDFACE.toInt() || beMagic == 0xFEEDFACF.toInt()
        ) {
            return parseMachO(bytes)
        }
        throw IllegalArgumentException("未识别为 PE (.exe/.dll)、Mach-O 或 WebAssembly (.wasm) 格式")
    }

    private fun parseWasm(bytes: ByteArray): BinarySummary {
        val version = ByteBuffer.wrap(bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val sections = mutableListOf<String>()
        var pos = 8
        val sectionNames = mapOf(
            0 to "Custom", 1 to "Type", 2 to "Import", 3 to "Function",
            4 to "Table", 5 to "Memory", 6 to "Global", 7 to "Export",
            8 to "Start", 9 to "Element", 10 to "Code", 11 to "Data", 12 to "DataCount"
        )
        while (pos < bytes.size) {
            val secId = bytes[pos].toInt() and 0xFF
            pos++
            val (secLen, nextPos) = readLeb128U32(bytes, pos)
            if (nextPos < 0) break
            pos = nextPos
            val name = sectionNames[secId] ?: "Section#$secId"
            sections.add("$name ($secLen 字节)")
            pos += secLen
        }
        return BinarySummary(
            format = "WebAssembly (WASM)",
            arch = "wasm32 / wasm64",
            details = listOf("WASM 规范版本：v$version", "解析节区数：${sections.size}"),
            sections = sections
        )
    }

    private fun readLeb128U32(bytes: ByteArray, start: Int): Pair<Int, Int> {
        var result = 0
        var shift = 0
        var idx = start
        while (idx < bytes.size && shift < 35) {
            val b = bytes[idx].toInt() and 0xFF
            idx++
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) return result to idx
            shift += 7
        }
        return 0 to -1
    }

    private fun parsePe(bytes: ByteArray): BinarySummary {
        require(bytes.size >= 0x40) { "PE 头不完整" }
        val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val peOffset = le.getInt(0x3C)
        require(peOffset in 0x40..(bytes.size - 24)) { "无效的 PE 偏移地址：0x${peOffset.toString(16)}" }
        require(
            bytes[peOffset] == 0x50.toByte() && bytes[peOffset + 1] == 0x45.toByte() &&
                bytes[peOffset + 2] == 0x00.toByte() && bytes[peOffset + 3] == 0x00.toByte()
        ) { "未找到 PE\\0\\0 签名" }

        val machine = le.getShort(peOffset + 4).toInt() and 0xFFFF
        val numSections = le.getShort(peOffset + 6).toInt() and 0xFFFF
        val timestamp = le.getInt(peOffset + 8).toLong() and 0xFFFFFFFFL
        val sizeOfOptHeader = le.getShort(peOffset + 20).toInt() and 0xFFFF
        val characteristics = le.getShort(peOffset + 22).toInt() and 0xFFFF

        val arch = when (machine) {
            0x014C -> "x86 (32位)"
            0x8664 -> "x86_64 (64位)"
            0xAA64 -> "ARM64 (AArch64)"
            0x01C4 -> "ARMv7 Thumb-2"
            else -> "未知架构 (0x${machine.toString(16)})"
        }
        val isDll = (characteristics and 0x2000) != 0
        val optStart = peOffset + 24
        var entryRvaHex = "未知"
        var subsystemStr = "未知"
        if (sizeOfOptHeader >= 20 && optStart + sizeOfOptHeader <= bytes.size) {
            val optMagic = le.getShort(optStart).toInt() and 0xFFFF
            val entryRva = le.getInt(optStart + 16).toLong() and 0xFFFFFFFFL
            entryRvaHex = "0x${entryRva.toString(16)}"
            if (sizeOfOptHeader >= 72) {
                val sub = le.getShort(optStart + 68).toInt() and 0xFFFF
                subsystemStr = when (sub) {
                    1 -> "原生驱动 (Native)"
                    2 -> "图形界面 (Windows GUI)"
                    3 -> "控制台 (Console CUI)"
                    else -> "子系统 #$sub"
                }
            }
            if (optMagic == 0x20B) subsystemStr += " · PE32+"
        }

        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val timeStr = if (timestamp > 0) sdf.format(Date(timestamp * 1000L)) else "未记录"

        val sections = mutableListOf<String>()
        val secTableStart = optStart + sizeOfOptHeader
        for (i in 0 until numSections) {
            val off = secTableStart + i * 40
            if (off + 40 > bytes.size) break
            val name = bytes.copyOfRange(off, off + 8).takeWhile { it != 0.toByte() }
                .toByteArray().toString(Charsets.UTF_8)
            val virtSize = le.getInt(off + 8).toLong() and 0xFFFFFFFFL
            val rawSize = le.getInt(off + 16).toLong() and 0xFFFFFFFFL
            sections.add("$name (虚拟大小: $virtSize B · 原始大小: $rawSize B)")
        }

        val details = mutableListOf(
            "类型：${if (isDll) "DLL 动态链接库" else "EXE 可执行程序"}",
            "子系统：$subsystemStr",
            "入口点 RVA：$entryRvaHex",
            "编译时间戳：$timeStr"
        )
        return BinarySummary("Windows PE", arch, details, sections)
    }

    private fun parseMachO(bytes: ByteArray): BinarySummary {
        val be = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val le = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val beMagic = be.getInt(0)
        if (beMagic == 0xCAFEBABE.toInt()) {
            val nfat = be.getInt(4)
            val archs = mutableListOf<String>()
            for (i in 0 until minOf(nfat, 10)) {
                val off = 8 + i * 20
                if (off + 20 > bytes.size) break
                val cpu = be.getInt(off)
                archs.add(machOCpuName(cpu))
            }
            return BinarySummary(
                format = "Apple Mach-O (Universal Fat Binary)",
                arch = archs.joinToString(" + ").ifEmpty { "多架构" },
                details = listOf("包含架构数量：$nfat"),
                sections = archs.mapIndexed { idx, a -> "Slice #$idx: $a" }
            )
        }
        val leMagic = le.getInt(0)
        val is64 = leMagic == 0xFEEDFACF.toInt() || beMagic == 0xFEEDFACF.toInt()
        val isLittle = leMagic == 0xFEEDFACE.toInt() || leMagic == 0xFEEDFACF.toInt()
        val buf = if (isLittle) le else be
        val cpuType = buf.getInt(4)
        val fileType = buf.getInt(12)
        val ncmds = buf.getInt(16)
        val typeLabel = when (fileType) {
            2 -> "可执行文件 (MH_EXECUTE)"
            6 -> "动态库 (MH_DYLIB)"
            8 -> "Bundle 插件"
            else -> "Mach-O 类型 #$fileType"
        }
        return BinarySummary(
            format = "Apple Mach-O (${if (is64) "64位" else "32位"})",
            arch = machOCpuName(cpuType),
            details = listOf("文件类型：$typeLabel", "Load Commands 数量：$ncmds"),
            sections = emptyList()
        )
    }

    private fun machOCpuName(cpu: Int): String = when (cpu) {
        0x0100000C -> "ARM64 (Apple Silicon / iOS)"
        0x01000007 -> "x86_64"
        12 -> "ARMv7"
        7 -> "x86"
        else -> "CPU 0x${cpu.toString(16)}"
    }
}
