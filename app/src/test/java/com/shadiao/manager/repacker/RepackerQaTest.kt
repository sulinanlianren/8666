package com.shadiao.manager.repacker

import com.android.apksig.ApkVerifier
import com.shadiao.manager.decompiler.DecompilerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class RepackerQaTest {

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

        val apkCandidates = listOf(
            File("build/outputs/apk/debug/app-debug.apk"),
            File("app/build/outputs/apk/debug/app-debug.apk")
        )
        realApk = apkCandidates.firstOrNull { it.exists() } ?: apkCandidates.first()
        assumeTrue("app-debug.apk must exist", realApk.exists())

        val ksCandidates = listOf(
            File("src/main/assets/shadiao_repack.p12"),
            File("app/src/main/assets/shadiao_repack.p12")
        )
        keystoreFile = ksCandidates.firstOrNull { it.exists() } ?: ksCandidates.first()
        assumeTrue("shadiao_repack.p12 must exist", keystoreFile.exists())
    }

    @Test
    fun endToEndSmaliEditRecompileRepackAlignAndSign() {
        val decompiler = DecompilerEngine()
        val repacker = ApkRepacker()

        val dexFiles = decompiler.listDexFiles(realApk)
        var targetDex: String? = null
        val targetDesc = "Lcom/shadiao/manager/ShadiaoApp;"
        for (dex in dexFiles) {
            if (decompiler.listDexClasses(realApk, dex, "ShadiaoApp").any { it.descriptor == targetDesc }) {
                targetDex = dex
                break
            }
        }
        assertTrue("ShadiaoApp should exist in APK", targetDex != null)

        val origSmali = decompiler.decompileClassToSmali(realApk, targetDex!!, targetDesc)
        assertTrue(origSmali.contains("\"Linux\""))
        val editedSmali = origSmali.replace("\"Linux\"", "\"Linux-Patched\"")

        val workDir = Files.createTempDirectory("repack_qa_").toFile()
        try {
            val patchedDex = repacker.recompileSingleSmaliClass(
                apkFile = realApk,
                dexEntryName = targetDex,
                classDescriptor = targetDesc,
                editedSmaliText = editedSmali,
                workDir = workDir
            )
            assertTrue(patchedDex.exists() && patchedDex.length() > 0)

            val repackedApk = File(workDir, "repacked_out.apk")
            val result = keystoreFile.inputStream().use { ks ->
                repacker.repackAndSign(
                    sourceApk = realApk,
                    outputApk = repackedApk,
                    replacements = mapOf(targetDex to patchedDex),
                    keystoreStream = ks
                )
            }

            assertTrue(repackedApk.exists())
            assertTrue("Expected v2, v3 schemes, got ${result.verifiedSchemes}",
                result.verifiedSchemes.containsAll(listOf("v2", "v3")))

            val verify = ApkVerifier.Builder(repackedApk).build().verify()
            assertTrue("Repacked APK signature must verify cleanly", verify.isVerified)

            ZipFile(repackedApk).use { zf ->
                val arsc = zf.getEntry("resources.arsc")
                assertTrue("resources.arsc must exist", arsc != null)
                assertEquals("resources.arsc must be STORED (uncompressed)", ZipEntry.STORED, arsc!!.method)
            }

            val reDisassembled = decompiler.decompileClassToSmali(repackedApk, targetDex, targetDesc)
            assertTrue("Patched string must persist in repacked APK", reDisassembled.contains("\"Linux-Patched\""))
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidSmaliSyntaxFailsCleanly() {
        val decompiler = DecompilerEngine()
        val repacker = ApkRepacker()
        val dexFiles = decompiler.listDexFiles(realApk)
        val workDir = Files.createTempDirectory("repack_err_").toFile()
        try {
            repacker.recompileSingleSmaliClass(
                apkFile = realApk,
                dexEntryName = dexFiles.first(),
                classDescriptor = "Lcom/shadiao/manager/ShadiaoApp;",
                editedSmaliText = ".class broken_invalid_smali_syntax !!!",
                workDir = workDir
            )
        } finally {
            workDir.deleteRecursively()
        }
    }
}
