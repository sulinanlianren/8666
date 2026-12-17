package com.shadiao.manager.tools

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * 应用内后台任务区：统一管理耗时导出/反编译等任务，支持实时监控、失败/崩溃自动记录与 AI 诊断报告导出。
 */
object BackgroundTaskCenter {

    data class ManagedTask(
        val id: Int,
        val title: String,
        @Volatile var percent: Int = 0,
        @Volatile var statusText: String = "准备中...",
        @Volatile var isRunning: Boolean = true,
        @Volatile var isSuccess: Boolean = false,
        @Volatile var summary: String = "",
        @Volatile var targetFile: File? = null,
        @Volatile var isPaused: Boolean = false,
        @Volatile var onPauseToggle: ((Boolean) -> Unit)? = null,
        @Volatile var onCancel: (() -> Unit)? = null,
        val startedAtMs: Long = System.currentTimeMillis(),
        @Volatile var lastActiveAtMs: Long = System.currentTimeMillis(),
        @Volatile var finishedAtMs: Long = 0L,
        @Volatile var currentItem: String = "",
        @Volatile var warningCount: Int = 0,
        @Volatile var stallAnalysis: String = "",
        @Volatile var errorDetail: String = "",
        val logs: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    )

    private val idGen = AtomicInteger(1)
    private val tasks = CopyOnWriteArrayList<ManagedTask>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile
    private var snapshotFile: File? = null
    @Volatile
    private var historyFile: File? = null
    @Volatile
    private var storageInitialized = false

    fun initStorage(filesDir: File) {
        if (storageInitialized) return
        storageInitialized = true
        val dir = File(filesDir, "task_reports").apply { mkdirs() }
        val file = File(dir, "last_failed_task.txt")
        snapshotFile = file
        val hFile = File(dir, "task_history.json")
        historyFile = hFile
        if (hFile.isFile && tasks.isEmpty()) {
            loadHistory(hFile)
        }
        if (file.isFile && tasks.isEmpty()) {
            runCatching {
                val raw = file.readText(Charsets.UTF_8)
                val lines = raw.lines()
                val title = lines.firstOrNull { it.startsWith("TITLE=") }?.removePrefix("TITLE=").orEmpty()
                val pct = lines.firstOrNull { it.startsWith("PCT=") }?.removePrefix("PCT=")?.toIntOrNull() ?: 0
                val summary = lines.firstOrNull { it.startsWith("SUMMARY=") }?.removePrefix("SUMMARY=").orEmpty()
                val cur = lines.firstOrNull { it.startsWith("CUR=") }?.removePrefix("CUR=").orEmpty()
                val warns = lines.firstOrNull { it.startsWith("WARNS=") }?.removePrefix("WARNS=")?.toIntOrNull() ?: 0
                val logSection = raw.substringAfter("---LOGS---\n", "").substringBefore("\n---ERROR---\n", "")
                val errSection = raw.substringAfter("---ERROR---\n", "")
                if (title.isNotBlank()) {
                    val restored = ManagedTask(
                        id = idGen.getAndIncrement(),
                        title = "$title（上次异常中断记录）",
                        percent = pct,
                        statusText = "失败/崩溃",
                        isRunning = false,
                        isSuccess = false,
                        summary = summary.ifBlank { "上次运行发生异常或崩溃" },
                        finishedAtMs = file.lastModified(),
                        currentItem = cur,
                        warningCount = warns,
                        stallAnalysis = "❌ $summary",
                        errorDetail = errSection.trim()
                    )
                    logSection.lines().filter { it.isNotBlank() }.forEach { restored.logs.add(it) }
                    tasks.add(restored)
                }
            }
        }
    }

    fun addListener(listener: () -> Unit) {
        if (listener !in listeners) listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyChanged() {
        listeners.forEach { runCatching { it() } }
    }

    fun startTask(title: String): ManagedTask {
        val task = ManagedTask(id = idGen.getAndIncrement(), title = title)
        tasks.add(0, task)
        notifyChanged()
        return task
    }

    fun updateProgress(taskId: Int, percent: Int, statusText: String, currentItem: String? = null) {
        val t = tasks.firstOrNull { it.id == taskId } ?: return
        t.percent = percent.coerceIn(0, 100)
        t.statusText = statusText
        if (currentItem != null && currentItem != t.currentItem) {
            t.currentItem = currentItem
            t.lastActiveAtMs = System.currentTimeMillis()
            t.stallAnalysis = ""
        }
        notifyChanged()
    }

    fun appendLog(taskId: Int, msg: String, isWarning: Boolean = false) {
        val t = tasks.firstOrNull { it.id == taskId } ?: return
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        t.logs.add("[$ts] $msg")
        while (t.logs.size > 50) {
            runCatching { t.logs.removeAt(0) }
        }
        if (isWarning) t.warningCount++
        t.lastActiveAtMs = System.currentTimeMillis()
        notifyChanged()
    }

    fun setPaused(taskId: Int, paused: Boolean) {
        val t = tasks.firstOrNull { it.id == taskId } ?: return
        t.isPaused = paused
        if (t.isRunning) {
            t.statusText = if (paused) "已暂停" else "正在恢复..."
        }
        notifyChanged()
    }

    fun completeTask(
        taskId: Int,
        success: Boolean,
        summary: String,
        targetFile: File? = null,
        errorDetail: String = ""
    ) {
        val t = tasks.firstOrNull { it.id == taskId } ?: return
        val now = System.currentTimeMillis()
        t.percent = if (success) 100 else t.percent
        t.isRunning = false
        t.isSuccess = success
        t.summary = summary
        t.statusText = if (success) "已完成" else "失败"
        t.targetFile = targetFile
        t.finishedAtMs = now
        if (!success) {
            t.errorDetail = errorDetail
            t.stallAnalysis = "❌ 任务失败：$summary"
            val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))
            t.logs.add("[$ts] ❌ 任务失败：$summary")
            if (errorDetail.isNotBlank()) {
                val firstLine = errorDetail.lineSequence().firstOrNull { it.isNotBlank() }?.take(180).orEmpty()
                if (firstLine.isNotBlank()) {
                    t.logs.add("[$ts] ❌ 异常详情：$firstLine")
                }
            }
            t.warningCount++
            persistFailedTask(t)
        } else {
            runCatching { snapshotFile?.delete() }
        }
        persistHistory()
        notifyChanged()
    }

    fun markAllRunningFailedOnCrash(crashSummary: String, crashTrace: String) {
        val now = System.currentTimeMillis()
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(now))
        tasks.filter { it.isRunning }.forEach { t ->
            t.isRunning = false
            t.isSuccess = false
            t.summary = crashSummary
            t.statusText = "崩溃终止"
            t.finishedAtMs = now
            t.errorDetail = crashTrace
            t.stallAnalysis = "❌ 应用崩溃：$crashSummary"
            t.logs.add("[$ts] ❌ 应用崩溃：$crashSummary")
            t.warningCount++
            persistFailedTask(t)
        }
        notifyChanged()
    }

    private fun persistFailedTask(t: ManagedTask) {
        val file = snapshotFile ?: return
        runCatching {
            val content = buildString {
                appendLine("TITLE=${t.title}")
                appendLine("PCT=${t.percent}")
                appendLine("SUMMARY=${t.summary.replace("\n", " ")}")
                appendLine("CUR=${t.currentItem.replace("\n", " ")}")
                appendLine("WARNS=${t.warningCount}")
                appendLine("---LOGS---")
                appendLine(t.logs.joinToString("\n"))
                appendLine("---ERROR---")
                appendLine(t.errorDetail)
            }
            file.writeText(content, Charsets.UTF_8)
        }
    }

    fun buildAiDiagnosticReport(t: ManagedTask): String {
        val endMs = if (t.isRunning) System.currentTimeMillis() else t.finishedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        val elapsedSec = ((endMs - t.startedAtMs) / 1000L).coerceAtLeast(0L)
        val stallSec = ((endMs - t.lastActiveAtMs) / 1000L).coerceAtLeast(0L)
        val elapsedStr = String.format(Locale.getDefault(), "%02d:%02d", elapsedSec / 60L, elapsedSec % 60L)
        val stateStr = when {
            t.isRunning && t.isPaused -> "⏸ 已暂停"
            t.isRunning -> "▶ 进行中"
            t.isSuccess -> "✅ 已完成"
            else -> "❌ 已失败（已停止）"
        }
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        val curTarget = t.currentItem.ifBlank { t.statusText }
        return buildString {
            appendLine("# SD管理器 导出任务诊断报告")
            appendLine("- 任务：${t.title}")
            appendLine("- 任务状态：$stateStr")
            appendLine("- 当前进度：${t.percent}% | 已耗时：$elapsedStr | 停留时长：${stallSec}s")
            appendLine("- 当前处理：$curTarget")
            appendLine("- 内存状态：${usedMb}MB / ${maxMb}MB | 警告次数：${t.warningCount}")
            if (!t.isRunning && !t.isSuccess && t.summary.isNotBlank()) {
                appendLine("- 失败原因：${t.summary}")
            }
            if (t.stallAnalysis.isNotBlank()) {
                appendLine("- 自动分析：${t.stallAnalysis}")
            }
            appendLine()
            appendLine("## 实时过程日志")
            appendLine("```")
            appendLine(if (t.logs.isEmpty()) "(暂无过程日志)" else t.logs.joinToString("\n"))
            appendLine("```")
            if (t.errorDetail.isNotBlank()) {
                appendLine()
                appendLine("## 崩溃与报错堆栈")
                appendLine("```")
                appendLine(t.errorDetail)
                appendLine("```")
            }
        }
    }

    fun listTasks(): List<ManagedTask> = tasks.toList()

    fun runningTasks(): List<ManagedTask> = tasks.filter { it.isRunning }

    fun clearFinished() {
        tasks.removeAll { !it.isRunning }
        runCatching { snapshotFile?.delete() }
        runCatching { historyFile?.delete() }
        notifyChanged()
    }

    private fun loadHistory(file: File) {
        runCatching {
            val arr = org.json.JSONArray(file.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val title = obj.optString("title")
                if (title.isBlank()) continue
                val t = ManagedTask(
                    id = idGen.getAndIncrement(),
                    title = title,
                    percent = obj.optInt("percent", 100),
                    statusText = obj.optString("statusText", "已完成"),
                    isRunning = false,
                    isSuccess = obj.optBoolean("isSuccess", true),
                    summary = obj.optString("summary", ""),
                    targetFile = obj.optString("targetPath", "").takeIf { it.isNotBlank() }?.let { File(it) },
                    startedAtMs = obj.optLong("startedAtMs", System.currentTimeMillis()),
                    lastActiveAtMs = obj.optLong("finishedAtMs", System.currentTimeMillis()),
                    finishedAtMs = obj.optLong("finishedAtMs", System.currentTimeMillis()),
                    currentItem = obj.optString("currentItem", ""),
                    warningCount = obj.optInt("warningCount", 0),
                    stallAnalysis = obj.optString("stallAnalysis", ""),
                    errorDetail = obj.optString("errorDetail", "")
                )
                val logsArr = obj.optJSONArray("logs")
                if (logsArr != null) {
                    for (j in 0 until logsArr.length()) {
                        val line = logsArr.optString(j)
                        if (line.isNotBlank()) t.logs.add(line)
                    }
                }
                tasks.add(t)
            }
        }
    }

    private fun persistHistory() {
        val file = historyFile ?: return
        runCatching {
            val arr = org.json.JSONArray()
            tasks.filter { !it.isRunning }.take(60).forEach { t ->
                val obj = org.json.JSONObject().apply {
                    put("title", t.title)
                    put("percent", t.percent)
                    put("statusText", t.statusText)
                    put("isSuccess", t.isSuccess)
                    put("summary", t.summary)
                    put("targetPath", t.targetFile?.absolutePath ?: "")
                    put("startedAtMs", t.startedAtMs)
                    put("finishedAtMs", t.finishedAtMs)
                    put("currentItem", t.currentItem)
                    put("warningCount", t.warningCount)
                    put("stallAnalysis", t.stallAnalysis)
                    put("errorDetail", t.errorDetail)
                    val logsArr = org.json.JSONArray()
                    t.logs.takeLast(20).forEach { logsArr.put(it) }
                    put("logs", logsArr)
                }
                arr.put(obj)
            }
            file.writeText(arr.toString(), Charsets.UTF_8)
        }
    }
}
