package com.shadiao.manager.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class CrashLogManagerTest {

    @Test
    fun buildWriteListCombineAndClearMarkdownCrashLogs() {
        val tempDir = Files.createTempDirectory("crash_test_").toFile()
        try {
            val ex = IllegalStateException("Boom on UI thread")
            val f1 = CrashLogManager.writeCrashFile(
                filesDir = tempDir,
                threadName = "main",
                throwable = ex,
                versionName = "3.6.0",
                versionCode = 10L,
                nowMs = 1_700_000_000_000L
            )
            assertTrue(f1.exists())
            assertTrue(f1.name.endsWith(".md"))

            val md = f1.readText(Charsets.UTF_8)
            assertTrue(md.contains("# ShadiaoManager 崩溃日志报告"))
            assertTrue(md.contains("v3.6.0 (code 10)"))
            assertTrue(md.contains("IllegalStateException"))
            assertTrue(md.contains("Boom on UI thread"))
            assertTrue(md.contains("```text"))

            val f2 = CrashLogManager.writeCrashFile(
                filesDir = tempDir,
                threadName = "worker-1",
                throwable = NullPointerException("null ref"),
                versionName = "3.6.0",
                versionCode = 10L,
                nowMs = 1_700_000_001_000L
            )
            val logs = CrashLogManager.listLogs(tempDir)
            assertEquals(2, logs.size)

            val combined = CrashLogManager.combineLogsAsMarkdown(logs)
            assertTrue(combined.contains("Boom on UI thread"))
            assertTrue(combined.contains("null ref"))
            assertTrue(combined.contains("---"))

            CrashLogManager.clearLogs(tempDir)
            assertTrue(CrashLogManager.listLogs(tempDir).isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
