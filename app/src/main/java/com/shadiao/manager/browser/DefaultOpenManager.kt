package com.shadiao.manager.browser

import android.content.Context
import org.json.JSONObject
import java.util.Locale

data class DefaultOpenRule(
    val ext: String,          // e.g. ".mp4"
    val isBuiltIn: Boolean,
    val builtInId: String,    // e.g. "video", "editor", "hex"
    val packageName: String,
    val className: String,
    val label: String,
    val mime: String
) {
    fun displayTarget(): String {
        return if (isBuiltIn) "内置：$label" else "$packageName/\n$className"
    }
}

object DefaultOpenManager {
    private const val PREFS = "default_open_rules"

    fun normalizeExt(fileName: String): String {
        val ext = FileTypeDetector.extOf(fileName)
        return if (ext.isEmpty()) "(无扩展名)" else ".$ext"
    }

    fun setBuiltInDefault(context: Context, fileName: String, builtInId: String, label: String) {
        val ext = normalizeExt(fileName)
        val obj = JSONObject()
            .put("isBuiltIn", true)
            .put("builtInId", builtInId)
            .put("packageName", "")
            .put("className", "")
            .put("label", label)
            .put("mime", "*/*")
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(ext, obj.toString())
            .apply()
    }

    fun setAppDefault(
        context: Context,
        fileName: String,
        packageName: String,
        className: String,
        label: String,
        mime: String
    ) {
        val ext = normalizeExt(fileName)
        val obj = JSONObject()
            .put("isBuiltIn", false)
            .put("builtInId", "")
            .put("packageName", packageName)
            .put("className", className)
            .put("label", label)
            .put("mime", mime)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(ext, obj.toString())
            .apply()
    }

    fun getDefault(context: Context, fileName: String): DefaultOpenRule? {
        val ext = normalizeExt(fileName)
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(ext, null) ?: return null
        return parseRule(ext, raw)
    }

    fun getAllDefaults(context: Context): List<DefaultOpenRule> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.all.entries
            .mapNotNull { (k, v) -> (v as? String)?.let { parseRule(k, it) } }
            .sortedBy { it.ext.lowercase(Locale.ROOT) }
    }

    fun removeDefault(context: Context, ext: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(ext)
            .apply()
    }

    private fun parseRule(ext: String, raw: String): DefaultOpenRule? {
        return runCatching {
            val obj = JSONObject(raw)
            DefaultOpenRule(
                ext = ext,
                isBuiltIn = obj.optBoolean("isBuiltIn", false),
                builtInId = obj.optString("builtInId", ""),
                packageName = obj.optString("packageName", ""),
                className = obj.optString("className", ""),
                label = obj.optString("label", ""),
                mime = obj.optString("mime", "*/*")
            )
        }.getOrNull()
    }
}
