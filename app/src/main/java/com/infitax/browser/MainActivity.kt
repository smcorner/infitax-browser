package com.infitax.browser

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.infitax.browser.ai.LocalPageAi
import com.infitax.browser.databinding.ActivityMainBinding
import com.infitax.browser.devtools.ConsoleEntry
import com.infitax.browser.devtools.DevTools
import com.infitax.browser.download.FastDownloadService
import com.infitax.browser.model.BrowserTab
import com.infitax.browser.rust.RustCore
import com.infitax.browser.storage.BrowserStorage
import org.json.JSONObject
import java.io.ByteArrayInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: BrowserStorage
    private lateinit var devTools: DevTools
    private lateinit var pageAi: LocalPageAi

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex = -1
    private var desktopMode = false

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        storage = BrowserStorage(this)
        WebView.setWebContentsDebuggingEnabled(storage.remoteDebugging)
        devTools = DevTools(this, storage, { currentTab() }, { applySettingsToAllTabs() })
        pageAi = LocalPageAi(this, storage) { currentTab() }

        requestNotificationPermissionIfNeeded()
        setupToolbar()
        setupFindBar()
        setupBackNavigation()

        val initialUrl = intent?.dataString ?: "about:infitax"
        createNewTab(initialUrl, isIncognito = false)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun setupToolbar() {
        binding.urlInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                navigateFromOmnibox(binding.urlInput.text.toString())
                true
            } else {
                false
            }
        }

        binding.btnAi.setOnClickListener { pageAi.show() }
        binding.btnShield.setOnClickListener { showShieldDialog() }
        binding.btnTabs.setOnClickListener { showTabSwitcher() }
        binding.btnHome.setOnClickListener { loadInActiveTab("about:infitax") }
        binding.btnMenu.setOnClickListener { showOverflowMenu(it) }

        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            currentWebView()?.canScrollVertically(-1) ?: false
        }
        binding.swipeRefresh.setOnRefreshListener {
            currentWebView()?.reload()
        }
    }

    private fun setupFindBar() {
        binding.btnFindPrev.setOnClickListener { currentWebView()?.findNext(false) }
        binding.btnFindNext.setOnClickListener { currentWebView()?.findNext(true) }
        binding.btnFindClose.setOnClickListener {
            currentWebView()?.clearMatches()
            binding.findBar.visibility = View.GONE
        }
        binding.findInput.setOnEditorActionListener { _, _, _ ->
            val query = binding.findInput.text.toString()
            if (query.isNotEmpty()) currentWebView()?.findAllAsync(query)
            true
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.findBar.visibility == View.VISIBLE) {
                    currentWebView()?.clearMatches()
                    binding.findBar.visibility = View.GONE
                    return
                }
                val wv = currentWebView()
                if (wv != null && wv.canGoBack()) {
                    wv.goBack()
                } else if (tabs.size > 1) {
                    closeTab(activeTabIndex)
                } else {
                    finish()
                }
            }
        })
    }

    private fun currentTab(): BrowserTab? = tabs.getOrNull(activeTabIndex)
    private fun currentWebView(): WebView? = currentTab()?.webView

    @SuppressLint("SetJavaScriptEnabled")
    private fun createNewTab(url: String, isIncognito: Boolean) {
        val wv = WebView(this).apply {
            settings.javaScriptEnabled = storage.javascriptEnabled
            settings.domStorageEnabled = !isIncognito
            settings.databaseEnabled = !isIncognito
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.cacheMode = if (isIncognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            if (WebViewFeature.isFeatureSupported(WebViewFeature.OFF_SCREEN_PRE_RASTER)) {
                WebSettingsCompat.setOffscreenPreRaster(settings, true)
            }
            applyDarkMode(this)
            applyDesktopMode(this)

            setDownloadListener { dlUrl, userAgent, contentDisposition, mimeType, _ ->
                startDownload(dlUrl, userAgent, contentDisposition, mimeType)
            }
        }

        val tab = BrowserTab(
            title = if (isIncognito) "Private Tab" else "New Tab",
            url = url,
            isIncognito = isIncognito,
            webView = wv
        )

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                binding.progressBar.progress = newProgress
                if (newProgress == 100) binding.swipeRefresh.isRefreshing = false
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null) {
                    val src = consoleMessage.sourceId()?.substringAfterLast('/') ?: ""
                    tab.consoleLog.add(
                        ConsoleEntry(
                            System.currentTimeMillis(),
                            consoleMessage.messageLevel().name,
                            consoleMessage.message() ?: "",
                            if (src.isNotEmpty()) "$src:${consoleMessage.lineNumber()}" else ""
                        )
                    )
                }
                return false
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    tab.title = title
                }
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                if (request == null) return super.shouldInterceptRequest(view, request)
                val reqUrl = request.url.toString()
                if (request.isForMainFrame) {
                    tab.netLog.clear()
                    tab.consoleLog.clear()
                }
                var blocked = false
                if (storage.adBlockEnabled && RustCore.isAvailable()) {
                    val pageHost = Uri.parse(tab.url).host ?: ""
                    blocked = RustCore.shouldBlockUrl(reqUrl, pageHost)
                }
                tab.netLog.add(
                    request.method ?: "GET", reqUrl, request.isForMainFrame, blocked,
                    request.requestHeaders ?: emptyMap()
                )
                if (blocked) {
                    tab.blockedOnPage.incrementAndGet()
                    runOnUiThread { updateShieldBadge() }
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url?.toString() ?: return false
                if (target.startsWith("http://") || target.startsWith("https://")) {
                    val clean = if (RustCore.isAvailable()) RustCore.stripTrackingParams(target) else target
                    if (clean != target) {
                        view?.loadUrl(clean)
                        return true
                    }
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                    true
                } catch (ignored: Exception) {
                    false
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                tab.blockedOnPage.set(0)
                devTools.onNavigation()
                if (url != null) {
                    tab.url = url
                    if (tab == currentTab()) {
                        binding.urlInput.setText(if (url == "about:infitax") "" else url)
                        updateShieldBadge()
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.swipeRefresh.isRefreshing = false
                if (url != null) {
                    tab.url = url
                    if (!tab.isIncognito) {
                        storage.addHistory(tab.title, url)
                    }
                }
            }
        }

        tabs.add(tab)
        switchToTab(tabs.size - 1)
        loadInActiveTab(url)
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        devTools.onNavigation()
        activeTabIndex = index
        val tab = tabs[index]
        binding.webContainer.removeAllViews()
        tab.webView?.let { binding.webContainer.addView(it) }
        binding.urlInput.setText(if (tab.url == "about:infitax") "" else tab.url)
        binding.btnTabs.text = tabs.size.toString()
        binding.incognitoBanner.visibility = if (tab.isIncognito) View.VISIBLE else View.GONE
        updateShieldBadge()
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val removed = tabs.removeAt(index)
        removed.webView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        if (tabs.isEmpty()) {
            createNewTab("about:infitax", false)
        } else {
            val next = (index - 1).coerceAtLeast(0)
            switchToTab(next)
        }
    }

    private fun navigateFromOmnibox(rawInput: String) {
        hideKeyboard()
        val resolved = if (RustCore.isAvailable()) {
            RustCore.resolveInputUrl(rawInput, storage.searchEngine, storage.httpsOnlyEnabled)
        } else {
            if (rawInput.startsWith("http")) rawInput else "https://duckduckgo.com/?q=$rawInput"
        }
        loadInActiveTab(resolved)
    }

    private fun loadInActiveTab(url: String) {
        val tab = currentTab() ?: return
        val wv = tab.webView ?: return
        tab.url = url
        if (url == "about:infitax") {
            binding.urlInput.setText("")
            wv.loadDataWithBaseURL("https://infitax.local/", buildStartPageHtml(tab.isIncognito), "text/html", "utf-8", null)
        } else {
            val clean = if (RustCore.isAvailable()) RustCore.stripTrackingParams(url) else url
            binding.urlInput.setText(clean)
            wv.loadUrl(clean)
        }
    }

    private fun updateShieldBadge() {
        val count = currentTab()?.blockedOnPage?.get() ?: 0
        binding.btnShield.text = if (count > 0) "🛡 $count" else "🛡"
    }

    private fun showShieldDialog() {
        val statsText = if (RustCore.isAvailable()) {
            val obj = JSONObject(RustCore.getStatsJson())
            "Engine: ${obj.optString("engine")}\n" +
                "Arch: ${obj.optString("arch")}\n" +
                "Blocked This Page: ${currentTab()?.blockedOnPage?.get() ?: 0}\n" +
                "Total Blocked: ${obj.optLong("blocked")}\n" +
                "Tracking Params Stripped: ${obj.optLong("stripped")}"
        } else {
            "Rust core initializing..."
        }
        AlertDialog.Builder(this)
            .setTitle("Infitax Rust Shield")
            .setMessage(statsText)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun showTabSwitcher() {
        val items = tabs.mapIndexed { idx, t ->
            val prefix = if (t.isIncognito) "[Private] " else ""
            val active = if (idx == activeTabIndex) "● " else ""
            "$active$prefix${t.title}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Tabs (${tabs.size})")
            .setItems(items) { _, which -> switchToTab(which) }
            .setPositiveButton("+ New Tab") { _, _ -> createNewTab("about:infitax", false) }
            .setNeutralButton("+ Private") { _, _ -> createNewTab("about:infitax", true) }
            .setNegativeButton("Close Current") { _, _ -> closeTab(activeTabIndex) }
            .show()
    }

    private fun showOverflowMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val url = currentTab()?.url ?: ""
        val bookmarked = storage.isBookmarked(url)
        popup.menu.add(0, 14, 0, "✨ Page AI (Describe / Ask / Generate)")
        popup.menu.add(0, 1, 1, if (bookmarked) "Remove Bookmark" else "Add Bookmark")
        popup.menu.add(0, 2, 2, "Bookmarks")
        popup.menu.add(0, 3, 3, "History")
        popup.menu.add(0, 4, 4, "Reader Mode")
        popup.menu.add(0, 5, 5, "Find in Page")
        popup.menu.add(0, 6, 6, if (desktopMode) "✓ Desktop Site" else "Desktop Site")
        popup.menu.add(0, 7, 7, if (storage.adBlockEnabled) "✓ Rust Ad Blocker" else "Rust Ad Blocker")
        popup.menu.add(0, 8, 8, if (storage.httpsOnlyEnabled) "✓ HTTPS-Only" else "HTTPS-Only")
        popup.menu.add(0, 9, 9, if (storage.forceDarkEnabled) "✓ Force Dark Web" else "Force Dark Web")
        popup.menu.add(0, 10, 10, "Search Engine (${storage.searchEngine})")
        popup.menu.add(0, 11, 11, "Share Clean Link")
        popup.menu.add(0, 12, 12, "Clear Browsing Data")
        popup.menu.add(0, 13, 13, "Developer tools")

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    val added = storage.toggleBookmark(currentTab()?.title ?: url, url)
                    Toast.makeText(this, if (added) "Bookmarked" else "Bookmark removed", Toast.LENGTH_SHORT).show()
                }
                2 -> showBookmarksDialog()
                3 -> showHistoryDialog()
                4 -> activateReaderMode()
                5 -> {
                    binding.findBar.visibility = View.VISIBLE
                    binding.findInput.requestFocus()
                }
                6 -> {
                    desktopMode = !desktopMode
                    currentWebView()?.let { applyDesktopMode(it); it.reload() }
                }
                7 -> {
                    storage.adBlockEnabled = !storage.adBlockEnabled
                    currentWebView()?.reload()
                }
                8 -> storage.httpsOnlyEnabled = !storage.httpsOnlyEnabled
                9 -> {
                    storage.forceDarkEnabled = !storage.forceDarkEnabled
                    currentWebView()?.let { applyDarkMode(it) }
                }
                10 -> showSearchEngineDialog()
                11 -> shareCleanUrl()
                12 -> clearBrowsingData()
                13 -> devTools.show()
                14 -> pageAi.show()
            }
            true
        }
        popup.show()
    }

    private fun activateReaderMode() {
        val js = """
            (function(){
              var art = document.querySelector('article') || document.querySelector('main') || document.body;
              var txt = art.innerText || '';
              document.head.innerHTML = '<meta name="viewport" content="width=device-width,initial-scale=1"><style>body{font-family:Georgia,serif;max-width:680px;margin:24px auto;padding:0 18px;line-height:1.7;font-size:18px;background:#faf8f5;color:#1f2328;}h1{font-size:26px;line-height:1.3;}</style>';
              document.body.innerHTML = '<h1>' + document.title + '</h1>' + txt.split('\n').filter(Boolean).map(p => '<p>' + p + '</p>').join('');
            })();
        """.trimIndent()
        currentWebView()?.evaluateJavascript(js, null)
    }

    private fun showBookmarksDialog() {
        val list = storage.getBookmarks()
        if (list.isEmpty()) {
            Toast.makeText(this, "No bookmarks yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = list.map { "${it.title}\n${it.url}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Bookmarks")
            .setItems(labels) { _, i -> loadInActiveTab(list[i].url) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showHistoryDialog() {
        val list = storage.getHistory()
        if (list.isEmpty()) {
            Toast.makeText(this, "History is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = list.map { "${it.title}\n${it.url}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("History")
            .setItems(labels) { _, i -> loadInActiveTab(list[i].url) }
            .setNeutralButton("Clear") { _, _ ->
                storage.clearHistory()
                Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSearchEngineDialog() {
        val engines = arrayOf("duckduckgo", "google", "brave", "startpage")
        val current = engines.indexOf(storage.searchEngine).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Default Search Engine")
            .setSingleChoiceItems(engines, current) { d, which ->
                storage.searchEngine = engines[which]
                d.dismiss()
            }
            .show()
    }

    private fun shareCleanUrl() {
        val raw = currentTab()?.url ?: return
        val clean = if (RustCore.isAvailable()) RustCore.stripTrackingParams(raw) else raw
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("URL", clean))
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, clean)
        }
        startActivity(Intent.createChooser(share, "Share Clean Link"))
    }

    private fun clearBrowsingData() {
        currentWebView()?.clearCache(true)
        CookieManager.getInstance().removeAllCookies(null)
        storage.clearHistory()
        Toast.makeText(this, "Cache, cookies & history cleared", Toast.LENGTH_SHORT).show()
    }

    private fun applyDarkMode(wv: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, storage.forceDarkEnabled)
        }
    }

    private fun applyDesktopMode(wv: WebView) {
        val custom = storage.customUserAgent
        wv.settings.userAgentString = when {
            !custom.isNullOrBlank() -> custom
            desktopMode -> "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            else -> null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun applySettingsToAllTabs() {
        tabs.forEach { t ->
            t.webView?.let {
                it.settings.javaScriptEnabled = storage.javascriptEnabled
                applyDesktopMode(it)
            }
        }
        currentWebView()?.reload()
    }

    override fun onPause() {
        currentWebView()?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        currentWebView()?.onResume()
    }

    override fun onDestroy() {
        binding.webContainer.removeAllViews()
        tabs.forEach { it.webView?.destroy() }
        tabs.clear()
        super.onDestroy()
    }

    private fun startDownload(url: String, userAgent: String, contentDisposition: String, mimeType: String) {
        val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
        val cookie = CookieManager.getInstance().getCookie(url)
        FastDownloadService.enqueue(this, url, filename, mimeType, userAgent, cookie)
        Toast.makeText(this, "Fast background download started: $filename", Toast.LENGTH_SHORT).show()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.urlInput.windowToken, 0)
    }

    private fun buildStartPageHtml(incognito: Boolean): String {
        val modeLabel = if (incognito) "Private Incognito Session" else "Rust-Powered Fast Browser + Local AI"
        return """
        <!DOCTYPE html>
        <html>
        <head>
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <style>
            body{margin:0;font-family:system-ui,-apple-system,sans-serif;background:#0b1120;color:#e2e8f0;display:flex;flex-direction:column;align-items:center;justify-content:center;min-height:85vh;padding:24px;text-align:center;}
            .logo{font-size:32px;font-weight:800;letter-spacing:-0.5px;background:linear-gradient(135deg,#38bdf8,#818cf8);-webkit-background-clip:text;-webkit-text-fill-color:transparent;}
            .sub{color:#94a3b8;margin-top:6px;font-size:14px;}
            .grid{display:grid;grid-template-columns:repeat(2,1fr);gap:12px;width:100%;max-width:340px;margin-top:28px;}
            .card{background:#1e293b;border:1px solid #334155;border-radius:14px;padding:14px;color:#f1f5f9;text-decoration:none;font-weight:600;font-size:14px;}
          </style>
        </head>
        <body>
          <div class="logo">Infitax Browser</div>
          <div class="sub">$modeLabel</div>
          <div class="grid">
            <a class="card" href="https://duckduckgo.com">DuckDuckGo</a>
            <a class="card" href="https://www.google.com">Google</a>
            <a class="card" href="https://github.com">GitHub</a>
            <a class="card" href="https://news.ycombinator.com">Hacker News</a>
          </div>
        </body>
        </html>
        """.trimIndent()
    }
}
