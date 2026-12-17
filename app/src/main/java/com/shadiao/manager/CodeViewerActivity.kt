package com.shadiao.manager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableStringBuilder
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.browser.ApkFileBrowser
import com.shadiao.manager.browser.FavoriteItem
import com.shadiao.manager.browser.HistoryFavoritesManager
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.JavaDecompilerEngine
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.editor.LineNumberCodeEditText
import com.shadiao.manager.editor.SmaliNavigator
import com.shadiao.manager.editor.SyntaxHighlighter
import com.shadiao.manager.editor.SyntaxLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class CodeViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_APK_PATH = "extra_apk_path"
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_ENTRY_PATH = "extra_entry_path"
        const val EXTRA_DEX_NAME = "extra_dex_name"
        const val EXTRA_CLASS_DESCRIPTOR = "extra_class_descriptor"
        const val EXTRA_CLASS_FULL_NAME = "extra_class_full_name"

        const val MODE_XML = "xml"
        const val MODE_STRINGS = "strings"
        const val MODE_TEXT = "text"
        const val MODE_CLASS = "class"
        const val MODE_JAR_CLASS = "jar_class"
        const val MODE_CLASS_FILE = "class_file"
    }

    private lateinit var viewerTitle: TextView
    private lateinit var viewerCursorInfo: TextView
    private lateinit var btnFavorite: ImageView
    private lateinit var btnEdit: ImageView
    private lateinit var btnToggleMode: TextView
    private lateinit var viewerSearchPanel: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private lateinit var codeScrollView: ScrollView
    private lateinit var codeContent: LineNumberCodeEditText

    private val xmlDecoder = XmlResourceDecoder()
    private val fileBrowser = ApkFileBrowser()
    private val decompilerEngine = DecompilerEngine()

    private var currentText: String = ""
    private var matchIndices: List<Int> = emptyList()
    private var currentMatchIdx: Int = -1
    private var showingJava: Boolean = false
    private var selectedEngine: JavaDecompilerEngine = JavaDecompilerEngine.SDNATIVE
    private var wordWrapEnabled: Boolean = false
    private var currentLanguage: SyntaxLanguage = SyntaxLanguage.PLAIN
    private var ownedTempDex: File? = null
    private lateinit var effectiveApkFile: File
    private var loadJob: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_code_viewer)

        viewerTitle = findViewById(R.id.viewerTitle)
        viewerCursorInfo = findViewById(R.id.viewerCursorInfo)
        btnFavorite = findViewById(R.id.btnFavorite)
        btnEdit = findViewById(R.id.btnEdit)
        btnToggleMode = findViewById(R.id.btnToggleMode)
        viewerSearchPanel = findViewById(R.id.viewerSearchPanel)
        searchInput = findViewById(R.id.searchInput)
        searchCount = findViewById(R.id.searchCount)
        codeScrollView = findViewById(R.id.codeScrollView)
        codeContent = findViewById(R.id.codeContent)

        // 只读但可选择/移动光标以高亮行与显示行:列
        codeContent.keyListener = null
        codeContent.setTextIsSelectable(true)
        codeContent.isCursorVisible = true
        codeContent.onCursorPositionChanged = { line, col ->
            viewerCursorInfo.text = "$line:$col  UTF-8"
        }

        findViewById<ImageView>(R.id.btnBack).setOnClickListener { finish() }

        val title = intent.getStringExtra(EXTRA_TITLE) ?: "代码查看"
        val apkPath = intent.getStringExtra(EXTRA_APK_PATH).orEmpty()
        val mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_TEXT
        val entryPath = intent.getStringExtra(EXTRA_ENTRY_PATH).orEmpty()
        val dexName = intent.getStringExtra(EXTRA_DEX_NAME).orEmpty()
        val classDescriptor = intent.getStringExtra(EXTRA_CLASS_DESCRIPTOR).orEmpty()
        val classFullName = intent.getStringExtra(EXTRA_CLASS_FULL_NAME).orEmpty()
        viewerTitle.text = title

        currentLanguage = when (mode) {
            MODE_XML, MODE_STRINGS -> SyntaxLanguage.XML
            MODE_CLASS -> SyntaxLanguage.SMALI
            MODE_JAR_CLASS, MODE_CLASS_FILE -> SyntaxLanguage.JAVA
            else -> SyntaxHighlighter.detectLanguage(title)
        }

        val favManager = HistoryFavoritesManager(filesDir)
        val favId = "$apkPath|$mode|$entryPath|$dexName|$classDescriptor"
        fun refreshFavIcon() {
            btnFavorite.setImageResource(
                if (favManager.isFavorite(favId)) R.drawable.ic_star_filled else R.drawable.ic_star_outline
            )
        }
        refreshFavIcon()
        btnFavorite.setOnClickListener {
            if (favManager.isFavorite(favId)) {
                favManager.removeFavorite(favId)
                Toast.makeText(this, "已取消收藏", Toast.LENGTH_SHORT).show()
            } else {
                favManager.addFavorite(
                    FavoriteItem(
                        id = favId,
                        apkPath = apkPath,
                        title = title,
                        mode = mode,
                        entryPath = entryPath,
                        dexName = dexName,
                        classDescriptor = classDescriptor,
                        classFullName = classFullName
                    )
                )
                Toast.makeText(this, "已加入收藏夹", Toast.LENGTH_SHORT).show()
            }
            refreshFavIcon()
        }

        btnEdit.setOnClickListener {
            val lang = when (mode) {
                MODE_XML, MODE_STRINGS -> SyntaxLanguage.XML
                MODE_CLASS -> if (showingJava) SyntaxLanguage.JAVA else SyntaxLanguage.SMALI
                MODE_JAR_CLASS, MODE_CLASS_FILE -> SyntaxLanguage.JAVA
                else -> currentLanguage
            }
            val editIntent = Intent(this, CodeEditorActivity::class.java).apply {
                putExtra(CodeEditorActivity.EXTRA_TITLE, title)
                putExtra(CodeEditorActivity.EXTRA_CONTENT, currentText)
                putExtra(CodeEditorActivity.EXTRA_LANGUAGE, lang.name)
                putExtra(CodeEditorActivity.EXTRA_APK_PATH, apkPath)
                putExtra(CodeEditorActivity.EXTRA_ENTRY_PATH, entryPath)
                putExtra(CodeEditorActivity.EXTRA_DEX_NAME, dexName)
                putExtra(CodeEditorActivity.EXTRA_CLASS_DESCRIPTOR, classDescriptor)
            }
            startActivity(editIntent)
        }

        findViewById<ImageView>(R.id.btnSearchToggle).setOnClickListener {
            viewerSearchPanel.visibility =
                if (viewerSearchPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (viewerSearchPanel.visibility == View.VISIBLE) {
                searchInput.requestFocus()
            }
        }

        findViewById<ImageView>(R.id.btnViewerMore).setOnClickListener { anchor ->
            showViewerMorePopup(anchor)
        }

        findViewById<TextView>(R.id.btnSearchNext).setOnClickListener { performSearch(advance = 1) }
        findViewById<TextView>(R.id.btnSearchPrev).setOnClickListener { performSearch(advance = -1) }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch(advance = 1)
                true
            } else {
                false
            }
        }

        val rawApkFile = File(apkPath)
        val apkFile = if (mode == MODE_CLASS && rawApkFile.name.startsWith("dex_editor_") && rawApkFile.isFile) {
            val copied = File(cacheDir, "viewer_dex_${System.currentTimeMillis()}.dex")
            runCatching { rawApkFile.copyTo(copied, overwrite = true) }.getOrNull()?.also {
                ownedTempDex = it
            } ?: rawApkFile
        } else {
            rawApkFile
        }
        effectiveApkFile = apkFile
        when (mode) {
            MODE_XML -> loadContent {
                xmlDecoder.decodeXml(apkFile, entryPath)
            }
            MODE_STRINGS -> loadContent {
                xmlDecoder.decodeStringsXml(apkFile)
            }
            MODE_TEXT -> loadContent {
                fileBrowser.readEntryBytes(apkFile, entryPath).toString(Charsets.UTF_8)
            }
            MODE_CLASS -> {
                btnToggleMode.visibility = View.VISIBLE
                btnToggleMode.setOnClickListener {
                    showingJava = !showingJava
                    currentLanguage = if (showingJava) SyntaxLanguage.JAVA else SyntaxLanguage.SMALI
                    loadClassCode(apkFile)
                }
                loadClassCode(apkFile)
            }
            MODE_JAR_CLASS -> {
                selectedEngine = JavaDecompilerEngine.CFR
                btnToggleMode.visibility = View.VISIBLE
                btnToggleMode.setOnClickListener { showEnginePickerDialog(isDexClass = false) }
                loadJarOrClassFileCode(apkFile, isJar = true, entryPath = entryPath)
            }
            MODE_CLASS_FILE -> {
                selectedEngine = JavaDecompilerEngine.CFR
                btnToggleMode.visibility = View.VISIBLE
                btnToggleMode.setOnClickListener { showEnginePickerDialog(isDexClass = false) }
                loadJarOrClassFileCode(apkFile, isJar = false, entryPath = entryPath)
            }
        }
    }

    private fun loadClassCode(apkFile: File) {
        val dexName = intent.getStringExtra(EXTRA_DEX_NAME).orEmpty()
        val descriptor = intent.getStringExtra(EXTRA_CLASS_DESCRIPTOR).orEmpty()
        val fullName = intent.getStringExtra(EXTRA_CLASS_FULL_NAME).orEmpty().ifBlank { descriptor }
        btnToggleMode.text = if (showingJava) "切到 Smali (${selectedEngine.label})" else "切到 Java"

        val hint = if (showingJava) "正在使用 ${selectedEngine.label} 反编译，请稍候..." else "正在加载 Smali..."
        loadContent(hint) {
            if (showingJava) {
                "// 反编译引擎：${selectedEngine.label}（仅供参考，变量名可能已混淆）\n\n" +
                    decompilerEngine.decompileClassToJava(apkFile, dexName, fullName, cacheDir, selectedEngine)
            } else {
                decompilerEngine.decompileClassToSmali(apkFile, dexName, descriptor)
            }
        }
    }

    private fun loadJarOrClassFileCode(targetFile: File, isJar: Boolean, entryPath: String) {
        if (selectedEngine == JavaDecompilerEngine.JADX || selectedEngine == JavaDecompilerEngine.SDNATIVE) {
            selectedEngine = JavaDecompilerEngine.CFR
        }
        btnToggleMode.text = "引擎: ${selectedEngine.label}"
        loadContent("正在使用 ${selectedEngine.label} 反编译，请稍候...") {
            val code = if (isJar) {
                decompilerEngine.decompileJarClassToJava(targetFile, entryPath, cacheDir, selectedEngine)
            } else {
                decompilerEngine.decompileClassFileToJava(targetFile, cacheDir, selectedEngine)
            }
            "// 反编译引擎：${selectedEngine.label}\n\n$code"
        }
    }

    private fun showEnginePickerDialog(isDexClass: Boolean) {
        val engines = if (isDexClass) {
            listOf(
                JavaDecompilerEngine.SDNATIVE,
                JavaDecompilerEngine.JADX,
                JavaDecompilerEngine.CFR,
                JavaDecompilerEngine.VINEFLOWER,
                JavaDecompilerEngine.PROCYON
            )
        } else {
            listOf(
                JavaDecompilerEngine.CFR,
                JavaDecompilerEngine.VINEFLOWER,
                JavaDecompilerEngine.PROCYON
            )
        }
        val labels = engines.map { it.label }.toTypedArray()
        val checked = engines.indexOf(selectedEngine).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("选择 Java 反编译引擎")
            .setSingleChoiceItems(labels, checked) { dlg, which ->
                selectedEngine = engines[which]
                dlg.dismiss()
                val apkFile = if (::effectiveApkFile.isInitialized) effectiveApkFile else File(intent.getStringExtra(EXTRA_APK_PATH).orEmpty())
                val mode = intent.getStringExtra(EXTRA_MODE).orEmpty()
                when (mode) {
                    MODE_CLASS -> {
                        showingJava = true
                        currentLanguage = SyntaxLanguage.JAVA
                        loadClassCode(apkFile)
                    }
                    MODE_JAR_CLASS -> {
                        loadJarOrClassFileCode(apkFile, isJar = true, entryPath = intent.getStringExtra(EXTRA_ENTRY_PATH).orEmpty())
                    }
                    MODE_CLASS_FILE -> {
                        loadJarOrClassFileCode(apkFile, isJar = false, entryPath = intent.getStringExtra(EXTRA_ENTRY_PATH).orEmpty())
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun loadContent(loadingHint: String = "正在加载...", loader: () -> String) {
        loadJob?.cancel()
        codeContent.setText(loadingHint)
        loadJob = lifecycleScope.launch {
            val res = runCatching {
                kotlinx.coroutines.withTimeout(30_000L) {
                    withContext(Dispatchers.IO) { loader() }
                }
            }
            res.onSuccess { text ->
                currentText = text
                applyHighlightedText()
                if (!searchInput.text.isNullOrBlank()) {
                    performSearch(advance = 0)
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException && err !is kotlinx.coroutines.TimeoutCancellationException) {
                    return@onFailure
                }
                val msg = if (err is kotlinx.coroutines.TimeoutCancellationException) {
                    "反编译超时（超过 30 秒），建议点击右上角「三个点 -> 反编译引擎」切换其他引擎查看"
                } else {
                    err.message ?: "未知错误"
                }
                currentText = "加载失败：$msg"
                codeContent.setText(currentText)
            }
        }
    }

    private fun applyHighlightedText() {
        val spans = SyntaxHighlighter.tokenize(currentText, currentLanguage)
        val ssb = SpannableStringBuilder(currentText)
        for (sp in spans) {
            if (sp.start >= 0 && sp.end <= ssb.length && sp.start < sp.end) {
                ssb.setSpan(
                    android.text.style.ForegroundColorSpan(sp.color),
                    sp.start,
                    sp.end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
        codeContent.setText(ssb)
    }

    private fun performSearch(advance: Int) {
        val query = searchInput.text?.toString()?.trim().orEmpty()
        if (query.isEmpty() || currentText.isEmpty()) {
            matchIndices = emptyList()
            currentMatchIdx = -1
            searchCount.text = "0/0"
            applyHighlightedText()
            return
        }

        val matches = mutableListOf<Int>()
        val lowerText = currentText.lowercase()
        val lowerQuery = query.lowercase()
        var start = 0
        while (true) {
            val idx = lowerText.indexOf(lowerQuery, start)
            if (idx < 0) break
            matches.add(idx)
            start = idx + lowerQuery.length.coerceAtLeast(1)
        }

        matchIndices = matches
        if (matches.isEmpty()) {
            currentMatchIdx = -1
            searchCount.text = "0/0"
            applyHighlightedText()
            return
        }

        currentMatchIdx = when {
            advance > 0 -> (currentMatchIdx + 1) % matches.size
            advance < 0 -> if (currentMatchIdx <= 0) matches.size - 1 else currentMatchIdx - 1
            else -> 0
        }
        searchCount.text = "${currentMatchIdx + 1}/${matches.size}"

        val ssb = SpannableStringBuilder(currentText)
        for (sp in SyntaxHighlighter.tokenize(currentText, currentLanguage)) {
            if (sp.start >= 0 && sp.end <= ssb.length && sp.start < sp.end) {
                ssb.setSpan(
                    android.text.style.ForegroundColorSpan(sp.color),
                    sp.start,
                    sp.end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
        matches.forEachIndexed { i, pos ->
            val color = if (i == currentMatchIdx) Color.rgb(255, 165, 0) else Color.YELLOW
            ssb.setSpan(
                BackgroundColorSpan(color),
                pos,
                (pos + query.length).coerceAtMost(currentText.length),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        codeContent.setText(ssb)

        val targetOffset = matches[currentMatchIdx]
        codeContent.post {
            val layout = codeContent.layout ?: return@post
            val line = layout.getLineForOffset(targetOffset)
            val y = layout.getLineTop(line)
            codeScrollView.smoothScrollTo(0, (y - 120).coerceAtLeast(0))
        }
    }

    private fun showViewerMorePopup(anchor: View) {
        val d = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
        }
        val popup = PopupWindow(
            container,
            (210 * d).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            elevation = 8 * d
            setBackgroundDrawable(ColorDrawable(Color.WHITE))
        }

        fun addMenuRow(iconRes: Int, label: String, checked: Boolean? = null, onClick: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
                val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ta.getDrawable(0)
                ta.recycle()
                setOnClickListener {
                    popup.dismiss()
                    onClick()
                }
            }
            val iv = ImageView(this).apply {
                val sz = (20 * d).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz)
                setImageResource(iconRes)
            }
            val tv = TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(Color.parseColor("#212121"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (14 * d).toInt()
                }
            }
            row.addView(iv)
            row.addView(tv)
            if (checked != null) {
                val cb = CheckBox(this).apply {
                    isChecked = checked
                    isClickable = false
                    isFocusable = false
                }
                row.addView(cb)
            }
            container.addView(row)
        }

        val mode = intent.getStringExtra(EXTRA_MODE).orEmpty()
        if (mode == MODE_CLASS || mode == MODE_JAR_CLASS || mode == MODE_CLASS_FILE) {
            addMenuRow(R.drawable.ic_mt_dex, "反编译引擎 (${selectedEngine.label})") {
                showEnginePickerDialog(isDexClass = (mode == MODE_CLASS))
            }
        }
        if (mode == MODE_CLASS) {
            addMenuRow(R.drawable.ic_mt_dex, "方法流程图 (CFG)") { showMethodFlowchartPicker() }
        }
        if (currentLanguage == SyntaxLanguage.SMALI || (mode == MODE_CLASS && !showingJava)) {
            addMenuRow(R.drawable.ic_ed_goto, "类结构大纲 (.class/.method)") { showSmaliOutlineDialog() }
            addMenuRow(R.drawable.ic_ed_goto, "跳转定义 (光标行)") { jumpToDefinitionAtCursor() }
            addMenuRow(R.drawable.ic_drawer_search, "查找引用 (当前类)") { showFindUsagesDialog() }
        }
        addMenuRow(R.drawable.ic_ed_syntax, "语法高亮 (${currentLanguage.name})") { showSyntaxPickerDialog() }
        addMenuRow(R.drawable.ic_ed_goto, "转到指定行") { showGoToLineDialog() }
        addMenuRow(R.drawable.ic_ed_wrap, "自动换行", checked = wordWrapEnabled) {
            wordWrapEnabled = !wordWrapEnabled
            codeContent.setWordWrap(wordWrapEnabled)
        }
        addMenuRow(R.drawable.ic_action_copy, "复制全部代码") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("code", currentText))
            Toast.makeText(this, "已复制全部代码", Toast.LENGTH_SHORT).show()
        }
        addMenuRow(R.drawable.ic_drawer_info, "统计") { showStatsDialog() }

        popup.showAsDropDown(anchor, 0, 0, Gravity.END)
    }

    private fun showSyntaxPickerDialog() {
        val langs = SyntaxLanguage.values()
        val names = langs.map { it.name }.toTypedArray()
        val idx = langs.indexOf(currentLanguage).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("语法高亮")
            .setSingleChoiceItems(names, idx) { dlg, which ->
                currentLanguage = langs[which]
                applyHighlightedText()
                dlg.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showGoToLineDialog() {
        val totalLines = currentText.count { it == '\n' } + 1
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "行号 (1 - $totalLines)"
        }
        AlertDialog.Builder(this)
            .setTitle("转到指定行")
            .setView(input)
            .setPositiveButton("跳转") { _, _ ->
                val targetLine = input.text.toString().trim().toIntOrNull() ?: return@setPositiveButton
                val clamped = targetLine.coerceIn(1, totalLines)
                var offset = 0
                var cur = 1
                while (cur < clamped && offset < currentText.length) {
                    if (currentText[offset] == '\n') cur++
                    offset++
                }
                codeContent.requestFocus()
                codeContent.setSelection(offset.coerceIn(0, currentText.length))
                codeContent.post {
                    val lay = codeContent.layout ?: return@post
                    val lineTop = lay.getLineTop(lay.getLineForOffset(offset))
                    codeScrollView.smoothScrollTo(0, (lineTop - 100).coerceAtLeast(0))
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showStatsDialog() {
        val lines = if (currentText.isEmpty()) 0 else currentText.count { it == '\n' } + 1
        val chars = currentText.length
        val bytes = currentText.toByteArray(Charsets.UTF_8).size
        AlertDialog.Builder(this)
            .setTitle("统计")
            .setMessage("总行数：$lines\n字符数：$chars\n字节数（UTF-8）：$bytes")
            .setPositiveButton("确定", null)
            .show()
    }

    private data class CfgBlock(
        val id: Int,
        val label: String,
        val lines: List<String>,
        val nextIds: MutableList<Pair<Int, String>> = mutableListOf()
    )

    private fun showMethodFlowchartPicker() {
        val apkPath = intent.getStringExtra(EXTRA_APK_PATH).orEmpty()
        val dexName = intent.getStringExtra(EXTRA_DEX_NAME).orEmpty()
        val descriptor = intent.getStringExtra(EXTRA_CLASS_DESCRIPTOR).orEmpty()
        lifecycleScope.launch {
            val smali = withContext(Dispatchers.IO) {
                if (!showingJava && currentText.contains(".method ")) currentText
                else runCatching {
                    val targetApk = if (::effectiveApkFile.isInitialized) effectiveApkFile else File(apkPath)
                    decompilerEngine.decompileClassToSmali(targetApk, dexName, descriptor)
                }.getOrDefault("")
            }
            val methods = Regex("""\.method\s+([^\n]+)\n([\s\S]*?)\.end method""").findAll(smali).toList()
            if (methods.isEmpty()) {
                Toast.makeText(this@CodeViewerActivity, "当前类(如空接口或无方法体)没有可绘制流程图的方法", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val names = methods.map { it.groupValues[1].trim() }.toTypedArray()
            AlertDialog.Builder(this@CodeViewerActivity)
                .setTitle("选择方法生成代码流程图 (${methods.size})")
                .setItems(names) { _, which ->
                    val sig = methods[which].groupValues[1].trim()
                    val body = methods[which].groupValues[2]
                    showFlowchartDialog(sig, body)
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun showFlowchartDialog(methodSig: String, smaliBody: String) {
        val rawLines = smaliBody.lines().map { it.trim() }.filter {
            it.isNotEmpty() && !it.startsWith(".") && !it.startsWith("#")
        }
        val blocks = mutableListOf<CfgBlock>()
        var curLines = mutableListOf<String>()
        var curLabel = "entry"
        val labelToBlockId = mutableMapOf<String, Int>()

        fun flushBlock(nextLabel: String) {
            if (curLines.isNotEmpty() || blocks.isEmpty()) {
                val id = blocks.size
                if (curLabel.startsWith(":")) labelToBlockId[curLabel] = id
                blocks.add(CfgBlock(id, curLabel, curLines.toList()))
                curLines = mutableListOf()
            }
            curLabel = nextLabel
        }

        for (line in rawLines) {
            if (line.startsWith(":")) {
                if (curLines.isNotEmpty()) flushBlock(line) else {
                    curLabel = line
                    labelToBlockId[line] = blocks.size
                }
            } else {
                curLines.add(line)
                if (line.startsWith("if-") || line.startsWith("goto") ||
                    line.startsWith("return") || line.startsWith("throw")
                ) {
                    flushBlock("fallthrough_${blocks.size + 1}")
                }
            }
        }
        if (curLines.isNotEmpty() || blocks.isEmpty()) {
            flushBlock("end")
        }

        for (i in blocks.indices) {
            val b = blocks[i]
            val last = b.lines.lastOrNull().orEmpty()
            when {
                last.startsWith("return") || last.startsWith("throw") -> Unit
                last.startsWith("goto") -> {
                    val target = last.substringAfterLast(" ").trim()
                    val tid = labelToBlockId[target]
                    if (tid != null) b.nextIds.add(tid to "goto")
                }
                last.startsWith("if-") -> {
                    val target = last.substringAfterLast(",").trim()
                    val tid = labelToBlockId[target]
                    if (tid != null) b.nextIds.add(tid to "True")
                    if (i + 1 < blocks.size) b.nextIds.add(i + 1 to "False")
                }
                else -> {
                    if (i + 1 < blocks.size) b.nextIds.add(i + 1 to "next")
                }
            }
        }

        val d = resources.displayMetrics.density
        val graphView = object : View(this) {
            private val boxPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = android.graphics.Paint.Style.FILL
            }
            private val borderPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1976D2")
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 2f * d
            }
            private val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#455A64")
                style = android.graphics.Paint.Style.STROKE
                strokeWidth = 1.8f * d
            }
            private val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#212121")
                textSize = 11.5f * d
                typeface = android.graphics.Typeface.MONOSPACE
            }
            private val labelPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1976D2")
                textSize = 11f * d
                isFakeBoldText = true
            }

            private val boxW = 300f * d
            private val padX = 24f * d
            private val gapY = 34f * d
            private val lineH = 16f * d

            private fun boxHeight(b: CfgBlock): Float {
                val shown = b.lines.size.coerceIn(1, 6)
                return (28f * d) + shown * lineH + (10f * d)
            }

            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                var totalH = 24f * d
                for (b in blocks) totalH += boxHeight(b) + gapY
                setMeasuredDimension((boxW + padX * 2 + 80f * d).toInt(), totalH.toInt().coerceAtLeast((300 * d).toInt()))
            }

            override fun onDraw(canvas: android.graphics.Canvas) {
                super.onDraw(canvas)
                val tops = FloatArray(blocks.size)
                val heights = FloatArray(blocks.size)
                var y = 16f * d
                for (i in blocks.indices) {
                    tops[i] = y
                    heights[i] = boxHeight(blocks[i])
                    y += heights[i] + gapY
                }
                for (i in blocks.indices) {
                    val b = blocks[i]
                    val startX = padX + boxW / 2f
                    val startY = tops[i] + heights[i]
                    for ((idx, edge) in b.nextIds.withIndex()) {
                        val (targetId, tag) = edge
                        if (targetId !in blocks.indices) continue
                        val endY = tops[targetId]
                        if (targetId == i + 1) {
                            canvas.drawLine(startX, startY, startX, endY, linePaint)
                            canvas.drawText(tag, startX + 6f * d, (startY + endY) / 2f, labelPaint)
                        } else {
                            val sideX = padX + boxW + (22f + idx * 14f) * d
                            val midY = tops[i] + heights[i] / 2f
                            canvas.drawLine(padX + boxW, midY, sideX, midY, linePaint)
                            canvas.drawLine(sideX, midY, sideX, endY + 12f * d, linePaint)
                            canvas.drawLine(sideX, endY + 12f * d, padX + boxW, endY + 12f * d, linePaint)
                            canvas.drawText(tag, sideX + 4f * d, midY - 4f * d, labelPaint)
                        }
                    }
                }
                for (i in blocks.indices) {
                    val b = blocks[i]
                    val rect = android.graphics.RectF(padX, tops[i], padX + boxW, tops[i] + heights[i])
                    canvas.drawRoundRect(rect, 8f * d, 8f * d, boxPaint)
                    canvas.drawRoundRect(rect, 8f * d, 8f * d, borderPaint)
                    canvas.drawText("B${b.id} (${b.label})", padX + 10f * d, tops[i] + 18f * d, labelPaint)
                    val shown = b.lines.take(6)
                    shown.forEachIndexed { li, txt ->
                        val clipped = if (txt.length > 36) txt.take(35) + "…" else txt
                        canvas.drawText(clipped, padX + 10f * d, tops[i] + 36f * d + li * lineH, textPaint)
                    }
                }
            }
        }

        val hScroll = android.widget.HorizontalScrollView(this).apply { addView(graphView) }
        val vScroll = ScrollView(this).apply { addView(hScroll) }
        AlertDialog.Builder(this)
            .setTitle("方法流程图：${methodSig.substringAfterLast(" ").take(38)}")
            .setView(vScroll)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun jumpToLine(lineNumber: Int) {
        val totalLines = currentText.count { it == '\n' } + 1
        val clamped = lineNumber.coerceIn(1, totalLines)
        var offset = 0
        var cur = 1
        while (cur < clamped && offset < currentText.length) {
            if (currentText[offset] == '\n') cur++
            offset++
        }
        codeContent.requestFocus()
        codeContent.setSelection(offset.coerceIn(0, currentText.length))
        codeContent.post {
            val lay = codeContent.layout ?: return@post
            val lineTop = lay.getLineTop(lay.getLineForOffset(offset))
            codeScrollView.smoothScrollTo(0, (lineTop - 100).coerceAtLeast(0))
        }
    }

    private fun getCursorLineText(): String {
        val sel = codeContent.selectionStart.coerceIn(0, currentText.length)
        val lineStart = currentText.lastIndexOf('\n', (sel - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val lineEnd = currentText.indexOf('\n', sel).let { if (it < 0) currentText.length else it }
        return if (lineStart <= lineEnd) currentText.substring(lineStart, lineEnd) else ""
    }

    private fun showSmaliOutlineDialog() {
        val symbols = SmaliNavigator.parseOutline(currentText)
        if (symbols.isEmpty()) {
            Toast.makeText(this, "未解析到 Smali 类/字段/方法结构", Toast.LENGTH_SHORT).show()
            return
        }
        val items = symbols.map { "[${it.kind.label}] L${it.lineNumber}: ${it.name}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Smali 类结构大纲 (${symbols.size})")
            .setItems(items) { _, which ->
                jumpToLine(symbols[which].lineNumber)
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun jumpToDefinitionAtCursor() {
        val lineText = getCursorLineText()
        val ref = SmaliNavigator.extractReferenceAtLine(lineText)
        if (ref == null) {
            Toast.makeText(this, "当前光标行未检测到可跳转的 Smali 引用", Toast.LENGTH_SHORT).show()
            return
        }
        val curClass = SmaliNavigator.currentClassDescriptor(currentText)
        val isLocal = ref.kind == SmaliNavigator.ReferenceKind.LABEL ||
            (curClass != null && ref.classDescriptor == curClass)

        if (isLocal) {
            val localLine = SmaliNavigator.findLocalDefinitionLine(currentText, ref)
            if (localLine != null) {
                jumpToLine(localLine)
                Toast.makeText(this, "已跳转到第 $localLine 行", Toast.LENGTH_SHORT).show()
                return
            }
        }

        val apkPath = intent.getStringExtra(EXTRA_APK_PATH).orEmpty()
        if (apkPath.isEmpty() || ref.classDescriptor.isEmpty()) {
            Toast.makeText(this, "当前类内未找到定义：${ref.rawText}", Toast.LENGTH_SHORT).show()
            return
        }
        val apkFile = File(apkPath)
        lifecycleScope.launch {
            val target = withContext(Dispatchers.IO) {
                runCatching { SmaliNavigator.resolveClassInApk(apkFile, ref.classDescriptor) }.getOrNull()
            }
            if (target == null) {
                Toast.makeText(
                    this@CodeViewerActivity,
                    "未在 APK 中找到 ${ref.classDescriptor}（可能为系统框架类）",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                val (targetDex, targetFullName) = target
                startActivity(
                    Intent(this@CodeViewerActivity, CodeViewerActivity::class.java).apply {
                        putExtra(EXTRA_TITLE, targetFullName.substringAfterLast('.'))
                        putExtra(EXTRA_APK_PATH, apkFile.absolutePath)
                        putExtra(EXTRA_MODE, MODE_CLASS)
                        putExtra(EXTRA_DEX_NAME, targetDex)
                        putExtra(EXTRA_CLASS_DESCRIPTOR, ref.classDescriptor)
                        putExtra(EXTRA_CLASS_FULL_NAME, targetFullName)
                    }
                )
            }
        }
    }

    private fun showFindUsagesDialog() {
        val lineText = getCursorLineText()
        val ref = SmaliNavigator.extractReferenceAtLine(lineText)
        val input = EditText(this).apply {
            setText(ref?.rawText.orEmpty())
            hint = "输入要查找引用/调用的方法、字段或类名"
        }
        AlertDialog.Builder(this)
            .setTitle("查找引用 (当前类)")
            .setView(input)
            .setPositiveButton("查找") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                val hits = SmaliNavigator.findUsagesInText(currentText, q)
                if (hits.isEmpty()) {
                    Toast.makeText(this, "未找到匹配引用", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val items = hits.map { "L${it.lineNumber}: ${it.linePreview.take(64)}" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("引用结果 (${hits.size})")
                    .setItems(items) { _, which ->
                        jumpToLine(hits[which].lineNumber)
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            ownedTempDex?.let { runCatching { it.delete() } }
        }
    }
}
