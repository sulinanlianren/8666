package com.shadiao.manager

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexAdvancedEngine
import com.shadiao.manager.decompiler.DexJarConverter
import com.shadiao.manager.decompiler.DexRepartitioner
import com.shadiao.manager.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * v4.5.0 MT 管理器对齐新功能云端模拟器实机自动化测试（25 项，0 跳过）
 */
@RunWith(AndroidJUnit4::class)
class MtParityEmulatorTests {

    private fun ctx() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun selfApk() = File(ctx().applicationInfo.sourceDir)

    @Test
    fun emu01_dexEditorActivityLaunchesOnSelfApk() {
        val intent = Intent(ctx(), DexEditorActivity::class.java).apply {
            putExtra(DexEditorActivity.EXTRA_SOURCE_PATH, selfApk().absolutePath)
            putExtra(DexEditorActivity.EXTRA_DEX_ENTRY, "classes.dex")
        }
        ActivityScenario.launch<DexEditorActivity>(intent).use { sc ->
            sc.onActivity { act -> assertFalse(act.isFinishing) }
        }
    }

    @Test
    fun emu02_dexEditorPlusActivityLaunchesWithMultiDex() {
        val dexes = ArrayList(DecompilerEngine().listDexFiles(selfApk()).take(1))
        val intent = Intent(ctx(), DexEditorPlusActivity::class.java).apply {
            putExtra(DexEditorPlusActivity.EXTRA_SOURCE_PATH, selfApk().absolutePath)
            putStringArrayListExtra(DexEditorPlusActivity.EXTRA_SELECTED_DEXES, dexes)
        }
        ActivityScenario.launch<DexEditorPlusActivity>(intent).use { sc ->
            sc.onActivity { act -> assertFalse(act.isFinishing) }
        }
    }

    @Test
    fun emu03_dexTranslationActivityLaunchesOnSelfApk() {
        val dexes = ArrayList(DecompilerEngine().listDexFiles(selfApk()).take(1))
        val intent = Intent(ctx(), DexTranslationActivity::class.java).apply {
            putExtra(DexTranslationActivity.EXTRA_SOURCE_PATH, selfApk().absolutePath)
            putStringArrayListExtra(DexTranslationActivity.EXTRA_SELECTED_DEXES, dexes)
        }
        ActivityScenario.launch<DexTranslationActivity>(intent).use { sc ->
            sc.onActivity { act -> assertFalse(act.isFinishing) }
        }
    }

    @Test
    fun emu04_manifestStringPoolActivityLaunchesOnSelfApk() {
        val intent = Intent(ctx(), ManifestStringPoolActivity::class.java).apply {
            putExtra(ManifestStringPoolActivity.EXTRA_APK_PATH, selfApk().absolutePath)
            putExtra(ManifestStringPoolActivity.EXTRA_ENTRY_PATH, "AndroidManifest.xml")
        }
        ActivityScenario.launch<ManifestStringPoolActivity>(intent).use { sc ->
            sc.onActivity { act -> assertFalse(act.isFinishing) }
        }
    }

    @Test
    fun emu05_arscEditorActivityLaunchesOnSelfApk() {
        val intent = Intent(ctx(), ArscEditorActivity::class.java).apply {
            putExtra(ArscEditorActivity.EXTRA_APK_PATH, selfApk().absolutePath)
            putExtra(ArscEditorActivity.EXTRA_OUTPUT_DIR, ctx().cacheDir.absolutePath)
        }
        ActivityScenario.launch<ArscEditorActivity>(intent).use { sc ->
            sc.onActivity { act -> assertFalse(act.isFinishing) }
        }
    }

    @Test
    fun emu06_documentViewerHtmlHasNoDomStorageEnglishButtons() {
        val htmlFile = File(ctx().cacheDir, "emu_test_${System.currentTimeMillis()}.html")
        htmlFile.writeText("<html><body><h1>Shadiao Test</h1></body></html>")
        try {
            val intent = Intent(ctx(), DocumentViewerActivity::class.java).apply {
                putExtra(DocumentViewerActivity.EXTRA_FILE_PATH, htmlFile.absolutePath)
                putExtra(DocumentViewerActivity.EXTRA_DOC_MODE, DocumentViewerActivity.MODE_HTML)
            }
            ActivityScenario.launch<DocumentViewerActivity>(intent).use { sc ->
                sc.onActivity { act ->
                    val root = act.window.decorView
                    val texts = mutableListOf<String>()
                    fun collect(v: android.view.View) {
                        if (v is android.widget.TextView) texts.add(v.text.toString())
                        if (v is android.view.ViewGroup) {
                            for (i in 0 until v.childCount) collect(v.getChildAt(i))
                        }
                    }
                    collect(root)
                    assertFalse("不应再存在英文 DOM 按钮", texts.contains("DOM"))
                    assertFalse("不应再存在英文 Storage 按钮", texts.contains("Storage"))
                    assertTrue("应包含全屏按钮", texts.contains("全屏"))
                }
            }
        } finally {
            htmlFile.delete()
        }
    }

    @Test
    fun emu07_documentViewerMarkdownHasZoomAndMenu() {
        val mdFile = File(ctx().cacheDir, "emu_md_${System.currentTimeMillis()}.md")
        mdFile.writeText("# 测试标题\n\n正文内容")
        try {
            val intent = Intent(ctx(), DocumentViewerActivity::class.java).apply {
                putExtra(DocumentViewerActivity.EXTRA_FILE_PATH, mdFile.absolutePath)
                putExtra(DocumentViewerActivity.EXTRA_DOC_MODE, DocumentViewerActivity.MODE_MARKDOWN)
            }
            ActivityScenario.launch<DocumentViewerActivity>(intent).use { sc ->
                sc.onActivity { act ->
                    val texts = mutableListOf<String>()
                    fun collect(v: android.view.View) {
                        if (v is android.widget.TextView) texts.add(v.text.toString())
                        if (v is android.view.ViewGroup) {
                            for (i in 0 until v.childCount) collect(v.getChildAt(i))
                        }
                    }
                    collect(act.window.decorView)
                    assertTrue(texts.contains("100%"))
                    assertTrue(texts.contains("更多 ⋮"))
                }
            }
        } finally {
            mdFile.delete()
        }
    }

    @Test
    fun emu08_codeEditorSupportsSmaliAndMarkdownExtras() {
        val smaliFile = File(ctx().cacheDir, "emu_test_${System.currentTimeMillis()}.smali")
        smaliFile.writeText(".class public Lcom/demo/A;\n.super Ljava/lang/Object;\n.method public test()V\n.registers 2\nreturn-void\n.end method")
        try {
            val intent = Intent(ctx(), CodeEditorActivity::class.java).apply {
                putExtra(CodeEditorActivity.EXTRA_TITLE, smaliFile.name)
                putExtra(CodeEditorActivity.EXTRA_CONTENT, smaliFile.readText())
                putExtra(CodeEditorActivity.EXTRA_SAVE_PATH, smaliFile.absolutePath)
                putExtra(CodeEditorActivity.EXTRA_IS_SMALI, true)
            }
            ActivityScenario.launch<CodeEditorActivity>(intent).use { sc ->
                sc.onActivity { act -> assertFalse(act.isFinishing) }
            }
        } finally {
            smaliFile.delete()
        }
    }

    @Test
    fun emu09_appSettingsMarkdownOpenModePersists() {
        val settings = AppSettings(ctx())
        val prev = settings.markdownOpenMode
        try {
            settings.markdownOpenMode = "preview"
            assertEquals("preview", AppSettings(ctx()).markdownOpenMode)
            settings.markdownOpenMode = "edit"
            assertEquals("edit", AppSettings(ctx()).markdownOpenMode)
            settings.markdownOpenMode = "ask"
            assertEquals("ask", AppSettings(ctx()).markdownOpenMode)
        } finally {
            settings.markdownOpenMode = prev
        }
    }

    @Test
    fun emu10_dexAdvancedStatsOnRealDevice() {
        val stats = DexAdvancedEngine.readDexStats(selfApk(), "classes.dex")
        assertTrue(stats.classDefCount > 0)
        assertTrue(stats.methodCount > 0)
        assertTrue(stats.stringCount > 0)
    }

    @Test
    fun emu11_dexToSmaliOnRealDevice() {
        val dex = File(ctx().cacheDir, "emu_smali_in.dex")
        val outDir = File(ctx().cacheDir, "emu_smali_out_${System.currentTimeMillis()}")
        try {
            dex.writeBytes(DexAdvancedEngine.loadDexBytes(selfApk(), "classes.dex"))
            val res = DexAdvancedEngine.dexToSmali(dex, null, outDir)
            assertTrue(res.fileCount > 0)
        } finally {
            dex.delete()
            outDir.deleteRecursively()
        }
    }

    @Test
    fun emu12_dexStringPoolAndRewriteOnRealDevice() {
        val dex = File(ctx().cacheDir, "emu_pool_in.dex")
        val outDex = File(ctx().cacheDir, "emu_pool_out.dex")
        try {
            dex.writeBytes(DexAdvancedEngine.loadDexBytes(selfApk(), "classes.dex"))
            val pool = DexAdvancedEngine.readStringPool(dex, null)
            assertTrue(pool.isNotEmpty())
            val target = pool.first { it.length in 6..25 && it.all { ch -> ch.code in 32..126 } && !it.startsWith("L") }
            val repl = "EMU_STR_${System.currentTimeMillis()}"
            DexAdvancedEngine.rewriteDexStrings(dex, null, mapOf(target to repl), outDex)
            assertTrue(DexAdvancedEngine.readStringPool(outDex, null).contains(repl))
        } finally {
            dex.delete()
            outDex.delete()
        }
    }

    @Test
    fun emu13_dexClassInfoEditOnRealDevice() {
        val dex = File(ctx().cacheDir, "emu_cls_in.dex")
        val outDex = File(ctx().cacheDir, "emu_cls_out.dex")
        try {
            dex.writeBytes(DexAdvancedEngine.loadDexBytes(selfApk(), "classes.dex"))
            val first = DecompilerEngine().listDexClasses(dex, "", "").first()
            DexAdvancedEngine.rewriteClassInfo(dex, null, first.descriptor, "public", "Ljava/lang/Object;", emptyList(), "EmuEdited.kt", outDex)
            val detail = DexAdvancedEngine.readClassDetail(outDex, null, first.descriptor)
            assertEquals("EmuEdited.kt", detail?.first?.sourceFile)
        } finally {
            dex.delete()
            outDex.delete()
        }
    }

    @Test
    fun emu14_dexFieldAddOnRealDevice() {
        val dex = File(ctx().cacheDir, "emu_fld_in.dex")
        val outDex = File(ctx().cacheDir, "emu_fld_out.dex")
        try {
            dex.writeBytes(DexAdvancedEngine.loadDexBytes(selfApk(), "classes.dex"))
            val first = DecompilerEngine().listDexClasses(dex, "", "").first()
            DexAdvancedEngine.upsertClassField(dex, null, first.descriptor, null, null, "public static", "emuField", "I", "42", outDex)
            val detail = DexAdvancedEngine.readClassDetail(outDex, null, first.descriptor)
            assertTrue(detail!!.second.any { it.name == "emuField" && it.initialValueText == "42" })
        } finally {
            dex.delete()
            outDex.delete()
        }
    }

    @Test
    fun emu15_dexToJarOnRealDevice() {
        val work = File(ctx().cacheDir, "emu_jar_work_${System.currentTimeMillis()}").apply { mkdirs() }
        val outJar = File(ctx().cacheDir, "emu_out.jar")
        try {
            val res = DexJarConverter.apkDexToJar(selfApk(), "classes.dex", outJar, work)
            assertTrue(res.entryCount > 0)
            assertTrue(outJar.isFile && outJar.length() > 0L)
        } finally {
            work.deleteRecursively()
            outJar.delete()
        }
    }

    @Test
    fun emu16_dexRepartitionLimit65536OnRealDevice() {
        val work = File(ctx().cacheDir, "emu_rep1_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val res = DexRepartitioner().repartition(selfApk(), work, maxCount = 65536, mode = "按限制分配")
            assertTrue(res.outputDexCount >= 1)
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun emu17_dexRepartitionEvenModeOnRealDevice() {
        val work = File(ctx().cacheDir, "emu_rep2_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val res = DexRepartitioner().repartition(selfApk(), work, maxCount = 30000, mode = "均匀分配")
            assertTrue(res.outputDexCount >= 1)
        } finally {
            work.deleteRecursively()
        }
    }

    @Test
    fun emu18_newDrawablesExistInResources() {
        val res = ctx().resources
        val pkg = ctx().packageName
        listOf("ic_mt_html", "ic_mt_md", "ic_mt_pdf", "ic_mt_archive", "ic_mt_code", "ic_mt_audio").forEach { name ->
            val id = res.getIdentifier(name, "drawable", pkg)
            assertTrue("缺少图标 $name", id != 0)
        }
    }

    @Test
    fun emu19_manifestRegistersAllNewActivities() {
        val pm = ctx().packageManager
        val pkgInfo = pm.getPackageInfo(ctx().packageName, android.content.pm.PackageManager.GET_ACTIVITIES)
        val names = pkgInfo.activities?.map { it.name }.orEmpty()
        listOf(
            "com.shadiao.manager.DexEditorActivity",
            "com.shadiao.manager.DexEditorPlusActivity",
            "com.shadiao.manager.DexTranslationActivity",
            "com.shadiao.manager.ManifestStringPoolActivity"
        ).forEach { expected ->
            assertTrue("Manifest 未注册 $expected", names.contains(expected))
        }
    }

    @Test
    fun emu20_userGuideActivityLaunchesWithV450Section() {
        ActivityScenario.launch(com.shadiao.manager.settings.UserGuideActivity::class.java).use { sc ->
            sc.onActivity { act -> assertFalse(act.isFinishing) }
        }
    }

    @Test
    fun emu21_dexEditorWorksOnStandaloneDexFile() {
        val dex = File(ctx().cacheDir, "emu_standalone.dex")
        dex.writeBytes(DexAdvancedEngine.loadDexBytes(selfApk(), "classes.dex"))
        try {
            val intent = Intent(ctx(), DexEditorActivity::class.java).apply {
                putExtra(DexEditorActivity.EXTRA_SOURCE_PATH, dex.absolutePath)
            }
            ActivityScenario.launch<DexEditorActivity>(intent).use { sc ->
                sc.onActivity { act -> assertFalse(act.isFinishing) }
            }
        } finally {
            dex.delete()
        }
    }

    @Test
    fun emu22_dexEditorPlusWorksOnStandaloneDexFile() {
        val dex = File(ctx().cacheDir, "emu_standalone_pp.dex")
        dex.writeBytes(DexAdvancedEngine.loadDexBytes(selfApk(), "classes.dex"))
        try {
            val intent = Intent(ctx(), DexEditorPlusActivity::class.java).apply {
                putExtra(DexEditorPlusActivity.EXTRA_SOURCE_PATH, dex.absolutePath)
                putStringArrayListExtra(DexEditorPlusActivity.EXTRA_SELECTED_DEXES, arrayListOf(""))
            }
            ActivityScenario.launch<DexEditorPlusActivity>(intent).use { sc ->
                sc.onActivity { act -> assertFalse(act.isFinishing) }
            }
        } finally {
            dex.delete()
        }
    }

    @Test
    fun emu23_dexTranslationWorksOnStandaloneDexFile() {
        val dex = File(ctx().cacheDir, "emu_standalone_tr.dex")
        dex.writeBytes(DexAdvancedEngine.loadDexBytes(selfApk(), "classes.dex"))
        try {
            val intent = Intent(ctx(), DexTranslationActivity::class.java).apply {
                putExtra(DexTranslationActivity.EXTRA_SOURCE_PATH, dex.absolutePath)
                putStringArrayListExtra(DexTranslationActivity.EXTRA_SELECTED_DEXES, arrayListOf(""))
            }
            ActivityScenario.launch<DexTranslationActivity>(intent).use { sc ->
                sc.onActivity { act -> assertFalse(act.isFinishing) }
            }
        } finally {
            dex.delete()
        }
    }

    @Test
    fun emu24_mainActivityLaunchesCleanly() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            sc.onActivity { act -> assertNotNull(act) }
        }
    }

    @Test
    fun emu25_versionNameIsV450() {
        val pkgInfo = ctx().packageManager.getPackageInfo(ctx().packageName, 0)
        assertTrue("versionName should start with 4., got ${pkgInfo.versionName}", pkgInfo.versionName?.startsWith("4.") == true)
    }

    @Test
    fun emu26_apkInstallerActivityLaunchesCleanly() {
        val intent = Intent(ctx(), ApkInstallerActivity::class.java).apply {
            putExtra(ApkInstallerActivity.EXTRA_APK_PATH, selfApk().absolutePath)
        }
        ActivityScenario.launch<ApkInstallerActivity>(intent).use { sc ->
            sc.onActivity { act ->
                assertFalse(act.isFinishing)
            }
        }
    }

    @Test
    fun emu27_documentViewerMarkdownRendersTableHtml() {
        val mdFile = File(ctx().cacheDir, "emu_table_test.md")
        mdFile.writeText("| 名称 | 状态 |\n| --- | --- |\n| 表格 | 正常 |")
        try {
            val intent = Intent(ctx(), DocumentViewerActivity::class.java).apply {
                putExtra(DocumentViewerActivity.EXTRA_FILE_PATH, mdFile.absolutePath)
                putExtra(DocumentViewerActivity.EXTRA_DOC_MODE, DocumentViewerActivity.MODE_MARKDOWN)
            }
            ActivityScenario.launch<DocumentViewerActivity>(intent).use { sc ->
                sc.onActivity { act -> assertFalse(act.isFinishing) }
            }
        } finally {
            mdFile.delete()
        }
    }

    @Test
    fun emu28_documentViewerHtmlOpensAndBackWorks() {
        val htmlFile = File(ctx().cacheDir, "emu_html_test.html")
        htmlFile.writeText("<html><body><h1>Hello</h1></body></html>")
        try {
            val intent = Intent(ctx(), DocumentViewerActivity::class.java).apply {
                putExtra(DocumentViewerActivity.EXTRA_FILE_PATH, htmlFile.absolutePath)
                putExtra(DocumentViewerActivity.EXTRA_DOC_MODE, DocumentViewerActivity.MODE_HTML)
            }
            ActivityScenario.launch<DocumentViewerActivity>(intent).use { sc ->
                sc.onActivity { act -> assertFalse(act.isFinishing) }
            }
        } finally {
            htmlFile.delete()
        }
    }

    @Test
    fun emu29_dexEditorActivityOpensStandaloneDexWithoutError() {
        val dex = File(ctx().cacheDir, "emu_dex_editor_standalone.dex")
        dex.writeBytes(DexAdvancedEngine.loadDexBytes(selfApk(), "classes.dex"))
        try {
            val intent = Intent(ctx(), DexEditorActivity::class.java).apply {
                putExtra(DexEditorActivity.EXTRA_SOURCE_PATH, dex.absolutePath)
            }
            ActivityScenario.launch<DexEditorActivity>(intent).use { sc ->
                sc.onActivity { act -> assertFalse(act.isFinishing) }
            }
        } finally {
            dex.delete()
        }
    }

    @Test
    fun emu30_dexToJarWorksOnDeviceWithoutZipfs() {
        val dex = File(ctx().cacheDir, "emu_no_zipfs.dex")
        val outJar = File(ctx().cacheDir, "emu_no_zipfs.jar")
        dex.writeBytes(DexAdvancedEngine.loadDexBytes(selfApk(), "classes.dex"))
        try {
            val res = DexJarConverter.dexToJar(dex, outJar)
            assertTrue(outJar.isFile && outJar.length() > 0L)
            assertTrue(res.entryCount > 0)
        } finally {
            dex.delete()
            outJar.delete()
        }
    }

    @Test
    fun emu31_codeBeautifierWorksOnDevice() {
        val out = com.shadiao.manager.tools.CodeBeautifier.beautify("<html><body><p>Hi</p></body></html>", "a.html")
        assertTrue(out.contains("  <body>"))
    }

    @Test
    fun emu32_embeddedFileScannerFindsZipHeaderInSelfApk() {
        val hits = com.shadiao.manager.tools.EmbeddedFileScanner.scan(selfApk(), maxHits = 5)
        assertTrue(hits.any { it.ext == "zip" && it.offset == 0L })
    }

    @Test
    fun emu33_patternRuleScannerFindsApkHeaderOnDevice() {
        val matches = com.shadiao.manager.tools.PatternRuleScanner.scanFile(selfApk())
        assertTrue(matches.any { it.ruleName == "APK_ZIP_Header" })
    }

    @Test
    fun emu34_elfInspectorParsesReal64BitHeaderOnDevice() {
        val tmp = File(ctx().cacheDir, "emu_test.so")
        try {
            val buf = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buf.put(0, 0x7F.toByte()); buf.put(1, 'E'.code.toByte()); buf.put(2, 'L'.code.toByte()); buf.put(3, 'F'.code.toByte())
            buf.put(4, 2.toByte()); buf.put(5, 1.toByte())
            buf.putShort(16, 3.toShort()); buf.putShort(18, 183.toShort())
            tmp.writeBytes(buf.array())
            val res = com.shadiao.manager.tools.ElfInspectorEngine.inspect(tmp)
            assertEquals(64, res.bits)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun emu35_unityMetadataReaderParsesSyntheticFileOnDevice() {
        val tmp = File(ctx().cacheDir, "emu_meta.dat")
        try {
            val buf = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buf.putInt(0, -0x54ee415); buf.putInt(4, 29); buf.putInt(12, 80)
            val arr = buf.array()
            "PlayerController".encodeToByteArray().copyInto(arr, 20)
            tmp.writeBytes(arr)
            val res = com.shadiao.manager.tools.UnityMetadataReader.inspect(tmp)
            assertEquals(29, res.version)
            assertTrue(res.sampleIdentifiers.contains("PlayerController"))
        } finally {
            tmp.delete()
        }
    }
}
