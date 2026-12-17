package com.shadiao.manager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.editor.LineNumberCodeEditText
import com.shadiao.manager.editor.SyntaxHighlighter
import com.shadiao.manager.editor.SyntaxLanguage
import com.shadiao.manager.editor.TextMatch
import com.shadiao.manager.editor.TextSearchReplacer
import com.shadiao.manager.editor.TextUndoRedoManager
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkInstaller
import com.shadiao.manager.repacker.ApkRepacker
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.shadiao.manager.settings.AppSettings
import com.shadiao.manager.settings.SettingsActivity
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class CodeEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_CONTENT = "extra_content"
        const val EXTRA_SAVE_PATH = "extra_save_path"
        const val EXTRA_LANGUAGE = "extra_language"
        const val EXTRA_APK_PATH = "extra_apk_path"
        const val EXTRA_ENTRY_PATH = "extra_entry_path"
        const val EXTRA_DEX_NAME = "extra_dex_name"
        const val EXTRA_CLASS_DESCRIPTOR = "extra_class_descriptor"
        const val EXTRA_IS_SMALI = "extra_is_smali"
    }
    private var smoothModeEnabled = false
    private val cursorNavHistory = mutableListOf<Int>()
    private var cursorNavIndex = -1

    private lateinit var editorDrawerLayout: DrawerLayout
    private lateinit var editorDrawerFileList: LinearLayout
    private lateinit var editorTitle: TextView
    private lateinit var editorCursorInfo: TextView
    private lateinit var searchPanel: LinearLayout
    private lateinit var editorFindInput: EditText
    private lateinit var editorReplaceInput: EditText
    private lateinit var editorMatchStatus: TextView
    private lateinit var editorScrollView: ScrollView
    private lateinit var codeEditorInput: LineNumberCodeEditText
    private lateinit var btnRepack: TextView
    private lateinit var btnUndo: ImageView
    private lateinit var btnRedo: ImageView

    private val replacer = TextSearchReplacer()
    private val undoRedo = TextUndoRedoManager()
    private val repacker = ApkRepacker()
    private val handler = Handler(Looper.getMainLooper())

    private var language: SyntaxLanguage = SyntaxLanguage.PLAIN
    private var savePath: String = ""
    private var baseTitle: String = "untitled"
    private var apkPath: String = ""
    private var entryPath: String = ""
    private var dexName: String = ""
    private var classDescriptor: String = ""
    private var isMmapLargeMode: Boolean = false
    private var mmapOffset: Long = 0L
    private val mmapChunkBytes: Int = 512 * 1024

    private var isProgrammaticEdit = false
    private var wordWrapEnabled = false
    private var readOnlyEnabled = false
    private var autoSaveEnabled = false
    private var lastSavedContent: String = ""
    private val autoSaveRunnable = Runnable {
        if (autoSaveEnabled && savePath.isNotBlank() && hasUnsavedChanges()) {
            saveFileNow(silent = true)
        }
    }
    private var matches: List<TextMatch> = emptyList()
    private var currentMatchIdx = -1

    private val highlightRunnable = Runnable {
        val editable = codeEditorInput.text ?: return@Runnable
        isProgrammaticEdit = true
        SyntaxHighlighter.applyHighlight(editable as SpannableStringBuilder, language)
        isProgrammaticEdit = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_code_editor)
        window.statusBarColor = Color.parseColor("#FFFFFF")
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }

        editorDrawerLayout = findViewById(R.id.editorDrawerLayout)
        editorDrawerFileList = findViewById(R.id.editorDrawerFileList)
        editorTitle = findViewById(R.id.editorTitle)
        editorCursorInfo = findViewById(R.id.editorCursorInfo)
        searchPanel = findViewById(R.id.searchPanel)
        editorFindInput = findViewById(R.id.editorFindInput)
        editorReplaceInput = findViewById(R.id.editorReplaceInput)
        editorMatchStatus = findViewById(R.id.editorMatchStatus)
        editorScrollView = findViewById(R.id.editorScrollView)
        codeEditorInput = findViewById(R.id.codeEditorInput)
        btnRepack = findViewById(R.id.btnRepack)
        btnUndo = findViewById(R.id.btnUndo)
        btnRedo = findViewById(R.id.btnRedo)

        baseTitle = intent.getStringExtra(EXTRA_TITLE) ?: "untitled"
        savePath = intent.getStringExtra(EXTRA_SAVE_PATH).orEmpty()
        apkPath = intent.getStringExtra(EXTRA_APK_PATH).orEmpty()
        entryPath = intent.getStringExtra(EXTRA_ENTRY_PATH).orEmpty()
        dexName = intent.getStringExtra(EXTRA_DEX_NAME).orEmpty()
        classDescriptor = intent.getStringExtra(EXTRA_CLASS_DESCRIPTOR).orEmpty()

        val langName = intent.getStringExtra(EXTRA_LANGUAGE)
        language = runCatching { SyntaxLanguage.valueOf(langName.orEmpty()) }
            .getOrElse { SyntaxHighlighter.detectLanguage(baseTitle) }

        editorTitle.text = baseTitle

        val canRepackSmali = apkPath.isNotBlank() && dexName.isNotBlank() && classDescriptor.isNotBlank() && language == SyntaxLanguage.SMALI
        val canRepackXml = apkPath.isNotBlank() && entryPath.isNotBlank() && language == SyntaxLanguage.XML
        val canRepackTextEntry = apkPath.isNotBlank() && entryPath.isNotBlank() && language == SyntaxLanguage.PLAIN
        if (canRepackSmali || canRepackXml || canRepackTextEntry) {
            btnRepack.visibility = View.VISIBLE
            btnRepack.setOnClickListener { performRepackAndSign(canRepackSmali, canRepackXml) }
        }

        autoSaveEnabled = getSharedPreferences("shadiao_mt_settings", MODE_PRIVATE)
            .getBoolean("editor_auto_save", false)
        val rawExtra = intent.getStringExtra(EXTRA_CONTENT).orEmpty()
        val saveFileObj = if (savePath.isNotBlank()) File(savePath) else null
        val initialText = if (rawExtra.isEmpty() && saveFileObj != null && saveFileObj.isFile && saveFileObj.length() > 512L * 1024L) {
            isMmapLargeMode = true
            readMmapChunk(saveFileObj, 0L)
        } else {
            rawExtra
        }
        if (isMmapLargeMode && saveFileObj != null) {
            editorTitle.text = "$baseTitle [mmap 0KB/${saveFileObj.length() / 1024}KB]"
        }
        lastSavedContent = initialText
        isProgrammaticEdit = true
        codeEditorInput.setText(initialText)
        isProgrammaticEdit = false
        scheduleHighlight()
        updateUndoRedoAlpha()

        codeEditorInput.onCursorPositionChanged = { line, col ->
            editorCursorInfo.text = "$line:$col  UTF-8"
        }

        codeEditorInput.addTextChangedListener(object : TextWatcher {
            private var beforeSnapshot: String = ""
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (!isProgrammaticEdit) {
                    beforeSnapshot = s?.toString().orEmpty()
                }
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (!isProgrammaticEdit) {
                    undoRedo.recordBeforeChange(beforeSnapshot)
                    updateUndoRedoAlpha()
                    scheduleHighlight()
                    updateModifiedTitle()
                    if (autoSaveEnabled && savePath.isNotBlank()) {
                        codeEditorInput.removeCallbacks(autoSaveRunnable)
                        codeEditorInput.postDelayed(autoSaveRunnable, 1200L)
                    }
                }
            }
        })

        findViewById<ImageView>(R.id.btnEditorMenu).setOnClickListener {
            refreshEditorDrawerList()
            editorDrawerLayout.openDrawer(GravityCompat.START)
        }
        findViewById<ImageView>(R.id.btnEditorNewFile).setOnClickListener {
            editorDrawerLayout.closeDrawer(GravityCompat.START)
            resetToUntitled()
        }
        findViewById<TextView>(R.id.btnEditorMinimize).setOnClickListener {
            editorDrawerLayout.closeDrawer(GravityCompat.START)
            confirmCloseOrFinish()
        }

        btnUndo.setOnClickListener {
            val prev = undoRedo.undo(codeEditorInput.text?.toString().orEmpty()) ?: return@setOnClickListener
            applyFullText(prev)
        }
        btnRedo.setOnClickListener {
            val next = undoRedo.redo(codeEditorInput.text?.toString().orEmpty()) ?: return@setOnClickListener
            applyFullText(next)
        }
        findViewById<ImageView>(R.id.btnSave).setOnClickListener { saveFileNow() }
        findViewById<ImageView>(R.id.btnEditTools).setOnClickListener { anchor -> showEditToolsMenu(anchor) }
        findViewById<ImageView>(R.id.btnEditorMore).setOnClickListener { anchor -> showEditorMoreMenu(anchor) }

        findViewById<TextView>(R.id.btnCloseSearchPanel).setOnClickListener {
            searchPanel.visibility = View.GONE
            clearSearchHighlight()
        }
        findViewById<TextView>(R.id.btnEditorNext).setOnClickListener { findNext() }
        findViewById<TextView>(R.id.btnEditorReplace).setOnClickListener { replaceCurrent() }
        findViewById<TextView>(R.id.btnEditorReplaceAll).setOnClickListener { replaceAll() }
        editorFindInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                findNext()
                true
            } else false
        }

        setupSymbolBar()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (editorDrawerLayout.isDrawerOpen(GravityCompat.START)) {
                    editorDrawerLayout.closeDrawer(GravityCompat.START)
                    return
                }
                if (searchPanel.visibility == View.VISIBLE) {
                    searchPanel.visibility = View.GONE
                    clearSearchHighlight()
                    return
                }
                confirmCloseOrFinish()
            }
        })
    }

    private fun setupSymbolBar() {
        val bar = findViewById<LinearLayout>(R.id.symbolShortcutBar)
        bar.removeAllViews()
        val d = resources.displayMetrics.density
        val xmlSnippets = if (language == SyntaxLanguage.XML) {
            listOf(
                "android:" to "android:",
                "width=match" to "android:layout_width=\"match_parent\"",
                "height=wrap" to "android:layout_height=\"wrap_content\"",
                "id=@+id" to "android:id=\"@+id/\"",
                "text=" to "android:text=\"\"",
                "gone" to "android:visibility=\"gone\"",
                "exported" to "android:exported=\"true\""
            )
        } else emptyList()
        val symbols = xmlSnippets + AppSettings(this).getEditorShortcuts()
        symbols.forEach { (label, insertText) ->
            val tv = TextView(this).apply {
                text = label
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#424242"))
                minWidth = (38 * d).toInt()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ta.getDrawable(0)
                ta.recycle()
                setOnClickListener {
                    if (readOnlyEnabled) return@setOnClickListener
                    val start = codeEditorInput.selectionStart.coerceAtLeast(0)
                    val end = codeEditorInput.selectionEnd.coerceAtLeast(0)
                    val s = minOf(start, end)
                    val e = maxOf(start, end)
                    codeEditorInput.text?.replace(s, e, insertText)
                }
            }
            bar.addView(tv)
        }
    }

    private fun refreshEditorDrawerList() {
        val d = resources.displayMetrics.density
        editorDrawerFileList.removeAllViews()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#E3F2FD"))
            setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
        }
        row.addView(ImageView(this).apply {
            val sz = (20 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            setImageResource(R.drawable.ic_ed_edit)
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (12 * d).toInt()
            }
        }
        col.addView(TextView(this).apply {
            text = baseTitle
            textSize = 14.5f
            setTextColor(Color.parseColor("#1976D2"))
        })
        col.addView(TextView(this).apply {
            text = savePath.ifEmpty { baseTitle }
            textSize = 11f
            setTextColor(Color.parseColor("#757575"))
            maxLines = 1
        })
        row.addView(col)
        editorDrawerFileList.addView(row)
    }

    private fun resetToUntitled() {
        baseTitle = "untitled"
        savePath = ""
        apkPath = ""
        entryPath = ""
        dexName = ""
        classDescriptor = ""
        language = SyntaxLanguage.PLAIN
        btnRepack.visibility = View.GONE
        editorTitle.text = baseTitle
        undoRedo.recordBeforeChange(codeEditorInput.text?.toString().orEmpty())
        applyFullText("")
    }

    private fun applyFullText(newText: String) {
        isProgrammaticEdit = true
        codeEditorInput.setText(newText)
        codeEditorInput.setSelection(newText.length.coerceAtMost(codeEditorInput.text?.length ?: 0))
        isProgrammaticEdit = false
        updateUndoRedoAlpha()
        scheduleHighlight()
    }

    private fun updateUndoRedoAlpha() {
        btnUndo.alpha = if (undoRedo.canUndo()) 1.0f else 0.35f
        btnRedo.alpha = if (undoRedo.canRedo()) 1.0f else 0.35f
    }

    private fun showEditToolsMenu(anchor: View) {
        val d = resources.displayMetrics.density
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            elevation = 12 * d
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
        }
        val popup = PopupWindow(card, (196 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 12 * d
        }

        fun addItem(iconRes: Int, label: String, onClick: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((16 * d).toInt(), (11 * d).toInt(), (16 * d).toInt(), (11 * d).toInt())
                val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ta.getDrawable(0)
                ta.recycle()
                setOnClickListener {
                    popup.dismiss()
                    onClick()
                }
            }
            row.addView(ImageView(this).apply {
                val sz = (20 * d).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz)
                setImageResource(iconRes)
            })
            row.addView(TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(Color.parseColor("#212121"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (14 * d).toInt()
                }
            })
            card.addView(row)
        }

        addItem(R.drawable.ic_action_copy, "复制行") { copyCurrentLine(cut = false) }
        addItem(R.drawable.ic_ed_cut, "剪切行") { copyCurrentLine(cut = true) }
        addItem(R.drawable.ic_drawer_trash, "删除行") { deleteCurrentLine() }
        addItem(R.drawable.ic_ed_close, "清空行") { clearCurrentLine() }
        addItem(R.drawable.ic_action_copy, "重复行") { duplicateCurrentLine() }
        addItem(R.drawable.ic_action_rename, "转为大写") { transformCurrentLine { it.uppercase() } }
        addItem(R.drawable.ic_action_rename, "转为小写") { transformCurrentLine { it.lowercase() } }
        addItem(R.drawable.ic_ed_indent, "增加缩进") { indentCurrentLine(add = true) }
        addItem(R.drawable.ic_ed_dedent, "减小缩进") { indentCurrentLine(add = false) }

        popup.showAsDropDown(anchor, -(140 * d).toInt(), -(40 * d).toInt())
    }

    private fun showEditorMoreMenu(anchor: View) {
        val d = resources.displayMetrics.density
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            elevation = 12 * d
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
        }
        val popup = PopupWindow(card, (206 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 12 * d
        }

        fun addMenuRow(iconRes: Int, label: String, trailingText: String? = null, checked: Boolean? = null, onClick: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((16 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
                val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ta.getDrawable(0)
                ta.recycle()
                setOnClickListener {
                    popup.dismiss()
                    onClick()
                }
            }
            row.addView(ImageView(this).apply {
                val sz = (20 * d).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz)
                setImageResource(iconRes)
            })
            row.addView(TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(Color.parseColor("#212121"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (14 * d).toInt()
                }
            })
            if (trailingText != null) {
                row.addView(TextView(this).apply {
                    text = trailingText
                    textSize = 14f
                    setTextColor(Color.parseColor("#757575"))
                })
            }
            if (checked != null) {
                row.addView(CheckBox(this).apply {
                    isChecked = checked
                    isClickable = false
                    isFocusable = false
                })
            }
            card.addView(row)
        }

        addMenuRow(R.drawable.ic_mt_file, "文件", trailingText = "▸") { showFileSubMenu() }
        if (language == SyntaxLanguage.XML) {
            addMenuRow(R.drawable.ic_mt_xml, "属性快速查询/编辑") { showXmlAttributeQuickEditDialog() }
        }
        addMenuRow(R.drawable.ic_drawer_search, "搜索") {
            searchPanel.visibility = if (searchPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (searchPanel.visibility == View.VISIBLE) editorFindInput.requestFocus()
        }
        addMenuRow(R.drawable.ic_ed_syntax, "语法 (${language.name})") { showSyntaxPicker() }
        if (language == SyntaxLanguage.SMALI || intent.getBooleanExtra(EXTRA_IS_SMALI, false) || baseTitle.endsWith(".smali", true)) {
            addMenuRow(R.drawable.ic_mt_dex, "寄存器数量") {
                val content = codeEditorInput.text?.toString().orEmpty()
                val regs = Regex("\\.(?:registers|locals)\\s+(\\d+)").findAll(content).map { it.value }.toList()
                val msg = if (regs.isEmpty()) "当前文本未检测到 .registers / .locals 声明" else "检测到寄存器声明：\n" + regs.take(12).joinToString("\n")
                AlertDialog.Builder(this).setTitle("寄存器数量").setMessage(msg).setPositiveButton("确定", null).show()
            }
            addMenuRow(R.drawable.ic_nav_back, "上一个位置") {
                if (cursorNavIndex > 0) {
                    cursorNavIndex--
                    val pos = cursorNavHistory[cursorNavIndex].coerceIn(0, codeEditorInput.text?.length ?: 0)
                    codeEditorInput.setSelection(pos)
                } else {
                    Toast.makeText(this, "已在最前位置", Toast.LENGTH_SHORT).show()
                }
            }
            addMenuRow(R.drawable.ic_nav_back, "下一个位置") {
                if (cursorNavIndex + 1 < cursorNavHistory.size) {
                    cursorNavIndex++
                    val pos = cursorNavHistory[cursorNavIndex].coerceIn(0, codeEditorInput.text?.length ?: 0)
                    codeEditorInput.setSelection(pos)
                } else {
                    Toast.makeText(this, "已在最后位置", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (savePath.endsWith(".md", true) || baseTitle.endsWith(".md", true)) {
            if (isMmapLargeMode && savePath.isNotBlank()) {
                addMenuRow(R.drawable.ic_mt_folder, "大文件上一块 (mmap -512KB)") {
                    val f = File(savePath)
                    mmapOffset = (mmapOffset - mmapChunkBytes).coerceAtLeast(0L)
                    applyFullText(readMmapChunk(f, mmapOffset))
                    editorTitle.text = "$baseTitle [mmap ${mmapOffset / 1024}KB/${f.length() / 1024}KB]"
                }
                addMenuRow(R.drawable.ic_mt_folder, "大文件下一块 (mmap +512KB)") {
                    val f = File(savePath)
                    if (mmapOffset + mmapChunkBytes < f.length()) {
                        mmapOffset += mmapChunkBytes
                        applyFullText(readMmapChunk(f, mmapOffset))
                        editorTitle.text = "$baseTitle [mmap ${mmapOffset / 1024}KB/${f.length() / 1024}KB]"
                    } else {
                        Toast.makeText(this, "已到文件末尾", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            addMenuRow(R.drawable.ic_mt_xml, "预览 Markdown") {
                if (savePath.isNotBlank()) saveFileNow(silent = true)
                val target = if (savePath.isNotBlank()) savePath else return@addMenuRow
                startActivity(Intent(this, DocumentViewerActivity::class.java).apply {
                    putExtra(DocumentViewerActivity.EXTRA_FILE_PATH, target)
                    putExtra(DocumentViewerActivity.EXTRA_DOC_MODE, DocumentViewerActivity.MODE_MARKDOWN)
                })
                finish()
            }
        }
        addMenuRow(R.drawable.ic_mt_code, "美化代码 (JS/CSS/HTML/JSON)") {
            val formatted = com.shadiao.manager.tools.CodeBeautifier.beautify(
                codeEditorInput.text?.toString().orEmpty(),
                baseTitle
            )
            codeEditorInput.setText(formatted)
            Toast.makeText(this, "已完成代码美化排版", Toast.LENGTH_SHORT).show()
        }
        addMenuRow(R.drawable.ic_mt_code, "Base64 / 编码转换") {
            val opts = arrayOf("Base64 编码", "Base64 解码", "Unicode (\\u) 编码", "Unicode (\\u) 解码", "URL 编码", "URL 解码")
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("编码转换扩展 (#A7)")
                .setItems(opts) { _, which ->
                    val s = codeEditorInput.selectionStart.coerceAtLeast(0)
                    val e = codeEditorInput.selectionEnd.coerceAtLeast(0)
                    val hasSel = s != e
                    val raw = if (hasSel) codeEditorInput.text?.substring(minOf(s, e), maxOf(s, e)).orEmpty()
                              else codeEditorInput.text?.toString().orEmpty()
                    val out = runCatching {
                        when (which) {
                            0 -> android.util.Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
                            1 -> String(android.util.Base64.decode(raw.trim(), android.util.Base64.DEFAULT), Charsets.UTF_8)
                            2 -> raw.map { if (it.code > 127) String.format("\\u%04x", it.code) else it.toString() }.joinToString("")
                            3 -> Regex("\\\\u([0-9a-fA-F]{4})").replace(raw) { it.groupValues[1].toInt(16).toChar().toString() }
                            4 -> java.net.URLEncoder.encode(raw, "UTF-8")
                            else -> java.net.URLDecoder.decode(raw, "UTF-8")
                        }
                    }.getOrElse { "转换失败：${it.message}" }
                    if (hasSel) codeEditorInput.text?.replace(minOf(s, e), maxOf(s, e), out)
                    else codeEditorInput.setText(out)
                }
                .show()
        }
        addMenuRow(R.drawable.ic_mt_dex, "在脚本运行器中运行") {
            if (savePath.isNotBlank()) saveFileNow(silent = true)
            startActivity(Intent(this, ScriptRunnerActivity::class.java).apply {
                if (savePath.isNotBlank()) {
                    putExtra(ScriptRunnerActivity.EXTRA_SCRIPT_PATH, savePath)
                    putExtra(ScriptRunnerActivity.EXTRA_WORKING_DIR, File(savePath).parentFile?.absolutePath ?: filesDir.absolutePath)
                }
            })
        }
        addMenuRow(R.drawable.ic_ed_goto, "转到指定行") {
            val cur = codeEditorInput.selectionStart.coerceAtLeast(0)
            if (cursorNavHistory.lastOrNull() != cur) {
                cursorNavHistory.add(cur)
                cursorNavIndex = cursorNavHistory.lastIndex
            }
            showGoToLineDialog()
        }
        addMenuRow(R.drawable.ic_ed_wrap, "自动换行", checked = wordWrapEnabled) {
            wordWrapEnabled = !wordWrapEnabled
            codeEditorInput.setWordWrap(wordWrapEnabled)
        }
        addMenuRow(R.drawable.ic_ed_save, "自动保存", checked = autoSaveEnabled) {
            autoSaveEnabled = !autoSaveEnabled
            getSharedPreferences("shadiao_mt_settings", MODE_PRIVATE)
                .edit()
                .putBoolean("editor_auto_save", autoSaveEnabled)
                .apply()
            if (autoSaveEnabled && savePath.isNotBlank() && hasUnsavedChanges()) {
                saveFileNow(silent = true)
            }
            Toast.makeText(this, if (autoSaveEnabled) "已开启自动保存" else "已关闭自动保存（退出将提示保存）", Toast.LENGTH_SHORT).show()
        }
        addMenuRow(R.drawable.ic_ed_syntax, "流畅模式", checked = smoothModeEnabled) {
            smoothModeEnabled = !smoothModeEnabled
            Toast.makeText(this, if (smoothModeEnabled) "已开启流畅模式（大文件更顺滑）" else "已关闭流畅模式", Toast.LENGTH_SHORT).show()
        }
        addMenuRow(R.drawable.ic_ed_readonly, "只读模式", checked = readOnlyEnabled) {
            readOnlyEnabled = !readOnlyEnabled
            codeEditorInput.isFocusable = !readOnlyEnabled
            codeEditorInput.isFocusableInTouchMode = !readOnlyEnabled
            Toast.makeText(this, if (readOnlyEnabled) "已开启只读模式" else "已关闭只读模式", Toast.LENGTH_SHORT).show()
        }
        addMenuRow(R.drawable.ic_drawer_settings, "设置") {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        addMenuRow(R.drawable.ic_ed_close, "关闭文件") { confirmCloseOrFinish() }

        popup.showAsDropDown(anchor, -(150 * d).toInt(), -(40 * d).toInt())
    }

    private fun showFileSubMenu() {
        val options = arrayOf("另存为", "重新加载文件", "统计")
        AlertDialog.Builder(this)
            .setTitle("文件")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showSaveAsDialog()
                    1 -> reloadFromDisk()
                    2 -> showStatsDialog()
                }
            }
            .show()
    }

    private fun showSaveAsDialog() {
        val defaultDir = if (savePath.isNotEmpty()) File(savePath).parentFile else {
            Environment.getExternalStorageDirectory() ?: filesDir
        }
        val defaultFile = File(defaultDir, if (baseTitle == "untitled") "untitled.txt" else baseTitle)
        val input = EditText(this).apply {
            setText(defaultFile.absolutePath)
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle("另存为")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val p = input.text?.toString().orEmpty().trim()
                if (p.isEmpty()) return@setPositiveButton
                savePath = p
                baseTitle = File(p).name
                editorTitle.text = baseTitle
                saveFileNow()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun reloadFromDisk() {
        if (savePath.isBlank()) {
            Toast.makeText(this, "当前为未保存的新建文件", Toast.LENGTH_SHORT).show()
            return
        }
        val f = File(savePath)
        if (!f.exists()) {
            Toast.makeText(this, "文件不存在", Toast.LENGTH_SHORT).show()
            return
        }
        val txt = runCatching { f.readText() }.getOrElse {
            Toast.makeText(this, "读取失败：${it.message}", Toast.LENGTH_SHORT).show()
            return
        }
        undoRedo.recordBeforeChange(codeEditorInput.text?.toString().orEmpty())
        applyFullText(txt)
        Toast.makeText(this, "已重新加载", Toast.LENGTH_SHORT).show()
    }

    private fun showStatsDialog() {
        val txt = codeEditorInput.text?.toString().orEmpty()
        val lines = if (txt.isEmpty()) 0 else txt.count { it == '\n' } + 1
        val chars = txt.length
        val bytes = txt.toByteArray(Charsets.UTF_8).size
        AlertDialog.Builder(this)
            .setTitle("统计")
            .setMessage("文件名：$baseTitle\n总行数：$lines\n总字符：$chars\nUTF-8 字节：$bytes B")
            .setPositiveButton("确定", null)
            .show()
    }

    private fun showSyntaxPicker() {
        val langs = SyntaxLanguage.values()
        val labels = langs.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择语法高亮")
            .setItems(labels) { _, which ->
                language = langs[which]
                scheduleHighlight()
            }
            .show()
    }

    private fun showGoToLineDialog() {
        val input = EditText(this).apply {
            hint = "输入行号 (1..${codeEditorInput.lineCount.coerceAtLeast(1)})"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle("转到指定行")
            .setView(input)
            .setPositiveButton("跳转") { _, _ ->
                val targetLine = input.text?.toString()?.toIntOrNull() ?: return@setPositiveButton
                val txt = codeEditorInput.text?.toString().orEmpty()
                var line = 1
                var offset = 0
                for (i in txt.indices) {
                    if (line >= targetLine) {
                        offset = i
                        break
                    }
                    if (txt[i] == '\n') {
                        line++
                        offset = i + 1
                    }
                }
                codeEditorInput.setSelection(offset.coerceIn(0, txt.length))
                codeEditorInput.requestFocus()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun currentLineBounds(): Pair<Int, Int> {
        val txt = codeEditorInput.text?.toString().orEmpty()
        val pos = codeEditorInput.selectionStart.coerceIn(0, txt.length)
        var start = txt.lastIndexOf('\n', (pos - 1).coerceAtLeast(0))
        start = if (pos == 0 || start < 0) 0 else start + 1
        val endIdx = txt.indexOf('\n', pos)
        val end = if (endIdx < 0) txt.length else endIdx
        return start to end
    }

    private fun copyCurrentLine(cut: Boolean) {
        val txt = codeEditorInput.text?.toString().orEmpty()
        val (s, e) = currentLineBounds()
        val lineText = txt.substring(s, e)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("line", lineText))
        if (cut && !readOnlyEnabled) {
            deleteCurrentLine()
        } else {
            Toast.makeText(this, "已复制当前行", Toast.LENGTH_SHORT).show()
        }
    }

    private fun deleteCurrentLine() {
        if (readOnlyEnabled) return
        val editable = codeEditorInput.text ?: return
        val (s, e) = currentLineBounds()
        val delStart = if (s > 0 && e == editable.length) s - 1 else s
        val delEnd = if (e < editable.length) e + 1 else e
        editable.delete(delStart.coerceAtLeast(0), delEnd.coerceAtMost(editable.length))
    }

    private fun clearCurrentLine() {
        if (readOnlyEnabled) return
        val editable = codeEditorInput.text ?: return
        val (s, e) = currentLineBounds()
        editable.replace(s, e, "")
    }

    private fun duplicateCurrentLine() {
        if (readOnlyEnabled) return
        val editable = codeEditorInput.text ?: return
        val (s, e) = currentLineBounds()
        val lineText = editable.subSequence(s, e).toString()
        editable.insert(e, "\n$lineText")
    }

    private fun transformCurrentLine(transform: (String) -> String) {
        if (readOnlyEnabled) return
        val editable = codeEditorInput.text ?: return
        val (s, e) = currentLineBounds()
        val lineText = editable.subSequence(s, e).toString()
        editable.replace(s, e, transform(lineText))
    }

    private fun indentCurrentLine(add: Boolean) {
        if (readOnlyEnabled) return
        val editable = codeEditorInput.text ?: return
        val (s, e) = currentLineBounds()
        val lineText = editable.subSequence(s, e).toString()
        val updated = if (add) {
            "    $lineText"
        } else {
            when {
                lineText.startsWith("    ") -> lineText.removePrefix("    ")
                lineText.startsWith("\t") -> lineText.removePrefix("\t")
                else -> lineText.trimStart()
            }
        }
        editable.replace(s, e, updated)
    }

    private fun scheduleHighlight() {
        handler.removeCallbacks(highlightRunnable)
        handler.postDelayed(highlightRunnable, 120)
    }

    private fun hasUnsavedChanges(): Boolean {
        return codeEditorInput.text?.toString().orEmpty() != lastSavedContent
    }

    private fun updateModifiedTitle() {
        editorTitle.text = if (hasUnsavedChanges()) "*$baseTitle" else baseTitle
    }

    private fun confirmCloseOrFinish() {
        if (!hasUnsavedChanges()) {
            finish()
            return
        }
        if (autoSaveEnabled && savePath.isNotBlank()) {
            saveFileNow(silent = true)
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("保存更改")
            .setMessage("文件「$baseTitle」已修改，是否在退出前保存？")
            .setPositiveButton("保存") { _, _ ->
                if (savePath.isBlank()) {
                    showSaveAsDialog()
                } else {
                    if (saveFileNow()) finish()
                }
            }
            .setNegativeButton("不保存") { _, _ -> finish() }
            .setNeutralButton("取消", null)
            .show()
    }

    private fun saveFileNow(silent: Boolean = false): Boolean {
        if (savePath.isBlank()) {
            if (!silent) showSaveAsDialog()
            return false
        }
        val target = File(savePath)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        val content = codeEditorInput.text?.toString().orEmpty()
        return runCatching {
            target.parentFile?.mkdirs()
            tmp.writeText(content)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }.onSuccess {
            lastSavedContent = content
            updateModifiedTitle()
            if (!silent) {
                Toast.makeText(this, "已保存：${target.name}", Toast.LENGTH_SHORT).show()
            }
        }.onFailure { err ->
            Toast.makeText(this, "保存失败：${err.message}", Toast.LENGTH_LONG).show()
        }.isSuccess
    }

    private fun showXmlAttributeQuickEditDialog() {
        val text = codeEditorInput.text?.toString().orEmpty()
        val regex = Regex("""([a-zA-Z0-9_.:-]+)="([^"]*)"""")
        val found = regex.findAll(text).toList()
        if (found.isEmpty()) {
            Toast.makeText(this, "当前 XML 中未识别到属性", Toast.LENGTH_SHORT).show()
            return
        }
        val d = resources.displayMetrics.density
        val filterEt = EditText(this).apply {
            hint = "搜索属性名或属性值..."
            isSingleLine = true
        }
        val listView = android.widget.ListView(this)
        val displayed = found.toMutableList()
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = displayed.size
            override fun getItem(p: Int) = displayed[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                val m = displayed[p]
                val tv = (cv as? TextView) ?: TextView(this@CodeEditorActivity).apply {
                    textSize = 13f
                    setTextColor(Color.parseColor("#212121"))
                    setPadding((14 * d).toInt(), (9 * d).toInt(), (14 * d).toInt(), (9 * d).toInt())
                }
                tv.text = "${m.groupValues[1]} = \"${m.groupValues[2]}\""
                return tv
            }
        }
        listView.adapter = adapter
        filterEt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty().trim().lowercase()
                displayed.clear()
                if (q.isEmpty()) displayed.addAll(found)
                else displayed.addAll(found.filter { it.value.lowercase().contains(q) })
                adapter.notifyDataSetChanged()
            }
        })
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), 0)
            addView(filterEt)
            addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (320 * d).toInt()))
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("AXML 属性快速查询 (${found.size})")
            .setView(box)
            .setNegativeButton("关闭", null)
            .create()
        listView.setOnItemClickListener { _, _, pos, _ ->
            val m = displayed[pos]
            dlg.dismiss()
            val attrName = m.groupValues[1]
            val oldVal = m.groupValues[2]
            val valEt = EditText(this).apply {
                setText(oldVal)
                setSelection(oldVal.length)
            }
            AlertDialog.Builder(this)
                .setTitle("编辑属性：$attrName")
                .setView(valEt)
                .setPositiveButton("替换并跳转") { _, _ ->
                    val newVal = valEt.text?.toString().orEmpty()
                    val cur = codeEditorInput.text?.toString().orEmpty()
                    val replacement = "$attrName=\"$newVal\""
                    val updated = cur.replaceRange(m.range, replacement)
                    undoRedo.recordBeforeChange(cur)
                    applyFullText(updated)
                    codeEditorInput.setSelection(m.range.first.coerceIn(0, updated.length))
                }
                .setNegativeButton("仅跳转") { _, _ ->
                    codeEditorInput.setSelection(m.range.first.coerceIn(0, text.length))
                    codeEditorInput.requestFocus()
                }
                .show()
        }
        dlg.show()
    }

    private fun performRepackAndSign(isSmali: Boolean, isXml: Boolean = false) {
        val apkFile = File(apkPath)
        if (!apkFile.exists()) {
            Toast.makeText(this, "原始 APK 不存在：$apkPath", Toast.LENGTH_LONG).show()
            return
        }
        saveFileNow()
        val content = codeEditorInput.text?.toString().orEmpty()
        val progress = com.shadiao.manager.ui.MtDialogs.showProgressDialog(this, "回编并签名：${apkFile.name}", "正在备份原包并回编签名...")

        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    ApkBackupManager(filesDir).backupBeforeModify(apkFile)

                    val workDir = File(cacheDir, "repack_work").apply { mkdirs() }
                    val outDir = File(filesDir, "repacked").apply { mkdirs() }
                    val outApk = File(outDir, "${apkFile.nameWithoutExtension}_repacked.apk")

                    repacker.openBundledKeystore(this@CodeEditorActivity).use { ks ->
                        if (isSmali) {
                            val patchedDex = repacker.recompileSingleSmaliClass(
                                apkFile = apkFile,
                                dexEntryName = dexName,
                                classDescriptor = classDescriptor,
                                editedSmaliText = content,
                                workDir = workDir
                            )
                            try {
                                repacker.repackAndSign(
                                    sourceApk = apkFile,
                                    outputApk = outApk,
                                    replacements = mapOf(dexName to patchedDex),
                                    keystoreStream = ks
                                )
                            } finally {
                                patchedDex.delete()
                            }
                        } else if (isXml) {
                            val module = ApkModule.loadApkFile(apkFile)
                            val xmlOutFile = File(workDir, "axml_${System.currentTimeMillis()}.xml")
                            try {
                                val parserFactory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
                                val parser = parserFactory.newPullParser()
                                parser.setInput(StringReader(content))
                                val doc = ResXmlDocument()
                                doc.parse(parser)
                                doc.refreshFull()
                                xmlOutFile.writeBytes(doc.bytes)
                                repacker.repackAndSign(
                                    sourceApk = apkFile,
                                    outputApk = outApk,
                                    replacements = mapOf(entryPath to xmlOutFile),
                                    keystoreStream = ks
                                )
                            } finally {
                                module.close()
                                xmlOutFile.delete()
                            }
                        } else {
                            val rawFile = File(workDir, "raw_${System.currentTimeMillis()}.tmp").apply {
                                writeText(content, Charsets.UTF_8)
                            }
                            try {
                                repacker.repackAndSign(
                                    sourceApk = apkFile,
                                    outputApk = outApk,
                                    replacements = mapOf(entryPath to rawFile),
                                    keystoreStream = ks
                                )
                            } finally {
                                rawFile.delete()
                            }
                        }
                    }
                }
            }

            res.onSuccess { signRes ->
                progress.finish(true, "回编并签名成功", signRes.outputApk)
                AlertDialog.Builder(this@CodeEditorActivity)
                    .setTitle("回编与签名成功")
                    .setMessage(
                        "输出文件：${signRes.outputApk.absolutePath}\n" +
                            "已校验签名：${signRes.verifiedSchemes.joinToString(", ")}\n\n" +
                            "⚠️ ${signRes.note}"
                    )
                    .setPositiveButton("立即安装") { _, _ ->
                        if (ApkInstaller.canInstallPackages(this@CodeEditorActivity)) {
                            ApkInstaller.installApk(this@CodeEditorActivity, signRes.outputApk)
                        } else {
                            ApkInstaller.openUnknownSourcesSettings(this@CodeEditorActivity)
                        }
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }.onFailure { err ->
                progress.finish(false, err.message ?: "回编失败", null, err.stackTraceToString())
                AlertDialog.Builder(this@CodeEditorActivity)
                    .setTitle("回编失败")
                    .setMessage(err.message ?: "未知错误")
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
    }

    private fun refreshMatches(): Boolean {
        val query = editorFindInput.text?.toString().orEmpty()
        val text = codeEditorInput.text?.toString().orEmpty()
        val result = replacer.findAll(text, query, ignoreCase = true, useRegex = false)
        return result.fold(
            onSuccess = { found ->
                matches = found
                if (found.isEmpty()) {
                    currentMatchIdx = -1
                    editorMatchStatus.text = "0/0"
                    clearSearchHighlight()
                    false
                } else {
                    if (currentMatchIdx !in found.indices) currentMatchIdx = 0
                    highlightCurrentMatch()
                    true
                }
            },
            onFailure = {
                matches = emptyList()
                currentMatchIdx = -1
                editorMatchStatus.text = "格式错误"
                false
            }
        )
    }

    private fun findNext() {
        val query = editorFindInput.text?.toString().orEmpty()
        if (query.isEmpty()) return
        if (matches.isEmpty()) {
            if (!refreshMatches()) return
        } else {
            currentMatchIdx = (currentMatchIdx + 1) % matches.size
            highlightCurrentMatch()
        }
    }

    private fun replaceCurrent() {
        if (readOnlyEnabled) return
        if (matches.isEmpty() && !refreshMatches()) return
        val match = matches.getOrNull(currentMatchIdx) ?: return
        val replacement = editorReplaceInput.text?.toString().orEmpty()
        val updated = replacer.replaceOne(codeEditorInput.text?.toString().orEmpty(), match, replacement)
        undoRedo.recordBeforeChange(codeEditorInput.text?.toString().orEmpty())
        applyFullText(updated)
        matches = emptyList()
        refreshMatches()
    }

    private fun replaceAll() {
        if (readOnlyEnabled) return
        val query = editorFindInput.text?.toString().orEmpty()
        if (query.isEmpty()) return
        val replacement = editorReplaceInput.text?.toString().orEmpty()
        val old = codeEditorInput.text?.toString().orEmpty()
        val res = replacer.replaceAll(old, query, replacement, ignoreCase = true, useRegex = false)
        res.onSuccess { r ->
            undoRedo.recordBeforeChange(old)
            applyFullText(r.updatedText)
            matches = emptyList()
            currentMatchIdx = -1
            editorMatchStatus.text = "已替换 ${r.replacedCount} 处"
        }
    }

    private fun clearSearchHighlight() {
        val editable = codeEditorInput.text ?: return
        editable.getSpans(0, editable.length, BackgroundColorSpan::class.java)
            .forEach { editable.removeSpan(it) }
    }

    private fun highlightCurrentMatch() {
        val editable = codeEditorInput.text ?: return
        clearSearchHighlight()
        val m = matches.getOrNull(currentMatchIdx) ?: return
        if (m.end <= editable.length) {
            editable.setSpan(
                BackgroundColorSpan(0xFFFFD54F.toInt()),
                m.start,
                m.end,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            codeEditorInput.setSelection(m.start, m.end)
            codeEditorInput.requestFocus()
        }
        editorMatchStatus.text = "${currentMatchIdx + 1}/${matches.size}"
    }

    private fun readMmapChunk(file: File, offset: Long): String {
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val safeOff = offset.coerceIn(0L, len)
                val count = (len - safeOff).coerceAtMost(mmapChunkBytes.toLong()).toInt()
                if (count <= 0) return ""
                val buf = raf.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, safeOff, count.toLong())
                val bytes = ByteArray(count)
                buf.get(bytes)
                String(bytes, Charsets.UTF_8)
            }
        }.getOrElse { "mmap 读取失败: ${it.message}" }
    }

}
