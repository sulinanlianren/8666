package com.shadiao.manager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.shadiao.manager.browser.RootShellHelper
import com.shadiao.manager.tools.AnsiTerminalParser
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter
import java.util.concurrent.Executors

/**
 * 交互式 VT-100 / ANSI 终端 (#9)：
 * 支持持久 Shell 会话、普通 sh / Root (su) 模式切换、ANSI 彩色渲染、命令历史与快捷按键栏。
 */
class TerminalActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_DIR = "extra_initial_dir"
    }

    private lateinit var tvModeBadge: TextView
    private lateinit var tvOutput: TextView
    private lateinit var outputScroll: ScrollView
    private lateinit var etCommand: EditText

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var shellProcess: Process? = null
    private var shellWriter: BufferedWriter? = null
    private var useRoot = false
    private val rawBuffer = StringBuilder()
    private val cmdHistory = mutableListOf<String>()
    private var historyIndex = -1
    private var currentDirPath = "/sdcard"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0D1117")

        currentDirPath = intent.getStringExtra(EXTRA_INITIAL_DIR)
            ?.takeIf { File(it).isDirectory }
            ?: filesDir.absolutePath

        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D1117"))
        }

        // Top toolbar
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#161B22"))
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
        }
        val btnBack = ImageView(this).apply {
            setImageResource(R.drawable.ic_nav_back)
            setColorFilter(Color.WHITE)
            setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            layoutParams = LinearLayout.LayoutParams((36 * d).toInt(), (36 * d).toInt())
            setOnClickListener { finish() }
        }
        val tvTitle = TextView(this).apply {
            text = "交互式终端"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * d).toInt()
            }
        }
        tvModeBadge = TextView(this).apply {
            text = "sh"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#3FB950"))
            setPadding((10 * d).toInt(), (5 * d).toInt(), (10 * d).toInt(), (5 * d).toInt())
            setOnClickListener { toggleShellMode() }
        }
        val btnCopy = TextView(this).apply {
            text = "复制"
            textSize = 12f
            setTextColor(Color.parseColor("#8B949E"))
            setPadding((8 * d).toInt(), (5 * d).toInt(), (8 * d).toInt(), (5 * d).toInt())
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("terminal_log", tvOutput.text))
                Toast.makeText(this@TerminalActivity, "已复制终端输出", Toast.LENGTH_SHORT).show()
            }
        }
        val btnClear = TextView(this).apply {
            text = "清屏"
            textSize = 12f
            setTextColor(Color.parseColor("#8B949E"))
            setPadding((8 * d).toInt(), (5 * d).toInt(), (8 * d).toInt(), (5 * d).toInt())
            setOnClickListener {
                rawBuffer.setLength(0)
                tvOutput.text = ""
            }
        }
        toolbar.addView(btnBack)
        toolbar.addView(tvTitle)
        toolbar.addView(tvModeBadge)
        toolbar.addView(btnCopy)
        toolbar.addView(btnClear)
        root.addView(toolbar)

        // Terminal output area
        tvOutput = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E6EDF3"))
            setTextIsSelectable(true)
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (12 * d).toInt())
        }
        outputScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(tvOutput)
        }
        root.addView(outputScroll)

        // Quick shortcut keys bar
        val shortcutScroll = HorizontalScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#161B22"))
            isHorizontalScrollBarEnabled = false
        }
        val shortcutRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
        }
        val shortcuts = listOf(
            "↑" to { navigateHistory(-1) },
            "↓" to { navigateHistory(1) },
            "Ctrl+C" to { restartSession() },
            "ls -la" to { sendCommand("ls -la") },
            "pwd" to { sendCommand("pwd") },
            "id" to { sendCommand("id") },
            "df -h" to { sendCommand("df -h") },
            "clear" to {
                rawBuffer.setLength(0)
                tvOutput.text = ""
            }
        )
        for ((label, action) in shortcuts) {
            val chip = TextView(this).apply {
                text = label
                textSize = 11.5f
                typeface = Typeface.MONOSPACE
                setTextColor(Color.parseColor("#C9D1D9"))
                setBackgroundColor(Color.parseColor("#21262D"))
                setPadding((10 * d).toInt(), (5 * d).toInt(), (10 * d).toInt(), (5 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (6 * d).toInt() }
                setOnClickListener { action() }
            }
            shortcutRow.addView(chip)
        }
        shortcutScroll.addView(shortcutRow)
        root.addView(shortcutScroll)

        // Command input bar
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0D1117"))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
        }
        val promptTv = TextView(this).apply {
            text = "$ "
            textSize = 14f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#3FB950"))
        }
        etCommand = EditText(this).apply {
            hint = "输入 shell 命令..."
            textSize = 13.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E7681"))
            setBackgroundColor(Color.TRANSPARENT)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEND ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    submitInput()
                    true
                } else false
            }
        }
        val btnSend = TextView(this).apply {
            text = "执行"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#58A6FF"))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
            setOnClickListener { submitInput() }
        }
        inputRow.addView(promptTv)
        inputRow.addView(etCommand)
        inputRow.addView(btnSend)
        root.addView(inputRow)

        setContentView(root)
        startShellSession()
    }

    override fun onDestroy() {
        runCatching { shellWriter?.close() }
        runCatching { shellProcess?.destroyForcibly() }
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun toggleShellMode() {
        if (!useRoot && !RootShellHelper.hasSuAccess(forceRefresh = true)) {
            Toast.makeText(this, "未检测到 Root (su) 权限，保持普通 sh 模式", Toast.LENGTH_SHORT).show()
            return
        }
        useRoot = !useRoot
        tvModeBadge.text = if (useRoot) "su (Root)" else "sh"
        tvModeBadge.setTextColor(Color.parseColor(if (useRoot) "#FF7B72" else "#3FB950"))
        restartSession()
    }

    private fun restartSession() {
        runCatching { shellWriter?.close() }
        runCatching { shellProcess?.destroyForcibly() }
        appendRaw("\n\u001B[33m[会话已重置]\u001B[0m\n")
        startShellSession()
    }

    private fun startShellSession() {
        ioExecutor.execute {
            runCatching {
                val cmd = if (useRoot) listOf("su") else listOf("/system/bin/sh")
                val pb = ProcessBuilder(cmd).apply {
                    directory(File(currentDirPath))
                    redirectErrorStream(true)
                    environment()["TERM"] = "xterm-256color"
                    environment()["HOME"] = filesDir.absolutePath
                }
                val proc = pb.start()
                shellProcess = proc
                shellWriter = BufferedWriter(OutputStreamWriter(proc.outputStream))
                appendRaw("\u001B[32mSD管理器终端已就绪 (${if (useRoot) "Root" else "sh"}) · 目录: $currentDirPath\u001B[0m\n")

                val buf = CharArray(2048)
                val reader = proc.inputStream.bufferedReader()
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    appendRaw(String(buf, 0, n))
                }
                appendRaw("\n\u001B[31m[Shell 进程已退出]\u001B[0m\n")
            }.onFailure { err ->
                appendRaw("\n\u001B[31m启动 Shell 失败: ${err.message}\u001B[0m\n")
            }
        }
    }

    private fun submitInput() {
        val cmd = etCommand.text?.toString()?.trim().orEmpty()
        if (cmd.isEmpty()) return
        etCommand.setText("")
        cmdHistory.add(cmd)
        historyIndex = cmdHistory.size
        sendCommand(cmd)
    }

    private fun navigateHistory(delta: Int) {
        if (cmdHistory.isEmpty()) return
        historyIndex = (historyIndex + delta).coerceIn(0, cmdHistory.size - 1)
        etCommand.setText(cmdHistory[historyIndex])
        etCommand.setSelection(etCommand.text.length)
    }

    private fun sendCommand(cmd: String) {
        appendRaw("\u001B[36m$ $cmd\u001B[0m\n")
        ioExecutor.execute {
            runCatching {
                val w = shellWriter ?: return@execute
                w.write(cmd)
                w.newLine()
                w.flush()
            }.onFailure { err ->
                appendRaw("\u001B[31m发送命令失败: ${err.message}\u001B[0m\n")
            }
        }
    }

    private fun appendRaw(chunk: String) {
        runOnUiThread {
            rawBuffer.append(chunk)
            if (rawBuffer.length > 64_000) {
                rawBuffer.delete(0, rawBuffer.length - 48_000)
            }
            val parsed = AnsiTerminalParser.parse(rawBuffer.toString())
            if (parsed.clearScreen) {
                rawBuffer.setLength(0)
            }
            val ssb = SpannableStringBuilder(parsed.text)
            for (sp in parsed.spans) {
                if (sp.start >= 0 && sp.end <= ssb.length && sp.start < sp.end) {
                    ssb.setSpan(ForegroundColorSpan(sp.fgColor), sp.start, sp.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (sp.bold) {
                        ssb.setSpan(StyleSpan(Typeface.BOLD), sp.start, sp.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
            tvOutput.text = ssb
            outputScroll.post { outputScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }
}
