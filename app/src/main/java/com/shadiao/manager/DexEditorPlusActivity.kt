package com.shadiao.manager

import android.content.Intent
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
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.decompiler.DecompilerEngine
import com.shadiao.manager.decompiler.DexAdvancedEngine
import com.shadiao.manager.decompiler.DexGlobalSearcher
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.ui.MtDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 1:1 对齐 MT 管理器「Dex 编辑器++」：
 * - MultiDex 多选加载
 * - 四标签工作台：浏览（可折叠包名树）/ 最近 / 搜索 / 常量（重新加载、过滤、替换、字符常量池）
 * - 左侧抽屉（临时工程：Dex 编辑器++ / Arsc 编辑器++）
 * - 右上菜单：保存为工程、资源查询、备份、设置、退出
 */
class DexEditorPlusActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SOURCE_PATH = "extra_source_path"
        const val EXTRA_SELECTED_DEXES = "extra_selected_dexes"
    }

    private data class PlusClassEntry(
        val dexName: String,
        val descriptor: String,
        val fullName: String
    )

    private data class PlusRow(
        val level: Int,
        val isPackage: Boolean,
        val expanded: Boolean,
        val title: String,
        val subtitle: String,
        val fullKey: String,
        val classEntry: PlusClassEntry? = null,
        val constIdx: Int = -1
    )

    private lateinit var sourceFile: File
    private var selectedDexes: List<String> = emptyList()
    private val decompiler = DecompilerEngine()

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var tvSub: TextView
    private lateinit var listView: ListView
    private val tabButtons = mutableListOf<TextView>()

    private var activeTab = 0 // 0=浏览, 1=最近, 2=搜索, 3=常量
    private val allClasses = mutableListOf<PlusClassEntry>()
    private val recentClasses = mutableListOf<PlusClassEntry>()
    private val searchResults = mutableListOf<PlusClassEntry>()
    private val constPool = mutableListOf<Pair<String, String>>() // dexName -> str
    private val constReplacements = linkedMapOf<String, String>()
    private val expandedPackages = linkedSetOf<String>()
    private var constFilter = ""
    private var searchQuery = ""

    private val rows = mutableListOf<PlusRow>()

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val d = resources.displayMetrics.density
            val item = rows[position]
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@DexEditorPlusActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.WHITE)
            }
            row.removeAllViews()
            row.setPadding(
                ((12 + item.level * 14) * d).toInt(),
                (9 * d).toInt(),
                (12 * d).toInt(),
                (9 * d).toInt()
            )

            if (item.constIdx < 0 && item.fullKey.startsWith("FUNC:")) {
                row.setBackgroundColor(Color.parseColor("#F7F9FC"))
            } else {
                row.setBackgroundColor(Color.WHITE)
            }

            if (item.isPackage) {
                row.addView(TextView(this@DexEditorPlusActivity).apply {
                    text = if (item.expanded) "▾" else "▸"
                    textSize = 14f
                    setTextColor(Color.parseColor("#616161"))
                    setPadding(0, 0, (6 * d).toInt(), 0)
                })
                row.addView(ImageView(this@DexEditorPlusActivity).apply {
                    val sz = (20 * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (8 * d).toInt() }
                    setImageResource(R.drawable.ic_mt_folder)
                })
            } else if (item.classEntry != null) {
                row.addView(TextView(this@DexEditorPlusActivity).apply {
                    text = "C"
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(Color.parseColor("#1976D2"))
                    }
                    val sz = (22 * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (8 * d).toInt() }
                })
            }

            val col = LinearLayout(this@DexEditorPlusActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this@DexEditorPlusActivity).apply {
                text = item.title
                textSize = 13.5f
                setTextColor(Color.parseColor("#212121"))
                maxLines = 2
            })
            if (item.subtitle.isNotEmpty()) {
                col.addView(TextView(this@DexEditorPlusActivity).apply {
                    text = item.subtitle
                    textSize = 11f
                    setTextColor(Color.parseColor("#757575"))
                    maxLines = 1
                })
            }
            row.addView(col)
            return row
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

        val d = resources.displayMetrics.density
        window.statusBarColor = Color.parseColor("#262626")

        drawerLayout = DrawerLayout(this)
        val mainContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F5F5F5"))
            layoutParams = DrawerLayout.LayoutParams(DrawerLayout.LayoutParams.MATCH_PARENT, DrawerLayout.LayoutParams.MATCH_PARENT)
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#262626"))
            setPadding((8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt())
        }
        topBar.addView(TextView(this).apply {
            text = "≡"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
            setOnClickListener { drawerLayout.openDrawer(Gravity.START) }
        })
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (6 * d).toInt() }
        }
        titleCol.addView(TextView(this).apply {
            text = "Dex 编辑器++"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        tvSub = TextView(this).apply {
            text = selectedDexes.joinToString(", ").ifBlank { sourceFile.name }
            textSize = 11.5f
            setTextColor(Color.parseColor("#B0BEC5"))
            maxLines = 1
        }
        titleCol.addView(tvSub)
        topBar.addView(titleCol)

        topBar.addView(TextView(this).apply {
            text = "⋮"
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            setOnClickListener { showMoreMenu(it) }
        })
        mainContent.addView(topBar)

        // 4 Tabs
        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#2E2E2E"))
        }
        listOf("浏览", "最近", "搜索", "常量").forEachIndexed { idx, label ->
            val tv = TextView(this).apply {
                text = label
                textSize = 13.5f
                gravity = Gravity.CENTER
                setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    if (idx == 2) {
                        promptSearchInput()
                    } else {
                        activeTab = idx
                        renderCurrentTab()
                    }
                }
            }
            tabButtons.add(tv)
            tabRow.addView(tv)
        }
        mainContent.addView(tabRow)

        listView = ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(Color.parseColor("#EEEEEE"))
            dividerHeight = 1
            adapter = this@DexEditorPlusActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                onRowClick(rows.getOrNull(position) ?: return@setOnItemClickListener)
            }
        }
        mainContent.addView(listView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        drawerLayout.addView(mainContent)

        // Left Drawer: 临时工程
        val drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            layoutParams = DrawerLayout.LayoutParams((250 * d).toInt(), DrawerLayout.LayoutParams.MATCH_PARENT, Gravity.START)
        }
        drawerPanel.addView(TextView(this).apply {
            text = "临时工程"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#262626"))
            setPadding((16 * d).toInt(), (18 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
        })
        fun addDrawerItem(label: String, active: Boolean, onClick: () -> Unit) {
            drawerPanel.addView(TextView(this).apply {
                text = label
                textSize = 14.5f
                setTextColor(Color.parseColor(if (active) "#1976D2" else "#212121"))
                setBackgroundColor(Color.parseColor(if (active) "#E3F2FD" else "#FFFFFF"))
                setPadding((18 * d).toInt(), (14 * d).toInt(), (18 * d).toInt(), (14 * d).toInt())
                setOnClickListener {
                    drawerLayout.closeDrawers()
                    onClick()
                }
            })
        }
        addDrawerItem("Dex 编辑器++", true) {}
        addDrawerItem("Arsc 编辑器++", false) {
            startActivity(Intent(this, ArscEditorActivity::class.java).apply {
                putExtra(ArscEditorActivity.EXTRA_APK_PATH, sourceFile.absolutePath)
                putExtra(ArscEditorActivity.EXTRA_OUTPUT_DIR, sourceFile.parentFile?.absolutePath ?: filesDir.absolutePath)
            })
        }
        drawerLayout.addView(drawerPanel)

        setContentView(drawerLayout)
        loadSelectedDexes()
    }

    private fun loadSelectedDexes() {
        val progress = MtDialogs.showProgressDialog(this, "Dex 编辑器++", "正在解析选中的 DEX...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val dexList = if (selectedDexes.isNotEmpty()) selectedDexes else {
                        if (sourceFile.name.endsWith(".dex", true)) listOf("") else decompiler.listDexFiles(sourceFile)
                    }
                    val loadedClasses = mutableListOf<PlusClassEntry>()
                    val loadedConsts = mutableListOf<Pair<String, String>>()
                    for ((i, dex) in dexList.withIndex()) {
                        progress.update("正在加载 ${dex.ifBlank { sourceFile.name }}...", i, dexList.size)
                        val entryArg = dex.ifBlank { null }
                        decompiler.listDexClasses(sourceFile, dex, "").forEach { c ->
                            loadedClasses.add(PlusClassEntry(dex, c.descriptor, c.fullName))
                        }
                        DexAdvancedEngine.readStringPool(sourceFile, entryArg).forEach { s ->
                            loadedConsts.add(dex to s)
                        }
                    }
                    loadedClasses to loadedConsts
                }
            }
            progress.dismiss()
            res.onSuccess { (cls, consts) ->
                allClasses.clear()
                allClasses.addAll(cls)
                constPool.clear()
                constPool.addAll(consts)
                renderCurrentTab()
            }.onFailure { err ->
                AlertDialog.Builder(this@DexEditorPlusActivity)
                    .setTitle("加载失败")
                    .setMessage(err.message ?: "未知错误")
                    .setPositiveButton("关闭") { _, _ -> finish() }
                    .show()
            }
        }
    }

    private fun renderCurrentTab() {
        tabButtons.forEachIndexed { idx, tv ->
            val active = idx == activeTab
            tv.setTextColor(Color.parseColor(if (active) "#FFFFFF" else "#9E9E9E"))
            tv.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        }
        rows.clear()
        when (activeTab) {
            0 -> buildTreeRows()
            1 -> {
                if (recentClasses.isEmpty()) {
                    rows.add(PlusRow(0, false, false, "暂无最近打开的类", "在「浏览」中点击任意类后自动记录", "EMPTY"))
                } else {
                    recentClasses.forEach { c ->
                        rows.add(PlusRow(0, false, false, c.fullName.substringAfterLast('.'), "${c.dexName} · ${c.fullName}", c.descriptor, c))
                    }
                }
            }
            2 -> {
                if (searchResults.isEmpty()) {
                    rows.add(PlusRow(0, false, false, "点击「搜索」输入类名或关键字", "", "SEARCH_TIP"))
                } else {
                    searchResults.forEach { c ->
                        rows.add(PlusRow(0, false, false, c.fullName.substringAfterLast('.'), "${c.dexName} · ${c.fullName}", c.descriptor, c))
                    }
                }
            }
            3 -> {
                rows.add(PlusRow(0, false, false, "↻ 重新加载", "重新读取字符常量池", "FUNC:RELOAD"))
                rows.add(PlusRow(0, false, false, "▽ 过滤", if (constFilter.isBlank()) "当前：全部 (${constPool.size})" else "当前：$constFilter", "FUNC:FILTER"))
                rows.add(PlusRow(0, false, false, "⇄ 替换", "批量替换常量字符串", "FUNC:REPLACE"))
                val filtered = if (constFilter.isBlank()) constPool.indices.toList() else {
                    constPool.indices.filter {
                        val s = constReplacements[constPool[it].second] ?: constPool[it].second
                        s.contains(constFilter, true)
                    }
                }
                filtered.take(2000).forEach { idx ->
                    val (dexName, orig) = constPool[idx]
                    val cur = constReplacements[orig] ?: orig
                    val mark = if (constReplacements.containsKey(orig)) " [已修改]" else ""
                    rows.add(PlusRow(0, false, false, cur.ifEmpty { "(空)" }, "${dexName.ifBlank { sourceFile.name }} #$idx$mark", "CONST:$idx", constIdx = idx))
                }
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun buildTreeRows() {
        // Group top-level segments, expanding any package in expandedPackages
        fun addNodesAtPrefix(prefix: String, level: Int) {
            val childPkgs = linkedSetOf<String>()
            val directClasses = mutableListOf<PlusClassEntry>()
            val dotPrefix = if (prefix.isEmpty()) "" else "$prefix."
            for (c in allClasses) {
                if (!c.fullName.startsWith(dotPrefix)) continue
                val rest = c.fullName.removePrefix(dotPrefix)
                val dotIdx = rest.indexOf('.')
                if (dotIdx < 0) {
                    directClasses.add(c)
                } else {
                    childPkgs.add(dotPrefix + rest.substring(0, dotIdx))
                }
            }
            for (pkg in childPkgs.sorted()) {
                val seg = pkg.substringAfterLast('.')
                val isExp = expandedPackages.contains(pkg)
                rows.add(PlusRow(level, true, isExp, seg, "", "PKG:$pkg"))
                if (isExp) addNodesAtPrefix(pkg, level + 1)
            }
            for (c in directClasses.sortedBy { it.fullName }) {
                rows.add(PlusRow(level, false, false, c.fullName.substringAfterLast('.'), c.dexName, c.descriptor, c))
            }
        }
        addNodesAtPrefix("", 0)
    }

    private fun onRowClick(item: PlusRow) {
        if (item.isPackage) {
            val pkg = item.fullKey.removePrefix("PKG:")
            if (!expandedPackages.add(pkg)) expandedPackages.remove(pkg)
            renderCurrentTab()
            return
        }
        if (item.classEntry != null) {
            val c = item.classEntry
            recentClasses.removeAll { it.descriptor == c.descriptor && it.dexName == c.dexName }
            recentClasses.add(0, c)
            startActivity(Intent(this, DexEditorActivity::class.java).apply {
                putExtra(DexEditorActivity.EXTRA_SOURCE_PATH, sourceFile.absolutePath)
                putExtra(DexEditorActivity.EXTRA_DEX_ENTRY, c.dexName)
            })
            return
        }
        when (item.fullKey) {
            "FUNC:RELOAD" -> loadSelectedDexes()
            "FUNC:FILTER" -> {
                val et = EditText(this).apply { setText(constFilter); hint = "输入关键字（留空显示全部）" }
                AlertDialog.Builder(this).setTitle("过滤常量").setView(et)
                    .setPositiveButton("确定") { _, _ -> constFilter = et.text.toString(); renderCurrentTab() }
                    .setNegativeButton("取消", null).show()
            }
            "FUNC:REPLACE" -> {
                val d = resources.displayMetrics.density
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
                }
                val etFind = EditText(this).apply { hint = "查找字符串" }
                val etRepl = EditText(this).apply { hint = "替换为" }
                box.addView(etFind); box.addView(etRepl)
                AlertDialog.Builder(this).setTitle("替换").setView(box)
                    .setPositiveButton("确定") { _, _ ->
                        val f = etFind.text.toString()
                        val r = etRepl.text.toString()
                        if (f.isNotEmpty()) {
                            var n = 0
                            constPool.forEach { (_, s) ->
                                val cur = constReplacements[s] ?: s
                                if (cur.contains(f)) { constReplacements[s] = cur.replace(f, r); n++ }
                            }
                            Toast.makeText(this, "已标记替换 $n 处", Toast.LENGTH_SHORT).show()
                            renderCurrentTab()
                        }
                    }.setNegativeButton("取消", null).show()
            }
            else -> if (item.constIdx >= 0) {
                val (_, orig) = constPool[item.constIdx]
                val cur = constReplacements[orig] ?: orig
                val et = EditText(this).apply { setText(cur) }
                AlertDialog.Builder(this).setTitle("编辑常量").setView(et)
                    .setPositiveButton("确定") { _, _ ->
                        val v = et.text.toString()
                        if (v != orig) constReplacements[orig] = v else constReplacements.remove(orig)
                        renderCurrentTab()
                    }.setNegativeButton("取消", null).show()
            }
        }
    }

    private fun promptSearchInput() {
        val et = EditText(this).apply { setText(searchQuery); hint = "输入类名 / 方法名 / 关键字" }
        AlertDialog.Builder(this).setTitle("搜索").setView(et)
            .setPositiveButton("搜索") { _, _ ->
                searchQuery = et.text.toString().trim()
                if (searchQuery.isNotEmpty()) {
                    searchResults.clear()
                    searchResults.addAll(allClasses.filter {
                        it.fullName.contains(searchQuery, true) || it.descriptor.contains(searchQuery, true)
                    }.take(500))
                    activeTab = 2
                    renderCurrentTab()
                }
            }.setNegativeButton("取消", null).show()
    }

    private fun showMoreMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        listOf("保存为工程", "资源查询", "备份", "设置", "退出").forEach { popup.menu.add(it) }
        popup.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                "保存为工程" -> saveModifiedConsts()
                "资源查询" -> startActivity(Intent(this, ArscEditorActivity::class.java).apply {
                    putExtra(ArscEditorActivity.EXTRA_APK_PATH, sourceFile.absolutePath)
                    putExtra(ArscEditorActivity.EXTRA_OUTPUT_DIR, sourceFile.parentFile?.absolutePath ?: filesDir.absolutePath)
                })
                "备份" -> {
                    val out = ApkBackupManager(filesDir).backupBeforeModify(sourceFile)
                    Toast.makeText(this, "已完成原包备份", Toast.LENGTH_LONG).show()
                }
                "设置" -> Toast.makeText(this, "当前已加载 ${selectedDexes.size.coerceAtLeast(1)} 个 DEX（${allClasses.size} 类）", Toast.LENGTH_SHORT).show()
                "退出" -> finish()
            }
            true
        }
        popup.show()
    }

    private fun saveModifiedConsts() {
        if (constReplacements.isEmpty()) {
            Toast.makeText(this, "当前没有待保存的常量修改", Toast.LENGTH_SHORT).show()
            return
        }
        val progress = MtDialogs.showProgressDialog(this, "保存工程", "正在写回修改的 DEX 常量...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val dexList = if (selectedDexes.isNotEmpty()) selectedDexes else decompiler.listDexFiles(sourceFile)
                    val replacements = linkedMapOf<String, File>()
                    for (dex in dexList) {
                        val outDex = File(cacheDir, "dexpp_${dex.replace("/", "_")}_${System.currentTimeMillis()}.dex")
                        DexAdvancedEngine.rewriteDexStrings(sourceFile, dex.ifBlank { null }, constReplacements, outDex)
                        replacements[dex] = outDex
                    }
                    val outApk = File(sourceFile.parentFile ?: filesDir, "${sourceFile.nameWithoutExtension}_dexpp.apk")
                    val repacker = ApkRepacker()
                    repacker.openBundledKeystore(this@DexEditorPlusActivity).use { ks ->
                        repacker.repackAndSign(sourceFile, outApk, replacements, ks)
                    }
                    replacements.values.forEach { it.delete() }
                    outApk.absolutePath
                }
            }
            progress.dismiss()
            res.onSuccess { path ->
                Toast.makeText(this@DexEditorPlusActivity, "已保存：$path", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(this@DexEditorPlusActivity, "保存失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
