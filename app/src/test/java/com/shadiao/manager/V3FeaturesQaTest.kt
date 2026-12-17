package com.shadiao.manager

import com.android.apksig.ApkVerifier
import com.shadiao.manager.browser.FavoriteItem
import com.shadiao.manager.browser.HistoryFavoritesManager
import com.shadiao.manager.browser.HistoryItem
import com.shadiao.manager.decompiler.DexGlobalSearcher
import com.shadiao.manager.decompiler.DexHitType
import com.shadiao.manager.parser.ApkRiskDetector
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

class V3FeaturesQaTest {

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
        ).firstOrNull { it.exists() } ?: File("app/build/outputs/apk/debug/app-debug.apk")
        assumeTrue("shadiao_repack.p12 must exist", keystoreFile.exists())
    }

    @Test
    fun riskDetectorIdentifiesNormalFlutterAndPackedApks() {
        val detector = ApkRiskDetector()

        val normal = detector.inspect(realApk)
        assertFalse(normal.isFlutter)
        assertFalse(normal.isPacked)

        val flutterApk = File.createTempFile("qa_flutter_", ".apk").apply { deleteOnExit() }
        ZipOutputStream(flutterApk.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libflutter.so"))
            zos.write(byteArrayOf(1, 2, 3))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libapp.so"))
            zos.write(byteArrayOf(1, 2, 3))
            zos.closeEntry()
        }
        val flutterRes = detector.inspect(flutterApk)
        assertTrue(flutterRes.isFlutter)
        assertTrue(flutterRes.warnings.any { it.contains("Flutter") })

        val packedApk = File.createTempFile("qa_packed_", ".apk").apply { deleteOnExit() }
        ZipOutputStream(packedApk.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libjiagu.so"))
            zos.write(byteArrayOf(1, 2, 3))
            zos.closeEntry()
        }
        val packedRes = detector.inspect(packedApk)
        assertTrue(packedRes.isPacked)
        assertEquals("360 加固", packedRes.packerHint)
        assertTrue(packedRes.warnings.any { it.contains("加壳") })
    }

    @Test
    fun dexGlobalSearchAndBatchReplaceRoundtrip() {
        val searcher = DexGlobalSearcher()
        val hits = searcher.searchAcrossDex(realApk, "ShadiaoApp")
        assertTrue("Expected hits for ShadiaoApp", hits.isNotEmpty())
        assertTrue(hits.any { it.hitType == DexHitType.CLASS_NAME })

        val workDir = Files.createTempDirectory("v3_batch_").toFile()
        try {
            val batchRes = searcher.batchReplaceStrings(
                apkFile = realApk,
                searchStr = "sun.arch.data.model",
                replaceStr = "sun.arch.data.patched",
                workDir = workDir
            )
            assertTrue("Expected at least 1 replacement", batchRes.occurrenceCount >= 1)
            assertTrue(batchRes.patchedDexFiles.isNotEmpty())

            val outApk = File(workDir, "batch_signed.apk")
            keystoreFile.inputStream().use { ks ->
                ApkRepacker().repackAndSign(realApk, outApk, batchRes.patchedDexFiles, ks)
            }
            assertTrue(ApkVerifier.Builder(outApk).build().verify().isVerified)

            val afterHits = searcher.searchAcrossDex(outApk, "sun.arch.data.patched")
            assertTrue("Patched string should be searchable in output APK", afterHits.isNotEmpty())
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun historyAndFavoritesPersistCorrectly() {
        val rootDir = Files.createTempDirectory("v3_hist_").toFile()
        try {
            val mgr = HistoryFavoritesManager(rootDir)
            mgr.recordHistory(HistoryItem("/a.apk", "AppA", "com.a", 100L))
            mgr.recordHistory(HistoryItem("/b.apk", "AppB", "com.b", 200L))
            mgr.recordHistory(HistoryItem("/a.apk", "AppA", "com.a", 300L)) // deduplicate & move to top

            val hist = mgr.getHistory()
            assertEquals(2, hist.size)
            assertEquals("/a.apk", hist[0].apkPath)

            val fav = FavoriteItem("fav1", "/a.apk", "MainActivity", "class", dexName = "classes.dex")
            mgr.addFavorite(fav)
            assertTrue(mgr.isFavorite("fav1"))
            assertEquals(1, mgr.getFavorites().size)

            mgr.removeFavorite("fav1")
            assertFalse(mgr.isFavorite("fav1"))
        } finally {
            rootDir.deleteRecursively()
        }
    }
}
