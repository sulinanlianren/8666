package com.shadiao.manager.repacker

import com.shadiao.manager.browser.RootShellHelper
import java.io.File

object BatchPackageInstaller {

    data class SingleResult(
        val target: String,
        val success: Boolean,
        val output: String
    )

    data class BatchResult(
        val total: Int,
        val succeeded: Int,
        val failed: Int,
        val details: List<SingleResult>
    )

    fun shellQuote(arg: String): String {
        return "'" + arg.replace("'", "'\"'\"'") + "'"
    }

    fun buildSilentInstallCommand(apkPath: String): String {
        return "pm install -r -d ${shellQuote(apkPath)} 2>&1"
    }

    fun buildSilentUninstallCommand(packageName: String, keepData: Boolean = false): String {
        val flag = if (keepData) "-k " else ""
        return "pm uninstall $flag${shellQuote(packageName)} 2>&1"
    }

    fun isPmSuccess(lines: List<String>?): Boolean {
        if (lines == null) return false
        return lines.any { it.contains("Success", ignoreCase = true) }
    }

    fun isPrivateAppPath(path: String): Boolean {
        return path.startsWith("/data/user/") || path.startsWith("/data/data/")
    }

    fun installApkSilent(apkFile: File): SingleResult {
        if (!apkFile.isFile) {
            return SingleResult(apkFile.name, false, "APK 文件不存在: ${apkFile.absolutePath}")
        }
        val size = apkFile.length()
        if (size <= 0L) {
            return SingleResult(apkFile.name, false, "APK 文件为空: ${apkFile.name}")
        }
        val hasSu = RootShellHelper.hasSuAccess()
        val hasShizuku = RootShellHelper.hasShizukuAccess()
        if (!hasSu && !hasShizuku) {
            return SingleResult(apkFile.name, false, "未获取到 Root / Shizuku 权限或执行超时")
        }

        // 1) Root 模式直接安装（su 可读取任意路径）
        if (hasSu) {
            val cmd = buildSilentInstallCommand(apkFile.absolutePath)
            val lines = RootShellHelper.runCommandLines(cmd, timeoutSec = 90)
            if (isPmSuccess(lines)) {
                return SingleResult(apkFile.name, true, lines!!.joinToString("\n"))
            }
            // Root 若因路径问题失败，继续走流式安装兜底
        }

        // 2) Shizuku / MT 管理器同款：直接流式喂给 pm install -r -d -S <size>
        val streamCmd = "pm install -r -d -S $size 2>&1"
        val streamRes = RootShellHelper.runCommandWithInputStreamResult(streamCmd, apkFile, timeoutSec = 120)
        val streamLines = streamRes?.second
        if (streamRes != null && (streamRes.first == 0 || isPmSuccess(streamLines))) {
            val out = streamLines?.joinToString("\n")?.ifBlank { "Success" } ?: "Success"
            return SingleResult(apkFile.name, true, out)
        }
        com.shadiao.manager.settings.AppRuntimeLogger.w(
            "Install",
            "流式安装未成功(code=${streamRes?.first}): ${streamLines?.joinToString(" | ")}"
        )

        // 3) 兜底：流式写入 /data/local/tmp（Shizuku uid 2000 恒有完整权限）再安装并清理
        val tmpRemote = "/data/local/tmp/sd_inst_${System.currentTimeMillis()}.apk"
        val tmpCmd = "cat > $tmpRemote && pm install -r -d $tmpRemote 2>&1; RC=\$?; rm -f $tmpRemote; exit \$RC"
        val tmpRes = RootShellHelper.runCommandWithInputStreamResult(tmpCmd, apkFile, timeoutSec = 120)
        val tmpLines = tmpRes?.second
        if (tmpRes != null && (tmpRes.first == 0 || isPmSuccess(tmpLines))) {
            val out = tmpLines?.joinToString("\n")?.ifBlank { "Success" } ?: "Success"
            return SingleResult(apkFile.name, true, out)
        }
        com.shadiao.manager.settings.AppRuntimeLogger.w(
            "Install",
            "tmp安装未成功(code=${tmpRes?.first}): ${tmpLines?.joinToString(" | ")}"
        )

        val errLines = tmpLines?.takeIf { it.isNotEmpty() }
            ?: streamLines?.takeIf { it.isNotEmpty() }
            ?: return SingleResult(apkFile.name, false, "未获取到 Root / Shizuku 权限或执行超时")
        val msg = errLines.joinToString("\n").ifBlank { "未知错误" }
        return SingleResult(apkFile.name, false, msg)
    }

    fun batchInstallApks(apkFiles: List<File>): BatchResult {
        val results = apkFiles.map { installApkSilent(it) }
        val okCount = results.count { it.success }
        return BatchResult(
            total = results.size,
            succeeded = okCount,
            failed = results.size - okCount,
            details = results
        )
    }

    fun uninstallPackageSilent(packageName: String, keepData: Boolean = false): SingleResult {
        if (packageName.isBlank()) {
            return SingleResult(packageName, false, "包名为空")
        }
        val cmd = buildSilentUninstallCommand(packageName, keepData)
        val lines = RootShellHelper.runCommandLines(cmd, timeoutSec = 25)
            ?: return SingleResult(packageName, false, "未获取到 Root / Shizuku 权限或执行超时")
        val ok = isPmSuccess(lines)
        val msg = lines.joinToString("\n").ifBlank { if (ok) "Success" else "未知错误" }
        return SingleResult(packageName, ok, msg)
    }

    fun batchUninstallPackages(packages: List<String>, keepData: Boolean = false): BatchResult {
        val results = packages.map { uninstallPackageSilent(it, keepData) }
        val okCount = results.count { it.success }
        return BatchResult(
            total = results.size,
            succeeded = okCount,
            failed = results.size - okCount,
            details = results
        )
    }
}
