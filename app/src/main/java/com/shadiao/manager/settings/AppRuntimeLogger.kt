package com.shadiao.manager.settings

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AppRuntimeLogger {

    private const val LOG_DIR = "runtime_logs"
    private const val LOG_FILE = "app_runtime.log"
    private const val MAX_LINES = 800

    private val lock = Any()
    private val lines = ArrayDeque<String>(MAX_LINES + 16)
    private var logFile: File? = null
    private var initialized = false
    private val timeFmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(context: Context) {
        synchronized(lock) {
            if (initialized) return
            initialized = true
            val dir = File(context.applicationContext.filesDir, LOG_DIR).apply { mkdirs() }
            val file = File(dir, LOG_FILE)
            logFile = file
            if (file.isFile) {
                runCatching {
                    file.readLines(Charsets.UTF_8).takeLast(MAX_LINES).forEach { lines.addLast(it) }
                }
            }
            val ver = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrDefault("?")
            appendLocked("I", "App", "=== SD管理器 v$ver 启动 (${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}) ===")
        }
    }

    fun i(tag: String, message: String) = log("I", tag, message, null)

    fun w(tag: String, message: String) = log("W", tag, message, null)

    fun e(tag: String, message: String, throwable: Throwable? = null) = log("E", tag, message, throwable)

    private fun log(level: String, tag: String, message: String, throwable: Throwable?) {
        synchronized(lock) {
            val fullMsg = if (throwable != null) {
                val trace = throwable.stackTraceToString().lineSequence().take(6).joinToString(" | ")
                "$message -> ${throwable::class.java.simpleName}: ${throwable.message} [$trace]"
            } else {
                message
            }
            appendLocked(level, tag, fullMsg)
        }
    }

    private fun appendLocked(level: String, tag: String, message: String) {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val line = "[$ts] [$level] [$tag] $message"
        lines.addLast(line)
        while (lines.size > MAX_LINES) {
            lines.removeFirst()
        }
        val file = logFile ?: return
        runCatching {
            if (lines.size >= MAX_LINES && file.length() > 128 * 1024) {
                file.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
            } else {
                file.appendText(line + "\n", Charsets.UTF_8)
            }
        }
    }

    fun getAllLogs(context: Context? = null): String {
        if (context != null && !initialized) init(context)
        synchronized(lock) {
            if (lines.isEmpty()) return "(暂无运行日志)"
            return lines.joinToString("\n")
        }
    }

    fun getLineCount(context: Context? = null): Int {
        if (context != null && !initialized) init(context)
        synchronized(lock) {
            return lines.size
        }
    }

    fun clear(context: Context? = null) {
        if (context != null && !initialized) init(context)
        synchronized(lock) {
            lines.clear()
            logFile?.let { runCatching { it.writeText("", Charsets.UTF_8) } }
        }
    }
}
