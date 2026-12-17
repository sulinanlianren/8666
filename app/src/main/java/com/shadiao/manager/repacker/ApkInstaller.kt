package com.shadiao.manager.repacker

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.shadiao.manager.ApkInstallerActivity
import java.io.File

object ApkInstaller {

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openUnknownSourcesSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    /**
     * 点击安装包直接弹出系统安装弹窗（与 MT管理器 一致，不再多余跳转到独立页面重复点击）
     */
    fun installApk(context: Context, apkFile: File) {
        installWithSystem(context, apkFile)
    }

    /**
     * 需要查看详细包信息或使用内置安装器时可显式调用
     */
    fun openBuiltinInstaller(context: Context, apkFile: File) {
        val intent = Intent(context, ApkInstallerActivity::class.java).apply {
            putExtra(ApkInstallerActivity.EXTRA_APK_PATH, apkFile.absolutePath)
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(intent)
    }

    fun installWithSystem(context: Context, apkFile: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        }.onFailure { err ->
            android.widget.Toast.makeText(
                context,
                "调起系统安装器失败：${err.message}",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }
}
