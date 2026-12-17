package com.shadiao.manager.tools

import java.io.File

/**
 * 本地静态特征规则扫描器（类 YARA 基础规则引擎）：
 * 支持文本特征和十六进制字节序列规则（如 "hex: 50 4B 03 04"）。
 */
object PatternRuleScanner {

    data class Rule(
        val name: String,
        val patternBytes: ByteArray,
        val description: String = ""
    )

    data class RuleMatch(
        val ruleName: String,
        val description: String,
        val firstOffset: Long,
        val hitCount: Int
    )

    val builtInRules: List<Rule> = listOf(
        Rule("APK_ZIP_Header", byteArrayOf(0x50, 0x4B, 0x03, 0x04), "包含 ZIP/APK 文件头"),
        Rule("DEX_Header", "dex\n03".encodeToByteArray(), "包含 Dalvik DEX 字节码头"),
        Rule("ELF_Native_Lib", byteArrayOf(0x7F, 0x45, 0x4C, 0x46), "包含 ELF 原生二进制头"),
        Rule("Unity_IL2CPP", "libil2cpp.so".encodeToByteArray(), "引用 Unity IL2CPP 引擎"),
        Rule("Flutter_Engine", "libflutter.so".encodeToByteArray(), "引用 Flutter 跨平台引擎"),
        Rule("ReactNative_Hermes", "libhermes.so".encodeToByteArray(), "引用 React Native Hermes 引擎"),
        Rule("Tencent_Legu", "libshella".encodeToByteArray(), "检测到腾讯乐固特征字符串"),
        Rule("Qihoo_360", "libjiagu".encodeToByteArray(), "检测到 360 加固特征字符串"),
        Rule("Bangcle_SecNeo", "libDexHelper".encodeToByteArray(), "检测到梆梆加固特征字符串")
    )

    fun parseCustomRule(rawInput: String): Rule {
        val trimmed = rawInput.trim()
        require(trimmed.isNotEmpty()) { "请输入规则内容" }
        return if (trimmed.startsWith("hex:", ignoreCase = true)) {
            val hexParts = trimmed.substring(4).trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
            require(hexParts.isNotEmpty()) { "十六进制规则不能为空" }
            val bytes = hexParts.map { it.toInt(16).toByte() }.toByteArray()
            Rule("自定义 Hex 规则", bytes, trimmed)
        } else {
            val text = if (trimmed.startsWith("str:", ignoreCase = true)) trimmed.substring(4) else trimmed
            Rule("自定义文本规则", text.encodeToByteArray(), text)
        }
    }

    fun scanFile(file: File, rules: List<Rule> = builtInRules): List<RuleMatch> {
        require(file.isFile) { "文件不存在" }
        val data = file.readBytes()
        val matches = mutableListOf<RuleMatch>()
        for (rule in rules) {
            val pat = rule.patternBytes
            if (pat.isEmpty() || data.size < pat.size) continue
            var firstOff = -1L
            var count = 0
            var i = 0
            while (i <= data.size - pat.size) {
                var ok = true
                for (j in pat.indices) {
                    if (data[i + j] != pat[j]) {
                        ok = false
                        break
                    }
                }
                if (ok) {
                    if (firstOff < 0) firstOff = i.toLong()
                    count++
                    i += pat.size
                } else {
                    i++
                }
            }
            if (count > 0) {
                matches.add(RuleMatch(rule.name, rule.description, firstOff, count))
            }
        }
        return matches
    }
}
