package com.shadiao.manager.repacker

import java.io.File
import java.security.MessageDigest
import java.util.zip.Adler32

/**
 * DEX 修复工具：校验并修复 DEX 头部 magic、file_size、SHA-1 signature、Adler32 checksum，
 * 并清理文件尾部的无效冗余数据块。
 */
object DexRepairHelper {

    data class RepairResult(
        val originalSize: Int,
        val repairedSize: Int,
        val fixedFileSize: Boolean,
        val fixedSignature: Boolean,
        val fixedChecksum: Boolean,
        val trimmedTrailingBytes: Int
    )

    fun repairDexFile(inputDex: File, outputDex: File): RepairResult {
        val raw = inputDex.readBytes()
        require(raw.size >= 112) { "DEX 文件过小（${raw.size} B），无法识别 DEX 头" }
        require(
            raw[0] == 'd'.code.toByte() &&
                raw[1] == 'e'.code.toByte() &&
                raw[2] == 'x'.code.toByte() &&
                raw[3] == '\n'.code.toByte()
        ) { "不是有效的 DEX 文件（Magic 头部不匹配）" }

        val origSize = raw.size
        val declaredSize = readIntLe(raw, 32)
        val effectiveSize = if (declaredSize in 112..raw.size) declaredSize else raw.size
        val trimmed = (raw.size - effectiveSize).coerceAtLeast(0)
        val data = raw.copyOf(effectiveSize)

        var fixedSize = false
        if (declaredSize != effectiveSize) {
            writeIntLe(data, 32, effectiveSize)
            fixedSize = true
        }

        // Recalculate SHA-1 signature over bytes [32 .. effectiveSize)
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(data, 32, effectiveSize - 32)
        val newSig = sha1.digest()
        var fixedSig = false
        for (i in 0 until 20) {
            if (data[12 + i] != newSig[i]) {
                data[12 + i] = newSig[i]
                fixedSig = true
            }
        }

        // Recalculate Adler32 checksum over bytes [12 .. effectiveSize)
        val adler = Adler32()
        adler.update(data, 12, effectiveSize - 12)
        val newChecksum = adler.value.toInt()
        val oldChecksum = readIntLe(data, 8)
        val fixedCsum = oldChecksum != newChecksum
        if (fixedCsum) {
            writeIntLe(data, 8, newChecksum)
        }

        outputDex.parentFile?.mkdirs()
        outputDex.writeBytes(data)

        return RepairResult(
            originalSize = origSize,
            repairedSize = effectiveSize,
            fixedFileSize = fixedSize,
            fixedSignature = fixedSig,
            fixedChecksum = fixedCsum,
            trimmedTrailingBytes = trimmed
        )
    }

    private fun readIntLe(b: ByteArray, off: Int): Int {
        return (b[off].toInt() and 0xff) or
            ((b[off + 1].toInt() and 0xff) shl 8) or
            ((b[off + 2].toInt() and 0xff) shl 16) or
            ((b[off + 3].toInt() and 0xff) shl 24)
    }

    private fun writeIntLe(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xff).toByte()
        b[off + 1] = ((v ushr 8) and 0xff).toByte()
        b[off + 2] = ((v ushr 16) and 0xff).toByte()
        b[off + 3] = ((v ushr 24) and 0xff).toByte()
    }
}
