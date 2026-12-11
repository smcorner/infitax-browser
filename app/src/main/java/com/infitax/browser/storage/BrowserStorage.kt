package com.infitax.browser.storage

import android.content.Context
import com.infitax.browser.model.BookmarkItem
import com.infitax.browser.model.HistoryItem
import org.json.JSONArray
import org.json.JSONObject

class BrowserStorage(context: Context) {
    private val prefs = context.getSharedPreferences("infitax_browser_prefs", Context.MODE_PRIVATE)

    var adBlockEnabled: Boolean
        get() = prefs.getBoolean("ad_block", true)
        set(value) = prefs.edit().putBoolean("ad_block", value).apply()

    var httpsOnlyEnabled: Boolean
        get() = prefs.getBoolean("https_only", true)
        set(value) = prefs.edit().putBoolean("https_only", value).apply()

    var forceDarkEnabled: Boolean
        get() = prefs.getBoolean("force_dark", false)
        set(value) = prefs.edit().putBoolean("force_dark", value).apply()

    var javascriptEnabled: Boolean
        get() = prefs.getBoolean("javascript", true)
        set(value) = prefs.edit().putBoolean("javascript", value).apply()

    var remoteDebugging: Boolean
        get() = prefs.getBoolean("remote_debugging", false)
        set(value) = prefs.edit().putBoolean("remote_debugging", value).apply()

    var customUserAgent: String?
        get() = prefs.getString("custom_ua", null)
        set(value) {
            if (value.isNullOrBlank()) prefs.edit().remove("custom_ua").apply()
            else prefs.edit().putString("custom_ua", value).apply()
        }

    var searchEngine: String
        get() = prefs.getString("search_engine", "duckduckgo") ?: "duckduckgo"
        set(value) = prefs.edit().putString("search_engine", value).apply()

    var useLocalLlmServer: Boolean
        get() = prefs.getBoolean("use_local_llm_server", false)
        set(value) = prefs.edit().putBoolean("use_local_llm_server", value).apply()

    var localLlmEndpoint: String
        get() = prefs.getString("local_llm_endpoint", "http://127.0.0.1:8080/v1/chat/completions")
            ?: "http://127.0.0.1:8080/v1/chat/completions"
        set(value) = prefs.edit().putString("local_llm_endpoint", value.trim()).apply()

    fun getBookmarks(): MutableList<BookmarkItem> {
        val raw = prefs.getString("bookmarks", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val out = mutableListOf<BookmarkItem>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(BookmarkItem(o.optString("title"), o.optString("url"), o.optLong("createdAt")))
        }
        return out
    }

    fun toggleBookmark(title: String, url: String): Boolean {
        val list = getBookmarks()
        val existing = list.indexOfFirst { it.url == url }
        val added = if (existing >= 0) {
            list.removeAt(existing)
            false
        } else {
            list.add(0, BookmarkItem(title.ifBlank { url }, url))
            true
        }
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().apply {
                put("title", it.title)
                put("url", it.url)
                put("createdAt", it.createdAt)
            })
        }
        prefs.edit().putString("bookmarks", arr.toString()).apply()
        return added
    }

    fun isBookmarked(url: String): Boolean = getBookmarks().any { it.url == url }

    fun getHistory(): MutableList<HistoryItem> {
        val raw = prefs.getString("history", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val out = mutableListOf<HistoryItem>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(HistoryItem(o.optString("title"), o.optString("url"), o.optLong("visitedAt")))
        }
        return out
    }

    fun addHistory(title: String, url: String) {
        if (url.startsWith("about:") || url.startsWith("data:")) return
        val list = getHistory()
        list.removeAll { it.url == url }
        list.add(0, HistoryItem(title.ifBlank { url }, url))
        val trimmed = list.take(200)
        val arr = JSONArray()
        trimmed.forEach {
            arr.put(JSONObject().apply {
                put("title", it.title)
                put("url", it.url)
                put("visitedAt", it.visitedAt)
            })
        }
        prefs.edit().putString("history", arr.toString()).apply()
    }

    fun clearHistory() {
        prefs.edit().putString("history", "[]").apply()
    }
}
