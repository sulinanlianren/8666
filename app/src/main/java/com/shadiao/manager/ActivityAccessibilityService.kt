package com.shadiao.manager

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.shadiao.manager.tools.ActivityRecordParser

/**
 * 免 Root / 免 Shizuku 的前台 Activity 监听无障碍服务
 */
class ActivityAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set

        @Volatile
        var latestInfo: ActivityRecordParser.TopActivityInfo? = null
            private set
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isConnected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        val cls = event.className?.toString()?.trim().orEmpty()
        if (pkg.isEmpty() || cls.isEmpty()) return
        // 过滤纯控件弹窗类（如 FrameLayout / LinearLayout / PopupWindow）
        if (cls.startsWith("android.widget.") || cls.startsWith("android.view.") || cls.startsWith("android.inputmethodservice.")) {
            return
        }
        val normalizedCls = if (cls.startsWith(".")) "$pkg$cls" else cls
        latestInfo = ActivityRecordParser.TopActivityInfo(
            packageName = pkg,
            activityName = normalizedCls,
            timestampMs = System.currentTimeMillis()
        )
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        isConnected = false
        super.onDestroy()
    }
}
