package com.infitax.browser.devtools

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class NetEntry(
    val id: Int,
    val time: Long,
    val method: String,
    val url: String,
    val isMainFrame: Boolean,
    val blocked: Boolean,
    val headers: Map<String, String>
)

class NetworkLog {
    private val items = ArrayList<NetEntry>()
    private var counter = 0

    @Synchronized
    fun add(method: String, url: String, isMainFrame: Boolean, blocked: Boolean, headers: Map<String, String>) {
        counter++
        items.add(NetEntry(counter, System.currentTimeMillis(), method, url, isMainFrame, blocked, headers))
        if (items.size > 2000) items.removeAt(0)
    }

    @Synchronized
    fun snapshot(): List<NetEntry> = ArrayList(items)

    @Synchronized
    fun clear() {
        items.clear()
    }
}

data class ConsoleEntry(
    val time: Long,
    val level: String,
    val message: String,
    val source: String
) {
    fun format(): String {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(time))
        val src = if (source.isNotBlank()) "  ($source)" else ""
        return "[$t] $level  $message$src"
    }
}

class ConsoleLog {
    private val items = ArrayList<ConsoleEntry>()

    @Synchronized
    fun add(entry: ConsoleEntry) {
        items.add(entry)
        if (items.size > 1000) items.removeAt(0)
    }

    @Synchronized
    fun snapshot(): List<ConsoleEntry> = ArrayList(items)

    @Synchronized
    fun clear() {
        items.clear()
    }
}
