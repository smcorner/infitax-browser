package com.infitax.browser.devtools

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset

object HttpFetch {
    class Result(
        val code: Int,
        val finalUrl: String,
        val contentType: String,
        val headers: Map<String, List<String>>,
        val bytes: ByteArray,
        val truncated: Boolean
    )

    fun request(
        url: String,
        userAgent: String,
        cookie: String?,
        method: String = "GET",
        maxBytes: Long = 25L * 1024 * 1024
    ): Result {
        var current = url
        var redirects = 0
        while (true) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 25000
            conn.requestMethod = method
            if (userAgent.isNotEmpty()) conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", "*/*")
            if (!cookie.isNullOrEmpty()) conn.setRequestProperty("Cookie", cookie)
            try {
                val code = conn.responseCode
                if (code in 300..399 && redirects < 8) {
                    val loc = conn.getHeaderField("Location")
                    if (loc != null) {
                        current = URL(URL(current), loc).toString()
                        redirects++
                        continue
                    }
                }
                val hdrs = LinkedHashMap<String, List<String>>()
                for ((k, v) in conn.headerFields) {
                    if (k != null) hdrs[k] = v
                }
                var truncated = false
                var bytes = ByteArray(0)
                if (method != "HEAD") {
                    val stream: InputStream? = if (code >= 400) conn.errorStream else conn.inputStream
                    if (stream != null) {
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        stream.use { s ->
                            while (true) {
                                val n = s.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                if (out.size() > maxBytes) {
                                    truncated = true
                                    break
                                }
                            }
                        }
                        bytes = out.toByteArray()
                    }
                }
                return Result(code, current, conn.contentType ?: "", hdrs, bytes, truncated)
            } finally {
                conn.disconnect()
            }
        }
    }

    fun decode(r: Result): String {
        val m = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(r.contentType)
        val cs: Charset = try {
            if (m != null) Charset.forName(m.groupValues[1]) else Charsets.UTF_8
        } catch (ignored: Exception) {
            Charsets.UTF_8
        }
        return String(r.bytes, cs)
    }
}
