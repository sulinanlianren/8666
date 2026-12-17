package com.shadiao.manager

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.shadiao.manager.browser.RootShellHelper
import com.shadiao.manager.tools.ActivityRecordParser
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 悬浮 Activity 记录器 (#8)：
 * 实时捕获前台包名与 Activity 类名，支持拖拽、暂停/继续、一键复制与历史记录展开。
 */
class FloatingActivityService : Service() {

    companion object {
        const val ACTION_STOP = "com.shadiao.manager.ACTION_STOP_FLOATING_RECORDER"
        private const val CHANNEL_ID = "floating_activity_recorder"
        private const val NOTIF_ID = 4208

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            if (!Settings.canDrawOverlays(context)) {
                Toast.makeText(context, "请先授予“显示在其他应用上层”悬浮窗权限", Toast.LENGTH_LONG).show()
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:${context.packageName}")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(intent)
                return
            }
            val intent = Intent(context, FloatingActivityService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingActivityService::class.java))
        }
    }

    private lateinit var windowManager: WindowManager
    private var rootView: LinearLayout? = null
    private lateinit var tvPkg: TextView
    private lateinit var tvAct: TextView
    private lateinit var tvPause: TextView
    private lateinit var historyWrap: ScrollView
    private lateinit var tvHistory: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val history = ArrayDeque<String>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var paused = false
    private var lastComponent = ""
    private var showHistory = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            if (!paused) {
                worker.execute {
                    val info = queryTopActivity()
                    mainHandler.post {
                        if (!isRunning) return@post
                        if (info != null) {
                            tvPkg.text = info.packageName
                            tvAct.text = info.activityName
                            tvAct.setTextColor(Color.WHITE)
                            tvAct.setOnClickListener(null)
                            if (info.fullComponent != lastComponent) {
                                lastComponent = info.fullComponent
                                val entry = "[${timeFmt.format(Date(info.timestampMs))}] ${info.fullComponent}"
                                history.addFirst(entry)
                                while (history.size > 20) history.removeLast()
                                tvHistory.text = history.joinToString("\n")
                            }
                        } else {
                            tvPkg.text = "免 Root 模式 · 未开启无障碍"
                            tvAct.text = "点此开启「SD管理器」无障碍监听 →"
                            tvAct.setTextColor(Color.parseColor("#58A6FF"))
                            tvAct.setOnClickListener {
                                Toast.makeText(
                                    this@FloatingActivityService,
                                    "请在列表中找到「SD管理器」无障碍服务并开启",
                                    Toast.LENGTH_LONG
                                ).show()
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }
                        }
                    }
                }
            }
            mainHandler.postDelayed(this, 900L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationAndForeground()
        buildFloatingWindow()
        mainHandler.post(pollRunnable)
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        rootView?.let {
            runCatching { windowManager.removeView(it) }
        }
        rootView = null
        super.onDestroy()
    }

    private fun createNotificationAndForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "悬浮 Activity 记录器",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notif = builder
            .setContentTitle("SD管理器 · Activity 记录器运行中")
            .setContentText("正在实时记录前台包名与 Activity")
            .setSmallIcon(R.mipmap.ic_launcher)
            .build()
        startForeground(NOTIF_ID, notif)
    }

    private fun buildFloatingWindow() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val d = resources.displayMetrics.density

        val lpType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            (310 * d).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            lpType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (20 * d).toInt()
            y = (120 * d).toInt()
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6161B22"))
                cornerRadius = 10 * d
                setStroke((1 * d).toInt(), Color.parseColor("#388BFD"))
            }
        }

        // Draggable header bar
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvTitle = TextView(this).apply {
            text = "Activity 记录器"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#58A6FF"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        fun actionBtn(label: String, colorHex: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 11.5f
            setTextColor(Color.parseColor(colorHex))
            setPadding((7 * d).toInt(), (3 * d).toInt(), (7 * d).toInt(), (3 * d).toInt())
            setOnClickListener { onClick() }
        }

        tvPause = actionBtn("暂停", "#E3B341") {
            paused = !paused
            tvPause.text = if (paused) "继续" else "暂停"
        }
        val btnCopy = actionBtn("复制", "#3FB950") {
            val txt = "${tvPkg.text}\n${tvAct.text}"
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("activity", txt))
            Toast.makeText(this, "已复制: ${tvAct.text}", Toast.LENGTH_SHORT).show()
        }
        val btnHist = actionBtn("历史", "#A5D6FF") {
            showHistory = !showHistory
            historyWrap.visibility = if (showHistory) View.VISIBLE else View.GONE
        }
        val btnClose = actionBtn("✕", "#FF7B72") {
            stopSelf()
        }

        header.addView(tvTitle)
        header.addView(tvPause)
        header.addView(btnCopy)
        header.addView(btnHist)
        header.addView(btnClose)
        card.addView(header)

        // Dragging on header
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    runCatching { windowManager.updateViewLayout(card, params) }
                    true
                }
                else -> false
            }
        }

        tvPkg = TextView(this).apply {
            text = "正在监听..."
            textSize = 11.5f
            setTextColor(Color.parseColor("#8B949E"))
            typeface = Typeface.MONOSPACE
            setPadding(0, (4 * d).toInt(), 0, 0)
        }
        tvAct = TextView(this).apply {
            text = "等待切换界面"
            textSize = 12.5f
            setTextColor(Color.WHITE)
            typeface = Typeface.MONOSPACE
            setPadding(0, (2 * d).toInt(), 0, (2 * d).toInt())
        }
        card.addView(tvPkg)
        card.addView(tvAct)

        tvHistory = TextView(this).apply {
            text = "暂无历史"
            textSize = 10.5f
            setTextColor(Color.parseColor("#C9D1D9"))
            typeface = Typeface.MONOSPACE
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("activity_history", tvHistory.text))
                Toast.makeText(this@FloatingActivityService, "已复制历史记录", Toast.LENGTH_SHORT).show()
            }
        }
        historyWrap = ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (130 * d).toInt()
            )
            setPadding(0, (4 * d).toInt(), 0, 0)
            addView(tvHistory)
        }
        card.addView(historyWrap)

        rootView = card
        windowManager.addView(card, params)
    }

    private fun queryTopActivityFromUsageStats(): ActivityRecordParser.TopActivityInfo? {
        return runCatching {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? android.app.usage.UsageStatsManager ?: return null
            val end = System.currentTimeMillis()
            val begin = end - 30_000L
            val events = usm.queryEvents(begin, end) ?: return null
            val ev = android.app.usage.UsageEvents.Event()
            var lastPkg = ""
            var lastCls = ""
            var lastTs = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                val isResume = ev.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED ||
                    ev.eventType == android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND
                if (isResume && !ev.packageName.isNullOrBlank()) {
                    lastPkg = ev.packageName
                    lastCls = ev.className ?: ""
                    lastTs = ev.timeStamp
                }
            }
            if (lastPkg.isNotEmpty()) {
                ActivityRecordParser.TopActivityInfo(
                    packageName = lastPkg,
                    activityName = lastCls.ifBlank { "(主界面)" },
                    timestampMs = if (lastTs > 0L) lastTs else end
                )
            } else null
        }.getOrNull()
    }

    private fun queryTopActivity(): ActivityRecordParser.TopActivityInfo? {
        if (ActivityAccessibilityService.isConnected) {
            ActivityAccessibilityService.latestInfo?.let { return it }
        }
        queryTopActivityFromUsageStats()?.let { return it }
        val lines = RootShellHelper.runCommandLines(
            "dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity|ResumedActivity' | head -n 5",
            timeoutSec = 3
        )
        if (!lines.isNullOrEmpty()) {
            ActivityRecordParser.parseTopActivity(lines.joinToString("\n"))?.let { return it }
        }
        val winLines = RootShellHelper.runCommandLines(
            "dumpsys window windows | grep -E 'mCurrentFocus|mFocusedApp' | head -n 5",
            timeoutSec = 3
        )
        if (!winLines.isNullOrEmpty()) {
            ActivityRecordParser.parseTopActivity(winLines.joinToString("\n"))?.let { return it }
        }
        // Non-root/non-shizuku fallback attempt
        val localOut = runCatching {
            val p = ProcessBuilder("sh", "-c", "dumpsys activity activities | head -n 40")
                .redirectErrorStream(true)
                .start()
            p.inputStream.bufferedReader().use { it.readText() }
        }.getOrNull().orEmpty()
        return ActivityRecordParser.parseTopActivity(localOut)
    }
}
