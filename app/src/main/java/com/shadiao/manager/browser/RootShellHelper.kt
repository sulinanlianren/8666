package com.shadiao.manager.browser

import android.content.pm.PackageManager
import com.shadiao.manager.settings.AppRuntimeLogger
import com.shadiao.manager.settings.SortBy
import com.shadiao.manager.tools.SdNativeEngine
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Elevated shell filesystem helper supporting both Root (`su`) and Shizuku (ADB shell)
 * for browsing `/`, `/data`, `/system`, `/Android/data`, etc.
 */
object RootShellHelper {

    @Volatile
    var rootEnabled: Boolean = true

    @Volatile
    private var cachedSuAvailable: Boolean? = null

    fun isSuGrantedCached(): Boolean = rootEnabled && cachedSuAvailable == true

    fun hasSuAccess(forceRefresh: Boolean = false): Boolean {
        if (!rootEnabled) return false
        if (!forceRefresh) {
            cachedSuAvailable?.let { return it }
        }
        val available = runCatching {
            val process = ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                false
            } else {
                val out = process.inputStream.bufferedReader().use { it.readText() }
                process.exitValue() == 0 && out.contains("uid=0")
            }
        }.getOrDefault(false)
        cachedSuAvailable = available
        AppRuntimeLogger.i("RootShell", "hasSuAccess(force=$forceRefresh) = $available")
        return available
    }

    fun isShizukuRunning(): Boolean {
        return runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    }

    fun hasShizukuAccess(): Boolean {
        return runCatching {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun hasRootAccess(forceRefresh: Boolean = false): Boolean {
        return hasSuAccess(forceRefresh) || hasShizukuAccess()
    }

    private fun startShellProcess(command: String, redirectError: Boolean = false): Process? {
        if (hasSuAccess()) {
            return runCatching {
                ProcessBuilder("su", "-c", command)
                    .redirectErrorStream(redirectError)
                    .start()
            }.onFailure {
                AppRuntimeLogger.e("RootShell", "su 启动失败: $command", it)
            }.getOrNull()
        }
        if (hasShizukuAccess()) {
            return runCatching {
                val method = Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java
                )
                method.isAccessible = true
                method.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            }.onFailure {
                AppRuntimeLogger.e("RootShell", "Shizuku newProcess 失败: $command", it)
            }.getOrNull()
        }
        return null
    }

    fun runCommandWithInputStreamResult(
        command: String,
        inputFile: File,
        timeoutSec: Long = 120
    ): Pair<Int, List<String>>? {
        val process = startShellProcess(command, redirectError = true) ?: return null
        return runCatching {
            val out = mutableListOf<String>()
            val readerThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            out.add(line)
                            line = reader.readLine()
                        }
                    }
                }
            }
            readerThread.start()
            val pos = process.outputStream
            try {
                val buf = ByteArray(64 * 1024)
                inputFile.inputStream().use { fis ->
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        pos.write(buf, 0, n)
                    }
                    pos.flush()
                }
            } catch (writeErr: Throwable) {
                AppRuntimeLogger.w("RootShell", "流式写入中断: ${writeErr.message}")
            } finally {
                runCatching { pos.close() }
            }
            val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(1000)
                return null
            }
            readerThread.join(2000)
            val code = runCatching { process.exitValue() }.getOrDefault(-1)
            code to out
        }.onFailure {
            runCatching { process.destroyForcibly() }
            AppRuntimeLogger.e("RootShell", "流式执行失败: $command", it)
        }.getOrNull()
    }

    fun runCommandWithInputStream(command: String, inputFile: File, timeoutSec: Long = 90): List<String>? {
        return runCommandWithInputStreamResult(command, inputFile, timeoutSec)?.second
    }

    fun runCommandLines(command: String, timeoutSec: Long = 6): List<String>? {
        return runShellLines(command, timeoutSec)
    }

    fun listDirectory(
        dirPath: String,
        showHidden: Boolean = true,
        sortBy: SortBy = SortBy.NAME,
        ascending: Boolean = true,
        filterQuery: String = ""
    ): PaneListing? {
        if (!hasRootAccess()) return null
        val normalized = if (dirPath == "/") "/" else dirPath.trimEnd('/')
        val escaped = shellQuote(normalized)
        val targetArg = if (normalized == "/") "/" else "$escaped/"
        val cmd = "ls -la $targetArg 2>/dev/null"
        val lines = runShellLines(cmd) ?: return null

        val q = filterQuery.trim().lowercase(Locale.getDefault())
        val dirs = mutableListOf<PaneItem>()
        val files = mutableListOf<PaneItem>()

        for (rawLine in lines) {
            val parsed = parseLsLine(normalized, rawLine) ?: continue
            if (parsed.name == "." || parsed.name == "..") continue
            if (!showHidden && parsed.name.startsWith(".")) continue
            if (q.isNotEmpty() && !parsed.name.lowercase(Locale.getDefault()).contains(q)) continue
            if (parsed.isDirectory) {
                dirs.add(parsed)
            } else {
                files.add(parsed)
            }
        }

        val comparator = buildItemComparator(sortBy, ascending)
        dirs.sortWith(comparator)
        files.sortWith(comparator)

        val items = mutableListOf<PaneItem>()
        if (normalized != "/") {
            val parent = File(normalized).parentFile?.absolutePath ?: "/"
            items.add(
                PaneItem(
                    name = "..",
                    path = parent,
                    isDirectory = true,
                    isParentLink = true
                )
            )
        }
        items.addAll(dirs)
        items.addAll(files)
        AppRuntimeLogger.i("RootShell", "listDirectory($normalized) -> dirs=${dirs.size}, files=${files.size} (su=${cachedSuAvailable == true}, shizuku=${hasShizukuAccess()})")
        return PaneListing(items = items, folderCount = dirs.size, fileCount = files.size)
    }

    fun isDirectory(path: String): Boolean {
        if (!hasRootAccess()) return false
        val out = runShellLines("test -d ${shellQuote(path)} && echo DIR") ?: return false
        return out.any { it.trim() == "DIR" }
    }

    fun readTextFile(path: String, maxBytes: Int = 512 * 1024): String? {
        if (!hasRootAccess()) return null
        return runCatching {
            val process = startShellProcess("head -c $maxBytes ${shellQuote(path)}", redirectError = false)
                ?: return@runCatching null
            val text = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return@runCatching null
            }
            if (process.exitValue() == 0) text else null
        }.getOrNull()
    }

    fun copyToLocalFile(remotePath: String, destFile: File): Boolean {
        if (!hasRootAccess()) return false
        return runCatching {
            destFile.parentFile?.mkdirs()
            val process = startShellProcess("cat ${shellQuote(remotePath)}", redirectError = false)
                ?: return@runCatching false
            process.inputStream.use { input ->
                destFile.outputStream().use { output -> input.copyTo(output) }
            }
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return@runCatching false
            }
            process.exitValue() == 0 && destFile.exists()
        }.getOrDefault(false)
    }

    private fun runShellLines(command: String, timeoutSec: Long = 6): List<String>? {
        return runCatching {
            val process = startShellProcess(command, redirectError = false) ?: return@runCatching null
            val lines = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                reader.readLines()
            }
            if (!process.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return@runCatching null
            }
            if (process.exitValue() == 0 || lines.isNotEmpty()) lines else null
        }.getOrNull()
    }

    private fun parseLsLine(parentPath: String, line: String): PaneItem? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("total ")) return null
        val typeChar = trimmed[0]
        if (typeChar !in charArrayOf('d', '-', 'l', 'c', 'b', 'p', 's')) return null

        val dateMatcher = Regex("""\b(\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}(?::\d{2})?)\s+(.+)$""").find(trimmed)
        val rawNamePart: String
        val timeMs: Long
        val sizeBytes: Long

        if (dateMatcher != null) {
            val dateStr = dateMatcher.groupValues[1]
            rawNamePart = dateMatcher.groupValues[2]
            timeMs = parseDateMs(dateStr)
            val prefixTokens = trimmed.substring(0, dateMatcher.range.first).trim().split(Regex("\\s+"))
            sizeBytes = prefixTokens.lastOrNull()?.toLongOrNull() ?: 0L
        } else {
            val tokens = trimmed.split(Regex("\\s+"), limit = 8)
            if (tokens.size < 8) return null
            sizeBytes = tokens[4].toLongOrNull() ?: 0L
            timeMs = 0L
            rawNamePart = tokens[7]
        }

        val cleanName = if (typeChar == 'l' && rawNamePart.contains(" -> ")) {
            rawNamePart.substringBefore(" -> ").trim()
        } else {
            rawNamePart.trim()
        }
        if (cleanName.isEmpty()) return null

        val fullPath = if (parentPath == "/") "/$cleanName" else "$parentPath/$cleanName"
        val isDir = typeChar == 'd' || (typeChar == 'l' && isDirectory(fullPath))
        return PaneItem(
            name = cleanName,
            path = fullPath,
            isDirectory = isDir,
            sizeBytes = if (isDir) 0L else sizeBytes,
            lastModifiedMs = timeMs,
            isApkFile = !isDir && cleanName.lowercase(Locale.getDefault()).endsWith(".apk")
        )
    }

    private fun parseDateMs(dateStr: String): Long {
        val pattern = if (dateStr.count { it == ':' } == 2) "yyyy-MM-dd HH:mm:ss" else "yyyy-MM-dd HH:mm"
        return runCatching {
            SimpleDateFormat(pattern, Locale.US).parse(dateStr)?.time ?: 0L
        }.getOrDefault(0L)
    }

    private fun buildItemComparator(sortBy: SortBy, ascending: Boolean): Comparator<PaneItem> {
        return Comparator { a, b ->
            val cmp = when (sortBy) {
                SortBy.NAME -> a.name.lowercase(Locale.getDefault())
                    .compareTo(b.name.lowercase(Locale.getDefault()))
                SortBy.TIME -> a.lastModifiedMs.compareTo(b.lastModifiedMs)
                SortBy.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
                SortBy.TYPE -> {
                    val extA = a.name.substringAfterLast('.', "").lowercase(Locale.getDefault())
                    val extB = b.name.substringAfterLast('.', "").lowercase(Locale.getDefault())
                    val c = extA.compareTo(extB)
                    if (c != 0) c else a.name.lowercase(Locale.getDefault())
                        .compareTo(b.name.lowercase(Locale.getDefault()))
                }
            }
            if (ascending) cmp else -cmp
        }
    }

    fun isDhizukuInstalled(context: android.content.Context): Boolean {
        val pkgs = listOf("com.rosan.dhizuku", "com.rosan.dhizuku.server")
        return pkgs.any { pkg ->
            runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(pkg, 0)
                true
            }.getOrDefault(false)
        }
    }

    fun hasDhizukuAccess(context: android.content.Context): Boolean {
        if (!isDhizukuInstalled(context)) return false
        return runCatching {
            val uri = android.net.Uri.parse("content://com.rosan.dhizuku.server.provider")
            val bundle = context.contentResolver.call(uri, "check", null, null)
            bundle?.getBoolean("granted", false) ?: false
        }.getOrDefault(false)
    }

    fun getElevationSummary(context: android.content.Context): String {
        val rootOk = hasSuAccess()
        val shizukuOk = hasShizukuAccess()
        val dhizukuInstalled = isDhizukuInstalled(context)
        val dhizukuOk = hasDhizukuAccess(context)
        return buildString {
            appendLine("• Root (su)：" + if (rootOk) "已授权" else "未授权 / 未启用")
            appendLine("• Shizuku：" + if (shizukuOk) "已授权" else "未授权 / 未运行")
            appendLine(
                "• Dhizuku (DeviceOwner)：" + when {
                    dhizukuOk -> "已安装且已授权"
                    dhizukuInstalled -> "已安装（待在 Dhizuku 内授权本应用）"
                    else -> "未安装"
                }
            )
        }.trim()
    }


    fun getKeyMounts(): List<SdNativeEngine.NativeMountInfo> {
        SdNativeEngine.readMounts()?.takeIf { it.isNotEmpty() }?.let { return it }
        val lines = runShellLines("cat /proc/mounts 2>/dev/null || mount") ?: return emptyList()
        val keys = setOf("/", "/system", "/system_root", "/vendor", "/product", "/system_ext", "/odm", "/data", "/storage/emulated")
        return lines.mapNotNull { line ->
            val toks = line.trim().split(Regex("\\s+"))
            if (toks.size >= 4 && toks[1] in keys) {
                val opts = toks[3].split(',')
                SdNativeEngine.NativeMountInfo(
                    mountPoint = toks[1],
                    fsType = toks[2],
                    isReadWrite = "rw" in opts,
                    device = toks[0]
                )
            } else null
        }
    }

    fun getFilePermInfo(path: String): SdNativeEngine.NativePermInfo? {
        SdNativeEngine.statPermissions(path)?.let { return it }
        if (!hasRootAccess()) return null
        val q = shellQuote(path)
        val statLine = runShellLines("stat -c '%a %u %g' $q 2>/dev/null")?.firstOrNull()?.trim() ?: return null
        val parts = statLine.split(Regex("\\s+"))
        if (parts.size < 3) return null
        val mode = parts[0].padStart(4, '0')
        val uid = parts[1].toIntOrNull() ?: 0
        val gid = parts[2].toIntOrNull() ?: 0
        val seLine = runShellLines("ls -Zd $q 2>/dev/null")?.firstOrNull()?.trim().orEmpty()
        val seCtx = seLine.split(Regex("\\s+")).firstOrNull { it.contains(":") } ?: ""
        return SdNativeEngine.NativePermInfo(mode, uid, gid, seCtx)
    }

    fun getSelinuxMode(): String {
        val out = runShellLines("getenforce 2>/dev/null")?.firstOrNull()?.trim()
        if (!out.isNullOrBlank()) return out
        return runCatching {
            val p = ProcessBuilder("getenforce").start()
            p.inputStream.bufferedReader().readText().trim().ifBlank { "未知" }
        }.getOrDefault("未知")
    }

    fun setSelinuxMode(permissive: Boolean): Pair<Boolean, String> {
        if (!hasSuAccess()) return false to "需要 Root (su) 权限才能切换 SELinux"
        val target = if (permissive) "0" else "1"
        val label = if (permissive) "宽容 (Permissive)" else "强制 (Enforcing)"
        val out = runShellLines("setenforce $target 2>&1 && getenforce") ?: return false to "切换 SELinux 失败"
        val cur = out.lastOrNull()?.trim().orEmpty()
        return true to "SELinux 已设为 $label（当前：$cur）"
    }

    fun remountPartition(mountPoint: String, writable: Boolean): Pair<Boolean, String> {
        if (!hasSuAccess()) return false to "需要 Root (su) 权限才能重新挂载系统分区"
        val mode = if (writable) "rw" else "ro"
        val qMp = shellQuote(mountPoint)
        val cmd = "mount -o $mode,remount $qMp 2>&1 || ( [ '$mountPoint' = '/system' ] && mount -o $mode,remount / 2>&1 )"
        val out = runShellLines(cmd, timeoutSec = 8)
        val msg = out?.joinToString(" ")?.trim().orEmpty()
        val mounts = getKeyMounts()
        val target = mounts.firstOrNull { it.mountPoint == mountPoint }
            ?: if (mountPoint == "/system") mounts.firstOrNull { it.mountPoint == "/" } else null
        return if (target != null && target.isReadWrite == writable) {
            true to "$mountPoint 已挂载为${if (writable) "可读写 (RW)" else "只读 (RO)"}"
        } else if (msg.isBlank()) {
            true to "已执行重新挂载 $mountPoint -> $mode"
        } else {
            false to "挂载失败（现代 SAR/EROFS 分区可能受只读锁保护）：$msg"
        }
    }

    fun applyFilePermissions(
        path: String,
        modeOctal: String,
        ownerGroup: String?,
        selinuxCtx: String?,
        recursive: Boolean
    ): Pair<Boolean, String> {
        val cleanMode = modeOctal.trim().filter { it in '0'..'7' }.takeLast(4).padStart(4, '0')
        val modeInt = cleanMode.toIntOrNull(8) ?: return false to "权限码格式无效: $modeOctal"
        if (!recursive && ownerGroup.isNullOrBlank() && selinuxCtx.isNullOrBlank()) {
            if (SdNativeEngine.chmodNative(path, modeInt)) {
                return true to "SDNative 已修改权限为 $cleanMode"
            }
        }
        if (!hasRootAccess()) return false to "无权修改该路径（需要 Root 或 Shizuku 权限）"
        val recFlag = if (recursive) "-R " else ""
        val qPath = shellQuote(path)
        val cmds = mutableListOf("chmod $recFlag$cleanMode $qPath")
        if (!ownerGroup.isNullOrBlank()) {
            val cleanOwner = ownerGroup.trim().replace(Regex("[^0-9a-zA-Z_.:-]"), "")
            if (cleanOwner.isNotEmpty()) cmds.add("chown $recFlag$cleanOwner $qPath")
        }
        if (!selinuxCtx.isNullOrBlank()) {
            val cleanSe = selinuxCtx.trim().replace(Regex("[^0-9a-zA-Z_.:-]"), "")
            if (cleanSe.isNotEmpty()) cmds.add("chcon $recFlag$cleanSe $qPath")
        }
        val fullCmd = cmds.joinToString(" && ") + " 2>&1"
        val res = runShellLines(fullCmd, timeoutSec = 15)
        return if (res != null) {
            val detail = res.joinToString(" ").trim()
            if (detail.isEmpty()) true to "权限修改成功 ($cleanMode)"
            else true to "已执行 ($cleanMode)：$detail"
        } else {
            false to "执行权限修改失败，请确认分区非只读且拥有 Root 权限"
        }
    }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
