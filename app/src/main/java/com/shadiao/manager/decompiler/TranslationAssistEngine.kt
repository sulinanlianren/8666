package com.shadiao.manager.decompiler

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object TranslationAssistEngine {

    private val placeholderRegex = Regex("%(?:\\d+\\$)?[-+# 0,(]*(?:\\d+)?(?:\\.\\d+)?[sdfoxXeEgGcCbBhHaAtTn%]|\\{\\d+\\}")

    fun extractPlaceholders(text: String): List<String> =
        placeholderRegex.findAll(text).map { it.value }.toList()

    fun validatePlaceholders(source: String, translated: String): String? {
        val srcTags = extractPlaceholders(source).sorted()
        val dstTags = extractPlaceholders(translated).sorted()
        if (srcTags != dstTags) {
            return "占位符不一致：原文 ${srcTags.joinToString(" ")} / 译文 ${dstTags.joinToString(" ")}"
        }
        val srcNewlines = source.count { it == '\n' }
        val dstNewlines = translated.count { it == '\n' }
        if (srcNewlines != dstNewlines) {
            return "换行符数量不一致：原文 $srcNewlines 个 / 译文 $dstNewlines 个"
        }
        return null
    }

    private val offlineDict = mapOf(
        "ok" to "确定", "cancel" to "取消", "confirm" to "确认", "save" to "保存",
        "delete" to "删除", "remove" to "移除", "edit" to "编辑", "copy" to "复制",
        "paste" to "粘贴", "cut" to "剪切", "rename" to "重命名", "search" to "搜索",
        "settings" to "设置", "about" to "关于", "help" to "帮助", "back" to "返回",
        "next" to "下一步", "finish" to "完成", "close" to "关闭", "open" to "打开",
        "share" to "分享", "export" to "导出", "import" to "导入", "refresh" to "刷新",
        "loading" to "加载中...", "loading..." to "加载中...", "please wait" to "请稍候",
        "success" to "成功", "failed" to "失败", "error" to "错误", "warning" to "警告",
        "login" to "登录", "logout" to "退出登录", "register" to "注册",
        "username" to "用户名", "password" to "密码", "email" to "邮箱", "phone" to "手机号",
        "network error" to "网络错误", "update" to "更新", "version" to "版本",
        "download" to "下载", "upload" to "上传", "install" to "安装", "uninstall" to "卸载",
        "permission denied" to "权限不足", "yes" to "是", "no" to "否", "retry" to "重试",
        "skip" to "跳过", "more" to "更多", "select all" to "全选", "clear" to "清空",
        "home" to "首页", "profile" to "个人中心", "privacy policy" to "隐私政策",
        "user agreement" to "用户协议", "vip" to "会员", "pro" to "专业版",
        "unlocked" to "已解锁", "premium" to "高级版"
    )

    fun offlineTranslate(source: String): String? {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) return null
        return offlineDict[trimmed.lowercase()]
    }

    fun onlineTranslateBatch(
        sources: List<String>,
        endpointUrl: String,
        apiKey: String,
        model: String = "gpt-4o-mini",
        targetLang: String = "简体中文"
    ): List<String> {
        if (sources.isEmpty()) return emptyList()
        val url = endpointUrl.trim().ifEmpty { "https://api.openai.com/v1/chat/completions" }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 45000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (apiKey.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
        }

        val numbered = sources.mapIndexed { idx, s -> "${idx + 1}. $s" }.joinToString("\n")
        val prompt = """你是安卓逆向本地化翻译专家。请将下面编号的文本逐条翻译为$targetLang。
严格保留所有占位符（如 %s、%d、%1${'$'}s、{0}、\n）。
仅返回 JSON 数组，数组长度必须与输入条数完全一致（${sources.size} 条），不要附加其他解释。
输入：
$numbered"""

        val payload = JSONObject().apply {
            put("model", model.ifBlank { "gpt-4o-mini" })
            put("temperature", 0.2)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            })
        }

        conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val respText = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            throw IllegalStateException("翻译接口返回 HTTP $code: ${respText.take(200)}")
        }

        val content = JSONObject(respText)
            .getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content")
            .trim()

        val jsonStr = content
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val arr = JSONArray(jsonStr)
        return List(sources.size) { idx ->
            if (idx < arr.length()) arr.optString(idx, sources[idx]) else sources[idx]
        }
    }
}
