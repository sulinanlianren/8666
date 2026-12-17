package com.shadiao.manager

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shadiao.manager.browser.ApkFileBrowser
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexGlobalSearcher
import com.shadiao.manager.decompiler.DexStringDecoder
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.parser.ApkParser
import com.shadiao.manager.parser.ApkRiskDetector
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkBinaryResourceEngine
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.repacker.ApkZipAligner
import com.shadiao.manager.repacker.DexRepairHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Deep reverse-engineering & bytecode roundtrip tests running directly against the emulator's
 * own installed APK (ctx.applicationInfo.sourceDir). Zero third-party APKs, zero skipped tests.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorReverseTests {

    private fun selfApk(): File {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val apk = File(ctx.applicationInfo.sourceDir)
        assertTrue("Installed base.apk must exist at ${apk.absolutePath}", apk.exists())
        return apk
    }

    private fun workDir(name: String): File {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        return File(ctx.filesDir, "emu_rev_$name").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    private fun extractKeystore(destDir: File): File {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val ks = File(destDir, "shadiao_repack.p12")
        ctx.assets.open("shadiao_repack.p12").use { input ->
            ks.outputStream().use { output -> input.copyTo(output) }
        }
        return ks
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(8192)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun selfApkParseSignatureManifestLayoutArscAndRiskCheck() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val apk = selfApk()

        val parser = ApkParser()
        val info = parser.parse(ctx, apk)
        assertEquals("com.shadiao.manager", info.packageName)

        val (sha, schemes) = parser.verifySignature(apk)
        assertTrue("APK signature should verify: $schemes", sha.isNotBlank())

        val browser = ApkFileBrowser()
        val entries = browser.listDirectory(apk, "")
        assertTrue(entries.any { it.name == "AndroidManifest.xml" })
        assertTrue(entries.any { it.name == "resources.arsc" })

        val decoder = XmlResourceDecoder()
        val manifest = decoder.decodeXml(apk, "AndroidManifest.xml")
        assertTrue(manifest.contains("com.shadiao.manager"))
        assertTrue(manifest.contains("package="))

        val mainLayout = decoder.decodeXml(apk, "res/layout/activity_main.xml")
        assertTrue(mainLayout.contains("LinearLayout"))

        val wsDir = workDir("arsc_ws")
        val exported = ApkBinaryResourceEngine().exportTranslationWorkspace(apk, wsDir)
        assertTrue(exported.exists())
        wsDir.deleteRecursively()

        val risk = ApkRiskDetector().inspect(apk)
        assertNotNull(risk)
    }

    @Test
    fun selfApkDexListingSmaliDecompileAndGlobalSearch() {
        val apk = selfApk()
        val engine = DecompilerEngine()

        val dexFiles = engine.listDexFiles(apk)
        assertTrue("Expected at least 1 classes.dex", dexFiles.isNotEmpty())

        var targetDex: String? = null
        var targetDesc: String? = null
        for (dex in dexFiles) {
            val hit = engine.listDexClasses(apk, dex, "ShadiaoApp").firstOrNull()
            if (hit != null) {
                targetDex = dex
                targetDesc = hit.descriptor
                break
            }
        }
        assertNotNull("ShadiaoApp class must exist in DEX", targetDesc)

        val smali = engine.decompileClassToSmali(apk, targetDex!!, targetDesc!!)
        assertTrue(smali.contains(".class"))
        assertTrue(smali.contains(".method"))

        val hits = DexGlobalSearcher().searchAcrossDex(apk, "SD管理器")
        assertTrue("Global DEX search should find SD管理器", hits.isNotEmpty())

        val decoded = DexStringDecoder().scan(apk, maxResults = 20)
        assertNotNull(decoded)
    }

    @Test
    fun dexHeaderCorruptionAndTrailingGarbageAutoRepair() {
        val apk = selfApk()
        val dir = workDir("dex_repair")
        val rawDex = File(dir, "classes.dex")
        ZipFile(apk).use { zf ->
            val entry = zf.getEntry("classes.dex")!!
            zf.getInputStream(entry).use { ins ->
                rawDex.outputStream().use { out -> ins.copyTo(out) }
            }
        }
        val origLen = rawDex.length()
        // Corrupt checksum (offset 8..11) and append 128 bytes of trailing garbage
        val bytes = rawDex.readBytes()
        bytes[8] = 0x00; bytes[9] = 0x00; bytes[10] = 0x00; bytes[11] = 0x00
        val corrupted = File(dir, "corrupted.dex")
        corrupted.writeBytes(bytes + ByteArray(128) { 0x5A })

        val repaired = File(dir, "repaired.dex")
        val res = DexRepairHelper.repairDexFile(corrupted, repaired)
        assertTrue(res.fixedChecksum)
        assertTrue(res.trimmedTrailingBytes >= 128)
        assertEquals(origLen, repaired.length())
        dir.deleteRecursively()
    }

    @Test
    fun smaliEditRepackZipAlignSignTamperAndBackupRestoreRoundtrip() {
        val apk = selfApk()
        val dir = workDir("repack_e2e")
        val ks = extractKeystore(dir)

        val backupMgr = ApkBackupManager(dir)
        val backupEntry = backupMgr.backupBeforeModify(apk, "emu_test")
        assertTrue(backupEntry.backupApk.exists())
        assertEquals(sha256(apk), sha256(backupEntry.backupApk))

        val engine = DecompilerEngine()
        val dexFiles = engine.listDexFiles(apk)
        var targetDex: String? = null
        var targetDesc: String? = null
        for (dex in dexFiles) {
            val hit = engine.listDexClasses(apk, dex, "ShadiaoApp").firstOrNull()
            if (hit != null) {
                targetDex = dex
                targetDesc = hit.descriptor
                break
            }
        }
        assertNotNull(targetDesc)

        val origSmali = engine.decompileClassToSmali(apk, targetDex!!, targetDesc!!)
        val patchedSmali = origSmali + "\n# emu_repack_marker\n"

        val repacker = ApkRepacker()

        // Invalid Smali must fail cleanly without crashing
        val badRes = runCatching {
            repacker.recompileSingleSmaliClass(
                apkFile = apk,
                dexEntryName = targetDex,
                classDescriptor = targetDesc,
                editedSmaliText = "invalid_smali_opcode_xyz_999",
                workDir = dir
            )
        }
        assertTrue(badRes.isFailure)

        // Valid Smali edit -> recompile -> align -> sign
        val patchedDexFile = repacker.recompileSingleSmaliClass(
            apkFile = apk,
            dexEntryName = targetDex,
            classDescriptor = targetDesc,
            editedSmaliText = patchedSmali,
            workDir = dir
        )
        val outApk = File(dir, "repacked_signed.apk")
        ks.inputStream().use { ksStream ->
            repacker.repackAndSign(
                sourceApk = apk,
                outputApk = outApk,
                replacements = mapOf(targetDex to patchedDexFile),
                keystoreStream = ksStream
            )
        }
        assertTrue(outApk.exists())

        val alignedApk = File(dir, "aligned.apk")
        ApkZipAligner().alignZip(outApk, alignedApk)
        assertTrue(alignedApk.exists() && alignedApk.length() > 0)

        val (sha, schemes) = ApkParser().verifySignature(outApk)
        assertTrue("Repacked APK signature failed: $schemes", sha.isNotBlank())

        // Restore backup matches original SHA-256
        val restored = File(dir, "restored.apk")
        backupMgr.restoreToTarget(backupEntry, restored)
        assertEquals(sha256(apk), sha256(restored))
        assertFalse(sha256(outApk) == sha256(apk))

        dir.deleteRecursively()
    }
}
