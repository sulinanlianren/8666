package com.shadiao.manager.browser

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class RecycleEntry(
    val id: String,
    val originalName: String,
    val originalPath: String,
    val deletedAtMs: Long,
    val sizeBytes: Long,
    val isDirectory: Boolean,
    val trashFile: File
)

class RecycleBinManager(private val appFilesDir: File) {

    private val binDir = File(appFilesDir, "recycle_bin").apply { mkdirs() }
    private val indexFile = File(binDir, "index.json")

    fun moveToRecycleBin(target: File): RecycleEntry {
        require(target.exists()) { "目标不存在：${target.absolutePath}" }
        binDir.mkdirs()
        val id = UUID.randomUUID().toString().take(8)
        val trashFile = File(binDir, "${id}_${target.name}")
        val size = computeSize(target)
        val isDir = target.isDirectory

        if (!target.renameTo(trashFile)) {
            target.copyRecursively(trashFile, overwrite = true)
            if (target.isDirectory) target.deleteRecursively() else target.delete()
        }

        val entry = RecycleEntry(
            id = id,
            originalName = target.name,
            originalPath = target.absolutePath,
            deletedAtMs = System.currentTimeMillis(),
            sizeBytes = size,
            isDirectory = isDir,
            trashFile = trashFile
        )
        val all = listEntries().toMutableList()
        all.add(0, entry)
        saveEntries(all)
        return entry
    }

    fun listEntries(): List<RecycleEntry> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(indexFile.readText())
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val trashFile = File(obj.getString("trashPath"))
                if (!trashFile.exists()) return@mapNotNull null
                RecycleEntry(
                    id = obj.getString("id"),
                    originalName = obj.getString("originalName"),
                    originalPath = obj.getString("originalPath"),
                    deletedAtMs = obj.getLong("deletedAtMs"),
                    sizeBytes = obj.getLong("sizeBytes"),
                    isDirectory = obj.optBoolean("isDirectory", false),
                    trashFile = trashFile
                )
            }
        }.getOrDefault(emptyList())
    }

    fun restore(entry: RecycleEntry): File {
        require(entry.trashFile.exists()) { "回收站文件已丢失" }
        val dst = File(entry.originalPath)
        dst.parentFile?.mkdirs()
        val finalDst = if (dst.exists()) {
            File(dst.parentFile, "restored_${entry.originalName}")
        } else {
            dst
        }
        if (!entry.trashFile.renameTo(finalDst)) {
            entry.trashFile.copyRecursively(finalDst, overwrite = true)
            if (entry.trashFile.isDirectory) entry.trashFile.deleteRecursively() else entry.trashFile.delete()
        }
        val remaining = listEntries().filterNot { it.id == entry.id }
        saveEntries(remaining)
        return finalDst
    }

    fun deletePermanently(entry: RecycleEntry) {
        if (entry.trashFile.exists()) {
            if (entry.trashFile.isDirectory) entry.trashFile.deleteRecursively() else entry.trashFile.delete()
        }
        saveEntries(listEntries().filterNot { it.id == entry.id })
    }

    fun clearAll() {
        listEntries().forEach { e ->
            if (e.trashFile.exists()) {
                if (e.trashFile.isDirectory) e.trashFile.deleteRecursively() else e.trashFile.delete()
            }
        }
        saveEntries(emptyList())
    }

    private fun computeSize(file: File): Long {
        if (file.isFile) return file.length()
        return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun saveEntries(list: List<RecycleEntry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("originalName", e.originalName)
                    .put("originalPath", e.originalPath)
                    .put("deletedAtMs", e.deletedAtMs)
                    .put("sizeBytes", e.sizeBytes)
                    .put("isDirectory", e.isDirectory)
                    .put("trashPath", e.trashFile.absolutePath)
            )
        }
        indexFile.writeText(arr.toString())
    }
}
