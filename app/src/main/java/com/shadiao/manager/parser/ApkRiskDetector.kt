package com.shadiao.manager.parser

import com.android.tools.smali.dexlib2.DexFileFactory
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.shadiao.manager.settings.AppRuntimeLogger
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

data class ApkInspectionNotices(
    val isFlutter: Boolean,
    val isPacked: Boolean,
    val packerHint: String?,
    val hasSignatureCheckHint: Boolean,
    val warnings: List<String>
)

class ApkRiskDetector {

    companion object {
        private val fastCache = ConcurrentHashMap<String, ApkInspectionNotices>()

        fun getCachedFast(apkFile: File): ApkInspectionNotices? =
            fastCache[ApkParser.cacheKey(apkFile)]
    }

    private val packerSignatures: List<Pair<String, String>> = listOf(
        "libjiagu" to "360 加固",
        "libprotectclass" to "360 加固",
        "libdexhelper" to "梆梆加固",
        "libsecmain" to "梆梆加固",
        "libsecexe" to "梆梆加固",
        "libshella-" to "腾讯乐固",
        "libshellx-" to "腾讯乐固",
        "libtup" to "腾讯乐固",
        "libexec.so" to "爱加密",
        "libexecmain.so" to "爱加密",
        "ijiami.dat" to "爱加密",
        "libbaiduprotect" to "百度加固",
        "libnesec" to "网易易盾",
        "libmobisec" to "阿里聚安全",
        "libsgmain" to "阿里聚安全"
    )

    private val packerClassPrefixes: List<Pair<String, String>> = listOf(
        "Lcom/stub/StubApp;" to "360 加固",
        "Lcom/qihoo/util/StubApplication;" to "360 加固",
        "Lcom/secneo/apkwrapper/" to "梆梆加固",
        "Lcom/tencent/StubShell/" to "腾讯乐固",
        "Lshell/shell/" to "爱加密",
        "Lcom/baidu/protect/" to "百度加固"
    )

    /** 秒开风控检测：仅扫描 ZIP 目录条目，跳过耗时的全 DEX 指令反汇编 */
    fun inspectFast(apkFile: File): ApkInspectionNotices {
        val key = ApkParser.cacheKey(apkFile)
        fastCache[key]?.let { return it }

        val t0 = System.currentTimeMillis()
        var isFlutter = false
        var packerHint: String? = null

        ZipFile(apkFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val lower = entries.nextElement().name.lowercase()
                if (!isFlutter && (lower.endsWith("/libflutter.so") || lower.endsWith("/libapp.so") || lower.startsWith("assets/flutter_assets/"))) {
                    isFlutter = true
                }
                if (packerHint == null) {
                    for ((sig, label) in packerSignatures) {
                        if (lower.contains(sig)) {
                            packerHint = label
                            break
                        }
                    }
                }
            }
        }

        val isPacked = packerHint != null
        val warnings = buildList {
            if (isPacked) {
                add("检测到加壳保护（$packerHint）：真实代码已加密，DEX 中仅包含壳代码，无法查看或反编译真实业务源码。")
            }
            if (isFlutter) {
                add("检测到 Flutter 应用（含 libflutter.so / libapp.so）：Dart 业务代码已编译为 AOT 机器码，无法反编译为 Dart 或 Java 源码。")
            }
        }
        val result = ApkInspectionNotices(
            isFlutter = isFlutter,
            isPacked = isPacked,
            packerHint = packerHint,
            hasSignatureCheckHint = false,
            warnings = warnings
        )
        fastCache[key] = result
        AppRuntimeLogger.i("ApkRiskDetector", "inspectFast(${apkFile.name}) 耗时 ${System.currentTimeMillis() - t0}ms, packed=$isPacked, flutter=$isFlutter")
        return result
    }

    fun inspect(apkFile: File): ApkInspectionNotices {
        var isFlutter = false
        var packerHint: String? = null
        var hasSigCheckHint = false

        val entryNames = mutableListOf<String>()
        ZipFile(apkFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val name = entries.nextElement().name
                entryNames.add(name)
                val lower = name.lowercase()
                if (lower.endsWith("/libflutter.so") || lower.endsWith("/libapp.so") || lower.startsWith("assets/flutter_assets/")) {
                    isFlutter = true
                }
                if (packerHint == null) {
                    for ((sig, label) in packerSignatures) {
                        if (lower.contains(sig)) {
                            packerHint = label
                            break
                        }
                    }
                }
            }
        }

        // Fast DEX scan on classes.dex for stub class names or signature-check strings
        if (entryNames.contains("classes.dex")) {
            runCatching {
                val dex = DexFileFactory.loadDexEntry(apkFile, "classes.dex", true, Opcodes.getDefault()).dexFile
                for (cls in dex.classes) {
                    if (packerHint == null) {
                        for ((prefix, label) in packerClassPrefixes) {
                            if (cls.type.startsWith(prefix)) {
                                packerHint = label
                                break
                            }
                        }
                    }
                    if (!hasSigCheckHint) {
                        for (method in cls.methods) {
                            val impl = method.implementation ?: continue
                            for (inst in impl.instructions) {
                                val ref = (inst as? com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction)?.reference
                                if (ref is StringReference) {
                                    val s = ref.string
                                    if (s == "GET_SIGNATURES" || s == "GET_SIGNING_CERTIFICATES" || s.contains("checkSignature")) {
                                        hasSigCheckHint = true
                                        break
                                    }
                                }
                            }
                            if (hasSigCheckHint) break
                        }
                    }
                    if (packerHint != null && hasSigCheckHint) break
                }
            }
        }

        val isPacked = packerHint != null
        val warnings = buildList {
            if (isPacked) {
                add("检测到加壳保护（$packerHint）：真实代码已加密，DEX 中仅包含壳代码，无法查看或反编译真实业务源码。")
            }
            if (isFlutter) {
                add("检测到 Flutter 应用（含 libflutter.so / libapp.so）：Dart 业务代码已编译为 AOT 机器码，无法反编译为 Dart 或 Java 源码。")
            }
            if (hasSigCheckHint) {
                add("检测到签名校验相关引用：重打包后会更换签名，原应用可能因签名自校验而在启动时闪退。")
            }
        }

        return ApkInspectionNotices(
            isFlutter = isFlutter,
            isPacked = isPacked,
            packerHint = packerHint,
            hasSignatureCheckHint = hasSigCheckHint,
            warnings = warnings
        )
    }
}
