package com.shadiao.manager.settings

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.shadiao.manager.R

class CreditsActivity : AppCompatActivity() {

    private data class CreditProject(
        val name: String,
        val desc: String,
        val url: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_credits)

        val isDark = ThemeHelper.isDarkMode(this)
        window.statusBarColor = Color.parseColor(if (isDark) "#181B20" else "#262626")

        val bgColor = Color.parseColor(if (isDark) "#121418" else "#FFFFFF")
        val textPrimary = Color.parseColor(if (isDark) "#E8EAED" else "#212121")
        val textSecondary = Color.parseColor(if (isDark) "#9AA0A6" else "#616161")
        val linkColor = Color.parseColor(if (isDark) "#64B5F6" else "#1976D2")
        val dividerColor = Color.parseColor(if (isDark) "#262A33" else "#EEEEEE")

        val btnBack = findViewById<TextView>(R.id.btnCreditsBack)
        btnBack.setOnClickListener { finish() }
        val container = findViewById<LinearLayout>(R.id.creditsContainer)
        (container.parent as? View)?.setBackgroundColor(bgColor)
        ((container.parent as? View)?.parent as? View)?.setBackgroundColor(bgColor)
        container.setBackgroundColor(bgColor)

        val d = resources.displayMetrics.density

        val projects = listOf(
            CreditProject(
                "smali / baksmali (v3.0.10 · 2026-09)",
                "DEX 汇编器与反汇编器（GitHub Releases 仅停在 3.0.6，本项目实际接入 Google Maven 最新 3.0.10）。",
                "https://mvnrepository.com/artifact/com.android.tools.smali/smali"
            ),
            CreditProject(
                "jadx (v1.5.6 · 2026-07)",
                "DEX 转 Java 源码反编译器，提供单类 Java 视图。",
                "https://github.com/skylot/jadx"
            ),
            CreditProject(
                "apktool-lib (v2.11.1 · 2025-03)",
                "Android 二进制 XML（AXML）与 resources.arsc 资源表解码引擎。",
                "https://github.com/iBotPeaches/Apktool"
            ),
            CreditProject(
                "REAndroid ARSCLib (v1.4.0 · 2026-07)",
                "无大小限制 AXML 与 ARSC 资源表读写与反混淆引擎。",
                "https://github.com/REAndroid/ARSCLib"
            ),
            CreditProject(
                "apksig (v9.5.1 · 2026-11)",
                "Android 官方 APK 签名与验签工具库，支持 v1 / v2 / v3 签名。",
                "https://android.googlesource.com/platform/tools/apksig"
            ),
            CreditProject(
                "Shizuku API",
                "免 Root 授权访问 Android/data 与系统目录的权限桥梁。",
                "https://github.com/RikkaApps/Shizuku-API"
            ),
            CreditProject(
                "commons-io & commons-lang3",
                "Apache 通用 I/O 与字符串工具库。",
                "https://commons.apache.org/"
            ),
            CreditProject(
                "Kotlin Coroutines",
                "异步并发调度与文件/逆向后台任务处理。",
                "https://github.com/Kotlin/kotlinx.coroutines"
            ),
            CreditProject(
                "CFR / Vineflower / Procyon / dex2jar",
                "多引擎 Java 反编译器与 DEX 转 JAR 字节码转换引擎。",
                "https://github.com/Vineflower/vineflower"
            ),
            CreditProject(
                "Detect-It-Easy (DIE) & APKiD",
                "加壳特征库、编译器识别与高熵值检测思路参考。",
                "https://github.com/horsicq/Detect-It-Easy"
            ),
            CreditProject(
                "Mandiant FLARE capa & FLOSS",
                "二进制行为能力标签识别与混淆 / Base64 / 宽字符字符串提取算法参考。",
                "https://github.com/mandiant/flare-floss"
            ),
            CreditProject(
                "Binwalk / Il2CppDumper / PyInstaller Extractor",
                "固件与文件内嵌扫描、Unity global-metadata 解析及 Python 字节码解包参考。",
                "https://github.com/ReFirmLabs/binwalk"
            ),
            CreditProject(
                "Apache Commons Compress & xz-java",
                "ZIP / TAR / GZ / BZ2 / XZ / 7Z 多格式压缩与解压支持。",
                "https://commons.apache.org/proper/commons-compress/"
            ),
            CreditProject(
                "GitHub Actions & Releases",
                "云端大内存自动反编译拆包流水线、最高 2GB 安装包通道与双包产物托管。",
                "https://github.com/features/actions"
            ),
            CreditProject(
                "Android PackageInstaller",
                "原生应用内安装会话（Session），实现免跳转应用内直接安装 APK。",
                "https://developer.android.com/reference/android/content/pm/PackageInstaller"
            ),
            CreditProject(
                "AndroidX & Material Components",
                "基础 UI 组件、DrawerLayout、生命周期与 Java 8+ 脱糖库（desugar_jdk_libs）。",
                "https://developer.android.com/jetpack/androidx"
            )
        )

        fun openUrl(url: String) {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            }.onFailure {
                Toast.makeText(this, "无法打开浏览器，请检查系统浏览器设置", Toast.LENGTH_SHORT).show()
            }
        }

        projects.forEachIndexed { idx, item ->
            if (idx > 0) {
                container.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
                    setBackgroundColor(dividerColor)
                })
            }

            val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            val rippleBg = ta.getDrawable(0)
            ta.recycle()

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                if (rippleBg != null) background = rippleBg
                setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
                setOnClickListener { openUrl(item.url) }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleTv = TextView(this).apply {
                text = item.name
                textSize = 16f
                setTextColor(textPrimary)
            }
            val descTv = TextView(this).apply {
                text = item.desc
                textSize = 12.5f
                setTextColor(textSecondary)
                setPadding(0, (3 * d).toInt(), 0, 0)
            }
            val urlTv = TextView(this).apply {
                text = item.url
                textSize = 11.5f
                setTextColor(linkColor)
                setPadding(0, (3 * d).toInt(), 0, 0)
            }
            val iconTv = TextView(this).apply {
                text = "🔗"
                textSize = 18f
                setPadding((12 * d).toInt(), 0, 0, 0)
            }
            textCol.addView(titleTv)
            textCol.addView(descTv)
            textCol.addView(urlTv)
            row.addView(textCol)
            row.addView(iconTv)
            container.addView(row)
        }
    }
}
