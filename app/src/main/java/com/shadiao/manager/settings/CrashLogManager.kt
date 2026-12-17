package com.shadiao.manager.settings

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashLogManager {

    private const val DIR_NAME = "crash_logs"
    private const val MAX_LOGS = 20
    private const val PREFS_NAME = "crash_log_prefs"
    private const val KEY_LAST_EXIT_TS = "last_recorded_exit_ts"
    private const val KEY_LAST_JAVA_CRASH_TS = "last_java_crash_ts"

    @Volatile
    private var ourHandler: Thread.UncaughtExceptionHandler? = null

    fun install(context: Context) {
        ensureHandler(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appContext = context.applicationContext
            Thread {
                runCatching { collectHistoricalExitReasons(appContext) }
            }.start()
        }
    }

    fun ensureHandler(context: Context) {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (current != null && current === ourHandler) return
        val appContext = context.applicationContext
        val previousHandler = current
        val wrapper = Thread.UncaughtExceptionHandler { thread, throwable ->
            runCatching {
                recordCrash(appContext, thread, throwable)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
        ourHandler = wrapper
        Thread.setDefaultUncaughtExceptionHandler(wrapper)
    }

    fun collectPendingExitReasonsSync(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { collectHistoricalExitReasons(context.applicationContext) }
        }
    }

    fun getLogsDir(filesDir: File): File = File(filesDir, DIR_NAME).apply { mkdirs() }

    fun listLogs(filesDir: File): List<File> {
        val dir = getLogsDir(filesDir)
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".md") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun clearLogs(filesDir: File) {
        listLogs(filesDir).forEach { it.delete() }
    }

    fun recordCrash(context: Context, thread: Thread, throwable: Throwable): File {
        val nowMs = System.currentTimeMillis()
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_JAVA_CRASH_TS, nowMs)
                .commit()
        }
        val pkgInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val versionName = pkgInfo?.versionName ?: "unknown"
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo?.longVersionCode ?: 0L
        } else {
            @Suppress("DEPRECATION")
            (pkgInfo?.versionCode ?: 0).toLong()
        }
        runCatching {
            val msg = "发生未捕获崩溃：${throwable::class.java.simpleName}: ${throwable.message ?: "无详细信息"}"
            com.shadiao.manager.tools.BackgroundTaskCenter.markAllRunningFailedOnCrash(
                msg,
                throwable.stackTraceToString().take(3000)
            )
        }
        return writeCrashFile(
            filesDir = context.filesDir,
            threadName = thread.name,
            throwable = throwable,
            versionName = versionName,
            versionCode = versionCode,
            nowMs = nowMs
        )
    }

    private fun collectHistoricalExitReasons(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastExitTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
        val lastJavaCrashTs = prefs.getLong(KEY_LAST_JAVA_CRASH_TS, 0L)
        val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
        var maxSeenTs = lastExitTs

        for (info in exits.sortedBy { it.timestamp }) {
            val ts = info.timestamp
            if (ts <= lastExitTs) continue
            if (ts > maxSeenTs) maxSeenTs = ts

            val reason = info.reason
            val isAbnormal = reason == ApplicationExitInfo.REASON_CRASH ||
                reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                reason == ApplicationExitInfo.REASON_ANR ||
                reason == ApplicationExitInfo.REASON_LOW_MEMORY ||
                reason == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ||
                reason == ApplicationExitInfo.REASON_SIGNALED ||
                reason == ApplicationExitInfo.REASON_OTHER
            if (!isAbnormal) continue

            // Avoid duplicating a Java crash that was already written within 4 seconds
            if (reason == ApplicationExitInfo.REASON_CRASH &&
                kotlin.math.abs(ts - lastJavaCrashTs) < 4000L &&
                listLogs(context.filesDir).isNotEmpty()
            ) {
                continue
            }

            val traceSnippet = runCatching {
                info.traceInputStream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    reader.readText().take(8000)
                }
            }.getOrNull().orEmpty()

            val reasonName = exitReasonLabel(reason)
            val pkgInfo = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0)
            }.getOrNull()
            val versionName = pkgInfo?.versionName ?: "unknown"
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkgInfo?.longVersionCode ?: 0L
            } else {
                0L
            }
            val dir = getLogsDir(context.filesDir)
            val fileFmt = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
            val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            val md = buildExitReasonMarkdown(
                reasonLabel = reasonName,
                status = info.status,
                importance = info.importance,
                pssKb = info.pss,
                rssKb = info.rss,
                description = info.description ?: "(无附加说明)",
                traceSnippet = traceSnippet,
                versionName = versionName,
                versionCode = versionCode,
                timestampStr = timeFmt.format(Date(ts))
            )
            val outFile = File(dir, "crash_exit_${fileFmt.format(Date(ts))}.md")
            writeUtf8Synced(outFile, md)
            pruneOldLogs(dir)
        }
        if (maxSeenTs > lastExitTs) {
            prefs.edit().putLong(KEY_LAST_EXIT_TS, maxSeenTs).apply()
        }
    }

    fun exitReasonLabel(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "Java 未捕获异常崩溃 (REASON_CRASH)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生层闪退 / SIGSEGV / SIGABRT (REASON_CRASH_NATIVE)"
        ApplicationExitInfo.REASON_ANR -> "应用无响应 (REASON_ANR)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "系统低内存查杀 / LMK (REASON_LOW_MEMORY)"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "资源占用过高被系统终止"
        ApplicationExitInfo.REASON_SIGNALED -> "收到系统终止信号 (REASON_SIGNALED)"
        ApplicationExitInfo.REASON_OTHER -> "异常退出 (REASON_OTHER)"
        else -> "退出码 ($reason)"
    }

    fun writeCrashFile(
        filesDir: File,
        threadName: String,
        throwable: Throwable,
        versionName: String,
        versionCode: Long,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val dir = getLogsDir(filesDir)
        val fileFmt = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val tsFile = fileFmt.format(Date(nowMs))
        val tsDisplay = timeFmt.format(Date(nowMs))

        val md = buildMarkdownReport(
            threadName = threadName,
            throwable = throwable,
            versionName = versionName,
            versionCode = versionCode,
            timestampStr = tsDisplay
        )
        val outFile = File(dir, "crash_$tsFile.md")
        writeUtf8Synced(outFile, md)
        pruneOldLogs(dir)
        return outFile
    }

    private fun writeUtf8Synced(outFile: File, text: String) {
        FileOutputStream(outFile).use { fos ->
            fos.write(text.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
    }

    fun buildExitReasonMarkdown(
        reasonLabel: String,
        status: Int,
        importance: Int,
        pssKb: Long,
        rssKb: Long,
        description: String,
        traceSnippet: String,
        versionName: String,
        versionCode: Long,
        timestampStr: String
    ): String {
        val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Unknown" }
        val os = "Android ${Build.VERSION.RELEASE ?: "?"} (API ${Build.VERSION.SDK_INT})"
        return buildString {
            appendLine("# ShadiaoManager 异常退出报告 (系统级捕获)")
            appendLine()
            appendLine("## 基本信息")
            appendLine("- **应用版本**：v$versionName (code $versionCode)")
            appendLine("- **发生时间**：$timestampStr")
            appendLine("- **设备型号**：$device")
            appendLine("- **系统版本**：$os")
            appendLine("- **退出原因**：$reasonLabel")
            appendLine("- **退出状态码**：$status（进程重要度：$importance）")
            appendLine("- **内存占用**：PSS=${pssKb / 1024} MB / RSS=${rssKb / 1024} MB")
            appendLine("- **系统描述**：`$description`")
            if (traceSnippet.isNotBlank()) {
                appendLine()
                appendLine("## 原生/系统追踪栈 (Trace)")
                appendLine("```text")
                appendLine(traceSnippet.trimEnd())
                appendLine("```")
            }
        }
    }

    fun buildMarkdownReport(
        threadName: String,
        throwable: Throwable,
        versionName: String,
        versionCode: Long,
        timestampStr: String
    ): String {
        val stack = throwable.stackTraceToString()
        val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Unknown" }
        val os = "Android ${Build.VERSION.RELEASE ?: "?"} (API ${Build.VERSION.SDK_INT})"
        val abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "arm64-v8a"
        val exName = throwable::class.java.name
        val exMsg = throwable.message ?: "(no message)"

        return buildString {
            appendLine("# ShadiaoManager 崩溃日志报告")
            appendLine()
            appendLine("请直接分析以下 Android 崩溃堆栈并给出根因定位与 Kotlin 修复建议。")
            appendLine()
            appendLine("## 基本信息")
            appendLine("- **应用版本**：v$versionName (code $versionCode)")
            appendLine("- **发生时间**：$timestampStr")
            appendLine("- **设备型号**：$device")
            appendLine("- **系统版本**：$os")
            appendLine("- **CPU 架构**：$abi")
            appendLine("- **崩溃线程**：`$threadName`")
            appendLine("- **异常类型**：`$exName`")
            appendLine("- **异常信息**：`$exMsg`")
            appendLine()
            appendLine("## 完整堆栈 (Stack Trace)")
            appendLine("```text")
            appendLine(stack.trimEnd())
            appendLine("```")
        }
    }

    fun combineLogsAsMarkdown(files: List<File>): String {
        if (files.isEmpty()) return ""
        if (files.size == 1) return files.first().readText(Charsets.UTF_8)
        return files.joinToString("\n\n---\n\n") { file ->
            file.readText(Charsets.UTF_8).trim()
        }
    }

    fun exportMarkdownToPublicOrAppDir(
        context: Context,
        markdownContent: String,
        fileName: String = "ShadiaoManager_Crash_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.md"
    ): File {
        val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (dlDir != null && (dlDir.exists() || dlDir.mkdirs()) && dlDir.canWrite()) {
            val target = File(dlDir, fileName)
            val ok = runCatching { target.writeText(markdownContent, Charsets.UTF_8) }.isSuccess
            if (ok) return target
        }
        val fallbackDir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
        fallbackDir.mkdirs()
        val fallback = File(fallbackDir, fileName)
        fallback.writeText(markdownContent, Charsets.UTF_8)
        return fallback
    }

    private fun pruneOldLogs(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".md") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (files.size > MAX_LOGS) {
            files.drop(MAX_LOGS).forEach { it.delete() }
        }
    }
}
