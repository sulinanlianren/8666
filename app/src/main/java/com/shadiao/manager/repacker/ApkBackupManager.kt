package com.shadiao.manager.repacker

import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

data class BackupEntry(
    val id: String,
    val backupApk: File,
    val metaFile: File,
    val originalName: String,
    val originalPath: String,
    val sha256: String,
    val sizeBytes: Long,
    val createdAtMs: Long
)

class ApkBackupManager(private val rootDir: File) {

    private val backupsDir = File(rootDir, "backups").apply { mkdirs() }

    fun backupBeforeModify(sourceApk: File, labelHint: String = ""): BackupEntry {
        require(sourceApk.exists() && sourceApk.isFile) { "原 APK 不存在: ${sourceApk.absolutePath}" }

        val sha256 = computeSha256(sourceApk)
        val existing = listBackups().firstOrNull { it.sha256 == sha256 }
        if (existing != null && existing.backupApk.exists()) {
            return existing
        }

        val now = System.currentTimeMillis()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        val safeBase = (labelHint.ifBlank { sourceApk.nameWithoutExtension })
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .take(40)
        val id = "${safeBase}_${stamp}_${sha256.take(8)}"

        val backupApk = File(backupsDir, "$id.apk")
        val tmpApk = File(backupsDir, "$id.apk.tmp")
        sourceApk.inputStream().use { input ->
            tmpApk.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        if (backupApk.exists()) backupApk.delete()
        if (!tmpApk.renameTo(backupApk)) {
            tmpApk.copyTo(backupApk, overwrite = true)
            tmpApk.delete()
        }

        val metaFile = File(backupsDir, "$id.meta")
        val props = Properties().apply {
            setProperty("id", id)
            setProperty("originalName", sourceApk.name)
            setProperty("originalPath", sourceApk.absolutePath)
            setProperty("sha256", sha256)
            setProperty("sizeBytes", sourceApk.length().toString())
            setProperty("createdAtMs", now.toString())
        }
        metaFile.outputStream().use { props.store(it, "ShadiaoManager APK Backup") }

        return BackupEntry(
            id = id,
            backupApk = backupApk,
            metaFile = metaFile,
            originalName = sourceApk.name,
            originalPath = sourceApk.absolutePath,
            sha256 = sha256,
            sizeBytes = sourceApk.length(),
            createdAtMs = now
        )
    }

    fun listBackups(): List<BackupEntry> {
        if (!backupsDir.exists()) return emptyList()
        return backupsDir.listFiles { file -> file.extension == "meta" }
            ?.mapNotNull { meta ->
                runCatching {
                    val props = Properties()
                    meta.inputStream().use { props.load(it) }
                    val id = props.getProperty("id") ?: return@runCatching null
                    val apk = File(backupsDir, "$id.apk")
                    if (!apk.exists()) return@runCatching null
                    BackupEntry(
                        id = id,
                        backupApk = apk,
                        metaFile = meta,
                        originalName = props.getProperty("originalName", apk.name),
                        originalPath = props.getProperty("originalPath", ""),
                        sha256 = props.getProperty("sha256", ""),
                        sizeBytes = props.getProperty("sizeBytes", "0").toLongOrNull() ?: apk.length(),
                        createdAtMs = props.getProperty("createdAtMs", "0").toLongOrNull() ?: apk.lastModified()
                    )
                }.getOrNull()
            }
            ?.sortedByDescending { it.createdAtMs }
            .orEmpty()
    }

    fun restoreToTarget(entry: BackupEntry, targetFile: File): File {
        require(entry.backupApk.exists()) { "备份文件已丢失: ${entry.backupApk.name}" }
        if (entry.sha256.isNotBlank()) {
            val actualSha = computeSha256(entry.backupApk)
            check(actualSha == entry.sha256) { "备份文件校验失败（已损坏），中止恢复" }
        }

        targetFile.parentFile?.mkdirs()
        val tmp = File(targetFile.parentFile, "${targetFile.name}.restore.tmp")
        entry.backupApk.inputStream().use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tmp.renameTo(targetFile)) {
            tmp.copyTo(targetFile, overwrite = true)
            tmp.delete()
        }
        return targetFile
    }

    fun deleteBackup(entry: BackupEntry) {
        entry.backupApk.delete()
        entry.metaFile.delete()
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
