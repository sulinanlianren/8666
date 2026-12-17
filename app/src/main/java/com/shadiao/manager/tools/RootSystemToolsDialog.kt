package com.shadiao.manager.tools

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.shadiao.manager.browser.RootShellHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Root 深度系统权限工具面板：
 * 1) 优先通过 SDNative v4.7 (C++20) 读取 /proc/mounts 挂载状态与文件 lstat/SELinux 属性
 * 2) 提权操作走 RootShellHelper (su / Shizuku) 执行 remount、setenforce、chmod/chown/chcon
 */
object RootSystemToolsDialog {

    fun showRootSystemPanel(context: Context) {
        val d = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (14 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
        }

        val statusTv = TextView(context).apply {
            text = "正在通过 SDNative C++ 引擎读取系统挂载与权限状态..."
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#212121"))
        }
        val scroll = ScrollView(context).apply {
            addView(statusTv)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (240 * d).toInt()
        ))

        val btnRow1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        val btnSysRw = Button(context).apply { text = "挂载 /system 读写" }
        val btnSysRo = Button(context).apply { text = "恢复 /system 只读" }
        btnRow1.addView(btnSysRw, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btnRow1.addView(btnSysRo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(btnRow1)

        val btnRow2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (4 * d).toInt(), 0, 0)
        }
        val btnSelinux = Button(context).apply { text = "切换 SELinux 模式" }
        val btnPathPerm = Button(context).apply { text = "指定路径改权限" }
        btnRow2.addView(btnSelinux, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        btnRow2.addView(btnPathPerm, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(btnRow2)

        val dlg = AlertDialog.Builder(context)
            .setTitle("Root 深度系统权限工具")
            .setView(root)
            .setNegativeButton("关闭", null)
            .create()

        fun refreshStatus() {
            CoroutineScope(Dispatchers.IO).launch {
                val elev = RootShellHelper.getElevationSummary(context)
                val seMode = RootShellHelper.getSelinuxMode()
                val mounts = RootShellHelper.getKeyMounts()
                val text = buildString {
                    appendLine("=== 提权状态 ===")
                    appendLine(elev)
                    appendLine("• SELinux 状态：$seMode")
                    appendLine()
                    appendLine("=== 分区挂载状态 (SDNative 解析) ===")
                    if (mounts.isEmpty()) {
                        appendLine("未读取到系统挂载项")
                    } else {
                        mounts.forEach { m ->
                            val tag = if (m.isReadWrite) "[可读写 RW]" else "[只读 RO]"
                            appendLine("${m.mountPoint}  $tag  (${m.fsType})")
                        }
                    }
                }.trim()
                withContext(Dispatchers.Main) {
                    statusTv.text = text
                    btnSelinux.text = if (seMode.contains("Enforcing", ignoreCase = true)) {
                        "SELinux -> 宽容(Permissive)"
                    } else {
                        "SELinux -> 强制(Enforcing)"
                    }
                }
            }
        }

        btnSysRw.setOnClickListener {
            CoroutineScope(Dispatchers.IO).launch {
                val (ok, msg) = RootShellHelper.remountPartition("/system", writable = true)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    if (ok) refreshStatus()
                }
            }
        }

        btnSysRo.setOnClickListener {
            CoroutineScope(Dispatchers.IO).launch {
                val (ok, msg) = RootShellHelper.remountPartition("/system", writable = false)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    if (ok) refreshStatus()
                }
            }
        }

        btnSelinux.setOnClickListener {
            CoroutineScope(Dispatchers.IO).launch {
                val cur = RootShellHelper.getSelinuxMode()
                val toPermissive = cur.contains("Enforcing", ignoreCase = true)
                val (ok, msg) = RootShellHelper.setSelinuxMode(toPermissive)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    if (ok) refreshStatus()
                }
            }
        }

        btnPathPerm.setOnClickListener {
            val etPath = EditText(context).apply {
                hint = "例如 /system/bin/xxx 或 /data/local/tmp/test"
                setSingleLine(true)
            }
            AlertDialog.Builder(context)
                .setTitle("输入要修改权限的路径")
                .setView(etPath)
                .setPositiveButton("下一步") { _, _ ->
                    val p = etPath.text.toString().trim()
                    if (p.isNotEmpty()) {
                        showFilePermissionsDialog(context, p) { refreshStatus() }
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        dlg.show()
        refreshStatus()
    }

    fun showFilePermissionsDialog(
        context: Context,
        targetPath: String,
        onApplied: (() -> Unit)? = null
    ) {
        val d = context.resources.displayMetrics.density
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (12 * d).toInt(), (18 * d).toInt(), (8 * d).toInt())
        }

        val infoTv = TextView(context).apply {
            text = "路径：$targetPath\n正在读取当前权限与 SELinux 上下文..."
            textSize = 12.5f
            setTextColor(Color.parseColor("#424242"))
            setPadding(0, 0, 0, (8 * d).toInt())
        }
        container.addView(infoTv)

        val roles = listOf("所有者(u)", "用户组(g)", "其他人(o)")
        val perms = listOf("读(r)", "写(w)", "执行(x)")
        val boxes = Array(3) { BooleanArray(3) }
        val cbGrid = Array(3) { arrayOfNulls<CheckBox>(3) }

        val etOctal = EditText(context).apply {
            hint = "八进制权限码，如 0644 / 0755"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText("0644")
        }

        fun syncOctalFromBoxes() {
            var u = 0; var g = 0; var o = 0
            if (cbGrid[0][0]?.isChecked == true) u += 4
            if (cbGrid[0][1]?.isChecked == true) u += 2
            if (cbGrid[0][2]?.isChecked == true) u += 1
            if (cbGrid[1][0]?.isChecked == true) g += 4
            if (cbGrid[1][1]?.isChecked == true) g += 2
            if (cbGrid[1][2]?.isChecked == true) g += 1
            if (cbGrid[2][0]?.isChecked == true) o += 4
            if (cbGrid[2][1]?.isChecked == true) o += 2
            if (cbGrid[2][2]?.isChecked == true) o += 1
            etOctal.setText("0$u$g$o")
        }

        fun applyOctalToBoxes(modeStr: String) {
            val clean = modeStr.trim().takeLast(3).padStart(3, '0')
            val vals = clean.map { it.digitToIntOrNull()?.coerceIn(0, 7) ?: 0 }
            for (r in 0..2) {
                val v = vals[r]
                cbGrid[r][0]?.isChecked = (v and 4) != 0
                cbGrid[r][1]?.isChecked = (v and 2) != 0
                cbGrid[r][2]?.isChecked = (v and 1) != 0
            }
            etOctal.setText("0$clean")
        }

        for (r in 0..2) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(context).apply {
                text = roles[r]
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams((86 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            for (c in 0..2) {
                val cb = CheckBox(context).apply {
                    text = perms[c]
                    textSize = 12.5f
                    setOnCheckedChangeListener { _, _ -> syncOctalFromBoxes() }
                }
                cbGrid[r][c] = cb
                row.addView(cb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            container.addView(row)
        }

        val presetRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
        }
        listOf("0644" to "0644文件", "0755" to "0755执行", "0777" to "0777全开", "0600" to "0600私密").forEach { (code, label) ->
            val btn = Button(context).apply {
                text = label
                textSize = 11f
                setPadding((4 * d).toInt(), 0, (4 * d).toInt(), 0)
                setOnClickListener { applyOctalToBoxes(code) }
            }
            presetRow.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        container.addView(presetRow)

        container.addView(TextView(context).apply { text = "八进制权限码："; textSize = 12.5f })
        container.addView(etOctal)

        val etOwner = EditText(context).apply {
            hint = "所有者 UID:GID（留空不改，如 0:0）"
            setSingleLine(true)
        }
        container.addView(TextView(context).apply { text = "所有者 (UID:GID)："; textSize = 12.5f })
        container.addView(etOwner)

        val etSelinux = EditText(context).apply {
            hint = "SELinux 上下文（留空不改，如 u:object_r:system_file:s0）"
            setSingleLine(true)
        }
        container.addView(TextView(context).apply { text = "SELinux 上下文："; textSize = 12.5f })
        container.addView(etSelinux)

        val cbRecursive = CheckBox(context).apply {
            text = "递归应用到文件夹内所有子文件 (-R)"
            textSize = 12.5f
        }
        container.addView(cbRecursive)

        val scroll = ScrollView(context).apply { addView(container) }

        AlertDialog.Builder(context)
            .setTitle("权限与 SELinux 修改")
            .setView(scroll)
            .setPositiveButton("应用修改") { _, _ ->
                val mode = etOctal.text.toString().trim().ifEmpty { "0644" }
                val owner = etOwner.text.toString().trim().ifEmpty { null }
                val se = etSelinux.text.toString().trim().ifEmpty { null }
                val rec = cbRecursive.isChecked
                CoroutineScope(Dispatchers.IO).launch {
                    val (ok, msg) = RootShellHelper.applyFilePermissions(targetPath, mode, owner, se, rec)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        if (ok) onApplied?.invoke()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()

        CoroutineScope(Dispatchers.IO).launch {
            val info = RootShellHelper.getFilePermInfo(targetPath)
            withContext(Dispatchers.Main) {
                if (info != null) {
                    infoTv.text = "路径：$targetPath\n当前权限：${info.modeOctal}  所有者：${info.uid}:${info.gid}\nSELinux：${info.selinuxContext.ifBlank { "(无)" }}"
                    applyOctalToBoxes(info.modeOctal)
                    etOwner.setText("${info.uid}:${info.gid}")
                    if (info.selinuxContext.isNotBlank()) etSelinux.setText(info.selinuxContext)
                } else {
                    infoTv.text = "路径：$targetPath\n未能直接读取当前权限（修改将自动尝试 Root 提权执行）"
                    applyOctalToBoxes("0644")
                }
            }
        }
    }
}
