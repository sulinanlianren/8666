package com.shadiao.manager

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.browser.RootShellHelper
import com.shadiao.manager.parser.ApkParser
import com.shadiao.manager.repacker.ApkInstaller
import com.shadiao.manager.repacker.BatchPackageInstaller
import com.shadiao.manager.ui.MtDialogs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File

/**
 * 内置 APK 安装器：
 * 优先使用 Shizuku (S 授权) / Root 在软件内直接静默完成安装（不跳系统安装器）；
 * 未授权 Shizuku 时一键弹窗请求授权；无 Shizuku/Root 时自动兜底系统会话安装。
 */
class ApkInstallerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_APK_PATH = "extra_apk_path"
        const val EXTRA_AUTO_START = "extra_auto_start"
        private const val ACTION_INSTALL_COMMIT = "com.shadiao.manager.ACTION_APK_INSTALL_COMMIT"
        private const val REQ_SHIZUKU_INSTALL = 3002
    }

    private lateinit var apkFile: File
    private var parsedPackageName: String = ""
    private var sigMismatchNotice: String? = null
    private var downgradeNotice: String? = null
    private var installReceiverRegistered = false

    private lateinit var ivIcon: ImageView
    private lateinit var tvAppName: TextView
    private lateinit var tvVersionCompare: TextView
    private lateinit var tvDetails: TextView
    private lateinit var tvPerms: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var btnInstall: Button
    private lateinit var btnSystemInstall: Button
    private lateinit var btnOpenApp: Button

    private val shizukuListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_SHIZUKU_INSTALL) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Shizuku 已授权，开始软件内直接安装", Toast.LENGTH_SHORT).show()
                runSilentInAppInstall()
            } else {
                showInstallFailure("Shizuku 授权被拒绝，可点左下角“系统安装”")
            }
        }
    }

    private val installReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
            val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    if (confirmIntent != null) {
                        tvStatus.text = "请在弹出的确认框中点击安装..."
                        runCatching {
                            confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(confirmIntent)
                        }.onFailure {
                            showInstallFailure("无法调起安装确认：${it.message}")
                        }
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> onInstallSucceeded()
                PackageInstaller.STATUS_FAILURE_ABORTED -> showInstallFailure("已取消安装")
                else -> showInstallFailure("安装失败 ($status)：${msg.ifBlank { "签名冲突或版本不兼容" }}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_APK_PATH).orEmpty()
        apkFile = File(path)
        if (!apkFile.isFile) {
            Toast.makeText(this, "APK 文件不存在", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        registerInstallReceiver()
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuListener) }
        buildUi()
        loadApkMetadata()
        refreshInstallModeHint()
    }

    private fun registerInstallReceiver() {
        val filter = IntentFilter(ACTION_INSTALL_COMMIT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(installReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(installReceiver, filter)
        }
        installReceiverRegistered = true
    }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuListener) }
        if (installReceiverRegistered) {
            runCatching { unregisterReceiver(installReceiver) }
            installReceiverRegistered = false
        }
        super.onDestroy()
    }

    private fun buildUi() {
        val d = resources.displayMetrics.density
        window.statusBarColor = Color.parseColor("#1E293B")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F5F7FA"))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding((10 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }
        topBar.addView(TextView(this).apply {
            text = "←"
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding((8 * d).toInt(), (4 * d).toInt(), (12 * d).toInt(), (4 * d).toInt())
            setOnClickListener { finish() }
        })
        topBar.addView(TextView(this).apply {
            text = "SD 内置安装器"
            textSize = 16.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        root.addView(topBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
        }

        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
        }
        ivIcon = ImageView(this).apply {
            val sz = (52 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (14 * d).toInt() }
            setImageResource(R.drawable.ic_mt_apk)
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        tvAppName = TextView(this).apply {
            text = apkFile.nameWithoutExtension
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#212121"))
        }
        tvVersionCompare = TextView(this).apply {
            text = "正在解析 APK 信息..."
            textSize = 12.5f
            setTextColor(Color.parseColor("#1976D2"))
            setPadding(0, (4 * d).toInt(), 0, 0)
        }
        titleCol.addView(tvAppName)
        titleCol.addView(tvVersionCompare)
        headerCard.addView(ivIcon)
        headerCard.addView(titleCol)
        content.addView(headerCard)

        tvDetails = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#37474F"))
            setBackgroundColor(Color.WHITE)
            setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * d).toInt() }
        }
        content.addView(tvDetails)

        tvPerms = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#546E7A"))
            setBackgroundColor(Color.WHITE)
            setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * d).toInt() }
        }
        content.addView(tvPerms)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            visibility = View.GONE
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * d).toInt() }
        }
        content.addView(progressBar)

        tvStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#455A64"))
            setPadding(0, (10 * d).toInt(), 0, 0)
        }
        content.addView(tvStatus)

        scroll.addView(content)
        root.addView(scroll)

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
        }
        btnSystemInstall = Button(this).apply {
            text = "系统安装"
            textSize = 13f
            setOnClickListener { ApkInstaller.installWithSystem(this@ApkInstallerActivity, apkFile) }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (6 * d).toInt()
            }
        }
        btnOpenApp = Button(this).apply {
            text = "打开应用"
            textSize = 13f
            visibility = View.GONE
            setOnClickListener {
                packageManager.getLaunchIntentForPackage(parsedPackageName)?.let { startActivity(it) }
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (6 * d).toInt()
            }
        }
        btnInstall = Button(this).apply {
            text = "立即安装"
            textSize = 14f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1976D2"))
            setOnClickListener { handleInstallClick() }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f)
        }
        footer.addView(btnSystemInstall)
        footer.addView(btnOpenApp)
        footer.addView(btnInstall)
        root.addView(footer)

        setContentView(root)
    }

    private fun refreshInstallModeHint() {
        lifecycleScope.launch {
            val modeText = withContext(Dispatchers.IO) {
                when {
                    RootShellHelper.hasShizukuAccess() -> "当前模式：Shizuku (S) 免跳转软件内直装"
                    RootShellHelper.hasSuAccess() -> "当前模式：Root 免跳转软件内直装"
                    RootShellHelper.isShizukuRunning() -> "检测到 Shizuku 正在运行，点「立即安装」授权后即可软件内直装"
                    else -> "提示：开启 Shizuku 后可完全免跳系统直接安装（未开时将调用系统确认）"
                }
            }
            tvStatus.text = modeText
            tvStatus.setTextColor(
                Color.parseColor(
                    if (modeText.contains("免跳转")) "#2E7D32" else "#455A64"
                )
            )
        }
    }

    private fun loadApkMetadata() {
        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                val icon = MtDialogs.loadApkIcon(this@ApkInstallerActivity, apkFile)
                val info = runCatching { ApkParser().parse(this@ApkInstallerActivity, apkFile) }.getOrNull()
                val installed = info?.packageName?.let { MtDialogs.getInstalledVersionLabel(this@ApkInstallerActivity, it) } ?: "未安装"
                val conflict = info?.packageName?.let { checkInstallConflict(it, info.versionCode.toLong()) }
                Triple(icon, info, installed to conflict)
            }
            val (icon, info, pair) = data
            val installed = pair.first
            val conflict = pair.second
            sigMismatchNotice = conflict?.first
            downgradeNotice = conflict?.second
            if (icon != null) ivIcon.setImageDrawable(icon)
            if (info != null) {
                parsedPackageName = info.packageName
                tvAppName.text = info.appName.ifBlank { apkFile.nameWithoutExtension }
                val warnParts = listOfNotNull(
                    if (sigMismatchNotice != null) "⚠️ 签名不一致" else null,
                    if (downgradeNotice != null) "⚠️ 版本降级" else null
                )
                val warnText = if (warnParts.isEmpty()) "" else "  [" + warnParts.joinToString(" / ") + "]"
                tvVersionCompare.text = "新版本：${info.versionName} (${info.versionCode})  ·  当前：$installed$warnText"
                if (warnParts.isNotEmpty()) {
                    tvVersionCompare.setTextColor(Color.parseColor("#E65100"))
                }
                val sig = if (info.signatureSchemes.isEmpty()) "无签名" else info.signatureSchemes.joinToString(" + ") { it.uppercase() }
                val mb = String.format("%.2f MB", apkFile.length() / (1024.0 * 1024.0))
                tvDetails.text = buildString {
                    appendLine("包名：${info.packageName}")
                    appendLine("大小：$mb (${apkFile.length()} 字节)")
                    appendLine("SDK：minSdk ${info.minSdk} / targetSdk ${info.targetSdk}")
                    appendLine("签名：$sig")
                    append("路径：${apkFile.absolutePath}")
                }
                val perms = info.permissions
                tvPerms.text = if (perms.isEmpty()) {
                    "权限：无声明权限"
                } else {
                    "权限（共 ${perms.size} 项）：\n" + perms.take(15).joinToString("\n") { "• $it" } +
                        if (perms.size > 15) "\n...等 ${perms.size - 15} 项" else ""
                }
            } else {
                tvVersionCompare.text = "未能读取完整清单，可直接尝试安装"
                tvDetails.text = "路径：${apkFile.absolutePath}\n大小：${apkFile.length()} 字节"
                tvPerms.text = "权限：未知"
            }
        }
    }

    private fun handleInstallClick() {
        val pkg = parsedPackageName
        val conflicts = listOfNotNull(sigMismatchNotice, downgradeNotice)
        if (pkg.isNotEmpty() && pkg != packageName && conflicts.isNotEmpty()) {
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("⚠️ 检测到安装冲突")
                .setMessage(conflicts.joinToString("\n\n") + "\n\n建议先卸载手机中的旧版本，再安装此 APK。")
                .setPositiveButton("先卸载原包") { _, _ ->
                    val intent = Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:$pkg"))
                    startActivity(intent)
                }
                .setNeutralButton("继续尝试安装") { _, _ -> proceedInstallClick() }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        proceedInstallClick()
    }

    private fun checkInstallConflict(pkg: String, newVerCode: Long): Pair<String?, String?> {
        return runCatching {
            val pm = packageManager
            @Suppress("DEPRECATION")
            val flags = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                android.content.pm.PackageManager.GET_SIGNATURES
            }
            val installedPi = runCatching { pm.getPackageInfo(pkg, flags) }.getOrNull()
                ?: return@runCatching (null to null)
            val installedVer = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                installedPi.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                installedPi.versionCode.toLong()
            }
            val downgradeMsg = if (newVerCode > 0 && installedVer > newVerCode) {
                "• 版本降级：手机已装版本码 $installedVer 高于新包 $newVerCode，直接覆盖可能失败。"
            } else null

            val archivePi = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            val instSig = extractFirstCertSha256(installedPi)
            val newSig = archivePi?.let { extractFirstCertSha256(it) }
            val sigMsg = if (instSig != null && newSig != null && instSig != newSig) {
                "• 签名不一致：\n  已装签名: ${instSig.take(16)}...\n  新包签名: ${newSig.take(16)}..."
            } else null
            sigMsg to downgradeMsg
        }.getOrDefault(null to null)
    }

    private fun extractFirstCertSha256(pi: android.content.pm.PackageInfo): String? {
        val rawCerts = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            pi.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            pi.signatures
        }
        val first = rawCerts?.firstOrNull()?.toByteArray() ?: return null
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(first)
        return digest.joinToString("") { "%02X".format(it) }
    }

    private fun proceedInstallClick() {
        if (parsedPackageName == packageName) {
            tvStatus.text = "检测到正在更新 SD管理器 自身，正在调起系统安装器完成覆盖安装..."
            ApkInstaller.installWithSystem(this, apkFile)
            return
        }
        lifecycleScope.launch {
            val status = withContext(Dispatchers.IO) {
                when {
                    RootShellHelper.hasShizukuAccess() || RootShellHelper.hasSuAccess() -> "DIRECT"
                    RootShellHelper.isShizukuRunning() -> "NEED_SHIZUKU_PERM"
                    else -> "SYSTEM_SESSION"
                }
            }
            when (status) {
                "DIRECT" -> runSilentInAppInstall()
                "NEED_SHIZUKU_PERM" -> {
                    tvStatus.text = "正在请求 Shizuku 授权..."
                    tvStatus.setTextColor(Color.parseColor("#1976D2"))
                    runCatching { Shizuku.requestPermission(REQ_SHIZUKU_INSTALL) }.onFailure {
                        showInstallFailure("请求 Shizuku 授权失败：${it.message}")
                    }
                }
                else -> startSessionInstall()
            }
        }
    }

    private fun runSilentInAppInstall() {
        btnInstall.isEnabled = false
        btnInstall.text = "安装中..."
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        tvStatus.setTextColor(Color.parseColor("#1976D2"))
        tvStatus.text = "正在通过 Shizuku / Root 在软件内安装，请稍候..."

        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                BatchPackageInstaller.installApkSilent(apkFile)
            }
            if (res.success) {
                onInstallSucceeded()
            } else if (res.output.contains("未获取到 Root / Shizuku 权限")) {
                tvStatus.text = "正在切换为软件内安装会话..."
                startSessionInstall()
            } else {
                showInstallFailure("软件内安装失败：${res.output}")
            }
        }
    }

    private fun startSessionInstall() {
        if (!ApkInstaller.canInstallPackages(this)) {
            Toast.makeText(this, "请先开启“允许安装未知应用”权限", Toast.LENGTH_LONG).show()
            ApkInstaller.openUnknownSourcesSettings(this)
            return
        }
        btnInstall.isEnabled = false
        btnInstall.text = "安装中..."
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        tvStatus.setTextColor(Color.parseColor("#1976D2"))
        tvStatus.text = "正在写入安装包..."

        lifecycleScope.launch {
            val writeRes = withContext(Dispatchers.IO) {
                runCatching {
                    val installer = packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    if (parsedPackageName.isNotEmpty()) params.setAppPackageName(parsedPackageName)
                    val sessionId = installer.createSession(params)
                    val session = installer.openSession(sessionId)
                    val totalBytes = apkFile.length().coerceAtLeast(1L)
                    session.openWrite("base.apk", 0, -1L).use { out ->
                        apkFile.inputStream().use { inp ->
                            val buf = ByteArray(65536)
                            var written = 0L
                            while (true) {
                                val n = inp.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                written += n
                                val pct = ((written * 100) / totalBytes).toInt().coerceIn(0, 100)
                                runOnUiThread {
                                    progressBar.progress = pct
                                    tvStatus.text = "正在写入安装包... $pct%"
                                }
                            }
                        }
                        session.fsync(out)
                    }
                    val callbackIntent = Intent(ACTION_INSTALL_COMMIT).setPackage(packageName)
                    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    } else {
                        PendingIntent.FLAG_UPDATE_CURRENT
                    }
                    val pi = PendingIntent.getBroadcast(this@ApkInstallerActivity, sessionId, callbackIntent, flags)
                    session.commit(pi.intentSender)
                    session.close()
                }
            }
            writeRes.onFailure { err ->
                if (err.message?.contains("allocate", ignoreCase = true) == true) {
                    tvStatus.text = "空间较紧，已自动切换为直接安装弹窗..."
                    ApkInstaller.installWithSystem(this@ApkInstallerActivity, apkFile)
                } else {
                    showInstallFailure("写入安装会话失败：${err.message}")
                }
            }
        }
    }

    private fun onInstallSucceeded() {
        progressBar.visibility = View.GONE
        tvStatus.text = "安装成功！"
        tvStatus.setTextColor(Color.parseColor("#2E7D32"))
        btnInstall.isEnabled = true
        btnInstall.text = "重新安装"
        if (parsedPackageName.isNotEmpty() &&
            packageManager.getLaunchIntentForPackage(parsedPackageName) != null
        ) {
            btnOpenApp.visibility = View.VISIBLE
        }
        Toast.makeText(this, "安装成功", Toast.LENGTH_SHORT).show()
    }

    private fun showInstallFailure(msg: String) {
        progressBar.visibility = View.GONE
        tvStatus.text = msg
        tvStatus.setTextColor(Color.parseColor("#C62828"))
        btnInstall.isEnabled = true
        btnInstall.text = "立即安装"
    }
}
