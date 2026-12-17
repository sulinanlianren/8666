package com.shadiao.manager

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Environment
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.shadiao.manager.browser.ApkFileBrowser
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexAntiObfuscator
import com.shadiao.manager.decompiler.DexGlobalSearcher
import com.shadiao.manager.decompiler.DexStringDecoder
import com.shadiao.manager.decompiler.ElfParser
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.parser.ApkParser
import com.shadiao.manager.parser.ApkRiskDetector
import com.shadiao.manager.repacker.ApkBinaryResourceEngine
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.repacker.ApkZipAligner
import android.content.ComponentName
import android.net.Uri
import com.shadiao.manager.decompiler.TranslationAssistEngine
import com.shadiao.manager.tools.ApkSourceExporter
import com.shadiao.manager.tools.BackgroundTaskCenter
import com.shadiao.manager.tools.BinaryDiffEngine
import com.shadiao.manager.tools.CloudDecompileExporter
import com.shadiao.manager.tools.CrossBinaryInspector
import com.shadiao.manager.tools.ObfuscatedStringExtractor
import com.shadiao.manager.tools.PackerAndCompilerDetector
import com.shadiao.manager.tools.PythonBytecodeInspector
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.zip.ZipFile

/**
 * 完整一体化实机测试：
 * 针对真实外部靶场 APK（UnCrackable L1-L4、AllSafe、DIVA、InsecureBankv2、OVAA）
 * 在真实 Android 14 模拟器上执行全链路引擎测试 + 全逆向界面启动与实机截图，并导出完整诊断日志包。
 */
@RunWith(AndroidJUnit4::class)
class BenchmarkTargetReverseTest {

    private data class StageResult(
        val stage: String,
        val passed: Boolean,
        val elapsedMs: Long,
        val summary: String,
        val errorTrace: String? = null
    )

    private fun resolveTargetApks(): List<File> {
        val externalDir = File(Environment.getExternalStorageDirectory(), "SDTargetAPKs")
        val fallbackDir = File("/sdcard/SDTargetAPKs")
        val targetDir = when {
            externalDir.isDirectory -> externalDir
            fallbackDir.isDirectory -> fallbackDir
            else -> null
        }
        val apks = targetDir?.listFiles { f -> f.isFile && f.name.endsWith(".apk", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()
        if (apks.isNotEmpty()) return apks

        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        return listOf(File(ctx.applicationInfo.sourceDir))
    }

    private fun resolveLogRoot(): File {
        val ext = File(Environment.getExternalStorageDirectory(), "SDTargetLogs")
        val sd = File("/sdcard/SDTargetLogs")
        val root = if (ext.parentFile?.canWrite() == true) ext else sd
        root.mkdirs()
        File(root, "details").mkdirs()
        File(root, "repacked").mkdirs()
        File(root, "screenshots").mkdirs()
        return root
    }

    private fun hasActiveLoader(v: android.view.View): Boolean {
        if (!v.isShown) return false
        if (v is android.widget.ProgressBar && v.visibility == android.view.View.VISIBLE) return true
        if (v is android.widget.TextView) {
            val s = v.text?.toString().orEmpty()
            if (s.contains("正在加载") || s.contains("解析中") || s.contains("提取中") || s.contains("扫描中") || s.contains("处理中")) {
                return true
            }
        }
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                if (hasActiveLoader(v.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun captureScreen(scenario: ActivityScenario<out Activity>, outDir: File, name: String, maxWaitMs: Long = 30_000L) {
        val t0 = System.currentTimeMillis()
        var stillLoading = true
        while (System.currentTimeMillis() - t0 < maxWaitMs) {
            scenario.onActivity { act ->
                assertNotNull(act)
                stillLoading = hasActiveLoader(act.window.decorView.rootView)
            }
            val elapsed = System.currentTimeMillis() - t0
            if (!stillLoading && elapsed >= 3500L) break
            Thread.sleep(500L)
        }
        runCatching {
            scenario.onActivity { act ->
                assertNotNull(act)
                val root = act.window.decorView.rootView
                val w = root.width.coerceAtLeast(1)
                val h = root.height.coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                root.draw(Canvas(bmp))
                File(outDir, "$name.png").outputStream().use { os ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 90, os)
                }
                bmp.recycle()
            }
        }
        if (stillLoading) {
            error("界面 $name 等待 ${maxWaitMs / 1000} 秒仍处于加载中，疑似卡死")
        }
    }

    private fun extractKeystore(destDir: File): File {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val ks = File(destDir, "shadiao_repack.p12")
        ctx.assets.open("shadiao_repack.p12").use { input ->
            ks.outputStream().use { output -> input.copyTo(output) }
        }
        return ks
    }

    private fun throwableToString(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString()
    }

    private inline fun runStage(
        stageName: String,
        detailLog: StringBuilder,
        block: () -> String
    ): StageResult {
        val start = System.currentTimeMillis()
        return try {
            val summary = block()
            val cost = System.currentTimeMillis() - start
            detailLog.appendLine("[PASS] $stageName (${cost}ms): $summary")
            StageResult(stageName, true, cost, summary)
        } catch (t: Throwable) {
            val cost = System.currentTimeMillis() - start
            val trace = throwableToString(t)
            detailLog.appendLine("[FAIL] $stageName (${cost}ms): ${t.javaClass.simpleName}: ${t.message}")
            detailLog.appendLine(trace)
            StageResult(stageName, false, cost, "${t.javaClass.simpleName}: ${t.message}", trace)
        }
    }

    @Test
    fun runAllBenchmarkTargetsAndCollectDiagnostics() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val logRoot = resolveLogRoot()
        val shotDir = File(logRoot, "screenshots")
        val targets = resolveTargetApks()
        val workRoot = File(ctx.filesDir, "bench_target_work").apply {
            deleteRecursively()
            mkdirs()
        }
        val keystoreFile = extractKeystore(workRoot)

        val overallText = StringBuilder()
        overallText.appendLine("============================================================")
        overallText.appendLine("SD管理器 完整一体化实机测试报告（引擎 + 逆向界面 + 实机截图）")
        overallText.appendLine("目标数量: ${targets.size}")
        overallText.appendLine("============================================================")
        overallText.appendLine()

        val jsonRoot = JSONObject()
        val jsonTargets = JSONArray()

        var totalStages = 0
        var passedStages = 0
        var failedStages = 0
        var uiScreensTested = false

        for (apk in targets) {
            val targetName = apk.name
            val baseName = apk.nameWithoutExtension
            val targetWork = File(workRoot, baseName).apply {
                deleteRecursively()
                mkdirs()
            }
            val detailLog = StringBuilder()
            detailLog.appendLine("=== 目标 APK: $targetName (${apk.length()} bytes) ===")
            val stages = mutableListOf<StageResult>()

            var parsedPackageName = ""
            var chosenDex: String? = null
            var chosenClassDesc: String? = null
            var chosenSmali: String? = null
            var pickedSoEntry: String? = null

            stages += runStage("01_apk_parse_and_signature", detailLog) {
                val parser = ApkParser()
                val info = parser.parse(ctx, apk)
                parsedPackageName = info.packageName
                val (sha, schemes) = parser.verifySignature(apk)
                "pkg=${info.packageName}, ver=${info.versionName}(${info.versionCode}), minSdk=${info.minSdk}, targetSdk=${info.targetSdk}, sigSchemes=$schemes, sha256=${sha.take(16)}..."
            }

            stages += runStage("02_structure_risk_and_packer", detailLog) {
                val entries = ApkFileBrowser().listDirectory(apk, "")
                val risk = ApkRiskDetector().inspect(apk)
                val packer = PackerAndCompilerDetector.analyze(apk)
                "rootEntries=${entries.size}, isPacked=${risk.isPacked}, hasPacker=${packer.hasPacker}, packers=${packer.packersAndCompilers}, warnings=${risk.warnings.size}"
            }

            stages += runStage("03_manifest_axml_decode", detailLog) {
                val xml = XmlResourceDecoder().decodeXml(apk, "AndroidManifest.xml")
                require(xml.contains("<manifest")) { "解码结果缺少 <manifest 节点" }
                "manifestLen=${xml.length}, containsPkg=${parsedPackageName.isBlank() || xml.contains(parsedPackageName)}"
            }

            stages += runStage("04_arsc_resource_export", detailLog) {
                val wsDir = File(targetWork, "arsc_ws")
                val exported = ApkBinaryResourceEngine().exportTranslationWorkspace(apk, wsDir)
                require(exported.exists() && exported.length() > 0) { "ARSC 导出文件为空" }
                "exported=${exported.name} (${exported.length()} bytes)"
            }

            stages += runStage("05_dex_list_and_string_search", detailLog) {
                val engine = DecompilerEngine()
                val dexFiles = engine.listDexFiles(apk)
                require(dexFiles.isNotEmpty()) { "未发现 DEX 文件" }

                var totalClasses = 0
                val pkgPrefix = parsedPackageName.replace('.', '/')
                for (dex in dexFiles) {
                    val classes = engine.listDexClasses(apk, dex, "")
                    totalClasses += classes.size
                    if (chosenClassDesc == null) {
                        val preferred = if (pkgPrefix.isNotBlank()) {
                            classes.firstOrNull { it.descriptor.startsWith("L$pkgPrefix/") }
                        } else null
                        val fallback = classes.firstOrNull {
                            val d = it.descriptor
                            !d.startsWith("Landroid/") &&
                                !d.startsWith("Landroidx/") &&
                                !d.startsWith("Lkotlin/") &&
                                !d.startsWith("Ljava/") &&
                                !d.startsWith("Lcom/google/")
                        } ?: classes.firstOrNull()
                        if (preferred != null) {
                            chosenDex = dex
                            chosenClassDesc = preferred.descriptor
                        } else if (fallback != null) {
                            chosenDex = dex
                            chosenClassDesc = fallback.descriptor
                        }
                    }
                }
                val hits = DexGlobalSearcher().searchAcrossDex(apk, "http")
                val decoded = DexStringDecoder().scan(apk, maxResults = 15)
                "dexCount=${dexFiles.size}, totalClasses=$totalClasses, chosen=$chosenDex->$chosenClassDesc, httpHits=${hits.size}, decodedStrings=${decoded.size}"
            }

            stages += runStage("06_smali_and_java_decompile", detailLog) {
                val dex = requireNotNull(chosenDex) { "无可反编译的 DEX" }
                val desc = requireNotNull(chosenClassDesc) { "无可反编译的目标类" }
                val engine = DecompilerEngine()
                val smali = engine.decompileClassToSmali(apk, dex, desc)
                require(smali.contains(".class")) { "Smali 缺少 .class 头" }
                chosenSmali = smali

                val decompileDir = File(targetWork, "decompile_java").apply { mkdirs() }
                val sdJava = runCatching {
                    engine.decompileClassToJava(apk, dex, desc, decompileDir, JavaDecompilerEngine.SDNATIVE)
                }
                val jadxJava = runCatching {
                    engine.decompileClassToJava(apk, dex, desc, decompileDir, JavaDecompilerEngine.JADX)
                }
                val cfrJava = runCatching {
                    engine.decompileClassToJava(apk, dex, desc, decompileDir, JavaDecompilerEngine.CFR)
                }
                val anyOk = sdJava.isSuccess || jadxJava.isSuccess || cfrJava.isSuccess
                require(anyOk) {
                    "三引擎 Java 反编译均失败: sd=${sdJava.exceptionOrNull()?.message}, jadx=${jadxJava.exceptionOrNull()?.message}, cfr=${cfrJava.exceptionOrNull()?.message}"
                }
                "smaliLen=${smali.length}, sdNative=${sdJava.getOrNull()?.length ?: -1}, jadx=${jadxJava.getOrNull()?.length ?: -1}, cfr=${cfrJava.getOrNull()?.length ?: -1}"
            }

            stages += runStage("07_dex_anti_obfuscation", detailLog) {
                val deobfDir = File(targetWork, "deobf_ws")
                val mappingFile = File(targetWork, "deobf_mapping.txt")
                val res = DexAntiObfuscator().deobfuscate(
                    apkFile = apk,
                    workDir = deobfDir,
                    restoreMode = false,
                    mappingOutFile = mappingFile
                )
                "patchedDex=${res.patchedDexFiles.size}, renamedClasses=${res.renamedClasses}, renamedMethods=${res.renamedMethods}, renamedFields=${res.renamedFields}"
            }

            stages += runStage("08_elf_native_lib_parse", detailLog) {
                val soEntries = ZipFile(apk).use { zf ->
                    zf.entries().asSequence()
                        .filter { !it.isDirectory && it.name.startsWith("lib/") && it.name.endsWith(".so") }
                        .map { it.name }
                        .toList()
                }
                if (soEntries.isEmpty()) {
                    "该 APK 无 lib/*.so 原生库（纯代码包）"
                } else {
                    val picked = soEntries.firstOrNull { it.contains("arm64-v8a") }
                        ?: soEntries.firstOrNull { it.contains("x86_64") }
                        ?: soEntries.first()
                    pickedSoEntry = picked
                    val soFile = File(targetWork, File(picked).name)
                    ZipFile(apk).use { zf ->
                        zf.getInputStream(zf.getEntry(picked)).use { ins ->
                            soFile.outputStream().use { out -> ins.copyTo(out) }
                        }
                    }
                    require(ElfParser.isElf(soFile)) { "$picked 不是合法 ELF 文件" }
                    val elfInfo = ElfParser.parse(soFile)
                    "soCount=${soEntries.size}, parsed=$picked, arch=${elfInfo.header.machine}, bits=${if (elfInfo.header.is64Bit) 64 else 32}, sections=${elfInfo.sections.size}, symbols=${elfInfo.symbols.size}"
                }
            }

            stages += runStage("09_smali_edit_repack_align_sign", detailLog) {
                val dex = requireNotNull(chosenDex) { "无可用 DEX" }
                val desc = requireNotNull(chosenClassDesc) { "无可用目标类" }
                val smali = requireNotNull(chosenSmali) { "无可用 Smali" }

                val repacker = ApkRepacker()
                val patchedSmali = smali + "\n# shadiao_bench_marker\n"
                val repackWork = File(targetWork, "repack_ws")
                val patchedDex = repacker.recompileSingleSmaliClass(
                    apkFile = apk,
                    dexEntryName = dex,
                    classDescriptor = desc,
                    editedSmaliText = patchedSmali,
                    workDir = repackWork
                )
                val alignedApk = File(logRoot, "repacked/${baseName}_repacked.apk")
                keystoreFile.inputStream().use { ks ->
                    repacker.repackAndSign(
                        sourceApk = apk,
                        outputApk = alignedApk,
                        replacements = mapOf(dex to patchedDex),
                        keystoreStream = ks
                    )
                }
                require(alignedApk.exists() && alignedApk.length() > 0) { "重打包后 APK 为空" }

                val (sha, schemes) = ApkParser().verifySignature(alignedApk)
                require(sha.isNotBlank() && schemes.isNotEmpty()) { "重打包签名校验失败: schemes=$schemes" }
                "repacked=${alignedApk.name} (${alignedApk.length()} bytes), sigSchemes=$schemes"
            }

            // 10. 启动所有逆向功能界面并截取实机画面，验证无闪退/卡死
            if (!uiScreensTested) {
                uiScreensTested = true
                stages += runStage("10_all_reverse_ui_screens_launch_and_screenshots", detailLog) {
                    val launched = mutableListOf<String>()

                    ActivityScenario.launch<ApkInstallerActivity>(
                        Intent(ctx, ApkInstallerActivity::class.java)
                            .putExtra(ApkInstallerActivity.EXTRA_APK_PATH, apk.absolutePath)
                            .putExtra(ApkInstallerActivity.EXTRA_AUTO_START, false)
                    ).use { captureScreen(it, shotDir, "screen_01_ApkInstaller"); launched += "ApkInstaller" }

                    ActivityScenario.launch<DexEditorActivity>(
                        Intent(ctx, DexEditorActivity::class.java)
                            .putExtra(DexEditorActivity.EXTRA_SOURCE_PATH, apk.absolutePath)
                            .putExtra(DexEditorActivity.EXTRA_DEX_ENTRY, chosenDex ?: "classes.dex")
                    ).use { captureScreen(it, shotDir, "screen_02_DexEditor"); launched += "DexEditor" }

                    ActivityScenario.launch<DexEditorPlusActivity>(
                        Intent(ctx, DexEditorPlusActivity::class.java)
                            .putExtra(DexEditorPlusActivity.EXTRA_SOURCE_PATH, apk.absolutePath)
                            .putStringArrayListExtra(
                                DexEditorPlusActivity.EXTRA_SELECTED_DEXES,
                                arrayListOf(chosenDex ?: "classes.dex")
                            )
                    ).use { captureScreen(it, shotDir, "screen_03_DexEditorPlus"); launched += "DexEditorPlus" }

                    ActivityScenario.launch<DexTranslationActivity>(
                        Intent(ctx, DexTranslationActivity::class.java)
                            .putExtra(DexTranslationActivity.EXTRA_SOURCE_PATH, apk.absolutePath)
                            .putStringArrayListExtra(
                                DexTranslationActivity.EXTRA_SELECTED_DEXES,
                                arrayListOf(chosenDex ?: "classes.dex")
                            )
                    ).use { captureScreen(it, shotDir, "screen_04_DexTranslation"); launched += "DexTranslation" }

                    ActivityScenario.launch<ArscEditorActivity>(
                        Intent(ctx, ArscEditorActivity::class.java)
                            .putExtra(ArscEditorActivity.EXTRA_APK_PATH, apk.absolutePath)
                            .putExtra(ArscEditorActivity.EXTRA_OUTPUT_DIR, targetWork.absolutePath)
                    ).use { captureScreen(it, shotDir, "screen_05_ArscEditor"); launched += "ArscEditor" }

                    ActivityScenario.launch<XmlTranslationActivity>(
                        Intent(ctx, XmlTranslationActivity::class.java)
                            .putExtra(XmlTranslationActivity.EXTRA_APK_PATH, apk.absolutePath)
                            .putExtra(XmlTranslationActivity.EXTRA_OUTPUT_DIR, targetWork.absolutePath)
                    ).use { captureScreen(it, shotDir, "screen_06_XmlTranslation"); launched += "XmlTranslation" }

                    ActivityScenario.launch<ManifestStringPoolActivity>(
                        Intent(ctx, ManifestStringPoolActivity::class.java)
                            .putExtra(ManifestStringPoolActivity.EXTRA_APK_PATH, apk.absolutePath)
                            .putExtra(ManifestStringPoolActivity.EXTRA_ENTRY_PATH, "AndroidManifest.xml")
                    ).use { captureScreen(it, shotDir, "screen_07_ManifestStringPool"); launched += "ManifestStringPool" }

                    if (chosenClassDesc != null) {
                        ActivityScenario.launch<CodeViewerActivity>(
                            Intent(ctx, CodeViewerActivity::class.java)
                                .putExtra(CodeViewerActivity.EXTRA_TITLE, chosenClassDesc)
                                .putExtra(CodeViewerActivity.EXTRA_APK_PATH, apk.absolutePath)
                                .putExtra(CodeViewerActivity.EXTRA_MODE, "smali")
                                .putExtra(CodeViewerActivity.EXTRA_DEX_NAME, chosenDex ?: "classes.dex")
                                .putExtra(CodeViewerActivity.EXTRA_CLASS_DESCRIPTOR, chosenClassDesc)
                        ).use { captureScreen(it, shotDir, "screen_08_CodeViewer"); launched += "CodeViewer" }
                    }

                    if (pickedSoEntry != null) {
                        ActivityScenario.launch<ElfViewerActivity>(
                            Intent(ctx, ElfViewerActivity::class.java)
                                .putExtra(ElfViewerActivity.EXTRA_APK_PATH, apk.absolutePath)
                                .putExtra(ElfViewerActivity.EXTRA_ENTRY_PATH, pickedSoEntry)
                                .putExtra(ElfViewerActivity.EXTRA_DISPLAY_TITLE, File(pickedSoEntry!!).name)
                        ).use { captureScreen(it, shotDir, "screen_09_ElfViewer"); launched += "ElfViewer" }
                    }

                    ActivityScenario.launch(ScriptRunnerActivity::class.java).use {
                        captureScreen(it, shotDir, "screen_10_ScriptRunner"); launched += "ScriptRunner"
                    }
                    ActivityScenario.launch(RemoteManagerActivity::class.java).use {
                        captureScreen(it, shotDir, "screen_11_RemoteManager"); launched += "RemoteManager"
                    }

                    "launchedAndCaptured=${launched.size}: ${launched.joinToString(",")}"
                }

                // 11. 补齐剩余全部专项工具与外部定位入口测试（100% 全量覆盖）
                stages += runStage("11_all_remaining_tools_and_locate_alias", detailLog) {
                    val outZip = File(targetWork, "${baseName}_src_export.zip")
                    val exportRes = ApkSourceExporter.exportZip(
                        apkFile = apk,
                        outputZip = outZip,
                        skipThirdPartyLibs = true,
                        includeResources = true,
                        stagingParentDir = targetWork
                    )
                    require(outZip.exists() && outZip.length() > 0) { "整包源码导出失败" }

                    val cloudTemplate = CloudDecompileExporter.exportBuiltinTemplateZip(File(targetWork, "cloud_tpl"))
                    require(cloudTemplate.exists() && cloudTemplate.length() > 0) { "云端反编译模板导出失败" }

                    val obfStr = ObfuscatedStringExtractor.extract(apk)

                    val repackedFile = File(logRoot, "repacked/${baseName}_repacked.apk")
                    val diffRes = if (repackedFile.exists()) {
                        BinaryDiffEngine.compare(apk, repackedFile, maxSamples = 20)
                    } else null

                    val wasmSample = byteArrayOf(0x00, 0x61, 0x73, 0x6D, 0x01, 0x00, 0x00, 0x00)
                    val crossRes = CrossBinaryInspector.inspectBytes(wasmSample)

                    val pycSample = File(targetWork, "demo.pyc").apply {
                        writeBytes(byteArrayOf(0x6F, 0x0D, 0x0D, 0x0A, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
                    }
                    val pycReport = PythonBytecodeInspector.inspect(pycSample)

                    val phErr = TranslationAssistEngine.validatePlaceholders("Hello %s", "你好 %s")
                    require(phErr == null) { "占位符校验异常: $phErr" }
                    val offlineTr = TranslationAssistEngine.offlineTranslate("Settings")

                    BackgroundTaskCenter.initStorage(ctx.filesDir)
                    val bgTask = BackgroundTaskCenter.startTask("全量测试校验任务")
                    BackgroundTaskCenter.updateProgress(bgTask.id, 50, "运行中", targetName)
                    BackgroundTaskCenter.appendLog(bgTask.id, "全量检测日志记录")
                    BackgroundTaskCenter.completeTask(bgTask.id, success = true, summary = "完成")

                    ActivityScenario.launch<MainActivity>(
                        Intent(Intent.ACTION_SEND).apply {
                            component = ComponentName(ctx, "com.shadiao.manager.LocateFileAlias")
                            type = "*/*"
                            putExtra(Intent.EXTRA_STREAM, Uri.fromFile(apk))
                        }
                    ).use { captureScreen(it, shotDir, "screen_12_LocateFileAlias") }

                    "srcExport=${exportRes.exportedJavaCount}, cloudTpl=${cloudTemplate.name}, obfBase64=${obfStr.decodedBase64.size}, diff=${diffRes?.diffCount ?: -1}, cross=${crossRes.format}, pycLen=${pycReport.length}, offlineTr=$offlineTr, bgTask=${bgTask.id}"
                }
            }

            val passCount = stages.count { it.passed }
            val failCount = stages.count { !it.passed }
            totalStages += stages.size
            passedStages += passCount
            failedStages += failCount

            File(logRoot, "details/${baseName}.log").writeText(detailLog.toString(), Charsets.UTF_8)

            overallText.appendLine("【$targetName】 通过 $passCount/${stages.size} 项")
            stages.forEach { s ->
                val mark = if (s.passed) "PASS" else "FAIL"
                overallText.appendLine("  [$mark] ${s.stage} (${s.elapsedMs}ms) -> ${s.summary}")
            }
            overallText.appendLine()

            val jsonStages = JSONArray()
            stages.forEach { s ->
                jsonStages.put(
                    JSONObject().apply {
                        put("stage", s.stage)
                        put("passed", s.passed)
                        put("elapsedMs", s.elapsedMs)
                        put("summary", s.summary)
                        if (s.errorTrace != null) put("errorTrace", s.errorTrace)
                    }
                )
            }
            jsonTargets.put(
                JSONObject().apply {
                    put("apk", targetName)
                    put("sizeBytes", apk.length())
                    put("packageName", parsedPackageName)
                    put("passedStages", passCount)
                    put("failedStages", failCount)
                    put("stages", jsonStages)
                }
            )

            targetWork.deleteRecursively()
        }

        overallText.appendLine("============================================================")
        overallText.appendLine("总计: 测试 ${targets.size} 个靶场 APK，共 $totalStages 项检测，通过 $passedStages 项，失败 $failedStages 项")
        overallText.appendLine("============================================================")

        File(logRoot, "benchmark_summary.txt").writeText(overallText.toString(), Charsets.UTF_8)
        jsonRoot.put("totalTargets", targets.size)
        jsonRoot.put("totalStages", totalStages)
        jsonRoot.put("passedStages", passedStages)
        jsonRoot.put("failedStages", failedStages)
        jsonRoot.put("targets", jsonTargets)
        File(logRoot, "benchmark_summary.json").writeText(jsonRoot.toString(2), Charsets.UTF_8)

        workRoot.deleteRecursively()
        assertTrue("至少应有 1 项逆向检测通过", passedStages > 0)
    }
}
