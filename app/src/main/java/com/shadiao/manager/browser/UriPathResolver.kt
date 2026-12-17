package com.shadiao.manager.browser

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.File

/**
 * Resolves shared/viewed URIs from external apps (FileProvider, MediaStore, Downloads, DocumentsUI)
 * back to their real physical File on storage without silently copying into a random folder.
 */
object UriPathResolver {

    fun resolveToRealFile(context: Context, uri: Uri): File? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val p = uri.path?.let { Uri.decode(it) } ?: return null
            val f = File(p)
            if (f.exists()) return f
        }

        val sdRoot = Environment.getExternalStorageDirectory() ?: File("/storage/emulated/0")

        // 1. ExternalStorageDocumentsProvider: primary:Download/xxx
        if (uri.authority == "com.android.externalstorage.documents") {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            if (!docId.isNullOrBlank() && docId.contains(":")) {
                val parts = docId.split(":", limit = 2)
                val rel = Uri.decode(parts[1]).trimStart('/')
                if (parts[0].equals("primary", true)) {
                    val f = File(sdRoot, rel)
                    if (f.exists()) return f
                } else {
                    val f = File("/storage/${parts[0]}/$rel")
                    if (f.exists()) return f
                }
            }
        }

        // 2. DownloadsDocumentsProvider: raw:/storage/emulated/0/... or numeric ID
        if (uri.authority == "com.android.providers.downloads.documents") {
            val docId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            if (!docId.isNullOrBlank()) {
                if (docId.startsWith("raw:")) {
                    val f = File(Uri.decode(docId.removePrefix("raw:")))
                    if (f.exists()) return f
                }
                docId.toLongOrNull()?.let { id ->
                    val contentUri = ContentUris.withAppendedId(
                        Uri.parse("content://downloads/public_downloads"),
                        id
                    )
                    queryDataColumn(context, contentUri)?.let { return it }
                }
            }
        }

        // 3. Direct _data column query on the URI itself
        queryDataColumn(context, uri)?.let { return it }

        // 4. Decode URI path and match any suffix against sdRoot (handles any custom FileProvider root)
        val rawPath = Uri.decode(uri.path.orEmpty())
        matchRelativePathUnderRoot(rawPath, sdRoot)?.let { return it }

        // 5. Query DISPLAY_NAME and SIZE, then query global MediaStore.Files and search common directories
        val (displayName, fileSize) = queryDisplayNameAndSize(context, uri)
        if (!displayName.isNullOrBlank()) {
            queryGlobalMediaStoreByNameAndSize(context, displayName, fileSize)?.let { return it }
            searchCommonDirsForFile(sdRoot, displayName, fileSize)?.let { return it }
        }

        return null
    }

    /**
     * Pure JVM-testable helper: extracts relative suffixes from a FileProvider URI path
     * (e.g. "/my_external_root/Download/Quark/test file.apk") and finds the matching real File under sdRoot.
     */
    fun matchRelativePathUnderRoot(decodedUriPath: String, sdRoot: File): File? {
        if (decodedUriPath.isBlank()) return null

        // Direct absolute path markers first
        for (marker in listOf("/storage/emulated/0/", "/sdcard/", "/root/")) {
            val idx = decodedUriPath.indexOf(marker)
            if (idx >= 0) {
                val rel = decodedUriPath.substring(idx + marker.length).trimStart('/')
                if (rel.isNotEmpty()) {
                    val candidate = if (marker == "/root/") File("/$rel") else File(sdRoot, rel)
                    if (candidate.exists()) return candidate
                }
            }
        }

        // Progressive suffix stripping: "/provider_alias/dir1/dir2/file.ext" -> try "dir1/dir2/file.ext", "dir2/file.ext", etc.
        val segments = decodedUriPath.trim('/').split('/').filter { it.isNotEmpty() && it != ".." && it != "." }
        for (startIdx in segments.indices) {
            val relPath = segments.subList(startIdx, segments.size).joinToString("/")
            val candidate = File(sdRoot, relPath)
            if (candidate.exists()) return candidate
        }
        return null
    }

    /**
     * Pure JVM-testable helper: searches common download/social/media folders up to depth 4
     * for an exact file name (and matching byte size when known).
     */
    fun searchCommonDirsForFile(sdRoot: File, fileName: String, expectedSize: Long): File? {
        val searchRoots = listOf(
            File(sdRoot, "Download"),
            File(sdRoot, "Documents"),
            File(sdRoot, "Pictures"),
            File(sdRoot, "DCIM"),
            File(sdRoot, "Movies"),
            File(sdRoot, "Music"),
            File(sdRoot, "Tencent"),
            File(sdRoot, "Android/data/com.tencent.mm/MicroMsg/Download"),
            File(sdRoot, "Android/data/com.tencent.mobileqq/Tencent/QQfile_recv")
        )
        for (root in searchRoots) {
            if (!root.isDirectory) continue
            val hit = findFileBounded(root, fileName, expectedSize, maxDepth = 4)
            if (hit != null) return hit
        }
        return null
    }

    private fun findFileBounded(dir: File, targetName: String, expectedSize: Long, maxDepth: Int): File? {
        if (maxDepth < 0) return null
        val direct = File(dir, targetName)
        if (direct.isFile && (expectedSize <= 0L || direct.length() == expectedSize)) {
            return direct
        }
        if (maxDepth == 0) return null
        val children = dir.listFiles() ?: return null
        for (child in children) {
            if (child.isDirectory) {
                val found = findFileBounded(child, targetName, expectedSize, maxDepth - 1)
                if (found != null) return found
            }
        }
        return null
    }

    private fun queryDataColumn(context: Context, uri: Uri): File? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex("_data")
                    if (idx >= 0) {
                        val path = c.getString(idx)
                        if (!path.isNullOrBlank()) {
                            val f = File(path)
                            if (f.exists()) return@runCatching f
                        }
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun queryDisplayNameAndSize(context: Context, uri: Uri): Pair<String?, Long> {
        var name: String? = uri.lastPathSegment?.let { Uri.decode(it) }?.substringAfterLast('/')
        var size = -1L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0) name = c.getString(nIdx) ?: name
                    if (sIdx >= 0) size = c.getLong(sIdx)
                }
            }
        }
        return name to size
    }

    private fun queryGlobalMediaStoreByNameAndSize(context: Context, displayName: String, expectedSize: Long): File? {
        return runCatching {
            val filesUri = MediaStore.Files.getContentUri("external")
            val projection = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE)
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
            val args = arrayOf(displayName)
            var fallback: File? = null
            context.contentResolver.query(filesUri, projection, selection, args, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
                val dataIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                val sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                while (c.moveToNext() && dataIdx >= 0) {
                    val p = c.getString(dataIdx) ?: continue
                    val f = File(p)
                    if (!f.exists()) continue
                    val sz = if (sizeIdx >= 0) c.getLong(sizeIdx) else f.length()
                    if (expectedSize > 0L && (sz == expectedSize || f.length() == expectedSize)) {
                        return@runCatching f
                    }
                    if (fallback == null) fallback = f
                }
            }
            fallback
        }.getOrNull()
    }
}
