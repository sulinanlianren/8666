package com.shadiao.manager.browser

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.shadiao.manager.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.shadiao.manager.tools.SdNativeEngine
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class MtSearchMode(val label: String) {
    NAME_CONTAINS("文件名包含的文本"),
    NAME_WILDCARD("文件名通配表达式（* 和 ?）"),
    CONTENT_CONTAINS("文件内容包含的文本"),
    NAME_REGEX("正则表达式")
}

data class MtSearchRequest(
    val rootDir: File,
    val query: String,
    val mode: MtSearchMode,
    val includeSubdirs: Boolean,
    val ignoreCase: Boolean,
    val extensionFilter: String
)

data class MtSearchHit(
    val file: File,
    val relativeParent: String
)

object MtSearchDialogs {

    private const val PREFS_SEARCH = "mt_search_history"
    private const val KEY_QUERIES = "queries_v1"

    fun loadSearchHistory(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREFS_SEARCH, Context.MODE_PRIVATE)
            .getString(KEY_QUERIES, "").orEmpty()
        return raw.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun saveSearchQuery(context: Context, query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val list = loadSearchHistory(context).filterNot { it == q }.toMutableList()
        list.add(0, q)
        context.getSharedPreferences(PREFS_SEARCH, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUERIES, list.take(15).joinToString("\n"))
            .apply()
    }

    fun removeSearchQuery(context: Context, query: String) {
        val list = loadSearchHistory(context).filterNot { it == query }
        context.getSharedPreferences(PREFS_SEARCH, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUERIES, list.joinToString("\n"))
            .apply()
    }

    fun clearSearchHistory(context: Context) {
        context.getSharedPreferences(PREFS_SEARCH, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_QUERIES)
            .apply()
    }

    fun showSearchInputDialog(
        context: Context,
        rootDir: File,
        onStartSearch: (MtSearchRequest) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val blue = Color.parseColor("#1976D2")
        val blueState = ColorStateList.valueOf(blue)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (12 * d).toInt())
        }

        // 标题行: 搜索 + 右侧历史图标
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (10 * d).toInt())
        }
        val titleTv = TextView(context).apply {
            text = "搜索"
            textSize = 18f
            setTextColor(Color.parseColor("#212121"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val historyBtn = ImageView(context).apply {
            val sz = (28 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            setPadding((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt())
            setImageResource(R.drawable.ic_drawer_history)
            val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
            background = ta.getDrawable(0)
            ta.recycle()
        }
        header.addView(titleTv)
        header.addView(historyBtn)
        root.addView(header)

        // 搜索模式下拉
        var selectedMode = MtSearchMode.NAME_CONTAINS
        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4 * d).toInt(), 0, (6 * d).toInt())
        }
        val modeLabel = TextView(context).apply {
            text = "${selectedMode.label}  ▾"
            textSize = 14f
            setTextColor(Color.parseColor("#424242"))
        }
        modeRow.addView(modeLabel)
        root.addView(modeRow)

        modeRow.setOnClickListener {
            val modes = MtSearchMode.values()
            AlertDialog.Builder(context)
                .setItems(modes.map { it.label }.toTypedArray()) { _, which ->
                    selectedMode = modes[which]
                    modeLabel.text = "${selectedMode.label}  ▾"
                }
                .show()
        }

        // 输入框行 + 右侧历史下拉三角
        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (2 * d).toInt(), 0, (6 * d).toInt())
        }
        val input = EditText(context).apply {
            isSingleLine = true
            textSize = 15f
            setTextColor(Color.parseColor("#212121"))
            backgroundTintList = blueState
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val dropBtn = TextView(context).apply {
            text = "▾"
            textSize = 16f
            setTextColor(Color.parseColor("#757575"))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
        }
        inputRow.addView(input)
        inputRow.addView(dropBtn)
        root.addView(inputRow)

        fun showHistoryDropdown(anchor: View) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.WHITE)
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            }
            val popup = PopupWindow(
                card,
                (270 * d).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                true
            ).apply {
                elevation = 8 * d
                setBackgroundDrawable(ColorDrawable(Color.WHITE))
            }
            fun rebuildHistoryRows() {
                card.removeAllViews()
                val history = loadSearchHistory(context)
                if (history.isEmpty()) {
                    card.addView(TextView(context).apply {
                        text = "搜索历史"
                        textSize = 13f
                        setTextColor(blue)
                        setPadding(0, 0, 0, (6 * d).toInt())
                    })
                    card.addView(TextView(context).apply {
                        text = "暂无输入记录"
                        textSize = 13f
                        setTextColor(Color.parseColor("#9E9E9E"))
                        setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
                    })
                } else {
                    val topRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, 0, 0, (6 * d).toInt())
                    }
                    topRow.addView(TextView(context).apply {
                        text = "搜索历史 (${history.size})"
                        textSize = 12.5f
                        setTextColor(blue)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    topRow.addView(TextView(context).apply {
                        text = "清空"
                        textSize = 12.5f
                        setTextColor(Color.parseColor("#E53935"))
                        setPadding((8 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
                        setOnClickListener {
                            clearSearchHistory(context)
                            rebuildHistoryRows()
                        }
                    })
                    card.addView(topRow)
                    history.forEach { q ->
                        val itemRow = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
                        }
                        itemRow.addView(TextView(context).apply {
                            text = q
                            textSize = 14f
                            setTextColor(Color.parseColor("#212121"))
                            setPadding(0, (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener {
                                input.setText(q)
                                input.setSelection(q.length)
                                popup.dismiss()
                            }
                        })
                        itemRow.addView(TextView(context).apply {
                            text = "✕"
                            textSize = 13f
                            setTextColor(Color.parseColor("#9E9E9E"))
                            setPadding((10 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
                            setOnClickListener {
                                removeSearchQuery(context, q)
                                rebuildHistoryRows()
                            }
                        })
                        card.addView(itemRow)
                    }
                }
            }
            rebuildHistoryRows()
            popup.showAsDropDown(anchor, 0, (2 * d).toInt())
        }

        historyBtn.setOnClickListener { showHistoryDropdown(inputRow) }
        dropBtn.setOnClickListener { showHistoryDropdown(inputRow) }

        val checkSub = CheckBox(context).apply {
            text = "搜索子目录"
            isChecked = true
            buttonTintList = blueState
            textSize = 14f
            setTextColor(Color.parseColor("#212121"))
        }
        val checkAdv = CheckBox(context).apply {
            text = "高级搜索"
            isChecked = false
            buttonTintList = blueState
            textSize = 14f
            setTextColor(Color.parseColor("#212121"))
        }
        root.addView(checkSub)
        root.addView(checkAdv)

        // 高级搜索可折叠区
        val advBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding((8 * d).toInt(), (4 * d).toInt(), 0, (4 * d).toInt())
        }
        val checkIgnoreCase = CheckBox(context).apply {
            text = "忽略大小写"
            isChecked = true
            buttonTintList = blueState
            textSize = 13.5f
            setTextColor(Color.parseColor("#424242"))
        }
        val extInput = EditText(context).apply {
            hint = "限定扩展名（如 apk,xml,smali，留空不限）"
            isSingleLine = true
            textSize = 13.5f
            backgroundTintList = blueState
        }
        advBox.addView(checkIgnoreCase)
        advBox.addView(extInput)
        root.addView(advBox)

        checkAdv.setOnCheckedChangeListener { _, checked ->
            advBox.visibility = if (checked) View.VISIBLE else View.GONE
        }

        // 底部按钮行: 取消 / 确定
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        val btnCancel = TextView(context).apply {
            text = "取消"
            textSize = 14f
            setTextColor(blue)
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
        }
        val btnOk = TextView(context).apply {
            text = "确定"
            textSize = 14f
            setTextColor(blue)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding((14 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
        }
        btnRow.addView(btnCancel)
        btnRow.addView(btnOk)
        root.addView(btnRow)

        val dlg = AlertDialog.Builder(context)
            .setView(root)
            .create()
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        btnCancel.setOnClickListener { dlg.dismiss() }
        btnOk.setOnClickListener {
            val q = input.text?.toString().orEmpty().trim()
            if (q.isEmpty()) {
                Toast.makeText(context, "请输入搜索内容", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            saveSearchQuery(context, q)
            dlg.dismiss()
            onStartSearch(
                MtSearchRequest(
                    rootDir = rootDir,
                    query = q,
                    mode = selectedMode,
                    includeSubdirs = checkSub.isChecked,
                    ignoreCase = checkIgnoreCase.isChecked,
                    extensionFilter = extInput.text?.toString().orEmpty().trim()
                )
            )
        }
        dlg.show()
    }

    fun executeSearchWithProgress(
        context: Context,
        scope: CoroutineScope,
        request: MtSearchRequest,
        onCompleted: (List<MtSearchHit>) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val blue = Color.parseColor("#1976D2")

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            setPadding((22 * d).toInt(), (20 * d).toInt(), (22 * d).toInt(), (16 * d).toInt())
        }
        val titleTv = TextView(context).apply {
            text = "正在搜索..."
            textSize = 18f
            setTextColor(Color.parseColor("#212121"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 0, 0, (14 * d).toInt())
        }
        val pathTv = TextView(context).apply {
            text = "/"
            textSize = 13f
            gravity = Gravity.CENTER_HORIZONTAL
            setTextColor(Color.parseColor("#616161"))
            maxLines = 2
            setPadding(0, 0, 0, (12 * d).toInt())
        }
        val countTv = TextView(context).apply {
            text = "已找到: 0"
            textSize = 13.5f
            gravity = Gravity.END
            setTextColor(Color.parseColor("#424242"))
            setPadding(0, 0, 0, (16 * d).toInt())
        }
        val stopBtn = TextView(context).apply {
            text = "停止搜索"
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(blue)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
        }
        box.addView(titleTv)
        box.addView(pathTv)
        box.addView(countTv)
        box.addView(stopBtn)

        val dlg = AlertDialog.Builder(context)
            .setView(box)
            .setCancelable(false)
            .create()
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.show()

        val found = mutableListOf<MtSearchHit>()
        var job: Job? = null

        stopBtn.setOnClickListener {
            job?.cancel()
            if (dlg.isShowing) dlg.dismiss()
            onCompleted(found.toList())
        }

        job = scope.launch {
            withContext(Dispatchers.IO) {
                val allowedExts = request.extensionFilter
                    .split(",", " ", ";")
                    .map { it.trim().trimStart('.').lowercase() }
                    .filter { it.isNotEmpty() }
                    .toSet()

                val regex = when (request.mode) {
                    MtSearchMode.NAME_WILDCARD -> {
                        val pat = buildString {
                            append('^')
                            for (c in request.query) {
                                when (c) {
                                    '*' -> append(".*")
                                    '?' -> append('.')
                                    '.', '\\', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|' -> append("\\").append(c)
                                    else -> append(c)
                                }
                            }
                            append('$')
                        }
                        if (request.ignoreCase) Regex(pat, RegexOption.IGNORE_CASE) else Regex(pat)
                    }
                    MtSearchMode.NAME_REGEX -> {
                        runCatching {
                            if (request.ignoreCase) Regex(request.query, RegexOption.IGNORE_CASE) else Regex(request.query)
                        }.getOrNull()
                    }
                    else -> null
                }

                val rootPath = request.rootDir.absolutePath.trimEnd('/')
                var lastUiUpdate = 0L
                val queue = ArrayDeque<File>()
                queue.add(request.rootDir)

                while (isActive && queue.isNotEmpty()) {
                    val dir = queue.removeFirst()
                    val relDir = dir.absolutePath.removePrefix(rootPath).ifEmpty { "/" }.let {
                        if (it.endsWith("/")) it else "$it/"
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdate >= 60L) {
                        lastUiUpdate = now
                        val curCount = found.size
                        withContext(Dispatchers.Main) {
                            if (dlg.isShowing) {
                                pathTv.text = relDir
                                countTv.text = "已找到: $curCount"
                            }
                        }
                    }

                    val children = dir.listFiles() ?: continue
                    for (child in children) {
                        if (!isActive) break
                        if (child.isDirectory && request.includeSubdirs) {
                            queue.add(child)
                        }
                        if (allowedExts.isNotEmpty()) {
                            if (child.isDirectory || child.extension.lowercase() !in allowedExts) {
                                continue
                            }
                        }
                        val matched = when (request.mode) {
                            MtSearchMode.NAME_CONTAINS ->
                                child.name.contains(request.query, ignoreCase = request.ignoreCase)
                            MtSearchMode.NAME_WILDCARD, MtSearchMode.NAME_REGEX ->
                                regex?.containsMatchIn(child.name) == true
                            MtSearchMode.CONTENT_CONTAINS -> {
                                val fLen = if (child.isFile) child.length() else -1L
                                if (fLen <= 0L) {
                                    false
                                } else if (!request.ignoreCase && fLen <= 64L * 1024 * 1024 && SdNativeEngine.isAvailable()) {
                                    val qBytes = request.query.toByteArray(Charsets.UTF_8)
                                    SdNativeEngine.mmapSearch(child.absolutePath, qBytes, 1)?.isNotEmpty() == true
                                } else if (fLen <= 4L * 1024 * 1024) {
                                    runCatching {
                                        child.readText(Charsets.UTF_8)
                                            .contains(request.query, ignoreCase = request.ignoreCase)
                                    }.getOrDefault(false)
                                } else {
                                    false
                                }
                            }
                        }
                        if (matched) {
                            found.add(MtSearchHit(file = child, relativeParent = relDir))
                        }
                    }
                }
            }

            if (dlg.isShowing) dlg.dismiss()
            onCompleted(found.toList())
        }
    }

    fun showSearchResultsDialog(
        context: Context,
        hits: List<MtSearchHit>,
        datePattern: String,
        onPickHit: (MtSearchHit) -> Unit,
        onClearResults: () -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val blue = Color.parseColor("#1976D2")
        val timeFmt = SimpleDateFormat(datePattern, Locale.US)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
        }

        val titleTv = TextView(context).apply {
            text = "搜索结果(${hits.size})"
            textSize = 18f
            setTextColor(Color.parseColor("#212121"))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding((4 * d).toInt(), 0, (4 * d).toInt(), (10 * d).toInt())
        }
        root.addView(titleTv)

        val listView = ListView(context).apply {
            divider = ColorDrawable(Color.parseColor("#EEEEEE"))
            dividerHeight = (1 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (440 * d).toInt()
            )
        }

        listView.adapter = object : BaseAdapter() {
            override fun getCount(): Int = hits.size
            override fun getItem(position: Int): MtSearchHit = hits[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val hit = hits[position]
                val f = hit.file
                val row = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((4 * d).toInt(), (9 * d).toInt(), (4 * d).toInt(), (9 * d).toInt())
                }
                row.removeAllViews()

                val icon = ImageView(context).apply {
                    val sz = (32 * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                        marginEnd = (12 * d).toInt()
                    }
                    when {
                        f.isDirectory -> setImageResource(R.drawable.ic_mt_folder)
                        f.name.endsWith(".apk", ignoreCase = true) -> setImageResource(R.drawable.ic_mt_apk)
                        f.name.endsWith(".xml", ignoreCase = true) -> setImageResource(R.drawable.ic_mt_xml)
                        f.name.endsWith(".dex", ignoreCase = true) -> setImageResource(R.drawable.ic_mt_dex)
                        else -> setImageResource(R.drawable.ic_mt_file)
                    }
                }
                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val nameTv = TextView(context).apply {
                    text = f.name
                    textSize = 14.5f
                    maxLines = 2
                    setTextColor(Color.parseColor("#212121"))
                }
                val metaRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, (2 * d).toInt(), 0, 0)
                }
                val sizeStr = if (f.isDirectory) "" else "  ${formatSize(f.length())}"
                val metaLeft = TextView(context).apply {
                    text = "${timeFmt.format(Date(f.lastModified()))}$sizeStr"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#757575"))
                }
                val metaRight = TextView(context).apply {
                    text = hit.relativeParent
                    textSize = 11.5f
                    gravity = Gravity.END
                    maxLines = 1
                    setTextColor(Color.parseColor("#9E9E9E"))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (8 * d).toInt()
                    }
                }
                metaRow.addView(metaLeft)
                metaRow.addView(metaRight)
                col.addView(nameTv)
                col.addView(metaRow)
                row.addView(icon)
                row.addView(col)
                return row
            }
        }
        root.addView(listView)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        val btnClear = TextView(context).apply {
            text = "清除"
            textSize = 14f
            setTextColor(blue)
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
        }
        val btnClose = TextView(context).apply {
            text = "关闭"
            textSize = 14f
            setTextColor(blue)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding((14 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
        }
        btnRow.addView(btnClear)
        btnRow.addView(btnClose)
        root.addView(btnRow)

        val dlg = AlertDialog.Builder(context)
            .setView(root)
            .create()
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        listView.setOnItemClickListener { _, _, position, _ ->
            val picked = hits[position]
            dlg.dismiss()
            onPickHit(picked)
        }
        btnClear.setOnClickListener {
            dlg.dismiss()
            onClearResults()
        }
        btnClose.setOnClickListener { dlg.dismiss() }
        dlg.show()
    }

    private fun formatSize(bytes: Long): String {
        return when {
            bytes < 1024L -> "${bytes}B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.2fK", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2fM", bytes / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2fG", bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }
}
