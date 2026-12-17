package com.shadiao.manager.browser

import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import com.shadiao.manager.tools.SdNativeEngine
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

enum class ArchiveFormat(val ext: String, val label: String) {
    ZIP("zip", "ZIP (通用标准)"),
    SEVEN_Z("7z", "7Z (LZMA2 高压缩比)"),
    TAR("tar", "TAR (仅归档)"),
    TAR_GZ("tar.gz", "TAR.GZ (Linux 通用)"),
    TAR_BZ2("tar.bz2", "TAR.BZ2 (高压缩)"),
    TAR_XZ("tar.xz", "TAR.XZ (极限压缩)"),
    TAR_ZST("tar.zst", "TAR.ZST (极速高压缩)")
}

data class ArchiveEntryMeta(
    val path: String,
    val isDirectory: Boolean,
    val size: Long
)

/**
 * Multi-format archive engine (#3):
 * Supports listing, browsing, single-entry reading, full extraction (with Zip-Slip protection),
 * high-ratio compression (7z/ZIP/TAR/GZ/BZ2/XZ/Zstd), and split-volume (.001/.002...) pack & extract.
 */
object MultiArchiveEngine {

    fun isMultiArchive(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        return lower.endsWith(".7z") ||
            lower.endsWith(".tar") ||
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") || lower.endsWith(".gz") ||
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") || lower.endsWith(".bz2") ||
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") || lower.endsWith(".xz") ||
            lower.endsWith(".tar.zst") || lower.endsWith(".tzst") || lower.endsWith(".zst") ||
            lower.endsWith(".001")
    }

    fun isStandardZip(fileName: String): Boolean {
        val lower = fileName.lowercase(Locale.ROOT)
        return lower.endsWith(".zip") || lower.endsWith(".apk") || lower.endsWith(".jar") ||
            lower.endsWith(".aar") || lower.endsWith(".apks") || lower.endsWith(".xapk") ||
            lower.endsWith(".apkm") || lower.endsWith(".war") || lower.endsWith(".ear")
    }

    fun listEntries(archiveFile: File): List<ArchiveEntryMeta> {
        val lower = archiveFile.name.lowercase(Locale.ROOT)
        if (isStandardZip(lower)) {
            SdNativeEngine.listZipEntries(archiveFile.absolutePath)?.let { nativeList ->
                return nativeList.map { e ->
                    ArchiveEntryMeta(e.path.trimStart('/'), e.isDirectory, e.uncompressedSize.coerceAtLeast(0L))
                }
            }
            val out = mutableListOf<ArchiveEntryMeta>()
            ZipFile(archiveFile).use { z ->
                val en = z.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    out.add(ArchiveEntryMeta(e.name.trimStart('/'), e.isDirectory, e.size.coerceAtLeast(0L)))
                }
            }
            return out
        }
        if (lower.endsWith(".7z")) {
            val out = mutableListOf<ArchiveEntryMeta>()
            SevenZFile.builder().setFile(archiveFile).get().use { sz ->
                var entry: SevenZArchiveEntry? = sz.nextEntry
                while (entry != null) {
                    out.add(ArchiveEntryMeta(entry.name.trimStart('/'), entry.isDirectory, entry.size.coerceAtLeast(0L)))
                    entry = sz.nextEntry
                }
            }
            return out
        }
        if (isTarLike(lower)) {
            val out = mutableListOf<ArchiveEntryMeta>()
            openTarInputStream(archiveFile, lower).use { tis ->
                var entry: ArchiveEntry? = tis.nextEntry
                while (entry != null) {
                    out.add(ArchiveEntryMeta(entry.name.trimStart('/'), entry.isDirectory, entry.size.coerceAtLeast(0L)))
                    entry = tis.nextEntry
                }
            }
            return out
        }
        if (isSingleCompressed(lower)) {
            val innerName = singleInnerName(archiveFile.name)
            return listOf(ArchiveEntryMeta(innerName, false, archiveFile.length()))
        }
        return emptyList()
    }

    fun listDirectory(archiveFile: File, currentDir: String = ""): List<ApkEntry> {
        val prefix = currentDir.trim('/').let { if (it.isEmpty()) "" else "$it/" }
        val dirs = linkedSetOf<String>()
        val files = mutableListOf<ApkEntry>()

        for (meta in listEntries(archiveFile)) {
            val rawName = meta.path.trim('/')
            if (rawName.isEmpty() || !rawName.startsWith(prefix)) continue
            val rest = rawName.removePrefix(prefix)
            if (rest.isEmpty()) continue
            val slash = rest.indexOf('/')
            if (slash >= 0) {
                dirs.add(rest.substring(0, slash))
            } else if (meta.isDirectory) {
                dirs.add(rest)
            } else {
                files.add(
                    ApkEntry(
                        name = rest,
                        fullPath = rawName,
                        isDirectory = false,
                        size = meta.size,
                        type = classifyEntry(rest)
                    )
                )
            }
        }
        val dirEntries = dirs.sortedBy { it.lowercase(Locale.ROOT) }.map { d ->
            ApkEntry(name = d, fullPath = "$prefix$d/", isDirectory = true, size = 0L, type = EntryType.DIRECTORY)
        }
        return dirEntries + files.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    fun readEntryBytes(archiveFile: File, entryPath: String): ByteArray {
        val target = entryPath.trim('/')
        val lower = archiveFile.name.lowercase(Locale.ROOT)
        if (isStandardZip(lower)) {
            ZipFile(archiveFile).use { z ->
                val e = z.getEntry(entryPath) ?: z.getEntry(target) ?: error("找不到条目：$entryPath")
                return z.getInputStream(e).use { it.readBytes() }
            }
        }
        if (lower.endsWith(".7z")) {
            SevenZFile.builder().setFile(archiveFile).get().use { sz ->
                var entry: SevenZArchiveEntry? = sz.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.trim('/') == target) {
                        val baos = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (true) {
                            val r = sz.read(buf)
                            if (r <= 0) break
                            baos.write(buf, 0, r)
                        }
                        return baos.toByteArray()
                    }
                    entry = sz.nextEntry
                }
            }
            error("7z 中找不到条目：$entryPath")
        }
        if (isTarLike(lower)) {
            openTarInputStream(archiveFile, lower).use { tis ->
                var entry: ArchiveEntry? = tis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.name.trim('/') == target) {
                        return tis.readBytes()
                    }
                    entry = tis.nextEntry
                }
            }
            error("TAR 中找不到条目：$entryPath")
        }
        if (isSingleCompressed(lower)) {
            openSingleDecompressor(archiveFile, lower).use { return it.readBytes() }
        }
        error("不支持的压缩格式：${archiveFile.name}")
    }

    fun extractAll(
        archiveFile: File,
        destDir: File,
        onProgress: ((done: Int, total: Int, currentName: String) -> Unit)? = null
    ): Int {
        destDir.mkdirs()
        val lower = archiveFile.name.lowercase(Locale.ROOT)
        if (lower.endsWith(".001")) {
            return mergeAndExtractSplit(archiveFile, destDir, onProgress)
        }
        var count = 0
        if (isStandardZip(lower)) {
            ZipFile(archiveFile).use { z ->
                val total = z.size().coerceAtLeast(1)
                val en = z.entries()
                var lastReport = 0L
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    val out = safeTargetFile(destDir, e.name)
                    if (e.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        z.getInputStream(e).use { inp -> out.outputStream().use { inp.copyTo(it) } }
                        count++
                        val now = System.currentTimeMillis()
                        if (onProgress != null && (count == 1 || count == total || count % 20 == 0 || now - lastReport >= 80L)) {
                            lastReport = now
                            onProgress(count, total, e.name)
                        }
                    }
                }
                onProgress?.invoke(count, count.coerceAtLeast(1), "")
            }
            return count
        }
        if (lower.endsWith(".7z")) {
            SevenZFile.builder().setFile(archiveFile).get().use { sz ->
                val buf = ByteArray(8192)
                var entry: SevenZArchiveEntry? = sz.nextEntry
                var lastReport = 0L
                while (entry != null) {
                    val out = safeTargetFile(destDir, entry.name)
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { fos ->
                            while (true) {
                                val r = sz.read(buf)
                                if (r <= 0) break
                                fos.write(buf, 0, r)
                            }
                        }
                        count++
                        val now = System.currentTimeMillis()
                        if (onProgress != null && (count == 1 || count % 15 == 0 || now - lastReport >= 80L)) {
                            lastReport = now
                            onProgress(count, 0, entry.name)
                        }
                    }
                    entry = sz.nextEntry
                }
                onProgress?.invoke(count, count.coerceAtLeast(1), "")
            }
            return count
        }
        if (isTarLike(lower)) {
            openTarInputStream(archiveFile, lower).use { tis ->
                var entry: ArchiveEntry? = tis.nextEntry
                var lastReport = 0L
                while (entry != null) {
                    val out = safeTargetFile(destDir, entry.name)
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { tis.copyTo(it) }
                        count++
                        val now = System.currentTimeMillis()
                        if (onProgress != null && (count == 1 || count % 15 == 0 || now - lastReport >= 80L)) {
                            lastReport = now
                            onProgress(count, 0, entry.name)
                        }
                    }
                    entry = tis.nextEntry
                }
                onProgress?.invoke(count, count.coerceAtLeast(1), "")
            }
            return count
        }
        if (isSingleCompressed(lower)) {
            val out = safeTargetFile(destDir, singleInnerName(archiveFile.name))
            out.parentFile?.mkdirs()
            onProgress?.invoke(0, 1, out.name)
            openSingleDecompressor(archiveFile, lower).use { inp -> out.outputStream().use { inp.copyTo(it) } }
            onProgress?.invoke(1, 1, out.name)
            return 1
        }
        error("不支持的压缩格式：${archiveFile.name}")
    }

    fun mergeAndExtractSplit(
        firstPart: File,
        destDir: File,
        onProgress: ((done: Int, total: Int, currentName: String) -> Unit)? = null
    ): Int {
        val baseName = firstPart.name.removeSuffix(".001")
        val parent = firstPart.parentFile ?: error("无效的分卷目录")
        val parts = mutableListOf<File>()
        var idx = 1
        while (true) {
            val part = File(parent, "%s.%03d".format(Locale.ROOT, baseName, idx))
            if (!part.isFile) break
            parts.add(part)
            idx++
        }
        require(parts.isNotEmpty()) { "未找到分卷文件" }

        val merged = File(destDir, baseName)
        destDir.mkdirs()
        merged.outputStream().buffered().use { out ->
            for (part in parts) {
                part.inputStream().buffered().use { it.copyTo(out) }
            }
        }
        return if (isStandardZip(baseName) || isMultiArchive(baseName)) {
            val subDest = File(destDir, baseName.substringBefore('.'))
            val count = extractAll(merged, subDest, onProgress)
            merged.delete()
            count
        } else {
            1
        }
    }

    fun compress(
        sources: List<File>,
        outputArchive: File,
        format: ArchiveFormat,
        splitSizeBytes: Long = 0L,
        onProgress: ((done: Int, total: Int, currentName: String) -> Unit)? = null
    ): List<File> {
        require(sources.isNotEmpty()) { "请至少选择一个文件或文件夹" }
        outputArchive.parentFile?.mkdirs()

        val targetFile = if (splitSizeBytes > 0L) {
            File(outputArchive.parentFile, "${outputArchive.name}.tmp_full")
        } else {
            outputArchive
        }
        if (targetFile.exists()) targetFile.delete()

        val flatFiles = collectFiles(sources)
        val totalCount = flatFiles.size.coerceAtLeast(1)
        var doneCount = 0
        var lastEmitMs = 0L
        fun report(name: String, force: Boolean = false) {
            if (onProgress == null) return
            val now = System.currentTimeMillis()
            if (force || doneCount == 1 || doneCount >= totalCount || now - lastEmitMs >= 80L) {
                lastEmitMs = now
                onProgress(doneCount, totalCount, name)
            }
        }
        when (format) {
            ArchiveFormat.ZIP -> {
                ZipOutputStream(BufferedOutputStream(targetFile.outputStream())).use { zos ->
                    zos.setLevel(Deflater.BEST_COMPRESSION)
                    for ((rel, file) in flatFiles) {
                        doneCount++
                        report(rel)
                        if (file.isDirectory) {
                            zos.putNextEntry(ZipEntry("$rel/"))
                            zos.closeEntry()
                        } else {
                            zos.putNextEntry(ZipEntry(rel))
                            file.inputStream().buffered().use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }
                }
            }
            ArchiveFormat.SEVEN_Z -> {
                SevenZOutputFile(targetFile).use { szOut ->
                    szOut.setContentCompression(SevenZMethod.LZMA2)
                    for ((rel, file) in flatFiles) {
                        doneCount++
                        report(rel)
                        val entry = szOut.createArchiveEntry(file, if (file.isDirectory) "$rel/" else rel)
                        szOut.putArchiveEntry(entry)
                        if (file.isFile) {
                            file.inputStream().buffered().use { inp ->
                                val buf = ByteArray(8192)
                                while (true) {
                                    val r = inp.read(buf)
                                    if (r <= 0) break
                                    szOut.write(buf, 0, r)
                                }
                            }
                        }
                        szOut.closeArchiveEntry()
                    }
                }
            }
            ArchiveFormat.TAR,
            ArchiveFormat.TAR_GZ,
            ArchiveFormat.TAR_BZ2,
            ArchiveFormat.TAR_XZ,
            ArchiveFormat.TAR_ZST -> {
                val baseStream: OutputStream = BufferedOutputStream(targetFile.outputStream())
                val compressedStream: OutputStream = when (format) {
                    ArchiveFormat.TAR -> baseStream
                    ArchiveFormat.TAR_GZ -> GzipCompressorOutputStream(baseStream)
                    ArchiveFormat.TAR_BZ2 -> BZip2CompressorOutputStream(baseStream)
                    ArchiveFormat.TAR_XZ -> XZCompressorOutputStream(baseStream)
                    ArchiveFormat.TAR_ZST -> ZstdCompressorOutputStream(baseStream)
                    else -> baseStream
                }
                TarArchiveOutputStream(compressedStream).use { tos ->
                    tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    tos.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                    for ((rel, file) in flatFiles) {
                        doneCount++
                        report(rel)
                        val entry = TarArchiveEntry(file, if (file.isDirectory) "$rel/" else rel)
                        tos.putArchiveEntry(entry)
                        if (file.isFile) {
                            file.inputStream().buffered().use { it.copyTo(tos) }
                        }
                        tos.closeArchiveEntry()
                    }
                    tos.finish()
                }
            }
        }

        if (splitSizeBytes <= 0L) {
            return listOf(targetFile)
        }

        val parts = mutableListOf<File>()
        val buf = ByteArray(64 * 1024)
        targetFile.inputStream().buffered().use { inp ->
            var partIdx = 1
            while (true) {
                var written = 0L
                val firstByte = inp.read()
                if (firstByte < 0) break
                val partFile = File(outputArchive.parentFile, "%s.%03d".format(Locale.ROOT, outputArchive.name, partIdx))
                partFile.outputStream().buffered().use { out ->
                    out.write(firstByte)
                    written = 1L
                    while (written < splitSizeBytes) {
                        val toRead = minOf(buf.size.toLong(), splitSizeBytes - written).toInt()
                        val r = inp.read(buf, 0, toRead)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                        written += r
                    }
                }
                parts.add(partFile)
                partIdx++
            }
        }
        targetFile.delete()
        return parts
    }

    private fun collectFiles(sources: List<File>): List<Pair<String, File>> {
        val out = mutableListOf<Pair<String, File>>()
        for (src in sources) {
            if (src.isFile) {
                out.add(src.name to src)
            } else if (src.isDirectory) {
                val rootName = src.name
                out.add(rootName to src)
                src.walkTopDown().forEach { f ->
                    if (f != src) {
                        val rel = "$rootName/" + f.relativeTo(src).invariantSeparatorsPath
                        out.add(rel to f)
                    }
                }
            }
        }
        return out
    }

    private fun safeTargetFile(destDir: File, entryName: String): File {
        val clean = entryName.trimStart('/')
        val target = File(destDir, clean)
        val canonicalDest = destDir.canonicalPath
        val canonicalTarget = target.canonicalPath
        require(canonicalTarget == canonicalDest || canonicalTarget.startsWith(canonicalDest + File.separator)) {
            "非法压缩包路径（Zip-Slip 拦截）：$entryName"
        }
        return target
    }

    private fun isTarLike(lower: String): Boolean {
        return lower.endsWith(".tar") ||
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") ||
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") ||
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") ||
            lower.endsWith(".tar.zst") || lower.endsWith(".tzst")
    }

    private fun isSingleCompressed(lower: String): Boolean {
        return !isTarLike(lower) && (
            lower.endsWith(".gz") || lower.endsWith(".bz2") || lower.endsWith(".xz") || lower.endsWith(".zst")
        )
    }

    private fun singleInnerName(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else "${name}_decompressed"
    }

    private fun openTarInputStream(file: File, lower: String): ArchiveInputStream<*> {
        val bis = BufferedInputStream(file.inputStream())
        val wrapped: InputStream = when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> GzipCompressorInputStream(bis)
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") -> BZip2CompressorInputStream(bis)
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> XZCompressorInputStream(bis)
            lower.endsWith(".tar.zst") || lower.endsWith(".tzst") -> ZstdCompressorInputStream(bis)
            else -> bis
        }
        return TarArchiveInputStream(wrapped)
    }

    private fun openSingleDecompressor(file: File, lower: String): InputStream {
        val bis = BufferedInputStream(file.inputStream())
        return when {
            lower.endsWith(".gz") -> GzipCompressorInputStream(bis)
            lower.endsWith(".bz2") -> BZip2CompressorInputStream(bis)
            lower.endsWith(".xz") -> XZCompressorInputStream(bis)
            lower.endsWith(".zst") -> ZstdCompressorInputStream(bis)
            else -> bis
        }
    }

    private fun classifyEntry(fileName: String): EntryType {
        val lower = fileName.lowercase(Locale.ROOT)
        return when {
            lower == "androidmanifest.xml" -> EntryType.XML
            lower.endsWith(".xml") -> EntryType.XML
            lower == "resources.arsc" -> EntryType.ARSC
            lower.endsWith(".dex") -> EntryType.DEX
            lower.endsWith(".so") -> EntryType.SO
            lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".webp") || lower.endsWith(".gif") -> EntryType.IMAGE
            lower.endsWith(".txt") || lower.endsWith(".json") || lower.endsWith(".properties") -> EntryType.TEXT
            else -> EntryType.OTHER
        }
    }
}
