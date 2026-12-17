package com.shadiao.manager.browser

import com.shadiao.manager.tools.SdNativeEngine

import com.shadiao.manager.settings.SortBy
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PaneItem(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val isParentLink: Boolean = false,
    val sizeBytes: Long = 0L,
    val lastModifiedMs: Long = 0L,
    val isApkFile: Boolean = false,
    val apkEntryType: EntryType? = null
)

data class PaneListing(
    val items: List<PaneItem>,
    val folderCount: Int,
    val fileCount: Int
)

class DualPaneFsManager(private val apkBrowser: ApkFileBrowser = ApkFileBrowser()) {

    fun listLocalDirectory(
        dir: File,
        showHidden: Boolean = true,
        sortBy: SortBy = SortBy.NAME,
        ascending: Boolean = true,
        filterQuery: String = ""
    ): PaneListing {
        val nativeEntries = if (dir.canRead()) com.shadiao.manager.tools.SdNativeEngine.fastListDir(dir.absolutePath) else null
        if (nativeEntries != null && nativeEntries.isNotEmpty()) {
            val q = filterQuery.trim().lowercase(Locale.getDefault())
            val filtered = nativeEntries.filter { e ->
                (showHidden || !e.name.startsWith(".")) &&
                    (q.isEmpty() || e.name.lowercase(Locale.getDefault()).contains(q))
            }
            val cmp = Comparator<com.shadiao.manager.tools.SdNativeEngine.NativeEntry> { a, b ->
                val base = when (sortBy) {
                    SortBy.NAME -> a.name.lowercase(Locale.getDefault()).compareTo(b.name.lowercase(Locale.getDefault()))
                    SortBy.TIME -> a.lastModifiedMs.compareTo(b.lastModifiedMs)
                    SortBy.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
                    SortBy.TYPE -> a.name.substringAfterLast('.', "").lowercase(Locale.getDefault())
                        .compareTo(b.name.substringAfterLast('.', "").lowercase(Locale.getDefault()))
                }
                if (ascending) base else -base
            }
            val dirs = filtered.filter { it.isDirectory }.sortedWith(cmp)
            val files = filtered.filter { !it.isDirectory }.sortedWith(cmp)
            val items = mutableListOf<PaneItem>()
            if (dir.parentFile != null) {
                items.add(PaneItem(name = "..", path = dir.parentFile!!.absolutePath, isDirectory = true, isParentLink = true))
            }
            dirs.forEach { d ->
                items.add(PaneItem(name = d.name, path = File(dir, d.name).absolutePath, isDirectory = true, lastModifiedMs = d.lastModifiedMs))
            }
            files.forEach { f ->
                items.add(PaneItem(
                    name = f.name,
                    path = File(dir, f.name).absolutePath,
                    isDirectory = false,
                    sizeBytes = f.sizeBytes,
                    lastModifiedMs = f.lastModifiedMs,
                    isApkFile = f.name.lowercase(Locale.getDefault()).endsWith(".apk")
                ))
            }
            return PaneListing(items = items, folderCount = dirs.size, fileCount = files.size)
        }
        val directList = dir.listFiles()
        if (directList == null && RootShellHelper.hasRootAccess()) {
            RootShellHelper.listDirectory(
                dirPath = dir.absolutePath,
                showHidden = showHidden,
                sortBy = sortBy,
                ascending = ascending,
                filterQuery = filterQuery
            )?.let { return it }
        }
        val q = filterQuery.trim().lowercase(Locale.getDefault())
        val raw = directList?.toList().orEmpty().filter { f ->
            (showHidden || !f.name.startsWith(".")) &&
                (q.isEmpty() || f.name.lowercase(Locale.getDefault()).contains(q))
        }

        val comparator = buildFileComparator(sortBy, ascending)
        val dirs = raw.filter { it.isDirectory }.sortedWith(comparator)
        val files = raw.filter { it.isFile }.sortedWith(comparator)

        val items = mutableListOf<PaneItem>()
        if (dir.parentFile != null) {
            items.add(
                PaneItem(
                    name = "..",
                    path = dir.parentFile!!.absolutePath,
                    isDirectory = true,
                    isParentLink = true
                )
            )
        }
        dirs.forEach { d ->
            items.add(
                PaneItem(
                    name = d.name,
                    path = d.absolutePath,
                    isDirectory = true,
                    lastModifiedMs = d.lastModified()
                )
            )
        }
        files.forEach { f ->
            items.add(
                PaneItem(
                    name = f.name,
                    path = f.absolutePath,
                    isDirectory = false,
                    sizeBytes = f.length(),
                    lastModifiedMs = f.lastModified(),
                    isApkFile = f.name.lowercase(Locale.getDefault()).endsWith(".apk")
                )
            )
        }
        return PaneListing(items = items, folderCount = dirs.size, fileCount = files.size)
    }

    private fun buildFileComparator(sortBy: SortBy, ascending: Boolean): Comparator<File> {
        val base = Comparator<File> { a, b ->
            val cmp = when (sortBy) {
                SortBy.NAME -> a.name.lowercase(Locale.getDefault())
                    .compareTo(b.name.lowercase(Locale.getDefault()))
                SortBy.TIME -> a.lastModified().compareTo(b.lastModified())
                SortBy.SIZE -> a.length().compareTo(b.length())
                SortBy.TYPE -> {
                    val extA = a.name.substringAfterLast('.', "").lowercase(Locale.getDefault())
                    val extB = b.name.substringAfterLast('.', "").lowercase(Locale.getDefault())
                    val c = extA.compareTo(extB)
                    if (c != 0) c else a.name.lowercase(Locale.getDefault())
                        .compareTo(b.name.lowercase(Locale.getDefault()))
                }
            }
            if (ascending) cmp else -cmp
        }
        return base
    }

    fun listInsideApk(
        apkFile: File,
        subDir: String,
        filterQuery: String = ""
    ): PaneListing {
        val q = filterQuery.trim().lowercase(Locale.getDefault())
        val rawEntries = if (MultiArchiveEngine.isMultiArchive(apkFile.name)) {
            MultiArchiveEngine.listDirectory(apkFile, subDir)
        } else {
            apkBrowser.listDirectory(apkFile, subDir)
        }
        val entries = rawEntries.filter { e ->
            q.isEmpty() || e.name.lowercase(Locale.getDefault()).contains(q)
        }
        val dirs = entries.filter { it.isDirectory }
        val files = entries.filter { !it.isDirectory }

        val items = mutableListOf<PaneItem>()
        val parentSub = if (subDir.isEmpty()) "" else subDir.substringBeforeLast('/', "")
        items.add(
            PaneItem(
                name = "..",
                path = parentSub,
                isDirectory = true,
                isParentLink = true
            )
        )
        dirs.forEach { d ->
            items.add(
                PaneItem(
                    name = d.name,
                    path = d.fullPath,
                    isDirectory = true,
                    apkEntryType = EntryType.DIRECTORY
                )
            )
        }
        files.forEach { f ->
            items.add(
                PaneItem(
                    name = f.name,
                    path = f.fullPath,
                    isDirectory = false,
                    sizeBytes = f.size,
                    apkEntryType = f.type
                )
            )
        }
        return PaneListing(items = items, folderCount = dirs.size, fileCount = files.size)
    }

    fun searchFiles(
        rootDir: File,
        wildcardPattern: String,
        includeSubdirs: Boolean,
        maxResults: Int = 300
    ): List<PaneItem> {
        val trimmed = wildcardPattern.trim()
        if (trimmed.isEmpty() || !rootDir.exists() || !rootDir.isDirectory) return emptyList()

        val regex = wildcardToRegex(trimmed)
        val results = mutableListOf<PaneItem>()
        val queue = ArrayDeque<File>()
        queue.add(rootDir)

        while (queue.isNotEmpty() && results.size < maxResults) {
            val dir = queue.removeFirst()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                if (results.size >= maxResults) break
                if (regex.containsMatchIn(child.name)) {
                    results.add(
                        PaneItem(
                            name = child.name,
                            path = child.absolutePath,
                            isDirectory = child.isDirectory,
                            sizeBytes = if (child.isFile) child.length() else 0L,
                            lastModifiedMs = child.lastModified(),
                            isApkFile = child.isFile && child.name.lowercase(Locale.getDefault()).endsWith(".apk")
                        )
                    )
                }
                if (includeSubdirs && child.isDirectory && child.canRead()) {
                    queue.addLast(child)
                }
            }
        }
        return results
    }

    fun wildcardToRegex(pattern: String): Regex {
        val hasWildcard = pattern.contains('*') || pattern.contains('?')
        val normalized = if (hasWildcard) pattern else "*$pattern*"
        val sb = StringBuilder("^")
        for (ch in normalized) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|', '\\' -> {
                    sb.append('\\').append(ch)
                }
                else -> sb.append(ch)
            }
        }
        sb.append("$")
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    fun formatTimestamp(ms: Long, pattern: String = "yy-MM-dd HH:mm"): String {
        if (ms <= 0L) return ""
        return runCatching {
            SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ms))
        }.getOrElse {
            SimpleDateFormat("yy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
        }
    }

    fun formatSize(bytes: Long): String {
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        val mb = bytes / (1024.0 * 1024.0)
        val kb = bytes / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2fG", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.2fM", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.1fK", kb)
            else -> "${bytes}B"
        }
    }

    fun copyFileToDir(srcFile: File, destDir: File, preserveTimestamp: Boolean = true): File {
        require(!destDir.canonicalPath.startsWith(srcFile.canonicalPath + File.separator) && destDir.canonicalPath != srcFile.canonicalPath) {
            "不能将文件或文件夹复制到自身内部"
        }
        require(srcFile.exists() && srcFile.isFile) { "源文件不存在" }
        require(destDir.exists() && destDir.isDirectory) { "目标目录不存在" }
        val target = File(destDir, srcFile.name)
        val tmp = File(destDir, "${srcFile.name}.copy.tmp")
        if (!SdNativeEngine.copyFile(srcFile.absolutePath, tmp.absolutePath)) {
            srcFile.inputStream().use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
        if (preserveTimestamp && srcFile.lastModified() > 0L) {
            target.setLastModified(srcFile.lastModified())
        }
        return target
    }
}
