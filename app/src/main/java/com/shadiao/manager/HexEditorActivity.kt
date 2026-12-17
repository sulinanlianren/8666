package com.shadiao.manager

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class HexEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FILE_PATH = "extra_file_path"
        private const val BYTES_PER_ROW = 16
        private const val MAX_EDITABLE_BYTES = 8 * 1024 * 1024
    }

    private lateinit var targetFile: File
    private lateinit var bytes: ByteArray
    private var modified = false

    private lateinit var tvTitle: TextView
    private lateinit var tvSub: TextView
    private lateinit var listView: ListView

    private val rowCount: Int
        get() = if (bytes.isEmpty()) 0 else (bytes.size + BYTES_PER_ROW - 1) / BYTES_PER_ROW

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = rowCount
        override fun getItem(position: Int): Any = position
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val d = resources.displayMetrics.density
            val tv = (convertView as? TextView) ?: TextView(this@HexEditorActivity).apply {
                typeface = Typeface.MONOSPACE
                textSize = 11.5f
                setTextColor(Color.parseColor("#212121"))
                setPadding((10 * d).toInt(), (5 * d).toInt(), (10 * d).toInt(), (5 * d).toInt())
            }
            val start = position * BYTES_PER_ROW
            val end = minOf(start + BYTES_PER_ROW, bytes.size)
            val hexPart = StringBuilder()
            val asciiPart = StringBuilder()
            for (i in start until end) {
                val b = bytes[i].toInt() and 0xff
                hexPart.append("%02X ".format(b))
                asciiPart.append(if (b in 32..126) b.toChar() else '.')
            }
            while (hexPart.length < BYTES_PER_ROW * 3) hexPart.append(' ')
            tv.text = String.format("%08X  %s %s", start, hexPart.toString(), asciiPart.toString())
            tv.setBackgroundColor(if (position % 2 == 0) Color.WHITE else Color.parseColor("#FAFAFA"))
            return tv
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#262626")

        targetFile = File(intent.getStringExtra(EXTRA_FILE_PATH).orEmpty())
        if (!targetFile.isFile) {
            Toast.makeText(this, "文件不存在", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        if (targetFile.length() > MAX_EDITABLE_BYTES) {
            Toast.makeText(this, "文件超过 8MB，暂不支持直接全量加载编辑", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        bytes = targetFile.readBytes()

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
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * d).toInt()
            }
        }
        tvTitle = TextView(this).apply {
            text = "Hex 编辑器 - ${targetFile.name}"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        tvSub = TextView(this).apply {
            text = "${bytes.size} 字节"
            textSize = 11f
            setTextColor(Color.parseColor("#CCCCCC"))
        }
        titleCol.addView(tvTitle)
        titleCol.addView(tvSub)

        val btnSearch = ImageView(this).apply {
            setImageResource(R.drawable.ic_drawer_search)
            setColorFilter(Color.WHITE)
            setPadding((7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt())
            layoutParams = LinearLayout.LayoutParams((36 * d).toInt(), (36 * d).toInt())
            setOnClickListener { showSearchDialog() }
        }
        val btnSave = TextView(this).apply {
            text = "保存"
            textSize = 14f
            setTextColor(Color.parseColor("#64B5F6"))
            setTypeface(null, Typeface.BOLD)
            setPadding((10 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            setOnClickListener { saveFile() }
        }

        toolbar.addView(btnBack)
        toolbar.addView(titleCol)
        toolbar.addView(btnSearch)
        toolbar.addView(btnSave)

        listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            dividerHeight = 0
        }
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            showEditRowDialog(position)
        }

        root.addView(toolbar)
        root.addView(listView)
        setContentView(root)
    }

    private fun showEditRowDialog(row: Int) {
        val start = row * BYTES_PER_ROW
        val end = minOf(start + BYTES_PER_ROW, bytes.size)
        val hexStr = (start until end).joinToString(" ") { "%02X".format(bytes[it].toInt() and 0xff) }
        val input = EditText(this).apply {
            setText(hexStr)
            typeface = Typeface.MONOSPACE
            hint = "输入十六进制字节，空格分隔"
        }
        AlertDialog.Builder(this)
            .setTitle("编辑偏移 0x%08X".format(start))
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                val tokens = input.text.toString().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                val newBytes = runCatching {
                    tokens.map { it.toInt(16).and(0xff).toByte() }
                }.getOrElse {
                    Toast.makeText(this, "十六进制格式错误", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val count = minOf(newBytes.size, end - start)
                for (i in 0 until count) {
                    bytes[start + i] = newBytes[i]
                }
                modified = true
                tvSub.text = "${bytes.size} 字节 (已修改)"
                adapter.notifyDataSetChanged()
            }
            .show()
    }

    private fun showSearchDialog() {
        val input = EditText(this).apply { hint = "输入文本或十六进制（如 50 4B 03 04）" }
        AlertDialog.Builder(this)
            .setTitle("Hex 搜索")
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("搜索文本") { _, _ ->
                val needle = input.text.toString().toByteArray(Charsets.UTF_8)
                jumpToMatch(needle)
            }
            .setNeutralButton("搜索 Hex") { _, _ ->
                val needle = runCatching {
                    input.text.toString().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                        .map { it.toInt(16).and(0xff).toByte() }.toByteArray()
                }.getOrNull()
                if (needle == null || needle.isEmpty()) {
                    Toast.makeText(this, "十六进制格式无效", Toast.LENGTH_SHORT).show()
                } else {
                    jumpToMatch(needle)
                }
            }
            .show()
    }

    private fun jumpToMatch(needle: ByteArray) {
        if (needle.isEmpty()) return
        for (i in 0..(bytes.size - needle.size)) {
            var ok = true
            for (j in needle.indices) {
                if (bytes[i + j] != needle[j]) {
                    ok = false
                    break
                }
            }
            if (ok) {
                val row = i / BYTES_PER_ROW
                listView.setSelection(row)
                Toast.makeText(this, "命中偏移 0x%08X".format(i), Toast.LENGTH_SHORT).show()
                return
            }
        }
        Toast.makeText(this, "未找到匹配字节", Toast.LENGTH_SHORT).show()
    }

    private fun saveFile() {
        runCatching {
            targetFile.writeBytes(bytes)
            modified = false
            tvSub.text = "${bytes.size} 字节 (已保存)"
            Toast.makeText(this, "已保存到 ${targetFile.name}", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "保存失败：${it.message}", Toast.LENGTH_LONG).show()
        }
    }
}
