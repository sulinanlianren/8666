package com.shadiao.manager

import com.shadiao.manager.browser.ApkFileBrowser
import com.shadiao.manager.browser.EntryType
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.parser.ApkParser
import com.shadiao.manager.repacker.ApkRepacker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Full regression suite covering Steps 1 through 5:
 * - Step 1: Engine initialization + OSDetection properties
 * - Step 2: APK signature & metadata verification
 * - Step 3: File browser + binary XML + resources.arsc decoding
 * - Step 4: Multi-DEX class listing, filtering, Smali & Java single-class decompilation
 * - Step 5: Edge cases (unsigned APK, Flutter SO layout, missing entries)
 */
class V1IntegrationTest {

    private lateinit var realApk: File

    @Before
    fun setup() {
        if (System.getProperty("sun.arch.data.model").isNullOrBlank()) {
            System.setProperty("sun.arch.data.model", "64")
        }
        if (System.getProperty("os.name").isNullOrBlank()) {
            System.setProperty("os.name", "Linux")
        }

        val candidates = listOf(
            File("build/outputs/apk/debug/app-debug.apk"),
            File("app/build/outputs/apk/debug/app-debug.apk")
        )
        realApk = candidates.firstOrNull { it.exists() } ?: candidates.first()
        assumeTrue("app-debug.apk must exist for integration test", realApk.exists())
    }

    @Test
    fun step1EnginesInitializeCleanly() {
        val decompiler = DecompilerEngine().verifyEnginesLoaded()
        val repacker = ApkRepacker().verifyEnginesLoaded()
        assertTrue(decompiler.contains("baksmali"))
        assertTrue(decompiler.contains("jadx"))
        assertTrue(repacker.contains("smali"))
        assertTrue(repacker.contains("apktool"))
        assertTrue(repacker.contains("apksig"))
    }

    @Test
    fun step2RealAndUnsignedApkSignatureVerification() {
        val parser = ApkParser()
        val (sha, schemes) = parser.verifySignature(realApk)
        assertTrue("Expected SHA-256 fingerprint, got: $sha", sha.contains(":"))
        assertTrue("Expected v1/v2 signature scheme, got: $schemes", schemes.isNotEmpty())

        val unsignedApk = File.createTempFile("unsigned_", ".apk").apply { deleteOnExit() }
        ZipOutputStream(unsignedApk.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write("<manifest/>".toByteArray())
            zos.closeEntry()
        }
        val (unsignedSha, unsignedSchemes) = parser.verifySignature(unsignedApk)
        assertTrue(unsignedSchemes.isEmpty())
        assertTrue(unsignedSha.contains("未签名") || unsignedSha.contains("校验异常"))
    }

    @Test
    fun step3BrowserAndXmlStringsDecodeAllLayouts() {
        val browser = ApkFileBrowser()
        val rootEntries = browser.listDirectory(realApk, "")
        assertTrue(rootEntries.any { it.name == "AndroidManifest.xml" && it.type == EntryType.XML })
        assertTrue(rootEntries.any { it.name == "resources.arsc" && it.type == EntryType.ARSC })
        assertTrue(rootEntries.any { it.name == "classes.dex" && it.type == EntryType.DEX })

        val decoder = XmlResourceDecoder()
        val manifest = decoder.decodeXml(realApk, "AndroidManifest.xml")
        assertTrue(manifest.contains("com.shadiao.manager"))
        assertTrue(manifest.contains("CodeEditorActivity"))

        val mainLayout = decoder.decodeXml(realApk, "res/layout/activity_main.xml")
        assertTrue(mainLayout.contains("LinearLayout"))

        val editorLayout = decoder.decodeXml(realApk, "res/layout/activity_code_editor.xml")
        assertTrue(editorLayout.contains("LineNumberCodeEditText"))

        val strings = decoder.decodeStringsXml(realApk)
        assertTrue(strings.contains("app_name"))
    }

    @Test
    fun step4MultiDexFilterSmaliAndJavaDecompile() {
        val engine = DecompilerEngine()
        val dexFiles = engine.listDexFiles(realApk)
        assertTrue(dexFiles.isNotEmpty())

        var targetDex: String? = null
        var targetDesc: String? = null
        var targetFullName: String? = null

        for (dex in dexFiles) {
            val classes = engine.listDexClasses(realApk, dex, "CodeEditorActivity")
            val match = classes.firstOrNull { it.fullName == "com.shadiao.manager.CodeEditorActivity" }
            if (match != null) {
                targetDex = dex
                targetDesc = match.descriptor
                targetFullName = match.fullName
                break
            }
        }

        assertTrue("CodeEditorActivity should be found in $dexFiles", targetDex != null)

        val smali = engine.decompileClassToSmali(realApk, targetDex!!, targetDesc!!)
        assertTrue(smali.contains(".class"))
        assertTrue(smali.contains("saveFileNow"))

        val tempDir = Files.createTempDirectory("jadx_test_").toFile()
        try {
            val javaCode = engine.decompileClassToJava(realApk, targetDex, targetFullName!!, tempDir)
            assertFalse(javaCode.isBlank())
            assertTrue(javaCode.contains("class CodeEditorActivity"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun step5FlutterLikeApkClassificationWorks() {
        val flutterApk = File.createTempFile("flutter_sample_", ".apk").apply { deleteOnExit() }
        ZipOutputStream(flutterApk.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libflutter.so"))
            zos.write(byteArrayOf(0x7F, 0x45, 0x4C, 0x46))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libapp.so"))
            zos.write(byteArrayOf(0x7F, 0x45, 0x4C, 0x46))
            zos.closeEntry()
        }

        val browser = ApkFileBrowser()
        val libs = browser.listDirectory(flutterApk, "lib/arm64-v8a")
        assertEquals(2, libs.size)
        assertTrue(libs.all { it.type == EntryType.SO })
    }
}
