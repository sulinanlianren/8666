package com.shadiao.manager

import android.text.SpannableStringBuilder
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shadiao.manager.browser.ArchiveFormat
import com.shadiao.manager.browser.BatchRenameEngine
import com.shadiao.manager.browser.BuiltInFileKind
import com.shadiao.manager.browser.DualPaneFsManager
import com.shadiao.manager.browser.FilePropertiesHelper
import com.shadiao.manager.browser.FileTypeDetector
import com.shadiao.manager.browser.FolderSyncEngine
import com.shadiao.manager.browser.MultiArchiveEngine
import com.shadiao.manager.browser.RecycleBinManager
import com.shadiao.manager.browser.UriPathResolver
import com.shadiao.manager.decompiler.ElfParser
import com.shadiao.manager.editor.SmaliNavigator
import com.shadiao.manager.editor.SyntaxHighlighter
import com.shadiao.manager.editor.TextDiffEngine
import com.shadiao.manager.editor.TextSearchReplacer
import com.shadiao.manager.settings.AppRuntimeLogger
import com.shadiao.manager.settings.CrashLogManager
import com.shadiao.manager.settings.FileProtectionGuard
import com.shadiao.manager.settings.SortBy
import com.shadiao.manager.tools.ActivityRecordParser
import com.shadiao.manager.tools.AnsiTerminalParser
import com.shadiao.manager.tools.ScriptRunnerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Deep Android 14 emulator tests: performance stress, concurrency, security guards,
 * malformed-file fault tolerance, editor engines, archives, and end-to-end roundtrips.
 * Zero Assume.assumeTrue — every single test runs unconditionally.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorCoreStressTests {

    private fun workRoot(name: String): File {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        return File(ctx.filesDir, "emu_core_$name").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    private fun md5(file: File): String {
        val md = MessageDigest.getInstance("MD5")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun stress1000FilesDirectoryListingAndSortWithin1500ms() {
        val dir = workRoot("perf_1000")
        for (i in 1..1000) {
            File(dir, "item_%04d.txt".format(i)).writeText("v$i")
        }
        val fs = DualPaneFsManager()
        val t0 = System.currentTimeMillis()
        val listing = fs.listLocalDirectory(dir, showHidden = false, sortBy = SortBy.NAME, ascending = true)
        val elapsed = System.currentTimeMillis() - t0
        assertEquals(1000, listing.fileCount)
        assertTrue("1000-file listing took ${elapsed}ms (> 1500ms)", elapsed < 1500L)

        val filtered = fs.listLocalDirectory(dir, showHidden = false, sortBy = SortBy.NAME, ascending = false, filterQuery = "0999")
        assertEquals(1, filtered.fileCount)
        dir.deleteRecursively()
    }

    @Test
    fun deep12LevelNestedDirectoryTraversalAndChecksums() {
        val root = workRoot("deep_12")
        var cur = root
        for (i in 1..12) {
            cur = File(cur, "level_$i").apply { mkdirs() }
        }
        val leaf = File(cur, "leaf.txt").apply { writeText("deep_payload_12") }
        assertTrue(leaf.exists())

        val checksums = FilePropertiesHelper.computeChecksums(leaf)
        assertEquals(md5(leaf), checksums.md5)
        assertTrue(checksums.sha256.isNotBlank())
        root.deleteRecursively()
    }

    @Test
    fun largeTextSearchAndDiffAndSmaliNavigator() {
        val root = workRoot("editor_deep")
        val bigSb = StringBuilder()
        for (i in 1..20000) {
            bigSb.append("line_").append(i).append("_sample_content\n")
        }
        bigSb.append("TARGET_NEEDLE_99999\n")
        val text = bigSb.toString()

        val replacer = TextSearchReplacer()
        val matches = replacer.findAll(text, "TARGET_NEEDLE_99999", ignoreCase = false, useRegex = false).getOrThrow()
        assertEquals(1, matches.size)

        val replaced = replacer.replaceAll(text, "TARGET_NEEDLE_99999", "REPLACED_OK", ignoreCase = false, useRegex = false).getOrThrow()
        assertTrue(replaced.updatedText.contains("REPLACED_OK"))
        assertEquals(1, replaced.replacedCount)

        val diffRows = TextDiffEngine.computeDiff("a\nb\nc", "a\nb2\nc\nd").toMutableList()
        assertTrue(diffRows.any { it.kind == TextDiffEngine.RowKind.CHANGE })
        assertTrue(diffRows.any { it.kind == TextDiffEngine.RowKind.INSERT })

        val smali = """
            .class public Lcom/shadiao/Demo;
            .super Ljava/lang/Object;
            .field private count:I
            .method public hello()V
                .registers 1
                goto :cond_0
                :cond_0
                return-void
            .end method
        """.trimIndent()
        val outline = SmaliNavigator.parseOutline(smali)
        assertTrue(outline.any { it.kind == SmaliNavigator.SymbolKind.CLASS })
        assertTrue(outline.any { it.kind == SmaliNavigator.SymbolKind.METHOD })
        val lang = SyntaxHighlighter.detectLanguage("Demo.smali")
        assertTrue(SyntaxHighlighter.tokenize(smali, lang).isNotEmpty())
        val ssb = SpannableStringBuilder(smali)
        SyntaxHighlighter.applyHighlight(ssb, lang)
        root.deleteRecursively()
    }

    @Test
    fun concurrentRuntimeLoggerAndCrashLogRoundtrip() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        AppRuntimeLogger.init(ctx)
        AppRuntimeLogger.clear(ctx)
        runBlocking {
            val jobs = (1..10).map { worker ->
                async(Dispatchers.Default) {
                    repeat(20) { step ->
                        AppRuntimeLogger.i("EMU_TEST", "w$worker-s$step")
                    }
                }
            }
            jobs.awaitAll()
        }
        val logText = AppRuntimeLogger.getAllLogs(ctx)
        assertTrue(logText.contains("w1-s0"))
        assertTrue(logText.contains("w10-s19"))

        val crashFile = CrashLogManager.recordCrash(ctx, Thread.currentThread(), RuntimeException("simulated_crash_check"))
        assertTrue(crashFile.exists())
        val mdReport = CrashLogManager.combineLogsAsMarkdown(listOf(crashFile))
        assertTrue(mdReport.contains("simulated_crash_check"))
        CrashLogManager.clearLogs(ctx.filesDir)
    }

    @Test
    fun securityZipSlipTraversalAndMalformedFilesBlockedCleanly() {
        val root = workRoot("sec_zipslip")
        val evilZip = File(root, "evil.zip")
        ZipOutputStream(FileOutputStream(evilZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../../outside_evil.txt"))
            zos.write("pwned".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("safe/ok.txt"))
            zos.write("ok".toByteArray())
            zos.closeEntry()
        }
        val destDir = File(root, "extract_dest").apply { mkdirs() }
        runCatching { MultiArchiveEngine.extractAll(evilZip, destDir) }
        assertFalse("Zip-Slip escaped target directory!", File(root, "outside_evil.txt").exists())
        assertFalse("Zip-Slip escaped parent directory!", File(root.parentFile, "outside_evil.txt").exists())

        // Truncated/corrupt ZIP
        val corruptZip = File(root, "corrupt.zip").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00)) }
        val zipRes = runCatching { MultiArchiveEngine.listEntries(corruptZip) }
        assertTrue(zipRes.isFailure || zipRes.getOrNull()?.isEmpty() == true)

        // Fake ELF magic / garbage bytes
        val fakeElf = File(root, "fake.so").apply { writeText("NOT_AN_ELF_FILE_12345") }
        assertFalse(ElfParser.isElf(fakeElf))
        val elfRes = runCatching { ElfParser.parse(fakeElf) }
        assertTrue(elfRes.isFailure)

        // System path delete protection guard
        assertTrue(FileProtectionGuard.isProtected("/system", emptySet()))
        assertTrue(FileProtectionGuard.isProtected("/data", emptySet()))
        assertFalse(FileProtectionGuard.isProtected(File(root, "safe.txt").absolutePath, emptySet()))

        root.deleteRecursively()
    }

    @Test
    fun batchRenameInvalidRegexAndLongUnicodeFileNames() {
        val root = workRoot("rename_deep")
        val files = (1..20).map { i ->
            File(root, "测试 文件 ($i) [v1].txt").apply { writeText("data_$i") }
        }
        // Invalid incomplete regex must not throw PatternSyntaxException
        val badRegexPreview = BatchRenameEngine.preview(
            files,
            BatchRenameEngine.RenameConfig(
                find = "[unclosed_regex(",
                replace = "X",
                useRegex = true
            )
        )
        assertEquals(20, badRegexPreview.size)

        // Valid batch rename
        val res = BatchRenameEngine.execute(
            files,
            BatchRenameEngine.RenameConfig(template = "batch_{n:3}.{ext}")
        )
        assertEquals(20, res.renamedCount)
        assertTrue(File(root, "batch_001.txt").exists())

        // 200+ char filename + UriPathResolver matching
        val longName = "中文长文件名_" + "a".repeat(180) + ".html"
        val dlDir = File(root, "Download").apply { mkdirs() }
        val longFile = File(dlDir, longName).apply { writeText("<html>ok</html>") }
        val resolved = UriPathResolver.matchRelativePathUnderRoot("/custom_fp/Download/$longName", root)
        assertNotNull(resolved)
        assertEquals(longFile.absolutePath, resolved!!.absolutePath)
        assertNull(UriPathResolver.searchCommonDirsForFile(root, longName, 999999L))

        root.deleteRecursively()
    }

    @Test
    fun archiveRecycleBinRestoreExtractMd5RoundtripAndFolderSync() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = workRoot("e2e_roundtrip")
        val src = File(root, "payload.bin").apply { writeText("shadiao_roundtrip_md5_check_2026") }
        val origMd5 = md5(src)

        val zipFile = File(root, "bundle.zip")
        MultiArchiveEngine.compress(listOf(src), zipFile, ArchiveFormat.ZIP)
        assertTrue(zipFile.exists())

        val recycle = RecycleBinManager(ctx.filesDir)
        val entry = recycle.moveToRecycleBin(zipFile)
        assertNotNull(entry)
        assertFalse(zipFile.exists())
        val restoredZip = recycle.restore(entry!!)
        assertTrue(restoredZip.exists())
        assertTrue(zipFile.exists())

        val outDir = File(root, "unpacked").apply { mkdirs() }
        MultiArchiveEngine.extractAll(zipFile, outDir)
        val extracted = File(outDir, "payload.bin")
        assertTrue(extracted.exists())
        assertEquals(origMd5, md5(extracted))

        // FolderSync scan
        val left = File(root, "sync_left").apply { mkdirs() }
        val right = File(root, "sync_right").apply { mkdirs() }
        File(left, "only_l.txt").writeText("L")
        File(right, "only_r.txt").writeText("R")
        val diffs = FolderSyncEngine.scan(left, right)
        assertEquals(FolderSyncEngine.DiffStatus.ONLY_LEFT, diffs.first { it.relativePath == "only_l.txt" }.status)
        assertEquals(FolderSyncEngine.DiffStatus.ONLY_RIGHT, diffs.first { it.relativePath == "only_r.txt" }.status)

        // ANSI + ScriptRunner + ActivityRecordParser + FileTypeDetector
        val ansiRes = AnsiTerminalParser.parse("\u001B[32mOK\u001B[0m")
        assertTrue(ansiRes.spans.isNotEmpty() || ansiRes.text.contains("OK"))
        val scriptsDir = File(root, "scripts").apply { mkdirs() }
        ScriptRunnerEngine.ensureDefaultScripts(scriptsDir)
        assertTrue(ScriptRunnerEngine.listScripts(scriptsDir).isNotEmpty())
        val parsedAct = ActivityRecordParser.parseTopActivity("mResumedActivity: ActivityRecord{abc u0 com.shadiao.manager/.MainActivity t1}")
        assertNotNull(parsedAct)
        assertEquals(BuiltInFileKind.HTML, FileTypeDetector.detect("ICBM.html"))

        root.deleteRecursively()
    }
}
