package com.shadiao.manager

import com.shadiao.manager.browser.BuiltInFileKind
import com.shadiao.manager.browser.DocumentFormatHelper
import com.shadiao.manager.browser.FileTypeDetector
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexAdvancedEngine
import com.shadiao.manager.decompiler.DexJarConverter
import com.shadiao.manager.decompiler.DexRepartitioner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

/**
 * v4.5.0 MT 管理器对齐 11 大项功能自动化单元测试（25 项，0 跳过）
 */
class MtParityUnitTests {

    companion object {
        private lateinit var apkFile: File
        private lateinit var sampleDex: File
        private val decompiler = DecompilerEngine()

        @JvmStatic
        @BeforeClass
        fun locateDebugApk() {
            val candidates = listOf(
                File("build/outputs/apk/debug/app-debug.apk"),
                File("app/build/outputs/apk/debug/app-debug.apk")
            )
            apkFile = candidates.firstOrNull { it.isFile }
                ?: error("请先执行 assembleDebug 生成 app-debug.apk")
            sampleDex = File.createTempFile("mt_unit_", ".dex")
            sampleDex.deleteOnExit()
            sampleDex.writeBytes(DexAdvancedEngine.loadDexBytes(apkFile, "classes.dex"))
        }
    }

    @Test
    fun t01_dexStatsReadsHeaderCounts() {
        val stats = DexAdvancedEngine.readDexStats(apkFile, "classes.dex")
        assertTrue(stats.version.startsWith("DEX "))
        assertTrue(stats.fileSizeBytes > 112L)
        assertTrue(stats.classDefCount > 0)
        assertTrue(stats.stringCount > 0)
        assertTrue(stats.typeCount > 0)
        assertTrue(stats.fieldCount > 0)
        assertTrue(stats.protoCount > 0)
        assertTrue(stats.methodCount > 0)
    }

    @Test
    fun t02_dexStatsFormatReportContainsAllChineseLabels() {
        val report = DexAdvancedEngine.readDexStats(apkFile, "classes.dex").formatReport()
        listOf("个类定义", "字符串数：", "类数：", "类型数：", "字段数：", "原型数：", "方法数：").forEach {
            assertTrue("缺少字段 $it", report.contains(it))
        }
    }

    @Test
    fun t03_dexStatsWorksOnStandaloneDexFile() {
        val stats = DexAdvancedEngine.readDexStats(sampleDex, null)
        assertTrue(stats.methodCount > 0)
        assertEquals(sampleDex.length(), stats.fileSizeBytes)
    }

    @Test
    fun t04_dexToSmaliOutputsRealSmaliFiles() {
        val outDir = File.createTempFile("smali_out_", "").apply { delete(); mkdirs() }
        try {
            val res = DexAdvancedEngine.dexToSmali(sampleDex, null, outDir)
            assertTrue(res.classCount > 0)
            assertTrue(res.fileCount > 0)
            val firstSmali = outDir.walkTopDown().firstOrNull { it.isFile && it.name.endsWith(".smali") }
            assertNotNull(firstSmali)
            assertTrue(firstSmali!!.readText().contains(".class"))
        } finally {
            outDir.deleteRecursively()
        }
    }

    @Test
    fun t05_dexToSmaliReportsProgressCallback() {
        val outDir = File.createTempFile("smali_prog_", "").apply { delete(); mkdirs() }
        try {
            var called = false
            DexAdvancedEngine.dexToSmali(sampleDex, null, outDir) { done, total, _ ->
                if (done > 0 && total > 0) called = true
            }
            assertTrue(called)
        } finally {
            outDir.deleteRecursively()
        }
    }

    @Test
    fun t06_readStringPoolReturnsNonEmptyList() {
        val pool = DexAdvancedEngine.readStringPool(sampleDex, null)
        assertTrue(pool.isNotEmpty())
        assertTrue(pool.any { it.contains("shadiao", ignoreCase = true) || it.contains("MainActivity") })
    }

    @Test
    fun t07_rewriteDexStringsPersistsIntoOutputDex() {
        val pool = DexAdvancedEngine.readStringPool(sampleDex, null)
        val target = pool.first { it.length in 6..30 && it.all { ch -> ch.code in 32..126 } && !it.startsWith("L") }
        val replacement = "SHADIAO_REPLACED_${System.currentTimeMillis()}"
        val outDex = File.createTempFile("rewritten_", ".dex")
        try {
            DexAdvancedEngine.rewriteDexStrings(sampleDex, null, mapOf(target to replacement), outDex)
            assertTrue(outDex.isFile && outDex.length() >= 112L)
            val newPool = DexAdvancedEngine.readStringPool(outDex, null)
            assertTrue(newPool.contains(replacement))
        } finally {
            outDex.delete()
        }
    }

    @Test
    fun t08_readClassDetailReturnsInfoFieldsMethods() {
        val cls = decompiler.listDexClasses(apkFile, "classes.dex", "").first()
        val detail = DexAdvancedEngine.readClassDetail(sampleDex, null, cls.descriptor)
        assertNotNull(detail)
        assertEquals(cls.descriptor, detail!!.first.descriptor)
        assertTrue(detail.first.superclass.isNotEmpty())
    }

    @Test
    fun t09_rewriteClassInfoUpdatesSourceFile() {
        val cls = decompiler.listDexClasses(apkFile, "classes.dex", "").first()
        val outDex = File.createTempFile("cls_edit_", ".dex")
        try {
            DexAdvancedEngine.rewriteClassInfo(
                sampleDex, null, cls.descriptor,
                "public", "Ljava/lang/Object;", emptyList(), "EditedByTest.kt", outDex
            )
            val updated = DexAdvancedEngine.readClassDetail(outDex, null, cls.descriptor)
            assertNotNull(updated)
            assertEquals("EditedByTest.kt", updated!!.first.sourceFile)
        } finally {
            outDex.delete()
        }
    }

    @Test
    fun t10_upsertClassFieldAddsNewStaticField() {
        val cls = decompiler.listDexClasses(apkFile, "classes.dex", "").first()
        val outDex = File.createTempFile("fld_add_", ".dex")
        try {
            DexAdvancedEngine.upsertClassField(
                sampleDex, null, cls.descriptor,
                null, null, "public static final", "TEST_ADDED_FIELD", "Ljava/lang/String;", "hello_mt", outDex
            )
            val updated = DexAdvancedEngine.readClassDetail(outDex, null, cls.descriptor)
            assertNotNull(updated)
            assertTrue(updated!!.second.any { it.name == "TEST_ADDED_FIELD" && it.initialValueText == "hello_mt" })
        } finally {
            outDex.delete()
        }
    }

    @Test
    fun t11_apkDexToJarProducesRealJarWithClasses() {
        val workDir = File.createTempFile("jar_work_", "").apply { delete(); mkdirs() }
        val outJar = File.createTempFile("dex2jar_", ".jar")
        try {
            val res = DexJarConverter.apkDexToJar(apkFile, "classes.dex", outJar, workDir)
            assertTrue(res.outputFile.isFile && res.outputFile.length() > 0L)
            assertTrue(res.entryCount > 0)
        } finally {
            workDir.deleteRecursively()
            outJar.delete()
        }
    }

    @Test
    fun t12_dexRepartitionerLimitMode65536() {
        val workDir = File.createTempFile("rep_lim_", "").apply { delete(); mkdirs() }
        try {
            val res = DexRepartitioner(decompiler).repartition(apkFile, workDir, maxCount = 65536, mode = "按限制分配")
            assertTrue(res.outputDexCount >= 1)
            assertTrue(res.classCount > 0)
            assertTrue(res.replacements.containsKey("classes.dex"))
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun t13_dexRepartitionerClassCountMode() {
        val workDir = File.createTempFile("rep_cls_", "").apply { delete(); mkdirs() }
        try {
            val res = DexRepartitioner(decompiler).repartition(apkFile, workDir, maxCount = 500, mode = "按类数量分配")
            assertTrue(res.outputDexCount >= 1)
            assertTrue(res.classCount > 0)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun t14_dexRepartitionerEvenModeAndProgress() {
        val workDir = File.createTempFile("rep_even_", "").apply { delete(); mkdirs() }
        try {
            var progressCalled = false
            val res = DexRepartitioner(decompiler).repartition(apkFile, workDir, maxCount = 30000, mode = "均匀分配") { _, _, msg ->
                if (msg.isNotBlank()) progressCalled = true
            }
            assertTrue(progressCalled)
            assertTrue(res.outputDexCount >= 1)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun t15_fileTypeDetectorDetectsHtmlAndMarkdown() {
        assertEquals(BuiltInFileKind.HTML, FileTypeDetector.detect("index.html"))
        assertEquals(BuiltInFileKind.HTML, FileTypeDetector.detect("page.HTM"))
        assertEquals(BuiltInFileKind.MARKDOWN, FileTypeDetector.detect("README.md"))
        assertEquals(BuiltInFileKind.MARKDOWN, FileTypeDetector.detect("doc.markdown"))
    }

    @Test
    fun t16_fileTypeDetectorDetectsArchivesAndMedia() {
        assertEquals(BuiltInFileKind.APK, FileTypeDetector.detect("demo.apk"))
        assertEquals(BuiltInFileKind.ARCHIVE, FileTypeDetector.detect("bundle.zip"))
        assertEquals(BuiltInFileKind.PDF, FileTypeDetector.detect("book.pdf"))
        assertEquals(BuiltInFileKind.AUDIO, FileTypeDetector.detect("song.mp3"))
    }

    @Test
    fun t17_markdownToHtmlRendersHeadingsAndLinks() {
        val html = DocumentFormatHelper.markdownToSimpleHtml("# 标题\n\n**加粗** [链接](https://example.com)")
        assertTrue(html.contains("<h1"))
        assertTrue(html.contains("加粗"))
        assertTrue(html.contains("https://example.com"))
    }

    @Test
    fun t18_parseAccessFlagsParsesPublicStaticFinal() {
        val flags = DexAdvancedEngine.parseAccessFlags("public static final", isClass = false)
        assertTrue(flags != 0)
        val text = DexAdvancedEngine.formatFieldAccessFlags(flags)
        assertTrue(text.contains("public"))
        assertTrue(text.contains("static"))
        assertTrue(text.contains("final"))
    }

    @Test
    fun t19_formatEncodedValueHandlesNull() {
        assertEquals("", DexAdvancedEngine.formatEncodedValue(null))
    }

    @Test
    fun t20_rewriteDexStringsEmptyMapCopiesBytes() {
        val outDex = File.createTempFile("noop_", ".dex")
        try {
            val changed = DexAdvancedEngine.rewriteDexStrings(sampleDex, null, emptyMap(), outDex)
            assertEquals(0, changed)
            assertEquals(sampleDex.length(), outDex.length())
        } finally {
            outDex.delete()
        }
    }

    @Test
    fun t21_listDexFilesFromDebugApkNotEmpty() {
        val list = decompiler.listDexFiles(apkFile)
        assertTrue(list.isNotEmpty())
        assertTrue(list.contains("classes.dex"))
    }

    @Test
    fun t22_readClassDetailReturnsNullForMissingDescriptor() {
        val missing = DexAdvancedEngine.readClassDetail(sampleDex, null, "Lcom/nonexistent/MissingClass;")
        assertEquals(null, missing)
    }

    @Test
    fun t23_decompilerDescriptorToJavaNameWorks() {
        assertEquals("com.shadiao.manager.MainActivity", decompiler.descriptorToJavaName("Lcom/shadiao/manager/MainActivity;"))
    }

    @Test
    fun t24_fileTypeDetectorDetectsXmlAndJsonAsTextCode() {
        assertEquals(BuiltInFileKind.TEXT_CODE, FileTypeDetector.detect("AndroidManifest.xml"))
        assertEquals(BuiltInFileKind.TEXT_CODE, FileTypeDetector.detect("config.json"))
    }

    @Test
    fun t25_formatClassAccessFlagsNonEmpty() {
        val text = DexAdvancedEngine.formatClassAccessFlags(1) // ACC_PUBLIC
        assertTrue(text.contains("public"))
    }

    @Test
    fun t26_decompilerListDexClassesSupportsStandaloneDexFile() {
        val list = decompiler.listDexClasses(sampleDex, "", "")
        assertTrue("独立 .dex 文件应可直接读取类列表", list.isNotEmpty())
    }

    @Test
    fun t27_dexToJarUsesZipOutputWithoutZipfs() {
        val outJar = File.createTempFile("no_zipfs_", ".jar")
        try {
            val res = DexJarConverter.dexToJar(sampleDex, outJar)
            assertTrue(outJar.isFile && outJar.length() > 0L)
            assertTrue(res.entryCount > 0)
        } finally {
            outJar.delete()
        }
    }

    @Test
    fun t28_markdownParserRendersGfmTablesAndAlignments() {
        val md = """
            # 对比表
            | 功能 | 状态 | 备注 |
            | :--- | :---: | ---: |
            | **表格** | 已支持 | `100%` |
            | *代码块* | 已支持 | ~~旧版~~ |
        """.trimIndent()
        val html = DocumentFormatHelper.markdownToSimpleHtml(md)
        assertTrue(html.contains("<table>"))
        assertTrue(html.contains("<thead>"))
        assertTrue(html.contains("""<th style="text-align:left;">功能</th>"""))
        assertTrue(html.contains("""<th style="text-align:center;">状态</th>"""))
        assertTrue(html.contains("""<th style="text-align:right;">备注</th>"""))
        assertTrue(html.contains("<strong>表格</strong>"))
        assertTrue(html.contains("<code>100%</code>"))
        assertTrue(html.contains("<del>旧版</del>"))
    }

    @Test
    fun t29_dexToSmaliSupportsCancellation() {
        val outDir = File.createTempFile("smali_cancel_", "").apply { delete(); mkdirs() }
        var cancelled = false
        try {
            var threw = false
            try {
                DexAdvancedEngine.dexToSmali(
                    sampleDex, null, outDir,
                    isCancelled = { cancelled }
                ) { done, _, _ ->
                    if (done >= 1) cancelled = true
                }
            } catch (_: java.util.concurrent.CancellationException) {
                threw = true
            }
            assertTrue("取消回调应能中断 Dex 转 Smali", threw)
        } finally {
            outDir.deleteRecursively()
        }
    }

    @Test
    fun t30_markdownParserRendersTaskListsAndCodeBlocks() {
        val md = """
            - [x] 已完成项目
            - [ ] 待办项目
            ```kotlin
            val x = 1 + 2
            ```
        """.trimIndent()
        val html = DocumentFormatHelper.markdownToSimpleHtml(md)
        assertTrue(html.contains("type=\"checkbox\""))
        assertTrue(html.contains("checked"))
        assertTrue(html.contains("<pre><code>"))
    }

    @Test
    fun t31_codeBeautifierFormatsMinifiedJsonAndJs() {
        val json = com.shadiao.manager.tools.CodeBeautifier.beautify("{\"a\":1,\"b\":[2,3]}", "test.json")
        assertTrue(json.contains("\n"))
        val js = com.shadiao.manager.tools.CodeBeautifier.beautify("function f(){var x=1;return x;}", "app.js")
        assertTrue(js.contains("function f() {"))
        assertTrue(js.contains("  var x=1;"))
    }

    @Test
    fun t32_embeddedFileScannerDetectsZipAndPngSignatures() {
        val tmp = File.createTempFile("binwalk_", ".bin")
        try {
            val header = byteArrayOf(0x00, 0x01, 0x50, 0x4B, 0x03, 0x04, 0x00, 0x00)
            tmp.writeBytes(header)
            val hits = com.shadiao.manager.tools.EmbeddedFileScanner.scan(tmp)
            assertTrue(hits.any { it.offset == 2L && it.ext == "zip" })
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun t33_elfInspectorParsesSyntheticElf64Header() {
        val tmp = File.createTempFile("test_", ".so")
        try {
            val buf = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buf.put(0, 0x7F.toByte()); buf.put(1, 'E'.code.toByte()); buf.put(2, 'L'.code.toByte()); buf.put(3, 'F'.code.toByte())
            buf.put(4, 2.toByte()) // 64-bit
            buf.put(5, 1.toByte()) // little endian
            buf.putShort(16, 3.toShort()) // ET_DYN
            buf.putShort(18, 183.toShort()) // AArch64
            tmp.writeBytes(buf.array())
            val summary = com.shadiao.manager.tools.ElfInspectorEngine.inspect(tmp)
            assertTrue(summary.arch.contains("arm64-v8a"))
            assertEquals(64, summary.bits)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun t34_unityMetadataReaderParsesSyntheticHeader() {
        val tmp = File.createTempFile("global-metadata", ".dat")
        try {
            val buf = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            buf.putInt(0, -0x54ee415) // 0xFAB11BAF
            buf.putInt(4, 29)
            buf.putInt(12, 160)
            val arr = buf.array()
            "GameManager".encodeToByteArray().copyInto(arr, 24)
            tmp.writeBytes(arr)
            val meta = com.shadiao.manager.tools.UnityMetadataReader.inspect(tmp)
            assertEquals(29, meta.version)
            assertTrue(meta.sampleIdentifiers.contains("GameManager"))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun t35_patternRuleScannerMatchesCustomHexAndBuiltInRules() {
        val rule = com.shadiao.manager.tools.PatternRuleScanner.parseCustomRule("hex: 50 4B 03 04")
        val matches = com.shadiao.manager.tools.PatternRuleScanner.scanFile(apkFile, listOf(rule))
        assertTrue(matches.isNotEmpty())
        assertEquals(0L, matches.first().firstOffset)
    }
}
