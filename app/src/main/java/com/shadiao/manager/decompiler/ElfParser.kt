package com.shadiao.manager.decompiler

import java.io.File
import com.shadiao.manager.tools.SdNativeEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Pure-Kotlin ELF32/ELF64 parser (#7):
 * Parses header, program headers, section headers, dynamic/static symbols,
 * DT_NEEDED libraries, readable strings, and basic AArch64/hex disassembly of .text.
 */
object ElfParser {

    data class ElfHeaderInfo(
        val is64Bit: Boolean,
        val isLittleEndian: Boolean,
        val elfType: String,
        val machine: String,
        val entryPoint: Long,
        val phOffset: Long,
        val phCount: Int,
        val shOffset: Long,
        val shCount: Int
    )

    data class ElfProgramHeader(
        val type: String,
        val flags: String,
        val offset: Long,
        val vaddr: Long,
        val fileSize: Long,
        val memSize: Long
    )

    data class ElfSection(
        val index: Int,
        val name: String,
        val type: String,
        val addr: Long,
        val offset: Long,
        val size: Long,
        val flags: String,
        val link: Int,
        val entSize: Long
    )

    data class ElfSymbol(
        val name: String,
        val binding: String,
        val type: String,
        val value: Long,
        val size: Long,
        val sectionIndex: Int,
        val isDynamic: Boolean
    )

    data class ElfStringEntry(
        val sectionName: String,
        val offset: Long,
        val value: String
    )

    data class ElfXref(
        val fromAddr: Long,
        val kind: String,
        val targetAddr: Long,
        val targetLabel: String
    )

    data class ElfBasicBlock(
        val startAddr: Long,
        val endAddr: Long,
        val insnCount: Int,
        val edges: List<Long>,
        val terminator: String
    )

    data class ElfInfo(
        val fileName: String,
        val fileSize: Long,
        val header: ElfHeaderInfo,
        val neededLibraries: List<String>,
        val programHeaders: List<ElfProgramHeader>,
        val sections: List<ElfSection>,
        val symbols: List<ElfSymbol>,
        val strings: List<ElfStringEntry>,
        val textDisassembly: String,
        val xrefs: List<ElfXref> = emptyList(),
        val cfgBlocks: List<ElfBasicBlock> = emptyList()
    )

    fun isElf(file: File): Boolean {
        if (!file.isFile || file.length() < 16) return false
        val magic = ByteArray(4)
        file.inputStream().use { it.read(magic) }
        return magic[0] == 0x7F.toByte() && magic[1] == 'E'.code.toByte() &&
            magic[2] == 'L'.code.toByte() && magic[3] == 'F'.code.toByte()
    }

    fun parse(file: File, maxBytesForInMemory: Long = 32L * 1024 * 1024): ElfInfo {
        require(file.isFile) { "ELF 文件不存在: ${file.absolutePath}" }
        require(file.length() <= maxBytesForInMemory) { "ELF 文件过大 (${file.length()} B)" }
        return parseBytes(file.name, file.readBytes())
    }

    fun parseBytes(fileName: String, bytes: ByteArray): ElfInfo {
        require(bytes.size >= 52) { "文件过小，不是有效 ELF" }
        require(
            bytes[0] == 0x7F.toByte() && bytes[1] == 'E'.code.toByte() &&
                bytes[2] == 'L'.code.toByte() && bytes[3] == 'F'.code.toByte()
        ) { "无效 ELF 魔数" }

        val eiClass = bytes[4].toInt() and 0xFF
        val is64 = when (eiClass) {
            1 -> false
            2 -> true
            else -> throw IllegalArgumentException("未知 ELF Class: $eiClass")
        }
        val eiData = bytes[5].toInt() and 0xFF
        val isLittle = eiData != 2
        val buf = ByteBuffer.wrap(bytes).order(if (isLittle) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)

        val eType = buf.getShort(16).toInt() and 0xFFFF
        val eMachine = buf.getShort(18).toInt() and 0xFFFF

        val eEntry: Long
        val ePhOff: Long
        val eShOff: Long
        val ePhEntSize: Int
        val ePhNum: Int
        val eShEntSize: Int
        val eShNum: Int
        val eShStrNdx: Int

        if (is64) {
            eEntry = buf.getLong(24)
            ePhOff = buf.getLong(32)
            eShOff = buf.getLong(40)
            ePhEntSize = buf.getShort(54).toInt() and 0xFFFF
            ePhNum = buf.getShort(56).toInt() and 0xFFFF
            eShEntSize = buf.getShort(58).toInt() and 0xFFFF
            eShNum = buf.getShort(60).toInt() and 0xFFFF
            eShStrNdx = buf.getShort(62).toInt() and 0xFFFF
        } else {
            eEntry = buf.getInt(24).toLong() and 0xFFFFFFFFL
            ePhOff = buf.getInt(28).toLong() and 0xFFFFFFFFL
            eShOff = buf.getInt(32).toLong() and 0xFFFFFFFFL
            ePhEntSize = buf.getShort(42).toInt() and 0xFFFF
            ePhNum = buf.getShort(44).toInt() and 0xFFFF
            eShEntSize = buf.getShort(46).toInt() and 0xFFFF
            eShNum = buf.getShort(48).toInt() and 0xFFFF
            eShStrNdx = buf.getShort(50).toInt() and 0xFFFF
        }

        val header = ElfHeaderInfo(
            is64Bit = is64,
            isLittleEndian = isLittle,
            elfType = elfTypeName(eType),
            machine = machineName(eMachine),
            entryPoint = eEntry,
            phOffset = ePhOff,
            phCount = ePhNum,
            shOffset = eShOff,
            shCount = eShNum
        )

        // Program headers
        val pHeaders = mutableListOf<ElfProgramHeader>()
        if (ePhOff > 0 && ePhEntSize > 0) {
            for (i in 0 until ePhNum) {
                val off = (ePhOff + i.toLong() * ePhEntSize).toInt()
                if (off < 0 || off + ePhEntSize > bytes.size) break
                if (is64) {
                    val pType = buf.getInt(off)
                    val pFlags = buf.getInt(off + 4)
                    val pOffset = buf.getLong(off + 8)
                    val pVaddr = buf.getLong(off + 16)
                    val pFileSz = buf.getLong(off + 32)
                    val pMemSz = buf.getLong(off + 40)
                    pHeaders.add(ElfProgramHeader(phTypeName(pType), phFlagsStr(pFlags), pOffset, pVaddr, pFileSz, pMemSz))
                } else {
                    val pType = buf.getInt(off)
                    val pOffset = buf.getInt(off + 4).toLong() and 0xFFFFFFFFL
                    val pVaddr = buf.getInt(off + 8).toLong() and 0xFFFFFFFFL
                    val pFileSz = buf.getInt(off + 16).toLong() and 0xFFFFFFFFL
                    val pMemSz = buf.getInt(off + 20).toLong() and 0xFFFFFFFFL
                    val pFlags = buf.getInt(off + 24)
                    pHeaders.add(ElfProgramHeader(phTypeName(pType), phFlagsStr(pFlags), pOffset, pVaddr, pFileSz, pMemSz))
                }
            }
        }

        // Raw sections first (to resolve .shstrtab)
        data class RawSec(
            val nameIdx: Int,
            val type: Int,
            val flags: Long,
            val addr: Long,
            val offset: Long,
            val size: Long,
            val link: Int,
            val entSize: Long
        )

        val rawSecs = mutableListOf<RawSec>()
        if (eShOff > 0 && eShEntSize > 0) {
            for (i in 0 until eShNum) {
                val off = (eShOff + i.toLong() * eShEntSize).toInt()
                if (off < 0 || off + eShEntSize > bytes.size) break
                if (is64) {
                    rawSecs.add(
                        RawSec(
                            nameIdx = buf.getInt(off),
                            type = buf.getInt(off + 4),
                            flags = buf.getLong(off + 8),
                            addr = buf.getLong(off + 16),
                            offset = buf.getLong(off + 24),
                            size = buf.getLong(off + 32),
                            link = buf.getInt(off + 40),
                            entSize = buf.getLong(off + 56)
                        )
                    )
                } else {
                    rawSecs.add(
                        RawSec(
                            nameIdx = buf.getInt(off),
                            type = buf.getInt(off + 4),
                            flags = buf.getInt(off + 8).toLong() and 0xFFFFFFFFL,
                            addr = buf.getInt(off + 12).toLong() and 0xFFFFFFFFL,
                            offset = buf.getInt(off + 16).toLong() and 0xFFFFFFFFL,
                            size = buf.getInt(off + 20).toLong() and 0xFFFFFFFFL,
                            link = buf.getInt(off + 24),
                            entSize = buf.getInt(off + 36).toLong() and 0xFFFFFFFFL
                        )
                    )
                }
            }
        }

        val shStrTab = rawSecs.getOrNull(eShStrNdx)
        val sections = rawSecs.mapIndexed { idx, r ->
            val secName = if (shStrTab != null) readCString(bytes, shStrTab.offset, shStrTab.size, r.nameIdx) else ""
            ElfSection(
                index = idx,
                name = secName.ifEmpty { "<sec_$idx>" },
                type = shTypeName(r.type),
                addr = r.addr,
                offset = r.offset,
                size = r.size,
                flags = shFlagsStr(r.flags),
                link = r.link,
                entSize = r.entSize
            )
        }

        // Symbols (.dynsym type=11, .symtab type=2)
        val symbols = mutableListOf<ElfSymbol>()
        rawSecs.forEachIndexed { idx, r ->
            if (r.type == 11 || r.type == 2) {
                val isDyn = (r.type == 11)
                val strSec = rawSecs.getOrNull(r.link)
                val entSize = r.entSize.toInt().coerceAtLeast(if (is64) 24 else 16)
                val count = (r.size / entSize).toInt().coerceAtMost(20_000)
                for (i in 0 until count) {
                    val off = (r.offset + i.toLong() * entSize).toInt()
                    if (off < 0 || off + entSize > bytes.size) break
                    val stName: Int
                    val stInfo: Int
                    val stShndx: Int
                    val stValue: Long
                    val stSize: Long
                    if (is64) {
                        stName = buf.getInt(off)
                        stInfo = bytes[off + 4].toInt() and 0xFF
                        stShndx = buf.getShort(off + 6).toInt() and 0xFFFF
                        stValue = buf.getLong(off + 8)
                        stSize = buf.getLong(off + 16)
                    } else {
                        stName = buf.getInt(off)
                        stValue = buf.getInt(off + 4).toLong() and 0xFFFFFFFFL
                        stSize = buf.getInt(off + 8).toLong() and 0xFFFFFFFFL
                        stInfo = bytes[off + 12].toInt() and 0xFF
                        stShndx = buf.getShort(off + 14).toInt() and 0xFFFF
                    }
                    val symName = if (strSec != null) readCString(bytes, strSec.offset, strSec.size, stName) else ""
                    if (symName.isNotEmpty()) {
                        symbols.add(
                            ElfSymbol(
                                name = symName,
                                binding = symBindName(stInfo ushr 4),
                                type = symTypeName(stInfo and 0x0F),
                                value = stValue,
                                size = stSize,
                                sectionIndex = stShndx,
                                isDynamic = isDyn
                            )
                        )
                    }
                }
            }
        }

        // Needed libraries from .dynamic (SHT_DYNAMIC = 6)
        val needed = mutableListOf<String>()
        rawSecs.firstOrNull { it.type == 6 }?.let { dynSec ->
            val strSec = rawSecs.getOrNull(dynSec.link)
            val entSize = if (is64) 16 else 8
            val count = (dynSec.size / entSize).toInt().coerceAtMost(2000)
            for (i in 0 until count) {
                val off = (dynSec.offset + i.toLong() * entSize).toInt()
                if (off < 0 || off + entSize > bytes.size) break
                val tag = if (is64) buf.getLong(off) else buf.getInt(off).toLong()
                val valWord = if (is64) buf.getLong(off + 8) else (buf.getInt(off + 4).toLong() and 0xFFFFFFFFL)
                if (tag == 0L) break
                if (tag == 1L && strSec != null) { // DT_NEEDED
                    val lib = readCString(bytes, strSec.offset, strSec.size, valWord.toInt())
                    if (lib.isNotEmpty()) needed.add(lib)
                }
            }
        }

        // Strings from .rodata and .dynstr
        val strings = mutableListOf<ElfStringEntry>()
        for (sec in sections) {
            if (sec.name == ".rodata" || sec.name == ".dynstr") {
                extractStrings(bytes, sec.name, sec.offset, sec.size, strings, limit = 1500)
            }
        }

        // Basic disassembly of .text (first 512 instructions)
        val textSec = sections.firstOrNull { it.name == ".text" }
        val disasm = if (textSec != null) {
            disassembleText(bytes, buf, textSec, eMachine)
        } else {
            "// 未找到 .text 代码节区"
        }

        val xrefs = if (textSec != null && eMachine == 183) {
            extractAArch64Xrefs(bytes, buf, textSec, symbols, strings)
        } else {
            emptyList()
        }
        val cfgBlocks = if (textSec != null && eMachine == 183) {
            buildAArch64Cfg(bytes, buf, textSec)
        } else {
            emptyList()
        }
        return ElfInfo(
            fileName = fileName,
            fileSize = bytes.size.toLong(),
            header = header,
            neededLibraries = needed,
            programHeaders = pHeaders,
            sections = sections,
            symbols = symbols,
            strings = strings,
            textDisassembly = disasm,
            xrefs = xrefs,
            cfgBlocks = cfgBlocks
        )
    }

    private fun disassembleText(
        bytes: ByteArray,
        buf: ByteBuffer,
        textSec: ElfSection,
        eMachine: Int,
        maxLines: Int = 50000
    ): String {
        val start = textSec.offset.toInt().coerceAtLeast(0)
        val end = (textSec.offset + textSec.size).toInt().coerceAtMost(bytes.size)
        if ((eMachine == 183 || eMachine == 40) && end > start) {
            SdNativeEngine.disassembleText(bytes, start, end - start, textSec.addr, eMachine, maxLines)?.let { nativeAsm ->
                if (nativeAsm.isNotBlank()) {
                    return "; Section: ${textSec.name}  addr=0x${textSec.addr.toString(16)}  size=${textSec.size} B\n" + nativeAsm
                }
            }
        }
        val sb = StringBuilder()
        sb.append("; Section: ${textSec.name}  addr=0x${textSec.addr.toString(16)}  size=${textSec.size} B\n")
        val isArm64 = (eMachine == 183)
        var pos = start
        var lines = 0
        while (pos + 4 <= end && lines < maxLines) {
            val vaddr = textSec.addr + (pos - start)
            val word = buf.getInt(pos)
            val hexBytes = String.format(
                Locale.US,
                "%02X %02X %02X %02X",
                bytes[pos].toInt() and 0xFF,
                bytes[pos + 1].toInt() and 0xFF,
                bytes[pos + 2].toInt() and 0xFF,
                bytes[pos + 3].toInt() and 0xFF
            )
            val mnem = when {
                isArm64 -> decodeAArch64Basic(word, vaddr)
                eMachine == 40 -> decodeArm32Basic(word, vaddr)
                else -> String.format(Locale.US, ".word 0x%08X", word)
            }
            sb.append(String.format(Locale.US, "0x%08X:  %s    %s\n", vaddr, hexBytes, mnem))
            pos += 4
            lines++
        }
        if (pos < end) {
            sb.append("; ... 其余 ${(end - pos)} 字节已省略 ...\n")
        }
        return sb.toString()
    }

    private fun decodeAArch64Basic(insn: Int, vaddr: Long): String {
        return when {
            insn == 0xD503201F.toInt() -> "NOP"
            insn == 0xD65F03C0.toInt() -> "RET"
            (insn and 0xFFE0001F.toInt()) == 0xD4000001.toInt() -> {
                val imm16 = (insn ushr 5) and 0xFFFF
                "SVC #0x${imm16.toString(16)}"
            }
            (insn and 0xFC000000.toInt()) == 0x14000000 -> {
                val imm26 = ((insn and 0x03FFFFFF) shl 6) shr 4
                "B 0x${(vaddr + imm26).toString(16)}"
            }
            (insn and 0xFC000000.toInt()) == 0x94000000.toInt() -> {
                val imm26 = ((insn and 0x03FFFFFF) shl 6) shr 4
                "BL 0x${(vaddr + imm26).toString(16)}"
            }
            (insn and 0xFFFFFC1F.toInt()) == 0xD63F0000.toInt() -> {
                val rn = (insn ushr 5) and 0x1F
                "BLR X$rn"
            }
            (insn and 0xFFFFFC1F.toInt()) == 0xD61F0000.toInt() -> {
                val rn = (insn ushr 5) and 0x1F
                "BR X$rn"
            }
            (insn and 0x7F800000) == 0x52800000 -> {
                val rd = insn and 0x1F
                val imm16 = (insn ushr 5) and 0xFFFF
                val prefix = if ((insn ushr 31) == 1) "X" else "W"
                "MOVZ $prefix$rd, #0x${imm16.toString(16)}"
            }
            (insn and 0x7F800000) == 0x11000000 -> {
                val rd = insn and 0x1F
                val rn = (insn ushr 5) and 0x1F
                val imm12 = (insn ushr 10) and 0xFFF
                val prefix = if ((insn ushr 31) == 1) "X" else "W"
                "ADD $prefix$rd, $prefix$rn, #0x${imm12.toString(16)}"
            }
            (insn and 0x7F800000) == 0x51000000 -> {
                val rd = insn and 0x1F
                val rn = (insn ushr 5) and 0x1F
                val imm12 = (insn ushr 10) and 0xFFF
                val prefix = if ((insn ushr 31) == 1) "X" else "W"
                "SUB $prefix$rd, $prefix$rn, #0x${imm12.toString(16)}"
            }
            (insn and 0x7FC00000) == 0x29800000 || (insn and 0x7FC00000) == 0x29000000 -> {
                val rt = insn and 0x1F
                val rn = (insn ushr 5) and 0x1F
                val rt2 = (insn ushr 10) and 0x1F
                val isLoad = ((insn ushr 22) and 1) == 1
                val prefix = if ((insn ushr 31) == 1) "X" else "W"
                "${if (isLoad) "LDP" else "STP"} $prefix$rt, $prefix$rt2, [X$rn, ...]"
            }
            (insn and 0x9F000000.toInt()) == 0x90000000.toInt() -> {
                val rd = insn and 0x1F
                val immlo = (insn ushr 29) and 0x3
                val immhi = (insn ushr 5) and 0x7FFFF
                val imm = (((immhi shl 2) or immlo) shl 11) shr 11
                val target = (vaddr and -4096L) + (imm.toLong() shl 12)
                "ADRP X$rd, 0x${target.toString(16)}"
            }
            (insn and 0x9F000000.toInt()) == 0x10000000 -> {
                val rd = insn and 0x1F
                val immlo = (insn ushr 29) and 0x3
                val immhi = (insn ushr 5) and 0x7FFFF
                val imm = (((immhi shl 2) or immlo) shl 11) shr 11
                "ADR X$rd, 0x${(vaddr + imm).toString(16)}"
            }
            (insn and 0xFF000010.toInt()) == 0x54000000 -> {
                val cond = insn and 0xF
                val condNames = arrayOf("EQ","NE","CS","CC","MI","PL","VS","VC","HI","LS","GE","LT","GT","LE","AL","NV")
                val imm19 = (((insn ushr 5) and 0x7FFFF) shl 13) shr 11
                "B.${condNames[cond]} 0x${(vaddr + imm19).toString(16)}"
            }
            (insn and 0x7E000000) == 0x34000000 -> {
                val rt = insn and 0x1F
                val isNz = ((insn ushr 24) and 1) == 1
                val prefix = if ((insn ushr 31) == 1) "X" else "W"
                val imm19 = (((insn ushr 5) and 0x7FFFF) shl 13) shr 11
                "${if (isNz) "CBNZ" else "CBZ"} $prefix$rt, 0x${(vaddr + imm19).toString(16)}"
            }
            (insn and 0x7F800000) == 0x72800000 -> {
                val rd = insn and 0x1F
                val imm16 = (insn ushr 5) and 0xFFFF
                val hw = ((insn ushr 21) and 0x3) * 16
                val prefix = if ((insn ushr 31) == 1) "X" else "W"
                "MOVK $prefix$rd, #0x${imm16.toString(16)}, LSL #$hw"
            }
            (insn and 0x3B200C00) == 0x39000000 -> {
                val rt = insn and 0x1F
                val rn = (insn ushr 5) and 0x1F
                val imm12 = ((insn ushr 10) and 0xFFF) shl ((insn ushr 30) and 0x3)
                val isLoad = ((insn ushr 22) and 1) == 1
                val prefix = if (((insn ushr 30) and 0x3) == 3) "X" else "W"
                "${if (isLoad) "LDR" else "STR"} $prefix$rt, [X$rn, #0x${imm12.toString(16)}]"
            }
            (insn and 0x7F80001F) == 0x7100001F -> {
                val rn = (insn ushr 5) and 0x1F
                val imm12 = (insn ushr 10) and 0xFFF
                val prefix = if ((insn ushr 31) == 1) "X" else "W"
                "CMP $prefix$rn, #0x${imm12.toString(16)}"
            }
            else -> String.format(Locale.US, ".word 0x%08X", insn)
        }
    }


    private fun buildAArch64Cfg(
        bytes: ByteArray,
        buf: ByteBuffer,
        textSec: ElfSection,
        maxBlocks: Int = 250
    ): List<ElfBasicBlock> {
        val start = textSec.offset.toInt().coerceAtLeast(0)
        val end = (textSec.offset + textSec.size).toInt().coerceAtMost(bytes.size)
        val scanLimit = (start + 4096 * 4).coerceAtMost(end)
        val leaders = sortedSetOf<Long>()
        if (start + 4 <= scanLimit) leaders.add(textSec.addr)

        var pos = start
        while (pos + 4 <= scanLimit) {
            val vaddr = textSec.addr + (pos - start)
            val insn = buf.getInt(pos)
            when {
                insn == 0xD65F03C0.toInt() || (insn and 0xFFFFFC1F.toInt()) == 0xD61F0000.toInt() -> {
                    if (pos + 8 <= scanLimit) leaders.add(vaddr + 4)
                }
                (insn and 0xFC000000.toInt()) == 0x14000000 -> {
                    val imm26 = ((insn and 0x03FFFFFF) shl 6) shr 4
                    leaders.add(vaddr + imm26)
                    if (pos + 8 <= scanLimit) leaders.add(vaddr + 4)
                }
                (insn and 0xFF000010.toInt()) == 0x54000000 || (insn and 0x7E000000) == 0x34000000 -> {
                    val imm19 = (((insn ushr 5) and 0x7FFFF) shl 13) shr 11
                    leaders.add(vaddr + imm19)
                    if (pos + 8 <= scanLimit) leaders.add(vaddr + 4)
                }
            }
            pos += 4
        }

        val blocks = mutableListOf<ElfBasicBlock>()
        val leaderList = leaders.filter { it >= textSec.addr && it < textSec.addr + (scanLimit - start) }
        for (i in leaderList.indices) {
            if (blocks.size >= maxBlocks) break
            val bStart = leaderList[i]
            val nextLeader = leaderList.getOrNull(i + 1) ?: (textSec.addr + (scanLimit - start))
            val bEnd = (nextLeader - 4).coerceAtLeast(bStart)
            val lastOff = start + (bEnd - textSec.addr).toInt()
            if (lastOff + 4 > scanLimit) break
            val lastInsn = buf.getInt(lastOff)
            val mnem = decodeAArch64Basic(lastInsn, bEnd)
            val edges = mutableListOf<Long>()
            when {
                lastInsn == 0xD65F03C0.toInt() || (lastInsn and 0xFFFFFC1F.toInt()) == 0xD61F0000.toInt() -> {}
                (lastInsn and 0xFC000000.toInt()) == 0x14000000 -> {
                    val imm26 = ((lastInsn and 0x03FFFFFF) shl 6) shr 4
                    edges.add(bEnd + imm26)
                }
                (lastInsn and 0xFF000010.toInt()) == 0x54000000 || (lastInsn and 0x7E000000) == 0x34000000 -> {
                    val imm19 = (((lastInsn ushr 5) and 0x7FFFF) shl 13) shr 11
                    edges.add(bEnd + imm19)
                    if (bEnd + 4 < textSec.addr + (scanLimit - start)) edges.add(bEnd + 4)
                }
                else -> {
                    if (bEnd + 4 < textSec.addr + (scanLimit - start)) edges.add(bEnd + 4)
                }
            }
            val count = (((bEnd - bStart) / 4L) + 1L).toInt().coerceAtLeast(1)
            blocks.add(ElfBasicBlock(bStart, bEnd, count, edges, mnem))
        }
        return blocks
    }


    private fun decodeArm32Basic(insn: Int, vaddr: Long): String {
        val cond = (insn ushr 28) and 0xF
        val condNames = arrayOf("EQ","NE","CS","CC","MI","PL","VS","VC","HI","LS","GE","LT","GT","LE","","NV")
        val cs = if (cond in 0..15) condNames[cond] else ""
        return when {
            insn == 0xE1A00000.toInt() || insn == 0xE320F000.toInt() -> "NOP"
            insn == 0xE12FFF1E.toInt() -> "BX LR"
            (insn and 0x0FFFFFF0) == 0x012FFF10 -> "BX$cs R${insn and 0xF}"
            (insn and 0x0F000000) == 0x0A000000 -> {
                val imm24 = ((insn and 0x00FFFFFF) shl 8) shr 6
                "B$cs 0x${(vaddr + 8 + imm24).toString(16)}"
            }
            (insn and 0x0F000000) == 0x0B000000 -> {
                val imm24 = ((insn and 0x00FFFFFF) shl 8) shr 6
                "BL$cs 0x${(vaddr + 8 + imm24).toString(16)}"
            }
            (insn and 0x0FEF0F00) == 0x03A00000 -> {
                val rd = (insn ushr 12) and 0xF
                val imm8 = insn and 0xFF
                "MOV$cs R$rd, #0x${imm8.toString(16)}"
            }
            else -> String.format(Locale.US, ".word 0x%08X", insn)
        }
    }

    fun assembleInstruction(isArm64: Boolean, asmText: String, vaddr: Long): Int? =
        SdNativeEngine.assembleInstruction(isArm64, asmText, vaddr)
            ?: if (isArm64) assembleAArch64(asmText, vaddr) else assembleArm32(asmText, vaddr)

    fun assembleArm32(asmText: String, vaddr: Long): Int? {
        val raw = asmText.trim()
        if (raw.isEmpty()) return null
        val upper = raw.uppercase(Locale.US)
        if (upper == "NOP") return 0xE320F000.toInt()
        if (upper == "RET" || upper == "BX LR") return 0xE12FFF1E.toInt()
        if (upper.startsWith(".WORD ")) return parseHexOrDecInt(upper.removePrefix(".WORD ").trim())
        if (upper.startsWith("0X")) return parseHexOrDecInt(upper)
        val movMatch = Regex("^MOV\\s+R(\\d{1,2})\\s*,\\s*#?(0X[0-9A-F]+|\\d+)$").find(upper)
        if (movMatch != null) {
            val rd = movMatch.groupValues[1].toInt()
            val imm = parseHexOrDecInt(movMatch.groupValues[2]) ?: return null
            if (rd !in 0..15 || imm !in 0..255) return null
            return 0xE3A00000.toInt() or (rd shl 12) or imm
        }
        val bMatch = Regex("^(B|BL)\\s+#?(0X[0-9A-F]+|\\d+)$").find(upper)
        if (bMatch != null) {
            val isLink = bMatch.groupValues[1] == "BL"
            val target = parseHexOrDecLong(bMatch.groupValues[2]) ?: return null
            val delta = target - (vaddr + 8L)
            if (delta % 4L != 0L) return null
            val imm24 = delta / 4L
            if (imm24 < -(1L shl 23) || imm24 >= (1L shl 23)) return null
            val op = if (isLink) 0xEB000000.toInt() else 0xEA000000.toInt()
            return op or (imm24.toInt() and 0x00FFFFFF)
        }
        return null
    }

    fun assembleAArch64(asmText: String, vaddr: Long): Int? {
        val raw = asmText.trim()
        if (raw.isEmpty()) return null
        val upper = raw.uppercase(Locale.US)
        if (upper == "NOP") return 0xD503201F.toInt()
        if (upper == "RET") return 0xD65F03C0.toInt()
        if (upper.startsWith(".WORD ")) {
            return parseHexOrDecInt(upper.removePrefix(".WORD ").trim())
        }
        if (upper.startsWith("0X")) {
            return parseHexOrDecInt(upper)
        }
        val movMatch = Regex("^(?:MOV|MOVZ)\\s+([WX])(\\d{1,2})\\s*,\\s*#?(0X[0-9A-F]+|\\d+)$").find(upper)
        if (movMatch != null) {
            val is64 = movMatch.groupValues[1] == "X"
            val rd = movMatch.groupValues[2].toInt()
            val imm = parseHexOrDecInt(movMatch.groupValues[3]) ?: return null
            if (rd !in 0..30 || imm !in 0..0xFFFF) return null
            val base = if (is64) 0xD2800000.toInt() else 0x52800000
            return base or (imm shl 5) or rd
        }
        val branchMatch = Regex("^(B|BL)\\s+#?(0X[0-9A-F]+|\\d+)$").find(upper)
        if (branchMatch != null) {
            val isLink = branchMatch.groupValues[1] == "BL"
            val target = parseHexOrDecLong(branchMatch.groupValues[2]) ?: return null
            val delta = target - vaddr
            if (delta % 4L != 0L) return null
            val imm26 = delta / 4L
            if (imm26 < -(1L shl 25) || imm26 >= (1L shl 25)) return null
            val opcode = if (isLink) 0x94000000.toInt() else 0x14000000
            return opcode or (imm26.toInt() and 0x03FFFFFF)
        }
        return null
    }

    private fun parseHexOrDecInt(token: String): Int? =
        parseHexOrDecLong(token)?.let { if (it in Int.MIN_VALUE..0xFFFFFFFFL) it.toInt() else null }

    private fun parseHexOrDecLong(token: String): Long? {
        val t = token.trim().uppercase(Locale.US)
        return runCatching {
            if (t.startsWith("0X")) t.removePrefix("0X").toLong(16) else t.toLong(10)
        }.getOrNull()
    }

    fun patchTextInstruction(soFile: File, vaddr: Long, newInsn: Int): String {
        val info = parse(soFile)
        val textSec = info.sections.firstOrNull { it.name == ".text" }
            ?: throw IllegalStateException("未找到 .text 节区")
        require(vaddr >= textSec.addr && vaddr + 4 <= textSec.addr + textSec.size) {
            "地址 0x${vaddr.toString(16)} 超出 .text 范围 [0x${textSec.addr.toString(16)}..0x${(textSec.addr + textSec.size).toString(16)})"
        }
        require((vaddr - textSec.addr) % 4L == 0L) { "AArch64 指令地址必须 4 字节对齐" }
        val fileOffset = textSec.offset + (vaddr - textSec.addr)
        val bakFile = File("${soFile.absolutePath}.bak")
        if (!bakFile.exists()) {
            soFile.copyTo(bakFile, overwrite = false)
        }
        val order = if (info.header.isLittleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val oldBytes = ByteArray(4)
        java.io.RandomAccessFile(soFile, "rw").use { raf ->
            raf.seek(fileOffset)
            raf.readFully(oldBytes)
            val newBytes = ByteBuffer.allocate(4).order(order).putInt(newInsn).array()
            raf.seek(fileOffset)
            raf.write(newBytes)
        }
        val oldInsn = ByteBuffer.wrap(oldBytes).order(order).int
        return String.format(
            Locale.US,
            "已修改 0x%08X (文件偏移 0x%X): 0x%08X -> 0x%08X (备份: %s)",
            vaddr, fileOffset, oldInsn, newInsn, bakFile.name
        )
    }

    private fun extractAArch64Xrefs(
        bytes: ByteArray,
        buf: ByteBuffer,
        textSec: ElfSection,
        symbols: List<ElfSymbol>,
        strings: List<ElfStringEntry>,
        maxXrefs: Int = 500
    ): List<ElfXref> {
        val symByAddr = symbols.filter { it.value > 0 && it.name.isNotBlank() }.associateBy { it.value }
        val strByOffset = strings.associateBy { it.offset }
        val out = mutableListOf<ElfXref>()
        val start = textSec.offset.toInt().coerceAtLeast(0)
        val end = (textSec.offset + textSec.size).toInt().coerceAtMost(bytes.size)
        val pageRegs = LongArray(32) { -1L }
        var pos = start
        while (pos + 4 <= end && out.size < maxXrefs) {
            val vaddr = textSec.addr + (pos - start)
            val insn = buf.getInt(pos)
            if ((insn and 0xFC000000.toInt()) == 0x94000000.toInt()) {
                val imm26 = ((insn and 0x03FFFFFF) shl 6) shr 4
                val target = vaddr + imm26
                val label = symByAddr[target]?.name ?: "sub_${target.toString(16)}"
                out.add(ElfXref(vaddr, "BL", target, label))
            } else if ((insn and 0x9F000000.toInt()) == 0x90000000.toInt()) {
                val rd = insn and 0x1F
                val immlo = (insn ushr 29) and 0x3
                val immhi = (insn ushr 5) and 0x7FFFF
                val imm = (((immhi shl 2) or immlo) shl 11) shr 11
                pageRegs[rd] = (vaddr and -4096L) + (imm.toLong() shl 12)
            } else if ((insn and 0x7F800000) == 0x11000000) {
                val rd = insn and 0x1F
                val rn = (insn ushr 5) and 0x1F
                val imm12 = (insn ushr 10) and 0xFFF
                if (pageRegs[rn] >= 0) {
                    val target = pageRegs[rn] + imm12
                    val strMatch = strByOffset[target]?.value
                    if (strMatch != null) {
                        out.add(ElfXref(vaddr, "STR", target, strMatch.take(60)))
                    }
                    pageRegs[rd] = -1L
                }
            }
            pos += 4
        }
        return out
    }

    private fun readCString(bytes: ByteArray, secOffset: Long, secSize: Long, strIdx: Int): String {
        if (strIdx < 0) return ""
        val start = (secOffset + strIdx).toInt()
        val limit = (secOffset + secSize).toInt().coerceAtMost(bytes.size)
        if (start < 0 || start >= limit) return ""
        var end = start
        while (end < limit && bytes[end] != 0.toByte()) end++
        return String(bytes, start, end - start, Charsets.UTF_8)
    }

    private fun extractStrings(
        bytes: ByteArray,
        secName: String,
        secOffset: Long,
        secSize: Long,
        out: MutableList<ElfStringEntry>,
        limit: Int
    ) {
        val start = secOffset.toInt().coerceAtLeast(0)
        val end = (secOffset + secSize).toInt().coerceAtMost(bytes.size)
        val sb = StringBuilder()
        var strStart = start
        for (i in start until end) {
            if (out.size >= limit) break
            val b = bytes[i].toInt() and 0xFF
            if (b in 0x20..0x7E) {
                if (sb.isEmpty()) strStart = i
                sb.append(b.toChar())
            } else {
                if (sb.length >= 4) {
                    out.add(ElfStringEntry(secName, strStart.toLong(), sb.toString()))
                }
                sb.setLength(0)
            }
        }
        if (sb.length >= 4 && out.size < limit) {
            out.add(ElfStringEntry(secName, strStart.toLong(), sb.toString()))
        }
    }

    private fun elfTypeName(t: Int) = when (t) {
        1 -> "ET_REL (可重定位)"
        2 -> "ET_EXEC (可执行文件)"
        3 -> "ET_DYN (动态共享库 .so)"
        4 -> "ET_CORE (Core Dump)"
        else -> "TYPE_$t"
    }

    private fun machineName(m: Int) = when (m) {
        3 -> "x86 (32-bit)"
        40 -> "ARM (armeabi-v7a)"
        62 -> "x86_64"
        183 -> "AArch64 (arm64-v8a)"
        243 -> "RISC-V"
        else -> "EM_$m"
    }

    private fun phTypeName(t: Int) = when (t) {
        1 -> "LOAD"
        2 -> "DYNAMIC"
        3 -> "INTERP"
        4 -> "NOTE"
        6 -> "PHDR"
        7 -> "TLS"
        0x6474e550 -> "GNU_EH_FRAME"
        0x6474e551 -> "GNU_STACK"
        0x6474e552 -> "GNU_RELRO"
        else -> "0x${t.toString(16)}"
    }

    private fun phFlagsStr(f: Int) = buildString {
        if ((f and 4) != 0) append('R')
        if ((f and 2) != 0) append('W')
        if ((f and 1) != 0) append('X')
    }.ifEmpty { "-" }

    private fun shTypeName(t: Int) = when (t) {
        0 -> "NULL"
        1 -> "PROGBITS"
        2 -> "SYMTAB"
        3 -> "STRTAB"
        4 -> "RELA"
        5 -> "HASH"
        6 -> "DYNAMIC"
        7 -> "NOTE"
        8 -> "NOBITS"
        9 -> "REL"
        11 -> "DYNSYM"
        14 -> "INIT_ARRAY"
        15 -> "FINI_ARRAY"
        else -> "0x${t.toString(16)}"
    }

    private fun shFlagsStr(f: Long) = buildString {
        if ((f and 1L) != 0L) append('W')
        if ((f and 2L) != 0L) append('A')
        if ((f and 4L) != 0L) append('X')
    }.ifEmpty { "-" }

    private fun symBindName(b: Int) = when (b) {
        0 -> "LOCAL"
        1 -> "GLOBAL"
        2 -> "WEAK"
        else -> "B$b"
    }

    private fun symTypeName(t: Int) = when (t) {
        0 -> "NOTYPE"
        1 -> "OBJECT"
        2 -> "FUNC"
        3 -> "SECTION"
        4 -> "FILE"
        else -> "T$t"
    }
}
