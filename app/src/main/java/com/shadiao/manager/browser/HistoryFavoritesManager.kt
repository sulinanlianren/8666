package com.shadiao.manager.browser

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class HistoryItem(
    val apkPath: String,
    val appName: String,
    val packageName: String,
    val openedAtMs: Long
)

data class FavoriteItem(
    val id: String,
    val apkPath: String,
    val title: String,
    val mode: String,
    val entryPath: String = "",
    val dexName: String = "",
    val classDescriptor: String = "",
    val classFullName: String = ""
)

class HistoryFavoritesManager(private val rootDir: File) {

    private val storeFile = File(rootDir, "history_favorites.json")
    private val maxHistory = 20

    fun recordHistory(item: HistoryItem) {
        val (history, favorites) = loadAll()
        val updated = history.filterNot { it.apkPath == item.apkPath }.toMutableList()
        updated.add(0, item)
        saveAll(updated.take(maxHistory), favorites)
    }

    fun getHistory(): List<HistoryItem> = loadAll().first

    fun addFavorite(item: FavoriteItem) {
        val (history, favorites) = loadAll()
        if (favorites.any { it.id == item.id }) return
        saveAll(history, listOf(item) + favorites)
    }

    fun removeFavorite(id: String) {
        val (history, favorites) = loadAll()
        saveAll(history, favorites.filterNot { it.id == id })
    }

    fun isFavorite(id: String): Boolean = loadAll().second.any { it.id == id }

    fun getFavorites(): List<FavoriteItem> = loadAll().second

    private fun loadAll(): Pair<List<HistoryItem>, List<FavoriteItem>> {
        if (!storeFile.exists()) return emptyList<HistoryItem>() to emptyList()
        return runCatching {
            val root = JSONObject(storeFile.readText(Charsets.UTF_8))
            val histArr = root.optJSONArray("history") ?: JSONArray()
            val favArr = root.optJSONArray("favorites") ?: JSONArray()

            val hist = (0 until histArr.length()).map { i ->
                val o = histArr.getJSONObject(i)
                HistoryItem(
                    apkPath = o.getString("apkPath"),
                    appName = o.getString("appName"),
                    packageName = o.getString("packageName"),
                    openedAtMs = o.getLong("openedAtMs")
                )
            }
            val favs = (0 until favArr.length()).map { i ->
                val o = favArr.getJSONObject(i)
                FavoriteItem(
                    id = o.getString("id"),
                    apkPath = o.getString("apkPath"),
                    title = o.getString("title"),
                    mode = o.getString("mode"),
                    entryPath = o.optString("entryPath", ""),
                    dexName = o.optString("dexName", ""),
                    classDescriptor = o.optString("classDescriptor", ""),
                    classFullName = o.optString("classFullName", "")
                )
            }
            hist to favs
        }.getOrDefault(emptyList<HistoryItem>() to emptyList())
    }

    private fun saveAll(history: List<HistoryItem>, favorites: List<FavoriteItem>) {
        storeFile.parentFile?.mkdirs()
        val root = JSONObject()
        val histArr = JSONArray()
        history.forEach { h ->
            histArr.put(JSONObject().apply {
                put("apkPath", h.apkPath)
                put("appName", h.appName)
                put("packageName", h.packageName)
                put("openedAtMs", h.openedAtMs)
            })
        }
        val favArr = JSONArray()
        favorites.forEach { f ->
            favArr.put(JSONObject().apply {
                put("id", f.id)
                put("apkPath", f.apkPath)
                put("title", f.title)
                put("mode", f.mode)
                put("entryPath", f.entryPath)
                put("dexName", f.dexName)
                put("classDescriptor", f.classDescriptor)
                put("classFullName", f.classFullName)
            })
        }
        root.put("history", histArr)
        root.put("favorites", favArr)

        val tmp = File(storeFile.parentFile, "${storeFile.name}.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (storeFile.exists()) storeFile.delete()
        tmp.renameTo(storeFile)
    }
}
