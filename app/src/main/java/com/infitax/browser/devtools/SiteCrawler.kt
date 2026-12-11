package com.infitax.browser.devtools

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import java.io.File
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CrawlOptions(
    val startUrl: String,
    val maxPages: Int,
    val maxDepth: Int,
    val includeExternalAssets: Boolean,
    val collectSchema: Boolean,
    val userAgent: String,
    val cookie: String?
)

class CrawlSummary(
    val pages: Int,
    val files: Int,
    val bytes: Long,
    val failures: Int,
    val failureSamples: String,
    val zip: File?,
    val cancelled: Boolean,
    val error: String?
)

/**
 * Same-site crawler that saves pages and their assets, rewrites links to relative paths
 * so the copy opens offline, and zips the result. Respects robots.txt.
 */
class SiteCrawler(
    private val opts: CrawlOptions,
    private val workDir: File,
    private val progress: (String) -> Unit
) {
    @Volatile
    var cancelled = false

    private val root = File(workDir, "site")
    private val startHost = bare(URL(opts.startUrl).host)
    private val urlToPath = HashMap<String, String>()
    private val usedPaths = HashSet<String>()
    private val pageUrlByPath = LinkedHashMap<String, String>()
    private val pageHtmlByPath = HashMap<String, String>()
    private val cssUrlByPath = LinkedHashMap<String, String>()
    private val failures = ArrayList<String>()
    private val schemaItems = JSONArray()
    private val robots = ArrayList<Pair<Boolean, String>>()
    private val assetQueue = ArrayDeque<String>()
    private val assetSeen = HashSet<String>()
    private var totalBytes = 0L
    private var fileCount = 0
    private var pageCount = 0

    private val cssUrlRe = Regex("""url\(\s*(['"]?)([^'")]+)\1\s*\)""")
    private val cssImportRe = Regex("""@import\s+(['"])([^'"]+)\1""")

    companion object {
        private const val MAX_FILES = 1500
        private const val MAX_BYTES = 250L * 1024 * 1024
        private fun bare(host: String) = host.lowercase().removePrefix("www.")
    }

    fun run(): CrawlSummary {
        var error: String? = null
        var zip: File? = null
        try {
            root.mkdirs()
            loadRobots()
            crawlPages()
            crawlAssets()
            progress("Rewriting links for offline use...")
            rewriteAll()
            writeExtras()
            progress("Creating ZIP...")
            zip = zipRoot()
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            root.deleteRecursively()
        }
        val samples = failures.take(12).joinToString("\n")
        return CrawlSummary(pageCount, fileCount, totalBytes, failures.size, samples, zip, cancelled, error)
    }

    private fun crawlPages() {
        val start = norm(opts.startUrl)
        val queue = ArrayDeque<Pair<String, Int>>()
        val seen = HashSet<String>()
        queue.add(start to 0)
        seen.add(start)
        while (queue.isNotEmpty() && pageCount < opts.maxPages && !cancelled && budgetLeft()) {
            val (url, depth) = queue.removeFirst()
            if (!robotsAllowed(url)) {
                failures.add("$url - blocked by robots.txt")
                continue
            }
            progress("Page ${pageCount + 1} of up to ${opts.maxPages}\n$url\nFiles: $fileCount")
            val saved = fetchAndSave(url) ?: continue
            val path = saved.first
            val r = saved.second
            if (r.contentType.contains("html", true)) {
                pageCount++
                val finalUrl = norm(r.finalUrl)
                val html = HttpFetch.decode(r)
                pageUrlByPath[path] = finalUrl
                pageHtmlByPath[path] = html
                val doc = Jsoup.parse(html, finalUrl)
                collectAssets(doc, finalUrl)
                if (opts.collectSchema) collectSchema(doc, finalUrl)
                if (depth < opts.maxDepth) {
                    for (a in doc.select("a[href], area[href]")) {
                        val link = norm(a.absUrl("href"))
                        if (link.isNotEmpty() && isHttp(link) && sameHost(link) && seen.add(link)) {
                            queue.add(link to (depth + 1))
                        }
                    }
                }
                Thread.sleep(80)
            }
        }
    }

    private fun crawlAssets() {
        while (assetQueue.isNotEmpty() && !cancelled && budgetLeft()) {
            val url = assetQueue.removeFirst()
            if (urlToPath.containsKey(url)) continue
            progress("Assets\n$url\nFiles: $fileCount")
            val saved = fetchAndSave(url) ?: continue
            val path = saved.first
            val r = saved.second
            if (r.contentType.contains("css", true) || path.endsWith(".css", true)) {
                val base = norm(r.finalUrl)
                cssUrlByPath[path] = base
                for (ref in cssRefs(String(r.bytes, Charsets.UTF_8), base)) queueAsset(ref)
            }
        }
    }

    private fun budgetLeft() = fileCount < MAX_FILES && totalBytes < MAX_BYTES

    private fun fetchAndSave(url: String): Pair<String, HttpFetch.Result>? {
        if (cancelled) return null
        val r = try {
            HttpFetch.request(url, opts.userAgent, if (sameHost(url)) opts.cookie else null)
        } catch (e: Exception) {
            failures.add("$url - ${e.message}")
            return null
        }
        if (r.code !in 200..299) {
            failures.add("$url - HTTP ${r.code}")
            return null
        }
        if (r.truncated) {
            failures.add("$url - skipped, file larger than 25 MB")
            return null
        }
        val finalUrl = norm(r.finalUrl)
        val path = urlToPath[finalUrl] ?: assignPath(finalUrl, r.contentType)
        urlToPath[url] = path
        try {
            val f = File(root, path)
            f.parentFile?.mkdirs()
            f.writeBytes(r.bytes)
        } catch (e: Exception) {
            failures.add("$url - could not write file: ${e.message}")
            return null
        }
        totalBytes += r.bytes.size
        fileCount++
        return path to r
    }

    private fun assignPath(url: String, contentType: String): String {
        urlToPath[url]?.let { return it }
        val u = URL(url)
        var p = u.path.ifEmpty { "/" }
        p = p.replace(Regex("[^A-Za-z0-9._\\-/]"), "_")
        if (p.endsWith("/")) p += "index"
        val isHtml = contentType.contains("html", true)
        val last = p.substringAfterLast('/')
        if (isHtml && !(last.endsWith(".html", true) || last.endsWith(".htm", true))) p += ".html"
        val query = u.query
        if (!query.isNullOrEmpty()) {
            val h = Integer.toHexString(query.hashCode())
            val dot = p.lastIndexOf('.')
            p = if (dot > p.lastIndexOf('/')) p.substring(0, dot) + "_q" + h + p.substring(dot) else p + "_q" + h
        }
        if (!sameHost(url)) p = "/_external/" + u.host + p
        p = p.trimStart('/')
        var candidate = p
        var n = 1
        while (!usedPaths.add(candidate.lowercase())) {
            val dot = p.lastIndexOf('.')
            candidate = if (dot > p.lastIndexOf('/')) p.substring(0, dot) + "_" + n + p.substring(dot) else p + "_" + n
            n++
        }
        urlToPath[url] = candidate
        return candidate
    }

    private fun queueAsset(raw: String) {
        val n = norm(raw)
        if (n.isNotEmpty() && isHttp(n) && (opts.includeExternalAssets || sameHost(n)) && assetSeen.add(n)) {
            assetQueue.add(n)
        }
    }

    private fun collectAssets(doc: Document, base: String) {
        val relOk = Regex("stylesheet|icon|preload|prefetch|manifest|mask-icon", RegexOption.IGNORE_CASE)
        for (el in doc.select("link[href], script[src], img[src], source[src], video[src], video[poster], audio[src], track[src], embed[src], input[src]")) {
            if (el.tagName() == "link" && !relOk.containsMatchIn(el.attr("rel"))) continue
            for (attr in listOf("href", "src", "poster")) {
                if (el.hasAttr(attr)) queueAsset(el.absUrl(attr))
            }
        }
        for (el in doc.select("[srcset]")) {
            for (cand in el.attr("srcset").split(",")) {
                val u = cand.trim().substringBefore(' ')
                if (u.isNotEmpty()) resolve(base, u)?.let { queueAsset(it) }
            }
        }
        for (el in doc.select("[style]")) {
            for (ref in cssRefs(el.attr("style"), base)) queueAsset(ref)
        }
        for (st in doc.select("style")) {
            for (ref in cssRefs(st.data(), base)) queueAsset(ref)
        }
    }

    private fun collectSchema(doc: Document, url: String) {
        val entry = JSONObject()
        entry.put("url", url)
        entry.put("title", doc.title())
        val ld = JSONArray()
        for (s in doc.select("script[type='application/ld+json']")) {
            try {
                val t = s.data().trim()
                ld.put(if (t.startsWith("[")) JSONArray(t) else JSONObject(t))
            } catch (ignored: Exception) {
            }
        }
        val meta = JSONObject()
        for (m in doc.select("meta[property^='og:'], meta[name^='twitter:']")) {
            val key = m.attr("property").ifEmpty { m.attr("name") }
            meta.put(key, m.attr("content"))
        }
        entry.put("jsonld", ld)
        entry.put("meta", meta)
        schemaItems.put(entry)
    }

    private fun rewriteAll() {
        for ((path, pageUrl) in pageUrlByPath) {
            val html = pageHtmlByPath[path] ?: continue
            try {
                val doc = Jsoup.parse(html, pageUrl)
                for (el in doc.select("[href], [src], [poster]")) {
                    for (attr in listOf("href", "src", "poster")) {
                        if (!el.hasAttr(attr)) continue
                        val original = el.attr(attr)
                        val abs = norm(el.absUrl(attr))
                        val target = urlToPath[abs] ?: continue
                        val frag = if (original.contains('#')) "#" + original.substringAfter('#') else ""
                        el.attr(attr, relPath(path, target) + frag)
                    }
                    el.removeAttr("integrity")
                }
                for (el in doc.select("[srcset]")) {
                    val parts = el.attr("srcset").split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { cand ->
                        val u = cand.substringBefore(' ')
                        val d = cand.substringAfter(' ', "")
                        val t = resolve(pageUrl, u)?.let { urlToPath[norm(it)] }
                        (if (t != null) relPath(path, t) else u) + (if (d.isEmpty()) "" else " $d")
                    }
                    el.attr("srcset", parts.joinToString(", "))
                }
                for (el in doc.select("[style]")) {
                    el.attr("style", rewriteCss(el.attr("style"), pageUrl, path))
                }
                for (st in doc.select("style")) {
                    val css = rewriteCss(st.data(), pageUrl, path)
                    st.empty()
                    st.appendChild(DataNode(css))
                }
                doc.select("base").remove()
                doc.select("meta[http-equiv=Content-Security-Policy]").remove()
                doc.charset(Charsets.UTF_8)
                File(root, path).writeText(doc.outerHtml(), Charsets.UTF_8)
            } catch (e: Exception) {
                failures.add("$pageUrl - rewrite failed: ${e.message}")
            }
        }
        for ((path, cssUrl) in cssUrlByPath) {
            try {
                val f = File(root, path)
                f.writeText(rewriteCss(f.readText(Charsets.UTF_8), cssUrl, path), Charsets.UTF_8)
            } catch (e: Exception) {
                failures.add("$cssUrl - css rewrite failed: ${e.message}")
            }
        }
    }

    private fun rewriteCss(text: String, base: String, fromPath: String): String {
        var out = cssUrlRe.replace(text) { m ->
            val ref = m.groupValues[2].trim()
            val abs = if (ref.startsWith("data:", true) || ref.startsWith("#")) null else resolve(base, ref)?.let { norm(it) }
            val t = abs?.let { urlToPath[it] }
            if (t != null) "url(\"" + relPath(fromPath, t) + "\")" else m.value
        }
        out = cssImportRe.replace(out) { m ->
            val abs = resolve(base, m.groupValues[2].trim())?.let { norm(it) }
            val t = abs?.let { urlToPath[it] }
            if (t != null) "@import \"" + relPath(fromPath, t) + "\"" else m.value
        }
        return out
    }

    private fun cssRefs(text: String, base: String): List<String> {
        val out = ArrayList<String>()
        for (m in cssUrlRe.findAll(text)) {
            val ref = m.groupValues[2].trim()
            if (ref.startsWith("data:", true) || ref.startsWith("#")) continue
            resolve(base, ref)?.let { out.add(it) }
        }
        for (m in cssImportRe.findAll(text)) {
            resolve(base, m.groupValues[2].trim())?.let { out.add(it) }
        }
        return out
    }

    private fun writeExtras() {
        if (opts.collectSchema) {
            File(root, "_infitax_schema.json").writeText(schemaItems.toString(2).replace("\\/", "/"))
        }
        val report = JSONObject()
        report.put("startUrl", opts.startUrl)
        report.put("pages", pageCount)
        report.put("files", fileCount)
        report.put("bytes", totalBytes)
        report.put("cancelled", cancelled)
        val map = JSONObject()
        for ((u, p) in urlToPath) map.put(u, p)
        report.put("urlToFile", map)
        report.put("failures", JSONArray(failures))
        File(root, "_infitax_report.json").writeText(report.toString(2).replace("\\/", "/"))
    }

    private fun zipRoot(): File {
        val zip = File(workDir, "site.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            root.walkTopDown().filter { it.isFile }.forEach { f ->
                val name = f.relativeTo(root).path.replace(File.separatorChar, '/')
                z.putNextEntry(ZipEntry(name))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        return zip
    }

    private fun relPath(from: String, to: String): String {
        val f = from.split('/').dropLast(1)
        val t = to.split('/')
        var i = 0
        while (i < f.size && i < t.size - 1 && f[i] == t[i]) i++
        return "../".repeat(f.size - i) + t.drop(i).joinToString("/")
    }

    private fun resolve(base: String, rel: String): String? = try {
        URL(URL(base), rel).toString()
    } catch (ignored: Exception) {
        null
    }

    private fun norm(url: String): String = url.substringBefore('#').trim()

    private fun isHttp(url: String) = url.startsWith("http://", true) || url.startsWith("https://", true)

    private fun sameHost(url: String): Boolean = try {
        bare(URL(url).host) == startHost
    } catch (ignored: Exception) {
        false
    }

    private fun loadRobots() {
        try {
            val u = URL(opts.startUrl)
            val r = HttpFetch.request("${u.protocol}://${u.authority}/robots.txt", opts.userAgent, null, "GET", 512L * 1024)
            if (r.code !in 200..299) return
            var applies = false
            var lastWasAgent = false
            for (raw in String(r.bytes, Charsets.UTF_8).lines()) {
                val line = raw.substringBefore('#').trim()
                val idx = line.indexOf(':')
                if (idx < 0) continue
                val key = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                when (key) {
                    "user-agent" -> {
                        if (!lastWasAgent) applies = false
                        if (value == "*") applies = true
                        lastWasAgent = true
                    }
                    "disallow", "allow" -> {
                        lastWasAgent = false
                        if (applies && value.isNotEmpty() && !value.contains('*') && !value.contains('$')) {
                            robots.add((key == "allow") to value)
                        }
                    }
                    else -> lastWasAgent = false
                }
            }
        } catch (ignored: Exception) {
        }
    }

    private fun robotsAllowed(url: String): Boolean {
        if (robots.isEmpty()) return true
        return try {
            val u = URL(url)
            val target = u.path.ifEmpty { "/" } + (if (u.query != null) "?" + u.query else "")
            val best = robots.filter { target.startsWith(it.second) }.maxByOrNull { it.second.length }
            best?.first ?: true
        } catch (ignored: Exception) {
            true
        }
    }
}
