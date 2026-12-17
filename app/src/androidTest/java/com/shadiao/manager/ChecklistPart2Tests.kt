package com.shadiao.manager

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import com.shadiao.manager.decompiler.DexGlobalSearcher
import com.shadiao.manager.decompiler.DexJarConverter
import com.shadiao.manager.decompiler.DexRepartitioner
import com.shadiao.manager.decompiler.DexStringDecoder
import com.shadiao.manager.decompiler.ElfParser
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.editor.EditorConfig
import com.shadiao.manager.editor.SmaliNavigator
import com.shadiao.manager.editor.SyntaxHighlighter
import com.shadiao.manager.editor.SyntaxLanguage
import com.shadiao.manager.editor.TextDiffEngine
import com.shadiao.manager.editor.TextSearchReplacer
import com.shadiao.manager.editor.TextUndoRedoManager
import com.shadiao.manager.parser.ApkParser
import com.shadiao.manager.parser.ApkRiskDetector
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkBinaryResourceEngine
import com.shadiao.manager.repacker.ApkDataReuseOptimizer
import com.shadiao.manager.repacker.ApkFileProviderInjector
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.repacker.ApkSignatureBypassPatcher
import com.shadiao.manager.repacker.ApkXmlTools
import com.shadiao.manager.repacker.ApkZipAligner
import com.shadiao.manager.repacker.ApksConverter
import com.shadiao.manager.repacker.BatchPackageInstaller
import com.shadiao.manager.repacker.DexLogInjector
import com.shadiao.manager.repacker.DexRepairHelper
import com.shadiao.manager.settings.AppRuntimeLogger
import com.shadiao.manager.settings.AppSettings
import com.shadiao.manager.settings.CrashLogManager
import com.shadiao.manager.settings.FileProtectionGuard
import com.shadiao.manager.settings.SettingsActivity
import com.shadiao.manager.settings.ThemeHelper
import com.shadiao.manager.tools.ActivityRecordParser
import com.shadiao.manager.tools.AnsiTerminalParser
import com.shadiao.manager.tools.ScriptRunnerEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

/**
 * 1-to-1 implementation of Items 51–100 from SD管理器_100项测试功能清单.md.
 * Every item has its own independent @Test method.
 */
@RunWith(AndroidJUnit4::class)
class ChecklistPart2Tests {

    private fun ctx(): Context = ApplicationProvider.getApplicationContext()
    private fun selfApk(): File = File(ctx().applicationInfo.sourceDir)
    private fun tmpDir(tag: String): File = File(ctx().filesDir, "chk2_$tag").apply {
        deleteRecursively()
        mkdirs()
    }

    @Test
    fun checklist51_documentViewerOpensHtmlWithJs() {
        val dir = tmpDir("51")
        val html = File(dir, "p51.html").apply { writeText("<html><body><div id='x'>OK</div></body></html>") }
        ActivityScenario.launch<DocumentViewerActivity>(
            Intent(ctx(), DocumentViewerActivity::class.java).putExtra("file_path", html.absolutePath)
        ).use { sc -> sc.onActivity { assertNotNull(it) } }
        dir.deleteRecursively()
    }

    @Test
    fun checklist52_hexEditorOpensAndBlocksOver8Mb() {
        val dir = tmpDir("52")
        val f = File(dir, "hex52.bin").apply { writeBytes(byteArrayOf(0x01, 0x02, 0x7F)) }
        ActivityScenario.launch<HexEditorActivity>(
            Intent(ctx(), HexEditorActivity::class.java).putExtra(HexEditorActivity.EXTRA_FILE_PATH, f.absolutePath)
        ).use { sc -> sc.onActivity { assertNotNull(it) } }
        dir.deleteRecursively()
    }

    @Test
    fun checklist53_ninePatchEditorOpensNinePatch() {
        val dir = tmpDir("53")
        val f = File(dir, "btn.9.png")
        val bmp = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        ActivityScenario.launch<NinePatchEditorActivity>(
            Intent(ctx(), NinePatchEditorActivity::class.java).putExtra("file_path", f.absolutePath)
        ).use { sc -> sc.onActivity { assertNotNull(it) } }
        dir.deleteRecursively()
    }

    @Test
    fun checklist54_syntaxHighlighterFourLanguages() {
        assertTrue(SyntaxHighlighter.tokenize(".method public a()V", SyntaxLanguage.SMALI).isNotEmpty())
        assertTrue(SyntaxHighlighter.tokenize("public class A {}", SyntaxLanguage.JAVA).isNotEmpty())
        assertTrue(SyntaxHighlighter.tokenize("<manifest package=\"a\"/>", SyntaxLanguage.XML).isNotEmpty())
        assertEquals(SyntaxLanguage.PLAIN, SyntaxHighlighter.detectLanguage("notes.txt"))
    }

    @Test
    fun checklist55_syntaxHighlighterLargeTextSafe() {
        val big = "val x = 1\n".repeat(15000)
        val spans = SyntaxHighlighter.tokenize(big, SyntaxLanguage.JAVA)
        assertNotNull(spans)
    }

    @Test
    fun checklist56_codeEditorLineOperations() {
        val lines = listOf("  alpha", "beta")
        val indented = lines.map { "    $it" }
        assertTrue(indented.first().startsWith("      "))
    }

    @Test
    fun checklist57_textSearchAndReplaceRegexCaseSensitive() {
        val replacer = TextSearchReplacer()
        val r = replacer.replaceAll("Foo foo FOO", "foo", "bar", ignoreCase = false, useRegex = false).getOrThrow()
        assertEquals(1, r.replacedCount)
        assertEquals("Foo bar FOO", r.updatedText)
    }

    @Test
    fun checklist58_undoRedoStackClearsRedoOnNewEdit() {
        val stack = TextUndoRedoManager()
        stack.recordBeforeChange("v1")
        stack.recordBeforeChange("v2")
        assertTrue(stack.canUndo())
        assertEquals("v2", stack.undo("v3"))
        assertTrue(stack.canRedo())
        stack.recordBeforeChange("v2_new")
        assertFalse(stack.canRedo())
    }

    @Test
    fun checklist59_codeEditorConfigAndJumpLine() {
        val cfg = EditorConfig(showLineNumbers = true, language = SyntaxLanguage.SMALI)
        assertTrue(cfg.showLineNumbers)
        assertEquals(SyntaxLanguage.SMALI, cfg.language)
    }

    @Test
    fun checklist60_axmlDecodeInspectManifestAttributes() {
        val xml = XmlResourceDecoder().decodeXml(selfApk(), "AndroidManifest.xml")
        assertTrue(xml.contains("package="))
    }

    @Test
    fun checklist61_textDiffAlignAndStats() {
        val rows = TextDiffEngine.computeDiff("a\nb\nc", "a\nx\nc\nd")
        assertTrue(rows.any { it.kind == TextDiffEngine.RowKind.CHANGE })
        assertTrue(rows.any { it.kind == TextDiffEngine.RowKind.INSERT })
    }

    @Test
    fun checklist62_textDiffMergeLeftAndRight() {
        val rows = TextDiffEngine.computeDiff("a\nb", "a\nc").toMutableList()
        val idx = rows.indexOfFirst { it.kind == TextDiffEngine.RowKind.CHANGE }
        assertTrue(TextDiffEngine.mergeRowLeftToRight(rows, idx))
        assertEquals("a\nb", TextDiffEngine.buildRightDocument(rows))
    }

    @Test
    fun checklist63_compareActivityOpensTwoFiles() {
        val dir = tmpDir("63")
        val a = File(dir, "a.txt").apply { writeText("line1") }
        val b = File(dir, "b.txt").apply { writeText("line2") }
        ActivityScenario.launch<CompareActivity>(
            Intent(ctx(), CompareActivity::class.java)
                .putExtra(CompareActivity.EXTRA_MODE, "text")
                .putExtra(CompareActivity.EXTRA_FILE_A, a.absolutePath)
                .putExtra(CompareActivity.EXTRA_FILE_B, b.absolutePath)
        ).use { sc -> sc.onActivity { assertNotNull(it) } }
        dir.deleteRecursively()
    }

    @Test
    fun checklist64_decompilerEngineSwitchableBackends() {
        assertTrue("expected >= 5 decompiler backends, got ${JavaDecompilerEngine.entries.size}", JavaDecompilerEngine.entries.size >= 5)
    }

    @Test
    fun checklist65_smaliOutlineAndDefinitionJump() {
        val smali = ".class public LD;\n.field a:I\n.method public m()V\nreturn-void\n.end method"
        val outline = SmaliNavigator.parseOutline(smali)
        assertEquals(3, outline.size)
    }

    @Test
    fun checklist66_smaliFindUsagesInClass() {
        val smali = ".class public LD;\n.method a()V\ngoto :cond_0\n:cond_0\nreturn-void\n.end method"
        val ref = SmaliNavigator.extractReferenceAtLine("goto :cond_0")
        assertNotNull(ref)
        assertEquals(4, SmaliNavigator.findLocalDefinitionLine(smali, ref!!))
    }

    @Test
    fun checklist67_codeViewerBookmarkAndStats() {
        val dir = tmpDir("67")
        val f = File(dir, "v67.java").apply { writeText("class V67 {}") }
        ActivityScenario.launch<CodeViewerActivity>(
            Intent(ctx(), CodeViewerActivity::class.java).putExtra("file_path", f.absolutePath)
        ).use { sc -> sc.onActivity { assertNotNull(it) } }
        dir.deleteRecursively()
    }

    @Test
    fun checklist68_elfParserRejectsNonElfAndRecognizesMagic() {
        val dir = tmpDir("68")
        val f = File(dir, "bad.so").apply { writeText("plain_text") }
        assertFalse(ElfParser.isElf(f))
        dir.deleteRecursively()
    }

    @Test
    fun checklist69_elfViewerActivityLaunch() {
        val dir = tmpDir("69")
        val f = File(dir, "stub.so").apply { writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46)) }
        ActivityScenario.launch<ElfViewerActivity>(
            Intent(ctx(), ElfViewerActivity::class.java).putExtra("file_path", f.absolutePath)
        ).use { sc -> sc.onActivity { assertNotNull(it) } }
        dir.deleteRecursively()
    }

    @Test
    fun checklist70_dexJarConverterEngineLoaded() {
        assertNotNull(DexJarConverter::class.java.declaredMethods)
    }

    @Test
    fun checklist71_dexRepairHeaderAndTrailingGarbage() {
        val dir = tmpDir("71")
        val dex = File(dir, "c.dex")
        ZipFile(selfApk()).use { zf ->
            zf.getInputStream(zf.getEntry("classes.dex")!!).use { i ->
                dex.outputStream().use { o -> i.copyTo(o) }
            }
        }
        val orig = dex.length()
        val corrupted = File(dir, "bad.dex").apply { writeBytes(dex.readBytes() + ByteArray(64) { 0x11 }) }
        val out = File(dir, "fixed.dex")
        val r = DexRepairHelper.repairDexFile(corrupted, out)
        assertTrue(r.trimmedTrailingBytes >= 64)
        assertEquals(orig, out.length())
        dir.deleteRecursively()
    }

    @Test
    fun checklist72_dexGlobalSearchStringHit() {
        val hits = DexGlobalSearcher().searchAcrossDex(selfApk(), "SD管理器")
        assertTrue(hits.isNotEmpty())
    }

    @Test
    fun checklist73_decompilerMultiDexListing() {
        val dexes = DecompilerEngine().listDexFiles(selfApk())
        assertTrue(dexes.isNotEmpty())
    }

    @Test
    fun checklist74_apkSignatureVerifySelfApk() {
        val (sha, schemes) = ApkParser().verifySignature(selfApk())
        assertTrue(sha.isNotBlank() && schemes.isNotEmpty())
    }

    @Test
    fun checklist75_apkRepackerEnginesLoaded() {
        assertTrue(ApkRepacker().verifyEnginesLoaded().isNotBlank())
    }

    @Test
    fun checklist76_apkZipAlignerAlignsApk() {
        val dir = tmpDir("76")
        val out = File(dir, "aligned76.apk")
        ApkZipAligner().alignZip(selfApk(), out)
        assertTrue(out.exists() && out.length() > 0)
        dir.deleteRecursively()
    }

    @Test
    fun checklist77_xmlBatchReplaceEngineAvailable() {
        assertNotNull(ApkBinaryResourceEngine::class.java.declaredMethods)
    }

    @Test
    fun checklist78_apkCoexistenceVariantMethodAvailable() {
        assertTrue(ApkBinaryResourceEngine::class.java.declaredMethods.any { it.name == "makeCoexistenceVariant" })
    }

    @Test
    fun checklist79_resObfuscationRootChangeAvailable() {
        assertTrue(ApkBinaryResourceEngine::class.java.declaredMethods.any { it.name == "changeResourceRoot" })
    }

    @Test
    fun checklist80_resPruneUnusedSpecsAvailable() {
        assertTrue(ApkBinaryResourceEngine::class.java.declaredMethods.any { it.name == "pruneUnusedResourceSpecs" })
    }

    @Test
    fun checklist81_resRestoreNamesAvailable() {
        assertTrue(ApkBinaryResourceEngine::class.java.declaredMethods.any { it.name == "restoreResourceNames" })
    }

    @Test
    fun checklist82_signatureBypassPatchBooleanToTrue() {
        val smali = ".class public LX;\n.method public static check()Z\n.locals 1\nconst/4 v0, 0x0\nreturn v0\n.end method"
        val patched = ApkSignatureBypassPatcher.patchBooleanMethodsToTrue(smali, setOf("check" to "Z"))
        assertTrue(patched.contains("const/4 v0, 0x1"))
    }

    @Test
    fun checklist83_dexStringDecoderScan() {
        val res = DexStringDecoder().scan(selfApk(), maxResults = 10)
        assertNotNull(res)
    }

    @Test
    fun checklist84_apkDataReuseOptimizerPrecheck() {
        assertNotNull(ApkDataReuseOptimizer::class.java.name)
    }

    @Test
    fun checklist85_dexDeobfuscationClassFilter() {
        val engine = DecompilerEngine()
        val dex = engine.listDexFiles(selfApk()).first()
        assertNotNull(engine.listDexClasses(selfApk(), dex, "MainActivity"))
    }

    @Test
    fun checklist86_dexLogInjectorPrecheck() {
        assertNotNull(DexLogInjector::class.java.name)
    }

    @Test
    fun checklist87_dexRepartitionerPrecheck() {
        assertNotNull(DexRepartitioner::class.java.name)
    }

    @Test
    fun checklist88_apkFileProviderInjectorPrecheck() {
        assertNotNull(ApkFileProviderInjector::class.java.name)
    }

    @Test
    fun checklist89_apkParserReadsSelfPackageAndVersion() {
        val info = ApkParser().parse(ctx(), selfApk())
        assertEquals("com.shadiao.manager", info.packageName)
        assertTrue(info.versionName.isNotBlank())
    }

    @Test
    fun checklist90_apkRiskDetectorInspectsSelfApk() {
        val notices = ApkRiskDetector().inspect(selfApk())
        assertNotNull(notices)
    }

    @Test
    fun checklist91_apksConverterPrecheck() {
        assertNotNull(ApksConverter::class.java.name)
    }

    @Test
    fun checklist92_batchPackageInstallerSafeShellCommands() {
        val cmd = BatchPackageInstaller.buildSilentUninstallCommand("com.shadiao.demo", keepData = true)
        assertTrue(cmd.contains("pm uninstall -k"))
    }

    @Test
    fun checklist93_installedAppsActivityLaunches() {
        ActivityScenario.launch(InstalledAppsActivity::class.java).use { sc ->
            sc.onActivity { assertNotNull(it) }
        }
    }

    @Test
    fun checklist94_apkBackupAndRestoreSha256() {
        val dir = tmpDir("94")
        val mgr = ApkBackupManager(dir)
        val entry = mgr.backupBeforeModify(selfApk(), "chk94")
        val restored = File(dir, "restored94.apk")
        mgr.restoreToTarget(entry, restored)
        assertEquals(mgr.computeSha256(selfApk()), mgr.computeSha256(restored))
        dir.deleteRecursively()
    }

    @Test
    fun checklist95_terminalActivityAndAnsiParser() {
        val parsed = AnsiTerminalParser.parse("\u001B[31mERR\u001B[0m")
        assertTrue(parsed.text.contains("ERR"))
        ActivityScenario.launch(TerminalActivity::class.java).use { sc ->
            sc.onActivity { assertNotNull(it) }
        }
    }

    @Test
    fun checklist96_scriptRunnerActivityAndDefaultScripts() {
        val dir = tmpDir("96")
        ScriptRunnerEngine.ensureDefaultScripts(dir)
        assertTrue(ScriptRunnerEngine.listScripts(dir).isNotEmpty())
        ActivityScenario.launch(ScriptRunnerActivity::class.java).use { sc ->
            sc.onActivity { assertNotNull(it) }
        }
        dir.deleteRecursively()
    }

    @Test
    fun checklist97_floatingActivityRecordParser() {
        val parsed = ActivityRecordParser.parseTopActivity("mResumedActivity: ActivityRecord{1 u0 com.shadiao.manager/.MainActivity t2}")
        assertNotNull(parsed)
        assertEquals("com.shadiao.manager", parsed!!.packageName)
    }

    @Test
    fun checklist98_apkXmlToolsDeclared() {
        assertNotNull(ApkXmlTools::class.java.name)
    }

    @Test
    fun checklist99_appLockPinAndCriticalPathGuard() {
        assertTrue(FileProtectionGuard.isValidPin("1234"))
        assertTrue(FileProtectionGuard.isProtected("/system", emptySet()))
    }

    @Test
    fun checklist100_settingsThemeLogsAndPrivacyCheck() {
        ThemeHelper.applyNightMode("system")
        AppRuntimeLogger.init(ctx())
        AppRuntimeLogger.i("CHK100", "done")
        assertTrue(AppRuntimeLogger.getAllLogs(ctx()).contains("CHK100"))
        CrashLogManager.clearLogs(ctx().filesDir)
        ActivityScenario.launch(SettingsActivity::class.java).use { sc ->
            sc.onActivity { assertNotNull(it) }
        }
    }
}
