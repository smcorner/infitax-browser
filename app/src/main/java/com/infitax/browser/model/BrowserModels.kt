package com.infitax.browser.model

import android.webkit.WebView
import com.infitax.browser.devtools.ConsoleLog
import com.infitax.browser.devtools.NetworkLog
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

data class BrowserTab(
    val id: String = UUID.randomUUID().toString(),
    var title: String = "New Tab",
    var url: String = "about:infitax",
    val isIncognito: Boolean = false,
    var webView: WebView? = null
) {
    val blockedOnPage = AtomicInteger(0)
    val netLog = NetworkLog()
    val consoleLog = ConsoleLog()
}

data class BookmarkItem(
    val title: String,
    val url: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class HistoryItem(
    val title: String,
    val url: String,
    val visitedAt: Long = System.currentTimeMillis()
)
