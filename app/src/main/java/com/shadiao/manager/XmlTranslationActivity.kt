package com.shadiao.manager

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.value.ValueType
import com.shadiao.manager.repacker.ApkInstaller
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.settings.AppRuntimeLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class XmlTranslationActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_APK_PATH = "extra_apk_path"
        const val EXTRA_OUTPUT_DIR = "extra_output_dir"
        private val TARGET_ATTRS = setOf(
            "android:text",
            "android:hint",
            "android:title",
            "android:label",
            "android:summary",
            "android:prompt",
            "path"
        )
    }

    data class TranslationEntry(
        val relPath: String,
        val elementIndex: Int,
        val attrName: String,
        val originalText: String,
        var translatedText: String,
        val isModified: Boolean = false
    )

    private lateinit var tvProgress: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var loadingView: View
    private lateinit var emptyView: TextView
    private lateinit var listView: ListView
    private lateinit var apkFile: File
    private lateinit var outputDir: File

    private val allEntries = mutableListOf<TranslationEntry>()
    private val visibleEntries = mutableListOf<TranslationEntry>()
    private val hiddenLangSuffixes = mutableSetOf<String>()
    private var filterQuery = ""

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = visibleEntries.size
        override fun getItem(position: Int): Any = visibleEntries[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val d = resources.displayMetrics.density
            val item = visibleEntries[position]
            val container = (convertView as? LinearLayout) ?: LinearLayout(this@XmlTranslationActivity).apply {
                orientation = LinearLayout.VERTICAL
            }
            container.removeAllViews()

            val header = TextView(this@XmlTranslationActivity).apply {
                text = "${item.relPath}  (${item.attrName})"
                textSize = 11.5f
                setTextColor(Color.parseColor("#555555"))
                setBackgroundColor(Color.parseColor("#E6E6E6"))
                setPadding((14 * d).toInt(), (5 * d).toInt(), (14 * d).toInt(), (5 * d).toInt())
            }
            val body = TextView(this@XmlTranslationActivity).apply {
                text = item.translatedText
                textSize = 14f
                setTextColor(if (item.isModified) Color.parseColor("#1976D2") else Color.parseColor("#222222"))
                setBackgroundColor(Color.WHITE)
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            }
            container.addView(header)
            container.addView(body)
            return container
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_xml_translation)
        window.statusBarColor = Color.parseColor("#262626")

        apkFile = File(intent.getStringExtra(EXTRA_APK_PATH).orEmpty())
        outputDir = File(intent.getStringExtra(EXTRA_OUTPUT_DIR).orEmpty())

        tvProgress = findViewById(R.id.tvTrProgress)
        progressBar = findViewById(R.id.trProgressBar)
        loadingView = findViewById(R.id.trLoadingView)
        emptyView = findViewById(R.id.tvTrEmpty)
        listView = findViewById(R.id.lvTranslationRows)
        listView.adapter = adapter

        findViewById<ImageView>(R.id.btnTrBack).setOnClickListener { finish() }
        findViewById<ImageView>(R.id.btnTrMore).setOnClickListener { showMoreMenu(it) }
        listView.setOnItemClickListener { _, _, position, _ ->
            showEditEntryDialog(visibleEntries[position])
        }

        loadXmlEntriesInMemory()
    }

    private fun loadXmlEntriesInMemory() {
        progressBar.visibility = View.VISIBLE
        loadingView.visibility = View.VISIBLE
        emptyView.visibility = View.GONE
        val t0 = System.currentTimeMillis()
        AppRuntimeLogger.i("XmlTranslation", "开始加载 XML 翻译模式: ${apkFile.absolutePath} (exists=${apkFile.isFile}, size=${apkFile.length()})")

        val task = com.shadiao.manager.tools.BackgroundTaskCenter.startTask("XML 翻译提取：${apkFile.name}")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    require(apkFile.isFile) { "APK 文件不存在: ${apkFile.absolutePath}" }
                    val list = mutableListOf<TranslationEntry>()
                    val module = ApkModule.loadApkFile(apkFile)
                    try {
                        val resFiles = module.listResFiles().sortedBy { it.filePath }
                        for (rf in resFiles) {
                            val path = rf.filePath
                            if (!rf.isBinaryXml) continue
                            if (!path.startsWith("res/layout") &&
                                !path.startsWith("res/menu") &&
                                !path.startsWith("res/xml")
                            ) {
                                continue
                            }
                            val doc = rf.resXmlDocument ?: continue
                            var elIndex = 0
                            val it = doc.recursiveElements()
                            while (it.hasNext()) {
                                val el = it.next()
                                val ait = el.attributes
                                while (ait.hasNext()) {
                                    val attr = ait.next()
                                    if (attr.valueType == ValueType.STRING) {
                                        val attrName = attr.getName(true)
                                        if (attrName in TARGET_ATTRS) {
                                            val valStr = attr.valueAsString.orEmpty()
                                            if (valStr.isNotBlank()) {
                                                list.add(
                                                    TranslationEntry(
                                                        relPath = path,
                                                        elementIndex = elIndex,
                                                        attrName = attrName,
                                                        originalText = valStr,
                                                        translatedText = valStr
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                                elIndex++
                            }
                        }
                    } finally {
                        module.close()
                    }
                    list
                }
            }
            progressBar.visibility = View.GONE
            loadingView.visibility = View.GONE
            res.onSuccess { entries ->
                com.shadiao.manager.tools.BackgroundTaskCenter.completeTask(task.id, true, "共提取 ${entries.size} 条可翻译内容")
                AppRuntimeLogger.i("XmlTranslation", "加载完成: 共 ${entries.size} 条，耗时 ${System.currentTimeMillis() - t0}ms")
                allEntries.clear()
                allEntries.addAll(entries)
                applyFilterAndRefresh()
            }.onFailure { err ->
                com.shadiao.manager.tools.BackgroundTaskCenter.completeTask(task.id, false, err.message ?: "XML 解码失败", null, err.stackTraceToString())
                AppRuntimeLogger.e("XmlTranslation", "XML 解码失败", err)
                emptyView.visibility = View.VISIBLE
                emptyView.text = "XML 解码失败：${err.message}"
                AlertDialog.Builder(this@XmlTranslationActivity)
                    .setTitle("XML 解码失败")
                    .setMessage(err.message ?: "未知错误")
                    .setPositiveButton("返回") { _, _ -> finish() }
                    .show()
            }
        }
    }

    private fun applyFilterAndRefresh() {
        val q = filterQuery.trim().lowercase()
        visibleEntries.clear()
        allEntries.forEach { e ->
            val langHidden = hiddenLangSuffixes.any { suffix -> e.relPath.contains("/layout-$suffix") }
            if (!langHidden && (q.isEmpty() || e.originalText.lowercase().contains(q) ||
                    e.translatedText.lowercase().contains(q) || e.relPath.lowercase().contains(q))
            ) {
                visibleEntries.add(e)
            }
        }
        val modifiedCount = allEntries.count { it.isModified }
        tvProgress.text = "$modifiedCount/${visibleEntries.size}"
        emptyView.visibility = if (visibleEntries.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun showEditEntryDialog(entry: TranslationEntry) {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), (4 * d).toInt())
        }
        val tvOrig = TextView(this).apply {
            text = entry.originalText
            textSize = 14f
            setTextColor(Color.parseColor("#333333"))
            setPadding(0, 0, 0, (10 * d).toInt())
        }
        val tvLabel = TextView(this).apply {
            text = "翻译后"
            textSize = 12f
            setTextColor(Color.parseColor("#666666"))
        }
        val input = EditText(this).apply {
            setText(entry.translatedText)
            setSelection(0, entry.translatedText.length)
        }
        box.addView(tvOrig)
        box.addView(tvLabel)
        box.addView(input)

        AlertDialog.Builder(this)
            .setTitle("${entry.relPath.substringAfterLast('/')} (${entry.attrName})")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                val newVal = input.text?.toString().orEmpty()
                val warn = com.shadiao.manager.decompiler.TranslationAssistEngine.validatePlaceholders(entry.originalText, newVal)
                if (warn != null) Toast.makeText(this, "⚠️ $warn", Toast.LENGTH_LONG).show()
                val idx = allEntries.indexOf(entry)
                if (idx >= 0) {
                    allEntries[idx] = entry.copy(
                        translatedText = newVal,
                        isModified = newVal != entry.originalText
                    )
                    applyFilterAndRefresh()
                }
            }
            .show()
    }

    private fun runPlaceholderCheckXml() {
        val issues = allEntries.filter { it.isModified }.mapNotNull { e ->
            val w = com.shadiao.manager.decompiler.TranslationAssistEngine.validatePlaceholders(e.originalText, e.translatedText)
            if (w != null) "${e.relPath.substringAfterLast('/')}: $w" else null
        }
        AlertDialog.Builder(this)
            .setTitle("占位符校验结果 (${issues.size} 处异常)")
            .setMessage(if (issues.isEmpty()) "所有已修改条目占位符完全一致！" else issues.take(30).joinToString("\n"))
            .setPositiveButton("确定", null)
            .show()
    }

    private fun showAssistTranslateDialogXml() {
        val opts = arrayOf("离线逆向词典自动补全", "在线 AI 接口批量翻译（前 20 条未译）")
        AlertDialog.Builder(this)
            .setTitle("翻译辅助 (#A6)")
            .setItems(opts) { _, which ->
                if (which == 0) {
                    var cnt = 0
                    allEntries.forEachIndexed { idx, e ->
                        if (!e.isModified) {
                            val zh = com.shadiao.manager.decompiler.TranslationAssistEngine.offlineTranslate(e.originalText)
                            if (zh != null) {
                                allEntries[idx] = e.copy(translatedText = zh, isModified = true)
                                cnt++
                            }
                        }
                    }
                    applyFilterAndRefresh()
                    Toast.makeText(this, "离线词典已自动翻译 $cnt 条", Toast.LENGTH_SHORT).show()
                } else {
                    val prefs = getSharedPreferences("ai_trans_prefs", MODE_PRIVATE)
                    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 20, 40, 10) }
                    val etEp = EditText(this).apply { hint = "接口地址"; setText(prefs.getString("endpoint", "https://api.openai.com/v1/chat/completions")) }
                    val etKey = EditText(this).apply { hint = "API Key"; setText(prefs.getString("key", "")) }
                    val etModel = EditText(this).apply { hint = "模型"; setText(prefs.getString("model", "gpt-4o-mini")) }
                    box.addView(etEp); box.addView(etKey); box.addView(etModel)
                    AlertDialog.Builder(this)
                        .setTitle("配置在线 AI 翻译")
                        .setView(box)
                        .setPositiveButton("开始翻译") { _, _ ->
                            val ep = etEp.text.toString().trim()
                            val key = etKey.text.toString().trim()
                            val model = etModel.text.toString().trim()
                            prefs.edit().putString("endpoint", ep).putString("key", key).putString("model", model).apply()
                            val targets = allEntries.withIndex().filter { !it.value.isModified }.take(20)
                            if (targets.isEmpty()) return@setPositiveButton
                            lifecycleScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        com.shadiao.manager.decompiler.TranslationAssistEngine.onlineTranslateBatch(
                                            targets.map { it.value.originalText }, ep, key, model
                                        )
                                    }
                                }
                                res.onSuccess { translated ->
                                    targets.forEachIndexed { i, indexed ->
                                        val t = translated.getOrNull(i) ?: return@forEachIndexed
                                        allEntries[indexed.index] = indexed.value.copy(translatedText = t, isModified = t != indexed.value.originalText)
                                    }
                                    applyFilterAndRefresh()
                                    Toast.makeText(this@XmlTranslationActivity, "AI 已翻译 ${targets.size} 条", Toast.LENGTH_SHORT).show()
                                }.onFailure { err ->
                                    Toast.makeText(this@XmlTranslationActivity, "翻译失败：${err.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            .show()
    }

    private fun showMoreMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val items = listOf("保存", "保存并字典", "过滤", "替换", "语言", "AI/词典一键翻译", "占位符校验", "退出")
        items.forEachIndexed { idx, title -> popup.menu.add(0, idx, idx, title) }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                0, 1 -> saveAndBuildApk()
                2 -> showFilterDialog()
                3 -> showBatchReplaceInTranslation()
                4 -> showHideLanguagesDialog()
                5 -> showAssistTranslateDialogXml()
                6 -> runPlaceholderCheckXml()
                7 -> finish()
            }
            true
        }
        popup.show()
    }

    private fun showFilterDialog() {
        val input = EditText(this).apply { setText(filterQuery); hint = "输入关键词过滤" }
        AlertDialog.Builder(this)
            .setTitle("过滤")
            .setView(input)
            .setNeutralButton("清除") { _, _ -> filterQuery = ""; applyFilterAndRefresh() }
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                filterQuery = input.text?.toString().orEmpty()
                applyFilterAndRefresh()
            }
            .show()
    }

    private fun showBatchReplaceInTranslation() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 16, 40, 8) }
        val find = EditText(this).apply { hint = "查找" }
        val repl = EditText(this).apply { hint = "替换为" }
        box.addView(find)
        box.addView(repl)
        AlertDialog.Builder(this)
            .setTitle("替换")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                val f = find.text?.toString().orEmpty()
                val r = repl.text?.toString().orEmpty()
                if (f.isEmpty()) return@setPositiveButton
                var count = 0
                for (i in allEntries.indices) {
                    val e = allEntries[i]
                    if (e.translatedText.contains(f)) {
                        val nv = e.translatedText.replace(f, r)
                        allEntries[i] = e.copy(translatedText = nv, isModified = nv != e.originalText)
                        count++
                    }
                }
                applyFilterAndRefresh()
                Toast.makeText(this, "已替换 $count 条", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showHideLanguagesDialog() {
        val langs = listOf(
            "en" to "英语", "ja" to "日语", "ko" to "韩语",
            "zh" to "中文", "ar" to "阿拉伯语", "de" to "德语",
            "es" to "西班牙语", "fr" to "法语"
        )
        val labels = langs.map { it.second }.toTypedArray()
        val checked = BooleanArray(langs.size) { langs[it].first in hiddenLangSuffixes }
        AlertDialog.Builder(this)
            .setTitle("选择要隐藏的语言")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setNeutralButton("反选") { _, _ ->
                for (i in checked.indices) checked[i] = !checked[i]
                hiddenLangSuffixes.clear()
                langs.forEachIndexed { i, pair -> if (checked[i]) hiddenLangSuffixes.add(pair.first) }
                applyFilterAndRefresh()
            }
            .setPositiveButton("关闭") { _, _ ->
                hiddenLangSuffixes.clear()
                langs.forEachIndexed { i, pair -> if (checked[i]) hiddenLangSuffixes.add(pair.first) }
                applyFilterAndRefresh()
            }
            .show()
    }

    private fun saveAndBuildApk() {
        val modified = allEntries.filter { it.isModified }
        if (modified.isEmpty()) {
            Toast.makeText(this, "尚未修改任何条目", Toast.LENGTH_SHORT).show()
            return
        }
        progressBar.visibility = View.VISIBLE
        val progress = com.shadiao.manager.ui.MtDialogs.showProgressDialog(this, "保存 XML 翻译：${apkFile.name}", "正在写回翻译并重打包签名...")
        val t0 = System.currentTimeMillis()
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val byFile = modified.groupBy { it.relPath }
                    val unsigned = File(cacheDir, "tr_build_${System.currentTimeMillis()}.apk")
                    val module = ApkModule.loadApkFile(apkFile)
                    try {
                        for (rf in module.listResFiles()) {
                            val edits = byFile[rf.filePath] ?: continue
                            val doc = rf.resXmlDocument ?: continue
                            val editMap = edits.groupBy { it.elementIndex }
                            var elIndex = 0
                            val it = doc.recursiveElements()
                            while (it.hasNext()) {
                                val el = it.next()
                                val elEdits = editMap[elIndex]
                                if (elEdits != null) {
                                    val ait = el.attributes
                                    while (ait.hasNext()) {
                                        val attr = ait.next()
                                        val attrName = attr.getName(true)
                                        val match = elEdits.firstOrNull { it.attrName == attrName }
                                        if (match != null) {
                                            attr.setValueAsString(match.translatedText)
                                        }
                                    }
                                }
                                elIndex++
                            }
                            doc.refreshFull()
                        }
                        module.writeApk(unsigned)
                    } finally {
                        module.close()
                    }
                    outputDir.mkdirs()
                    val outApk = File(outputDir, "${apkFile.nameWithoutExtension}_translated.apk")
                    val repacker = ApkRepacker()
                    repacker.openBundledKeystore(this@XmlTranslationActivity).use { ks ->
                        repacker.repackAndSign(unsigned, outApk, emptyMap(), ks)
                    }
                    unsigned.delete()
                    AppRuntimeLogger.i("XmlTranslation", "保存并重打包完成: ${outApk.name}, 修改=${modified.size}条, 耗时 ${System.currentTimeMillis() - t0}ms")
                    outApk
                }
            }
            progressBar.visibility = View.GONE
            res.onSuccess { outApk ->
                progress.finish(true, "翻译 APK 已生成：${outApk.name}", outApk)
                AlertDialog.Builder(this@XmlTranslationActivity)
                    .setTitle("翻译 APK 已生成")
                    .setMessage("输出：${outApk.absolutePath}")
                    .setPositiveButton("安装") { _, _ -> ApkInstaller.installApk(this@XmlTranslationActivity, outApk) }
                    .setNegativeButton("关闭", null)
                    .show()
            }.onFailure { err ->
                progress.finish(false, err.message ?: "保存翻译失败", null, err.stackTraceToString())
                AppRuntimeLogger.e("XmlTranslation", "保存翻译 APK 失败", err)
                AlertDialog.Builder(this@XmlTranslationActivity)
                    .setTitle("保存失败")
                    .setMessage(err.message ?: "未知错误")
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
    }
}
