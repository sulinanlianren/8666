package com.shadiao.manager.settings

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class SortBy { NAME, TIME, SIZE, TYPE }
enum class ListDensity { SMALL, MEDIUM, LARGE }

data class BookmarkItem(
    val title: String,
    val path: String
)

class AppSettings(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.getSharedPreferences("shadiao_mt_settings", Context.MODE_PRIVATE)
    )

    var showHiddenFiles: Boolean
        get() = prefs.getBoolean("show_hidden", true)
        set(v) = prefs.edit().putBoolean("show_hidden", v).apply()

    var sortBy: SortBy
        get() = runCatching { SortBy.valueOf(prefs.getString("sort_by", "NAME") ?: "NAME") }
            .getOrDefault(SortBy.NAME)
        set(v) = prefs.edit().putString("sort_by", v.name).apply()

    var sortAscending: Boolean
        get() = prefs.getBoolean("sort_asc", true)
        set(v) = prefs.edit().putBoolean("sort_asc", v).apply()

    var listDensity: ListDensity
        get() = runCatching { ListDensity.valueOf(prefs.getString("list_density", "SMALL") ?: "SMALL") }
            .getOrDefault(ListDensity.SMALL)
        set(v) = prefs.edit().putString("list_density", v.name).apply()

    var maxNameLines: Int
        get() = prefs.getInt("max_name_lines", 2).coerceIn(1, 3)
        set(v) = prefs.edit().putInt("max_name_lines", v.coerceIn(1, 3)).apply()

    var datePattern: String
        get() = prefs.getString("date_pattern", "yy-MM-dd HH:mm") ?: "yy-MM-dd HH:mm"
        set(v) = prefs.edit().putString("date_pattern", v).apply()

    var autoBackupOnModify: Boolean
        get() = prefs.getBoolean("auto_backup", true)
        set(v) = prefs.edit().putBoolean("auto_backup", v).apply()

    var preserveFileTimestamp: Boolean
        get() = prefs.getBoolean("preserve_ts", true)
        set(v) = prefs.edit().putBoolean("preserve_ts", v).apply()

    var verifyApkBeforeInstall: Boolean
        get() = prefs.getBoolean("verify_apk_install", true)
        set(v) = prefs.edit().putBoolean("verify_apk_install", v).apply()

    var confirmBeforeInstall: Boolean
        get() = prefs.getBoolean("confirm_install", false)
        set(v) = prefs.edit().putBoolean("confirm_install", v).apply()

    var leftHomePath: String
        get() = prefs.getString("left_home", "") ?: ""
        set(v) = prefs.edit().putString("left_home", v).apply()

    var rightHomePath: String
        get() = prefs.getString("right_home", "") ?: ""
        set(v) = prefs.edit().putString("right_home", v).apply()

    var cloudGithubToken: String
        get() = prefs.getString("cloud_gh_token", "") ?: ""
        set(v) = prefs.edit().putString("cloud_gh_token", v.trim()).apply()

    var cloudGithubOwner: String
        get() = prefs.getString("cloud_gh_owner", "") ?: ""
        set(v) = prefs.edit().putString("cloud_gh_owner", v.trim()).apply()

    var cloudGithubRepo: String
        get() = prefs.getString("cloud_gh_repo", "") ?: ""
        set(v) = prefs.edit().putString("cloud_gh_repo", v.trim()).apply()

    var preferCloudDecompile: Boolean
        get() = prefs.getBoolean("prefer_cloud_decompile", true)
        set(v) = prefs.edit().putBoolean("prefer_cloud_decompile", v).apply()

    var showSplashAnimation: Boolean
        get() = prefs.getBoolean("show_splash_animation", true)
        set(v) = prefs.edit().putBoolean("show_splash_animation", v).apply()

    var themeMode: String
        get() = prefs.getString("theme_mode", "follow_system") ?: "follow_system"
        set(v) = prefs.edit().putString("theme_mode", v).apply()

    var enableRecycleBin: Boolean
        get() = prefs.getBoolean("enable_recycle_bin", true)
        set(v) = prefs.edit().putBoolean("enable_recycle_bin", v).apply()

    var allowRootShell: Boolean
        get() = prefs.getBoolean("allow_root_shell", true)
        set(v) = prefs.edit().putBoolean("allow_root_shell", v).apply()

    var recordRecentEnabled: Boolean
        get() = prefs.getBoolean("record_recent_enabled", true)
        set(v) = prefs.edit().putBoolean("record_recent_enabled", v).apply()

    var recentSheetHeightDp: Int
        get() = prefs.getInt("recent_sheet_height_dp", 360).coerceIn(260, 560)
        set(v) = prefs.edit().putInt("recent_sheet_height_dp", v.coerceIn(260, 560)).apply()

    var appLockPin: String
        get() = prefs.getString("app_lock_pin", "") ?: ""
        set(v) = prefs.edit().putString("app_lock_pin", v.trim()).apply()

    var deleteProtectionEnabled: Boolean
        get() = prefs.getBoolean("delete_protection_enabled", true)
        set(v) = prefs.edit().putBoolean("delete_protection_enabled", v).apply()

    /** "ask" = 每次询问, "edit" = 直接编辑, "preview" = 直接预览 */
    var markdownOpenMode: String
        get() = prefs.getString("markdown_open_mode", "ask") ?: "ask"
        set(v) = prefs.edit().putString("markdown_open_mode", v).apply()

    var htmlWebRootDir: String
        get() = prefs.getString("html_web_root_dir", "") ?: ""
        set(v) = prefs.edit().putString("html_web_root_dir", v).apply()

    fun getProtectedPaths(): Set<String> {
        val raw = prefs.getString("protected_paths_json", null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }.getOrDefault(emptySet())
    }

    fun addProtectedPath(path: String) {
        val norm = FileProtectionGuard.normalizePath(path)
        val set = getProtectedPaths().toMutableSet()
        set.add(norm)
        saveProtectedPaths(set)
    }

    fun removeProtectedPath(path: String) {
        val norm = FileProtectionGuard.normalizePath(path)
        val set = getProtectedPaths().filterNot { FileProtectionGuard.normalizePath(it) == norm }.toSet()
        saveProtectedPaths(set)
    }

    fun isPathProtected(path: String): Boolean {
        return FileProtectionGuard.isProtected(path, getProtectedPaths(), deleteProtectionEnabled)
    }

    private fun saveProtectedPaths(paths: Set<String>) {
        val arr = JSONArray()
        paths.sorted().forEach { arr.put(it) }
        prefs.edit().putString("protected_paths_json", arr.toString()).apply()
    }

    fun getBookmarks(defaultBookmarks: List<BookmarkItem> = emptyList()): List<BookmarkItem> {
        val raw = prefs.getString("bookmarks_json", null) ?: return defaultBookmarks
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                BookmarkItem(obj.getString("title"), obj.getString("path"))
            }
        }.getOrDefault(defaultBookmarks)
    }

    fun addBookmark(title: String, path: String) {
        val list = getBookmarks().toMutableList()
        list.removeAll { it.path == path }
        list.add(0, BookmarkItem(title.ifBlank { File(path).name.ifBlank { path } }, path))
        saveBookmarks(list)
    }

    fun removeBookmark(path: String) {
        val list = getBookmarks().filterNot { it.path == path }
        saveBookmarks(list)
    }

    private fun saveBookmarks(list: List<BookmarkItem>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(JSONObject().put("title", b.title).put("path", b.path))
        }
        prefs.edit().putString("bookmarks_json", arr.toString()).apply()
    }

    fun getRecentPaths(): List<BookmarkItem> {
        val raw = prefs.getString("recent_paths_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                BookmarkItem(obj.getString("title"), obj.getString("path"))
            }
        }.getOrDefault(emptyList())
    }

    fun recordRecentPath(path: String) {
        if (!recordRecentEnabled) return
        val list = getRecentPaths().toMutableList()
        list.removeAll { it.path == path }
        val title = File(path).name.ifBlank { path }
        list.add(0, BookmarkItem(title, path))
        val trimmed = list.take(30)
        val arr = JSONArray()
        trimmed.forEach { b ->
            arr.put(JSONObject().put("title", b.title).put("path", b.path))
        }
        prefs.edit().putString("recent_paths_json", arr.toString()).apply()
    }

    fun clearRecentPaths() {
        prefs.edit().remove("recent_paths_json").apply()
    }

    fun getEditorShortcuts(): List<Pair<String, String>> {
        val raw = prefs.getString("editor_shortcuts_json", null)
        if (raw.isNullOrBlank()) {
            return listOf(
                "→" to "    ", "/" to "/", "*" to "*", "+" to "+", "-" to "-",
                "=" to "=", "<" to "<", ">" to ">", "{" to "{", "}" to "}",
                "(" to "(", ")" to ")", ";" to ";", "\"" to "\"", "'" to "'",
                "[" to "[", "]" to "]", ":" to ":"
            )
        }
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                obj.getString("label") to obj.getString("text")
            }
        }.getOrDefault(emptyList())
    }

    fun saveEditorShortcuts(shortcuts: List<Pair<String, String>>) {
        val arr = JSONArray()
        shortcuts.forEach { (label, text) ->
            arr.put(JSONObject().put("label", label).put("text", text))
        }
        prefs.edit().putString("editor_shortcuts_json", arr.toString()).apply()
    }

    fun exportAllToJson(context: Context): String {
        val root = JSONObject()
        root.put("version", 1)
        root.put("exportedAt", System.currentTimeMillis())

        val mainObj = JSONObject()
        for ((k, v) in prefs.all) {
            when (v) {
                is Boolean, is Int, is Long, is Float, is Double, is String -> mainObj.put(k, v)
            }
        }
        root.put("settings", mainObj)

        val searchPrefs = context.getSharedPreferences("mt_search_history", Context.MODE_PRIVATE)
        val searchObj = JSONObject()
        for ((k, v) in searchPrefs.all) {
            if (v is String) searchObj.put(k, v)
        }
        root.put("searchHistory", searchObj)
        return root.toString(2)
    }

    fun importAllFromJson(context: Context, jsonStr: String): Int {
        val root = JSONObject(jsonStr)
        var count = 0
        val mainObj = root.optJSONObject("settings")
        if (mainObj != null) {
            val ed = prefs.edit()
            val keys = mainObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = mainObj.get(k)
                when (v) {
                    is Boolean -> { ed.putBoolean(k, v); count++ }
                    is Int -> { ed.putInt(k, v); count++ }
                    is Long -> { ed.putInt(k, v.toInt()); count++ }
                    is String -> { ed.putString(k, v); count++ }
                }
            }
            ed.apply()
        }
        val searchObj = root.optJSONObject("searchHistory")
        if (searchObj != null) {
            val ed = context.getSharedPreferences("mt_search_history", Context.MODE_PRIVATE).edit()
            val keys = searchObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = searchObj.optString(k, "")
                ed.putString(k, v)
                count++
            }
            ed.apply()
        }
        return count
    }
}
