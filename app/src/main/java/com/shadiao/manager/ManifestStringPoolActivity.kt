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
import androidx.lifecycle.lifecycleScope
import com.reandroid.apk.ApkModule
import com.shadiao.manager.decompiler.XmlResourceDecoder
import com.shadiao.manager.repacker.ApkBackupManager
import com.shadiao.manager.repacker.ApkRepacker
import com.shadiao.manager.ui.MtDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 1:1 对齐 MT 管理器「AndroidManifest.xml -> 字符常量池」：
 * - 列出 Manifest 二进制 XML 字符串常量池
 * - 支持点击编辑、过滤、批量替换、保存写回 APK
 * - 右上菜单「</> 源码」一键切到反编译源码查看
 */
class ManifestStringPoolActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_APK_PATH = "extra_apk_path"
        const val EXTRA_ENTRY_PATH = "extra_entry_path"
    }

    private lateinit var apkFile: File
    private var entryPath: String = "AndroidManifest.xml"
    private lateinit var tvSub: TextView
    private lateinit var listView: ListView

    private val stringPool = mutableListOf<String>()
    private val replacements = linkedMapOf<String, String>()
    private var filter = ""

    private val shownIndices = mutableListOf<Int>()

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = shownIndices.size
        override fun getItem(position: Int): Any = stringPool[shownIndices[position]]
        override fun getItemId(position: Int): Long = shownIndices[position].toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val d = resources.displayMetrics.density
            val idx = shownIndices[position]
            val orig = stringPool[idx]
            val cur = replacements[orig] ?: orig
            val changed = replacements.containsKey(orig)
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@ManifestStringPoolActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
            }
            row.removeAllViews()
            row.setBackgroundColor(if (changed) Color.parseColor("#FFF8E1") else Color.WHITE)
            row.addView(TextView(this@ManifestStringPoolActivity).apply {
                text = cur.ifEmpty { "(空)" }
                textSize = 14f
                setTextColor(Color.parseColor("#212121"))
                maxLines = 2
            })
            if (changed) {
                row.addView(TextView(this@ManifestStringPoolActivity).apply {
                    text = "原值：$orig"
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#EF6C00"))
                })
            }
            return row
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        apkFile = File(intent.getStringExtra(EXTRA_APK_PATH).orEmpty())
        entryPath = intent.getStringExtra(EXTRA_ENTRY_PATH)?.takeIf { it.isNotBlank() } ?: "AndroidManifest.xml"
        if (!apkFile.isFile) {
            Toast.makeText(this, "APK 不存在", Toast.LENGTH_SHORT).show()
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
            setOnClickListener { finish() }
        })
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = (8 * d).toInt() }
        }
        col.addView(TextView(this).apply {
            text = "字符常量池"
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        tvSub = TextView(this).apply {
            text = entryPath
            textSize = 11.5f
            setTextColor(Color.parseColor("#B0BEC5"))
        }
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
            divider = android.graphics.drawable.ColorDrawable(Color.parseColor("#EEEEEE"))
            dividerHeight = 1
            adapter = this@ManifestStringPoolActivity.adapter
            setOnItemClickListener { _, _, pos, _ ->
                val idx = shownIndices.getOrNull(pos) ?: return@setOnItemClickListener
                val orig = stringPool[idx]
                val cur = replacements[orig] ?: orig
                val et = EditText(this@ManifestStringPoolActivity).apply { setText(cur) }
                AlertDialog.Builder(this@ManifestStringPoolActivity)
                    .setTitle("编辑")
                    .setView(et)
                    .setPositiveButton("确定") { _, _ ->
                        val v = et.text.toString()
                        if (v != orig) replacements[orig] = v else replacements.remove(orig)
                        refreshList()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
        root.addView(listView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        loadStrings()
    }

    private fun loadStrings() {
        val progress = MtDialogs.showProgressDialog(this, "读取常量池", "正在解析 $entryPath...")
        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching {
                    ApkModule.loadApkFile(apkFile).use { mod ->
                        val xmlBlock = mod.loadResXmlDocument(entryPath)
                        val pool = xmlBlock.stringPool
                        (0 until pool.size()).map { i -> pool.get(i).get() ?: "" }
                    }
                }.getOrElse {
                    val xml = XmlResourceDecoder().decodeXml(apkFile, entryPath)
                    Regex("\"([^\"]+)\"").findAll(xml).map { it.groupValues[1] }.distinct().toList()
                }
            }
            progress.dismiss()
            stringPool.clear()
            stringPool.addAll(list)
            refreshList()
        }
    }

    private fun refreshList() {
        shownIndices.clear()
        for (i in stringPool.indices) {
            val s = replacements[stringPool[i]] ?: stringPool[i]
            if (filter.isBlank() || s.contains(filter, true)) shownIndices.add(i)
        }
        tvSub.text = "$entryPath · ${shownIndices.size} 条"
        adapter.notifyDataSetChanged()
    }

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        listOf("保存", "过滤", "替换", "</> 源码", "退出").forEach { popup.menu.add(it) }
        popup.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                "保存" -> saveChanges()
                "过滤" -> {
                    val et = EditText(this).apply { setText(filter); hint = "输入关键字（留空显示全部）" }
                    AlertDialog.Builder(this).setTitle("过滤").setView(et)
                        .setPositiveButton("确定") { _, _ -> filter = et.text.toString(); refreshList() }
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
                            val f = etFind.text.toString(); val r = etRepl.text.toString()
                            if (f.isNotEmpty()) {
                                stringPool.forEach { s ->
                                    val cur = replacements[s] ?: s
                                    if (cur.contains(f)) replacements[s] = cur.replace(f, r)
                                }
                                refreshList()
                            }
                        }.setNegativeButton("取消", null).show()
                }
                "</> 源码" -> {
                    startActivity(Intent(this, CodeViewerActivity::class.java).apply {
                        putExtra(CodeViewerActivity.EXTRA_TITLE, entryPath)
                        putExtra(CodeViewerActivity.EXTRA_APK_PATH, apkFile.absolutePath)
                        putExtra(CodeViewerActivity.EXTRA_ENTRY_PATH, entryPath)
                        putExtra(CodeViewerActivity.EXTRA_MODE, CodeViewerActivity.MODE_XML)
                    })
                }
                "退出" -> finish()
            }
            true
        }
        popup.show()
    }

    private fun saveChanges() {
        if (replacements.isEmpty()) {
            Toast.makeText(this, "没有待保存的修改", Toast.LENGTH_SHORT).show()
            return
        }
        val progress = MtDialogs.showProgressDialog(this, "保存 Manifest", "正在写回并签名 APK...")
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    ApkBackupManager(filesDir).backupBeforeModify(apkFile)
                    val unsigned = File(cacheDir, "manifest_pool_${System.currentTimeMillis()}.apk")
                    val outApk = File(apkFile.parentFile ?: filesDir, "${apkFile.nameWithoutExtension}_manifest_edited.apk")
                    ApkModule.loadApkFile(apkFile).use { mod ->
                        val doc = mod.loadResXmlDocument(entryPath)
                        val pool = doc.stringPool
                        for (i in 0 until pool.size()) {
                            val item = pool.get(i)
                            val cur = item.get() ?: continue
                            val next = replacements[cur]
                            if (next != null && next != cur) item.set(next)
                        }
                        doc.refresh()
                        mod.writeApk(unsigned)
                    }
                    val repacker = ApkRepacker()
                    repacker.openBundledKeystore(this@ManifestStringPoolActivity).use { ks ->
                        repacker.repackAndSign(unsigned, outApk, emptyMap(), ks)
                    }
                    unsigned.delete()
                    outApk.absolutePath
                }
            }
            progress.dismiss()
            res.onSuccess { path ->
                Toast.makeText(this@ManifestStringPoolActivity, "已保存：$path", Toast.LENGTH_LONG).show()
            }.onFailure { err ->
                Toast.makeText(this@ManifestStringPoolActivity, "保存失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
