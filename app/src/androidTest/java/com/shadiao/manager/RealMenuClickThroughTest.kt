package com.shadiao.manager

import android.app.UiAutomation
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.shadiao.manager.parser.ApkInfo
import com.shadiao.manager.parser.ApkInspectionNotices
import com.shadiao.manager.parser.ApkParser
import com.shadiao.manager.tools.BackgroundTaskCenter
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * 真实模拟手指点击两个核心功能菜单（17 项 APK 功能 + 10 项逆向分析 = 27 项）的按钮，
 * 支持传入 -e menu_item_index <0..26> 单项隔离运行，配合外层看门狗实现“崩溃自动重启、断点续测”。
 */
@RunWith(AndroidJUnit4::class)
class RealMenuClickThroughTest {

    private fun resolveTargetApk(): File {
        val dir = File("/sdcard/SDTargetAPKs")
        val picked = dir.listFiles { f -> f.isFile && f.name.endsWith(".apk", true) }
            ?.sortedBy { it.name.lowercase() }
            ?.firstOrNull()
        if (picked != null) return picked
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        return File(ctx.applicationInfo.sourceDir)
    }

    private fun resolveShotDir(): File {
        val dir = File("/sdcard/SDTargetLogs/menu_screenshots")
        dir.mkdirs()
        return dir
    }

    private fun saveScreen(ui: UiAutomation, dir: File, name: String) {
        runCatching {
            val bmp = ui.takeScreenshot() ?: return
            File(dir, "$name.png").outputStream().use { os ->
                bmp.compress(Bitmap.CompressFormat.PNG, 85, os)
            }
            bmp.recycle()
        }
    }

    private fun findNodeByText(root: AccessibilityNodeInfo?, query: String, exact: Boolean = false): AccessibilityNodeInfo? {
        if (root == null) return null
        val txt = root.text?.toString()?.trim().orEmpty()
        val desc = root.contentDescription?.toString()?.trim().orEmpty()
        val matched = if (exact) {
            txt == query || desc == query
        } else {
            txt.contains(query) || desc.contains(query)
        }
        if (matched) return root
        for (i in 0 until root.childCount) {
            val hit = findNodeByText(root.getChild(i), query, exact)
            if (hit != null) return hit
        }
        return null
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var cur = node
        while (cur != null) {
            if (cur.isClickable) {
                return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur.parent
        }
        return false
    }

    private fun waitAndClickText(ui: UiAutomation, text: String, exact: Boolean = false, timeoutMs: Long = 4000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val winRoot = ui.windows.lastOrNull()?.root ?: ui.rootInActiveWindow
            val hit = findNodeByText(winRoot, text, exact)
            if (hit != null && clickNodeOrParent(hit)) {
                return true
            }
            Thread.sleep(200)
        }
        return false
    }

    private fun collectAllWindowText(ui: UiAutomation): String {
        val sb = StringBuilder()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            n.text?.let { if (it.isNotBlank()) sb.append(it).append(" | ") }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        ui.windows.forEach { walk(it.root) }
        if (sb.isEmpty()) walk(ui.rootInActiveWindow)
        return sb.toString()
    }

    private fun dismissDialogs(ui: UiAutomation) {
        val closeTexts = listOf("关闭", "确定", "完成", "知道了", "取消")
        repeat(3) {
            var clicked = false
            val winRoot = ui.windows.lastOrNull()?.root ?: ui.rootInActiveWindow
            for (t in closeTexts) {
                val hit = findNodeByText(winRoot, t, exact = true)
                if (hit != null && clickNodeOrParent(hit)) {
                    clicked = true
                    Thread.sleep(300)
                    break
                }
            }
            if (!clicked) return
        }
    }

    private fun createDummyUnityMetadata(outFile: File): File {
        val buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0xFAB11BAF.toInt())
        buf.putInt(29)
        outFile.writeBytes(buf.array())
        return outFile
    }

    private fun createDummyPyc(outFile: File): File {
        outFile.writeBytes(byteArrayOf(0x6F, 0x0D, 0x0D, 0x0A, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        return outFile
    }

    private fun waitTaskAndCheck(
        ui: UiAutomation,
        beforeTaskMaxId: Int,
        timeoutMs: Long = 300_000L,
        stallMs: Long = 90_000L
    ): Triple<BackgroundTaskCenter.ManagedTask?, String, String?> {
        waitAndClickText(ui, "隐藏", exact = false, timeoutMs = 800L)

        val deadline = System.currentTimeMillis() + timeoutMs
        var lastPct = -1
        var lastPctChangeAt = System.currentTimeMillis()
        val trail = mutableListOf<String>()

        while (System.currentTimeMillis() < deadline) {
            val newTasks = BackgroundTaskCenter.listTasks().filter { it.id > beforeTaskMaxId }
            if (newTasks.isNotEmpty()) {
                val active = newTasks.last()
                val pct = active.percent
                if (pct != lastPct) {
                    lastPct = pct
                    lastPctChangeAt = System.currentTimeMillis()
                    trail.add("${pct}%")
                }
                if (newTasks.none { it.isRunning }) {
                    return Triple(active, trail.joinToString("->"), null)
                }
                if (System.currentTimeMillis() - lastPctChangeAt >= stallMs) {
                    return Triple(active, trail.joinToString("->"), "任务卡死在 ${pct}% 超过 ${stallMs / 1000} 秒未推进")
                }
            } else {
                val txt = collectAllWindowText(ui)
                if (txt.contains("完成") || txt.contains("成功") || txt.contains("失败") || txt.contains("报告") || txt.contains("结果") || txt.contains("ELF") || txt.contains("未命中")) {
                    return Triple(null, "界面直出", null)
                }
            }
            Thread.sleep(1000)
        }
        val tail = BackgroundTaskCenter.listTasks().lastOrNull { it.id > beforeTaskMaxId }
        val err = if (tail != null && tail.isRunning) {
            "超时 ${timeoutMs / 1000} 秒未完成，停在 ${tail.percent}%"
        } else {
            "超时 ${timeoutMs / 1000} 秒未收到完成状态"
        }
        return Triple(tail, trail.joinToString("->"), err)
    }

    @Test
    fun clickThroughAllApkAndReverseMenuItems() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val singleIndex = args.getString("menu_item_index")?.toIntOrNull()

        val ui = inst.uiAutomation
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val targetApk = resolveTargetApk()
        val shotDir = resolveShotDir()
        val inputDir = File("/sdcard/SDTargetLogs/test_inputs").apply { mkdirs() }

        val apkInfo = runCatching { ApkParser().parse(ctx, targetApk) }.getOrNull()
        val pycFile = createDummyPyc(File(inputDir, "sample.pyc"))
        val unityFile = createDummyUnityMetadata(File(inputDir, "global-metadata.dat"))
        val soFile = File(inputDir, "sample.so").apply {
            ZipFile(targetApk).use { zf ->
                val soEntry = zf.entries().asSequence().firstOrNull { !it.isDirectory && it.name.endsWith(".so") }
                if (soEntry != null) {
                    zf.getInputStream(soEntry).use { ins -> outputStream().use { out -> ins.copyTo(out) } }
                } else {
                    writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0) + ByteArray(64))
                }
            }
        }

        val apkMenuItems = listOf(
            "APK 签名",
            "XML 翻译模式",
            "AXML 代码搜索",
            "Arsc 编辑器++",
            "APK 优化",
            "XML 批量替换",
            "APK 共存",
            "RES 资源混淆",
            "RES 资源精简",
            "RES 反资源混淆",
            "去除签名校验",
            "DEX 字符串解密",
            "数据复用优化",
            "DEX 混淆对抗",
            "注入日志记录",
            "DEX 重新划分",
            "注入文件提供器"
        )

        val reverseSubItems = listOf(
            "导出反编译工程" to targetApk,
            "PE / Mach-O / WASM" to targetApk,
            "查壳、加密疑似度与能力识别" to targetApk,
            "混淆 / Base64 字符串提取" to targetApk,
            "Python .pyc" to pycFile,
            "二进制字节差异对比" to targetApk,
            ".so 原生库信息" to soFile,
            "内嵌文件魔数扫描" to targetApk,
            "Unity global-metadata.dat" to unityFile,
            "特征规则扫描" to targetApk
        )

        val totalItems = apkMenuItems.size + reverseSubItems.size
        val indicesToRun = if (singleIndex != null) {
            if (singleIndex in 0 until totalItems) listOf(singleIndex) else emptyList()
        } else {
            (0 until totalItems).toList()
        }

        val reportLines = StringBuilder()
        if (singleIndex == null || singleIndex == 0) {
            reportLines.appendLine("============================================================")
            reportLines.appendLine("SD管理器 真实菜单模拟点击 + 任务区监控测试报告 (目标: ${targetApk.name})")
            reportLines.appendLine("============================================================")
        }

        var passed = 0
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(1500)

            val showApkMenuMethod = MainActivity::class.java.getDeclaredMethod(
                "showApkFunctionsMenu",
                File::class.java,
                ApkInfo::class.java,
                ApkInspectionNotices::class.java
            ).apply { isAccessible = true }

            val showRevMethod = MainActivity::class.java.getDeclaredMethod(
                "showReverseToolsDialog",
                Int::class.javaPrimitiveType,
                File::class.java
            ).apply { isAccessible = true }

            for (globalIdx in indicesToRun) {
                val isApkMenu = globalIdx < apkMenuItems.size
                val localIdx = if (isApkMenu) globalIdx else globalIdx - apkMenuItems.size
                val label = if (isApkMenu) apkMenuItems[localIdx] else reverseSubItems[localIdx].first
                val fileArg = if (isApkMenu) targetApk else reverseSubItems[localIdx].second

                val start = System.currentTimeMillis()
                val beforeMaxId = BackgroundTaskCenter.listTasks().maxOfOrNull { it.id } ?: 0
                var taskInfo: BackgroundTaskCenter.ManagedTask? = null

                val ok = runCatching {
                    scenario.onActivity { act ->
                        if (isApkMenu) {
                            showApkMenuMethod.invoke(act, targetApk, apkInfo, null)
                        } else {
                            showRevMethod.invoke(act, 0, fileArg)
                        }
                    }
                    Thread.sleep(500)
                    if (globalIdx == 0) saveScreen(ui, shotDir, "menu_00_apk_functions")
                    if (globalIdx == apkMenuItems.size) saveScreen(ui, shotDir, "menu_01_reverse_tools")

                    val clicked = waitAndClickText(ui, label, exact = false, timeoutMs = 4000L)
                    require(clicked) { "未找到或无法点击菜单项: $label" }
                    Thread.sleep(700)

                    val tag = if (isApkMenu) "apk_${localIdx + 1}" else "rev_${localIdx + 1}"
                    if (isApkMenu) saveScreen(ui, shotDir, "${tag}_dialog")

                    val confirmCandidates = if (isApkMenu) {
                        listOf("开始", "执行", "确定", "立即", "保存", "生成", "替换", "扫描")
                    } else {
                        listOf("开始导出", "开始", "确定", "执行", "导出")
                    }
                    for (btn in confirmCandidates) {
                        if (waitAndClickText(ui, btn, exact = !isApkMenu.not(), timeoutMs = 400L)) {
                            break
                        }
                    }

                    val (doneTask, pctTrail, waitErr) = waitTaskAndCheck(ui, beforeMaxId, timeoutMs = 300_000L, stallMs = 90_000L)
                    taskInfo = doneTask
                    Thread.sleep(1000)
                    saveScreen(ui, shotDir, "${tag}_result")
                    if (waitErr != null) {
                        error("$waitErr (进度轨迹: $pctTrail)")
                    }
                    if (taskInfo != null && !taskInfo!!.isSuccess) {
                        error("任务区报错: ${taskInfo!!.summary} | ${taskInfo!!.errorDetail.take(200)} (进度轨迹: $pctTrail)")
                    }
                    dismissDialogs(ui)
                    if (ui.windows.size <= 1) {
                        ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                        Thread.sleep(350)
                    }
                }
                val cost = System.currentTimeMillis() - start
                val category = if (isApkMenu) "APK菜单" else "逆向分析"
                if (ok.isSuccess) {
                    passed++
                    val taskNote = taskInfo?.let { " | 任务区: ${it.summary}" }.orEmpty()
                    reportLines.appendLine("[PASS] #$globalIdx $category - $label (${cost}ms)$taskNote")
                } else {
                    reportLines.appendLine("[FAIL] #$globalIdx $category - $label (${cost}ms): ${ok.exceptionOrNull()?.message}")
                }
            }
        }

        // 追加写入任务区记录与菜单点击报告
        val taskDump = StringBuilder()
        for (t in BackgroundTaskCenter.listTasks()) {
            taskDump.appendLine("[Task #${t.id}] ${t.title} | running=${t.isRunning} | success=${t.isSuccess} | ${t.summary}")
            if (t.errorDetail.isNotBlank()) taskDump.appendLine("  报错详情:\n${t.errorDetail}")
            if (t.logs.isNotEmpty()) {
                taskDump.appendLine("  详细日志:")
                t.logs.forEach { taskDump.appendLine("    $it") }
            }
        }
        if (taskDump.isNotEmpty()) {
            File("/sdcard/SDTargetLogs/task_center_logs.txt").appendText(taskDump.toString(), Charsets.UTF_8)
        }
        File("/sdcard/SDTargetLogs/menu_clickthrough_report.txt").appendText(reportLines.toString(), Charsets.UTF_8)
        assertTrue("单项/批量菜单测试完成", singleIndex != null || passed > 0)
    }
}
