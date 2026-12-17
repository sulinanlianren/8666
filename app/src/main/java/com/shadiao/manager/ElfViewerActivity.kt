package com.shadiao.manager

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.decompiler.ElfParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

/**
 * SO / ELF 分析器 (#7)：
 * 支持 ELF32/64 头部信息、动态库依赖、节区表、符号表、字符串与 .text 基础反汇编
 */
class ElfViewerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FILE_PATH = "extra_file_path"
        const val EXTRA_APK_PATH = "extra_apk_path"
        const val EXTRA_ENTRY_PATH = "extra_entry_path"
        const val EXTRA_DISPLAY_TITLE = "extra_display_title"
    }

    private lateinit var tvTitle: TextView
    private lateinit var tvSub: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var etSearch: EditText
    private lateinit var contentTv: TextView
    private val tabButtons = mutableListOf<TextView>()

    private var elfInfo: ElfParser.ElfInfo? = null
    private var currentTab = 0
    private var currentPage = 0
    private var totalPages = 1
    private val pageSize = 200
    private lateinit var tvPageInfo: TextView
    private lateinit var pageBar: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#262626")

        val filePath = intent.getStringExtra(EXTRA_FILE_PATH).orEmpty()
        val apkPath = intent.getStringExtra(EXTRA_APK_PATH).orEmpty()
        val entryPath = intent.getStringExtra(EXTRA_ENTRY_PATH).orEmpty()
        val displayTitle = intent.getStringExtra(EXTRA_DISPLAY_TITLE)
            ?: File(entryPath.ifEmpty { filePath }).name.ifEmpty { "SO/ELF 分析" }

        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#14171D"))
        }

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1E232B"))
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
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
            text = displayTitle
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        tvSub = TextView(this).apply {
            text = "正在解析 ELF 结构..."
            textSize = 11.5f
            setTextColor(Color.parseColor("#90A4AE"))
            maxLines = 1
        }
        col.addView(tvTitle)
        col.addView(tvSub)
        toolbar.addView(btnBack)
        toolbar.addView(col)

        if (filePath.isNotEmpty() && File(filePath).isFile) {
            val btnPatch = TextView(this).apply {
                text = "改指令"
                textSize = 12f
                setTextColor(Color.parseColor("#FFCC80"))
                setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
                setOnClickListener { showPatchInstructionDialog(File(filePath)) }
            }
            toolbar.addView(btnPatch)
            val btnHex = TextView(this).apply {
                text = "十六进制"
                textSize = 12f
                setTextColor(Color.parseColor("#80CBC4"))
                setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
                setOnClickListener {
                    startActivity(
                        Intent(this@ElfViewerActivity, HexEditorActivity::class.java).apply {
                            putExtra(HexEditorActivity.EXTRA_FILE_PATH, filePath)
                        }
                    )
                }
            }
            toolbar.addView(btnHex)
        }
        root.addView(toolbar)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (3 * d).toInt())
        }
        root.addView(progressBar)

        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#1B2028"))
        }
        val labels = listOf("概览/依赖", "节区", "符号表", "字符串", ".text汇编", "Xref", "CFG")
        labels.forEachIndexed { idx, label ->
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding((4 * d).toInt(), (9 * d).toInt(), (4 * d).toInt(), (9 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    currentTab = idx
                    currentPage = 0
                    renderCurrentTab()
                }
            }
            tabButtons.add(tv)
            tabRow.addView(tv)
        }
        root.addView(tabRow)

        etSearch = EditText(this).apply {
            hint = "过滤符号 / 节区 / 字符串..."
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#78909C"))
            setBackgroundColor(Color.parseColor("#1F252F"))
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            isSingleLine = true
        }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                currentPage = 0
                renderCurrentTab()
            }
        })
        root.addView(etSearch)

        pageBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#181D24"))
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
        }
        val btnPrevPage = TextView(this).apply {
            text = "◀ 上一页"
            textSize = 12f
            setTextColor(Color.parseColor("#80CBC4"))
            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
            setOnClickListener {
                if (currentPage > 0) {
                    currentPage--
                    renderCurrentTab()
                }
            }
        }
        tvPageInfo = TextView(this).apply {
            text = "第 1 / 1 页"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#B0BEC5"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnNextPage = TextView(this).apply {
            text = "下一页 ▶"
            textSize = 12f
            setTextColor(Color.parseColor("#80CBC4"))
            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
            setOnClickListener {
                if (currentPage + 1 < totalPages) {
                    currentPage++
                    renderCurrentTab()
                }
            }
        }
        pageBar.addView(btnPrevPage)
        pageBar.addView(tvPageInfo)
        pageBar.addView(btnNextPage)
        root.addView(pageBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        contentTv = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E0E6ED"))
            setTextIsSelectable(true)
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (20 * d).toInt())
        }
        scroll.addView(contentTv)
        root.addView(scroll)
        setContentView(root)

        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    if (apkPath.isNotEmpty() && entryPath.isNotEmpty()) {
                        val bytes = ZipFile(File(apkPath)).use { zf ->
                            val e = zf.getEntry(entryPath) ?: throw IllegalArgumentException("找不到条目: $entryPath")
                            zf.getInputStream(e).readBytes()
                        }
                        ElfParser.parseBytes(File(entryPath).name, bytes)
                    } else {
                        ElfParser.parse(File(filePath))
                    }
                }
            }
            progressBar.visibility = View.GONE
            res.onSuccess { info ->
                elfInfo = info
                val arch = if (info.header.is64Bit) "64位" else "32位"
                tvSub.text = "${info.header.machine} · $arch · ${info.sections.size} 节区 · ${info.symbols.size} 符号"
                renderCurrentTab()
            }.onFailure { err ->
                Toast.makeText(this@ElfViewerActivity, "ELF 解析失败：${err.message}", Toast.LENGTH_LONG).show()
                contentTv.text = "ELF 解析失败：${err.message}"
            }
        }
    }

    private fun renderCurrentTab() {
        tabButtons.forEachIndexed { idx, tv ->
            if (idx == currentTab) {
                tv.setTextColor(Color.parseColor("#80CBC4"))
                tv.setTypeface(null, Typeface.BOLD)
            } else {
                tv.setTextColor(Color.parseColor("#90A4AE"))
                tv.setTypeface(null, Typeface.NORMAL)
            }
        }
        val info = elfInfo ?: return
        val q = etSearch.text?.toString().orEmpty().trim().lowercase(Locale.ROOT)

        pageBar.visibility = if (currentTab in 2..6) View.VISIBLE else View.GONE
        contentTv.text = when (currentTab) {
            0 -> buildOverview(info)
            1 -> buildSections(info, q)
            2 -> buildSymbols(info, q)
            3 -> buildStrings(info, q)
            4 -> buildDisasm(info, q)
            5 -> buildXrefs(info, q)
            else -> buildCfg(info, q)
        }
    }

    private fun buildOverview(info: ElfParser.ElfInfo): String = buildString {
        val h = info.header
        append("=== ELF 文件头 ===\n")
        append("文件名：${info.fileName} (${info.fileSize} B)\n")
        append("架构位宽：${if (h.is64Bit) "ELF64" else "ELF32"} (${if (h.isLittleEndian) "小端 Little-Endian" else "大端 Big-Endian"})\n")
        append("文件类型：${h.elfType}\n")
        append("目标指令集：${h.machine}\n")
        append("入口地址：0x${h.entryPoint.toString(16)}\n")
        append("Program Headers：${h.phCount} 个\n")
        append("Section Headers：${h.shCount} 个\n\n")

        append("=== 依赖的动态库 (DT_NEEDED: ${info.neededLibraries.size}) ===\n")
        if (info.neededLibraries.isEmpty()) {
            append("(无)\n")
        } else {
            info.neededLibraries.forEach { append("• $it\n") }
        }
        append("\n=== 程序段 (Program Headers) ===\n")
        info.programHeaders.forEach { ph ->
            append(
                String.format(
                    Locale.US,
                    "%-13s %-4s off=0x%06x vaddr=0x%08x file=%d mem=%d\n",
                    ph.type, ph.flags, ph.offset, ph.vaddr, ph.fileSize, ph.memSize
                )
            )
        }
    }

    private fun buildSections(info: ElfParser.ElfInfo, q: String): String = buildString {
        val list = info.sections.filter { q.isEmpty() || it.name.lowercase(Locale.ROOT).contains(q) || it.type.lowercase(Locale.ROOT).contains(q) }
        append("共 ${list.size} 个节区：\n\n")
        list.forEach { s ->
            append(
                String.format(
                    Locale.US,
                    "[%2d] %-18s %-9s %-3s off=0x%06x addr=0x%08x size=%d\n",
                    s.index, s.name, s.type, s.flags, s.offset, s.addr, s.size
                )
            )
        }
    }

    private fun <T> paginate(list: List<T>): List<T> {
        totalPages = ((list.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        if (currentPage >= totalPages) currentPage = totalPages - 1
        tvPageInfo.text = "第 ${currentPage + 1} / $totalPages 页 (共 ${list.size} 条)"
        val from = currentPage * pageSize
        val to = (from + pageSize).coerceAtMost(list.size)
        return if (from < to) list.subList(from, to) else emptyList()
    }

    private fun buildSymbols(info: ElfParser.ElfInfo, q: String): String = buildString {
        val list = info.symbols.filter { q.isEmpty() || it.name.lowercase(Locale.ROOT).contains(q) }
        val page = paginate(list)
        append("共 ${list.size} 个符号（当前页 ${page.size} 条）：\n\n")
        page.forEach { sym ->
            val src = if (sym.isDynamic) "DYN" else "SYM"
            append(
                String.format(
                    Locale.US,
                    "[%s] %-6s %-7s 0x%08x (%4dB) %s\n",
                    src, sym.binding, sym.type, sym.value, sym.size, sym.name
                )
            )
        }
    }

    private fun buildStrings(info: ElfParser.ElfInfo, q: String): String = buildString {
        val list = info.strings.filter { q.isEmpty() || it.value.lowercase(Locale.ROOT).contains(q) }
        val page = paginate(list)
        append("共 ${list.size} 条可读字符串（当前页 ${page.size} 条）：\n\n")
        page.forEach { st ->
            append(String.format(Locale.US, "[%s +0x%06x] %s\n", st.sectionName, st.offset, st.value))
        }
    }

    private fun buildXrefs(info: ElfParser.ElfInfo, q: String): String = buildString {
        val list = if (q.isEmpty()) info.xrefs else info.xrefs.filter {
            it.kind.lowercase(Locale.ROOT).contains(q) ||
                it.targetLabel.lowercase(Locale.ROOT).contains(q) ||
                it.fromAddr.toString(16).contains(q)
        }
        append("共 ${list.size} 条交叉引用 (BL 调用 / ADRP+ADD 字符串)：\n\n")
        list.take(500).forEach { x ->
            append(String.format(Locale.US, "0x%08X  [%-3s] -> 0x%08X  %s\n", x.fromAddr, x.kind, x.targetAddr, x.targetLabel))
        }
        if (list.isEmpty()) append("（未检测到 AArch64 BL/字符串交叉引用）\n")
    }

    private fun buildDisasm(info: ElfParser.ElfInfo, q: String): String {
        val lines = info.textDisassembly.lineSequence()
            .filter { q.isEmpty() || it.startsWith(";") || it.lowercase(Locale.ROOT).contains(q) }
            .toList()
        return paginate(lines).joinToString("\n")
    }

    private fun buildCfg(info: ElfParser.ElfInfo, q: String): String = buildString {
        val list = if (q.isEmpty()) info.cfgBlocks else info.cfgBlocks.filter {
            it.startAddr.toString(16).contains(q) ||
                it.terminator.lowercase(Locale.ROOT).contains(q) ||
                it.edges.any { e -> e.toString(16).contains(q) }
        }
        append("共 ${list.size} 个 AArch64 基本块 (CFG)：\n\n")
        list.forEachIndexed { idx, b ->
            val edgeStr = if (b.edges.isEmpty()) "EXIT" else b.edges.joinToString(", ") { "0x${it.toString(16)}" }
            append(
                String.format(
                    Locale.US,
                    "[BB#%03d] 0x%08X .. 0x%08X (%d 条指令)\n  终结: %s\n  跳转: -> %s\n\n",
                    idx, b.startAddr, b.endAddr, b.insnCount, b.terminator, edgeStr
                )
            )
        }
        if (list.isEmpty()) append("（未检测到 AArch64 基本块，可能不是 arm64-v8a ELF 或无 .text 节区）\n")
    }

    private fun showPatchInstructionDialog(soFile: File) {
        val info = elfInfo ?: return
        val textSec = info.sections.firstOrNull { it.name == ".text" }
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (4 * d).toInt())
        }
        val etAddr = EditText(this).apply {
            hint = "目标虚拟地址 (如 0x${textSec?.addr?.toString(16) ?: "1000"})"
            setText(textSec?.let { "0x${it.addr.toString(16)}" } ?: "")
            isSingleLine = true
        }
        val etAsm = EditText(this).apply {
            hint = "新指令 (如 NOP / RET / MOV W0, #1 / B 0x... / 0xD503201F)"
            setText("NOP")
            isSingleLine = true
        }
        box.addView(etAddr)
        box.addView(etAsm)

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("直接修改 SO 指令 (${if (info.header.machine.contains("AArch64")) "ARM64" else "ARM32"} · 自动备份)")
            .setMessage("支持 NOP、RET、MOV/MOVZ Wd/Xd,#imm、B/BL 0x目标、或 .word/0x机器码。")
            .setView(box)
            .setPositiveButton("写入并刷新") { _, _ ->
                val addrStr = etAddr.text.toString().trim().uppercase(Locale.US)
                val vaddr = runCatching {
                    if (addrStr.startsWith("0X")) addrStr.removePrefix("0X").toLong(16) else addrStr.toLong(10)
                }.getOrNull()
                if (vaddr == null) {
                    Toast.makeText(this, "地址格式无效", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val asmStr = etAsm.text.toString().trim()
                val isArm64 = info.header.machine.contains("AArch64")
                val machineCode = ElfParser.assembleInstruction(isArm64, asmStr, vaddr)
                if (machineCode == null) {
                    Toast.makeText(this, "不支持或无法编码该指令：$asmStr", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        runCatching {
                            val msg = ElfParser.patchTextInstruction(soFile, vaddr, machineCode)
                            val updated = ElfParser.parse(soFile)
                            msg to updated
                        }
                    }
                    res.onSuccess { (msg, updated) ->
                        elfInfo = updated
                        renderCurrentTab()
                        Toast.makeText(this@ElfViewerActivity, msg, Toast.LENGTH_LONG).show()
                    }.onFailure { err ->
                        Toast.makeText(this@ElfViewerActivity, "写入失败：${err.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

}
