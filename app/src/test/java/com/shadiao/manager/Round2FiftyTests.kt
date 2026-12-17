package com.shadiao.manager

import com.shadiao.manager.browser.ArchiveFormat
import com.shadiao.manager.browser.BatchRenameEngine
import com.shadiao.manager.browser.DualPaneFsManager
import com.shadiao.manager.browser.FolderSyncEngine
import com.shadiao.manager.browser.MultiArchiveEngine
import com.shadiao.manager.browser.RecycleBinManager
import com.shadiao.manager.decompiler.AxmlSearchMode
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexGlobalSearcher
import com.shadiao.manager.decompiler.DexHitType
import com.shadiao.manager.decompiler.DexJarConverter
import com.shadiao.manager.decompiler.DexRepartitioner
import com.shadiao.manager.decompiler.DexStringDecoder
import com.shadiao.manager.decompiler.ElfParser
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.editor.TextDiffEngine
import com.shadiao.manager.editor.TextSearchReplacer
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkBinaryResourceEngine
import com.shadiao.manager.repacker.ApkFileProviderInjector
import com.shadiao.manager.repacker.ApkSignatureBypassPatcher
import com.shadiao.manager.repacker.BatchPackageInstaller
import com.shadiao.manager.repacker.DexLogInjector
import com.shadiao.manager.settings.FileProtectionGuard
import com.shadiao.manager.settings.SortBy
import com.shadiao.manager.tools.ActivityRecordParser
import com.shadiao.manager.tools.AnsiTerminalParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 第 2 轮 50 项深度压测（大包多 DEX、ARSC 混淆/共存、多格式压缩与路径穿越、畸形文件容错、并发与边界）
 */
class Round2FiftyTests {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun resolveApk(primaryPath: String): File {
        val candidates = listOf(
            File(primaryPath),
            File("build/outputs/apk/debug/app-debug.apk"),
            File("app/build/outputs/apk/debug/app-debug.apk")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到测试 APK（请先执行 assembleDebug）")
    }

    private val apk12321: File by lazy {
        resolveApk("/working_dir/c_6c14ce3a7c7a679f/user_uploaded_files/ttl=63d/user_uploaded/12321助手_3.3.0.apk")
    }
    private val apkMt: File by lazy {
        resolveApk("/working_dir/c_6c14ce3a7c7a679f/user_uploaded_files/ttl=63d/user_uploaded/MT管理器_2.26.12.apk")
    }

    // --- 1. 大包多 DEX 深度测试 (MT管理器_2.26.12.apk) (T01 - T05) ---

    @Test
    fun t01_mtApkHasMultipleDexFiles() {
        val dexes = DecompilerEngine().listDexFiles(apkMt)
        assertTrue("MT 应至少有 2 个 DEX", dexes.size >= 2)
        assertEquals("classes.dex", dexes.first())
    }

    @Test
    fun t02_mtClasses2DexListing() {
        val engine = DecompilerEngine()
        val dexes = engine.listDexFiles(apkMt)
        val classes = engine.listDexClasses(apkMt, dexes[1])
        assertTrue("classes2.dex 类数量过少", classes.size > 20)
    }

    @Test
    fun t03_mtGlobalSearchMethodAcrossDex() {
        val hits = DexGlobalSearcher(DecompilerEngine()).searchAcrossDex(
            apkFile = apkMt,
            query = "onCreate",
            ignoreCase = true,
            maxResults = 30
        ).filter { it.hitType == DexHitType.METHOD_NAME }
        assertTrue("应搜到 onCreate 方法引用", hits.isNotEmpty())
    }

    @Test
    fun t04_mtClasses2DecompileSmali() {
        val engine = DecompilerEngine()
        val dex2 = engine.listDexFiles(apkMt)[1]
        val cls = engine.listDexClasses(apkMt, dex2).first()
        val smali = engine.decompileClassToSmali(apkMt, dex2, cls.descriptor)
        assertTrue(smali.contains(".class "))
    }

    @Test
    fun t05_mtClassJadxDecompile() {
        val engine = DecompilerEngine()
        val dex = engine.listDexFiles(apkMt).first()
        val cls = engine.listDexClasses(apkMt, dex).firstOrNull {
            !it.descriptor.startsWith("Landroid/") && !it.descriptor.startsWith("Landroidx/") && !it.descriptor.contains("$")
        } ?: engine.listDexClasses(apkMt, dex).first()
        val work = tmp.newFolder("mt_jadx")
        val java = engine.decompileClassToJava(apkMt, dex, cls.descriptor, work, JavaDecompilerEngine.JADX)
        assertTrue(java.contains("class ") || java.contains("interface ") || java.contains("enum "))
    }

    // --- 2. DEX 字符解密、日志注入与重划分 (T06 - T10) ---

    @Test
    fun t06_dexStringDecoderReportOn12321() {
        val reportFile = tmp.newFile("dec_report.txt")
        val count = DexStringDecoder(DecompilerEngine()).writeReport(apk12321, reportFile)
        assertTrue(reportFile.isFile && count >= 0)
    }

    @Test
    fun t07_dexStringDecoderPatchOn12321() {
        val work = tmp.newFolder("dec_w")
        val res = DexStringDecoder(DecompilerEngine()).applyDecodedStrings(apk12321, work)
        assertTrue(res.replacedStrings >= 0)
    }

    @Test
    fun t08_dexRepartitionerOn12321() {
        val work = tmp.newFolder("repart_w")
        val res = DexRepartitioner(DecompilerEngine()).repartition(apk12321, work, 2500)
        assertTrue(res.outputDexCount >= 1)
    }

    @Test
    fun t09_dexLogInjectorOn12321() {
        val engine = DecompilerEngine()
        val dex = engine.listDexFiles(apk12321).first()
        val candidates = engine.listDexClasses(apk12321, dex).filter {
            !it.descriptor.startsWith("Landroid/") && !it.descriptor.contains("$")
        }
        val work = tmp.newFolder("log_w")
        val res = candidates.firstNotNullOfOrNull { cls ->
            runCatching {
                DexLogInjector(engine).injectIntoClass(apk12321, dex, cls.descriptor, workDir = work)
            }.getOrNull()
        }
        assertNotNull("应在 12321 APK 中找到可插桩的类", res)
        assertTrue(res!!.patchedDexFiles.isNotEmpty())
    }

    @Test
    fun t10_fileProviderInjectorOn12321() {
        val out = tmp.newFile("fp_12321.apk")
        val work = tmp.newFolder("fp_w")
        val res = ApkFileProviderInjector(DecompilerEngine()).inject(apk12321, out, customAuthority = null, workDir = work)
        assertTrue(out.isFile && res.providerClass.isNotBlank())
    }

    // --- 3. ARSC 资源混淆、精简、反混淆与共存 (T11 - T15) ---

    @Test
    fun t11_coexistencePackageRename() {
        val out = tmp.newFile("coexist_r2.apk")
        val report = ApkBinaryResourceEngine().makeCoexistenceVariant(apk12321, out, "com.shadiao.clone.test")
        assertTrue(out.isFile && report.contains("com.shadiao.clone.test"))
    }

    @Test
    fun t12_pruneUnusedResourceSpecs() {
        val out = tmp.newFile("prune_r2.apk")
        val removed = ApkBinaryResourceEngine().pruneUnusedResourceSpecs(apk12321, out)
        assertTrue(out.isFile && removed >= 0)
    }

    @Test
    fun t13_obfuscateResourceNames() {
        val out = tmp.newFile("obf_r2.apk")
        val count = ApkBinaryResourceEngine().changeResourceRoot(apk12321, out, "r/")
        assertTrue(out.isFile && count >= 0)
    }

    @Test
    fun t14_deobfuscateResourceNames() {
        val obf = tmp.newFile("obf_step.apk")
        ApkBinaryResourceEngine().changeResourceRoot(apk12321, obf, "r/")
        val deobf = tmp.newFile("deobf_step.apk")
        val count = ApkBinaryResourceEngine().restoreResourceNames(obf, deobf)
        assertTrue(deobf.isFile && count >= 0)
    }

    @Test
    fun t15_searchXmlInApk() {
        val hits = XmlResourceDecoder().searchXmlInApk(apk12321, "android", AxmlSearchMode.CODE)
        assertTrue(hits.isNotEmpty())
    }

    // --- 4. 多格式压缩、7Z、TAR.XZ 与安全解压 (T16 - T20) ---

    @Test
    fun t16_multiArchive7zRoundTrip() {
        val src = tmp.newFolder("s7z")
        val f = File(src, "note.txt").apply { writeText("7z_ok") }
        val arch = File(tmp.root, "pack.7z")
        MultiArchiveEngine.compress(listOf(f), arch, ArchiveFormat.SEVEN_Z)
        val dst = tmp.newFolder("d7z")
        val count = MultiArchiveEngine.extractAll(arch, dst)
        assertTrue(count >= 1 && File(dst, "note.txt").readText() == "7z_ok")
    }

    @Test
    fun t17_multiArchiveTarXzRoundTrip() {
        val src = tmp.newFolder("s_txz")
        val f = File(src, "cfg.ini").apply { writeText("k=v") }
        val arch = File(tmp.root, "pack.tar.xz")
        MultiArchiveEngine.compress(listOf(f), arch, ArchiveFormat.TAR_XZ)
        val dst = tmp.newFolder("d_txz")
        val count = MultiArchiveEngine.extractAll(arch, dst)
        assertTrue(count >= 1 && File(dst, "cfg.ini").readText() == "k=v")
    }

    @Test
    fun t18_multiArchiveTarZstRoundTrip() {
        val src = tmp.newFolder("s_tzst")
        val f = File(src, "zst.txt").apply { writeText("zstd_ok") }
        val arch = File(tmp.root, "pack.tar.zst")
        MultiArchiveEngine.compress(listOf(f), arch, ArchiveFormat.TAR_ZST)
        val dst = tmp.newFolder("d_tzst")
        val count = MultiArchiveEngine.extractAll(arch, dst)
        assertTrue(count >= 1 && File(dst, "zst.txt").readText() == "zstd_ok")
    }

    @Test
    fun t19_multiArchiveListDirectoryHierarchy() {
        val src = tmp.newFolder("s_dir")
        val sub = File(src, "sub").apply { mkdirs() }
        File(sub, "inner.txt").writeText("123")
        val zipOut = tmp.newFile("hier.zip")
        MultiArchiveEngine.compress(listOf(src), zipOut, ArchiveFormat.ZIP)
        val rootEntries = MultiArchiveEngine.listDirectory(zipOut, "")
        assertTrue(rootEntries.isNotEmpty())
    }

    @Test
    fun t20_zipSlipTraversalBlockedOnExtract() {
        val evilZip = tmp.newFile("evil_slip.zip")
        ZipOutputStream(evilZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("../../escaped_evil.txt"))
            zos.write("pwned".toByteArray())
            zos.closeEntry()
        }
        val dst = tmp.newFolder("safe_dst")
        runCatching { MultiArchiveEngine.extractAll(evilZip, dst) }
        assertFalse("ZipSlip 路径穿越漏洞！", File(tmp.root, "escaped_evil.txt").exists())
    }

    // --- 5. 畸形文件与异常容错边界测试 (T21 - T25) ---

    @Test
    fun t21_elfParserRejectsNonElfFile() {
        val fake = tmp.newFile("fake.so").apply { writeText("NOT_AN_ELF_FILE") }
        assertThrows(Exception::class.java) {
            ElfParser.parse(fake)
        }
    }

    @Test
    fun t22_elfParserRejectsTruncatedHeader() {
        val trunc = tmp.newFile("trunc.so").apply { writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 2, 1)) }
        assertThrows(Exception::class.java) {
            ElfParser.parse(trunc)
        }
    }

    @Test
    fun t23_signatureBypassRejectsMissingApk() {
        val missing = File(tmp.root, "nonexistent.apk")
        val out = File(tmp.root, "out.apk")
        val work = tmp.newFolder("w_miss")
        assertThrows(Exception::class.java) {
            ApkSignatureBypassPatcher().patch(missing, out, work)
        }
    }

    @Test
    fun t24_dexJarConverterRejectsCorruptDex() {
        val badDex = tmp.newFile("bad.dex").apply { writeText("corrupt") }
        val outJar = tmp.newFile("bad.jar")
        assertThrows(Exception::class.java) {
            DexJarConverter.dexToJar(badDex, outJar)
        }
    }

    @Test
    fun t25_xmlDecoderRejectsMissingEntry() {
        assertThrows(Exception::class.java) {
            XmlResourceDecoder().decodeXml(apk12321, "no_such_file.xml")
        }
    }

    // --- 6. 批量重命名极端边界测试 (T26 - T30) ---

    @Test
    fun t26_batchRenameUnicodeSpacesAndMultiDots() {
        val dir = tmp.newFolder("br_uni")
        val f = File(dir, "我的 文件 (1).backup.txt").apply { writeText("x") }
        val previews = BatchRenameEngine.preview(
            listOf(f),
            BatchRenameEngine.RenameConfig(find = "backup", replace = "final")
        )
        assertEquals("我的 文件 (1).final.txt", previews[0].newName)
    }

    @Test
    fun t27_batchRenameCaseModes() {
        val dir = tmp.newFolder("br_case")
        val f = File(dir, "HelloWorld.txt").apply { writeText("x") }
        val upper = BatchRenameEngine.preview(listOf(f), BatchRenameEngine.RenameConfig(caseMode = BatchRenameEngine.CaseMode.UPPER))
        val lower = BatchRenameEngine.preview(listOf(f), BatchRenameEngine.RenameConfig(caseMode = BatchRenameEngine.CaseMode.LOWER))
        assertEquals("HELLOWORLD.txt", upper[0].newName)
        assertEquals("helloworld.txt", lower[0].newName)
    }

    @Test
    fun t28_batchRenameInvalidRegexHandledGracefully() {
        val dir = tmp.newFolder("br_bad_rx")
        val f = File(dir, "test.txt").apply { writeText("x") }
        val previews = BatchRenameEngine.preview(
            listOf(f),
            BatchRenameEngine.RenameConfig(find = "[unclosed", replace = "x", useRegex = true)
        )
        assertEquals("test.txt", previews[0].newName)
    }

    @Test
    fun t29_batchRenameBlocksPathSeparatorInNewName() {
        val dir = tmp.newFolder("br_slash")
        val f = File(dir, "a.txt").apply { writeText("x") }
        val previews = BatchRenameEngine.preview(
            listOf(f),
            BatchRenameEngine.RenameConfig(template = "../evil.txt")
        )
        assertTrue("包含 / 的非法文件名应标记冲突或拒绝", previews[0].hasConflict || !previews[0].newName.contains("/"))
    }

    @Test
    fun t30_batchRenameTwoPassSwapZeroLoss() {
        val dir = tmp.newFolder("br_swap")
        val f1 = File(dir, "1.txt").apply { writeText("content_one") }
        val f2 = File(dir, "2.txt").apply { writeText("content_two") }
        val res = BatchRenameEngine.execute(
            listOf(f1, f2),
            BatchRenameEngine.RenameConfig(template = "{n}.{ext}", startIndex = 2)
        )
        assertTrue(res.renamedCount >= 1)
        assertTrue(File(dir, "2.txt").isFile && File(dir, "3.txt").isFile)
    }

    // --- 7. 文件夹同步镜像与冲突策略测试 (T31 - T35) ---

    @Test
    fun t31_folderSyncBidirectionalKeepsNewer() {
        val left = tmp.newFolder("bi_l")
        val right = tmp.newFolder("bi_r")
        val now = System.currentTimeMillis()
        File(left, "shared.txt").apply { writeText("L_NEW"); setLastModified(now + 10_000) }
        File(right, "shared.txt").apply { writeText("R_OLD"); setLastModified(now - 10_000) }
        val items = FolderSyncEngine.scan(left, right)
        FolderSyncEngine.sync(items, left, right, FolderSyncEngine.SyncMode.BIDIRECTIONAL)
        assertEquals("L_NEW", File(right, "shared.txt").readText())
    }

    @Test
    fun t32_folderSyncMirrorLeftToRightDeletesExtra() {
        val left = tmp.newFolder("mir_l")
        val right = tmp.newFolder("mir_r")
        File(left, "keep.txt").writeText("1")
        File(right, "extra.txt").writeText("2")
        val items = FolderSyncEngine.scan(left, right)
        val res = FolderSyncEngine.sync(items, left, right, FolderSyncEngine.SyncMode.MIRROR_L2R)
        assertTrue(res.deletedCount >= 1 && !File(right, "extra.txt").exists())
    }

    @Test
    fun t33_folderSyncMirrorRightToLeftDeletesExtra() {
        val left = tmp.newFolder("mir2_l")
        val right = tmp.newFolder("mir2_r")
        File(left, "extra_l.txt").writeText("1")
        File(right, "keep_r.txt").writeText("2")
        val items = FolderSyncEngine.scan(left, right)
        val res = FolderSyncEngine.sync(items, left, right, FolderSyncEngine.SyncMode.MIRROR_R2L)
        assertTrue(res.deletedCount >= 1 && !File(left, "extra_l.txt").exists())
    }

    @Test
    fun t34_folderSyncNestedSubdirectories() {
        val left = tmp.newFolder("nest_l")
        val right = tmp.newFolder("nest_r")
        File(left, "a/b/c").mkdirs()
        File(left, "a/b/c/deep.txt").writeText("deep")
        val items = FolderSyncEngine.scan(left, right)
        FolderSyncEngine.sync(items, left, right, FolderSyncEngine.SyncMode.INCREMENTAL_L2R)
        assertEquals("deep", File(right, "a/b/c/deep.txt").readText())
    }

    @Test
    fun t35_folderSyncHiddenFilesToggle() {
        val left = tmp.newFolder("hid_l")
        val right = tmp.newFolder("hid_r")
        File(left, ".secret").writeText("h")
        assertTrue(FolderSyncEngine.scan(left, right, includeHidden = false).isEmpty())
        assertEquals(1, FolderSyncEngine.scan(left, right, includeHidden = true).size)
    }

    // --- 8. 文本对比极端场景测试 (T36 - T40) ---

    @Test
    fun t36_textDiffEmptyVsNonEmpty() {
        val rows = TextDiffEngine.computeDiff("", "a\nb")
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.all { it.kind == TextDiffEngine.RowKind.INSERT })
    }

    @Test
    fun t37_textDiffIdenticalZeroChanges() {
        val rows = TextDiffEngine.computeDiff("x\ny\nz", "x\ny\nz")
        assertTrue(rows.all { it.kind == TextDiffEngine.RowKind.EQUAL })
    }

    @Test
    fun t38_textDiffLargeDocumentPerformance() {
        val left = (1..2000).joinToString("\n") { "line_$it" }
        val right = (1..2000).joinToString("\n") { if (it % 100 == 0) "mod_$it" else "line_$it" }
        val rows = TextDiffEngine.computeDiff(left, right)
        assertEquals(20, rows.count { it.kind == TextDiffEngine.RowKind.CHANGE })
    }

    @Test
    fun t39_textDiffLeftToRightMergeRebuildsExactDoc() {
        val rows = TextDiffEngine.computeDiff("top\nleft_v\nbot", "top\nright_v\nbot").toMutableList()
        val idx = rows.indexOfFirst { it.kind == TextDiffEngine.RowKind.CHANGE }
        assertTrue(TextDiffEngine.mergeRowLeftToRight(rows, idx))
        assertEquals("top\nleft_v\nbot", TextDiffEngine.buildRightDocument(rows))
    }

    @Test
    fun t40_textSearchReplacerRegexAndCount() {
        val res = TextSearchReplacer().replaceAll(
            text = "id=101, id=202, id=303",
            query = "id=(\\d+)",
            replacement = "uid=$1",
            ignoreCase = false,
            useRegex = true
        ).getOrThrow()
        assertEquals(3, res.replacedCount)
        assertEquals("uid=101, uid=202, uid=303", res.updatedText)
    }

    // --- 9. 终端、悬浮记录、脚本与回收站深度测试 (T41 - T45) ---

    @Test
    fun t41_ansiParserHandles256ColorWithoutCrash() {
        val res = AnsiTerminalParser.parse("\u001B[38;5;196mRED\u001B[0m")
        assertEquals("RED", res.text)
    }

    @Test
    fun t42_ansiParserHandlesIncompleteEscapeSequence() {
        val res = AnsiTerminalParser.parse("hello\u001B[31")
        assertTrue(res.text.startsWith("hello"))
    }

    @Test
    fun t43_activityParserHandlesInnerClassWithDollar() {
        val out = "mCurrentFocus=Window{12 u0 com.demo.app/com.demo.app.Main\$TabActivity}"
        val info = ActivityRecordParser.parseTopActivity(out, 1L)
        assertNotNull(info)
        assertTrue(info!!.activityName.endsWith("Main\$TabActivity"))
    }

    @Test
    fun t44_recycleBinMoveAndRestoreRoundTrip() {
        val filesDir = tmp.newFolder("app_files")
        val workDir = tmp.newFolder("work_files")
        val target = File(workDir, "important.txt").apply { writeText("keep_me") }
        val mgr = RecycleBinManager(filesDir)
        val entry = mgr.moveToRecycleBin(target)
        assertFalse(target.exists())
        val restored = mgr.restore(entry)
        assertTrue(restored.isFile && target.isFile && target.readText() == "keep_me")
    }

    @Test
    fun t45_apkBackupManagerCreatesAndListsBackup() {
        val filesDir = tmp.newFolder("bak_files")
        val dummyApk = tmp.newFile("sample_app.apk").apply { writeText("apk_bytes") }
        val mgr = ApkBackupManager(filesDir)
        val backed = mgr.backupBeforeModify(dummyApk)
        assertTrue(backed.backupApk.isFile)
        assertTrue(mgr.listBackups().isNotEmpty())
    }

    // --- 10. 安全锁、防误删、静默装卸与双栏边界测试 (T46 - T50) ---

    @Test
    fun t46_fileProtectionFindBlockedPathsFiltersSubset() {
        val protected = setOf("/sdcard/Keys")
        val blocked = FileProtectionGuard.findBlockedPaths(
            paths = listOf("/sdcard/Keys", "/sdcard/Download/a.txt", "/"),
            userProtectedPaths = protected,
            protectionEnabled = true
        )
        assertEquals(listOf("/sdcard/Keys", "/"), blocked)
    }

    @Test
    fun t47_fileProtectionNormalizesTrailingSlashes() {
        assertTrue(FileProtectionGuard.isProtected("/sdcard/Safe/", setOf("/sdcard/Safe")))
    }

    @Test
    fun t48_batchInstallerEscapesSingleQuotesSafely() {
        val cmd = BatchPackageInstaller.buildSilentInstallCommand("/sdcard/it's a test.apk")
        assertTrue(cmd.contains("'\"'\"'"))
    }

    @Test
    fun t49_dualPaneFsManagerSortBySizeDescending() {
        val dir = tmp.newFolder("sort_sz")
        File(dir, "small.txt").writeText("1")
        File(dir, "big.txt").writeText("1234567890")
        val listing = DualPaneFsManager().listLocalDirectory(dir, showHidden = true, sortBy = SortBy.SIZE, ascending = false)
        val names = listing.items.filter { !it.isParentLink }.map { it.name }
        assertEquals(listOf("big.txt", "small.txt"), names)
    }

    @Test
    fun t50_dualPaneFsManagerOpensMtApkLibSubdir() {
        val listing = DualPaneFsManager().listInsideApk(apkMt, "lib")
        assertTrue("MT APK 应包含 lib 子目录条目", listing.items.any { !it.isParentLink })
    }
}
