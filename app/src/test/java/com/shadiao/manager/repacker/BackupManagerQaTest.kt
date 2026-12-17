package com.shadiao.manager.repacker

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BackupManagerQaTest {

    @Test
    fun backupDeduplicatesAndRestoresExactly() {
        val rootDir = Files.createTempDirectory("backup_qa_").toFile()
        try {
            val manager = ApkBackupManager(rootDir)
            val original = File(rootDir, "sample_app.apk")
            val origBytes = "APK_BINARY_CONTENT_1234567890".toByteArray()
            original.writeBytes(origBytes)

            val b1 = manager.backupBeforeModify(original, "sample_app")
            val b2 = manager.backupBeforeModify(original, "sample_app")
            assertEquals("Identical APK should deduplicate", b1.id, b2.id)
            assertEquals(1, manager.listBackups().size)

            // Simulate modifying/corrupting the working APK
            original.writeBytes("MODIFIED_BROKEN_CONTENT".toByteArray())

            // One-click restore
            manager.restoreToTarget(b1, original)
            assertArrayEquals(origBytes, original.readBytes())

            manager.deleteBackup(b1)
            assertTrue(manager.listBackups().isEmpty())
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test(expected = IllegalStateException::class)
    fun tamperedBackupIsRejectedBySha256Check() {
        val rootDir = Files.createTempDirectory("backup_tamper_").toFile()
        try {
            val manager = ApkBackupManager(rootDir)
            val original = File(rootDir, "sample.apk")
            original.writeBytes("ORIGINAL_GOOD_BYTES".toByteArray())

            val entry = manager.backupBeforeModify(original)
            entry.backupApk.writeBytes("TAMPERED_BYTES".toByteArray())

            val target = File(rootDir, "restored.apk")
            manager.restoreToTarget(entry, target)
        } finally {
            rootDir.deleteRecursively()
        }
    }
}
