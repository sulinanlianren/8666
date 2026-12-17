package com.shadiao.manager.browser

import com.shadiao.manager.tools.SdNativeEngine
import java.io.File
import java.util.zip.ZipFile

enum class EntryType {
    DIRECTORY, XML, DEX, ARSC, TEXT, IMAGE, SO, OTHER
}

data class ApkEntry(
    val name: String,
    val fullPath: String,
    val size: Long,
    val isDirectory: Boolean,
    val type: EntryType
)

class ApkFileBrowser {

    fun listDirectory(apkFile: File, currentDir: String = ""): List<ApkEntry> {
        val prefix = if (currentDir.isEmpty()) "" else currentDir.trimEnd('/') + "/"
        val dirs = linkedSetOf<String>()
        val files = mutableListOf<ApkEntry>()

        val nativeEntries = SdNativeEngine.listZipEntries(apkFile.absolutePath)
        if (nativeEntries != null) {
            for (entry in nativeEntries) {
                val name = entry.path
                if (!name.startsWith(prefix)) continue
                val rest = name.removePrefix(prefix)
                if (rest.isEmpty()) continue
                val slashIdx = rest.indexOf('/')
                if (slashIdx >= 0) {
                    val subDir = rest.substring(0, slashIdx)
                    if (subDir.isNotEmpty()) dirs.add(subDir)
                } else if (!entry.isDirectory) {
                    files.add(
                        ApkEntry(
                            name = rest,
                            fullPath = name,
                            size = entry.uncompressedSize.coerceAtLeast(0L),
                            isDirectory = false,
                            type = classify(rest)
                        )
                    )
                }
            }
        } else {
            ZipFile(apkFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    if (!name.startsWith(prefix)) continue

                    val rest = name.removePrefix(prefix)
                    if (rest.isEmpty()) continue

                    val slashIdx = rest.indexOf('/')
                    if (slashIdx >= 0) {
                        val subDir = rest.substring(0, slashIdx)
                        if (subDir.isNotEmpty()) dirs.add(subDir)
                    } else if (!entry.isDirectory) {
                        files.add(
                            ApkEntry(
                                name = rest,
                                fullPath = name,
                                size = entry.size.coerceAtLeast(0L),
                                isDirectory = false,
                                type = classify(rest)
                            )
                        )
                    }
                }
            }
        }

        val dirEntries = dirs.sorted().map { dirName ->
            ApkEntry(
                name = dirName,
                fullPath = prefix + dirName,
                size = 0L,
                isDirectory = true,
                type = EntryType.DIRECTORY
            )
        }
        return dirEntries + files.sortedBy { it.name.lowercase() }
    }

    fun readEntryBytes(apkFile: File, entryPath: String): ByteArray {
        ZipFile(apkFile).use { zip ->
            val entry = zip.getEntry(entryPath)
                ?: throw IllegalArgumentException("包内找不到文件: $entryPath")
            return zip.getInputStream(entry).use { it.readBytes() }
        }
    }

    private fun classify(fileName: String): EntryType {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".xml") -> EntryType.XML
            lower.endsWith(".dex") -> EntryType.DEX
            lower == "resources.arsc" -> EntryType.ARSC
            lower.endsWith(".so") -> EntryType.SO
            lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") -> EntryType.IMAGE
            lower.endsWith(".txt") || lower.endsWith(".json") || lower.endsWith(".properties") ||
                lower.endsWith(".sf") || lower.endsWith(".mf") || lower.endsWith(".version") ||
                lower.endsWith(".kotlin_builtins") -> EntryType.TEXT
            else -> EntryType.OTHER
        }
    }
}
