package com.shadiao.manager

import android.app.Application
import com.shadiao.manager.settings.AppSettings
import com.shadiao.manager.settings.CrashLogManager
import com.shadiao.manager.settings.ThemeHelper

class ShadiaoApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Android ART does not set sun.arch.data.model, which crashes apktool's OSDetection.<clinit>
        if (System.getProperty("sun.arch.data.model").isNullOrBlank()) {
            System.setProperty("sun.arch.data.model", "64")
        }
        if (System.getProperty("os.name").isNullOrBlank()) {
            System.setProperty("os.name", "Linux")
        }
        com.shadiao.manager.settings.AppRuntimeLogger.init(this)
        com.shadiao.manager.tools.BackgroundTaskCenter.initStorage(filesDir)
        CrashLogManager.install(this)
        ThemeHelper.applyNightMode(AppSettings(this).themeMode)
    }
}
