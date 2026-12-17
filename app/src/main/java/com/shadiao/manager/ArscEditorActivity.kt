package com.shadiao.manager

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.TableBlock
import com.shadiao.manager.tools.SdNativeEngine
import com.reandroid.arsc.value.ValueType
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkInstaller
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.ui.MtDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 1:1 对齐 MT 管理器「Arsc 编辑器」：
 * - 首页：字符常量池、搜索资源值（字符串/整数/十六进制）、ID定位资源、包名列表
 * - 包名 -> 资源类型列表（7F01 anim .. 7F14 style）
 * - 类型 -> 条目列表（0000 ...），右上菜单：保存、添加、过滤、退出
 * - 条目编辑窗：11 种资源类型下拉框（文本 Str、引用 Ref、属性 Attr、颜色 Color、整数 Dec、整数 Hex、布尔 Bool、小数 Float、尺寸 Dimen、分数 Frac、动态引用）+ 内容编辑
 */
class ArscEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_APK_PATH = "extra_apk_path"
        const val EXTRA_OUTPUT_DIR = "extra_output_dir"
    }

    private enum class Screen {
        ROOT, STRING_POOL, TYPE_LIST, ENTRY_LIST, SEARCH_RESULTS
    }

    data class ArscItem(
        val packageName: String,
        val resourceId: Int,
        val resourceIdHex: String,
        val typeIdHex: String,
        val entryIdHex: String,
        val typeName: String,
        val name: String,
        var valuePreview: String,
        var valueType: ValueType?,
        val editable: Boolean
    )

    private data class UiRow(
        val leftTag: String,
        val title: String,
        val subtitle: String = "",
        val payload: Any? = null
    )

    private lateinit var apkFile: File
    private lateinit var outputDir: File
    private lateinit var tvTitle: TextView
    private lateinit var tvSub: TextView
    private lateinit var listView: ListView

    private var screen: Screen = Screen.ROOT
    private var activePackage: String = ""
    private var activeTypeName: String = ""
    private var stringFilter: String = ""
    private var entryFilter: String = ""

    private val packageNames = mutableListOf<String>()
    private val allItems = mutableListOf<ArscItem>()
    private val arscStringPool = mutableListOf<String>()
    private val stringPoolEdits = linkedMapOf<Int, String>()
    private val entryValueEdits = linkedMapOf<Int, Pair<String, ValueType?>>()
    private val searchHits = mutableListOf<ArscItem>()
    private val rows = mutableListOf<UiRow>()

    private val typeOptions = listOf(
        "文本 (Str)" to ValueType.STRING,
        "引用 (Ref)" to ValueType.REFERENCE,
        "属性 (Attr)" to ValueType.ATTRIBUTE,
        "颜色 (Color)" to ValueType.COLOR_ARGB8,
        "整数 (Dec)" to ValueType.DEC,
        "整数 (Hex)" to ValueType.HEX,
        "布尔 (Bool)" to ValueType.BOOLEAN,
        "小数 (Float)" to ValueType.FLOAT,
        "尺寸 (Dimen)" to ValueType.DIMENSION,
        "分数 (Frac)" to ValueType.FRACTION,
        "动态引用" to ValueType.DYNAMIC_REFERENCE
    )

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val d = resources.displayMetrics.density
            val item = rows[position]
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@ArscEditorActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * d).toInt(), (11 * d).toInt(), (14 * d).toInt(), (11 * d).toInt())
                setBackgroundColor(Color.WHITE)
            }
            row.removeAllViews()

            if (item.leftTag.isNotEmpty()) {
                row.addView(TextView(this@ArscEditorActivity).apply {
                    text = item.leftTag
                    textSize = 13f
                    typeface = Typeface.MONOSPACE
                    setTextColor(Color.parseColor("#616161"))
                    setPadding(0, 0, (12 * d).toInt(), 0)
                })
            }

            val col = LinearLayout(this@ArscEditorActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this@ArscEditorActivity).apply {
                text = item.title
                textSize = 14.5f
                setTextColor(Color.parseColor("#212121"))
                maxLines = 2
            })
            if (item.subtitle.isNotEmpty()) {
                col.addView(TextView(this@ArscEditorActivity).apply {
                    text = item.subtitle
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#757575"))
                    maxLines = 2
                })
            }
            row.addView(col)
            return row
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        apkFile = File(intent.getStringExtra(EXTRA_APK_PATH).orEmpty())
        outputDir = File(intent.getStringExtra(EXTRA_OUTPUT_DIR).orEmpty().ifBlank { filesDir.absolutePath })
        if (!apkFile.isFile) {
            Toast.makeText(this, "APK 文件不存在", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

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
            setOnClickListener { handleBack() }
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (8 * d).toInt() }
        }
        tvTitle = TextView(this).apply {
            text = "Arsc 编辑器"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        tvSub = TextView(this).apply {
            text = apkFile.name
            textSize = 11.5f
            setTextColor(Color.parseColor("#B0BEC5"))
        }
        col.addView(tvTitle)
        col.addView(tvSub)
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
            divider = ColorDrawable(Color.parseColor("#EEEEEE"))
            dividerHeight = 1
            adapter = this@ArscEditorActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                onRowClick(rows.getOrNull(position) ?: return@setOnItemClickListener)
            }
        }
        root.addView(listView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        loadArsc()
    }

    private fun loadArsc() {
        val progress = MtDialogs.showProgressDialog(this, "Arsc 编辑器", "正在解析 resources.arsc...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val items = mutableListOf<ArscItem>()
                    val pkgs = linkedSetOf<String>()
                    val strs = mutableListOf<String>()
                    ApkModule.loadApkFile(apkFile).use { mod ->
                        val table: TableBlock = mod.tableBlock ?: error("APK 中没有 resources.arsc")
                        val nativeArscStrs = runCatching {
                            java.util.zip.ZipFile(apkFile).use { zf ->
                                zf.getEntry("resources.arsc")?.let { ent ->
                                    zf.getInputStream(ent).use { it.readBytes() }
                                }
                            }?.let { SdNativeEngine.parseArscStrings(it) }
                        }.getOrNull()
                        if (nativeArscStrs != null) {
                            strs.addAll(nativeArscStrs)
                        } else {
                            val sp = table.stringPool
                            for (i in 0 until sp.size()) {
                                strs.add(sp.get(i).get() ?: "")
                            }
                        }
                        for (pkg in table.listPackages()) {
                            val pkgName = pkg.name.orEmpty().ifBlank { "pkg_0x${Integer.toHexString(pkg.id)}" }
                            pkgs.add(pkgName)
                            for (spec in pkg.listSpecTypePairs()) {
                                val tName = spec.typeName.orEmpty()
                                val typeHex = String.format("%02X%02X", pkg.id, spec.id)
                                for (tb in spec) {
                                    for (entry in tb) {
                                        if (entry.isNull) continue
                                        val resId = entry.resourceId
                                        val resHex = "0x" + Integer.toHexString(resId).uppercase()
                                        val entryHex = String.format("%04X", resId and 0xFFFF)
                                        val resName = entry.name.orEmpty().ifBlank { "res_$entryHex" }
                                        val rv = entry.resValue
                                        val vt = entry.valueType
                                        val preview = when {
                                            rv == null -> "(空)"
                                            vt == ValueType.STRING -> entry.valueAsString.orEmpty()
                                            vt == ValueType.DEC -> rv.data.toString()
                                            vt == ValueType.HEX -> "0x" + Integer.toHexString(rv.data)
                                            vt == ValueType.BOOLEAN -> if (rv.data != 0) "true" else "false"
                                            else -> entry.valueAsString ?: ("0x" + Integer.toHexString(rv.data))
                                        }
                                        items.add(
                                            ArscItem(
                                                packageName = pkgName,
                                                resourceId = resId,
                                                resourceIdHex = resHex,
                                                typeIdHex = typeHex,
                                                entryIdHex = entryHex,
                                                typeName = tName,
                                                name = resName,
                                                valuePreview = preview,
                                                valueType = vt,
                                                editable = rv != null
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Triple(pkgs.toList(), items, strs)
                }
            }
            progress.dismiss()
            res.onSuccess { (pkgs, items, strs) ->
                packageNames.clear()
                packageNames.addAll(pkgs)
                allItems.clear()
                allItems.addAll(items)
                arscStringPool.clear()
                arscStringPool.addAll(strs)
                renderScreen(Screen.ROOT)
            }.onFailure { err ->
                AlertDialog.Builder(this@ArscEditorActivity)
                    .setTitle("加载 ARSC 失败")
                    .setMessage(err.message ?: "未知错误")
                    .setPositiveButton("关闭") { _, _ -> finish() }
                    .show()
            }
        }
    }

    private fun renderScreen(target: Screen) {
        screen = target
        rows.clear()
        when (target) {
            Screen.ROOT -> {
                tvTitle.text = "Arsc 编辑器"
                tvSub.text = "${apkFile.name} · ${allItems.size} 项资源"
                rows.add(UiRow("", "字符常量池", "共 ${arscStringPool.size} 条", "POOL"))
                rows.add(UiRow("", "搜索资源值", "按字符串 / 整数 / 十六进制检索", "SEARCH"))
                rows.add(UiRow("", "ID 定位资源", "输入 0x7F... 资源 ID 直接定位", "LOCATE_ID"))
                packageNames.forEach { pkg ->
                    val cnt = allItems.count { it.packageName == pkg }
                    rows.add(UiRow("", pkg, "资源包 · $cnt 项", "PKG:$pkg"))
                }
            }
            Screen.STRING_POOL -> {
                tvTitle.text = "字符常量池"
                val shown = arscStringPool.indices.filter { idx ->
                    val cur = stringPoolEdits[idx] ?: arscStringPool[idx]
                    stringFilter.isBlank() || cur.contains(stringFilter, true)
                }
                tvSub.text = "共 ${shown.size} 条"
                shown.take(2500).forEach { idx ->
                    val cur = stringPoolEdits[idx] ?: arscStringPool[idx]
                    val edited = if (stringPoolEdits.containsKey(idx)) " [已修改]" else ""
                    rows.add(UiRow("", cur.ifEmpty { "(空)" }, if (edited.isNotEmpty()) "#$idx$edited" else "", idx))
                }
            }
            Screen.TYPE_LIST -> {
                tvTitle.text = activePackage
                val types = allItems.filter { it.packageName == activePackage }
                    .distinctBy { it.typeName }
                    .sortedBy { it.typeIdHex }
                tvSub.text = "共 ${types.size} 个资源类型"
                types.forEach { t ->
                    rows.add(UiRow(t.typeIdHex, t.typeName, "", t.typeName))
                }
            }
            Screen.ENTRY_LIST -> {
                tvTitle.text = activeTypeName
                val entries = allItems.filter {
                    it.packageName == activePackage && it.typeName == activeTypeName &&
                        (entryFilter.isBlank() || it.name.contains(entryFilter, true) || it.valuePreview.contains(entryFilter, true))
                }
                tvSub.text = "$activePackage · ${entries.size} 项"
                entries.take(2500).forEach { e ->
                    val editedVal = entryValueEdits[e.resourceId]?.first ?: e.valuePreview
                    val mark = if (entryValueEdits.containsKey(e.resourceId)) " (已修改)" else ""
                    rows.add(UiRow(e.entryIdHex, e.name + mark, editedVal, e))
                }
            }
            Screen.SEARCH_RESULTS -> {
                tvTitle.text = "搜索结果"
                tvSub.text = "共 ${searchHits.size} 项"
                searchHits.take(1000).forEach { e ->
                    rows.add(UiRow(e.resourceIdHex, "${e.typeName}/${e.name}", e.valuePreview, e))
                }
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun onRowClick(row: UiRow) {
        when (screen) {
            Screen.ROOT -> {
                val p = row.payload as? String ?: return
                when {
                    p == "POOL" -> renderScreen(Screen.STRING_POOL)
                    p == "SEARCH" -> showSearchValueDialog()
                    p == "LOCATE_ID" -> showLocateByIdDialog()
                    p.startsWith("PKG:") -> {
                        activePackage = p.removePrefix("PKG:")
                        renderScreen(Screen.TYPE_LIST)
                    }
                }
            }
            Screen.STRING_POOL -> {
                val idx = row.payload as? Int ?: return
                val orig = arscStringPool[idx]
                val cur = stringPoolEdits[idx] ?: orig
                val et = EditText(this).apply { setText(cur) }
                AlertDialog.Builder(this)
                    .setTitle("编辑")
                    .setView(et)
                    .setPositiveButton("确定") { _, _ ->
                        val v = et.text.toString()
                        if (v != orig) stringPoolEdits[idx] = v else stringPoolEdits.remove(idx)
                        renderScreen(Screen.STRING_POOL)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            Screen.TYPE_LIST -> {
                activeTypeName = row.payload as? String ?: return
                entryFilter = ""
                renderScreen(Screen.ENTRY_LIST)
            }
            Screen.ENTRY_LIST, Screen.SEARCH_RESULTS -> {
                val item = row.payload as? ArscItem ?: return
                showEditEntryDialog(item)
            }
        }
    }

    private fun showSearchValueDialog() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
        }
        val et = EditText(this).apply { hint = "内容" }
        box.addView(et)
        box.addView(TextView(this).apply {
            text = "搜索类型"
            textSize = 12f
            setTextColor(Color.parseColor("#757575"))
            setPadding(0, (8 * d).toInt(), 0, (4 * d).toInt())
        })
        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbStr = RadioButton(this).apply { text = "字符串"; isChecked = true }
        val rbInt = RadioButton(this).apply { text = "整数" }
        val rbHex = RadioButton(this).apply { text = "十六进制" }
        rg.addView(rbStr); rg.addView(rbInt); rg.addView(rbHex)
        box.addView(rg)

        AlertDialog.Builder(this)
            .setTitle("搜索资源值")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val q = et.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                searchHits.clear()
                when {
                    rbInt.isChecked -> {
                        val n = q.toIntOrNull()
                        searchHits.addAll(allItems.filter { it.valuePreview == q || (n != null && it.valuePreview == "0x" + Integer.toHexString(n)) })
                    }
                    rbHex.isChecked -> {
                        val clean = q.removePrefix("0x").removePrefix("0X")
                        searchHits.addAll(allItems.filter { it.valuePreview.contains(clean, true) || it.resourceIdHex.contains(clean, true) })
                    }
                    else -> {
                        searchHits.addAll(allItems.filter { it.valuePreview.contains(q, true) || it.name.contains(q, true) })
                    }
                }
                renderScreen(Screen.SEARCH_RESULTS)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showLocateByIdDialog() {
        val et = EditText(this).apply { hint = "例如 0x7F010000 或 7F010000" }
        AlertDialog.Builder(this)
            .setTitle("ID 定位资源")
            .setView(et)
            .setPositiveButton("确定") { _, _ ->
                val raw = et.text.toString().trim().removePrefix("0x").removePrefix("0X")
                val id = raw.toLongOrNull(16)?.toInt()
                val hit = if (id != null) allItems.firstOrNull { it.resourceId == id } else null
                if (hit == null) {
                    Toast.makeText(this, "未找到该资源 ID", Toast.LENGTH_SHORT).show()
                } else {
                    activePackage = hit.packageName
                    activeTypeName = hit.typeName
                    entryFilter = hit.name
                    renderScreen(Screen.ENTRY_LIST)
                    showEditEntryDialog(hit)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditEntryDialog(item: ArscItem) {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
        }
        box.addView(TextView(this).apply {
            text = "类型"
            textSize = 12f
            setTextColor(Color.parseColor("#757575"))
        })
        val curPair = entryValueEdits[item.resourceId]
        val curType = curPair?.second ?: item.valueType
        val curVal = curPair?.first ?: item.valuePreview

        val spinner = Spinner(this)
        val labels = typeOptions.map { it.first }
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        val initialIdx = typeOptions.indexOfFirst { it.second == curType }.coerceAtLeast(0)
        spinner.setSelection(initialIdx)
        box.addView(spinner)

        box.addView(TextView(this).apply {
            text = "内容"
            textSize = 12f
            setTextColor(Color.parseColor("#757575"))
            setPadding(0, (8 * d).toInt(), 0, 0)
        })
        val et = EditText(this).apply { setText(curVal) }
        box.addView(et)

        AlertDialog.Builder(this)
            .setTitle("${item.name} (${item.resourceIdHex})")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val selectedType = typeOptions[spinner.selectedItemPosition].second
                val newVal = et.text.toString()
                entryValueEdits[item.resourceId] = newVal to selectedType
                item.valuePreview = newVal
                item.valueType = selectedType
                adapter.notifyDataSetChanged()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        when (screen) {
            Screen.STRING_POOL -> listOf("保存", "过滤", "替换", "退出")
            Screen.ENTRY_LIST -> listOf("保存", "添加", "过滤", "退出")
            else -> listOf("保存", "退出")
        }.forEach { popup.menu.add(it) }

        popup.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                "保存" -> saveAllChanges()
                "过滤" -> {
                    val et = EditText(this).apply {
                        setText(if (screen == Screen.STRING_POOL) stringFilter else entryFilter)
                        hint = "输入关键字"
                    }
                    AlertDialog.Builder(this).setTitle("过滤").setView(et)
                        .setPositiveButton("确定") { _, _ ->
                            if (screen == Screen.STRING_POOL) stringFilter = et.text.toString()
                            else entryFilter = et.text.toString()
                            renderScreen(screen)
                        }.setNegativeButton("取消", null).show()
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
                            val f = etFind.text.toString(); val r = etRepl.text.toString()
                            if (f.isNotEmpty()) {
                                arscStringPool.indices.forEach { idx ->
                                    val cur = stringPoolEdits[idx] ?: arscStringPool[idx]
                                    if (cur.contains(f)) stringPoolEdits[idx] = cur.replace(f, r)
                                }
                                renderScreen(Screen.STRING_POOL)
                            }
                        }.setNegativeButton("取消", null).show()
                }
                "添加" -> Toast.makeText(this, "请在条目列表中点击任意资源进行编辑或改写", Toast.LENGTH_SHORT).show()
                "退出" -> finish()
            }
            true
        }
        popup.show()
    }

    private fun saveAllChanges() {
        if (stringPoolEdits.isEmpty() && entryValueEdits.isEmpty()) {
            Toast.makeText(this, "当前没有待保存的修改", Toast.LENGTH_SHORT).show()
            return
        }
        val progress = MtDialogs.showProgressDialog(this, "保存 ARSC", "正在回编 resources.arsc 并签名 APK...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    ApkBackupManager(filesDir).backupBeforeModify(apkFile)
                    val unsigned = File(cacheDir, "arsc_unsigned_${System.currentTimeMillis()}.apk")
                    val outApk = File(outputDir, "${apkFile.nameWithoutExtension}_arsc_edited.apk")
                    ApkModule.loadApkFile(apkFile).use { mod ->
                        val table = mod.tableBlock ?: error("APK 中没有 resources.arsc")
                        val sp = table.stringPool
                        stringPoolEdits.forEach { (idx, newStr) ->
                            if (idx in 0 until sp.size()) sp.get(idx).set(newStr)
                        }
                        if (entryValueEdits.isNotEmpty()) {
                            for (pkg in table.listPackages()) {
                                for (spec in pkg.listSpecTypePairs()) {
                                    for (tb in spec) {
                                        for (entry in tb) {
                                            if (entry.isNull) continue
                                            val edit = entryValueEdits[entry.resourceId] ?: continue
                                            val rv = entry.resValue ?: continue
                                            val targetType = edit.second ?: entry.valueType
                                            when (targetType) {
                                                ValueType.STRING -> rv.setValueAsString(edit.first)
                                                ValueType.DEC -> edit.first.toIntOrNull()?.let { rv.setData(it) }
                                                ValueType.HEX, ValueType.REFERENCE, ValueType.ATTRIBUTE, ValueType.DYNAMIC_REFERENCE ->
                                                    edit.first.removePrefix("0x").removePrefix("0X").toLongOrNull(16)?.toInt()?.let { rv.setData(it) }
                                                ValueType.BOOLEAN -> rv.setData(if (edit.first.equals("true", true) || edit.first == "1") -1 else 0)
                                                ValueType.COLOR_ARGB8 -> {
                                                    val clean = edit.first.removePrefix("#").removePrefix("0x")
                                                    clean.toLongOrNull(16)?.toInt()?.let { rv.setData(it) }
                                                }
                                                else -> runCatching { rv.setValueAsString(edit.first) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        table.refresh()
                        mod.writeApk(unsigned)
                    }
                    val repacker = ApkRepacker()
                    repacker.openBundledKeystore(this@ArscEditorActivity).use { ks ->
                        repacker.repackAndSign(unsigned, outApk, emptyMap(), ks)
                    }
                    unsigned.delete()
                    outApk
                }
            }
            progress.dismiss()
            res.onSuccess { outApk ->
                stringPoolEdits.clear()
                entryValueEdits.clear()
                AlertDialog.Builder(this@ArscEditorActivity)
                    .setTitle("ARSC 保存完成")
                    .setMessage("输出文件：${outApk.absolutePath}")
                    .setPositiveButton("安装") { _, _ -> ApkInstaller.installApk(this@ArscEditorActivity, outApk) }
                    .setNegativeButton("关闭", null)
                    .show()
            }.onFailure { err ->
                AlertDialog.Builder(this@ArscEditorActivity)
                    .setTitle("保存失败")
                    .setMessage(err.message ?: "未知错误")
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
    }

    private fun handleBack() {
        when (screen) {
            Screen.ENTRY_LIST -> renderScreen(Screen.TYPE_LIST)
            Screen.TYPE_LIST, Screen.STRING_POOL, Screen.SEARCH_RESULTS -> renderScreen(Screen.ROOT)
            Screen.ROOT -> finish()
        }
    }

    override fun onBackPressed() {
        handleBack()
    }
}
