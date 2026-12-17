package com.shadiao.manager

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.TableBlock
import com.shadiao.manager.editor.TextDiffEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/**
 * 对比工具：支持 文本对比（逐字高亮 + 同步双栏 + 一键合并保存）/ DEX 对比 / ARSC 对比
 */
class CompareActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MODE = "extra_mode" // text, dex, arsc
        const val EXTRA_FILE_A = "extra_file_a"
        const val EXTRA_FILE_B = "extra_file_b"
    }

    data class DiffRow(
        val tag: String, // "+", "-", "~"
        val title: String,
        val detail: String = ""
    )

    private lateinit var tvTitle: TextView
    private lateinit var tvStats: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var listView: ListView
    private var btnDiffOnly: TextView? = null
    private var btnSave: TextView? = null

    private var mode: String = "text"
    private lateinit var fileA: File
    private lateinit var fileB: File

    // For DEX / ARSC
    private val rows = mutableListOf<DiffRow>()

    // For Text Diff (#14)
    private val allTextRows = mutableListOf<TextDiffEngine.AlignedDiffRow>()
    private val visibleTextIndices = mutableListOf<Int>()
    private var onlyDiffs = false
    private var hasUnsavedChanges = false

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = if (mode == "text") visibleTextIndices.size else rows.size
        override fun getItem(position: Int): Any =
            if (mode == "text") allTextRows[visibleTextIndices[position]] else rows[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            return if (mode == "text") {
                buildTextDiffRowView(position, convertView)
            } else {
                buildStructuralDiffRowView(position, convertView)
            }
        }
    }

    private fun buildTextDiffRowView(position: Int, convertView: View?): View {
        val d = resources.displayMetrics.density
        val row = allTextRows[visibleTextIndices[position]]
        val rowLayout = (convertView as? LinearLayout) ?: LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        rowLayout.removeAllViews()

        val leftBg = when (row.kind) {
            TextDiffEngine.RowKind.DELETE, TextDiffEngine.RowKind.CHANGE -> Color.parseColor("#FFEBEE")
            TextDiffEngine.RowKind.INSERT -> Color.parseColor("#F5F5F5")
            TextDiffEngine.RowKind.EQUAL -> Color.WHITE
        }
        val rightBg = when (row.kind) {
            TextDiffEngine.RowKind.INSERT, TextDiffEngine.RowKind.CHANGE -> Color.parseColor("#E8F5E9")
            TextDiffEngine.RowKind.DELETE -> Color.parseColor("#F5F5F5")
            TextDiffEngine.RowKind.EQUAL -> Color.WHITE
        }

        val leftTv = makeSideCell(
            lineNo = row.leftLineNo,
            text = row.leftText,
            highlights = row.leftHighlights,
            highlightColor = Color.parseColor("#FFCDD2"),
            bgColor = leftBg,
            d = d
        )
        val divider = View(this).apply {
            setBackgroundColor(Color.parseColor("#E0E0E0"))
            layoutParams = LinearLayout.LayoutParams((1 * d).toInt().coerceAtLeast(1), ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val rightTv = makeSideCell(
            lineNo = row.rightLineNo,
            text = row.rightText,
            highlights = row.rightHighlights,
            highlightColor = Color.parseColor("#C8E6C9"),
            bgColor = rightBg,
            d = d
        )
        rowLayout.addView(leftTv)
        rowLayout.addView(divider)
        rowLayout.addView(rightTv)
        return rowLayout
    }

    private fun makeSideCell(
        lineNo: Int?,
        text: String,
        highlights: List<TextDiffEngine.CharSpan>,
        highlightColor: Int,
        bgColor: Int,
        d: Float
    ): TextView {
        val prefix = lineNo?.let { String.format("%4d ", it) } ?: "     "
        val sb = SpannableStringBuilder(prefix).append(text)
        val offset = prefix.length
        for (span in highlights) {
            val s = (offset + span.start).coerceIn(offset, sb.length)
            val e = (offset + span.end).coerceIn(s, sb.length)
            if (e > s) {
                sb.setSpan(BackgroundColorSpan(highlightColor), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return TextView(this).apply {
            this.text = sb
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#212121"))
            setBackgroundColor(bgColor)
            setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
    }

    private fun buildStructuralDiffRowView(position: Int, convertView: View?): View {
        val d = resources.displayMetrics.density
        val item = rows[position]
        val box = (convertView as? LinearLayout) ?: LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
        }
        box.removeAllViews()
        val bg = when (item.tag) {
            "+" -> Color.parseColor("#E8F5E9")
            "-" -> Color.parseColor("#FFEBEE")
            "~" -> Color.parseColor("#FFF8E1")
            else -> Color.WHITE
        }
        val fg = when (item.tag) {
            "+" -> Color.parseColor("#2E7D32")
            "-" -> Color.parseColor("#C62828")
            "~" -> Color.parseColor("#EF6C00")
            else -> Color.parseColor("#212121")
        }
        box.setBackgroundColor(bg)
        box.addView(TextView(this).apply {
            text = "[${item.tag}] ${item.title}"
            textSize = 13.5f
            typeface = Typeface.MONOSPACE
            setTextColor(fg)
        })
        if (item.detail.isNotEmpty()) {
            box.addView(TextView(this).apply {
                text = item.detail
                textSize = 11.5f
                setTextColor(Color.parseColor("#555555"))
            })
        }
        return box
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#262626")

        mode = intent.getStringExtra(EXTRA_MODE).orEmpty().ifBlank { "text" }
        fileA = File(intent.getStringExtra(EXTRA_FILE_A).orEmpty())
        fileB = File(intent.getStringExtra(EXTRA_FILE_B).orEmpty())
        if (!fileA.isFile || !fileB.isFile) {
            Toast.makeText(this, "对比文件不存在", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#262626"))
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (52 * d).toInt())
        }
        val btnBack = ImageView(this).apply {
            setImageResource(R.drawable.ic_nav_back)
            setColorFilter(Color.WHITE)
            setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            layoutParams = LinearLayout.LayoutParams((36 * d).toInt(), (36 * d).toInt())
            setOnClickListener { finish() }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * d).toInt()
            }
        }
        tvTitle = TextView(this).apply {
            text = when (mode) {
                "dex" -> "DEX 对比"
                "arsc" -> "ARSC 对比"
                else -> "文本对比"
            }
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        tvStats = TextView(this).apply {
            text = "${fileA.name} vs ${fileB.name}"
            textSize = 11f
            setTextColor(Color.parseColor("#CCCCCC"))
        }
        col.addView(tvTitle)
        col.addView(tvStats)
        toolbar.addView(btnBack)
        toolbar.addView(col)

        if (mode == "text") {
            btnDiffOnly = TextView(this).apply {
                text = "仅看差异"
                textSize = 12f
                setTextColor(Color.parseColor("#80CBC4"))
                setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
                setOnClickListener {
                    onlyDiffs = !onlyDiffs
                    text = if (onlyDiffs) "显示全部" else "仅看差异"
                    refreshTextFilter()
                }
            }
            btnSave = TextView(this).apply {
                text = "保存"
                textSize = 12f
                setTextColor(Color.parseColor("#FFD54F"))
                setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
                setOnClickListener { saveMergedFiles() }
            }
            toolbar.addView(btnDiffOnly)
            toolbar.addView(btnSave)
        }

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (3 * d).toInt())
        }

        if (mode == "text") {
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(Color.parseColor("#EEEEEE"))
                setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
            }
            headerRow.addView(TextView(this).apply {
                text = "左侧：${fileA.name}"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#333333"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            headerRow.addView(TextView(this).apply {
                text = "右侧：${fileB.name}"
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#333333"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            root.addView(toolbar)
            root.addView(headerRow)
        } else {
            root.addView(toolbar)
        }

        listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            dividerHeight = 1
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            if (mode == "text") {
                val realIdx = visibleTextIndices.getOrNull(position) ?: return@setOnItemClickListener
                val row = allTextRows[realIdx]
                if (row.kind != TextDiffEngine.RowKind.EQUAL) {
                    showTextMergeDialog(realIdx, row)
                }
            } else {
                val r = rows[position]
                if (r.detail.isNotEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle(r.title)
                        .setMessage(r.detail)
                        .setPositiveButton("确定", null)
                        .show()
                }
            }
        }

        root.addView(progressBar)
        root.addView(listView)
        setContentView(root)

        runCompare(mode, fileA, fileB)
    }

    private fun refreshTextFilter() {
        visibleTextIndices.clear()
        allTextRows.forEachIndexed { idx, r ->
            if (!onlyDiffs || r.kind != TextDiffEngine.RowKind.EQUAL) {
                visibleTextIndices.add(idx)
            }
        }
        val ins = allTextRows.count { it.kind == TextDiffEngine.RowKind.INSERT }
        val del = allTextRows.count { it.kind == TextDiffEngine.RowKind.DELETE }
        val chg = allTextRows.count { it.kind == TextDiffEngine.RowKind.CHANGE }
        val dirtyTag = if (hasUnsavedChanges) " · 未保存" else ""
        tvStats.text = "新增 $ins  删除 $del  修改 $chg$dirtyTag"
        adapter.notifyDataSetChanged()
    }

    private fun showTextMergeDialog(realIdx: Int, row: TextDiffEngine.AlignedDiffRow) {
        val msg = "左侧 (${row.leftLineNo ?: "-"}):\n${row.leftText.ifEmpty { "(空行)" }}\n\n" +
            "右侧 (${row.rightLineNo ?: "-"}):\n${row.rightText.ifEmpty { "(空行)" }}"
        AlertDialog.Builder(this)
            .setTitle("合并该行差异")
            .setMessage(msg)
            .setPositiveButton("左 → 右") { _, _ ->
                if (TextDiffEngine.mergeRowLeftToRight(allTextRows, realIdx)) {
                    hasUnsavedChanges = true
                    refreshTextFilter()
                }
            }
            .setNegativeButton("右 → 左") { _, _ ->
                if (TextDiffEngine.mergeRowRightToLeft(allTextRows, realIdx)) {
                    hasUnsavedChanges = true
                    refreshTextFilter()
                }
            }
            .setNeutralButton("取消", null)
            .show()
    }

    private fun saveMergedFiles() {
        if (!hasUnsavedChanges) {
            Toast.makeText(this, "当前没有待保存的合并修改", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            TextDiffEngine.saveSide(fileA, TextDiffEngine.buildLeftDocument(allTextRows))
            TextDiffEngine.saveSide(fileB, TextDiffEngine.buildRightDocument(allTextRows))
        }.onSuccess {
            hasUnsavedChanges = false
            refreshTextFilter()
            Toast.makeText(this, "已保存合并结果到左右文件", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            Toast.makeText(this, "保存失败：${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun runCompare(mode: String, fileA: File, fileB: File) {
        lifecycleScope.launch {
            if (mode == "text") {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val left = fileA.readText(Charsets.UTF_8)
                        val right = fileB.readText(Charsets.UTF_8)
                        TextDiffEngine.computeDiff(left, right)
                    }
                }
                progressBar.visibility = View.GONE
                res.onSuccess { list ->
                    allTextRows.clear()
                    allTextRows.addAll(list)
                    refreshTextFilter()
                    val diffCount = list.count { it.kind != TextDiffEngine.RowKind.EQUAL }
                    if (diffCount == 0) {
                        Toast.makeText(this@CompareActivity, "两个文件内容完全一致", Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { err ->
                    AlertDialog.Builder(this@CompareActivity)
                        .setTitle("对比失败")
                        .setMessage(err.message ?: "未知错误")
                        .setPositiveButton("返回") { _, _ -> finish() }
                        .show()
                }
                return@launch
            }

            val res = withContext(Dispatchers.IO) {
                runCatching {
                    when (mode) {
                        "dex" -> compareDex(fileA, fileB)
                        "arsc" -> compareArsc(fileA, fileB)
                        else -> emptyList()
                    }
                }
            }
            progressBar.visibility = View.GONE
            res.onSuccess { list ->
                rows.clear()
                rows.addAll(list)
                val add = list.count { it.tag == "+" }
                val del = list.count { it.tag == "-" }
                val mod = list.count { it.tag == "~" }
                tvStats.text = "新增 $add  删除 $del  修改 $mod"
                adapter.notifyDataSetChanged()
                if (list.isEmpty()) {
                    Toast.makeText(this@CompareActivity, "两个文件内容完全一致", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                AlertDialog.Builder(this@CompareActivity)
                    .setTitle("对比失败")
                    .setMessage(err.message ?: "未知错误")
                    .setPositiveButton("返回") { _, _ -> finish() }
                    .show()
            }
        }
    }

    private fun loadDexClassMap(file: File): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        if (file.name.endsWith(".apk", true)) {
            ZipFile(file).use { zip ->
                val en = zip.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    if (!e.isDirectory && e.name.endsWith(".dex", true)) {
                        val dex = DexFileFactory.loadDexEntry(file, e.name, true, Opcodes.getDefault()).dexFile
                        for (c in dex.classes) {
                            val sig = buildString {
                                append(c.superclass).append("|")
                                c.fields.forEach { append(it.name).append(":").append(it.type).append(";") }
                                c.methods.forEach { m ->
                                    append(m.name).append("(").append(m.parameterTypes.joinToString("")).append(")")
                                    append(m.returnType).append("#").append(m.implementation?.instructions?.count() ?: 0).append(";")
                                }
                            }
                            map[c.type] = sig
                        }
                    }
                }
            }
        } else {
            val dex = DexFileFactory.loadDexFile(file, Opcodes.getDefault())
            for (c in dex.classes) {
                val sig = buildString {
                    append(c.superclass).append("|")
                    c.fields.forEach { append(it.name).append(":").append(it.type).append(";") }
                    c.methods.forEach { m ->
                        append(m.name).append("(").append(m.parameterTypes.joinToString("")).append(")")
                        append(m.returnType).append("#").append(m.implementation?.instructions?.count() ?: 0).append(";")
                    }
                }
                map[c.type] = sig
            }
        }
        return map
    }

    private fun compareDex(fileA: File, fileB: File): List<DiffRow> {
        val mapA = loadDexClassMap(fileA)
        val mapB = loadDexClassMap(fileB)
        val out = mutableListOf<DiffRow>()
        for ((cls, sigB) in mapB) {
            val sigA = mapA[cls]
            if (sigA == null) {
                out.add(DiffRow("+", cls))
            } else if (sigA != sigB) {
                out.add(DiffRow("~", cls, "字段或方法签名/指令数发生变化\n旧签名长度: ${sigA.length}\n新签名长度: ${sigB.length}"))
            }
        }
        for (cls in mapA.keys) {
            if (cls !in mapB) {
                out.add(DiffRow("-", cls))
            }
        }
        return out.sortedBy { it.title }
    }

    private fun loadArscMap(file: File): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val table = if (file.name.endsWith(".apk", true)) {
            val m = ApkModule.loadApkFile(file)
            m.tableBlock
        } else {
            TableBlock.load(file)
        }
        if (table != null) {
            for (pkg in table.listPackages()) {
                val iter = pkg.getResources()
                while (iter.hasNext()) {
                    val resEntry = iter.next()
                    val key = "0x%08x %s/%s".format(resEntry.resourceId, resEntry.type, resEntry.name)
                    val v = runCatching {
                        val rv = resEntry.get()?.resValue
                        rv?.valueAsString ?: rv?.data?.let { "0x%08x".format(it) }
                    }.getOrNull().orEmpty()
                    map[key] = v
                }
            }
        }
        return map
    }

    private fun compareArsc(fileA: File, fileB: File): List<DiffRow> {
        val mapA = loadArscMap(fileA)
        val mapB = loadArscMap(fileB)
        val out = mutableListOf<DiffRow>()
        for ((k, vB) in mapB) {
            val vA = mapA[k]
            if (vA == null) {
                out.add(DiffRow("+", k, vB))
            } else if (vA != vB) {
                out.add(DiffRow("~", k, "旧: $vA\n新: $vB"))
            }
        }
        for ((k, vA) in mapA) {
            if (k !in mapB) {
                out.add(DiffRow("-", k, vA))
            }
        }
        return out
    }
}
