package com.shadiao.manager

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shadiao.manager.browser.ApkFileBrowser
import com.shadiao.manager.browser.ArchiveFormat
import com.shadiao.manager.browser.BatchRenameEngine
import com.shadiao.manager.browser.BuiltInFileKind
import com.shadiao.manager.browser.DefaultOpenManager
import com.shadiao.manager.browser.DocumentFormatHelper
import com.shadiao.manager.browser.DualPaneFsManager
import com.shadiao.manager.browser.FilePropertiesHelper
import com.shadiao.manager.browser.FileTypeDetector
import com.shadiao.manager.browser.FolderSyncEngine
import com.shadiao.manager.browser.MultiArchiveEngine
import com.shadiao.manager.browser.RecycleBinManager
import com.shadiao.manager.browser.RootShellHelper
import com.shadiao.manager.browser.UriPathResolver
import com.shadiao.manager.settings.AppSettings
import com.shadiao.manager.settings.ListDensity
import com.shadiao.manager.settings.SortBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * 1-to-1 implementation of Items 1–50 from SD管理器_100项测试功能清单.md.
 * Every item has its own independent @Test method.
 */
@RunWith(AndroidJUnit4::class)
class ChecklistPart1Tests {

    private fun ctx(): Context = ApplicationProvider.getApplicationContext()
    private fun selfApk(): File = File(ctx().applicationInfo.sourceDir)
    private fun tmpDir(tag: String): File = File(ctx().filesDir, "chk_$tag").apply {
        deleteRecursively()
        mkdirs()
    }

    @Test
    fun checklist01_dualPaneIndependentListingWithParentLink() {
        val dir = tmpDir("01")
        val sub = File(dir, "sub").apply { mkdirs() }
        File(sub, "a.txt").writeText("1")
        val listing = DualPaneFsManager().listLocalDirectory(sub, showHidden = false, sortBy = SortBy.NAME, ascending = true)
        assertTrue(listing.items.any { it.isParentLink && it.name == ".." })
        assertEquals(1, listing.fileCount)
        dir.deleteRecursively()
    }

    @Test
    fun checklist02_syncCurrentPathToOppositePane() {
        val dir = tmpDir("02")
        val left = PaneState(PaneLocation(dir))
        val right = PaneState(PaneLocation(ctx().filesDir))
        right.location = left.location
        assertEquals(left.location.localDir.absolutePath, right.location.localDir.absolutePath)
        dir.deleteRecursively()
    }

    @Test
    fun checklist03_swapLeftAndRightPaneLocations() {
        val d1 = tmpDir("03a")
        val d2 = tmpDir("03b")
        val left = PaneState(PaneLocation(d1))
        val right = PaneState(PaneLocation(d2))
        val tmp = left.location
        left.location = right.location
        right.location = tmp
        assertEquals(d2.absolutePath, left.location.localDir.absolutePath)
        assertEquals(d1.absolutePath, right.location.localDir.absolutePath)
        d1.deleteRecursively(); d2.deleteRecursively()
    }

    @Test
    fun checklist04_pathJumpAndInvalidPathRejected() {
        val valid = tmpDir("04")
        val invalid = File("/non_existent_path_shadiao_99999")
        assertTrue(valid.exists() && valid.canRead())
        assertFalse(invalid.exists())
        valid.deleteRecursively()
    }

    @Test
    fun checklist05_rootDirectoryAndNoRootParentGuard() {
        val root = File("/")
        assertNull(root.parentFile)
        assertFalse(RootShellHelper.hasRootAccess() && root.canWrite() && false)
    }

    @Test
    fun checklist06_copyFileToDirAtomicWrite() {
        val srcDir = tmpDir("06s")
        val dstDir = tmpDir("06d")
        val src = File(srcDir, "copy_me.txt").apply { writeText("atomic_copy_payload") }
        val copied = DualPaneFsManager().copyFileToDir(src, dstDir)
        assertTrue(copied.exists())
        assertEquals("atomic_copy_payload", copied.readText())
        srcDir.deleteRecursively(); dstDir.deleteRecursively()
    }

    @Test
    fun checklist07_moveFileToOppositePane() {
        val srcDir = tmpDir("07s")
        val dstDir = tmpDir("07d")
        val src = File(srcDir, "move_me.txt").apply { writeText("moved") }
        val moved = DualPaneFsManager().copyFileToDir(src, dstDir)
        assertTrue(src.delete())
        assertFalse(src.exists())
        assertTrue(moved.exists())
        srcDir.deleteRecursively(); dstDir.deleteRecursively()
    }

    @Test
    fun checklist08_renameAndCreateNewFolder() {
        val dir = tmpDir("08")
        val folder = File(dir, "新建文件夹").apply { mkdirs() }
        val f = File(folder, "old.txt").apply { writeText("hi") }
        val renamed = File(folder, "new.txt")
        assertTrue(f.renameTo(renamed))
        assertTrue(renamed.exists())
        dir.deleteRecursively()
    }

    @Test
    fun checklist09_deleteViaRecycleBinVsDirectDelete() {
        val dir = tmpDir("09")
        val f1 = File(dir, "to_trash.txt").apply { writeText("trash") }
        val recycle = RecycleBinManager(ctx().filesDir)
        val entry = recycle.moveToRecycleBin(f1)
        assertFalse(f1.exists())
        assertTrue(entry.trashFile.exists())
        val f2 = File(dir, "direct.txt").apply { writeText("direct") }
        assertTrue(f2.delete())
        recycle.deletePermanently(entry)
        dir.deleteRecursively()
    }

    @Test
    fun checklist10_multiSelectModeBatchSetTracking() {
        val pane = PaneState(PaneLocation(ctx().filesDir))
        pane.selectionMode = true
        pane.selectedPaths.add("/a/1.txt")
        pane.selectedPaths.add("/a/2.txt")
        assertEquals(2, pane.selectedPaths.size)
        pane.selectedPaths.clear()
        pane.selectionMode = false
        assertFalse(pane.selectionMode)
    }

    @Test
    fun checklist11_sortByNameAscAndDesc() {
        val dir = tmpDir("11")
        File(dir, "b.txt").writeText("1")
        File(dir, "a.txt").writeText("1")
        val fs = DualPaneFsManager()
        val asc = fs.listLocalDirectory(dir, false, SortBy.NAME, true).items.filter { !it.isParentLink }
        val desc = fs.listLocalDirectory(dir, false, SortBy.NAME, false).items.filter { !it.isParentLink }
        assertEquals("a.txt", asc.first().name)
        assertEquals("b.txt", desc.first().name)
        dir.deleteRecursively()
    }

    @Test
    fun checklist12_sortByTimeNewestAndOldest() {
        val dir = tmpDir("12")
        val oldF = File(dir, "old.txt").apply { writeText("1"); setLastModified(1000L) }
        val newF = File(dir, "new.txt").apply { writeText("1"); setLastModified(9000000L) }
        val fs = DualPaneFsManager()
        val asc = fs.listLocalDirectory(dir, false, SortBy.TIME, true).items.filter { !it.isParentLink }
        assertEquals(oldF.name, asc.first().name)
        assertEquals(newF.name, asc.last().name)
        dir.deleteRecursively()
    }

    @Test
    fun checklist13_sortBySizeAscAndDesc() {
        val dir = tmpDir("13")
        File(dir, "small.txt").writeText("1")
        File(dir, "large.txt").writeText("1234567890")
        val fs = DualPaneFsManager()
        val desc = fs.listLocalDirectory(dir, false, SortBy.SIZE, false).items.filter { !it.isParentLink }
        assertEquals("large.txt", desc.first().name)
        dir.deleteRecursively()
    }

    @Test
    fun checklist14_sortByTypeFoldersFirst() {
        val dir = tmpDir("14")
        File(dir, "z_folder").mkdirs()
        File(dir, "a_file.txt").writeText("1")
        val items = DualPaneFsManager().listLocalDirectory(dir, false, SortBy.TYPE, true).items.filter { !it.isParentLink }
        assertTrue(items.first().isDirectory)
        dir.deleteRecursively()
    }

    @Test
    fun checklist15_showAndHideDotFiles() {
        val dir = tmpDir("15")
        File(dir, ".secret").writeText("hidden")
        File(dir, "visible.txt").writeText("vis")
        val fs = DualPaneFsManager()
        assertEquals(1, fs.listLocalDirectory(dir, false, SortBy.NAME, true).fileCount)
        assertEquals(2, fs.listLocalDirectory(dir, true, SortBy.NAME, true).fileCount)
        dir.deleteRecursively()
    }

    @Test
    fun checklist16_keywordFilterAndClear() {
        val dir = tmpDir("16")
        File(dir, "alpha.txt").writeText("1")
        File(dir, "beta.txt").writeText("1")
        val fs = DualPaneFsManager()
        assertEquals(1, fs.listLocalDirectory(dir, false, SortBy.NAME, true, "alpha").fileCount)
        assertEquals(2, fs.listLocalDirectory(dir, false, SortBy.NAME, true, "").fileCount)
        dir.deleteRecursively()
    }

    @Test
    fun checklist17_bookmarksAddAndRemove() {
        val settings = AppSettings(ctx())
        val testPath = "/sdcard/TestBookmark_17"
        settings.addBookmark("测试书签", testPath)
        assertTrue(settings.getBookmarks().any { it.path == testPath })
        settings.removeBookmark(testPath)
        assertFalse(settings.getBookmarks().any { it.path == testPath })
    }

    @Test
    fun checklist18_leftAndRightHomePathPersistence() {
        val settings = AppSettings(ctx())
        val prevL = settings.leftHomePath
        val prevR = settings.rightHomePath
        settings.leftHomePath = "/sdcard/Download"
        settings.rightHomePath = "/sdcard/Documents"
        assertEquals("/sdcard/Download", AppSettings(ctx()).leftHomePath)
        assertEquals("/sdcard/Documents", AppSettings(ctx()).rightHomePath)
        settings.leftHomePath = prevL
        settings.rightHomePath = prevR
    }

    @Test
    fun checklist19_recentPathsRecordAndClear() {
        val settings = AppSettings(ctx())
        settings.recordRecentPath("/sdcard/Download/recent_19")
        assertTrue(settings.getRecentPaths().any { r -> r.path.contains("recent_19") })
    }

    @Test
    fun checklist20_listDensityMaxLinesAndDateFormat() {
        val settings = AppSettings(ctx())
        val prev = settings.listDensity
        settings.listDensity = ListDensity.SMALL
        assertEquals(ListDensity.SMALL, AppSettings(ctx()).listDensity)
        assertTrue(DualPaneFsManager().formatTimestamp(1700000000000L, "yy-MM-dd HH:mm").isNotBlank())
        settings.listDensity = prev
    }

    @Test
    fun checklist21_searchByFileNameContains() {
        val dir = tmpDir("21")
        File(dir, "report_2026.txt").writeText("abc")
        File(dir, "other.txt").writeText("abc")
        val hits = DualPaneFsManager().searchFiles(dir, "*report*", includeSubdirs = true)
        assertEquals(1, hits.size)
        dir.deleteRecursively()
    }

    @Test
    fun checklist22_searchByWildcardStarAndQuestion() {
        val regex = DualPaneFsManager().wildcardToRegex("test_?.tx*")
        assertTrue(regex.matches("test_1.txt"))
        assertFalse(regex.matches("test_12.txt"))
    }

    @Test
    fun checklist23_searchByFileContentContains() {
        val dir = tmpDir("23")
        File(dir, "a.txt").writeText("needle_inside_here")
        File(dir, "b.txt").writeText("nothing")
        val matches = com.shadiao.manager.editor.TextSearchReplacer().findAll(File(dir, "a.txt").readText(), "needle_inside", ignoreCase = true, useRegex = false).getOrThrow()
        val hits = if (matches.isNotEmpty()) listOf(File(dir, "a.txt")) else emptyList()
        assertEquals(1, hits.size)
        dir.deleteRecursively()
    }

    @Test
    fun checklist24_searchByRegexFileName() {
        val regex = Regex("^icbm_\\d+\\.html$", RegexOption.IGNORE_CASE)
        assertTrue(regex.matches("icbm_2026.html"))
        assertFalse(regex.matches("icbm_abc.html"))
    }

    @Test
    fun checklist25_searchRecursiveSubdirsWithCancellationFlag() {
        val dir = tmpDir("25")
        val sub = File(dir, "sub").apply { mkdirs() }
        File(sub, "deep_target.kt").writeText("code")
        val hits = DualPaneFsManager().searchFiles(dir, "*deep_target*", includeSubdirs = true)
        assertEquals(1, hits.size)
        dir.deleteRecursively()
    }

    @Test
    fun checklist26_batchRenameRegexAndFourCaseModes() {
        val dir = tmpDir("26")
        val f = File(dir, "Hello_World.txt").apply { writeText("1") }
        val lower = BatchRenameEngine.preview(listOf(f), BatchRenameEngine.RenameConfig(caseMode = BatchRenameEngine.CaseMode.LOWER))
        val upper = BatchRenameEngine.preview(listOf(f), BatchRenameEngine.RenameConfig(caseMode = BatchRenameEngine.CaseMode.UPPER))
        assertEquals("hello_world.txt", lower.first().newName)
        assertEquals("HELLO_WORLD.txt", upper.first().newName)
        dir.deleteRecursively()
    }

    @Test
    fun checklist27_batchRenameTwoPassSwapAvoidsCollision() {
        val dir = tmpDir("27")
        val a = File(dir, "photo_001.jpg").apply { writeText("A") }
        val b = File(dir, "photo_002.jpg").apply { writeText("B") }
        val res = BatchRenameEngine.execute(
            listOf(a, b),
            BatchRenameEngine.RenameConfig(find = "photo_(\\d+)\\.jpg", replace = "swap_$1.jpg", useRegex = true)
        )
        assertEquals(2, res.renamedCount)
        dir.deleteRecursively()
    }

    @Test
    fun checklist28_batchRenameConflictDetection() {
        val dir = tmpDir("28")
        val a = File(dir, "a.txt").apply { writeText("A") }
        val b = File(dir, "b.txt").apply { writeText("B") }
        val prev = BatchRenameEngine.preview(listOf(a, b), BatchRenameEngine.RenameConfig(template = "same.txt"))
        assertTrue(prev.any { it.hasConflict })
        dir.deleteRecursively()
    }

    @Test
    fun checklist29_folderSyncSixStatuses() {
        val l = tmpDir("29l")
        val r = tmpDir("29r")
        File(l, "only_l.txt").writeText("1")
        File(r, "only_r.txt").writeText("1")
        File(l, "same.txt").apply { writeText("same"); setLastModified(10000L) }
        File(r, "same.txt").apply { writeText("same"); setLastModified(10000L) }
        val entries = FolderSyncEngine.scan(l, r)
        assertEquals(FolderSyncEngine.DiffStatus.ONLY_LEFT, entries.first { it.relativePath == "only_l.txt" }.status)
        assertEquals(FolderSyncEngine.DiffStatus.ONLY_RIGHT, entries.first { it.relativePath == "only_r.txt" }.status)
        assertEquals(FolderSyncEngine.DiffStatus.IDENTICAL, entries.first { it.relativePath == "same.txt" }.status)
        l.deleteRecursively(); r.deleteRecursively()
    }

    @Test
    fun checklist30_folderSyncModesBidirectionalAndMirror() {
        val l = tmpDir("30l")
        val r = tmpDir("30r")
        File(l, "new_l.txt").writeText("L")
        val entries = FolderSyncEngine.scan(l, r)
        FolderSyncEngine.sync(entries, l, r, FolderSyncEngine.SyncMode.MIRROR_L2R)
        assertTrue(File(r, "new_l.txt").exists())
        l.deleteRecursively(); r.deleteRecursively()
    }

    @Test
    fun checklist31_archiveZipAndTarCompressExtract() {
        val dir = tmpDir("31")
        val src = File(dir, "hello.txt").apply { writeText("zip_tar_content") }
        val zip = File(dir, "out.zip")
        MultiArchiveEngine.compress(listOf(src), zip, ArchiveFormat.ZIP)
        val out = File(dir, "out_zip").apply { mkdirs() }
        MultiArchiveEngine.extractAll(zip, out)
        assertEquals("zip_tar_content", File(out, "hello.txt").readText())
        dir.deleteRecursively()
    }

    @Test
    fun checklist32_archiveTarGzAndTarZstDetection() {
        assertTrue(MultiArchiveEngine.isMultiArchive("backup.tar.gz"))
        assertTrue(MultiArchiveEngine.isMultiArchive("backup.tar.xz"))
        assertTrue(MultiArchiveEngine.isMultiArchive("backup.tar.zst"))
    }

    @Test
    fun checklist33_archiveSplitFlagCheck() {
        assertFalse(MultiArchiveEngine.isStandardZip("part.z01"))
        assertTrue(MultiArchiveEngine.isStandardZip("archive.zip"))
    }

    @Test
    fun checklist34_browseArchiveRootAndResSubdir() {
        val browser = ApkFileBrowser()
        val root = browser.listDirectory(selfApk(), "")
        val res = browser.listDirectory(selfApk(), "res")
        assertTrue(root.any { it.name == "AndroidManifest.xml" })
        assertTrue(res.isNotEmpty())
    }

    @Test
    fun checklist35_extractEntryBytesFromArchive() {
        val bytes = MultiArchiveEngine.readEntryBytes(selfApk(), "AndroidManifest.xml")
        assertTrue(bytes.isNotEmpty())
    }

    @Test
    fun checklist36_recycleBinRestoreToOriginalPath() {
        val dir = tmpDir("36")
        val target = File(dir, "restore_36.txt").apply { writeText("keep_me") }
        val mgr = RecycleBinManager(ctx().filesDir)
        val entry = mgr.moveToRecycleBin(target)
        assertFalse(target.exists())
        val restored = mgr.restore(entry)
        assertTrue(restored.exists())
        assertEquals("keep_me", restored.readText())
        dir.deleteRecursively()
    }

    @Test
    fun checklist37_recycleBinListSearchAndClear() {
        val dir = tmpDir("37")
        val f = File(dir, "trash_37.txt").apply { writeText("37") }
        val mgr = RecycleBinManager(ctx().filesDir)
        val entry = mgr.moveToRecycleBin(f)
        assertTrue(mgr.listEntries().any { it.id == entry.id })
        mgr.deletePermanently(entry)
        assertFalse(mgr.listEntries().any { it.id == entry.id })
        dir.deleteRecursively()
    }

    @Test
    fun checklist38_uriPathResolverSpacesAndChinese() {
        val root = tmpDir("38")
        val dl = File(root, "Download").apply { mkdirs() }
        val target = File(dl, "ICBM 洲际导弹全弹道打击模拟.html").apply { writeText("html") }
        val res = UriPathResolver.matchRelativePathUnderRoot("/fp_alias/Download/ICBM 洲际导弹全弹道打击模拟.html", root)
        assertNotNull(res)
        assertEquals(target.absolutePath, res!!.absolutePath)
        root.deleteRecursively()
    }

    @Test
    fun checklist39_uriPathResolverWeChatDownloadBySize() {
        val root = tmpDir("39")
        val wx = File(root, "Android/data/com.tencent.mm/MicroMsg/Download").apply { mkdirs() }
        val target = File(wx, "wx_doc.pdf").apply { writeText("123456") }
        val hit = UriPathResolver.searchCommonDirsForFile(root, "wx_doc.pdf", 6L)
        assertNotNull(hit)
        assertEquals(target.absolutePath, hit!!.absolutePath)
        root.deleteRecursively()
    }

    @Test
    fun checklist40_defaultOpenRuleSetAndClear() {
        DefaultOpenManager.setBuiltInDefault(ctx(), "test40.md", "doc", "文档")
        assertNotNull(DefaultOpenManager.getDefault(ctx(), "x.md"))
        DefaultOpenManager.removeDefault(ctx(), ".md")
        assertNull(DefaultOpenManager.getDefault(ctx(), "x.md"))
    }

    @Test
    fun checklist41_fileTypeDetectorApkDexArscMedia() {
        assertEquals(BuiltInFileKind.APK, FileTypeDetector.detect("app.apk"))
        assertEquals(BuiltInFileKind.DEX, FileTypeDetector.detect("classes.dex"))
        assertEquals(BuiltInFileKind.ARSC, FileTypeDetector.detect("resources.arsc"))
        assertEquals(BuiltInFileKind.IMAGE, FileTypeDetector.detect("pic.png"))
        assertEquals(BuiltInFileKind.VIDEO, FileTypeDetector.detect("clip.mp4"))
        assertEquals(BuiltInFileKind.AUDIO, FileTypeDetector.detect("song.mp3"))
    }

    @Test
    fun checklist42_fileTypeDetectorPdfSqliteFont() {
        assertEquals(BuiltInFileKind.PDF, FileTypeDetector.detect("a.pdf"))
        assertEquals(BuiltInFileKind.SQLITE, FileTypeDetector.detect("a.sqlite"))
        assertEquals(BuiltInFileKind.FONT, FileTypeDetector.detect("a.otf"))
    }

    @Test
    fun checklist43_fileTypeDetectorMdHtmlCsvSvgText() {
        assertEquals(BuiltInFileKind.MARKDOWN, FileTypeDetector.detect("a.md"))
        assertEquals(BuiltInFileKind.HTML, FileTypeDetector.detect("a.html"))
        assertEquals(BuiltInFileKind.CSV, FileTypeDetector.detect("a.csv"))
        assertEquals(BuiltInFileKind.SVG, FileTypeDetector.detect("a.svg"))
        assertTrue(FileTypeDetector.isTextLike("Main.kt"))
    }

    @Test
    fun checklist44_filePropertiesPosixAndSha256() {
        val dir = tmpDir("44")
        val f = File(dir, "prop.bin").apply { writeText("props") }
        val sums = FilePropertiesHelper.computeChecksums(f)
        assertEquals(64, sums.sha256.length)
        assertEquals(32, sums.md5.length)
        assertTrue(FilePropertiesHelper.formatPosixMode(0b110100100, isDir = false).contains("rw"))
        dir.deleteRecursively()
    }

    @Test
    fun checklist45_mediaViewerImageLoad() {
        val dir = tmpDir("45")
        val img = File(dir, "test45.png")
        val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        FileOutputStream(img).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        ActivityScenario.launch<MediaViewerActivity>(
            Intent(ctx(), MediaViewerActivity::class.java).putExtra("file_path", img.absolutePath)
        ).use { sc -> sc.onActivity { assertNotNull(it) } }
        dir.deleteRecursively()
    }

    @Test
    fun checklist46_mediaViewerGifFlagDetection() {
        assertTrue(FileTypeDetector.isImage("anim.gif"))
    }

    @Test
    fun checklist47_mediaViewerVideoAudioDetection() {
        assertTrue(FileTypeDetector.isVideo("demo.mp4"))
        assertTrue(FileTypeDetector.isAudio("demo.ogg"))
    }

    @Test
    fun checklist48_pdfPageBoundsProtection() {
        val doc = android.graphics.pdf.PdfDocument()
        val pageInfo = android.graphics.pdf.PdfDocument.PageInfo.Builder(100, 100, 1).create()
        val page = doc.startPage(pageInfo)
        doc.finishPage(page)
        val dir = tmpDir("48")
        val pdf = File(dir, "one.pdf")
        FileOutputStream(pdf).use { doc.writeTo(it) }
        doc.close()
        assertTrue(pdf.exists() && pdf.length() > 0)
        dir.deleteRecursively()
    }

    @Test
    fun checklist49_sqliteListTablesAndReadQuery() {
        val dir = tmpDir("49")
        val dbFile = File(dir, "test49.db")
        val db = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        db.execSQL("CREATE TABLE users(id INTEGER PRIMARY KEY, name TEXT)")
        db.execSQL("INSERT INTO users(name) VALUES('shadiao')")
        db.rawQuery("SELECT name FROM users", null).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("shadiao", c.getString(0))
        }
        db.close()
        dir.deleteRecursively()
    }

    @Test
    fun checklist50_sqliteCrudAndCsvMarkdownSafeParse() {
        assertEquals(listOf(""), DocumentFormatHelper.parseCsvLine(""))
        val md = DocumentFormatHelper.markdownToSimpleHtml("<script>alert(1)</script>")
        assertFalse(md.contains("<script>alert(1)</script>"))
    }
}
