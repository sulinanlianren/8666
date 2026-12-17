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
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexAdvancedEngine
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.ui.MtDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 1:1 对齐 MT 管理器 DEX「翻译模式」：
 * - MultiDex 多选加载
 * - 顶部进度计数 0/N
 * - 列表展示可翻译字符串，点击弹出「String XXXX / 翻译后」编辑窗
 * - 菜单：保存、保存到字典、字典管理、过滤、替换、检查、语言、退出
 */
class DexTranslationActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SOURCE_PATH = "extra_source_path"
        const val EXTRA_SELECTED_DEXES = "extra_selected_dexes"
    }

    private data class TransEntry(
        val index: Int,
        val dexName: String,
        val original: String,
        var translated: String = original
    )

    private lateinit var sourceFile: File
    private var selectedDexes: List<String> = emptyList()
    private val decompiler = DecompilerEngine()

    private lateinit var tvProgress: TextView
    private lateinit var listView: ListView

    private val entries = mutableListOf<TransEntry>()
    private val shownEntries = mutableListOf<TransEntry>()
    private val dictionary = linkedMapOf<String, String>()
    private var filterKeyword = ""
    private var onlyUntranslated = false

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = shownEntries.size
        override fun getItem(position: Int): Any = shownEntries[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val d = resources.displayMetrics.density
            val item = shownEntries[position]
            val changed = item.translated != item.original
            val box = (convertView as? LinearLayout) ?: LinearLayout(this@DexTranslationActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            }
            box.removeAllViews()
            box.setBackgroundColor(if (changed) Color.parseColor("#E8F5E9") else Color.WHITE)
            box.addView(TextView(this@DexTranslationActivity).apply {
                text = item.translated
                textSize = 14f
                setTextColor(Color.parseColor("#212121"))
                maxLines = 3
            })
            if (changed) {
                box.addView(TextView(this@DexTranslationActivity).apply {
                    text = "原文：${item.original}"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#388E3C"))
                    maxLines = 2
                })
            }
            return box
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sourceFile = File(intent.getStringExtra(EXTRA_SOURCE_PATH).orEmpty())
        selectedDexes = intent.getStringArrayListExtra(EXTRA_SELECTED_DEXES).orEmpty()
        if (!sourceFile.isFile) {
            Toast.makeText(this, "文件不存在", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        loadDictionary()
        val d = resources.displayMetrics.density
        window.statusBarColor = Color.parseColor("#262626")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F5F5F5"))
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#262626"))
            setPadding((8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt())
        }
        topBar.addView(ImageView(this).apply {
            val sz = (36 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            setImageResource(R.drawable.ic_nav_back)
            setColorFilter(Color.WHITE)
            setOnClickListener { finish() }
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (8 * d).toInt() }
        }
        col.addView(TextView(this).apply {
            text = "翻译模式"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        tvProgress = TextView(this).apply {
            text = "0/0"
            textSize = 12f
            setTextColor(Color.parseColor("#B0BEC5"))
        }
        col.addView(tvProgress)
        topBar.addView(col)

        topBar.addView(TextView(this).apply {
            text = "⋮"
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding((14 * d).toInt(), (6 * d).toInt(), (14 * d).toInt(), (6 * d).toInt())
            setOnClickListener { showMenu(it) }
        })
        root.addView(topBar)

        listView = ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(Color.parseColor("#EEEEEE"))
            dividerHeight = 1
            adapter = this@DexTranslationActivity.adapter
            setOnItemClickListener { _, _, pos, _ ->
                val item = shownEntries.getOrNull(pos) ?: return@setOnItemClickListener
                showEditDialog(item)
            }
        }
        root.addView(listView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        loadStrings()
    }

    private fun loadStrings() {
        val progress = MtDialogs.showProgressDialog(this, "翻译模式", "正在提取 DEX 可翻译字符串...")
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                val dexList = if (selectedDexes.isNotEmpty()) selectedDexes else {
                    if (sourceFile.name.endsWith(".dex", true)) listOf("") else decompiler.listDexFiles(sourceFile)
                }
                val result = mutableListOf<TransEntry>()
                var globalIdx = 0
                for (dex in dexList) {
                    val pool = DexAdvancedEngine.readStringPool(sourceFile, dex.ifBlank { null })
                    for (s in pool) {
                        if (s.isBlank() || s.startsWith("L") && s.endsWith(";")) continue
                        val dictVal = dictionary[s]
                        result.add(TransEntry(globalIdx++, dex, s, dictVal ?: s))
                    }
                }
                result
            }
            progress.dismiss()
            entries.clear()
            entries.addAll(list)
            refreshList()
        }
    }

    private fun refreshList() {
        shownEntries.clear()
        for (e in entries) {
            if (onlyUntranslated && e.translated != e.original) continue
            if (filterKeyword.isNotBlank() && !e.original.contains(filterKeyword, true) && !e.translated.contains(filterKeyword, true)) continue
            shownEntries.add(e)
        }
        val done = entries.count { it.translated != it.original }
        tvProgress.text = "$done/${entries.size}"
        adapter.notifyDataSetChanged()
    }

    private fun showEditDialog(entry: TransEntry) {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
        }
        box.addView(TextView(this).apply {
            text = entry.original
            textSize = 13.5f
            setTextColor(Color.parseColor("#424242"))
            setPadding(0, 0, 0, (10 * d).toInt())
        })
        box.addView(TextView(this).apply {
            text = "翻译后"
            textSize = 12f
            setTextColor(Color.parseColor("#757575"))
        })
        val et = EditText(this).apply { setText(entry.translated) }
        box.addView(et)
        AlertDialog.Builder(this)
            .setTitle("String ${entry.index}")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val nv = et.text.toString()
                val warn = com.shadiao.manager.decompiler.TranslationAssistEngine.validatePlaceholders(entry.original, nv)
                if (warn != null) Toast.makeText(this, "⚠️ $warn", Toast.LENGTH_LONG).show()
                entry.translated = nv
                refreshList()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        listOf("保存", "保存到字典", "字典管理", "过滤", "替换", "检查", "语言", "AI/词典一键翻译", "占位符校验", "退出").forEach { popup.menu.add(it) }
        popup.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                "保存" -> saveTranslationsToApk()
                "AI/词典一键翻译" -> {
                    var cnt = 0
                    entries.forEach { e ->
                        if (e.translated == e.original) {
                            val zh = com.shadiao.manager.decompiler.TranslationAssistEngine.offlineTranslate(e.original)
                            if (zh != null) { e.translated = zh; cnt++ }
                        }
                    }
                    refreshList()
                    Toast.makeText(this, "离线词典已自动补全 $cnt 条", Toast.LENGTH_SHORT).show()
                }
                "占位符校验" -> {
                    val issues = entries.filter { it.translated != it.original }.mapNotNull { e ->
                        val w = com.shadiao.manager.decompiler.TranslationAssistEngine.validatePlaceholders(e.original, e.translated)
                        if (w != null) "[${e.index}] $w" else null
                    }
                    AlertDialog.Builder(this)
                        .setTitle("占位符校验 (${issues.size} 处异常)")
                        .setMessage(if (issues.isEmpty()) "所有已修改条目占位符一致！" else issues.take(30).joinToString("\n"))
                        .setPositiveButton("确定", null)
                        .show()
                }
                "保存到字典" -> {
                    var count = 0
                    entries.filter { it.translated != it.original }.forEach {
                        dictionary[it.original] = it.translated
                        count++
                    }
                    persistDictionary()
                    Toast.makeText(this, "已保存 $count 条到翻译字典", Toast.LENGTH_SHORT).show()
                }
                "字典管理" -> {
                    val items = dictionary.entries.map { "${it.key} -> ${it.value}" }.toTypedArray()
                    if (items.isEmpty()) {
                        Toast.makeText(this, "字典为空", Toast.LENGTH_SHORT).show()
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("字典管理 (${items.size} 条)")
                            .setItems(items, null)
                            .setNeutralButton("清空字典") { _, _ ->
                                dictionary.clear()
                                persistDictionary()
                                Toast.makeText(this, "已清空字典", Toast.LENGTH_SHORT).show()
                            }
                            .setNegativeButton("关闭", null)
                            .show()
                    }
                }
                "过滤" -> {
                    val et = EditText(this).apply { setText(filterKeyword); hint = "输入关键字（留空显示全部）" }
                    AlertDialog.Builder(this).setTitle("过滤").setView(et)
                        .setPositiveButton("确定") { _, _ -> filterKeyword = et.text.toString(); refreshList() }
                        .setNeutralButton(if (onlyUntranslated) "显示全部" else "仅看未翻译") { _, _ ->
                            onlyUntranslated = !onlyUntranslated
                            refreshList()
                        }
                        .setNegativeButton("取消", null).show()
                }
                "替换" -> {
                    val d = resources.displayMetrics.density
                    val box = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
                    }
                    val etFind = EditText(this).apply { hint = "查找" }
                    val etRepl = EditText(this).apply { hint = "替换为" }
                    box.addView(etFind); box.addView(etRepl)
                    AlertDialog.Builder(this).setTitle("替换").setView(box)
                        .setPositiveButton("确定") { _, _ ->
                            val f = etFind.text.toString()
                            val r = etRepl.text.toString()
                            if (f.isNotEmpty()) {
                                var n = 0
                                shownEntries.forEach { e ->
                                    if (e.translated.contains(f)) { e.translated = e.translated.replace(f, r); n++ }
                                }
                                refreshList()
                                Toast.makeText(this, "已替换 $n 条", Toast.LENGTH_SHORT).show()
                            }
                        }.setNegativeButton("取消", null).show()
                }
                "检查" -> {
                    val phRegex = Regex("%[sdfox]|%\\d+\\$[sdfox]")
                    val issues = entries.filter { it.translated != it.original }.filter { e ->
                        phRegex.findAll(e.original).map { it.value }.toList() !=
                            phRegex.findAll(e.translated).map { it.value }.toList()
                    }
                    AlertDialog.Builder(this)
                        .setTitle("占位符检查")
                        .setMessage(if (issues.isEmpty()) "未发现 %s / %d 占位符异常！" else "发现 ${issues.size} 条占位符不一致：\n" + issues.take(10).joinToString("\n") { "${it.original} -> ${it.translated}" })
                        .setPositiveButton("确定", null)
                        .show()
                }
                "语言" -> {
                    val opts = arrayOf("全部文本", "仅看英文词条", "仅看已修改")
                    AlertDialog.Builder(this).setTitle("语言筛选").setItems(opts) { _, which ->
                        onlyUntranslated = false
                        filterKeyword = ""
                        when (which) {
                            1 -> {
                                shownEntries.clear()
                                shownEntries.addAll(entries.filter { it.original.any { ch -> ch in 'A'..'Z' || ch in 'a'..'z' } })
                                adapter.notifyDataSetChanged()
                            }
                            2 -> {
                                shownEntries.clear()
                                shownEntries.addAll(entries.filter { it.translated != it.original })
                                adapter.notifyDataSetChanged()
                            }
                            else -> refreshList()
                        }
                    }.show()
                }
                "退出" -> finish()
            }
            true
        }
        popup.show()
    }

    private fun saveTranslationsToApk() {
        val modified = entries.filter { it.translated != it.original }
        if (modified.isEmpty()) {
            Toast.makeText(this, "没有修改任何翻译", Toast.LENGTH_SHORT).show()
            return
        }
        val progress = MtDialogs.showProgressDialog(this, "保存翻译", "正在写回 ${modified.size} 条翻译...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val map = modified.associate { it.original to it.translated }
                    if (sourceFile.name.endsWith(".dex", true)) {
                        val tmp = File(cacheDir, "trans_${System.currentTimeMillis()}.dex")
                        DexAdvancedEngine.rewriteDexStrings(sourceFile, null, map, tmp)
                        tmp.copyTo(sourceFile, overwrite = true)
                        tmp.delete()
                        sourceFile.absolutePath
                    } else {
                        ApkBackupManager(filesDir).backupBeforeModify(sourceFile)
                        val dexList = if (selectedDexes.isNotEmpty()) selectedDexes else decompiler.listDexFiles(sourceFile)
                        val replacements = linkedMapOf<String, File>()
                        for (dex in dexList) {
                            val outDex = File(cacheDir, "trans_${dex.replace("/", "_")}_${System.currentTimeMillis()}.dex")
                            DexAdvancedEngine.rewriteDexStrings(sourceFile, dex, map, outDex)
                            replacements[dex] = outDex
                        }
                        val outApk = File(sourceFile.parentFile ?: filesDir, "${sourceFile.nameWithoutExtension}_translated.apk")
                        val repacker = ApkRepacker()
                        repacker.openBundledKeystore(this@DexTranslationActivity).use { ks ->
                            repacker.repackAndSign(sourceFile, outApk, replacements, ks)
                        }
                        replacements.values.forEach { it.delete() }
                        outApk.absolutePath
                    }
                }
            }
            progress.dismiss()
            res.onSuccess { path ->
                Toast.makeText(this@DexTranslationActivity, "翻译已保存：$path", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(this@DexTranslationActivity, "保存失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun loadDictionary() {
        val sp = getSharedPreferences("dex_trans_dict", MODE_PRIVATE)
        sp.all.forEach { (k, v) -> if (v is String) dictionary[k] = v }
    }

    private fun persistDictionary() {
        val ed = getSharedPreferences("dex_trans_dict", MODE_PRIVATE).edit().clear()
        dictionary.forEach { (k, v) -> ed.putString(k, v) }
        ed.apply()
    }
}
