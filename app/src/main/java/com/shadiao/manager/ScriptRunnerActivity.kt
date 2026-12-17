package com.shadiao.manager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.browser.RootShellHelper
import com.shadiao.manager.tools.ScriptRunnerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 脚本 / 插件运行器 (#10)：
 * 内置常用系统/逆向脚本模板，并支持运行自定义 .sh 脚本文件，实时流式输出执行日志。
 */
class ScriptRunnerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SCRIPT_PATH = "extra_script_path"
        const val EXTRA_WORKING_DIR = "extra_working_dir"
    }

    private lateinit var listContainer: LinearLayout
    private lateinit var tvConsole: TextView
    private lateinit var consoleScroll: ScrollView
    private lateinit var cbRoot: CheckBox

    private lateinit var scriptsDir: File
    private lateinit var workingDir: File

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#1E232B")

        scriptsDir = File(filesDir, "scripts").also { ScriptRunnerEngine.ensureDefaultScripts(it) }
        val passedDir = intent.getStringExtra(EXTRA_WORKING_DIR)
        workingDir = if (!passedDir.isNullOrEmpty() && File(passedDir).isDirectory) File(passedDir) else filesDir

        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#14171D"))
        }

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1E232B"))
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
        }
        val btnBack = ImageView(this).apply {
            setImageResource(R.drawable.ic_nav_back)
            setColorFilter(Color.WHITE)
            setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            layoutParams = LinearLayout.LayoutParams((36 * d).toInt(), (36 * d).toInt())
            setOnClickListener { finish() }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * d).toInt()
            }
        }
        titleCol.addView(TextView(this).apply {
            text = "脚本 / 插件运行器"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        titleCol.addView(TextView(this).apply {
            text = "工作目录: ${workingDir.absolutePath}"
            textSize = 11f
            setTextColor(Color.parseColor("#90A4AE"))
            maxLines = 1
        })
        val btnNew = TextView(this).apply {
            text = "+ 新建"
            textSize = 12.5f
            setTextColor(Color.parseColor("#80CBC4"))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
            setOnClickListener { showCreateScriptDialog() }
        }
        toolbar.addView(btnBack)
        toolbar.addView(titleCol)
        toolbar.addView(btnNew)
        root.addView(toolbar)

        // Root toggle row
        val optRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1B2028"))
            setPadding((12 * d).toInt(), (4 * d).toInt(), (12 * d).toInt(), (4 * d).toInt())
        }
        cbRoot = CheckBox(this).apply {
            text = "以 Root (su) 权限运行"
            textSize = 12.5f
            setTextColor(Color.parseColor("#E6EDF3"))
        }
        val btnCopyOut = TextView(this).apply {
            text = "复制输出"
            textSize = 12f
            setTextColor(Color.parseColor("#58A6FF"))
            setPadding((10 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("script_output", tvConsole.text))
                Toast.makeText(this@ScriptRunnerActivity, "已复制脚本输出", Toast.LENGTH_SHORT).show()
            }
        }
        optRow.addView(cbRoot, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        optRow.addView(btnCopyOut)
        root.addView(optRow)

        // Script list
        val listScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
        }
        listScroll.addView(listContainer)
        root.addView(listScroll)

        // Console output
        val consoleHeader = TextView(this).apply {
            text = "运行输出："
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#90A4AE"))
            setBackgroundColor(Color.parseColor("#0D1117"))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (2 * d).toInt())
        }
        root.addView(consoleHeader)

        tvConsole = TextView(this).apply {
            text = "点击上方任意脚本即可运行..."
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#3FB950"))
            setTextIsSelectable(true)
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
        }
        consoleScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D1117"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (210 * d).toInt())
            addView(tvConsole)
        }
        root.addView(consoleScroll)

        setContentView(root)
        refreshScriptsList()

        val directScript = intent.getStringExtra(EXTRA_SCRIPT_PATH)
        if (!directScript.isNullOrEmpty() && File(directScript).isFile) {
            promptAndRun(ScriptRunnerEngine.parseScriptMeta(File(directScript)))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshScriptsList()
    }

    private fun refreshScriptsList() {
        listContainer.removeAllViews()
        val d = resources.displayMetrics.density
        val scripts = ScriptRunnerEngine.listScripts(scriptsDir)
        for (meta in scripts) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.parseColor("#1E232B"))
                setPadding((12 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * d).toInt() }
                setOnClickListener { promptAndRun(meta) }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = meta.name
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
            })
            col.addView(TextView(this).apply {
                text = meta.description
                textSize = 11.5f
                setTextColor(Color.parseColor("#90A4AE"))
            })
            val btnEdit = TextView(this).apply {
                text = "编辑"
                textSize = 12f
                setTextColor(Color.parseColor("#80CBC4"))
                setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
                setOnClickListener {
                    startActivity(
                        Intent(this@ScriptRunnerActivity, CodeEditorActivity::class.java).apply {
                            putExtra(CodeEditorActivity.EXTRA_TITLE, meta.file.name)
                            putExtra(CodeEditorActivity.EXTRA_CONTENT, runCatching { meta.file.readText() }.getOrDefault(""))
                            putExtra(CodeEditorActivity.EXTRA_SAVE_PATH, meta.file.absolutePath)
                        }
                    )
                }
            }
            val btnRun = TextView(this).apply {
                text = "运行"
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#58A6FF"))
                setPadding((10 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
                setOnClickListener { promptAndRun(meta) }
            }
            card.addView(col)
            card.addView(btnEdit)
            card.addView(btnRun)
            listContainer.addView(card)
        }
    }

    private fun promptAndRun(meta: ScriptRunnerEngine.ScriptMeta) {
        if (meta.argHint.isEmpty()) {
            executeScript(meta.file, "")
            return
        }
        val input = EditText(this).apply {
            hint = meta.argHint
        }
        AlertDialog.Builder(this)
            .setTitle(meta.name)
            .setMessage(meta.description)
            .setView(input)
            .setPositiveButton("运行") { _, _ ->
                executeScript(meta.file, input.text?.toString()?.trim().orEmpty())
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun executeScript(scriptFile: File, arg1: String) {
        val wantRoot = cbRoot.isChecked
        if (wantRoot && !RootShellHelper.hasSuAccess()) {
            Toast.makeText(this, "未获取到 Root (su) 权限，将以普通权限运行", Toast.LENGTH_SHORT).show()
        }
        val actualRoot = wantRoot && RootShellHelper.hasSuAccess()
        tvConsole.text = "▶ 正在运行 ${scriptFile.name}...\n"

        val task = com.shadiao.manager.tools.BackgroundTaskCenter.startTask("运行脚本：${scriptFile.name}")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    ScriptRunnerEngine.runScript(scriptFile, workingDir, arg1, actualRoot) { line ->
                        runOnUiThread {
                            tvConsole.append(line + "\n")
                            consoleScroll.post { consoleScroll.fullScroll(View.FOCUS_DOWN) }
                        }
                    }
                }
            }
            res.onSuccess { r ->
                com.shadiao.manager.tools.BackgroundTaskCenter.completeTask(task.id, r.exitCode == 0, "退出码=${r.exitCode}，耗时 ${r.durationMs}ms")
                tvConsole.append("\n[完成] 退出码=${r.exitCode}，耗时 ${r.durationMs} ms\n")
                consoleScroll.post { consoleScroll.fullScroll(View.FOCUS_DOWN) }
            }.onFailure { err ->
                com.shadiao.manager.tools.BackgroundTaskCenter.completeTask(task.id, false, err.message ?: "脚本执行失败", null, err.stackTraceToString())
                tvConsole.append("\n[执行失败] ${err.message}\n")
            }
        }
    }

    private fun showCreateScriptDialog() {
        val nameInput = EditText(this).apply {
            hint = "脚本文件名（如 my_tool.sh）"
        }
        AlertDialog.Builder(this)
            .setTitle("新建 Shell 脚本")
            .setView(nameInput)
            .setPositiveButton("创建并编辑") { _, _ ->
                val raw = nameInput.text?.toString()?.trim().orEmpty()
                if (raw.isEmpty()) return@setPositiveButton
                val fn = if (raw.endsWith(".sh", true)) raw else "$raw.sh"
                val f = File(scriptsDir, fn)
                if (!f.exists()) {
                    f.writeText("#!/system/bin/sh\n# @name: ${f.nameWithoutExtension}\n# @desc: 自定义脚本\necho \"Hello from ${f.name}\"\n", Charsets.UTF_8)
                }
                refreshScriptsList()
                startActivity(
                    Intent(this, CodeEditorActivity::class.java).apply {
                        putExtra(CodeEditorActivity.EXTRA_TITLE, f.name)
                        putExtra(CodeEditorActivity.EXTRA_CONTENT, runCatching { f.readText() }.getOrDefault(""))
                        putExtra(CodeEditorActivity.EXTRA_SAVE_PATH, f.absolutePath)
                    }
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
