package com.shadiao.manager

import com.shadiao.manager.browser.BuiltInFileKind
import com.shadiao.manager.browser.DualPaneFsManager
import com.shadiao.manager.browser.FileTypeDetector
import com.shadiao.manager.editor.TextSearchReplacer
import com.shadiao.manager.settings.SortBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AppChecklistUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun fileTypeDetector_routesAllBuiltInViewerFormats() {
        assertEquals(BuiltInFileKind.APK, FileTypeDetector.detect("app-release.APK"))
        assertEquals(BuiltInFileKind.ARCHIVE, FileTypeDetector.detect("bundle.zip"))
        assertEquals(BuiltInFileKind.ARCHIVE, FileTypeDetector.detect("lib.aar"))
        assertEquals(BuiltInFileKind.ARCHIVE, FileTypeDetector.detect("game.xapk"))
        assertEquals(BuiltInFileKind.IMAGE, FileTypeDetector.detect("photo.JPG"))
        assertEquals(BuiltInFileKind.IMAGE, FileTypeDetector.detect("anim.webp"))
        assertEquals(BuiltInFileKind.IMAGE, FileTypeDetector.detect("meme.gif"))
        assertEquals(BuiltInFileKind.VIDEO, FileTypeDetector.detect("clip.mp4"))
        assertEquals(BuiltInFileKind.VIDEO, FileTypeDetector.detect("movie.mkv"))
        assertEquals(BuiltInFileKind.AUDIO, FileTypeDetector.detect("song.mp3"))
        assertEquals(BuiltInFileKind.AUDIO, FileTypeDetector.detect("hifi.flac"))
        assertEquals(BuiltInFileKind.PDF, FileTypeDetector.detect("manual.pdf"))
        assertEquals(BuiltInFileKind.SQLITE, FileTypeDetector.detect("data.db"))
        assertEquals(BuiltInFileKind.SQLITE, FileTypeDetector.detect("cache.sqlite3"))
        assertEquals(BuiltInFileKind.FONT, FileTypeDetector.detect("PingFang.ttf"))
        assertEquals(BuiltInFileKind.FONT, FileTypeDetector.detect("Roboto.otf"))
        assertEquals(BuiltInFileKind.MARKDOWN, FileTypeDetector.detect("README.md"))
        assertEquals(BuiltInFileKind.HTML, FileTypeDetector.detect("index.html"))
        assertEquals(BuiltInFileKind.SVG, FileTypeDetector.detect("icon.svg"))
        assertEquals(BuiltInFileKind.CSV, FileTypeDetector.detect("report.csv"))
        assertEquals(BuiltInFileKind.TEXT_CODE, FileTypeDetector.detect("MainActivity.kt"))
        assertEquals(BuiltInFileKind.TEXT_CODE, FileTypeDetector.detect("AndroidManifest.xml"))
        assertEquals(BuiltInFileKind.TEXT_CODE, FileTypeDetector.detect("README"))
        assertEquals(BuiltInFileKind.DEX, FileTypeDetector.detect("classes2.dex"))
        assertEquals(BuiltInFileKind.ARSC, FileTypeDetector.detect("resources.arsc"))
        assertEquals(BuiltInFileKind.OTHER, FileTypeDetector.detect("libnative.so"))
    }

    @Test
    fun dualPaneFsManager_listFilterSortCopyMoveAndZipBrowse() {
        val dirA = tempFolder.newFolder("paneA")
        val dirB = tempFolder.newFolder("paneB")
        val sub = File(dirA, "sub_folder").apply { mkdirs() }
        val hidden = File(dirA, ".hidden.txt").apply { writeText("secret") }
        val f1 = File(dirA, "alpha.txt").apply { writeText("hello") }
        val f2 = File(dirA, "beta.mp4").apply { writeBytes(ByteArray(32)) }

        val fs = DualPaneFsManager()
        val listedNoHidden = fs.listLocalDirectory(dirA, showHidden = false, sortBy = SortBy.NAME, ascending = true)
        assertEquals(1, listedNoHidden.folderCount)
        assertEquals(2, listedNoHidden.fileCount)
        assertFalse(listedNoHidden.items.any { it.name == hidden.name })

        val filtered = fs.listLocalDirectory(dirA, showHidden = true, filterQuery = "beta")
        assertEquals(1, filtered.fileCount)
        assertEquals("beta.mp4", filtered.items.last().name)

        val copied = fs.copyFileToDir(f1, dirB, preserveTimestamp = true)
        assertTrue(copied.exists())
        assertEquals("hello", copied.readText())
        assertTrue(f1.exists())

        val copied2 = fs.copyFileToDir(f2, dirB, preserveTimestamp = true)
        assertTrue(copied2.exists())
        assertTrue(f2.delete())
        assertFalse(f2.exists())

        // Zip archive browsing
        val zipFile = File(dirA, "test_archive.zip")
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("res/"))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("res/logo.png"))
            zos.write(byteArrayOf(1, 2, 3, 4))
            zos.closeEntry()
        }
        val inside = fs.listInsideApk(zipFile, "")
        assertEquals(1, inside.folderCount)
        assertTrue(inside.items.any { it.name == "res" && it.isDirectory })
        val insideRes = fs.listInsideApk(zipFile, "res")
        assertEquals(1, insideRes.fileCount)
        assertTrue(insideRes.items.any { it.name == "logo.png" })
        assertTrue(sub.exists())
    }

    @Test
    fun textSearchReplacer_findsAndReplacesWithRegexAndCase() {
        val replacer = TextSearchReplacer()
        val sample = "Foo bar foo\nFOO baz"
        val matches = replacer.findAll(sample, "foo", ignoreCase = true, useRegex = false).getOrThrow()
        assertEquals(3, matches.size)

        val replaced = replacer.replaceAll(sample, "foo", "qux", ignoreCase = false, useRegex = false).getOrThrow()
        assertEquals("Foo bar qux\nFOO baz", replaced.updatedText)
    }

    @Test
    fun documentFormatHelper_parsesCsvAndMarkdownSafely() {
        val csv = com.shadiao.manager.browser.DocumentFormatHelper.parseCsvLine("name,\"note, with comma\",123", ',')
        assertEquals(listOf("name", "note, with comma", "123"), csv)

        val tsv = com.shadiao.manager.browser.DocumentFormatHelper.parseCsvLine("a\tb\tc", '\t')
        assertEquals(listOf("a", "b", "c"), tsv)

        val html = com.shadiao.manager.browser.DocumentFormatHelper.markdownToSimpleHtml("# 标题\n> 引用\n- 列表\n```\ncode <tag>\n```")
        assertTrue(html.contains("<h1>标题</h1>"))
        assertTrue(html.contains("<blockquote>引用</blockquote>"))
        assertTrue(html.contains("<li>列表</li>"))
        assertTrue(html.contains("&lt;tag&gt;"))
    }

    @Test
    fun recycleBinManager_handlesDirRestoreConflictAndClear() {
        val appFiles = tempFolder.newFolder("app_files")
        val workDir = tempFolder.newFolder("work_dir")
        val subDir = File(workDir, "my_folder").apply { mkdirs() }
        File(subDir, "inside.txt").writeText("data")

        val mgr = com.shadiao.manager.browser.RecycleBinManager(appFiles)
        val entry = mgr.moveToRecycleBin(subDir)
        assertFalse(subDir.exists())
        assertEquals(1, mgr.listEntries().size)
        assertTrue(entry.isDirectory)

        // Create conflict at original path to test safe conflict rename
        subDir.mkdirs()
        val restored = mgr.restore(entry)
        assertTrue(restored.exists())
        assertTrue(restored.name.startsWith("restored_"))
        assertTrue(File(restored, "inside.txt").exists())
        assertTrue(mgr.listEntries().isEmpty())

        // Test clearAll
        val f = File(workDir, "temp.txt").apply { writeText("bye") }
        mgr.moveToRecycleBin(f)
        assertEquals(1, mgr.listEntries().size)
        mgr.clearAll()
        assertEquals(0, mgr.listEntries().size)
    }

    @Test
    fun dexRepairHelper_fixesCorruptedChecksumAndSignature() {
        val dexBytes = ByteArray(128)
        val magic = byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x35, 0x00)
        System.arraycopy(magic, 0, dexBytes, 0, magic.size)
        // file_size at offset 32 = 128 (little-endian)
        dexBytes[32] = 128.toByte()
        // header_size at offset 36 = 0x70
        dexBytes[36] = 0x70.toByte()
        val dexFile = tempFolder.newFile("broken.dex")
        dexFile.writeBytes(dexBytes)

        val outDex = File(tempFolder.root, "repaired.dex")
        val res = com.shadiao.manager.repacker.DexRepairHelper.repairDexFile(dexFile, outDex)
        assertTrue(res.fixedChecksum && res.fixedSignature)
        assertTrue(outDex.exists())
        val repairedBytes = outDex.readBytes()
        // Checksum at offset 8..11 should no longer be all zero
        assertTrue(repairedBytes[8].toInt() != 0 || repairedBytes[9].toInt() != 0 || repairedBytes[10].toInt() != 0 || repairedBytes[11].toInt() != 0)
    }

    @Test
    fun privacyCheck_noPersonalEmailExposedInSource() {
        val mainDir = File("src/main")
        if (mainDir.exists()) {
            val hits = mainDir.walkTopDown()
                .filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".xml")) }
                .filter { it.readText().contains("2149035722") }
                .toList()
            assertTrue("Personal email should not exist in src/main", hits.isEmpty())
        }
    }

    @Test
    fun v391_defaultOpen_selfCopyGuard_themeAndGuideAssets() {
        // 1. DefaultOpenManager normalization
        assertEquals(".mp4", com.shadiao.manager.browser.DefaultOpenManager.normalizeExt("movie.MP4"))
        assertEquals("(无扩展名)", com.shadiao.manager.browser.DefaultOpenManager.normalizeExt("README"))

        // 2. Anti-self-copy guard
        val fs = com.shadiao.manager.browser.DualPaneFsManager()
        val parent = tempFolder.newFolder("loop_dir")
        val child = File(parent, "sub").apply { mkdirs() }
        var blocked = false
        try {
            fs.copyFileToDir(parent, child)
        } catch (e: IllegalArgumentException) {
            blocked = true
        }
        assertTrue("Copying folder into its own subdirectory must be blocked", blocked)

        // 3. Guide screenshots exist in assets/guide
        val guideDir = File("src/main/assets/guide")
        if (guideDir.exists()) {
            listOf("guide_home.jpg", "guide_drawer.jpg", "guide_recent.jpg", "guide_apps.jpg", "guide_locate.jpg").forEach {
                assertTrue("Missing guide asset $it", File(guideDir, it).exists())
            }
        }

        // 4. themes.xml uses blue primary instead of default Material3 purple
        val themesFile = File("src/main/res/values/themes.xml")
        if (themesFile.exists()) {
            val txt = themesFile.readText()
            assertTrue(txt.contains("#1976D2"))
        }
    }

    @Test
    fun filePropertiesHelper_formatsPosixAndChecksums() {
        assertEquals(
            "-rwxrwx---(770)",
            com.shadiao.manager.browser.FilePropertiesHelper.formatPosixMode(0b111111000, isDir = false)
        )
        assertEquals(
            "drwxr-xr-x(755)",
            com.shadiao.manager.browser.FilePropertiesHelper.formatPosixMode(0b111101101, isDir = true)
        )
        assertEquals("u0_a251", com.shadiao.manager.browser.FilePropertiesHelper.formatUidOrGid(10251))
        assertEquals("media_rw", com.shadiao.manager.browser.FilePropertiesHelper.formatUidOrGid(1023))

        val sample = tempFolder.newFile("hash_test.bin")
        sample.writeText("hello")
        val sums = com.shadiao.manager.browser.FilePropertiesHelper.computeChecksums(sample)
        assertEquals("5d41402abc4b2a76b9719d911017c592", sums.md5)
        assertEquals("aaf4c61ddcc5e8a2dabede0f3b482cd9aea9434d", sums.sha1)
        assertEquals("3610a686", sums.crc32)
    }
}
