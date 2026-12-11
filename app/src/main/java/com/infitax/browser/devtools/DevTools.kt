package com.infitax.browser.devtools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.infitax.browser.model.BrowserTab
import com.infitax.browser.storage.BrowserStorage
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.OutputStream
import java.net.URL
import java.util.Locale

/**
 * All developer tools live here so MainActivity stays small.
 * Everything runs on the active tab and uses only WebView, CookieManager and plain HTTP.
 */
class DevTools(
    private val activity: AppCompatActivity,
    private val storage: BrowserStorage,
    private val tabProvider: () -> BrowserTab?,
    private val onSettingsChanged: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var inspecting = false
    private var pendingWriter: ((OutputStream) -> Unit)? = null

    private class PerfRow(val status: Int, val duration: Long, val size: Long, val type: String)

    private val saveLauncher = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val writer = pendingWriter
        pendingWriter = null
        if (uri != null && writer != null) {
            Thread {
                val msg = try {
                    activity.contentResolver.openOutputStream(uri)?.use { writer(it) }
                    "Saved"
                } catch (e: Exception) {
                    "Save failed: ${e.message}"
                }
                activity.runOnUiThread { toast(msg) }
            }.start()
        }
    }

    // ---------------------------------------------------------------- menu

    fun show() {
        val items: List<Pair<String, () -> Unit>> = listOf(
            "View source" to { viewSource() },
            "Rendered DOM (live HTML)" to { viewRendered() },
            "Console and run JavaScript" to { showConsole() },
            "Network inspector" to { showNetwork() },
            "Inspect element (tap on page)" to { startInspect() },
            "Page info and headers" to { showPageInfo() },
            "Storage and cookies" to { showStorage() },
            "Scrape this page..." to { showScrapeMenu() },
            "Structured data (schema.org, JSON-LD, OG)" to { showStructuredData() },
            "Save this page..." to { showSaveMenu() },
            "Download full site (ZIP)..." to { showSiteDownload() },
            "User agent..." to { showUserAgentMenu() },
            ((if (storage.javascriptEnabled) "✓ " else "") + "JavaScript enabled") to { toggleJs() },
            ((if (storage.remoteDebugging) "✓ " else "") + "Remote debugging (chrome://inspect)") to { toggleRemoteDebugging() },
            "Clear site storage" to { clearSiteStorage() },
            "In-page DevTools (Eruda)" to { injectEruda() }
        )
        AlertDialog.Builder(activity)
            .setTitle("Developer tools")
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .setNegativeButton("Close", null)
            .show()
    }

    fun onNavigation() {
        inspecting = false
    }

    // ---------------------------------------------------------------- source

    private fun fetchSource(cb: (String?, String?) -> Unit) {
        val tab = tabProvider() ?: return
        val wv = tab.webView ?: return
        val url = tab.url
        if (!url.startsWith("http")) {
            cb(null, "Only http and https pages have a network source")
            return
        }
        val ua = wv.settings.userAgentString ?: ""
        val cookie = CookieManager.getInstance().getCookie(url)
        toast("Fetching source...")
        Thread {
            try {
                val r = HttpFetch.request(url, ua, cookie)
                val text = HttpFetch.decode(r)
                activity.runOnUiThread { cb(text, null) }
            } catch (e: Exception) {
                activity.runOnUiThread { cb(null, "Fetch failed: ${e.message}") }
            }
        }.start()
    }

    private fun viewSource() {
        fetchSource { text, err ->
            if (text != null) showTextViewer("Source", text, "source.html", true)
            else {
                toast(err ?: "No source")
                viewRendered()
            }
        }
    }

    private fun viewRendered() {
        runJs(Js.RENDERED) { html ->
            if (html == null) toast("Could not read the page (is JavaScript enabled?)")
            else showTextViewer("Rendered DOM", html, "dom.html", true)
        }
    }

    // ---------------------------------------------------------------- console

    private fun showConsole() {
        val tab = tabProvider() ?: return
        val tv = TextView(activity).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val scroll = ScrollView(activity)
        scroll.addView(tv)
        val input = EditText(activity).apply {
            hint = "JavaScript, for example document.title"
            typeface = Typeface.MONOSPACE
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = 4
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), 0)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (screenHeight() * 0.42).toInt()))
        root.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        fun refresh() {
            val text = tab.consoleLog.snapshot().joinToString("\n") { it.format() }
            tv.text = text.ifEmpty { "No console output yet." }
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Console")
            .setView(root)
            .setPositiveButton("Run", null)
            .setNeutralButton("Clear", null)
            .setNegativeButton("Close", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text.toString().trim()
                if (code.isNotEmpty()) {
                    tab.consoleLog.add(ConsoleEntry(System.currentTimeMillis(), "INPUT", code, ""))
                    runJs(Js.evalWrapper(code)) { res ->
                        val out = res ?: "(no result; JavaScript may be disabled)"
                        tab.consoleLog.add(ConsoleEntry(System.currentTimeMillis(), "RESULT", out, ""))
                        refresh()
                    }
                    input.setText("")
                    refresh()
                }
            }
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                tab.consoleLog.clear()
                refresh()
            }
        }
        dialog.show()
        refresh()
    }

    // ---------------------------------------------------------------- network

    private fun showNetwork() {
        val tab = tabProvider() ?: return
        runJs(Js.PERF) { perfJson ->
            val perf = HashMap<String, PerfRow>()
            try {
                if (perfJson != null) {
                    val arr = JSONArray(perfJson)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        perf[o.optString("n")] = PerfRow(o.optInt("st"), o.optLong("d"), o.optLong("s"), o.optString("t"))
                    }
                }
            } catch (ignored: Exception) {
            }
            val entries = tab.netLog.snapshot()
            val lines = ArrayList<String>()
            val json = JSONArray()
            var blocked = 0
            var bytes = 0L
            for (e in entries) {
                val p = perf[e.url]
                val status = when {
                    e.blocked -> "BLOCKED"
                    p != null && p.status > 0 -> p.status.toString()
                    else -> "-"
                }
                if (e.blocked) blocked++
                if (p != null) bytes += p.size
                val type = p?.type ?: if (e.isMainFrame) "document" else ""
                lines.add("$status  ${e.method}  ${fmtSize(p?.size ?: 0L)}  ${p?.duration ?: 0L}ms  $type  ${e.url}")
                val hdrs = JSONObject()
                for ((k, v) in e.headers) hdrs.put(k, v)
                val o = JSONObject()
                o.put("time", e.time)
                o.put("method", e.method)
                o.put("url", e.url)
                o.put("mainFrame", e.isMainFrame)
                o.put("blocked", e.blocked)
                o.put("status", p?.status ?: 0)
                o.put("durationMs", p?.duration ?: 0L)
                o.put("transferSize", p?.size ?: 0L)
                o.put("requestHeaders", hdrs)
                json.put(o)
            }
            val header = "Requests: ${entries.size}   Blocked: $blocked   Transferred: ${fmtSize(bytes)}\n" +
                "Columns: status, method, size, time, type, URL. Use the filter box.\n\n"
            showTextViewer(
                "Network", header + lines.joinToString("\n"), "network.json",
                filterable = true, saveContent = json.toString(2).replace("\\/", "/")
            )
        }
    }

    // ---------------------------------------------------------------- inspect

    private fun startInspect() {
        val wv = tabProvider()?.webView ?: return
        wv.evaluateJavascript(Js.INSPECT_START, null)
        inspecting = true
        toast("Tap any element on the page")
        var polls = 0
        val poll = object : Runnable {
            override fun run() {
                if (!inspecting) return
                polls++
                if (polls > 150) {
                    stopInspect()
                    return
                }
                val current = tabProvider()?.webView
                if (current == null) {
                    inspecting = false
                    return
                }
                current.evaluateJavascript(Js.INSPECT_POLL) { raw ->
                    val s = decodeJs(raw)
                    if (!s.isNullOrEmpty()) {
                        inspecting = false
                        showInspectResult(s)
                    } else {
                        handler.postDelayed(this, 400)
                    }
                }
            }
        }
        handler.postDelayed(poll, 400)
    }

    private fun stopInspect() {
        inspecting = false
        tabProvider()?.webView?.evaluateJavascript(Js.INSPECT_STOP, null)
    }

    private fun showInspectResult(json: String) {
        val o = try { JSONObject(json) } catch (ignored: Exception) { return }
        val sb = StringBuilder()
        sb.append("<${o.optString("tag")}>")
        if (o.optString("id").isNotEmpty()) sb.append("  id=${o.optString("id")}")
        sb.append("\n\nSelector:\n${o.optString("selector")}\n\nSize: ${o.optString("size")}\n")
        val attrs = o.optJSONArray("attributes")
        if (attrs != null && attrs.length() > 0) {
            sb.append("\nAttributes:\n")
            for (i in 0 until attrs.length()) sb.append("  ${attrs.optString(i)}\n")
        }
        val st = o.optJSONObject("styles")
        if (st != null) {
            sb.append("\nComputed styles:\n")
            val keys = st.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                sb.append("  $k: ${st.optString(k)}\n")
            }
        }
        val text = o.optString("text")
        if (text.isNotEmpty()) sb.append("\nText:\n$text\n")
        sb.append("\nHTML:\n${o.optString("html")}")
        val selector = o.optString("selector")
        val html = o.optString("html")
        showTextViewer("Element", sb.toString(), "element.txt", false, null, "Copy selector") { copy(selector) }
    }

    // ---------------------------------------------------------------- info / storage

    private fun showPageInfo() {
        val tab = tabProvider() ?: return
        val wv = tab.webView ?: return
        val url = tab.url
        val ua = wv.settings.userAgentString ?: ""
        val cookie = CookieManager.getInstance().getCookie(url)
        Thread {
            var headers = "(only available for http and https pages)"
            if (url.startsWith("http")) {
                headers = try {
                    val r = HttpFetch.request(url, ua, cookie, "HEAD")
                    "HTTP ${r.code}   final URL: ${r.finalUrl}\n" +
                        r.headers.entries.joinToString("\n") { (k, v) -> "$k: ${v.joinToString(", ")}" }
                } catch (e: Exception) {
                    "Header request failed: ${e.message}"
                }
            }
            activity.runOnUiThread {
                runJs(Js.PAGE_INFO) { info ->
                    val body = if (info == null) "(page script unavailable)" else pretty(info)
                    showTextViewer(
                        "Page info",
                        "RESPONSE HEADERS (fresh HEAD request)\n$headers\n\nPAGE\n$body",
                        "page-info.txt"
                    )
                }
            }
        }.start()
    }

    private fun showStorage() {
        val tab = tabProvider() ?: return
        val cookies = CookieManager.getInstance().getCookie(tab.url)
        runJs(Js.STORAGE) { st ->
            val sb = StringBuilder("COOKIES\n")
            if (cookies.isNullOrEmpty()) sb.append("(none)\n")
            else cookies.split(";").forEach { sb.append("  ${it.trim()}\n") }
            sb.append("\nWEB STORAGE\n").append(if (st == null) "(unavailable)" else pretty(st))
            showTextViewer("Storage and cookies", sb.toString(), "storage.txt")
        }
    }

    private fun clearSiteStorage() {
        val tab = tabProvider() ?: return
        val cm = CookieManager.getInstance()
        cm.getCookie(tab.url)?.split(";")?.forEach { c ->
            val name = c.trim().substringBefore('=')
            if (name.isNotEmpty()) cm.setCookie(tab.url, "$name=; Max-Age=0; Path=/")
        }
        cm.flush()
        runJs("(function(){try{localStorage.clear();sessionStorage.clear();}catch(e){}return 'ok';})()") {
            toast("Cookies and web storage cleared for this site")
        }
    }

    // ---------------------------------------------------------------- scrape

    private fun showScrapeMenu() {
        val labels = arrayOf(
            "Links", "Images", "Headings", "Visible text", "Tables (CSV)",
            "Meta tags", "Email and phone links", "Scripts and stylesheets", "Custom CSS selector..."
        )
        AlertDialog.Builder(activity)
            .setTitle("Scrape this page")
            .setItems(labels) { _, i ->
                when (i) {
                    0 -> scrape(Js.LINKS, "links.json")
                    1 -> scrape(Js.IMAGES, "images.json")
                    2 -> scrape(Js.HEADINGS, "headings.json")
                    3 -> scrape(Js.TEXT, "text.txt")
                    4 -> scrape(Js.TABLES, "tables.csv", true)
                    5 -> scrape(Js.META, "meta.json")
                    6 -> scrape(Js.CONTACTS, "contacts.json")
                    7 -> scrape(Js.RESOURCES, "resources.json")
                    8 -> askSelector()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun scrape(js: String, fileName: String, csv: Boolean = false) {
        runJs(js) { res ->
            if (res == null) {
                toast("Nothing returned (is JavaScript enabled?)")
            } else {
                val text = if (csv) tablesToCsv(res) else pretty(res)
                showTextViewer("Scrape result", text, fileName, true)
            }
        }
    }

    private fun askSelector() {
        val et = EditText(activity).apply {
            hint = "selector@attribute, e.g. a.title@href"
            setSingleLine()
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        AlertDialog.Builder(activity)
            .setTitle("Custom CSS selector")
            .setMessage("Attribute defaults to text. Use @html for outer HTML, or @href, @src, @alt, any attribute.")
            .setView(et)
            .setPositiveButton("Run") { _, _ ->
                val raw = et.text.toString().trim()
                if (raw.isNotEmpty()) {
                    val at = raw.lastIndexOf('@')
                    val sel = if (at > 0) raw.substring(0, at).trim() else raw
                    val attr = if (at > 0) raw.substring(at + 1).trim().ifEmpty { "text" } else "text"
                    scrape(Js.selectorQuery(sel, attr), "selection.json")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun tablesToCsv(json: String): String {
        val sb = StringBuilder()
        try {
            val tables = JSONArray(json)
            if (tables.length() == 0) return "No tables found on this page."
            for (t in 0 until tables.length()) {
                if (tables.length() > 1) sb.append("# Table ${t + 1}\n")
                val rows = tables.getJSONArray(t)
                for (r in 0 until rows.length()) {
                    val cells = rows.getJSONArray(r)
                    val parts = ArrayList<String>()
                    for (c in 0 until cells.length()) parts.add(csvCell(cells.optString(c)))
                    sb.append(parts.joinToString(",")).append('\n')
                }
                sb.append('\n')
            }
        } catch (ignored: Exception) {
            return json
        }
        return sb.toString()
    }

    private fun csvCell(s: String): String {
        val clean = s.replace("\r", " ").replace("\n", " ")
        return if (clean.contains(',') || clean.contains('"')) "\"" + clean.replace("\"", "\"\"") + "\"" else clean
    }

    private fun showStructuredData() {
        runJs(Js.SCHEMA) { res ->
            if (res == null) toast("Nothing returned (is JavaScript enabled?)")
            else showTextViewer("Structured data", pretty(res), "structured-data.json", true)
        }
    }

    // ---------------------------------------------------------------- save page

    private fun showSaveMenu() {
        val labels = arrayOf("Page source (.html)", "Rendered DOM (.html)", "Web archive with assets (.mht)")
        AlertDialog.Builder(activity)
            .setTitle("Save this page")
            .setItems(labels) { _, i ->
                when (i) {
                    0 -> fetchSource { text, err ->
                        if (text != null) saveText("${hostName()}.html", text) else toast(err ?: "No source")
                    }
                    1 -> runJs(Js.RENDERED) { html ->
                        if (html != null) saveText("${hostName()}-rendered.html", html) else toast("Could not read the page")
                    }
                    2 -> saveArchive()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun saveArchive() {
        val wv = tabProvider()?.webView ?: return
        val file = File(activity.cacheDir, "page_${System.currentTimeMillis()}.mht")
        wv.saveWebArchive(file.absolutePath, false) { path ->
            if (path == null) toast("Could not create the archive")
            else saveFile("${hostName()}.mht", File(path), deleteAfter = true)
        }
    }

    // ---------------------------------------------------------------- full site

    private fun showSiteDownload() {
        val tab = tabProvider() ?: return
        if (!tab.url.startsWith("http")) {
            toast("Open a website first")
            return
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun numberField(hint: String, value: String): EditText {
            val e = EditText(activity)
            e.hint = hint
            e.setText(value)
            e.inputType = InputType.TYPE_CLASS_NUMBER
            box.addView(e)
            return e
        }
        val pages = numberField("Max pages (1 to 200)", "30")
        val depth = numberField("Max link depth (0 to 6)", "2")
        val external = CheckBox(activity).apply { text = "Include assets from other hosts (CDNs)"; isChecked = true }
        val schema = CheckBox(activity).apply { text = "Also export structured data (JSON-LD, OG)"; isChecked = true }
        box.addView(external)
        box.addView(schema)
        box.addView(TextView(activity).apply {
            text = "Respects robots.txt and stays on this site. Only copy sites you have the right to copy. " +
                "Pages built with JavaScript are saved as served; use Save this page > Web archive for those."
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
        })
        AlertDialog.Builder(activity)
            .setTitle("Download full site")
            .setView(box)
            .setPositiveButton("Start") { _, _ ->
                startCrawl(
                    tab.url,
                    (pages.text.toString().toIntOrNull() ?: 30).coerceIn(1, 200),
                    (depth.text.toString().toIntOrNull() ?: 2).coerceIn(0, 6),
                    external.isChecked,
                    schema.isChecked
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startCrawl(url: String, maxPages: Int, maxDepth: Int, external: Boolean, schema: Boolean) {
        val wv = tabProvider()?.webView ?: return
        val ua = wv.settings.userAgentString ?: ""
        val cookie = CookieManager.getInstance().getCookie(url)
        val work = File(activity.cacheDir, "crawl")
        work.deleteRecursively()
        work.mkdirs()
        val host = try { URL(url).host } catch (ignored: Exception) { "site" }

        val tvp = TextView(activity).apply {
            text = "Starting..."
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        val crawler = SiteCrawler(
            CrawlOptions(url, maxPages, maxDepth, external, schema, ua, cookie), work
        ) { msg -> activity.runOnUiThread { tvp.text = msg } }

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Downloading site")
            .setView(tvp)
            .setCancelable(false)
            .setNegativeButton("Stop and save what we have", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener {
                crawler.cancelled = true
                tvp.text = "Stopping..."
            }
        }
        dialog.show()
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        Thread {
            val summary = crawler.run()
            activity.runOnUiThread {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (!activity.isFinishing && !activity.isDestroyed) {
                    dialog.dismiss()
                    showCrawlResult(summary, host)
                }
            }
        }.start()
    }

    private fun showCrawlResult(s: CrawlSummary, host: String) {
        val sb = StringBuilder()
        sb.append("Pages: ${s.pages}\nFiles: ${s.files}\nSize: ${fmtSize(s.bytes)}\nFailed: ${s.failures}\n")
        if (s.cancelled) sb.append("\nStopped early. This is a partial copy.\n")
        if (s.error != null) sb.append("\nError: ${s.error}\n")
        if (s.failureSamples.isNotEmpty()) sb.append("\nFirst failures:\n${s.failureSamples}\n")
        sb.append("\nOpen index.html from the ZIP to browse offline. _infitax_report.json lists every URL and its file.")
        val builder = AlertDialog.Builder(activity)
            .setTitle(if (s.zip != null) "Site downloaded" else "Download failed")
            .setMessage(sb.toString())
            .setNegativeButton("Close", null)
        val zip = s.zip
        if (zip != null) {
            builder.setPositiveButton("Save ZIP") { _, _ -> saveFile("$host-site.zip", zip) }
        }
        builder.show()
    }

    // ---------------------------------------------------------------- user agent, toggles

    private fun showUserAgentMenu() {
        val names = arrayOf("Default", "Android Chrome (Pixel)", "Desktop Chrome (Linux)", "iPhone Safari", "Custom...")
        val values = arrayOf(
            null,
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1",
            null
        )
        AlertDialog.Builder(activity)
            .setTitle("User agent")
            .setItems(names) { _, i ->
                if (i == 4) askCustomUserAgent()
                else {
                    storage.customUserAgent = values[i]
                    onSettingsChanged()
                    toast("User agent: ${names[i]}")
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun askCustomUserAgent() {
        val et = EditText(activity).apply {
            hint = "Mozilla/5.0 ..."
            setText(storage.customUserAgent ?: "")
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        AlertDialog.Builder(activity)
            .setTitle("Custom user agent")
            .setView(et)
            .setPositiveButton("Apply") { _, _ ->
                storage.customUserAgent = et.text.toString().trim().ifEmpty { null }
                onSettingsChanged()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun toggleJs() {
        storage.javascriptEnabled = !storage.javascriptEnabled
        onSettingsChanged()
        toast(if (storage.javascriptEnabled) "JavaScript on" else "JavaScript off")
    }

    private fun toggleRemoteDebugging() {
        storage.remoteDebugging = !storage.remoteDebugging
        WebView.setWebContentsDebuggingEnabled(storage.remoteDebugging)
        toast(
            if (storage.remoteDebugging) "On. Connect USB, then open chrome://inspect on your PC"
            else "Remote debugging off"
        )
    }

    private fun injectEruda() {
        runJs(Js.ERUDA) { toast("Loading Eruda from jsDelivr (needs internet; some sites block it)") }
    }

    // ---------------------------------------------------------------- shared helpers

    private fun showTextViewer(
        title: String,
        text: String,
        fileName: String?,
        filterable: Boolean = false,
        saveContent: String? = null,
        extraLabel: String? = null,
        extraAction: (() -> Unit)? = null
    ) {
        val lines = text.lines()
        val tv = TextView(activity).apply {
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val maxDisplay = 200_000
        fun render(filter: String) {
            val shown = if (filter.isBlank()) text else lines.filter { it.contains(filter, true) }.joinToString("\n")
            tv.text = if (shown.length > maxDisplay) {
                shown.take(maxDisplay) + "\n\n... truncated (${shown.length} characters). Use Save for everything."
            } else shown
        }
        render("")
        val scroll = ScrollView(activity)
        scroll.addView(tv)
        val root = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        if (filterable) {
            val et = EditText(activity).apply {
                hint = "Filter"
                setSingleLine()
                setPadding(dp(18), dp(10), dp(18), dp(10))
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                    override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        render(s?.toString() ?: "")
                    }
                })
            }
            root.addView(et)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (screenHeight() * 0.6).toInt()))

        val builder = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(root)
            .setNegativeButton("Close", null)
            .setNeutralButton(extraLabel ?: "Copy") { _, _ ->
                if (extraAction != null) extraAction() else copy(text)
            }
        if (fileName != null) {
            builder.setPositiveButton("Save") { _, _ -> saveText(fileName, saveContent ?: text) }
        }
        builder.show()
    }

    private fun runJs(js: String, cb: (String?) -> Unit) {
        val wv = tabProvider()?.webView
        if (wv == null) {
            cb(null)
            return
        }
        wv.evaluateJavascript(js) { raw -> cb(decodeJs(raw)) }
    }

    private fun decodeJs(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return try {
            val v = JSONTokener(raw).nextValue()
            if (v is String) v else v.toString()
        } catch (ignored: Exception) {
            raw
        }
    }

    private fun pretty(s: String): String {
        val t = s.trimStart()
        return try {
            when {
                t.startsWith("[") -> JSONArray(s).toString(2)
                t.startsWith("{") -> JSONObject(s).toString(2)
                else -> s
            }.replace("\\/", "/")
        } catch (ignored: Exception) {
            s
        }
    }

    private fun fmtSize(b: Long): String = when {
        b <= 0L -> "-"
        b < 1024L -> "${b}B"
        b < 1024L * 1024L -> String.format(Locale.US, "%.1fKB", b / 1024.0)
        else -> String.format(Locale.US, "%.1fMB", b / (1024.0 * 1024.0))
    }

    private fun hostName(): String {
        val u = tabProvider()?.url ?: return "page"
        return try { URL(u).host.ifEmpty { "page" } } catch (ignored: Exception) { "page" }
    }

    private fun copy(text: String) {
        try {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Infitax", text))
            toast("Copied")
        } catch (ignored: Exception) {
            toast("Too large to copy. Use Save instead.")
        }
    }

    private fun saveText(name: String, text: String) {
        pendingWriter = { out -> out.write(text.toByteArray(Charsets.UTF_8)) }
        saveLauncher.launch(name)
    }

    private fun saveFile(name: String, file: File, deleteAfter: Boolean = false) {
        pendingWriter = { out ->
            try {
                file.inputStream().use { it.copyTo(out) }
            } finally {
                if (deleteAfter) file.delete()
            }
        }
        saveLauncher.launch(name)
    }

    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    private fun screenHeight(): Int = activity.resources.displayMetrics.heightPixels
}
