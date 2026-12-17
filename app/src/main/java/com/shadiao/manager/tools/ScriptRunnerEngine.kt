package com.shadiao.manager.tools

import java.io.File

/**
 * Script / plugin runner engine (#10):
 * Manages built-in & user shell scripts, parses metadata headers (# @name:, # @desc:, # @arg:),
 * and executes scripts with live line streaming.
 */
object ScriptRunnerEngine {

    data class ScriptMeta(
        val file: File,
        val name: String,
        val description: String,
        val argHint: String,
        val isBuiltIn: Boolean
    )

    data class ExecutionResult(
        val exitCode: Int,
        val output: String,
        val durationMs: Long
    )

    fun ensureDefaultScripts(scriptsDir: File) {
        scriptsDir.mkdirs()
        val defaults = listOf(
            "01_sys_info.sh" to """
                #!/system/bin/sh
                # @name: 设备与系统信息
                # @desc: 查看 Android 版本、CPU 架构、内存与存储概况
                echo "=== 设备信息 ==="
                echo "型号: $(getprop ro.product.model)"
                echo "Android: $(getprop ro.build.version.release) (API $(getprop ro.build.version.sdk))"
                echo "架构: $(getprop ro.product.cpu.abi)"
                echo "当前目录: ${'$'}TARGET_DIR"
                df -h "${'$'}TARGET_DIR" 2>/dev/null || df "${'$'}TARGET_DIR"
            """.trimIndent(),
            "02_find_large_files.sh" to """
                #!/system/bin/sh
                # @name: 查找当前目录大文件
                # @desc: 列出当前目录及子目录下体积最大的前 20 个文件
                # @arg: 可选最小大小(如 +10M)，留空默认列出全部排序
                cd "${'$'}TARGET_DIR" || exit 1
                echo "正在扫描: ${'$'}TARGET_DIR"
                ls -lhS 2>/dev/null | head -n 25
            """.trimIndent(),
            "03_list_packages.sh" to """
                #!/system/bin/sh
                # @name: 筛选已安装软件包名
                # @desc: 按关键词过滤已安装第三方应用包名
                # @arg: 包名关键词（留空列出全部第三方应用）
                if [ -n "${'$'}ARG1" ]; then
                  pm list packages -3 2>/dev/null | grep -i "${'$'}ARG1"
                else
                  pm list packages -3 2>/dev/null | head -n 50
                fi
            """.trimIndent(),
            "04_network_ping.sh" to """
                #!/system/bin/sh
                # @name: 网络连通性测试
                # @desc: 测试目标域名或 IP 的 Ping 延迟
                # @arg: 目标域名或 IP（默认 223.5.5.5）
                HOST="${'$'}{ARG1:-223.5.5.5}"
                echo "Ping ${'$'}HOST ..."
                ping -c 4 "${'$'}HOST"
            """.trimIndent()
        )
        for ((filename, content) in defaults) {
            val f = File(scriptsDir, filename)
            if (!f.exists()) {
                f.writeText(content + "\n", Charsets.UTF_8)
            }
        }
    }

    fun listScripts(scriptsDir: File): List<ScriptMeta> {
        if (!scriptsDir.isDirectory) return emptyList()
        return scriptsDir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".sh", true) || it.name.endsWith(".bsh", true) || it.name.endsWith(".txt", true)) }
            ?.sortedBy { it.name.lowercase() }
            ?.map { parseScriptMeta(it) }
            ?: emptyList()
    }

    fun parseScriptMeta(file: File): ScriptMeta {
        var name = file.nameWithoutExtension
        var desc = "自定义脚本 (${file.name})"
        var argHint = ""
        val lines = runCatching { file.readLines(Charsets.UTF_8).take(15) }.getOrDefault(emptyList())
        for (raw in lines) {
            val line = raw.trim()
            when {
                line.startsWith("# @name:") -> name = line.removePrefix("# @name:").trim().ifEmpty { name }
                line.startsWith("# @desc:") -> desc = line.removePrefix("# @desc:").trim().ifEmpty { desc }
                line.startsWith("# @arg:") -> argHint = line.removePrefix("# @arg:").trim()
            }
        }
        val builtIn = file.name.matches(Regex("^0[1-9]_.*\\.sh$"))
        return ScriptMeta(file = file, name = name, description = desc, argHint = argHint, isBuiltIn = builtIn)
    }

    fun runScript(
        scriptFile: File,
        workingDir: File,
        arg1: String = "",
        useRoot: Boolean = false,
        onLine: (String) -> Unit = {}
    ): ExecutionResult {
        require(scriptFile.isFile) { "脚本文件不存在: ${scriptFile.absolutePath}" }
        val start = System.currentTimeMillis()
        val sb = StringBuilder()

        val cmd = if (useRoot) {
            listOf("su", "-c", "sh \"${scriptFile.absolutePath}\"")
        } else {
            listOf("/system/bin/sh", scriptFile.absolutePath)
        }
        val pb = ProcessBuilder(cmd).apply {
            directory(if (workingDir.isDirectory) workingDir else scriptFile.parentFile)
            redirectErrorStream(true)
            val env = environment()
            env["TARGET_DIR"] = workingDir.absolutePath
            env["SCRIPT_FILE"] = scriptFile.absolutePath
            env["ARG1"] = arg1
        }

        val proc = pb.start()
        proc.inputStream.bufferedReader().use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val l = line!!
                sb.appendLine(l)
                onLine(l)
            }
        }
        val code = proc.waitFor()
        return ExecutionResult(
            exitCode = code,
            output = sb.toString(),
            durationMs = System.currentTimeMillis() - start
        )
    }
}
