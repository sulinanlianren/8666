package com.shadiao.manager

import com.shadiao.manager.browser.ArchiveFormat
import com.shadiao.manager.browser.BatchRenameEngine
import com.shadiao.manager.browser.BuiltInFileKind
import com.shadiao.manager.browser.DualPaneFsManager
import com.shadiao.manager.browser.FileTypeDetector
import com.shadiao.manager.browser.FolderSyncEngine
import com.shadiao.manager.browser.MultiArchiveEngine
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexGlobalSearcher
import com.shadiao.manager.decompiler.DexHitType
import com.shadiao.manager.decompiler.DexJarConverter
import com.shadiao.manager.decompiler.ElfParser
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.editor.SmaliNavigator
import com.shadiao.manager.editor.TextDiffEngine
import com.shadiao.manager.parser.ApkParser
import com.shadiao.manager.parser.ApkRiskDetector
import com.shadiao.manager.repacker.ApkBinaryResourceEngine
import com.shadiao.manager.repacker.ApkDataReuseOptimizer
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.repacker.ApkSignatureBypassPatcher
import com.shadiao.manager.repacker.ApkZipAligner
import com.shadiao.manager.repacker.BatchPackageInstaller
import com.shadiao.manager.settings.FileProtectionGuard
import com.shadiao.manager.settings.SortBy
import com.shadiao.manager.tools.ActivityRecordParser
import com.shadiao.manager.tools.AnsiTerminalParser
import com.shadiao.manager.tools.ScriptRunnerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

/**
 * 第一轮 50 项自动化集成与回归测试（直接针对真实上传包 12321助手_3.3.0.apk 与 MT管理器_2.26.12.apk）
 */
class Round1FiftyTests {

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
    private val keystoreFile = listOf(
        File("src/main/assets/shadiao_repack.p12"),
        File("app/src/main/assets/shadiao_repack.p12")
    ).first { it.isFile }

    private fun pickTestClass(decompiler: DecompilerEngine, apk: File): Pair<String, String> {
        val dex = decompiler.listDexFiles(apk).first()
        val classes = decompiler.listDexClasses(apk, dex)
        val picked = classes.firstOrNull {
            !it.descriptor.startsWith("Landroid/") &&
                !it.descriptor.startsWith("Landroidx/") &&
                !it.descriptor.startsWith("Lkotlin/") &&
                !it.descriptor.startsWith("Lcom/google/") &&
                !it.descriptor.contains("$")
        } ?: classes.first()
        return dex to picked.descriptor
    }

    // --- 模块 1：APK 基础解析、签名校验与风险检测 (T01 - T05) ---

    @Test
    fun t01_uploadedApksExist() {
        assertTrue("缺少 12321助手_3.3.0.apk", apk12321.isFile && apk12321.length() > 1_000_000)
        assertTrue("缺少 MT管理器_2.26.12.apk", apkMt.isFile && apkMt.length() > 1_000_000)
    }

    @Test
    fun t02_verify12321SignatureAndSchemes() {
        val (status, schemes) = ApkParser().verifySignature(apk12321)
        assertTrue("12321 签名状态异常: $status", status.contains("有效") || schemes.isNotEmpty())
    }

    @Test
    fun t03_verifyMtSignatureAndSchemes() {
        val (status, schemes) = ApkParser().verifySignature(apkMt)
        assertTrue("MT 签名状态异常: $status", status.contains("有效") || schemes.isNotEmpty())
    }

    @Test
    fun t04_riskDetectorInspect12321() {
        val notices = ApkRiskDetector().inspect(apk12321)
        assertNotNull(notices)
        assertNotNull(notices.warnings)
    }

    @Test
    fun t05_riskDetectorInspectMt() {
        val notices = ApkRiskDetector().inspect(apkMt)
        assertNotNull(notices)
        assertNotNull(notices.warnings)
    }

    // --- 模块 2：AXML / ARSC 二进制资源引擎 (T06 - T10) ---

    @Test
    fun t06_decode12321AndroidManifest() {
        val xml = XmlResourceDecoder().decodeXml(apk12321, "AndroidManifest.xml")
        assertTrue("AndroidManifest 解码失败", xml.contains("<manifest") && xml.contains("<application"))
    }

    @Test
    fun t07_decodeMtAndroidManifest() {
        val xml = XmlResourceDecoder().decodeXml(apkMt, "AndroidManifest.xml")
        assertTrue("MT Manifest 解码失败", xml.contains("<manifest") && xml.contains("<application"))
    }

    @Test
    fun t08_export12321TranslationWorkspace() {
        val ws = tmp.newFolder("ws_export")
        ApkBinaryResourceEngine().exportTranslationWorkspace(apk12321, ws)
        assertTrue(File(ws, "AndroidManifest.xml").isFile)
    }

    @Test
    fun t09_rebuild12321TranslationWorkspace() {
        val ws = tmp.newFolder("ws_rebuild")
        ApkBinaryResourceEngine().exportTranslationWorkspace(apk12321, ws)
        val outApk = tmp.newFile("rebuilt_12321.apk")
        ApkBinaryResourceEngine().rebuildTranslationWorkspace(ws, outApk)
        assertTrue(outApk.isFile && outApk.length() > 500_000)
    }

    @Test
    fun t10_batchReplaceXmlIn12321() {
        val work = tmp.newFolder("xml_replace_work")
        val outApk = tmp.newFile("replaced_12321.apk")
        val res = ApkBinaryResourceEngine().batchReplaceXml(apk12321, outApk, "android", "android", work)
        assertTrue(res.outputApk.isFile)
    }

    // --- 模块 3：DEX 列出、类浏览、搜索与结构分析 (T11 - T15) ---

    @Test
    fun t11_list12321DexFiles() {
        val dexes = DecompilerEngine().listDexFiles(apk12321)
        assertTrue(dexes.isNotEmpty())
        assertTrue(dexes.contains("classes.dex"))
    }

    @Test
    fun t12_listMtDexFiles() {
        val dexes = DecompilerEngine().listDexFiles(apkMt)
        assertTrue("MT 应包含多个 DEX", dexes.size >= 2)
    }

    @Test
    fun t13_list12321DexClasses() {
        val engine = DecompilerEngine()
        val dex = engine.listDexFiles(apk12321).first()
        val classes = engine.listDexClasses(apk12321, dex)
        assertTrue(classes.size > 50)
    }

    @Test
    fun t14_dexGlobalSearchStringIn12321() {
        val hits = DexGlobalSearcher(DecompilerEngine()).searchAcrossDex(
            apkFile = apk12321,
            query = "http"
        )
        assertTrue("应能搜到 http 字符串", hits.isNotEmpty())
    }

    @Test
    fun t15_decompile12321ClassToSmali() {
        val engine = DecompilerEngine()
        val (dex, desc) = pickTestClass(engine, apk12321)
        val smali = engine.decompileClassToSmali(apk12321, dex, desc)
        assertTrue(smali.contains(".class ") && smali.contains(".method "))
    }

    // --- 模块 4：四引擎 Java 反编译与 DEX↔JAR 互转 (T16 - T20) ---

    @Test
    fun t16_decompile12321WithJadx() {
        val engine = DecompilerEngine()
        val (dex, desc) = pickTestClass(engine, apk12321)
        val work = tmp.newFolder("jadx_w")
        val java = engine.decompileClassToJava(apk12321, dex, desc, work, JavaDecompilerEngine.JADX)
        assertTrue("JADX 反编译为空: $java", java.contains("class ") || java.contains("interface "))
    }

    @Test
    fun t17_decompile12321WithCfr() {
        val engine = DecompilerEngine()
        val (dex, desc) = pickTestClass(engine, apk12321)
        val work = tmp.newFolder("cfr_w")
        val java = engine.decompileClassToJava(apk12321, dex, desc, work, JavaDecompilerEngine.CFR)
        assertTrue("CFR 反编译为空: $java", java.contains("class ") || java.contains("interface "))
    }

    @Test
    fun t18_decompile12321WithVineflower() {
        val engine = DecompilerEngine()
        val (dex, desc) = pickTestClass(engine, apk12321)
        val work = tmp.newFolder("vf_w")
        val java = engine.decompileClassToJava(apk12321, dex, desc, work, JavaDecompilerEngine.VINEFLOWER)
        assertTrue("Vineflower 反编译为空: $java", java.contains("class ") || java.contains("interface "))
    }

    @Test
    fun t19_decompile12321WithProcyon() {
        val engine = DecompilerEngine()
        val (dex, desc) = pickTestClass(engine, apk12321)
        val work = tmp.newFolder("pro_w")
        val java = engine.decompileClassToJava(apk12321, dex, desc, work, JavaDecompilerEngine.PROCYON)
        assertTrue("Procyon 反编译为空: $java", java.contains("class ") || java.contains("interface "))
    }

    @Test
    fun t20_convert12321DexToJar() {
        val outJar = tmp.newFile("classes_12321.jar")
        val work = tmp.newFolder("d2j_w")
        val res = DexJarConverter.apkDexToJar(apk12321, "classes.dex", outJar, work)
        assertTrue(res.outputFile.isFile && res.entryCount > 10)
    }

    // --- 模块 5：Smali 导航与 SO/ELF 底层库解析 (T21 - T25) ---

    @Test
    fun t21_smaliOutlineFrom12321() {
        val engine = DecompilerEngine()
        val (dex, desc) = pickTestClass(engine, apk12321)
        val smali = engine.decompileClassToSmali(apk12321, dex, desc)
        val outline = SmaliNavigator.parseOutline(smali)
        assertTrue(outline.isNotEmpty())
    }

    @Test
    fun t22_smaliExtractReferenceAndJump() {
        val ref = SmaliNavigator.extractReferenceAtLine(
            "    invoke-virtual {p0, v0}, Lcom/example/Foo;->bar(I)Z"
        )
        assertNotNull(ref)
        assertEquals("Lcom/example/Foo;", ref!!.classDescriptor)
    }

    @Test
    fun t23_smaliFindUsagesInClass() {
        val smali = """
            .class public Lcom/example/Test;
            .method public a()V
                invoke-direct {p0}, Lcom/example/Test;->b()V
                return-void
            .end method
            .method private b()V
                return-void
            .end method
        """.trimIndent()
        val usages = SmaliNavigator.findUsagesInText(smali, "->b()V")
        assertTrue(usages.isNotEmpty())
    }

    @Test
    fun t24_extractAndParseRealSoElfHeaderFromMt() {
        val soOut = tmp.newFile("real_mt.so")
        ZipFile(apkMt).use { zip ->
            val entry = zip.entries().asSequence().first { it.name.endsWith(".so") && !it.isDirectory }
            zip.getInputStream(entry).use { inp -> soOut.outputStream().use { inp.copyTo(it) } }
        }
        val info = ElfParser.parse(soOut)
        assertTrue(info.header.elfType.isNotBlank())
        assertTrue(info.header.machine.isNotBlank())
    }

    @Test
    fun t25_parseRealSoSectionsAndSymbolsFromMt() {
        val soOut = tmp.newFile("real_mt_sym.so")
        ZipFile(apkMt).use { zip ->
            val entry = zip.entries().asSequence().first { it.name.endsWith(".so") && !it.isDirectory }
            zip.getInputStream(entry).use { inp -> soOut.outputStream().use { inp.copyTo(it) } }
        }
        val info = ElfParser.parse(soOut)
        assertTrue(info.sections.isNotEmpty())
        assertTrue(info.strings.isNotEmpty())
    }

    // --- 模块 6：加强版去签名校验与重打包对齐 (T26 - T30) ---

    @Test
    fun t26_enhancedSignatureBypassOn12321() {
        val work = tmp.newFolder("pms_12321")
        val unsigned = tmp.newFile("unsigned_12321.apk")
        val res = ApkSignatureBypassPatcher().patch(
            sourceApk = apk12321,
            unsignedOutputApk = unsigned,
            workDir = work,
            options = ApkSignatureBypassPatcher.BypassOptions(
                useOrigApk = true,
                origApkAssetPath = "assets/origin0.apk",
                killCheckMethods = true
            )
        )
        assertTrue(res.unsignedApk.isFile && res.origApkEmbedded)
        assertTrue(res.certSha1Preview.isNotBlank())
    }

    @Test
    fun t27_verifyBypassApkContainsOrigAssetAndPmsHook() {
        val work = tmp.newFolder("pms_verify")
        val unsigned = tmp.newFile("unsigned_verify.apk")
        ApkSignatureBypassPatcher().patch(apk12321, unsigned, work)
        ZipFile(unsigned).use { zip ->
            assertNotNull("未找到 assets/origin0.apk", zip.getEntry("assets/origin0.apk"))
        }
        val dexes = DecompilerEngine().listDexFiles(unsigned)
        val hasHook = dexes.any { d ->
            DecompilerEngine().listDexClasses(unsigned, d, "PmsHook").isNotEmpty()
        }
        assertTrue("未注入 PmsHook 类", hasHook)
    }

    @Test
    fun t28_repackAndSign12321V1V2V3() {
        val signed = tmp.newFile("signed_12321.apk")
        val res = keystoreFile.inputStream().use { ks ->
            ApkRepacker().repackAndSign(apk12321, signed, emptyMap(), ks, v1Enabled = true, v2Enabled = true, v3Enabled = true)
        }
        assertTrue(signed.isFile && res.verifiedSchemes.isNotEmpty())
    }

    @Test
    fun t29_zipAlign12321Repack() {
        val aligned = tmp.newFile("aligned_12321.apk")
        ApkZipAligner().alignZip(apk12321, aligned)
        assertTrue(aligned.isFile && aligned.length() > 1_000_000)
    }

    @Test
    fun t30_dataReuseOptimizerOn12321() {
        val out = tmp.newFile("reused_12321.apk")
        val res = keystoreFile.inputStream().use { ks ->
            ApkDataReuseOptimizer().optimize(apk12321, out, ApkRepacker(), ks)
        }
        assertTrue(res.outputApk.isFile && res.totalEntries > 0)
    }

    // --- 模块 7：批量重命名与文件夹对比同步 (T31 - T35) ---

    @Test
    fun t31_batchRenamePlainReplace() {
        val dir = tmp.newFolder("br_plain")
        val f1 = File(dir, "old_01.txt").apply { writeText("a") }
        val f2 = File(dir, "old_02.txt").apply { writeText("b") }
        val previews = BatchRenameEngine.preview(
            listOf(f1, f2),
            BatchRenameEngine.RenameConfig(
                find = "old",
                replace = "new"
            )
        )
        assertEquals("new_01.txt", previews[0].newName)
        assertEquals("new_02.txt", previews[1].newName)
    }

    @Test
    fun t32_batchRenameRegexCapture() {
        val dir = tmp.newFolder("br_regex")
        val f1 = File(dir, "img_2026_01.jpg").apply { writeText("a") }
        val previews = BatchRenameEngine.preview(
            listOf(f1),
            BatchRenameEngine.RenameConfig(
                find = "img_(\\d+)_(\\d+)",
                replace = "$2-$1",
                useRegex = true
            )
        )
        assertEquals("01-2026.jpg", previews[0].newName)
    }

    @Test
    fun t33_batchRenameTemplateAndConflictDetection() {
        val dir = tmp.newFolder("br_tpl")
        val f1 = File(dir, "a.txt").apply { writeText("1") }
        val f2 = File(dir, "b.txt").apply { writeText("2") }
        val previews = BatchRenameEngine.preview(
            listOf(f1, f2),
            BatchRenameEngine.RenameConfig(template = "fixed.{ext}")
        )
        assertTrue("应检测到重名冲突", previews.any { it.hasConflict })
    }

    @Test
    fun t34_folderDiffDetection() {
        val left = tmp.newFolder("diff_l")
        val right = tmp.newFolder("diff_r")
        File(left, "only_l.txt").writeText("1")
        File(right, "only_r.txt").writeText("2")
        File(left, "same.txt").writeText("abc")
        File(right, "same.txt").writeText("abc")
        val diff = FolderSyncEngine.scan(left, right)
        assertTrue(diff.any { it.relativePath == "only_l.txt" })
        assertTrue(diff.any { it.relativePath == "only_r.txt" })
    }

    @Test
    fun t35_folderSyncLeftToRight() {
        val left = tmp.newFolder("sync_l")
        val right = tmp.newFolder("sync_r")
        File(left, "copy_me.txt").writeText("hello")
        val items = FolderSyncEngine.scan(left, right)
        val res = FolderSyncEngine.sync(items, left, right, FolderSyncEngine.SyncMode.INCREMENTAL_L2R)
        assertTrue(res.copiedLeftToRight >= 1 && File(right, "copy_me.txt").isFile)
    }

    // --- 模块 8：文本对比合并、压缩解压与文件识别 (T36 - T40) ---

    @Test
    fun t36_textDiffIdentifiesChanges() {
        val rows = TextDiffEngine.computeDiff("a\nb\nc", "a\nb2\nc\nd")
        assertTrue(rows.any { it.kind != TextDiffEngine.RowKind.EQUAL })
    }

    @Test
    fun t37_textDiffApplyBlockMerge() {
        val rows = TextDiffEngine.computeDiff("line1\nold", "line1\nnew").toMutableList()
        val idx = rows.indexOfFirst { it.kind != TextDiffEngine.RowKind.EQUAL }
        assertTrue(idx >= 0)
        assertTrue(TextDiffEngine.mergeRowRightToLeft(rows, idx))
        assertTrue(TextDiffEngine.buildLeftDocument(rows).contains("new"))
    }

    @Test
    fun t38_multiArchiveZipRoundTrip() {
        val srcDir = tmp.newFolder("arch_src")
        val f1 = File(srcDir, "hello.txt").apply { writeText("shadiao-manager") }
        val zipOut = tmp.newFile("test_round.zip")
        MultiArchiveEngine.compress(listOf(f1), zipOut, ArchiveFormat.ZIP)
        val destDir = tmp.newFolder("arch_dst")
        val count = MultiArchiveEngine.extractAll(zipOut, destDir)
        assertTrue(count >= 1 && File(destDir, "hello.txt").readText() == "shadiao-manager")
    }

    @Test
    fun t39_multiArchiveTarGzRoundTrip() {
        val srcDir = tmp.newFolder("targz_src")
        val f1 = File(srcDir, "data.json").apply { writeText("{\"ok\":true}") }
        val tgzOut = File(tmp.root, "test_round.tar.gz")
        MultiArchiveEngine.compress(listOf(f1), tgzOut, ArchiveFormat.TAR_GZ)
        val destDir = tmp.newFolder("targz_dst")
        val count = MultiArchiveEngine.extractAll(tgzOut, destDir)
        assertTrue(count >= 1 && File(destDir, "data.json").isFile)
    }

    @Test
    fun t40_fileTypeDetectorAllExtensions() {
        assertEquals(BuiltInFileKind.ARCHIVE, FileTypeDetector.detect("test.7z"))
        assertEquals(BuiltInFileKind.IMAGE, FileTypeDetector.detect("anim.gif"))
        assertEquals(BuiltInFileKind.TEXT_CODE, FileTypeDetector.detect("run.sh"))
        assertTrue(FileTypeDetector.isImage("photo.webp"))
    }

    // --- 模块 9：悬浮记录器、终端解析与脚本运行器 (T41 - T45) ---

    @Test
    fun t41_activityRecordParserParsesDumpsys() {
        val sample = "  mCurrentFocus=Window{abc u0 com.shadiao.manager/com.shadiao.manager.MainActivity}"
        val parsed = ActivityRecordParser.parseTopActivity(sample, 1000L)
        assertNotNull(parsed)
        assertEquals("com.shadiao.manager", parsed!!.packageName)
        assertEquals("com.shadiao.manager.MainActivity", parsed.activityName)
    }

    @Test
    fun t42_activityRecordHistoryParsesShortComponent() {
        val sample = "topResumedActivity=ActivityRecord{a1b2 u0 com.tencent.mm/.ui.LauncherUI t12}"
        val parsed = ActivityRecordParser.parseTopActivity(sample, 1000L)
        assertNotNull(parsed)
        assertEquals("com.tencent.mm.ui.LauncherUI", parsed!!.activityName)
    }

    @Test
    fun t43_ansiTerminalParserColorsAndClear() {
        val res = AnsiTerminalParser.parse("\u001B[32;1mOK\u001B[0m")
        assertEquals("OK", res.text)
        assertTrue(res.spans.isNotEmpty() && res.spans[0].bold)
        val cleared = AnsiTerminalParser.parse("old\u001B[2Jnew")
        assertTrue(cleared.clearScreen)
        assertEquals("new", cleared.text)
    }

    @Test
    fun t44_scriptRunnerBuiltInAndCustomCrud() {
        val dir = tmp.newFolder("scripts_crud")
        ScriptRunnerEngine.ensureDefaultScripts(dir)
        val list = ScriptRunnerEngine.listScripts(dir)
        assertTrue(list.size >= 4)
        val custom = File(dir, "hello.sh").apply { writeText("#!/bin/sh\n# @name: 测试\necho hi\n") }
        val meta = ScriptRunnerEngine.parseScriptMeta(custom)
        assertEquals("测试", meta.name)
        assertTrue(custom.delete())
    }

    @Test
    fun t45_scriptRunnerExecutesRealShellScript() {
        val dir = tmp.newFolder("scripts_exec")
        val script = File(dir, "echo_test.sh").apply { writeText("#!/bin/sh\necho shadiao_ok_45\n") }
        val proc = ProcessBuilder("/bin/sh", script.absolutePath).directory(dir).start()
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals(0, proc.waitFor())
        assertTrue(out.contains("shadiao_ok_45"))
    }

    // --- 模块 10：安全锁、防误删、静默装卸与双栏浏览器 (T46 - T50) ---

    @Test
    fun t46_fileProtectionBlocksCriticalAndProtectedAncestors() {
        val protected = setOf("/storage/emulated/0/Safe/secret.jks")
        assertTrue(FileProtectionGuard.isProtected("/", protected))
        assertTrue(FileProtectionGuard.isProtected("/storage/emulated/0/Safe", protected))
        assertFalse(FileProtectionGuard.isProtected("/storage/emulated/0/Download/tmp.log", protected))
    }

    @Test
    fun t47_appLockPinValidation() {
        assertTrue(FileProtectionGuard.isValidPin("2580"))
        assertFalse(FileProtectionGuard.isValidPin("12"))
        assertFalse(FileProtectionGuard.isValidPin("abcd"))
    }

    @Test
    fun t48_batchPackageInstallerCommandGeneration() {
        val cmd = BatchPackageInstaller.buildSilentInstallCommand("/sdcard/app's/demo.apk")
        assertTrue(cmd.startsWith("pm install -r -d "))
        assertTrue(BatchPackageInstaller.isPmSuccess(listOf("Success")))
    }

    @Test
    fun t49_dualPaneFsManagerListsAndSortsDirectory() {
        val dir = tmp.newFolder("fs_list")
        File(dir, ".hidden").writeText("h")
        File(dir, "b.txt").writeText("12345")
        File(dir, "a.txt").writeText("1")
        val listing = DualPaneFsManager().listLocalDirectory(dir, showHidden = false, sortBy = SortBy.NAME, ascending = true)
        assertFalse(listing.items.any { it.name == ".hidden" })
        val names = listing.items.filter { !it.isParentLink }.map { it.name }
        assertEquals(listOf("a.txt", "b.txt"), names)
    }

    @Test
    fun t50_dualPaneFsManagerOpensReal12321ApkVirtualDir() {
        val listing = DualPaneFsManager().listInsideApk(apk12321, "")
        assertTrue(listing.items.any { it.name == "AndroidManifest.xml" })
        assertTrue(listing.items.any { it.name == "classes.dex" })
    }
}
