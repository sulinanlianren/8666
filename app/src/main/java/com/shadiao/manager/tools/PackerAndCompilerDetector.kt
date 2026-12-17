package com.shadiao.manager.tools

import java.io.File
import java.util.zip.ZipFile
import kotlin.math.log2

/**
 * 查壳、编译器与能力特征识别器：
 * - 支持 APK/ZIP 全目录扫描（解决大包只读前几 MB 漏掉 lib 目录 so 和 assets 目录 的问题）
 * - 内置 25+ 市面常见安卓加固壳与跨平台运行时特征库
 * - 报告末尾给出大白话「📌 一句话结论：已加壳 / 未加壳」
 */
object PackerAndCompilerDetector {

    data class DetectionResult(
        val fileSize: Long,
        val entropy: Double,
        val entropyVerdict: String,
        val packersAndCompilers: List<String>,
        val capabilities: List<String>,
        val hasPacker: Boolean = false,
        val plainConclusion: String = ""
    ) {
        fun formatReport(): String = buildString {
            appendLine("文件大小：$fileSize 字节")
            appendLine("文件压缩度：${"%.2f".format(entropy)} / 8.00 （$entropyVerdict）")
            appendLine()
            appendLine("壳 / 编译器 / 运行时特征 (${packersAndCompilers.size})：")
            if (packersAndCompilers.isEmpty()) {
                appendLine("  • 未命中已知加固壳或特殊框架特征")
            } else {
                packersAndCompilers.forEach { appendLine("  • $it") }
            }
            appendLine()
            appendLine("能力与行为特征 (${capabilities.size})：")
            if (capabilities.isEmpty()) {
                appendLine("  • 未检测到明显敏感能力特征")
            } else {
                capabilities.forEach { appendLine("  • $it") }
            }
            appendLine()
            val conclusion = plainConclusion.ifBlank {
                if (hasPacker) "📌 一句话结论：已加壳！" else "📌 一句话结论：未加壳！"
            }
            appendLine(conclusion)
        }.trimEnd()
    }

    private data class Sig(
        val label: String,
        val pattern: ByteArray,
        val isPacker: Boolean = false
    )

    private data class ZipEntryRule(
        val label: String,
        val keywords: List<String>,
        val isPacker: Boolean
    )

    // APK / ZIP 内部路径与文件名精准特征（全量扫描，不受文件大小限制）
    private val zipEntryRules = listOf(
        // 常见安卓加固壳
        ZipEntryRule("360 加固保 (libjiagu)", listOf("libjiagu.so", "libjiagu_a64.so", "libjiagu_x86.so", "libjiagu_ls.so", "libjiagu_art.so", "assets/libjiagu"), true),
        ZipEntryRule("腾讯乐固 / 御安全", listOf("libshella-", "libshellx-", "libshell-super", "libtup.so", "assets/mix.dex", "assets/mixz.dex", "assets/tencent_stub"), true),
        ZipEntryRule("梆梆加固 (SecShell / DexHelper)", listOf("libsecshell.so", "libsecexe.so", "libsecmain.so", "libdexhelper.so", "libdexhelper-x86.so", "assets/secdata"), true),
        ZipEntryRule("爱加密 (ijiami)", listOf("libexec.so", "libexecmain.so", "assets/ijiami.dat", "assets/ijiami.ajm", "assets/af.bin"), true),
        ZipEntryRule("百度加固", listOf("libbaiduprotect.so", "assets/baiduprotect"), true),
        ZipEntryRule("娜迦加固 (ChaosVMP)", listOf("libchaosvmp.so", "libddog.so", "libfdog.so"), true),
        ZipEntryRule("几维安全 (KiwiSec)", listOf("libkwscmm.so", "libkwslinker.so", "libkdp.so", "assets/kdpdata.so"), true),
        ZipEntryRule("网易易盾", listOf("libnesec.so"), true),
        ZipEntryRule("阿里聚安全 / 阿里云加固", listOf("libsgmain.so", "libsgsecuritybody.so", "libmobisec.so", "libdemolish.so"), true),
        ZipEntryRule("顶象加固", listOf("libx3g.so", "libdxbase.so"), true),
        ZipEntryRule("通付盾加固", listOf("libegis.so", "libnsaferonly.so"), true),
        ZipEntryRule("海云安全加固", listOf("libitsec.so"), true),
        ZipEntryRule("盛大 / 瑞星 / 金山加固", listOf("libshield.so", "librsprotect.so", "libksprotect.so"), true),
        ZipEntryRule("深思数盾 (Virbox Protector)", listOf("libvirbox32.so", "libvirbox64.so"), true),
        ZipEntryRule("DexProtector 加固", listOf("libdpboot.so"), true),
        ZipEntryRule("APKProtect / AppGuard", listOf("libapkprotect.so", "libappguard.so"), true),
        ZipEntryRule("Google Play Pairip 保护", listOf("libpairipcore.so"), true),
        // 常见跨平台运行时（非加固壳，但有助于识别技术栈）
        ZipEntryRule("Flutter 引擎 (libflutter.so)", listOf("libflutter.so"), false),
        ZipEntryRule("Unity IL2CPP 引擎 (libil2cpp.so)", listOf("libil2cpp.so"), false),
        ZipEntryRule("React Native / Hermes 引擎", listOf("libhermes.so", "assets/index.android.bundle"), false),
        ZipEntryRule("Cocos2d 游戏引擎", listOf("libcocos2d"), false),
        ZipEntryRule("Unreal 虚幻引擎", listOf("libue4.so", "libunreal.so"), false),
        ZipEntryRule("UniApp / DCloud 引擎", listOf("libweexcore.so"), false),
        ZipEntryRule("Xamarin / .NET MAUI", listOf("libmonodroid.so"), false)
    )

    // 二进制字节特征（用于 APK 内 Manifest/DEX 以及独立 .so/.exe/.bin 文件）
    private val packerSigs = listOf(
        Sig("UPX 加壳 (UPX!)", "UPX!".encodeToByteArray(), isPacker = true),
        Sig("UPX 节区 (UPX0)", "UPX0".encodeToByteArray(), isPacker = true),
        Sig("PyInstaller 打包程序", byteArrayOf(0x4D, 0x45, 0x49, 0x0C, 0x0B, 0x0A, 0x0B, 0x0E), isPacker = false),
        Sig("React Native Hermes 字节码", byteArrayOf(0xC6.toByte(), 0x1F, 0xBC.toByte(), 0x03), isPacker = false),
        Sig("Flutter AOT 引擎", "libflutter.so".encodeToByteArray(), isPacker = false),
        Sig("Unity IL2CPP 引擎", "libil2cpp.so".encodeToByteArray(), isPacker = false),
        Sig("360 加固保 (StubApp / libjiagu)", "com.stub.StubApp".encodeToByteArray(), isPacker = true),
        Sig("360 加固保 (libjiagu)", "libjiagu".encodeToByteArray(), isPacker = true),
        Sig("腾讯乐固 (TxAppEntry)", "TxAppEntry".encodeToByteArray(), isPacker = true),
        Sig("腾讯乐固 (libshella)", "libshella".encodeToByteArray(), isPacker = true),
        Sig("梆梆加固 (libDexHelper / SecShell)", "libDexHelper".encodeToByteArray(), isPacker = true),
        Sig("梆梆加固 (com.secneo.apkwrapper)", "com.secneo.apkwrapper".encodeToByteArray(), isPacker = true),
        Sig("爱加密 (libexec / SuperApplication)", "libexecmain.so".encodeToByteArray(), isPacker = true),
        Sig("爱加密 (SuperApplication)", "com.shell.SuperApplication".encodeToByteArray(), isPacker = true),
        Sig("网易易盾 (com.netease.nis)", "com.netease.nis.wrapper".encodeToByteArray(), isPacker = true),
        Sig("百度加固 (com.baidu.protect)", "com.baidu.protect".encodeToByteArray(), isPacker = true),
        Sig("阿里加固 (com.ali.mobisecenhance)", "com.ali.mobisecenhance".encodeToByteArray(), isPacker = true),
        Sig("Go 语言编译 (Go build ID)", "Go build ID:".encodeToByteArray(), isPacker = false),
        Sig("Rust 语言编译 (rustc)", "rustc/".encodeToByteArray(), isPacker = false),
        Sig(".NET CLR 运行时", "mscoree.dll".encodeToByteArray(), isPacker = false)
    )

    private val capabilitySigs = listOf(
        Sig("动态加载 DEX (DexClassLoader)", "DexClassLoader".encodeToByteArray()),
        Sig("加载原生库 (System.loadLibrary)", "loadLibrary".encodeToByteArray()),
        Sig("Java 反射调用 (getDeclaredMethod)", "getDeclaredMethod".encodeToByteArray()),
        Sig("执行系统命令 (Runtime.exec)", "getRuntime".encodeToByteArray()),
        Sig("网络请求 (HttpURLConnection / OkHttp)", "okhttp".encodeToByteArray()),
        Sig("HTTPS 证书校验相关 (X509TrustManager)", "X509TrustManager".encodeToByteArray()),
        Sig("AES 加密算法 S-Box 常量", byteArrayOf(0x63, 0x7C, 0x77, 0x7B, 0xF2.toByte(), 0x6B, 0x6F, 0xC5.toByte())),
        Sig("WebView JS 桥接 (addJavascriptInterface)", "addJavascriptInterface".encodeToByteArray())
    )

    fun analyze(file: File): DetectionResult {
        require(file.isFile) { "文件不存在" }
        val maxRead = minOf(file.length(), 4 * 1024 * 1024L).toInt()
        val headBytes = ByteArray(maxRead)
        file.inputStream().use { it.read(headBytes) }

        val isZipOrApk = headBytes.size >= 4 &&
            headBytes[0] == 0x50.toByte() && headBytes[1] == 0x4B.toByte() &&
            headBytes[2] == 0x03.toByte() && headBytes[3] == 0x04.toByte()

        if (!isZipOrApk) {
            return analyzeBytes(headBytes, file.length())
        }

        // APK / ZIP 全量扫描：遍历所有条目名称 + 检查 Manifest & classes.dex 头部
        val entropy = computeEntropy(headBytes)
        val verdict = "ZIP/APK 压缩格式（压缩包数值偏高是正常的，不代表加壳）"

        val foundLabels = LinkedHashSet<String>()
        val foundPackerLabels = LinkedHashSet<String>()
        val foundCaps = LinkedHashSet<String>()

        runCatching {
            ZipFile(file).use { zf ->
                val entries = zf.entries()
                var manifestBytes: ByteArray? = null
                var dexBytes: ByteArray? = null

                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val lowerName = entry.name.lowercase()
                    for (rule in zipEntryRules) {
                        if (rule.keywords.any { lowerName.contains(it) }) {
                            foundLabels.add(rule.label)
                            if (rule.isPacker) foundPackerLabels.add(rule.label)
                        }
                    }
                    if (lowerName == "androidmanifest.xml" && entry.size in 1..2_000_000) {
                        manifestBytes = zf.getInputStream(entry).use { it.readBytes() }
                    } else if (lowerName == "classes.dex" && dexBytes == null) {
                        dexBytes = zf.getInputStream(entry).use { inp ->
                            val buf = ByteArray(minOf(entry.size.coerceAtLeast(0), 2 * 1024 * 1024).toInt())
                            var off = 0
                            while (off < buf.size) {
                                val r = inp.read(buf, off, buf.size - off)
                                if (r <= 0) break
                                off += r
                            }
                            if (off == buf.size) buf else buf.copyOf(off)
                        }
                    }
                }

                listOfNotNull(manifestBytes, dexBytes).forEach { chunk ->
                    for (sig in packerSigs) {
                        if (containsBytes(chunk, sig.pattern)) {
                            foundLabels.add(sig.label)
                            if (sig.isPacker) foundPackerLabels.add(sig.label)
                        }
                    }
                    for (cap in capabilitySigs) {
                        if (containsBytes(chunk, cap.pattern)) {
                            foundCaps.add(cap.label)
                        }
                    }
                }
            }
        }.onFailure {
            // 若 ZIP 解析异常则降级走字节扫描
            return analyzeBytes(headBytes, file.length())
        }

        val hasPacker = foundPackerLabels.isNotEmpty()
        val conclusion = if (hasPacker) {
            "📌 一句话结论：已加壳！检测到【${foundPackerLabels.joinToString("、")}】，反编译可能看不到完整源码。"
        } else {
            "📌 一句话结论：未加壳！没有检测到常见加固壳，可以直接反编译查看源码。"
        }

        return DetectionResult(
            fileSize = file.length(),
            entropy = entropy,
            entropyVerdict = verdict,
            packersAndCompilers = foundLabels.toList(),
            capabilities = foundCaps.toList(),
            hasPacker = hasPacker,
            plainConclusion = conclusion
        )
    }

    fun analyzeBytes(bytes: ByteArray, totalSize: Long = bytes.size.toLong()): DetectionResult {
        val entropy = computeEntropy(bytes)
        val isZipOrApk = bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
        val verdict = when {
            isZipOrApk -> "ZIP/APK 压缩格式（压缩包数值偏高是正常的，不代表加壳）"
            entropy >= 7.3 -> "极高压缩度：疑似已加壳或强加密"
            entropy >= 6.2 -> "中高压缩度：包含压缩资源或部分混淆"
            else -> "正常范围：未经过高强度加壳压缩"
        }
        val matchedPackers = packerSigs.filter { containsBytes(bytes, it.pattern) }
        val packers = matchedPackers.map { it.label }
        val truePackerNames = matchedPackers.filter { it.isPacker }.map { it.label }
        val caps = capabilitySigs.filter { containsBytes(bytes, it.pattern) }.map { it.label }

        val hasPacker = truePackerNames.isNotEmpty() || (!isZipOrApk && entropy >= 7.3)
        val conclusion = when {
            truePackerNames.isNotEmpty() ->
                "📌 一句话结论：已加壳！检测到【${truePackerNames.joinToString("、")}】。"
            !isZipOrApk && entropy >= 7.3 ->
                "📌 一句话结论：疑似已加壳或强加密（文件压缩度极高，但未匹配到常见壳名字）。"
            else ->
                "📌 一句话结论：未加壳！没有检测到常见加固特征。"
        }

        return DetectionResult(totalSize, entropy, verdict, packers, caps, hasPacker, conclusion)
    }

    fun computeEntropy(bytes: ByteArray): Double {
        if (bytes.isEmpty()) return 0.0
        val counts = IntArray(256)
        for (b in bytes) counts[b.toInt() and 0xFF]++
        val len = bytes.size.toDouble()
        var entropy = 0.0
        for (c in counts) {
            if (c > 0) {
                val p = c / len
                entropy -= p * log2(p)
            }
        }
        return entropy
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
