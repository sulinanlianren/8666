package com.shadiao.manager.repacker

import com.shadiao.manager.tools.SdNativeEngine

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Streaming APK ZIP writer. It removes stale v1 signature files, applies valid
 * ZIP extra-field padding for Android alignment, and never buffers whole entries.
 */
class ApkZipAligner {

    fun repackAndAlign(
        sourceApk: File,
        alignedOutApk: File,
        replacements: Map<String, File> = emptyMap(),
        removedEntries: Set<String> = emptySet()
    ) {
        require(sourceApk.isFile) { "源 APK 不存在：${sourceApk.absolutePath}" }
        require(sourceApk.canonicalFile != alignedOutApk.canonicalFile) { "输出文件不能覆盖源 APK" }
        alignedOutApk.parentFile?.mkdirs()
        val fastOk = SdNativeEngine.repackZipFast(
            srcZipPath = sourceApk.absolutePath,
            dstZipPath = alignedOutApk.absolutePath,
            replacements = replacements,
            removedEntries = removedEntries,
            stripApkV1Sig = true
        )
        if (!fastOk) {
            writeAligned(sourceApk, alignedOutApk, replacements, removedEntries)
        }
        require(alignedOutApk.isFile && alignedOutApk.length() > 0L) { "ZIP 重打包输出为空" }
    }

    fun alignZip(inputZip: File, outputZip: File) {
        repackAndAlign(inputZip, outputZip)
    }

    private fun writeAligned(
        sourceApk: File,
        outputApk: File,
        replacements: Map<String, File>,
        removedEntries: Set<String>
    ) {
        val replaced = HashSet<String>()
        ZipFile(sourceApk).use { input ->
            val countOut = CountingOutputStream(BufferedOutputStream(FileOutputStream(outputApk)))
            ZipOutputStream(countOut).use { output ->
                val entries = input.entries()
                while (entries.hasMoreElements()) {
                    val src = entries.nextElement()
                    val name = src.name
                    if (isSignatureFile(name) || name in removedEntries) continue
                    val replacement = replacements[name]
                    if (replacement != null) {
                        require(replacement.isFile) { "替换文件不存在：${replacement.absolutePath}" }
                        replaced.add(name)
                        writeFileEntry(output, countOut, name, replacement, src.time, src.comment,
                            forceStored = shouldStoreUncompressed(name, src.method))
                    } else if (src.isDirectory) {
                        val entry = ZipEntry(name).apply { time = src.time; comment = src.comment }
                        output.putNextEntry(entry)
                        output.closeEntry()
                    } else {
                        writeStreamEntry(output, countOut, name, input.getInputStream(src), src.time, src.comment,
                            forceStored = shouldStoreUncompressed(name, src.method),
                            knownSize = src.size, knownCrc = src.crc)
                    }
                }
                for ((name, file) in replacements) {
                    if (name !in replaced && name !in removedEntries) {
                        require(file.isFile) { "新增文件不存在：${file.absolutePath}" }
                        writeFileEntry(output, countOut, name, file, -1L, null,
                            forceStored = shouldStoreUncompressed(name, ZipEntry.DEFLATED))
                    }
                }
                output.finish()
            }
        }
    }

    private fun writeFileEntry(
        output: ZipOutputStream,
        counter: CountingOutputStream,
        name: String,
        file: File,
        time: Long,
        comment: String?,
        forceStored: Boolean
    ) {
        val crc = if (forceStored) crc32(file) else -1L
        FileInputStream(file).use { input ->
            writeStreamEntry(output, counter, name, input, time, comment, forceStored,
                knownSize = file.length(), knownCrc = crc)
        }
    }

    private fun writeStreamEntry(
        output: ZipOutputStream,
        counter: CountingOutputStream,
        name: String,
        input: InputStream,
        time: Long,
        comment: String?,
        forceStored: Boolean,
        knownSize: Long,
        knownCrc: Long
    ) {
        input.use { source ->
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val entry = ZipEntry(name).apply {
                if (time >= 0L) this.time = time
                this.comment = comment
            }
            if (forceStored) {
                require(knownSize >= 0L && knownCrc >= 0L) { "STORED 条目缺少 size/CRC：$name" }
                entry.method = ZipEntry.STORED
                entry.size = knownSize
                entry.compressedSize = knownSize
                entry.crc = knownCrc
                entry.extra = alignmentExtra(counter.count + 30L + nameBytes.size, alignmentFor(name))
            } else {
                entry.method = ZipEntry.DEFLATED
            }
            output.putNextEntry(entry)
            source.copyTo(output, DEFAULT_BUFFER_SIZE)
            output.closeEntry()
        }
    }

    private fun alignmentExtra(dataOffsetWithoutExtra: Long, alignment: Int): ByteArray? {
        val remainder = (dataOffsetWithoutExtra % alignment).toInt()
        var total = if (remainder == 0) 0 else alignment - remainder
        if (total == 0) return null
        // Each ZIP extra field needs a 4-byte header. If the required padding is
        // 1..3 bytes, add another complete alignment block to make a valid TLV.
        if (total < 4) total += alignment
        val payloadLength = total - 4
        require(payloadLength <= 0xffff) { "对齐扩展字段长度超限" }
        return ByteArray(total).apply {
            this[0] = 0x35.toByte() // 0xd935, Android alignment extra field
            this[1] = 0xd9.toByte()
            this[2] = (payloadLength and 0xff).toByte()
            this[3] = ((payloadLength ushr 8) and 0xff).toByte()
        }
    }

    private fun alignmentFor(name: String): Int = if (name.endsWith(".so", true)) 4096 else 4

    private fun shouldStoreUncompressed(name: String, originalMethod: Int): Boolean {
        return name == "resources.arsc" || name.endsWith(".so", true) || name.endsWith(".apk", true) || originalMethod == ZipEntry.STORED
    }

    private fun crc32(file: File): Long {
        val crc = CRC32()
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                crc.update(buffer, 0, read)
            }
        }
        return crc.value
    }

    private fun isSignatureFile(name: String): Boolean {
        if (!name.startsWith("META-INF/", ignoreCase = true)) return false
        val upper = name.uppercase()
        return upper == "META-INF/MANIFEST.MF" || upper.endsWith(".SF") ||
            upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC")
    }

    private class CountingOutputStream(output: OutputStream) : FilterOutputStream(output) {
        var count: Long = 0L
            private set
        override fun write(b: Int) {
            out.write(b)
            count++
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }
    }
}
