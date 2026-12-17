package com.shadiao.manager

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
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
import com.shadiao.manager.browser.DualPaneFsManager
import com.shadiao.manager.browser.RecycleBinManager
import com.shadiao.manager.browser.RecycleEntry
import com.shadiao.manager.settings.ThemeHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecycleBinActivity : AppCompatActivity() {

    private lateinit var mgr: RecycleBinManager
    private val fsManager = DualPaneFsManager()

    private lateinit var subtitleTv: TextView
    private lateinit var batchBar: LinearLayout
    private lateinit var batchCountTv: TextView
    private lateinit var listContainer: LinearLayout
    private lateinit var emptyStateTv: TextView

    private var allEntries: List<RecycleEntry> = emptyList()
    private var searchQuery: String = ""
    private var sortMode: Int = 0 // 0=时间降序, 1=大小降序, 2=名称升序
    private val selectedIds = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mgr = RecycleBinManager(filesDir)
        buildUi()
        reloadEntries()
    }

    private fun buildUi() {
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(if (ThemeHelper.isDarkMode(this@RecycleBinActivity)) "#121418" else "#F5F6F8"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#2B3440"))
            setPadding((8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt())
        }
        topBar.addView(TextView(this).apply {
            text = "←"
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding((10 * d).toInt(), (4 * d).toInt(), (14 * d).toInt(), (4 * d).toInt())
            setOnClickListener { finish() }
        })

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = "回收站"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        subtitleTv = TextView(this).apply {
            text = "加载中..."
            textSize = 11.5f
            setTextColor(Color.parseColor("#B0BEC5"))
        }
        titleCol.addView(subtitleTv)
        topBar.addView(titleCol)

        topBar.addView(makeTopBtn("排序") { showSortDialog() })
        topBar.addView(makeTopBtn("全选") { toggleSelectAll() })
        topBar.addView(makeTopBtn("清空", colorHex = "#EF9A9A") { confirmClearAll() })
        root.addView(topBar)

        // Search box
        val searchWrap = LinearLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
        }
        val searchInput = EditText(this).apply {
            hint = "搜索回收站中的文件名或原路径..."
            textSize = 13.5f
            setSingleLine(true)
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F1F3F5"))
                cornerRadius = 8 * d
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString().orEmpty()
                renderList()
            }
        })
        searchWrap.addView(searchInput)
        root.addView(searchWrap)

        // Batch action bar
        batchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#E3F2FD"))
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            visibility = View.GONE
        }
        batchCountTv = TextView(this).apply {
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#1565C0"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        batchBar.addView(batchCountTv)
        batchBar.addView(makePillBtn("批量还原", "#1976D2") { restoreSelected() })
        batchBar.addView(makePillBtn("彻底删除", "#D32F2F") { deleteSelected() })
        root.addView(batchBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (24 * d).toInt())
        }
        emptyStateTv = TextView(this).apply {
            text = "回收站为空\n\n删除本地文件时会先暂存到这里，\n防止误删重要文件，支持随时一键还原。"
            textSize = 14.5f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#78909C"))
            setPadding(0, (70 * d).toInt(), 0, (40 * d).toInt())
            visibility = View.GONE
        }
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        inner.addView(emptyStateTv)
        inner.addView(listContainer)
        scroll.addView(inner)
        root.addView(scroll)

        setContentView(root)
    }

    private fun makeTopBtn(label: String, colorHex: String = "#80CBC4", onClick: () -> Unit): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(Color.parseColor(colorHex))
            setPadding((10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt())
            setOnClickListener { onClick() }
        }
    }

    private fun makePillBtn(label: String, bgHex: String, onClick: () -> Unit): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 12.5f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 6 * d
            }
            setPadding((10 * d).toInt(), (5 * d).toInt(), (10 * d).toInt(), (5 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (8 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun reloadEntries() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { mgr.listEntries() }
            allEntries = loaded
            selectedIds.retainAll(loaded.map { it.id }.toSet())
            renderList()
        }
    }

    private fun getFilteredSorted(): List<RecycleEntry> {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        val filtered = if (q.isEmpty()) allEntries else allEntries.filter {
            it.originalName.lowercase(Locale.ROOT).contains(q) ||
                it.originalPath.lowercase(Locale.ROOT).contains(q)
        }
        return when (sortMode) {
            1 -> filtered.sortedByDescending { it.sizeBytes }
            2 -> filtered.sortedBy { it.originalName.lowercase(Locale.ROOT) }
            else -> filtered.sortedByDescending { it.deletedAtMs }
        }
    }

    private fun renderList() {
        val d = resources.displayMetrics.density
        val items = getFilteredSorted()
        val totalBytes = allEntries.sumOf { it.sizeBytes }
        subtitleTv.text = "${allEntries.size} 个项目 · 占用 ${fsManager.formatSize(totalBytes)}"

        if (selectedIds.isNotEmpty()) {
            batchBar.visibility = View.VISIBLE
            batchCountTv.text = "已选择 ${selectedIds.size} 项"
        } else {
            batchBar.visibility = View.GONE
        }

        listContainer.removeAllViews()
        if (items.isEmpty()) {
            emptyStateTv.visibility = View.VISIBLE
            emptyStateTv.text = if (allEntries.isEmpty()) {
                "回收站为空\n\n删除本地文件时会先暂存到这里，\n防止误删重要文件，支持随时一键还原。"
            } else {
                "没有匹配“$searchQuery”的回收站项目"
            }
            return
        }
        emptyStateTv.visibility = View.GONE

        val sdf = SimpleDateFormat("yy-MM-dd HH:mm", Locale.getDefault())

        for (entry in items) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(if (ThemeHelper.isDarkMode(this@RecycleBinActivity)) "#1E222A" else "#FFFFFF"))
                    cornerRadius = 10 * d
                    setStroke((1 * d).toInt(), Color.parseColor("#E5E7EB"))
                }
                setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * d).toInt()
                }
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val cb = CheckBox(this).apply {
                isChecked = entry.id in selectedIds
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedIds.add(entry.id) else selectedIds.remove(entry.id)
                    if (selectedIds.isNotEmpty()) {
                        batchBar.visibility = View.VISIBLE
                        batchCountTv.text = "已选择 ${selectedIds.size} 项"
                    } else {
                        batchBar.visibility = View.GONE
                    }
                }
            }
            topRow.addView(cb)

            val icon = ImageView(this).apply {
                val sz = (30 * d).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginEnd = (10 * d).toInt()
                }
                setImageResource(if (entry.isDirectory) R.drawable.ic_mt_folder else R.drawable.ic_mt_file)
            }
            topRow.addView(icon)

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            infoCol.addView(TextView(this).apply {
                text = entry.originalName
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor(if (ThemeHelper.isDarkMode(this@RecycleBinActivity)) "#F1F5F9" else "#212121"))
                maxLines = 1
            })
            infoCol.addView(TextView(this).apply {
                text = "原路径：${entry.originalPath}"
                textSize = 11.5f
                setTextColor(Color.parseColor("#607D8B"))
                maxLines = 2
            })
            val typeTag = if (entry.isDirectory) "文件夹" else "文件"
            infoCol.addView(TextView(this).apply {
                text = "$typeTag · ${fsManager.formatSize(entry.sizeBytes)} · 删除于 ${sdf.format(Date(entry.deletedAtMs))}"
                textSize = 11.5f
                setTextColor(Color.parseColor("#90A4AE"))
            })
            topRow.addView(infoCol)
            card.addView(topRow)

            // Action row
            val actionRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, (8 * d).toInt(), 0, 0)
            }
            actionRow.addView(makeActionChip("还原到原位", "#E3F2FD", "#1565C0") {
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) { runCatching { mgr.restore(entry) } }
                    res.onSuccess { restored ->
                        Toast.makeText(this@RecycleBinActivity, "已还原：${restored.name}", Toast.LENGTH_SHORT).show()
                        setResult(RESULT_OK)
                        reloadEntries()
                    }.onFailure {
                        Toast.makeText(this@RecycleBinActivity, "还原失败：${it.message}", Toast.LENGTH_LONG).show()
                    }
                }
            })
            actionRow.addView(makeActionChip("彻底删除", "#FFEBEE", "#C62828") {
                AlertDialog.Builder(this@RecycleBinActivity)
                    .setTitle("彻底删除")
                    .setMessage("确定彻底删除“${entry.originalName}”？删除后将无法恢复。")
                    .setPositiveButton("彻底删除") { _, _ ->
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) { mgr.deletePermanently(entry) }
                            Toast.makeText(this@RecycleBinActivity, "已彻底删除", Toast.LENGTH_SHORT).show()
                            reloadEntries()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            })
            card.addView(actionRow)

            listContainer.addView(card)
        }
    }

    private fun makeActionChip(label: String, bgHex: String, fgHex: String, onClick: () -> Unit): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(fgHex))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 6 * d
            }
            setPadding((10 * d).toInt(), (5 * d).toInt(), (10 * d).toInt(), (5 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (8 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun showSortDialog() {
        val options = arrayOf("按删除时间（最新在前）", "按文件大小（从大到小）", "按名称（A-Z）")
        AlertDialog.Builder(this)
            .setTitle("排序方式")
            .setSingleChoiceItems(options, sortMode) { dlg, which ->
                sortMode = which
                dlg.dismiss()
                renderList()
            }
            .show()
    }

    private fun toggleSelectAll() {
        val visible = getFilteredSorted()
        if (visible.isEmpty()) return
        if (selectedIds.size == visible.size) {
            selectedIds.clear()
        } else {
            selectedIds.clear()
            selectedIds.addAll(visible.map { it.id })
        }
        renderList()
    }

    private fun restoreSelected() {
        val targets = allEntries.filter { it.id in selectedIds }
        if (targets.isEmpty()) return
        lifecycleScope.launch {
            var ok = 0
            withContext(Dispatchers.IO) {
                targets.forEach { e ->
                    if (runCatching { mgr.restore(e) }.isSuccess) ok++
                }
            }
            selectedIds.clear()
            setResult(RESULT_OK)
            Toast.makeText(this@RecycleBinActivity, "已成功还原 $ok/${targets.size} 项", Toast.LENGTH_SHORT).show()
            reloadEntries()
        }
    }

    private fun deleteSelected() {
        val targets = allEntries.filter { it.id in selectedIds }
        if (targets.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("批量彻底删除")
            .setMessage("确定彻底删除选中的 ${targets.size} 个项目吗？删除后无法恢复。")
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        targets.forEach { mgr.deletePermanently(it) }
                    }
                    selectedIds.clear()
                    Toast.makeText(this@RecycleBinActivity, "已彻底删除", Toast.LENGTH_SHORT).show()
                    reloadEntries()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClearAll() {
        if (allEntries.isEmpty()) {
            Toast.makeText(this, "回收站已经是空的", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("清空回收站")
            .setMessage("确定永久清空全部 ${allEntries.size} 个回收站项目吗？此操作不可撤销。")
            .setPositiveButton("清空") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { mgr.clearAll() }
                    selectedIds.clear()
                    Toast.makeText(this@RecycleBinActivity, "已清空回收站", Toast.LENGTH_SHORT).show()
                    reloadEntries()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
