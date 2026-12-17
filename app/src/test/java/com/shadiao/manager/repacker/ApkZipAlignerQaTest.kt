package com.shadiao.manager.repacker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkZipAlignerQaTest {
    @Test
    fun alignedStoredEntriesHaveValidExtraFieldsAndOffsets() {
        val dir = Files.createTempDirectory("zipalign_qa").toFile()
        try {
            val input = File(dir, "in.apk")
            val output = File(dir, "out.apk")
            ZipOutputStream(input.outputStream()).use { zip ->
                addStored(zip, "resources.arsc", ByteArray(97) { it.toByte() })
                addStored(zip, "lib/arm64-v8a/libsample.so", ByteArray(8193) { (it % 127).toByte() })
            }
            ApkZipAligner().alignZip(input, output)
            val bytes = output.readBytes()
            val entries = readCentralEntries(bytes)
            assertEquals(2, entries.size)
            entries.forEach { (name, localOffset, expectedAlignment) ->
                val nameLength = u16(bytes, localOffset + 26)
                val extraLength = u16(bytes, localOffset + 28)
                val dataOffset = localOffset + 30 + nameLength + extraLength
                assertEquals("$name alignment", 0, dataOffset % expectedAlignment)
                var cursor = localOffset + 30 + nameLength
                val end = cursor + extraLength
                var found = false
                while (cursor + 4 <= end) {
                    val id = u16(bytes, cursor)
                    val len = u16(bytes, cursor + 2)
                    assertTrue("extra field must not overrun", cursor + 4 + len <= end)
                    if (id == 0xd935) found = true
                    cursor += 4 + len
                }
                assertEquals("$name extra fields must end exactly", end, cursor)
                if (extraLength > 0) assertTrue("$name alignment header", found)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun addStored(zip: ZipOutputStream, name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }.value
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = data.size.toLong()
            compressedSize = data.size.toLong()
            this.crc = crc
        }
        zip.putNextEntry(entry)
        zip.write(data)
        zip.closeEntry()
    }

    private fun readCentralEntries(bytes: ByteArray): List<Triple<String, Int, Int>> {
        val out = mutableListOf<Triple<String, Int, Int>>()
        var i = 0
        while (i + 46 <= bytes.size) {
            if (u32(bytes, i) == 0x02014b50L) {
                val nameLen = u16(bytes, i + 28)
                val extraLen = u16(bytes, i + 30)
                val commentLen = u16(bytes, i + 32)
                val name = bytes.copyOfRange(i + 46, i + 46 + nameLen).toString(Charsets.UTF_8)
                val localOffset = u32(bytes, i + 42).toInt()
                val align = if (name.endsWith(".so")) 4096 else 4
                out += Triple(name, localOffset, align)
                i += 46 + nameLen + extraLen + commentLen
            } else {
                i++
            }
        }
        return out
    }

    private fun u16(data: ByteArray, at: Int): Int =
        (data[at].toInt() and 0xff) or ((data[at + 1].toInt() and 0xff) shl 8)

    private fun u32(data: ByteArray, at: Int): Long =
        (u16(data, at).toLong()) or (u16(data, at + 2).toLong() shl 16)
}
