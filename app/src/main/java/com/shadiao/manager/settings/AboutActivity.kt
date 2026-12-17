package com.shadiao.manager.settings

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.shadiao.manager.R

class AboutActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isDark = ThemeHelper.isDarkMode(this)
        window.statusBarColor = Color.parseColor(if (isDark) "#181B20" else "#262626")
        val d = resources.displayMetrics.density

        val bgColor = Color.parseColor(if (isDark) "#121418" else "#F5F5F5")
        val cardBgColor = Color.parseColor(if (isDark) "#1E2128" else "#FFFFFF")
        val cardStrokeColor = Color.parseColor(if (isDark) "#2C303A" else "#E6E6E6")
        val dividerColor = Color.parseColor(if (isDark) "#2C303A" else "#EEEEEE")
        val textPrimary = Color.parseColor(if (isDark) "#E8EAED" else "#212121")
        val textSecondary = Color.parseColor(if (isDark) "#9AA0A6" else "#616161")
        val accentColor = Color.parseColor(if (isDark) "#64B5F6" else "#1976D2")

        fun createCardBackground(): GradientDrawable = GradientDrawable().apply {
            setColor(cardBgColor)
            cornerRadius = 12 * d
            setStroke((1 * d).toInt(), cardStrokeColor)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
        }

        // 顶部栏
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor(if (isDark) "#181B20" else "#262626"))
            setPadding((8 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
        }
        val btnBack = ImageView(this).apply {
            val sz = (36 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            setImageResource(R.drawable.ic_nav_back)
            setColorFilter(Color.WHITE)
            setOnClickListener { finish() }
        }
        val titleTv = TextView(this).apply {
            text = "关于 SD管理器"
            textSize = 18f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            setPadding((8 * d).toInt(), 0, 0, 0)
        }
        topBar.addView(btnBack)
        topBar.addView(titleTv)
        root.addView(topBar)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (24 * d).toInt())
        }

        val verName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrDefault("4.6.30")

        // 1. 应用头部卡片
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = createCardBackground()
            setPadding((18 * d).toInt(), (20 * d).toInt(), (18 * d).toInt(), (18 * d).toInt())
        }
        headerCard.addView(ImageView(this).apply {
            val sz = (64 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            setImageResource(R.mipmap.ic_launcher)
        })
        headerCard.addView(TextView(this).apply {
            text = "SD管理器"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            setPadding(0, (10 * d).toInt(), 0, (2 * d).toInt())
        })
        headerCard.addView(TextView(this).apply {
            text = "版本 v$verName · arm64-v8a · 免费开源"
            textSize = 13f
            setTextColor(accentColor)
        })
        headerCard.addView(TextView(this).apply {
            text = "集双栏文件管理、Shizuku/Root 特权访问与 Android APK 逆向分析/重打包于一体的原生工具。"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(textSecondary)
            setPadding(0, (8 * d).toInt(), 0, 0)
        })
        content.addView(headerCard)

        val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        val rippleDrawable = ta.getDrawable(0)
        ta.recycle()

        fun addSectionCard(
            sectionTitle: String,
            items: List<Pair<String, String>>,
            onHelpClick: (() -> Unit)? = null
        ) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = createCardBackground()
                setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (12 * d).toInt() }
            }
            card.addView(TextView(this).apply {
                text = sectionTitle
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(accentColor)
                setPadding(0, 0, 0, (8 * d).toInt())
            })
            items.forEachIndexed { idx, (k, v) ->
                if (idx > 0) {
                    card.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                            topMargin = (8 * d).toInt()
                            bottomMargin = (8 * d).toInt()
                        }
                        setBackgroundColor(dividerColor)
                    })
                }
                val isAgreementItem = k.contains("用户协议")
                val isHelpItem = onHelpClick != null && (k.contains("帮助") || k.contains("教程"))
                val isClickableItem = isHelpItem || isAgreementItem
                val itemBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    if (isClickableItem) {
                        isClickable = true
                        isFocusable = true
                        if (rippleDrawable != null) background = rippleDrawable
                        setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
                        setOnClickListener {
                            if (isAgreementItem) showUserAgreementDialog() else onHelpClick?.invoke()
                        }
                    }
                }
                itemBox.addView(TextView(this).apply {
                    text = if (isClickableItem) "$k  ›" else k
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (isClickableItem) accentColor else textPrimary)
                })
                itemBox.addView(TextView(this).apply {
                    text = v
                    textSize = 12.5f
                    setTextColor(textSecondary)
                    setPadding(0, (3 * d).toInt(), 0, 0)
                })
                card.addView(itemBox)
            }
            content.addView(card)
        }

        // 2. 开源计划、用户协议与使用帮助
        addSectionCard(
            sectionTitle = "开源计划、用户协议与使用帮助",
            items = listOf(
                "GitHub 开源计划" to "本软件后期将完整开源发布至 GitHub，所有代码与核心逆向模块永久免费向社区开放，欢迎学习与共建。",
                "用户协议与隐私说明（点击查看全文）" to "本地离线优先，绝不收集个人隐私或上传文件至第三方私有服务器；GitHub 令牌仅保存在本机。",
                "用户帮助文档（点击查看详细教程）" to "内置完整使用手册，涵盖首页「☁️ 云拆」傻瓜式云端拆包、内置通用模板、云端下载区、查壳结论与全部工具。"
            ),
            onHelpClick = {
                startActivity(Intent(this, UserGuideActivity::class.java))
            }
        )

        // 4. 整体技术架构
        addSectionCard(
            sectionTitle = "整体技术框架与核心栈",
            items = listOf(
                "1. 基础开发框架" to "Kotlin + Android SDK (minSdk 26 / targetSdk 35 / compileSdk 35) + Kotlin Coroutines 异步并发 + AndroidX / Material Components。",
                "2. 双栏文件系统与安全防护" to "DualPaneFsManager 双栏文件引擎 + 精确定位高亮 + Root (su) / Shizuku API 13.1.5 批量静默装卸 (BatchPackageInstaller) + FileProtectionGuard 防误删与 PIN 应用锁。",
                "3. 多引擎 DEX / Smali / SO 逆向" to "smali / baksmali 3.0.10 + jadx-core 1.5.6 + CFR + Vineflower + Procyon 四引擎反编译 + dex2jar 2.4.39 + 自研 ELF/SO 解析器 + Smali 大纲/引用导航。",
                "4. AXML / ARSC 资源与加强去签" to "REAndroid ARSCLib 1.4.0 + apktool-lib 2.11.1 + 多模式去签名校验（PMS Hook / 原包回填 / 强力校验方法绕过）+ APKS/XAPK/APKM 合并转 APK。",
                "5. APK 签名与对齐" to "Google apksig 9.5.1（支持 V1/V2/V3 签名与验签、自定义 .p12/.jks/.keystore 密钥签名）+ 4 字节 ZipAlign 字节对齐。",
                "6. 终端、浮窗、脚本与对比套件" to "VT-100 ANSI 交互式终端 + 悬浮 Activity 记录器 + Shell 脚本运行器 + 文本/文件夹/DEX/ARSC 对比工具 + GIF 逐帧导出。",
                "7. 云端极速拆包与内置通用模板" to "内置通用 .github/workflows/decompile-apk.yml 模板 + GitHub Actions 云端大内存自动拆解 + 临时 Release 直传最高 2GB 安装包 + 独立双包输出 + 云端下载区（手动单选下载/删除/自定义保存路径）。",
                "8. 查壳引擎与任务诊断中心" to "25+ 常见安卓加固壳与跨平台运行时全量特征库 + 末尾大白话「已加壳/未加壳」结论 + 深色科技感实时任务监控 HUD + 10 秒卡顿诊断与 AI 一键报告。",
                "9. 应用内直装与静默装卸" to "Android PackageInstaller.Session 应用内直接安装（不跳外部系统安装器）+ Root / Shizuku 临时中转批量静默装卸。"
            )
        )

        val scroll = ScrollView(this).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun showUserAgreementDialog() {
        val msg = """
            SD管理器 用户协议与隐私说明（v4.6.30 更新）

            一、软件定位与合法使用
            1. 本软件为本地文件管理与 Android 安装包学习/安全分析辅助工具，完全免费使用。
            2. 请仅对您自己开发的软件、开源软件或已获合法授权的安装包进行分析、备份或调试；禁止用于破解商业收费软件、绕过付费或侵害他人合法权益。

            二、隐私保护与数据安全
            1. 本地运行原则：您的文件浏览、查壳、本地反编译、编辑、签名、对比等操作全部在您自己的手机本地完成，软件不设任何后台数据收集服务器，不统计、不上传您的任何文件或使用记录。
            2. 云端拆包说明：当您主动使用首页「☁️ 云拆」或「云端极速导出」时，安装包仅上传至您本人绑定的 GitHub 私有仓库进行自动拆解，并在拆解后自动清理临时附件；您的 GitHub 令牌仅加密/本地保存在手机本地设置中，不会发送给任何第三方。
            3. 运行与崩溃日志：仅保存在手机本地应用目录内，仅在您手动点击「复制」或「导出」时才会被分享出去。

            三、权限使用说明
            1. 所有文件访问权限：用于双栏管理手机存储、读写安装包与保存导出结果。
            2. Shizuku / Root（可选）：仅在您主动授权后用于访问 Android/data 或系统目录及批量静默装卸应用。
            3. 悬浮窗权限（可选）：仅在您主动开启「悬浮 Activity 记录器」时使用。

            四、免责声明
            使用本软件修改系统文件、Root 目录或重打包应用存在一定风险，操作前建议开启「生成备份文件」和「防误删保护」。继续使用即表示您已知晓并同意本协议。
        """.trimIndent()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("用户协议与隐私说明")
            .setMessage(msg)
            .setPositiveButton("我已知晓", null)
            .show()
    }

}
