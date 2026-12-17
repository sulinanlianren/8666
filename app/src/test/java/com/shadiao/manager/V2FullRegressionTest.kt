package com.shadiao.manager

import com.android.apksig.ApkVerifier
import com.shadiao.manager.browser.ApkFileBrowser
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkRepacker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class V2FullRegressionTest {

    private lateinit var realApk: File
    private lateinit var keystoreFile: File

    @Before
    fun setup() {
        if (System.getProperty("sun.arch.data.model").isNullOrBlank()) {
            System.setProperty("sun.arch.data.model", "64")
        }
        if (System.getProperty("os.name").isNullOrBlank()) {
            System.setProperty("os.name", "Linux")
        }

        realApk = listOf(
            File("build/outputs/apk/debug/app-debug.apk"),
            File("app/build/outputs/apk/debug/app-debug.apk")
        ).firstOrNull { it.exists() } ?: File("app/build/outputs/apk/debug/app-debug.apk")
        assumeTrue("app-debug.apk must exist", realApk.exists())

        keystoreFile = listOf(
            File("src/main/assets/shadiao_repack.p12"),
            File("app/src/main/assets/shadiao_repack.p12")
        ).firstOrNull { it.exists() } ?: File("app/src/main/assets/shadiao_repack.p12")
        assumeTrue("shadiao_repack.p12 must exist", keystoreFile.exists())
    }

    @Test
    fun v2BackupModifyRepackAndRestoreRoundtrip() {
        val workDir = Files.createTempDirectory("v2_roundtrip_").toFile()
        try {
            val workingApk = File(workDir, "working.apk")
            realApk.copyTo(workingApk, overwrite = true)

            val backupManager = ApkBackupManager(workDir)
            val origSha = backupManager.computeSha256(workingApk)
            val backupEntry = backupManager.backupBeforeModify(workingApk, "shadiao_test")

            // Modify a plain-text asset/entry and repack
            val customAsset = File(workDir, "patch_note.txt").apply {
                writeText("patched_by_shadiao_v2", Charsets.UTF_8)
            }
            val repackedApk = File(workDir, "working_repacked.apk")
            keystoreFile.inputStream().use { ks ->
                backupEntry.let {
                    ApkRepacker().repackAndSign(
                        sourceApk = workingApk,
                        outputApk = repackedApk,
                        replacements = mapOf("assets/patch_note.txt" to customAsset),
                        keystoreStream = ks
                    )
                }
            }

            // Verify repacked APK signature + injected entry
            assertTrue(ApkVerifier.Builder(repackedApk).build().verify().isVerified)
            val readBack = ApkFileBrowser().readEntryBytes(repackedApk, "assets/patch_note.txt")
                .toString(Charsets.UTF_8)
            assertEquals("patched_by_shadiao_v2", readBack)

            // Overwrite workingApk with repacked, then one-click restore original
            repackedApk.copyTo(workingApk, overwrite = true)
            backupManager.restoreToTarget(backupEntry, workingApk)
            assertEquals(origSha, backupManager.computeSha256(workingApk))
        } finally {
            workDir.deleteRecursively()
        }
    }
}
