package com.shadiao.manager

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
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
import com.shadiao.manager.tools.SdNativeEngine
import com.shadiao.manager.decompiler.DexGlobalSearcher
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.settings.AppSettings
import com.shadiao.manager.ui.MtDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 1:1 对齐 MT 管理器「Dex 编辑器」：
 * - 首页：C 类列表、S 字符常量池
 * - 字符常量池：点击编辑、过滤、批量替换、保存、未保存退出提示
 * - 类列表：支持完整包名切换、搜索常量/申明/代码、进入类详情
 * - 类详情：I 类信息（可编辑）、F 字段列表（可编辑+新建）、M 方法列表（Smali 编辑）、J 反编译（Java 查看）
 */
class DexEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SOURCE_PATH = "extra_source_path"
        const val EXTRA_DEX_ENTRY = "extra_dex_entry" // empty if standalone .dex file
    }

    private enum class Screen {
        ROOT, STRING_POOL, CLASS_LIST, CLASS_DETAIL, FIELD_LIST, METHOD_LIST
    }

    private data class RowItem(
        val badge: String,
        val badgeColor: Int,
        val title: String,
        val subtitle: String = "",
        val tag: Any? = null
    )

    private lateinit var sourceFile: File
    private var dexEntry: String? = null
    private lateinit var workingDex: File
    private val decompiler = DecompilerEngine()

    private lateinit var tvTitle: TextView
    private lateinit var tvSub: TextView
    private lateinit var listView: ListView
    private lateinit var btnMenu: TextView

    private var screen: Screen = Screen.ROOT
    private var fullPackageMode: Boolean = true
    private var stringFilter: String = ""
    private var classFilter: String = ""
    private var currentClassDescriptor: String = ""
    private var hasUnsavedChanges: Boolean = false

    private val stringPool = mutableListOf<String>()
    private val stringReplacements = linkedMapOf<String, String>()
    private val classes = mutableListOf<com.shadiao.manager.decompiler.DexClassItem>()
    private var currentClassInfo: DexAdvancedEngine.ClassInfoModel? = null
    private val currentFields = mutableListOf<DexAdvancedEngine.FieldModel>()
    private val currentMethods = mutableListOf<DexAdvancedEngine.MethodModel>()

    private val rows = mutableListOf<RowItem>()

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val d = resources.displayMetrics.density
            val item = rows[position]
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@DexEditorActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
                setBackgroundColor(Color.WHITE)
            }
            row.removeAllViews()

            if (item.badge.isNotEmpty()) {
                row.addView(TextView(this@DexEditorActivity).apply {
                    text = item.badge
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(item.badgeColor)
                    }
                    val sz = (28 * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                        marginEnd = (12 * d).toInt()
                    }
                })
            }

            val col = LinearLayout(this@DexEditorActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this@DexEditorActivity).apply {
                text = item.title
                textSize = 14f
                setTextColor(Color.parseColor("#212121"))
                maxLines = 2
            })
            if (item.subtitle.isNotEmpty()) {
                col.addView(TextView(this@DexEditorActivity).apply {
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
        sourceFile = File(intent.getStringExtra(EXTRA_SOURCE_PATH).orEmpty())
        dexEntry = intent.getStringExtra(EXTRA_DEX_ENTRY)?.takeIf { it.isNotBlank() }
        if (!sourceFile.isFile) {
            Toast.makeText(this, "文件不存在", Toast.LENGTH_SHORT).show()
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
            setOnClickListener { handleBackPressed() }
        })
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (8 * d).toInt()
            }
        }
        tvTitle = TextView(this).apply {
            text = "Dex 编辑器"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        tvSub = TextView(this).apply {
            text = dexEntry ?: sourceFile.name
            textSize = 11.5f
            setTextColor(Color.parseColor("#B0BEC5"))
        }
        titleCol.addView(tvTitle)
        titleCol.addView(tvSub)
        topBar.addView(titleCol)

        btnMenu = TextView(this).apply {
            text = "⋮"
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding((14 * d).toInt(), (6 * d).toInt(), (14 * d).toInt(), (6 * d).toInt())
            setOnClickListener { showContextMenu(it) }
        }
        topBar.addView(btnMenu)
        root.addView(topBar)

        listView = ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(Color.parseColor("#EEEEEE"))
            dividerHeight = 1
            adapter = this@DexEditorActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                onRowClicked(rows.getOrNull(position) ?: return@setOnItemClickListener)
            }
        }
        root.addView(listView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        loadWorkingDex()
    }

    private fun loadWorkingDex() {
        val progress = MtDialogs.showProgressDialog(this, "Dex 编辑器", "正在加载 ${dexEntry ?: sourceFile.name}...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val tmp = File(cacheDir, "dex_editor_${System.currentTimeMillis()}.dex")
                    DexAdvancedEngine.copyDexToFile(sourceFile, dexEntry, tmp)
                    workingDex = tmp
                    System.gc()
                    val nativeStrs = SdNativeEngine.readDexStrings(tmp.absolutePath)
                    val nativeClsDescs = SdNativeEngine.readDexClasses(tmp.absolutePath)
                    if (nativeStrs != null && nativeClsDescs != null) {
                        val cls = nativeClsDescs
                            .asSequence()
                            .map { desc ->
                                val full = if (desc.startsWith("L") && desc.endsWith(";")) {
                                    desc.substring(1, desc.length - 1).replace('/', '.')
                                } else {
                                    desc
                                }
                                com.shadiao.manager.decompiler.DexClassItem(descriptor = desc, fullName = full)
                            }
                            .sortedBy { it.fullName }
                            .toList()
                        nativeStrs to cls
                    } else {
                        val dexFile = com.android.tools.smali.dexlib2.DexFileFactory.loadDexFile(
                            workingDex,
                            com.android.tools.smali.dexlib2.Opcodes.getDefault()
                        )
                        val strs = ArrayList<String>(dexFile.stringSection.size)
                        for (s in dexFile.stringSection) {
                            strs.add(s)
                        }
                        val cls = dexFile.classes
                            .asSequence()
                            .map { c ->
                                val desc = c.type
                                val full = if (desc.startsWith("L") && desc.endsWith(";")) {
                                    desc.substring(1, desc.length - 1).replace('/', '.')
                                } else {
                                    desc
                                }
                                com.shadiao.manager.decompiler.DexClassItem(descriptor = desc, fullName = full)
                            }
                            .sortedBy { it.fullName }
                            .toList()
                        strs to cls
                    }
                }
            }
            progress.dismiss()
            res.onSuccess { (strs, cls) ->
                stringPool.clear()
                stringPool.addAll(strs)
                classes.clear()
                classes.addAll(cls)
                renderScreen(Screen.ROOT)
            }.onFailure { err ->
                AlertDialog.Builder(this@DexEditorActivity)
                    .setTitle("加载 DEX 失败")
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
                tvTitle.text = "Dex 编辑器"
                tvSub.text = "${dexEntry ?: sourceFile.name} · ${classes.size} 类 · ${stringPool.size} 常量"
                rows.add(RowItem("C", Color.parseColor("#1976D2"), "类列表", "共 ${classes.size} 个类", "CLASS_LIST"))
                rows.add(RowItem("S", Color.parseColor("#00897B"), "字符常量池", "共 ${stringPool.size} 条字符串", "STRING_POOL"))
            }
            Screen.STRING_POOL -> {
                tvTitle.text = "字符常量池"
                val shown = if (stringFilter.isBlank()) {
                    stringPool.indices.toList()
                } else {
                    stringPool.indices.filter { idx ->
                        val cur = stringReplacements[stringPool[idx]] ?: stringPool[idx]
                        cur.contains(stringFilter, ignoreCase = true)
                    }
                }
                tvSub.text = "显示 ${shown.size} / ${stringPool.size} 条" + if (stringFilter.isNotBlank()) " · 过滤：$stringFilter" else ""
                for (idx in shown.take(2000)) {
                    val orig = stringPool[idx]
                    val cur = stringReplacements[orig] ?: orig
                    val editedTag = if (stringReplacements.containsKey(orig)) " [已修改]" else ""
                    rows.add(RowItem("", 0, cur.ifEmpty { "(空字符串)" }, "索引 #$idx$editedTag", idx))
                }
            }
            Screen.CLASS_LIST -> {
                tvTitle.text = "类列表"
                val filtered = if (classFilter.isBlank()) classes else classes.filter {
                    it.fullName.contains(classFilter, true) || it.descriptor.contains(classFilter, true)
                }
                tvSub.text = "共 ${filtered.size} 个类" + if (classFilter.isNotBlank()) " · 过滤：$classFilter" else ""
                for (c in filtered.take(2500)) {
                    val title = if (fullPackageMode) c.fullName else c.fullName.substringAfterLast('.')
                    rows.add(RowItem("C", Color.parseColor("#1976D2"), title, c.descriptor, c))
                }
            }
            Screen.CLASS_DETAIL -> {
                val simple = currentClassDescriptor.removePrefix("L").removeSuffix(";").substringAfterLast('/')
                tvTitle.text = simple
                tvSub.text = currentClassDescriptor
                val info = currentClassInfo
                rows.add(RowItem("I", Color.parseColor("#1E88E5"), "类信息", info?.accessText ?: "查看或修改类访问修饰符、父类、接口", "INFO"))
                rows.add(RowItem("F", Color.parseColor("#EF6C00"), "字段列表", "共 ${currentFields.size} 个字段", "FIELDS"))
                rows.add(RowItem("M", Color.parseColor("#E53935"), "方法列表", "共 ${currentMethods.size} 个方法", "METHODS"))
                rows.add(RowItem("J", Color.parseColor("#546E7A"), "反编译", "反编译为 Java 源码查看", "JAVA"))
            }
            Screen.FIELD_LIST -> {
                tvTitle.text = "字段列表"
                tvSub.text = "${currentFields.size} 个字段"
                for (f in currentFields) {
                    val valNote = if (f.initialValueText.isNotBlank()) " = ${f.initialValueText}" else ""
                    rows.add(RowItem("F", Color.parseColor("#EF6C00"), f.name, "${f.type} · ${f.accessText}$valNote", f))
                }
            }
            Screen.METHOD_LIST -> {
                tvTitle.text = "方法列表"
                tvSub.text = "${currentMethods.size} 个方法"
                for (m in currentMethods) {
                    rows.add(RowItem("M", Color.parseColor("#E53935"), m.name, "${m.signature} · ${m.accessText}", m))
                }
            }
        }
        adapter.notifyDataSetChanged()
    }

    private fun onRowClicked(item: RowItem) {
        when (screen) {
            Screen.ROOT -> when (item.tag) {
                "CLASS_LIST" -> renderScreen(Screen.CLASS_LIST)
                "STRING_POOL" -> renderScreen(Screen.STRING_POOL)
            }
            Screen.STRING_POOL -> {
                val idx = item.tag as? Int ?: return
                val orig = stringPool[idx]
                val cur = stringReplacements[orig] ?: orig
                val input = EditText(this).apply { setText(cur) }
                AlertDialog.Builder(this)
                    .setTitle("编辑")
                    .setView(wrapDialogPadding(input))
                    .setPositiveButton("确定") { _, _ ->
                        val next = input.text.toString()
                        if (next != orig) {
                            stringReplacements[orig] = next
                            hasUnsavedChanges = true
                        } else {
                            stringReplacements.remove(orig)
                        }
                        renderScreen(Screen.STRING_POOL)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            Screen.CLASS_LIST -> {
                val cls = item.tag as? com.shadiao.manager.decompiler.DexClassItem ?: return
                openClassDetail(cls.descriptor)
            }
            Screen.CLASS_DETAIL -> when (item.tag) {
                "INFO" -> showEditClassInfoDialog()
                "FIELDS" -> renderScreen(Screen.FIELD_LIST)
                "METHODS" -> renderScreen(Screen.METHOD_LIST)
                "JAVA" -> {
                    startActivity(Intent(this, CodeViewerActivity::class.java).apply {
                        putExtra(CodeViewerActivity.EXTRA_TITLE, currentClassDescriptor.removePrefix("L").removeSuffix(";").substringAfterLast('/') + ".java")
                        putExtra(CodeViewerActivity.EXTRA_APK_PATH, workingDex.absolutePath)
                        putExtra(CodeViewerActivity.EXTRA_DEX_NAME, "")
                        putExtra(CodeViewerActivity.EXTRA_CLASS_DESCRIPTOR, currentClassDescriptor)
                        putExtra(CodeViewerActivity.EXTRA_MODE, CodeViewerActivity.MODE_CLASS)
                    })
                }
            }
            Screen.FIELD_LIST -> {
                val f = item.tag as? DexAdvancedEngine.FieldModel ?: return
                showEditFieldDialog(f)
            }
            Screen.METHOD_LIST -> {
                val smali = runCatching {
                    decompiler.decompileClassToSmali(workingDex, "", currentClassDescriptor)
                }.getOrElse { "; 反编译失败：${it.message}" }
                startActivity(Intent(this, CodeEditorActivity::class.java).apply {
                    putExtra(CodeEditorActivity.EXTRA_TITLE, currentClassDescriptor.removePrefix("L").removeSuffix(";").substringAfterLast('/') + ".smali")
                    putExtra(CodeEditorActivity.EXTRA_CONTENT, smali)
                    putExtra(CodeEditorActivity.EXTRA_IS_SMALI, true)
                })
            }
        }
    }

    private fun openClassDetail(descriptor: String) {
        val progress = MtDialogs.showProgressDialog(this, "读取类信息", descriptor)
        lifecycleScope.launch {
            val detail = withContext(Dispatchers.IO) {
                DexAdvancedEngine.readClassDetail(workingDex, null, descriptor)
            }
            progress.dismiss()
            if (detail == null) {
                Toast.makeText(this@DexEditorActivity, "找不到类：$descriptor", Toast.LENGTH_SHORT).show()
                return@launch
            }
            currentClassDescriptor = descriptor
            currentClassInfo = detail.first
            currentFields.clear()
            currentFields.addAll(detail.second)
            currentMethods.clear()
            currentMethods.addAll(detail.third)
            renderScreen(Screen.CLASS_DETAIL)
        }
    }

    private fun showEditClassInfoDialog() {
        val info = currentClassInfo ?: return
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
        }
        fun fieldRow(label: String, initial: String): EditText {
            box.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(Color.parseColor("#616161"))
            })
            val et = EditText(this).apply { setText(initial) }
            box.addView(et)
            return et
        }
        val etAccess = fieldRow("访问修饰符", info.accessText)
        val etSuper = fieldRow("父类", info.superclass)
        val etInterfaces = fieldRow("接口", info.interfaces.joinToString(", "))
        val etSource = fieldRow("源文件", info.sourceFile)

        AlertDialog.Builder(this)
            .setTitle("类信息")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val progress = MtDialogs.showProgressDialog(this, "保存类信息", "正在更新 DEX...")
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val out = File(cacheDir, "dex_cls_${System.currentTimeMillis()}.dex")
                            DexAdvancedEngine.rewriteClassInfo(
                                workingDex,
                                null,
                                currentClassDescriptor,
                                etAccess.text.toString(),
                                etSuper.text.toString(),
                                etInterfaces.text.toString().split(",").map { it.trim() },
                                etSource.text.toString(),
                                out
                            )
                            out.copyTo(workingDex, overwrite = true)
                            out.delete()
                        }
                    }
                    progress.dismiss()
                    res.onSuccess {
                        hasUnsavedChanges = true
                        openClassDetail(currentClassDescriptor)
                    }.onFailure {
                        Toast.makeText(this@DexEditorActivity, "修改失败：${it.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEditFieldDialog(existing: DexAdvancedEngine.FieldModel?) {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
        }
        fun fieldRow(label: String, initial: String): EditText {
            box.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(Color.parseColor("#616161"))
            })
            val et = EditText(this).apply { setText(initial) }
            box.addView(et)
            return et
        }
        val etAccess = fieldRow("访问修饰符", existing?.accessText ?: "public static")
        val etName = fieldRow("字段名称", existing?.name ?: "newField")
        val etDesc = fieldRow("描述符", existing?.type ?: "Ljava/lang/String;")
        val etVal = fieldRow("常量值", existing?.initialValueText ?: "")

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新建字段" else "字段")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val progress = MtDialogs.showProgressDialog(this, "保存字段", "正在写入 DEX...")
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val out = File(cacheDir, "dex_fld_${System.currentTimeMillis()}.dex")
                            DexAdvancedEngine.upsertClassField(
                                workingDex,
                                null,
                                currentClassDescriptor,
                                existing?.name,
                                existing?.type,
                                etAccess.text.toString(),
                                etName.text.toString(),
                                etDesc.text.toString(),
                                etVal.text.toString(),
                                out
                            )
                            out.copyTo(workingDex, overwrite = true)
                            out.delete()
                        }
                    }
                    progress.dismiss()
                    res.onSuccess {
                        hasUnsavedChanges = true
                        openClassDetail(currentClassDescriptor)
                    }.onFailure {
                        Toast.makeText(this@DexEditorActivity, "保存字段失败：${it.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showContextMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        when (screen) {
            Screen.STRING_POOL -> {
                popup.menu.add("保存")
                popup.menu.add("过滤")
                popup.menu.add("替换")
                popup.menu.add("退出")
            }
            Screen.CLASS_LIST -> {
                popup.menu.add("搜索常量")
                popup.menu.add("搜索申明")
                popup.menu.add("搜索代码")
                popup.menu.add("死代码清理 (NOP)")
                popup.menu.add("完整包名").apply {
                    isCheckable = true
                    isChecked = fullPackageMode
                }
                popup.menu.add("保存")
                popup.menu.add("退出")
            }
            Screen.CLASS_DETAIL -> {
                popup.menu.add("搜索常量")
                popup.menu.add("搜索代码")
                popup.menu.add("保存")
                popup.menu.add("退出")
            }
            Screen.FIELD_LIST -> {
                popup.menu.add("+ 新建")
                popup.menu.add("保存")
                popup.menu.add("退出")
            }
            else -> {
                popup.menu.add("保存")
                popup.menu.add("退出")
            }
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                "保存" -> saveAllChangesToSource()
                "过滤" -> promptFilterDialog()
                "替换" -> promptBatchReplaceStrings()
                "搜索常量" -> promptSearchDialog("搜索常量", mode = "string")
                "搜索申明" -> promptSearchDialog("搜索申明", mode = "decl")
                "搜索代码" -> promptSearchDialog("搜索代码", mode = "code")
                "死代码清理 (NOP)" -> runDeadCodeNopCleanup()
                "完整包名" -> {
                    fullPackageMode = !fullPackageMode
                    renderScreen(Screen.CLASS_LIST)
                }
                "+ 新建" -> showEditFieldDialog(null)
                "退出" -> handleExitAll()
            }
            true
        }
        popup.show()
    }

    private fun runDeadCodeNopCleanup() {
        val progress = MtDialogs.showProgressDialog(this, "DEX 死代码清理 (NOP)", "正在扫描并替换不可达死代码...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val deobf = com.shadiao.manager.decompiler.DexAntiObfuscator()
                    val tmpOut = File(workingDex.parentFile, workingDex.name + ".nop.tmp")
                    val r = deobf.replaceDeadCodeWithNop(workingDex, tmpOut)
                    if (r.nopReplacedCount > 0) tmpOut.copyTo(workingDex, overwrite = true)
                    tmpOut.delete()
                    r.nopReplacedCount to r.touchedMethods
                }
            }
            res.onSuccess { (nops, methods) ->
                progress.finish(true, "已清理 $nops 条死代码指令（涉及 $methods 个方法）")
                if (nops > 0) {
                    hasUnsavedChanges = true
                    Toast.makeText(this@DexEditorActivity, "已替换 $nops 条死代码为 NOP，记得点保存写回", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@DexEditorActivity, "未发现可清理的孤立死代码", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                progress.finish(false, err.message ?: "清理失败")
            }
        }
    }

    private fun promptFilterDialog() {
        val input = EditText(this).apply {
            setText(if (screen == Screen.STRING_POOL) stringFilter else classFilter)
            hint = "输入关键字（留空显示全部）"
        }
        AlertDialog.Builder(this)
            .setTitle("过滤")
            .setView(wrapDialogPadding(input))
            .setPositiveButton("确定") { _, _ ->
                if (screen == Screen.STRING_POOL) stringFilter = input.text.toString()
                else classFilter = input.text.toString()
                renderScreen(screen)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptBatchReplaceStrings() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
        }
        val etFind = EditText(this).apply { hint = "查找文本" }
        val etRepl = EditText(this).apply { hint = "替换为" }
        box.addView(etFind)
        box.addView(etRepl)
        AlertDialog.Builder(this)
            .setTitle("替换")
            .setView(box)
            .setPositiveButton("确定") { _, _ ->
                val find = etFind.text.toString()
                val repl = etRepl.text.toString()
                if (find.isEmpty()) return@setPositiveButton
                var count = 0
                for (orig in stringPool) {
                    val cur = stringReplacements[orig] ?: orig
                    if (cur.contains(find)) {
                        stringReplacements[orig] = cur.replace(find, repl)
                        count++
                    }
                }
                if (count > 0) hasUnsavedChanges = true
                Toast.makeText(this, "已替换 $count 条常量", Toast.LENGTH_SHORT).show()
                renderScreen(Screen.STRING_POOL)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptSearchDialog(title: String, mode: String) {
        val input = EditText(this).apply { hint = "输入要搜索的关键字" }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(wrapDialogPadding(input))
            .setPositiveButton("搜索") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                val progress = MtDialogs.showProgressDialog(this, title, "正在搜索 \"$q\"...")
                lifecycleScope.launch {
                    val hits = withContext(Dispatchers.IO) {
                        when (mode) {
                            "decl" -> classes.filter { it.fullName.contains(q, true) || it.descriptor.contains(q, true) }
                                .take(200)
                                .map { it.fullName to it.descriptor }
                            else -> DexGlobalSearcher(decompiler).searchAcrossDex(workingDex, q)
                                .take(200)
                                .map { "${it.classFullName}\n${it.detail}" to it.classDescriptor }
                        }
                    }
                    progress.dismiss()
                    if (hits.isEmpty()) {
                        Toast.makeText(this@DexEditorActivity, "未找到匹配结果", Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                    AlertDialog.Builder(this@DexEditorActivity)
                        .setTitle("$title (${hits.size})")
                        .setItems(hits.map { it.first }.toTypedArray()) { _, which ->
                            openClassDetail(hits[which].second)
                        }
                        .setNegativeButton("关闭", null)
                        .show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun saveAllChangesToSource(finishAfter: Boolean = false) {
        val progress = MtDialogs.showProgressDialog(this, "正在保存 DEX", "正在重新写入并打包...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val finalDex = File(cacheDir, "dex_final_${System.currentTimeMillis()}.dex")
                    if (stringReplacements.isNotEmpty()) {
                        DexAdvancedEngine.rewriteDexStrings(workingDex, null, stringReplacements, finalDex)
                    } else {
                        workingDex.copyTo(finalDex, overwrite = true)
                    }

                    if (dexEntry.isNullOrBlank()) {
                        finalDex.copyTo(sourceFile, overwrite = true)
                        finalDex.delete()
                        sourceFile.absolutePath
                    } else {
                        val settings = AppSettings(this@DexEditorActivity)
                        if (settings.autoBackupOnModify) ApkBackupManager(filesDir).backupBeforeModify(sourceFile)
                        val outApk = File(sourceFile.parentFile ?: filesDir, "${sourceFile.nameWithoutExtension}_dex_edited.apk")
                        val repacker = ApkRepacker()
                        repacker.openBundledKeystore(this@DexEditorActivity).use { ks ->
                            repacker.repackAndSign(sourceFile, outApk, mapOf(dexEntry!! to finalDex), ks)
                        }
                        finalDex.delete()
                        outApk.absolutePath
                    }
                }
            }
            progress.dismiss()
            res.onSuccess { outPath ->
                hasUnsavedChanges = false
                Toast.makeText(this@DexEditorActivity, "已保存：$outPath", Toast.LENGTH_LONG).show()
                if (finishAfter) finish()
            }.onFailure { err ->
                AlertDialog.Builder(this@DexEditorActivity)
                    .setTitle("保存失败")
                    .setMessage(err.message ?: "未知错误")
                    .setPositiveButton("知道了", null)
                    .show()
            }
        }
    }

    private fun handleBackPressed() {
        when (screen) {
            Screen.FIELD_LIST, Screen.METHOD_LIST -> renderScreen(Screen.CLASS_DETAIL)
            Screen.CLASS_DETAIL -> renderScreen(Screen.CLASS_LIST)
            Screen.CLASS_LIST, Screen.STRING_POOL -> renderScreen(Screen.ROOT)
            Screen.ROOT -> handleExitAll()
        }
    }

    private fun handleExitAll() {
        if (!hasUnsavedChanges) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("提示")
            .setMessage("是否保存文件？")
            .setPositiveButton("保存并退出") { _, _ -> saveAllChangesToSource(finishAfter = true) }
            .setNegativeButton("直接退出") { _, _ -> finish() }
            .show()
    }

    override fun onBackPressed() {
        handleBackPressed()
    }

    private fun wrapDialogPadding(v: View): LinearLayout {
        val d = resources.displayMetrics.density
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (6 * d).toInt())
            addView(v)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing && ::workingDex.isInitialized) runCatching { workingDex.delete() }
    }
}
