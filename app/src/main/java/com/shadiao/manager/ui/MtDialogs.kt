package com.shadiao.manager.ui

import android.content.Context
import com.shadiao.manager.settings.ThemeHelper
import com.shadiao.manager.browser.DefaultOpenManager
import android.widget.HorizontalScrollView
import android.text.TextWatcher
import android.text.Editable
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.shadiao.manager.R
import com.shadiao.manager.browser.DualPaneFsManager
import com.shadiao.manager.browser.RecycleBinManager
import com.shadiao.manager.browser.RecycleEntry
import com.shadiao.manager.parser.ApkInfo
import com.shadiao.manager.parser.ApkInspectionNotices
import com.shadiao.manager.settings.AppSettings
import com.shadiao.manager.settings.BookmarkItem
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class GridMenuAction(
    @DrawableRes val iconRes: Int,
    val label: String,
    val badgeColor: Int = 0,
    val iconDrawable: Drawable? = null,
    val onClick: () -> Unit
)

object MtDialogs {

    fun loadApkIcon(context: Context, apkFile: File): Drawable? {
        return runCatching {
            val pm = context.packageManager
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
            } ?: return null
            val appInfo = pkgInfo.applicationInfo ?: return null
            appInfo.sourceDir = apkFile.absolutePath
            appInfo.publicSourceDir = apkFile.absolutePath
            appInfo.loadIcon(pm)
        }.getOrNull()
    }

    fun getInstalledVersionLabel(context: Context, packageName: String): String {
        return runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            "${info.versionName ?: ""} ($code)"
        }.getOrDefault("未安装")
    }

    private fun sdkLabel(sdk: Int): String {
        val ver = when (sdk) {
            21 -> "5.0"
            22 -> "5.1"
            23 -> "6.0"
            24 -> "7.0"
            25 -> "7.1"
            26 -> "8.0"
            27 -> "8.1"
            28 -> "9"
            29 -> "10"
            30 -> "11"
            31 -> "12"
            32 -> "12L"
            33 -> "13"
            34 -> "14"
            35 -> "15"
            else -> sdk.toString()
        }
        return if (sdk > 0) "Android $ver (API $sdk)" else "未知"
    }

    fun applyRoundedDialogWindow(dialog: AlertDialog) {
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }

    class ApkInfoCardHandle(
        private val context: Context,
        private val titleTv: TextView,
        private val subTv: TextView,
        private val pkgTv: TextView,
        private val verCodeTv: TextView,
        private val sigTv: TextView,
        private val packerTv: TextView,
        private val targetSdkTv: TextView,
        private val minSdkTv: TextView,
        private val installedTv: TextView,
        private val onUpdateReady: (ApkInfo, ApkInspectionNotices) -> Unit
    ) {
        fun update(info: ApkInfo, notices: ApkInspectionNotices) {
            titleTv.text = info.appName
            subTv.text = info.versionName
            pkgTv.text = info.packageName
            verCodeTv.text = info.versionCode.toString()
            sigTv.text = if (info.signatureSchemes.isEmpty()) "无签名"
            else info.signatureSchemes.joinToString(" + ") { it.uppercase() }
            packerTv.text = when {
                notices.isPacked -> notices.packerHint ?: "检测到加固壳"
                notices.isFlutter -> "Flutter 引擎 (libflutter.so)"
                else -> "未检测到加固"
            }
            targetSdkTv.text = sdkLabel(info.targetSdk)
            minSdkTv.text = sdkLabel(info.minSdk)
            installedTv.text = getInstalledVersionLabel(context, info.packageName)
            onUpdateReady(info, notices)
        }

        fun showParseError(msg: String) {
            subTv.text = "解析受限"
            pkgTv.text = msg
        }
    }

    // 秒开 APK 信息卡片弹窗（无需等待解析完成即可点击查看/安装/功能）
    fun showApkInfoCardDialogInstant(
        context: Context,
        apkFile: File,
        fsManager: DualPaneFsManager,
        onShowFunctions: (ApkInfo?, ApkInspectionNotices?) -> Unit,
        onBrowseInside: () -> Unit,
        onInstall: () -> Unit
    ): ApkInfoCardHandle {
        val d = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (10 * d).toInt())
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (14 * d).toInt())
        }
        val iconView = ImageView(context).apply {
            val sz = (46 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            val icon = loadApkIcon(context, apkFile)
            if (icon != null) {
                setImageDrawable(icon)
            } else {
                setImageResource(R.drawable.ic_mt_apk)
            }
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (14 * d).toInt()
            }
        }
        val titleTv = TextView(context).apply {
            text = apkFile.nameWithoutExtension
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#212121"))
        }
        val subTv = TextView(context).apply {
            text = "正在读取版本..."
            textSize = 13f
            setTextColor(Color.parseColor("#757575"))
            setPadding(0, (2 * d).toInt(), 0, 0)
        }
        titleCol.addView(titleTv)
        titleCol.addView(subTv)
        header.addView(iconView)
        header.addView(titleCol)
        root.addView(header)

        val table = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun addRow(label: String, initialValue: String): TextView {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
            }
            val lTv = TextView(context).apply {
                text = label
                textSize = 13.5f
                setTextColor(Color.parseColor("#757575"))
                layoutParams = LinearLayout.LayoutParams((84 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val vTv = TextView(context).apply {
                text = initialValue
                textSize = 13.5f
                setTextColor(Color.parseColor("#212121"))
                setTextIsSelectable(true)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(lTv)
            row.addView(vTv)
            table.addView(row)
            return vTv
        }

        val pkgTv = addRow("包名", "解析中...")
        val verCodeTv = addRow("版本号", "...")
        addRow("安装包大小", fsManager.formatSize(apkFile.length()))
        val sigTv = addRow("签名状态", "检测中...")
        val packerTv = addRow("加固状态", "检测中...")
        val targetSdkTv = addRow("目标系统", "...")
        val minSdkTv = addRow("最低系统", "...")
        val installedTv = addRow("已安装", "...")
        addRow("APK 路径", apkFile.absolutePath)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (290 * d).toInt()
            )
            addView(table)
        }
        root.addView(scroll)

        var parsedInfo: ApkInfo? = null
        var parsedNotices: ApkInspectionNotices? = null

        lateinit var dialog: AlertDialog
        val btnBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        }
        fun makeActionBtn(label: String, colorHex: String, weight: Float, gravityMode: Int, cb: () -> Unit): TextView {
            return TextView(context).apply {
                text = label
                textSize = 14.5f
                gravity = gravityMode
                setTextColor(Color.parseColor(colorHex))
                setTypeface(null, Typeface.BOLD)
                setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
                val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ta.getDrawable(0)
                ta.recycle()
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
                setOnClickListener {
                    dialog.dismiss()
                    cb()
                }
            }
        }
        btnBar.addView(makeActionBtn("功能", "#1976D2", 1f, Gravity.START) { onShowFunctions(parsedInfo, parsedNotices) })
        btnBar.addView(makeActionBtn("查看", "#1976D2", 0.55f, Gravity.END) { onBrowseInside() })
        btnBar.addView(makeActionBtn("安装", "#1976D2", 0.55f, Gravity.END) { onInstall() })
        root.addView(btnBar)

        dialog = AlertDialog.Builder(context)
            .setView(root)
            .create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        return ApkInfoCardHandle(
            context = context,
            titleTv = titleTv,
            subTv = subTv,
            pkgTv = pkgTv,
            verCodeTv = verCodeTv,
            sigTv = sigTv,
            packerTv = packerTv,
            targetSdkTv = targetSdkTv,
            minSdkTv = minSdkTv,
            installedTv = installedTv,
            onUpdateReady = { i, n ->
                parsedInfo = i
                parsedNotices = n
            }
        )
    }

    // 1:1 复刻截图两列 APK 功能菜单
    fun showTwoColumnFunctionsDialog(
        context: Context,
        actions: List<Pair<String, () -> Unit>>
    ) {
        val d = context.resources.displayMetrics.density
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            setPadding((18 * d).toInt(), (14 * d).toInt(), (18 * d).toInt(), (14 * d).toInt())
        }

        lateinit var dlg: AlertDialog
        val rows = (actions.size + 1) / 2
        for (r in 0 until rows) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (c in 0..1) {
                val idx = r * 2 + c
                val cell = TextView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setPadding((8 * d).toInt(), (13 * d).toInt(), (8 * d).toInt(), (13 * d).toInt())
                    textSize = 15f
                    setTextColor(Color.parseColor("#212121"))
                    if (idx < actions.size) {
                        val (label, cb) = actions[idx]
                        text = label
                        val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                        background = ta.getDrawable(0)
                        ta.recycle()
                        setOnClickListener {
                            dlg.dismiss()
                            cb()
                        }
                    }
                }
                row.addView(cell)
            }
            card.addView(row)
        }

        val scroll = ScrollView(context).apply { addView(card) }
        dlg = AlertDialog.Builder(context)
            .setView(scroll)
            .create()
        dlg.show()
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }

    fun showApkInfoCardDialog(
        context: Context,
        apkFile: File,
        info: ApkInfo,
        notices: ApkInspectionNotices,
        fsManager: DualPaneFsManager,
        onShowFunctions: () -> Unit,
        onBrowseInside: () -> Unit,
        onInstall: () -> Unit
    ) {
        val handle = showApkInfoCardDialogInstant(
            context = context,
            apkFile = apkFile,
            fsManager = fsManager,
            onShowFunctions = { _, _ -> onShowFunctions() },
            onBrowseInside = onBrowseInside,
            onInstall = onInstall
        )
        handle.update(info, notices)
    }

    fun showIconGridDialog(
        context: Context,
        title: String,
        subtitleHint: String? = null,
        actions: List<GridMenuAction>
    ) {
        val d = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            setPadding((18 * d).toInt(), (18 * d).toInt(), (18 * d).toInt(), (14 * d).toInt())
        }

        root.addView(TextView(context).apply {
            text = title
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#212121"))
        })

        if (!subtitleHint.isNullOrEmpty()) {
            root.addView(TextView(context).apply {
                text = subtitleHint
                textSize = 12f
                setTextColor(Color.parseColor("#888888"))
                setPadding(0, (3 * d).toInt(), 0, (10 * d).toInt())
            })
        } else {
            root.addView(View(context).apply {
                layoutParams = LinearLayout.LayoutParams(1, (10 * d).toInt())
            })
        }

        lateinit var dialog: AlertDialog
        var i = 0
        while (i < actions.size) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (col in 0 until 2) {
                val idx = i + col
                if (idx < actions.size) {
                    val act = actions[idx]
                    val cell = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding((6 * d).toInt(), (11 * d).toInt(), (6 * d).toInt(), (11 * d).toInt())
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                        background = ta.getDrawable(0)
                        ta.recycle()
                        setOnClickListener {
                            dialog.dismiss()
                            act.onClick()
                        }
                    }
                    val iconIv = ImageView(context).apply {
                        val sz = (20 * d).toInt()
                        layoutParams = LinearLayout.LayoutParams(sz, sz)
                        setImageResource(act.iconRes)
                    }
                    val labelTv = TextView(context).apply {
                        text = act.label
                        textSize = 15f
                        setTextColor(Color.parseColor("#212121"))
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = (12 * d).toInt()
                        }
                    }
                    cell.addView(iconIv)
                    cell.addView(labelTv)
                    row.addView(cell)
                } else {
                    row.addView(View(context).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    })
                }
            }
            root.addView(row)
            i += 2
        }

        dialog = AlertDialog.Builder(context)
            .setView(root)
            .create()
        applyRoundedDialogWindow(dialog)
        dialog.show()
    }

    // 1:1 复刻录屏 00:13 & 00:16 带圆形单选框“打开方式...”弹窗
    fun showRadioOpenWithDialog(
        context: Context,
        options: List<Pair<String, () -> Unit>>
    ) {
        val d = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog_rounded)
            setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (12 * d).toInt())
        }
        root.addView(TextView(context).apply {
            text = "打开方式..."
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#212121"))
            setPadding(0, 0, 0, (10 * d).toInt())
        })

        lateinit var dialog: AlertDialog
        options.forEach { (label, cb) ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((4 * d).toInt(), (12 * d).toInt(), (4 * d).toInt(), (12 * d).toInt())
                val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ta.getDrawable(0)
                ta.recycle()
                setOnClickListener {
                    dialog.dismiss()
                    cb()
                }
            }
            val radioIv = ImageView(context).apply {
                val sz = (20 * d).toInt()
                layoutParams = LinearLayout.LayoutParams(sz, sz)
                setImageResource(R.drawable.ic_radio_circle)
            }
            val tv = TextView(context).apply {
                text = label
                textSize = 15.5f
                setTextColor(Color.parseColor("#212121"))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = (14 * d).toInt()
                }
            }
            row.addView(radioIv)
            row.addView(tv)
            root.addView(row)
        }

        dialog = AlertDialog.Builder(context)
            .setView(root)
            .create()
        applyRoundedDialogWindow(dialog)
        dialog.show()
    }

    // 1:1 复刻录屏 1000165562.mp4 打开方式（内置 / 文本 / 图片 / 视频 / 音频 / 全部 + 搜索 + 帮助管理默认打开方式）
    fun showOpenWithDialog(
        context: Context,
        file: File,
        isApk: Boolean,
        builtInActions: List<GridMenuAction>
    ) {
        val d = context.resources.displayMetrics.density
        val isDark = ThemeHelper.isDarkMode(context)
        val bgColor = Color.parseColor(if (isDark) "#1E222A" else "#FFFFFF")
        val titleColor = Color.parseColor(if (isDark) "#F1F5F9" else "#212121")
        val subColor = Color.parseColor(if (isDark) "#94A3B8" else "#757575")
        val activeBlue = Color.parseColor("#1976D2")

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (isDark) {
                setBackgroundColor(bgColor)
            } else {
                setBackgroundResource(R.drawable.bg_dialog_rounded)
            }
            setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
        }

        // Header: 打开方式...   🔍   ❓
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (8 * d).toInt())
        }
        val titleTv = TextView(context).apply {
            text = "打开方式..."
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(titleColor)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val searchInput = EditText(context).apply {
            hint = "搜索应用或功能..."
            textSize = 14f
            setTextColor(titleColor)
            setHintTextColor(subColor)
            setSingleLine(true)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSearch = ImageView(context).apply {
            val sz = (32 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = (6 * d).toInt() }
            setPadding((5 * d).toInt(), (5 * d).toInt(), (5 * d).toInt(), (5 * d).toInt())
            setImageResource(R.drawable.ic_drawer_search)
            setColorFilter(titleColor)
        }
        val btnHelp = TextView(context).apply {
            text = "?"
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(titleColor)
            val sz = (30 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
        }
        headerRow.addView(titleTv)
        headerRow.addView(searchInput)
        headerRow.addView(btnSearch)
        headerRow.addView(btnHelp)
        root.addView(headerRow)

        // 6 Tabs: 内置 | 文本 | 图片 | 视频 | 音频 | 全部
        val tabs = listOf(
            "内置" to "",
            "文本" to "text/plain",
            "图片" to "image/*",
            "视频" to "video/*",
            "音频" to "audio/*",
            "全部" to "*/*"
        )
        val tabScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val tabBar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val tabViews = mutableListOf<TextView>()
        val indViews = mutableListOf<View>()

        tabs.forEachIndexed { idx, (label, _) ->
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams((56 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val tv = TextView(context).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding((4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt(), (6 * d).toInt())
                setTextColor(if (idx == 0) activeBlue else subColor)
                setTypeface(null, if (idx == 0) Typeface.BOLD else Typeface.NORMAL)
            }
            val ind = View(context).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (2.5f * d).toInt())
                setBackgroundColor(if (idx == 0) activeBlue else Color.TRANSPARENT)
            }
            col.addView(tv)
            col.addView(ind)
            tabBar.addView(col)
            tabViews.add(tv)
            indViews.add(ind)
        }
        tabScroll.addView(tabBar)
        root.addView(tabScroll)

        root.addView(View(context).apply {
            setBackgroundColor(Color.parseColor(if (isDark) "#2E3440" else "#E5E7EB"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })

        val scrollArea = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (430 * d).toInt()
            )
        }
        val contentBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (10 * d).toInt(), 0, (4 * d).toInt())
        }
        scrollArea.addView(contentBox)
        root.addView(scrollArea)

        lateinit var dialog: AlertDialog
        var currentTabIdx = 0
        var searchQuery = ""

        data class AppTarget(
            val label: String,
            val icon: Drawable?,
            val iconRes: Int,
            val badgeColor: Int = 0,
            val packageName: String,
            val className: String,
            val mime: String,
            val builtInId: String = "",
            val onClick: () -> Unit
        )

        fun queryAppsForMime(categoryMime: String): List<AppTarget> {
            val pm = context.packageManager
            val contentUri = runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }.getOrNull()
            val ext = file.extension.lowercase(Locale.getDefault())
            val realMime = android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(ext)
                ?.takeIf { it.isNotBlank() }

            val mimeList: List<String> = when (categoryMime) {
                "text/plain" -> listOfNotNull(
                    "text/plain",
                    "text/*",
                    "application/epub+zip",
                    "application/pdf",
                    "application/x-mobipocket-ebook",
                    "text/markdown",
                    "text/html",
                    "application/json",
                    "application/xml",
                    realMime?.takeIf { it.startsWith("text/") || it == "application/pdf" || it.contains("epub") }
                ).distinct()
                "image/*" -> listOf("image/*", "image/jpeg", "image/png", "image/webp", "image/gif")
                "video/*" -> listOf("video/*", "video/mp4", "video/x-matroska", "video/avi", "video/webm", "application/x-mpegURL")
                "audio/*" -> listOf("audio/*", "audio/mpeg", "audio/flac", "audio/aac", "audio/ogg")
                else -> listOfNotNull(
                    "*/*",
                    realMime,
                    "text/plain",
                    "text/*",
                    "image/*",
                    "video/*",
                    "audio/*",
                    "application/pdf",
                    "application/epub+zip",
                    "application/zip",
                    "application/vnd.android.package-archive"
                ).distinct()
            }

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PackageManager.MATCH_ALL
            } else {
                PackageManager.MATCH_DEFAULT_ONLY
            }

            val seen = HashSet<String>()
            val out = mutableListOf<AppTarget>()

            fun collectFromIntent(intent: Intent, launchMime: String) {
                val resolved = runCatching { pm.queryIntentActivities(intent, flags) }.getOrDefault(emptyList())
                for (ri in resolved) {
                    val ai = ri.activityInfo ?: continue
                    if (ai.packageName == "android" || ai.name.contains("ResolverActivity")) continue
                    if (ai.packageName == context.packageName) continue
                    val key = "${ai.packageName}/${ai.name}"
                    if (!seen.add(key)) continue
                    val appLabel = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(ai.packageName)
                    val appIcon = runCatching { ri.loadIcon(pm) }.getOrNull()
                    out.add(
                        AppTarget(
                            label = appLabel,
                            icon = appIcon,
                            iconRes = R.drawable.ic_action_open_with,
                            packageName = ai.packageName,
                            className = ai.name,
                            mime = launchMime,
                            onClick = {
                                openFileWithSpecificApp(context, file, ai.packageName, ai.name, launchMime)
                            }
                        )
                    )
                }
            }

            for (m in mimeList) {
                if (contentUri != null) {
                    collectFromIntent(
                        Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(contentUri, m)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                        m
                    )
                }
                collectFromIntent(
                    Intent(Intent.ACTION_VIEW).apply {
                        type = m
                    },
                    m
                )
            }
            return out.sortedBy { it.label.lowercase(Locale.getDefault()) }
        }

        fun renderTab(tabIdx: Int) {
            currentTabIdx = tabIdx
            tabViews.forEachIndexed { idx, tv ->
                tv.setTextColor(if (idx == tabIdx) activeBlue else subColor)
                tv.setTypeface(null, if (idx == tabIdx) Typeface.BOLD else Typeface.NORMAL)
                indViews[idx].setBackgroundColor(if (idx == tabIdx) activeBlue else Color.TRANSPARENT)
            }

            contentBox.removeAllViews()
            val q = searchQuery.trim().lowercase(Locale.getDefault())
            val targets: List<AppTarget> = if (tabIdx == 0) {
                builtInActions.map { act ->
                    AppTarget(
                        label = act.label,
                        icon = null,
                        iconRes = act.iconRes,
                        badgeColor = act.badgeColor,
                        packageName = "",
                        className = "",
                        mime = "*/*",
                        builtInId = act.label,
                        onClick = act.onClick
                    )
                }
            } else {
                queryAppsForMime(tabs[tabIdx].second)
            }.filter { q.isEmpty() || it.label.lowercase(Locale.getDefault()).contains(q) }

            if (targets.isEmpty()) {
                contentBox.addView(TextView(context).apply {
                    text = if (q.isNotEmpty()) "未找到匹配“$searchQuery”的项目" else "未发现可用的系统应用"
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                    setTextColor(subColor)
                    setPadding(0, (48 * d).toInt(), 0, 0)
                })
                return
            }

            var i = 0
            while (i < targets.size) {
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                for (c in 0 until 3) {
                    val idx = i + c
                    if (idx < targets.size) {
                        val item = targets[idx]
                        val cell = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER_HORIZONTAL
                            setPadding((6 * d).toInt(), (10 * d).toInt(), (6 * d).toInt(), (10 * d).toInt())
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                            background = ta.getDrawable(0)
                            ta.recycle()
                            setOnClickListener {
                                dialog.dismiss()
                                item.onClick()
                            }
                            setOnLongClickListener {
                                val ext = DefaultOpenManager.normalizeExt(file.name)
                                if (item.builtInId.isNotEmpty()) {
                                    DefaultOpenManager.setBuiltInDefault(context, file.name, item.builtInId, item.label)
                                } else {
                                    DefaultOpenManager.setAppDefault(
                                        context, file.name, item.packageName, item.className, item.label, item.mime
                                    )
                                }
                                Toast.makeText(
                                    context,
                                    "已将「${item.label}」设为 $ext 默认打开方式",
                                    Toast.LENGTH_SHORT
                                ).show()
                                true
                            }
                        }
                        if (item.icon == null && item.badgeColor != 0) {
                            val boxSz = (46 * d).toInt()
                            val iconSz = (24 * d).toInt()
                            val badge = android.widget.FrameLayout(context).apply {
                                layoutParams = LinearLayout.LayoutParams(boxSz, boxSz)
                                background = android.graphics.drawable.GradientDrawable().apply {
                                    setColor(item.badgeColor)
                                    cornerRadius = 11 * d
                                }
                            }
                            badge.addView(ImageView(context).apply {
                                layoutParams = android.widget.FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER)
                                setImageResource(item.iconRes)
                                setColorFilter(Color.WHITE)
                            })
                            cell.addView(badge)
                        } else {
                            cell.addView(ImageView(context).apply {
                                val sz = (44 * d).toInt()
                                layoutParams = LinearLayout.LayoutParams(sz, sz)
                                if (item.icon != null) setImageDrawable(item.icon) else setImageResource(item.iconRes)
                            })
                        }
                        cell.addView(TextView(context).apply {
                            text = item.label
                            textSize = 12f
                            maxLines = 2
                            gravity = Gravity.CENTER
                            setTextColor(titleColor)
                            setPadding(0, (6 * d).toInt(), 0, 0)
                        })
                        row.addView(cell)
                    } else {
                        row.addView(View(context).apply {
                            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                        })
                    }
                }
                contentBox.addView(row)
                i += 3
            }
        }

        tabViews.forEachIndexed { idx, tv ->
            tv.setOnClickListener { renderTab(idx) }
        }

        btnSearch.setOnClickListener {
            if (searchInput.visibility == View.VISIBLE) {
                searchInput.setText("")
                searchInput.visibility = View.GONE
                titleTv.visibility = View.VISIBLE
            } else {
                titleTv.visibility = View.GONE
                searchInput.visibility = View.VISIBLE
                searchInput.requestFocus()
            }
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString().orEmpty()
                renderTab(currentTabIdx)
            }
        })

        btnHelp.setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle("帮助")
                .setMessage("长按图标可将其设为该文件类型的默认打开方式，下次点击文件可直接打开~")
                .setNeutralButton("管理") { _, _ ->
                    showDefaultOpenManagerDialog(context)
                }
                .setPositiveButton("关闭", null)
                .show()
        }

        val closeBtn = TextView(context).apply {
            text = "关闭"
            textSize = 14.5f
            gravity = Gravity.END
            setTextColor(activeBlue)
            setPadding((12 * d).toInt(), (10 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
            setOnClickListener { dialog.dismiss() }
        }
        root.addView(closeBtn)

        dialog = AlertDialog.Builder(context)
            .setView(root)
            .create()
        applyRoundedDialogWindow(dialog)
        renderTab(0)
        dialog.show()
    }

    fun showDefaultOpenManagerDialog(context: Context) {
        val rules = DefaultOpenManager.getAllDefaults(context)
        if (rules.isEmpty()) {
            AlertDialog.Builder(context)
                .setTitle("默认打开方式")
                .setMessage("暂无已设置的默认打开方式。\n在“打开方式...”弹窗中长按任意图标即可设置。")
                .setPositiveButton("确定", null)
                .show()
            return
        }
        val labels = rules.map { "${it.ext}\n${it.displayTarget()}" }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("默认打开方式（点击可清除）")
            .setItems(labels) { _, which ->
                val target = rules[which]
                AlertDialog.Builder(context)
                    .setTitle("清除默认打开方式")
                    .setMessage("确定清除 ${target.ext} 的默认打开方式吗？")
                    .setPositiveButton("清除") { _, _ ->
                        DefaultOpenManager.removeDefault(context, target.ext)
                        Toast.makeText(context, "已清除 ${target.ext} 默认设置", Toast.LENGTH_SHORT).show()
                        showDefaultOpenManagerDialog(context)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setPositiveButton("关闭", null)
            .show()
    }

    fun openFileWithSpecificApp(
        context: Context,
        file: File,
        packageName: String,
        className: String,
        mime: String
    ) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime.ifBlank { "*/*" })
                component = ComponentName(packageName, className)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        }.onFailure {
            openWithSystem(context, file)
        }
    }

    fun openWithSystem(context: Context, file: File) {
        val ext = file.name.substringAfterLast('.', "").lowercase()
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        openWithSystemChooser(context, file, mime)
    }

    fun openWithSystemChooser(context: Context, file: File, mime: String) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "选择应用打开"))
        }.onFailure {
            Toast.makeText(context, "无法调用系统应用：${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun shareFile(context: Context, file: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "分享 ${file.name}"))
        }.onFailure {
            Toast.makeText(context, "分享失败：${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // 1:1 复刻 MT 底部上拉“最近 | 书签”面板（含搜索按钮、⋮ 菜单、蓝色下划线指示器与底部收起箭头）
    fun showRecentBookmarksBottomSheet(
        context: Context,
        settings: AppSettings,
        defaultBookmarks: List<BookmarkItem>,
        onPickPath: (String) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val blue = Color.parseColor("#1976D2")
        val sheet = BottomSheetDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
        }

        // 顶部标签栏：最近 | 书签 + 右侧搜索图标 + ⋮ 更多菜单
        val tabRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), 0)
        }
        val tabRecentBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, (24 * d).toInt(), 0)
        }
        val tabRecent = TextView(context).apply {
            text = "最近"
            textSize = 15f
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        }
        val indRecent = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((36 * d).toInt(), (2.5f * d).toInt())
            setBackgroundColor(blue)
        }
        tabRecentBox.addView(tabRecent)
        tabRecentBox.addView(indRecent)

        val tabBookmarksBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, (24 * d).toInt(), 0)
        }
        val tabBookmarks = TextView(context).apply {
            text = "书签"
            textSize = 15f
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        }
        val indBookmarks = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((36 * d).toInt(), (2.5f * d).toInt())
            setBackgroundColor(Color.TRANSPARENT)
        }
        tabBookmarksBox.addView(tabBookmarks)
        tabBookmarksBox.addView(indBookmarks)

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }

        val btnSearch = ImageView(context).apply {
            val sz = (36 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            setPadding((7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt())
            setImageResource(R.drawable.ic_drawer_search)
            setColorFilter(Color.parseColor("#424242"))
            val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
            background = ta.getDrawable(0)
            ta.recycle()
        }

        val btnMore = ImageView(context).apply {
            val sz = (36 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(sz, sz)
            setPadding((7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt(), (7 * d).toInt())
            setImageResource(R.drawable.ic_more_vert)
            setColorFilter(Color.parseColor("#424242"))
            val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
            background = ta.getDrawable(0)
            ta.recycle()
        }

        tabRow.addView(tabRecentBox)
        tabRow.addView(tabBookmarksBox)
        tabRow.addView(spacer)
        tabRow.addView(btnSearch)
        tabRow.addView(btnMore)
        root.addView(tabRow)

        root.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            setBackgroundColor(Color.parseColor("#EEEEEE"))
        })

        // 可折叠搜索过滤栏
        var filterQuery = ""
        val searchBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#F5F5F5"))
            setPadding((14 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
        }
        val searchEdit = android.widget.EditText(context).apply {
            hint = "过滤最近路径或书签..."
            isSingleLine = true
            textSize = 13.5f
            background = null
            setTextColor(Color.parseColor("#212121"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearSearchBtn = TextView(context).apply {
            text = "✕"
            textSize = 15f
            setTextColor(Color.parseColor("#757575"))
            setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
        }
        searchBar.addView(searchEdit)
        searchBar.addView(clearSearchBtn)
        root.addView(searchBar)

        val listBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (settings.recentSheetHeightDp * d).toInt()
            )
            addView(listBox)
        }
        root.addView(scroll)

        // 底部居中收起箭头
        val collapseBtn = TextView(context).apply {
            text = "⌄"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#757575"))
            setPadding(0, (2 * d).toInt(), 0, (4 * d).toInt())
            setOnClickListener { sheet.dismiss() }
        }
        root.addView(collapseBtn)

        var showingRecent = true

        fun renderItems(items: List<BookmarkItem>, emptyHint: String) {
            listBox.removeAllViews()
            val q = filterQuery.trim().lowercase()
            val filtered = if (q.isEmpty()) items else items.filter {
                it.title.lowercase().contains(q) || it.path.lowercase().contains(q)
            }
            if (filtered.isEmpty()) {
                listBox.addView(TextView(context).apply {
                    text = if (q.isNotEmpty()) "未找到匹配“$filterQuery”的记录" else emptyHint
                    textSize = 13.5f
                    setTextColor(Color.parseColor("#757575"))
                    setPadding((16 * d).toInt(), (24 * d).toInt(), (16 * d).toInt(), (24 * d).toInt())
                })
                return
            }
            filtered.forEach { item ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
                    val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                    background = ta.getDrawable(0)
                    ta.recycle()
                    setOnClickListener {
                        sheet.dismiss()
                        onPickPath(item.path)
                    }
                }
                val isApk = item.path.endsWith(".apk", ignoreCase = true)
                row.addView(ImageView(context).apply {
                    val sz = (24 * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz)
                    setImageResource(if (isApk) R.drawable.ic_mt_apk else R.drawable.ic_mt_folder)
                })
                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (12 * d).toInt()
                    }
                }
                col.addView(TextView(context).apply {
                    text = item.title
                    textSize = 14.5f
                    setTextColor(Color.parseColor("#212121"))
                })
                col.addView(TextView(context).apply {
                    text = item.path
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#757575"))
                    maxLines = 1
                })
                row.addView(col)
                listBox.addView(row)
            }
        }

        fun refreshCurrentTab() {
            if (showingRecent) {
                tabRecent.setTextColor(blue)
                tabRecent.setTypeface(null, Typeface.BOLD)
                indRecent.setBackgroundColor(blue)
                tabBookmarks.setTextColor(Color.parseColor("#757575"))
                tabBookmarks.setTypeface(null, Typeface.NORMAL)
                indBookmarks.setBackgroundColor(Color.TRANSPARENT)
                renderItems(settings.getRecentPaths(), "暂无最近访问记录")
            } else {
                tabBookmarks.setTextColor(blue)
                tabBookmarks.setTypeface(null, Typeface.BOLD)
                indBookmarks.setBackgroundColor(blue)
                tabRecent.setTextColor(Color.parseColor("#757575"))
                tabRecent.setTypeface(null, Typeface.NORMAL)
                indRecent.setBackgroundColor(Color.TRANSPARENT)
                renderItems(settings.getBookmarks(defaultBookmarks), "暂无书签")
            }
        }

        searchEdit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                filterQuery = s?.toString().orEmpty()
                refreshCurrentTab()
            }
        })

        btnSearch.setOnClickListener {
            if (searchBar.visibility == View.VISIBLE) {
                searchBar.visibility = View.GONE
                searchEdit.setText("")
                filterQuery = ""
                refreshCurrentTab()
            } else {
                searchBar.visibility = View.VISIBLE
                searchEdit.requestFocus()
            }
        }
        clearSearchBtn.setOnClickListener {
            searchEdit.setText("")
            searchBar.visibility = View.GONE
            filterQuery = ""
            refreshCurrentTab()
        }

        btnMore.setOnClickListener { anchor ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_dialog_rounded)
                elevation = 10 * d
                setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
            }
            val popup = android.widget.PopupWindow(
                card,
                (190 * d).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                true
            ).apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                elevation = 10 * d
            }

            fun addPopupRow(iconRes: Int, label: String, checked: Boolean? = null, onClick: () -> Unit) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
                    val ta = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                    background = ta.getDrawable(0)
                    ta.recycle()
                    setOnClickListener {
                        popup.dismiss()
                        onClick()
                    }
                }
                row.addView(ImageView(context).apply {
                    val sz = (20 * d).toInt()
                    layoutParams = LinearLayout.LayoutParams(sz, sz)
                    setImageResource(iconRes)
                    setColorFilter(Color.parseColor("#424242"))
                })
                row.addView(TextView(context).apply {
                    text = label
                    textSize = 14.5f
                    setTextColor(Color.parseColor("#212121"))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (12 * d).toInt()
                    }
                })
                if (checked != null) {
                    row.addView(android.widget.CheckBox(context).apply {
                        isChecked = checked
                        isClickable = false
                        isFocusable = false
                    })
                }
                card.addView(row)
            }

            addPopupRow(R.drawable.ic_nav_add, "添加书签") {
                val titleEt = android.widget.EditText(context).apply { hint = "书签名称" }
                val pathEt = android.widget.EditText(context).apply { hint = "目录路径，如 /storage/emulated/0/Download" }
                val box = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), 0)
                    addView(titleEt)
                    addView(pathEt)
                }
                val dAdd = AlertDialog.Builder(context)
                    .setTitle("添加书签")
                    .setView(box)
                    .setPositiveButton("确定") { _, _ ->
                        val p = pathEt.text?.toString().orEmpty().trim()
                        if (p.isNotEmpty()) {
                            settings.addBookmark(titleEt.text?.toString().orEmpty().trim(), p)
                            showingRecent = false
                            refreshCurrentTab()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .create()
                applyRoundedDialogWindow(dAdd)
                dAdd.show()
            }
            addPopupRow(R.drawable.ic_ed_wrap, "调整高度") {
                val nextH = when {
                    settings.recentSheetHeightDp < 340 -> 360
                    settings.recentSheetHeightDp < 440 -> 480
                    else -> 280
                }
                settings.recentSheetHeightDp = nextH
                scroll.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (nextH * d).toInt()
                )
            }
            addPopupRow(R.drawable.ic_drawer_info, "手势说明") {
                val infoDlg = AlertDialog.Builder(context)
                    .setTitle("手势说明")
                    .setMessage("在主界面底部工具栏区域向上滑动，即可快速拉出「最近与书签」面板，点击任意路径即可在当前激活窗口快速跳转。")
                    .setPositiveButton("知道了", null)
                    .create()
                applyRoundedDialogWindow(infoDlg)
                infoDlg.show()
            }
            addPopupRow(R.drawable.ic_drawer_history, "开启记录", checked = settings.recordRecentEnabled) {
                settings.recordRecentEnabled = !settings.recordRecentEnabled
                Toast.makeText(
                    context,
                    if (settings.recordRecentEnabled) "已开启最近访问记录" else "已暂停记录最近访问",
                    Toast.LENGTH_SHORT
                ).show()
            }
            addPopupRow(R.drawable.ic_drawer_trash, "清空记录") {
                settings.clearRecentPaths()
                refreshCurrentTab()
                Toast.makeText(context, "已清空最近记录", Toast.LENGTH_SHORT).show()
            }

            popup.showAsDropDown(anchor, -(130 * d).toInt(), (4 * d).toInt())
        }

        tabRecentBox.setOnClickListener {
            showingRecent = true
            refreshCurrentTab()
        }
        tabBookmarksBox.setOnClickListener {
            showingRecent = false
            refreshCurrentTab()
        }
        refreshCurrentTab()

        sheet.setContentView(root)
        sheet.show()
    }

    // 1:1 复刻录屏 00:36-00:37 回收站弹窗
    fun showRecycleBinDialog(
        context: Context,
        filesDir: File,
        fsManager: DualPaneFsManager,
        onChanged: () -> Unit
    ) {
        val mgr = RecycleBinManager(filesDir)
        val entries = mgr.listEntries()
        if (entries.isEmpty()) {
            AlertDialog.Builder(context)
                .setTitle("回收站")
                .setMessage("回收站为空。删除本地文件时会先暂存到这里。")
                .setPositiveButton("知道了", null)
                .show()
            return
        }

        val totalSize = entries.sumOf { it.sizeBytes }
        val fmt = SimpleDateFormat("yy-MM-dd HH:mm", Locale.getDefault())
        val labels = entries.map { e ->
            "${e.originalName}\n${fmt.format(Date(e.deletedAtMs))} · ${fsManager.formatSize(e.sizeBytes)} · ${e.originalPath}"
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle("回收站 (${entries.size} 个 · ${fsManager.formatSize(totalSize)})")
            .setItems(labels) { _, which ->
                val picked: RecycleEntry = entries[which]
                AlertDialog.Builder(context)
                    .setTitle(picked.originalName)
                    .setMessage("原路径：${picked.originalPath}\n大小：${fsManager.formatSize(picked.sizeBytes)}")
                    .setPositiveButton("还原") { _, _ ->
                        runCatching { mgr.restore(picked) }.onSuccess {
                            Toast.makeText(context, "已还原到 ${it.absolutePath}", Toast.LENGTH_SHORT).show()
                            onChanged()
                        }.onFailure {
                            Toast.makeText(context, "还原失败：${it.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton("彻底删除") { _, _ ->
                        mgr.deletePermanently(picked)
                        Toast.makeText(context, "已彻底删除", Toast.LENGTH_SHORT).show()
                        onChanged()
                    }
                    .setNeutralButton("取消", null)
                    .show()
            }
            .setNeutralButton("清空回收站") { _, _ ->
                mgr.clearAll()
                Toast.makeText(context, "已清空回收站", Toast.LENGTH_SHORT).show()
                onChanged()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    /**
     * 全局统一耗时操作进度弹窗，杜绝点击后静默无反应
     */
    class MtProgressController(
        private val dialog: AlertDialog,
        private val msgView: TextView,
        private val barView: android.widget.ProgressBar,
        private val pctView: TextView,
        private val taskId: Int = -1,
        private val titleView: TextView? = null,
        private val baseTitle: String = "",
        private val totalBarView: android.widget.ProgressBar? = null
    ) {
        @Volatile
        var isCancelled: Boolean = false
            private set

        @Volatile
        private var finishedInTaskCenter: Boolean = false

        @Volatile
        private var lastUiUpdateMs: Long = 0L

        fun cancel() {
            isCancelled = true
            if (!finishedInTaskCenter && taskId > 0) {
                finishedInTaskCenter = true
                com.shadiao.manager.tools.BackgroundTaskCenter.completeTask(taskId, false, "已手动取消", null)
            }
            dismissOnlyUi()
        }

        fun update(message: String, current: Int = -1, total: Int = -1) {
            val now = System.currentTimeMillis()
            val isTerminal = current >= 0 && total > 0 && current >= total
            if (!isTerminal && now - lastUiUpdateMs < 80L) return
            lastUiUpdateMs = now
            val pct = if (current >= 0 && total > 0) (current * 100 / total).coerceIn(0, 100) else 0
            if (taskId > 0 && !finishedInTaskCenter) {
                val stepLabel = if (total > 0) "$current / $total" else message
                com.shadiao.manager.tools.BackgroundTaskCenter.updateProgress(taskId, pct, stepLabel, message)
            }
            msgView.post {
                msgView.text = message
                if (titleView != null && baseTitle.isNotEmpty()) {
                    titleView.text = when {
                        total > 0 -> "$baseTitle($current/$total)"
                        current > 0 -> "$baseTitle($current)"
                        else -> baseTitle
                    }
                }
                if (current >= 0 && total > 0) {
                    barView.isIndeterminate = false
                    barView.max = total
                    barView.progress = current.coerceIn(0, total)
                    totalBarView?.let { tb ->
                        tb.isIndeterminate = false
                        tb.max = total
                        tb.progress = current.coerceIn(0, total)
                    }
                    pctView.visibility = View.VISIBLE
                    pctView.text = "$current / $total ($pct%)"
                } else if (current > 0) {
                    barView.isIndeterminate = true
                    totalBarView?.isIndeterminate = true
                    pctView.visibility = View.VISIBLE
                    pctView.text = "已处理 $current 个..."
                } else {
                    barView.isIndeterminate = true
                    totalBarView?.isIndeterminate = true
                    pctView.visibility = View.GONE
                }
            }
        }

        fun finish(success: Boolean, summary: String, resultDir: File? = null, errorDetail: String? = null) {
            if (!finishedInTaskCenter && taskId > 0) {
                finishedInTaskCenter = true
                com.shadiao.manager.tools.BackgroundTaskCenter.completeTask(taskId, success, summary, resultDir, errorDetail.orEmpty())
            }
            dismissOnlyUi()
        }

        fun dismiss() {
            if (!finishedInTaskCenter && taskId > 0) {
                finishedInTaskCenter = true
                com.shadiao.manager.tools.BackgroundTaskCenter.completeTask(
                    taskId,
                    !isCancelled,
                    if (isCancelled) "已取消" else "已完成",
                    null
                )
            }
            dismissOnlyUi()
        }

        private fun dismissOnlyUi() {
            msgView.post {
                runCatching { if (dialog.isShowing) dialog.dismiss() }
            }
        }
    }

    fun showProgressDialog(context: Context, title: String, initialMessage: String = "正在处理，请稍候..."): MtProgressController {
        val task = com.shadiao.manager.tools.BackgroundTaskCenter.startTask(title)
        com.shadiao.manager.tools.BackgroundTaskCenter.updateProgress(task.id, 0, initialMessage, initialMessage)
        val d = context.resources.displayMetrics.density
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (10 * d).toInt())
        }
        val msgTv = TextView(context).apply {
            text = initialMessage
            textSize = 14f
            maxLines = 2
            setTextColor(Color.parseColor("#212121"))
        }
        val bar = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (12 * d).toInt()
            }
        }
        val pctTv = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#616161"))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = (6 * d).toInt()
            }
        }
        box.addView(msgTv)
        box.addView(bar)
        box.addView(pctTv)
        lateinit var ctrl: MtProgressController
        val dlg = AlertDialog.Builder(context)
            .setTitle(title)
            .setView(box)
            .setCancelable(false)
            .setNeutralButton("隐藏") { dInterface, _ ->
                dInterface.dismiss()
                Toast.makeText(context, "已转入顶部「任务区」后台运行", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消") { _, _ ->
                ctrl.cancel()
            }
            .create()
        ctrl = MtProgressController(dlg, msgTv, bar, pctTv, taskId = task.id)
        dlg.show()
        return ctrl
    }

    /**
     * 1:1 仿 MT 管理器实时进度弹窗（标题带 (已完成/总数) + 右上角「隐藏」按钮 + 当前文件进度 + 总进度条 + 同步记录到任务区）
     */
    fun showMtStyleTaskDialog(
        context: Context,
        taskTitle: String,
        actionTitle: String,
        initialMessage: String = "正在准备..."
    ): MtProgressController {
        val task = com.shadiao.manager.tools.BackgroundTaskCenter.startTask(taskTitle)
        com.shadiao.manager.tools.BackgroundTaskCenter.updateProgress(task.id, 0, initialMessage, initialMessage)
        val d = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding((20 * d).toInt(), (18 * d).toInt(), (20 * d).toInt(), (18 * d).toInt())
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(context).apply {
            text = actionTitle
            textSize = 17.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#212121"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        lateinit var dlg: AlertDialog
        val btnHide = TextView(context).apply {
            text = "隐藏"
            textSize = 14f
            setTextColor(Color.parseColor("#1976D2"))
            setPadding((10 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
            setOnClickListener {
                runCatching { if (dlg.isShowing) dlg.dismiss() }
                Toast.makeText(context, "已转入顶部「任务区」后台运行", Toast.LENGTH_SHORT).show()
            }
        }
        header.addView(titleTv)
        header.addView(btnHide)
        root.addView(header)

        val msgTv = TextView(context).apply {
            text = initialMessage
            textSize = 13.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setTextColor(Color.parseColor("#424242"))
            setPadding(0, (14 * d).toInt(), 0, (4 * d).toInt())
        }
        root.addView(msgTv)

        val curBar = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (8 * d).toInt())
        }
        root.addView(curBar)

        val totalLabel = TextView(context).apply {
            text = "总进度"
            textSize = 14f
            setTextColor(Color.parseColor("#212121"))
            setPadding(0, (14 * d).toInt(), 0, (4 * d).toInt())
        }
        root.addView(totalLabel)

        val totalBar = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (8 * d).toInt())
        }
        root.addView(totalBar)

        val pctTv = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#616161"))
            visibility = View.GONE
            setPadding(0, (6 * d).toInt(), 0, 0)
        }
        root.addView(pctTv)

        dlg = AlertDialog.Builder(context)
            .setView(root)
            .setCancelable(false)
            .create()
        val ctrl = MtProgressController(
            dialog = dlg,
            msgView = msgTv,
            barView = curBar,
            pctView = pctTv,
            taskId = task.id,
            titleView = titleTv,
            baseTitle = actionTitle,
            totalBarView = totalBar
        )
        dlg.show()
        return ctrl
    }

    /**
     * 1:1 对齐 MT 管理器「打开方式...」顶部 5 标签网格弹窗：内置 | 文本 | 图片 | 视频 | 音频
     */
    fun showMultiTabOpenWithDialog(
        context: Context,
        title: String = "打开方式...",
        tabs: List<Pair<String, List<GridMenuAction>>>,
        extraFooterActions: List<Pair<String, () -> Unit>> = emptyList()
    ) {
        val d = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * d).toInt(), (14 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
        }
        header.addView(TextView(context).apply {
            text = title
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#212121"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(header)

        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#FAFAFA"))
        }
        val contentHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val dialog = AlertDialog.Builder(context).setView(root).create()
        val tabViews = mutableListOf<TextView>()

        fun renderTab(selectedIdx: Int) {
            tabViews.forEachIndexed { idx, tv ->
                val active = idx == selectedIdx
                tv.setTextColor(Color.parseColor(if (active) "#1976D2" else "#616161"))
                tv.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                tv.setBackgroundColor(Color.parseColor(if (active) "#E3F2FD" else "#FAFAFA"))
            }
            contentHost.removeAllViews()
            val actions = tabs.getOrNull(selectedIdx)?.second.orEmpty()
            val scroll = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (340 * d).toInt())
            }
            val grid = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (10 * d).toInt())
            }
            val cols = 4
            for (rowStart in actions.indices step cols) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                for (c in 0 until cols) {
                    val item = actions.getOrNull(rowStart + c)
                    val cell = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        setPadding((4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt())
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    if (item != null) {
                        val icon = ImageView(context).apply {
                            val sz = (40 * d).toInt()
                            layoutParams = LinearLayout.LayoutParams(sz, sz)
                            if (item.iconDrawable != null) {
                                setImageDrawable(item.iconDrawable)
                            } else {
                                setImageResource(item.iconRes)
                                if (item.badgeColor != 0) setColorFilter(item.badgeColor)
                            }
                        }
                        val label = TextView(context).apply {
                            text = item.label
                            textSize = 11.5f
                            gravity = Gravity.CENTER
                            maxLines = 2
                            setTextColor(Color.parseColor("#333333"))
                            setPadding(0, (4 * d).toInt(), 0, 0)
                        }
                        cell.addView(icon)
                        cell.addView(label)
                        cell.setOnClickListener {
                            dialog.dismiss()
                            item.onClick()
                        }
                    }
                    row.addView(cell)
                }
                grid.addView(row)
            }
            scroll.addView(grid)
            contentHost.addView(scroll)
        }

        tabs.forEachIndexed { idx, (tabTitle, _) ->
            val tv = TextView(context).apply {
                text = tabTitle
                textSize = 13.5f
                gravity = Gravity.CENTER
                setPadding((8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { renderTab(idx) }
            }
            tabViews.add(tv)
            tabBar.addView(tv)
        }

        root.addView(tabBar)
        root.addView(View(context).apply {
            setBackgroundColor(Color.parseColor("#E0E0E0"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        })
        root.addView(contentHost)

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }
        extraFooterActions.forEach { (btnLabel, act) ->
            footer.addView(TextView(context).apply {
                text = btnLabel
                textSize = 13.5f
                setTextColor(Color.parseColor("#1976D2"))
                setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
                setOnClickListener {
                    dialog.dismiss()
                    act()
                }
            })
        }
        footer.addView(TextView(context).apply {
            text = "关闭"
            textSize = 13.5f
            setTextColor(Color.parseColor("#616161"))
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            setOnClickListener { dialog.dismiss() }
        })
        root.addView(footer)

        renderTab(0)
        dialog.show()
    }

}
