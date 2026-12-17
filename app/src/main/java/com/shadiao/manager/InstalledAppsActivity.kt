package com.shadiao.manager

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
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
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.shadiao.manager.browser.RootShellHelper
import com.shadiao.manager.settings.AppRuntimeLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.util.Locale

class InstalledAppsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SELECTED_APK_PATH = "extra_selected_apk_path"
        const val EXTRA_LOCATE_APK_PATH = "extra_locate_apk_path"
        private const val PREFS_NAME = "installed_apps_prefs"
        private const val PERM_GET_INSTALLED_APPS = "com.android.permission.GET_INSTALLED_APPS"
        private const val REQ_GET_INSTALLED_APPS = 2001
        private const val REQ_SHIZUKU_APPS = 2002
        @Volatile
        private var cachedAppsList: List<InstalledAppItem>? = null
    }

    data class InstalledAppItem(
        val appName: String,
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
        val sourceDir: String,
        val sizeBytes: Long,
        val splitSizeBytes: Long,
        val isSystem: Boolean,
        val firstInstallTime: Long,
        val lastUpdateTime: Long,
        val icon: Drawable?
    )

    private lateinit var tvTitle: TextView
    private lateinit var etSearch: EditText
    private lateinit var btnBack: ImageView
    private lateinit var btnSearch: ImageView
    private lateinit var btnMore: ImageView
    private lateinit var tvTabUser: TextView
    private lateinit var tvTabSystem: TextView
    private lateinit var indicatorUser: View
    private lateinit var indicatorSystem: View
    private lateinit var listView: ListView
    private lateinit var progressBar: ProgressBar
    private lateinit var fabMultiContainer: LinearLayout

    private val allApps = mutableListOf<InstalledAppItem>()
    private val displayedApps = mutableListOf<InstalledAppItem>()
    private val selectedPackages = linkedSetOf<String>()

    private var showingSystemApps = false
    private var multiSelectMode = false
    private var searchOpen = false
    private var sortField = 0 // 0=name, 1=pkg, 2=size, 3=firstInstall, 4=lastUpdate
    private var sortReverse = false
    private var promptedPermissionGuide = false

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, MODE_PRIVATE) }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_SHIZUKU_APPS) {
            AppRuntimeLogger.i("InstalledApps", "Shizuku 授权回调 grantResult=$grantResult")
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                loadInstalledApps()
            }
        }
    }

    private val iconCache = java.util.concurrent.ConcurrentHashMap<String, android.graphics.drawable.Drawable>()
    private val labelCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val sizeCache = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val iconPool = java.util.concurrent.Executors.newFixedThreadPool(4)

    private class AppRowHolder(
        val icon: ImageView,
        val name: TextView,
        val meta: TextView,
        val pkg: TextView
    )

    private val adapter = object : BaseAdapter() {
        override fun getCount(): Int = displayedApps.size
        override fun getItem(position: Int): Any = displayedApps[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val d = resources.displayMetrics.density
            val item = displayedApps[position]
            val selected = item.packageName in selectedPackages

            val row: LinearLayout
            val holder: AppRowHolder
            if (convertView is LinearLayout && convertView.tag is AppRowHolder) {
                row = convertView
                holder = convertView.tag as AppRowHolder
            } else {
                row = LinearLayout(this@InstalledAppsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
                }
                val ivIcon = ImageView(this@InstalledAppsActivity).apply {
                    layoutParams = LinearLayout.LayoutParams((42 * d).toInt(), (42 * d).toInt())
                }
                val textCol = LinearLayout(this@InstalledAppsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = (14 * d).toInt()
                    }
                }
                val tvName = TextView(this@InstalledAppsActivity).apply {
                    textSize = 15.5f
                    setTextColor(Color.parseColor("#222222"))
                    maxLines = 1
                }
                val tvMeta = TextView(this@InstalledAppsActivity).apply {
                    textSize = 12f
                    setTextColor(Color.parseColor("#666666"))
                }
                val tvPkg = TextView(this@InstalledAppsActivity).apply {
                    textSize = 11.5f
                    setTextColor(Color.parseColor("#888888"))
                    maxLines = 1
                }
                textCol.addView(tvName)
                textCol.addView(tvMeta)
                textCol.addView(tvPkg)
                row.addView(ivIcon)
                row.addView(textCol)
                holder = AppRowHolder(ivIcon, tvName, tvMeta, tvPkg)
                row.tag = holder
            }

            row.setBackgroundColor(if (selected) Color.parseColor("#E3F2FD") else Color.WHITE)
            holder.name.text = item.appName
            val sizeText = formatSizeMb(item.sizeBytes)
            val splitSuffix = if (item.splitSizeBytes > 0L) "  SPLIT+${formatSizeMb(item.splitSizeBytes)}" else ""
            holder.meta.text = "${item.versionName}.${item.versionCode}  $sizeText$splitSuffix"
            holder.pkg.text = item.packageName

            val cached = item.icon ?: iconCache[item.packageName]
            holder.icon.tag = item.packageName
            if (cached != null) {
                holder.icon.setImageDrawable(cached)
            } else {
                holder.icon.setImageResource(R.drawable.ic_mt_apk)
                val pkgKey = item.packageName
                iconPool.execute {
                    val loaded = runCatching { packageManager.getApplicationIcon(pkgKey) }.getOrNull()
                    if (loaded != null) {
                        iconCache[pkgKey] = loaded
                        runOnUiThread {
                            if (holder.icon.tag == pkgKey) {
                                holder.icon.setImageDrawable(loaded)
                            }
                        }
                    }
                }
            }
            return row
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_installed_apps)
        window.statusBarColor = Color.parseColor("#262626")

        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermListener) }

        tvTitle = findViewById(R.id.tvAppsTitle)
        etSearch = findViewById(R.id.etAppsSearch)
        btnBack = findViewById(R.id.btnAppsBack)
        btnSearch = findViewById(R.id.btnAppsSearch)
        btnMore = findViewById(R.id.btnAppsMore)
        tvTabUser = findViewById(R.id.tvTabUser)
        tvTabSystem = findViewById(R.id.tvTabSystem)
        indicatorUser = findViewById(R.id.indicatorUser)
        indicatorSystem = findViewById(R.id.indicatorSystem)
        listView = findViewById(R.id.lvInstalledApps)
        progressBar = findViewById(R.id.appsLoadingProgress)
        fabMultiContainer = findViewById(R.id.fabMultiContainer)

        sortField = prefs.getInt("sort_field", 4)
        sortReverse = prefs.getBoolean("sort_reverse", false)

        listView.adapter = adapter

        btnBack.setOnClickListener {
            if (multiSelectMode) {
                exitMultiSelect()
            } else if (searchOpen) {
                toggleSearch(false)
            } else {
                finish()
            }
        }

        btnSearch.setOnClickListener { toggleSearch(!searchOpen) }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshFilteredList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnMore.setOnClickListener { showMoreMenu(it) }

        findViewById<View>(R.id.tabUserApps).setOnClickListener {
            if (showingSystemApps) {
                showingSystemApps = false
                updateTabs()
                refreshFilteredList()
            }
        }
        findViewById<View>(R.id.tabSystemApps).setOnClickListener {
            if (!showingSystemApps) {
                showingSystemApps = true
                updateTabs()
                refreshFilteredList()
            }
        }

        findViewById<View>(R.id.fabCancelMulti).setOnClickListener { exitMultiSelect() }
        findViewById<View>(R.id.fabUninstallMulti).setOnClickListener { uninstallSelectedAppsSilent() }
        findViewById<View>(R.id.fabExtractMulti).setOnClickListener { extractSelectedApps() }

        listView.setOnItemClickListener { _, _, position, _ ->
            val item = displayedApps[position]
            if (multiSelectMode) {
                if (item.packageName in selectedPackages) selectedPackages.remove(item.packageName)
                else selectedPackages.add(item.packageName)
                updateMultiSelectHeader()
                adapter.notifyDataSetChanged()
            } else {
                showSingleAppMenu(item)
            }
        }

        listView.setOnItemLongClickListener { _, _, position, _ ->
            val item = displayedApps[position]
            multiSelectMode = true
            selectedPackages.add(item.packageName)
            updateMultiSelectHeader()
            adapter.notifyDataSetChanged()
            true
        }

        updateTabs()
        ensureAppListPermissionAndLoad()
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermListener) }
    }

    private fun ensureAppListPermissionAndLoad() {
        val granted = ContextCompat.checkSelfPermission(this, PERM_GET_INSTALLED_APPS) == PackageManager.PERMISSION_GRANTED
        AppRuntimeLogger.i("InstalledApps", "GET_INSTALLED_APPS granted=$granted")
        if (!granted) {
            ActivityCompat.requestPermissions(this, arrayOf(PERM_GET_INSTALLED_APPS), REQ_GET_INSTALLED_APPS)
        } else {
            loadInstalledApps()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_GET_INSTALLED_APPS) {
            val ok = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            AppRuntimeLogger.i("InstalledApps", "onRequestPermissionsResult GET_INSTALLED_APPS=$ok")
            loadInstalledApps()
        }
    }

    private fun updateTabs() {
        tvTabUser.setTextColor(if (!showingSystemApps) Color.WHITE else Color.parseColor("#9E9E9E"))
        tvTabUser.typeface = if (!showingSystemApps) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        indicatorUser.visibility = if (!showingSystemApps) View.VISIBLE else View.INVISIBLE

        tvTabSystem.setTextColor(if (showingSystemApps) Color.WHITE else Color.parseColor("#9E9E9E"))
        tvTabSystem.typeface = if (showingSystemApps) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        indicatorSystem.visibility = if (showingSystemApps) View.VISIBLE else View.INVISIBLE
    }

    private fun toggleSearch(open: Boolean) {
        searchOpen = open
        if (open) {
            tvTitle.visibility = View.GONE
            etSearch.visibility = View.VISIBLE
            etSearch.requestFocus()
        } else {
            etSearch.setText("")
            etSearch.visibility = View.GONE
            tvTitle.visibility = View.VISIBLE
            refreshFilteredList()
        }
    }

    private fun updateMultiSelectHeader() {
        if (multiSelectMode) {
            tvTitle.text = "已选: ${selectedPackages.size}"
            tvTitle.visibility = View.VISIBLE
            etSearch.visibility = View.GONE
            btnBack.setImageResource(R.drawable.ic_ed_close)
            fabMultiContainer.visibility = View.VISIBLE
        } else {
            tvTitle.text = "已安装应用"
            btnBack.setImageResource(R.drawable.ic_nav_back)
            fabMultiContainer.visibility = View.GONE
        }
    }

    private fun exitMultiSelect() {
        multiSelectMode = false
        selectedPackages.clear()
        updateMultiSelectHeader()
        adapter.notifyDataSetChanged()
    }

    private fun loadInstalledApps(forceRefresh: Boolean = false) {
        val cached = cachedAppsList
        if (!forceRefresh && !cached.isNullOrEmpty()) {
            allApps.clear()
            allApps.addAll(cached)
            progressBar.visibility = View.GONE
            refreshFilteredList()
            return
        }
        progressBar.visibility = View.VISIBLE
        val t0 = System.currentTimeMillis()
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val pm = packageManager
                @Suppress("DEPRECATION")
                var pkgs: List<PackageInfo> = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L)) else pm.getInstalledPackages(0)
                }.getOrDefault(emptyList())

                val chunked = pkgs.chunked((pkgs.size / 4).coerceAtLeast(1))
                val items = java.util.Collections.synchronizedList(mutableListOf<InstalledAppItem>())
                val workers = chunked.map { chunk ->
                    Thread {
                        for (pi in chunk) {
                            buildItemFromPackageInfo(pm, pi)?.let { items.add(it) }
                        }
                    }.apply { start() }
                }
                workers.forEach { it.join() }
                val itemsList = items.toMutableList()
                AppRuntimeLogger.i("InstalledApps", "getInstalledPackages 返回 ${itemsList.size} 个应用")

                // 若被系统（如 MIUI/HyperOS）拦截仅返回自身，尝试 Shizuku / Root 的 pm list packages -f
                if (itemsList.size <= 1 && RootShellHelper.hasRootAccess()) {
                    val shellLines = RootShellHelper.runCommandLines("pm list packages -f 2>/dev/null", timeoutSec = 10).orEmpty()
                    AppRuntimeLogger.i("InstalledApps", "Shell pm list packages -f 返回 ${shellLines.size} 行")
                    val existing = itemsList.map { it.packageName }.toMutableSet()
                    for (line in shellLines) {
                        val raw = line.trim()
                        if (!raw.startsWith("package:")) continue
                        val body = raw.removePrefix("package:")
                        val eqIdx = body.lastIndexOf('=')
                        if (eqIdx <= 0) continue
                        val apkPath = body.substring(0, eqIdx)
                        val pkgName = body.substring(eqIdx + 1)
                        if (pkgName in existing) continue
                        existing.add(pkgName)

                        val pi = runCatching { pm.getPackageInfo(pkgName, 0) }.getOrNull()
                            ?: runCatching { pm.getPackageArchiveInfo(apkPath, 0) }.getOrNull()
                        if (pi != null) {
                            val ai = pi.applicationInfo
                            if (ai != null && ai.sourceDir.isNullOrBlank()) {
                                ai.sourceDir = apkPath
                                ai.publicSourceDir = apkPath
                            }
                            buildItemFromPackageInfo(pm, pi, fallbackPath = apkPath)?.let { itemsList.add(it) }
                        } else {
                            val f = File(apkPath)
                            val isSys = apkPath.startsWith("/system/") || apkPath.startsWith("/product/") ||
                                apkPath.startsWith("/vendor/") || apkPath.startsWith("/system_ext/")
                            itemsList.add(
                                InstalledAppItem(
                                    appName = pkgName,
                                    packageName = pkgName,
                                    versionName = "?",
                                    versionCode = 0L,
                                    sourceDir = apkPath,
                                    sizeBytes = f.length(),
                                    splitSizeBytes = 0L,
                                    isSystem = isSys,
                                    firstInstallTime = f.lastModified(),
                                    lastUpdateTime = f.lastModified(),
                                    icon = null
                                )
                            )
                        }
                    }
                }
                itemsList
            }
            progressBar.visibility = View.GONE
            cachedAppsList = loaded
            allApps.clear()
            allApps.addAll(loaded)
            AppRuntimeLogger.i("InstalledApps", "首屏秒开 ${loaded.size} 个应用，耗时 ${System.currentTimeMillis() - t0}ms")
            refreshFilteredList()

            // 第二阶段：后台 4 线程静默补全中文应用名与 APK 大小，不阻塞首屏操作
            val needHydrate = loaded.filter { !labelCache.containsKey(it.packageName) || it.sizeBytes <= 0L }
            if (needHydrate.isNotEmpty()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val pm = packageManager
                    val chunks = needHydrate.chunked((needHydrate.size / 4).coerceAtLeast(1))
                    val workers = chunks.map { chunk ->
                        Thread {
                            for (item in chunk) {
                                val pkg = item.packageName
                                if (!labelCache.containsKey(pkg)) {
                                    val lbl = runCatching {
                                        val ai = pm.getApplicationInfo(pkg, 0)
                                        pm.getApplicationLabel(ai).toString()
                                    }.getOrNull()
                                    if (!lbl.isNullOrBlank()) labelCache[pkg] = lbl
                                }
                                if (!sizeCache.containsKey(pkg)) {
                                    sizeCache[pkg] = runCatching { File(item.sourceDir).length() }.getOrDefault(0L)
                                }
                            }
                        }.apply { start() }
                    }
                    workers.forEach { it.join() }
                    val updated = loaded.map { it ->
                        it.copy(
                            appName = labelCache[it.packageName] ?: it.appName,
                            sizeBytes = sizeCache[it.packageName] ?: it.sizeBytes
                        )
                    }
                    withContext(Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            cachedAppsList = updated
                            allApps.clear()
                            allApps.addAll(updated)
                            refreshFilteredList()
                        }
                    }
                }
            }

            if (loaded.size <= 1 && !promptedPermissionGuide) {
                promptedPermissionGuide = true
                showMissingAppListPermissionDialog()
            }
        }
    }

    private fun buildItemFromPackageInfo(
        pm: PackageManager,
        pi: PackageInfo,
        fallbackPath: String? = null
    ): InstalledAppItem? {
        val ai = pi.applicationInfo
        val src = ai?.sourceDir?.takeIf { it.isNotBlank() } ?: fallbackPath ?: return null
        val label = labelCache[pi.packageName]
            ?: ai?.nonLocalizedLabel?.toString()?.takeIf { it.isNotBlank() }
            ?: pi.packageName
        val cachedSize = sizeCache[pi.packageName] ?: 0L
        val verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pi.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pi.versionCode.toLong()
        }
        val splitBytes = 0L // 延迟到点击详情时再统计 split 体积，首屏秒开
        val isSys = if (ai != null) {
            (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        } else {
            src.startsWith("/system/") || src.startsWith("/product/") || src.startsWith("/vendor/")
        }
        val icon: android.graphics.drawable.Drawable? = iconCache[pi.packageName]
        return InstalledAppItem(
            appName = label,
            packageName = pi.packageName,
            versionName = pi.versionName ?: "1.0",
            versionCode = verCode,
            sourceDir = src,
            sizeBytes = cachedSize,
            splitSizeBytes = splitBytes,
            isSystem = isSys,
            firstInstallTime = pi.firstInstallTime,
            lastUpdateTime = pi.lastUpdateTime,
            icon = icon
        )
    }

    private fun showMissingAppListPermissionDialog() {
        val builder = AlertDialog.Builder(this)
            .setTitle("需要“读取应用列表”权限")
            .setMessage(
                "当前系统仅允许读取本应用自身。请在应用权限中开启“获取应用列表”（读取已安装应用），或通过 Shizuku 授权后重试。"
            )
            .setPositiveButton("去系统设置开启") { _, _ ->
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
            .setNegativeButton("取消", null)
        if (RootShellHelper.isShizukuRunning() && !RootShellHelper.hasShizukuAccess()) {
            builder.setNeutralButton("Shizuku 授权") { _, _ ->
                runCatching { Shizuku.requestPermission(REQ_SHIZUKU_APPS) }
            }
        }
        builder.show()
    }

    private fun refreshFilteredList() {
        val q = etSearch.text?.toString().orEmpty().trim().lowercase(Locale.getDefault())
        val base = allApps.filter { it.isSystem == showingSystemApps }
            .filter { q.isEmpty() || it.appName.lowercase(Locale.getDefault()).contains(q) || it.packageName.lowercase(Locale.getDefault()).contains(q) }

        val cmp = Comparator<InstalledAppItem> { a, b ->
            val r = when (sortField) {
                0 -> a.appName.lowercase(Locale.getDefault()).compareTo(b.appName.lowercase(Locale.getDefault()))
                1 -> a.packageName.compareTo(b.packageName)
                2 -> a.sizeBytes.compareTo(b.sizeBytes)
                3 -> a.firstInstallTime.compareTo(b.firstInstallTime)
                else -> b.lastUpdateTime.compareTo(a.lastUpdateTime)
            }
            if (sortReverse) -r else r
        }

        displayedApps.clear()
        displayedApps.addAll(base.sortedWith(cmp))
        adapter.notifyDataSetChanged()
    }

    private fun showMoreMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 0, 0, "排序方式")
        popup.menu.add(0, 1, 1, "全选")
        popup.menu.add(0, 2, 2, "刷新")
        popup.menu.add(0, 3, 3, "设置")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                0 -> showSortDialog()
                1 -> {
                    multiSelectMode = true
                    selectedPackages.addAll(displayedApps.map { it.packageName })
                    updateMultiSelectHeader()
                    adapter.notifyDataSetChanged()
                }
                2 -> loadInstalledApps(forceRefresh = true)
                3 -> showSettingsDialog()
            }
            true
        }
        popup.show()
    }

    private fun showSortDialog() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), 0)
        }
        val rg = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val options = listOf("应用名称", "应用包名", "安装包大小", "首次安装时间", "最后更新时间")
        options.forEachIndexed { idx, label ->
            rg.addView(RadioButton(this).apply {
                id = 2000 + idx
                text = label
                textSize = 15f
                setPadding((8 * d).toInt(), (8 * d).toInt(), 0, (8 * d).toInt())
            })
        }
        rg.check(2000 + sortField)
        val cbReverse = CheckBox(this).apply {
            text = "逆向排序"
            isChecked = sortReverse
            textSize = 15f
        }
        box.addView(rg)
        box.addView(cbReverse)

        AlertDialog.Builder(this)
            .setTitle("排序方式")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                sortField = (rg.checkedRadioButtonId - 2000).coerceIn(0, 4)
                sortReverse = cbReverse.isChecked
                prefs.edit().putInt("sort_field", sortField).putBoolean("sort_reverse", sortReverse).apply()
                refreshFilteredList()
            }
            .show()
    }

    private fun showSettingsDialog() {
        val d = resources.displayMetrics.density
        val defaultDir = File(Environment.getExternalStorageDirectory(), "SDManager/apks").absolutePath
        val savedDir = prefs.getString("extract_dir", defaultDir) ?: defaultDir
        val savedPattern = prefs.getString("name_pattern", "{AN}_{AV}.apk") ?: "{AN}_{AV}.apk"
        val sigCheck = prefs.getBoolean("sig_check", false)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), (4 * d).toInt())
        }
        box.addView(TextView(this).apply {
            text = "已安装应用"
            textSize = 12.5f
            setTextColor(Color.parseColor("#2196F3"))
            setPadding(0, 0, 0, (10 * d).toInt())
        })
        box.addView(TextView(this).apply {
            text = "存放路径"
            textSize = 12f
            setTextColor(Color.parseColor("#757575"))
        })
        val etDir = EditText(this).apply { setText(savedDir); isSingleLine = true }
        box.addView(etDir)

        box.addView(TextView(this).apply {
            text = "命名表达式"
            textSize = 12f
            setTextColor(Color.parseColor("#757575"))
            setPadding(0, (8 * d).toInt(), 0, 0)
        })
        val etPattern = EditText(this).apply { setText(savedPattern); isSingleLine = true }
        box.addView(etPattern)

        box.addView(TextView(this).apply {
            text = "{AN}: APK 应用名称\n{AP}: APK 应用包名\n{AV}: APK 版本名称\n{AC}: APK 版本号"
            textSize = 12f
            setTextColor(Color.parseColor("#2196F3"))
            setPadding(0, (4 * d).toInt(), 0, (10 * d).toInt())
        })

        box.addView(TextView(this).apply {
            text = "其它"
            textSize = 12f
            setTextColor(Color.parseColor("#2196F3"))
        })
        val swRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val swSig = SwitchCompat(this).apply { isChecked = sigCheck }
        swRow.addView(TextView(this).apply {
            text = "开启签名校验"
            textSize = 14.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        swRow.addView(swSig)
        box.addView(swRow)

        box.addView(TextView(this).apply {
            text = "开启后在查看 apk 信息时会计算签名百分比，文件越大计算用时越长；关闭后则跳过计算步骤，默认为签名有效。正常情况下无需开启，因为无签名的 apk 是无法成功安装的，除非您对系统进行了修改。"
            textSize = 11.5f
            setTextColor(Color.parseColor("#757575"))
            setPadding(0, (4 * d).toInt(), 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle("设置")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                prefs.edit()
                    .putString("extract_dir", etDir.text.toString().trim().ifEmpty { defaultDir })
                    .putString("name_pattern", etPattern.text.toString().trim().ifEmpty { "{AN}_{AV}.apk" })
                    .putBoolean("sig_check", swSig.isChecked)
                    .apply()
                Toast.makeText(this, "已保存设置", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showSingleAppMenu(item: InstalledAppItem) {
        AlertDialog.Builder(this)
            .setTitle(item.appName)
            .setItems(arrayOf("查看 APK 信息与功能", "提取安装包", "定位到安装包所在目录")) { _, which ->
                when (which) {
                    0 -> {
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_SELECTED_APK_PATH, item.sourceDir))
                        finish()
                    }
                    1 -> extractApps(listOf(item))
                    2 -> {
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_LOCATE_APK_PATH, item.sourceDir))
                        finish()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun uninstallSelectedAppsSilent() {
        val pkgs = selectedPackages.toList()
        if (pkgs.isEmpty()) {
            Toast.makeText(this, "请先勾选要卸载的应用", Toast.LENGTH_SHORT).show()
            return
        }
        val targets = allApps.filter { it.packageName in selectedPackages }
        val preview = targets.take(6).joinToString("\n") { "• ${it.appName} (${it.packageName})" } +
            if (targets.size > 6) "\n...等共 ${targets.size} 个应用" else ""
        AlertDialog.Builder(this)
            .setTitle("Root / Shizuku 批量静默卸载 (${pkgs.size} 项)")
            .setMessage("确定静默卸载以下应用吗？\n\n$preview")
            .setPositiveButton("开始静默卸载") { _, _ ->
                val dlg = com.shadiao.manager.ui.MtDialogs.showProgressDialog(
                    this,
                    "批量静默卸载 (${pkgs.size} 项)",
                    "正在执行卸载，请稍候..."
                )
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        com.shadiao.manager.repacker.BatchPackageInstaller.batchUninstallPackages(pkgs)
                    }
                    dlg.finish(res.failed == 0, "成功 ${res.succeeded} 项，失败 ${res.failed} 项")
                    exitMultiSelect()
                    loadInstalledApps(forceRefresh = true)
                    val failDetails = res.details.filter { !it.success }
                        .take(5)
                        .joinToString("\n") { "${it.target}: ${it.output}" }
                    val msg = buildString {
                        append("共 ${res.total} 项：成功 ${res.succeeded} 项，失败 ${res.failed} 项")
                        if (failDetails.isNotEmpty()) append("\n\n失败详情：\n$failDetails")
                    }
                    AlertDialog.Builder(this@InstalledAppsActivity)
                        .setTitle("批量静默卸载完成")
                        .setMessage(msg)
                        .setPositiveButton("确定", null)
                        .show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun extractSelectedApps() {
        val list = allApps.filter { it.packageName in selectedPackages }
        if (list.isEmpty()) return
        extractApps(list)
    }

    private fun extractApps(items: List<InstalledAppItem>) {
        val defaultDir = File(Environment.getExternalStorageDirectory(), "SDManager/apks").absolutePath
        val outDirPath = prefs.getString("extract_dir", defaultDir) ?: defaultDir
        val pattern = prefs.getString("name_pattern", "{AN}_{AV}.apk") ?: "{AN}_{AV}.apk"

        val ctrl = com.shadiao.manager.ui.MtDialogs.showMtStyleTaskDialog(
            context = this,
            taskTitle = "提取安装包 (${items.size} 个)",
            actionTitle = "正在提取...",
            initialMessage = "准备提取 ${items.size} 个应用安装包..."
        )
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    var targetDir = File(outDirPath)
                    if (!targetDir.exists() && !targetDir.mkdirs() || !targetDir.canWrite()) {
                        targetDir = File(getExternalFilesDir(null) ?: filesDir, "apks").apply { mkdirs() }
                    }
                    var count = 0
                    var lastDest: File? = null
                    val total = items.size.coerceAtLeast(1)
                    for (app in items) {
                        val fileName = pattern
                            .replace("{AN}", sanitizeName(app.appName))
                            .replace("{AP}", sanitizeName(app.packageName))
                            .replace("{AV}", sanitizeName(app.versionName))
                            .replace("{AC}", app.versionCode.toString())
                        val dest = File(targetDir, fileName)
                        File(app.sourceDir).copyTo(dest, overwrite = true)
                        lastDest = dest
                        count++
                        ctrl.update(fileName, count, total)
                    }
                    Triple(count, targetDir, lastDest)
                }
            }
            res.onSuccess { (count, dir, lastDest) ->
                ctrl.finish(true, "已提取 $count 个安装包", dir)
                if (multiSelectMode) exitMultiSelect()
                val dlg = AlertDialog.Builder(this@InstalledAppsActivity)
                    .setTitle("提取完成")
                    .setMessage("已成功提取 $count 个安装包到：\n${dir.absolutePath}")
                    .setPositiveButton("确定", null)
                if (lastDest != null && lastDest.exists()) {
                    dlg.setNeutralButton("定位") { _, _ ->
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_LOCATE_APK_PATH, lastDest.absolutePath))
                        finish()
                    }
                }
                dlg.show()
            }.onFailure { err ->
                ctrl.finish(false, err.message ?: "提取失败", null, err.stackTraceToString())
                Toast.makeText(this@InstalledAppsActivity, "提取失败：${err.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun sanitizeName(s: String): String = s.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    private fun formatSizeMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.2fM", mb)
    }
}
