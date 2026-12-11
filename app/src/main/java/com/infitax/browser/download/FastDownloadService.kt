package com.infitax.browser.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class FastDownloadService : Service() {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_FILENAME = "filename"
        const val EXTRA_MIME = "mime"
        const val EXTRA_UA = "ua"
        const val EXTRA_COOKIE = "cookie"
        private const val CHANNEL_ID = "infitax_fast_downloads"
        private const val NOTIF_BASE = 4100

        fun enqueue(
            context: Context,
            url: String,
            filename: String,
            mimeType: String,
            userAgent: String,
            cookie: String?
        ) {
            val intent = Intent(context, FastDownloadService::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_FILENAME, filename)
                putExtra(EXTRA_MIME, mimeType)
                putExtra(EXTRA_UA, userAgent)
                putExtra(EXTRA_COOKIE, cookie)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val pool = Executors.newFixedThreadPool(3)
    private val activeCount = AtomicInteger(0)
    private val nextId = AtomicInteger(1)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private lateinit var nm: NotificationManager

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Infitax High-Speed Downloads",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "InfitaxBrowser::FastDownload").apply {
            setReferenceCounted(false)
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm.createWifiLock(mode, "InfitaxBrowser::FastDownloadWifi").apply {
            setReferenceCounted(false)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val url = intent?.getStringExtra(EXTRA_URL) ?: return START_NOT_STICKY
        val filename = intent.getStringExtra(EXTRA_FILENAME) ?: "download.bin"
        val mime = intent.getStringExtra(EXTRA_MIME) ?: "application/octet-stream"
        val ua = intent.getStringExtra(EXTRA_UA) ?: ""
        val cookie = intent.getStringExtra(EXTRA_COOKIE)

        val notifId = NOTIF_BASE + nextId.getAndIncrement()
        val initial = buildNotif(filename, "Starting...", 0, true).build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(notifId, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(notifId, initial)
        }

        acquireLocks()
        activeCount.incrementAndGet()

        pool.execute {
            try {
                downloadFile(notifId, url, filename, mime, ua, cookie)
            } catch (e: Exception) {
                nm.notify(
                    notifId + 1000,
                    NotificationCompat.Builder(this, CHANNEL_ID)
                        .setSmallIcon(android.R.drawable.stat_sys_download_done)
                        .setContentTitle("Download failed: $filename")
                        .setContentText(e.message ?: "Error")
                        .build()
                )
            } finally {
                if (activeCount.decrementAndGet() <= 0) {
                    releaseLocks()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun downloadFile(
        notifId: Int,
        url: String,
        filename: String,
        mime: String,
        ua: String,
        cookie: String?
    ) {
        val probe = probeRemote(url, ua, cookie)
        val totalBytes = probe.first
        val supportsRanges = probe.second

        val tempFile = File(cacheDir, "dl_${System.currentTimeMillis()}_$filename")
        val downloaded = AtomicLong(0)
        val startMs = System.currentTimeMillis()

        try {
            if (supportsRanges && totalBytes >= 2L * 1024L * 1024L) {
                multiPartDownload(url, tempFile, totalBytes, ua, cookie, downloaded) {
                    updateProgress(notifId, filename, downloaded.get(), totalBytes, startMs)
                }
            } else {
                singleStreamDownload(url, tempFile, totalBytes, ua, cookie, downloaded) {
                    updateProgress(notifId, filename, downloaded.get(), totalBytes, startMs)
                }
            }

            publishToDownloads(tempFile, filename, mime)
            val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.1)
            val avgSpeed = fmtSpeed((downloaded.get() / elapsedSec).toLong())
            nm.notify(
                notifId + 1000,
                NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Downloaded $filename")
                    .setContentText("Saved to Downloads • Avg $avgSpeed")
                    .setAutoCancel(true)
                    .build()
            )
        } finally {
            tempFile.delete()
        }
    }

    private fun probeRemote(url: String, ua: String, cookie: String?): Pair<Long, Boolean> {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 10000
                readTimeout = 10000
                if (ua.isNotEmpty()) setRequestProperty("User-Agent", ua)
                if (!cookie.isNullOrEmpty()) setRequestProperty("Cookie", cookie)
            }
            val len = conn.contentLengthLong
            val ranges = conn.getHeaderField("Accept-Ranges")?.contains("bytes", true) == true
            conn.disconnect()
            len to ranges
        } catch (_: Exception) {
            -1L to false
        }
    }

    private fun multiPartDownload(
        url: String,
        dest: File,
        totalBytes: Long,
        ua: String,
        cookie: String?,
        downloaded: AtomicLong,
        onTick: () -> Unit
    ) {
        RandomAccessFile(dest, "rw").use { it.setLength(totalBytes) }
        val parts = 4
        val chunk = totalBytes / parts
        val workers = Executors.newFixedThreadPool(parts)
        val futures = ArrayList<Future<*>>()
        val lastTick = AtomicLong(0)

        try {
            for (i in 0 until parts) {
                val start = i * chunk
                val end = if (i == parts - 1) totalBytes - 1 else (start + chunk - 1)
                futures.add(workers.submit {
                    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15000
                        readTimeout = 30000
                        if (ua.isNotEmpty()) setRequestProperty("User-Agent", ua)
                        if (!cookie.isNullOrEmpty()) setRequestProperty("Cookie", cookie)
                        setRequestProperty("Range", "bytes=$start-$end")
                    }
                    conn.inputStream.use { input ->
                        RandomAccessFile(dest, "rw").use { raf ->
                            raf.seek(start)
                            val buf = ByteArray(256 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                raf.write(buf, 0, n)
                                downloaded.addAndGet(n.toLong())
                                val now = System.currentTimeMillis()
                                val prev = lastTick.get()
                                if (now - prev > 400 && lastTick.compareAndSet(prev, now)) {
                                    onTick()
                                }
                            }
                        }
                    }
                    conn.disconnect()
                })
            }
            for (f in futures) f.get()
        } finally {
            workers.shutdownNow()
        }
    }

    private fun singleStreamDownload(
        url: String,
        dest: File,
        totalBytes: Long,
        ua: String,
        cookie: String?,
        downloaded: AtomicLong,
        onTick: () -> Unit
    ) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            if (ua.isNotEmpty()) setRequestProperty("User-Agent", ua)
            if (!cookie.isNullOrEmpty()) setRequestProperty("Cookie", cookie)
        }
        var lastTick = 0L
        conn.inputStream.use { input ->
            dest.outputStream().buffered(256 * 1024).use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    downloaded.addAndGet(n.toLong())
                    val now = System.currentTimeMillis()
                    if (now - lastTick > 400) {
                        lastTick = now
                        onTick()
                    }
                }
            }
        }
        conn.disconnect()
        if (totalBytes > 0) onTick()
    }

    private fun publishToDownloads(src: File, filename: String, mime: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, filename)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            resolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { it.copyTo(out, 256 * 1024) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            val outFile = File(dir, filename)
            src.inputStream().use { inp ->
                outFile.outputStream().use { out -> inp.copyTo(out, 256 * 1024) }
            }
        }
    }

    private fun updateProgress(notifId: Int, filename: String, done: Long, total: Long, startMs: Long) {
        val sec = ((System.currentTimeMillis() - startMs) / 1000.0).coerceAtLeast(0.2)
        val speed = fmtSpeed((done / sec).toLong())
        val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else 0
        val sub = if (total > 0) "$pct% • $speed" else "${fmtSize(done)} • $speed"
        nm.notify(notifId, buildNotif(filename, sub, pct, total <= 0).build())
    }

    private fun buildNotif(title: String, text: String, progress: Int, indeterminate: Boolean) =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)

    private fun fmtSpeed(bytesPerSec: Long): String = "${fmtSize(bytesPerSec)}/s"

    private fun fmtSize(b: Long): String = when {
        b < 1024L -> "${b}B"
        b < 1024L * 1024L -> String.format(Locale.US, "%.1fKB", b / 1024.0)
        else -> String.format(Locale.US, "%.2fMB", b / (1024.0 * 1024.0))
    }

    private fun acquireLocks() {
        if (wakeLock?.isHeld == false) wakeLock?.acquire(60 * 60 * 1000L)
        if (wifiLock?.isHeld == false) wifiLock?.acquire()
    }

    private fun releaseLocks() {
        if (wakeLock?.isHeld == true) wakeLock?.release()
        if (wifiLock?.isHeld == true) wifiLock?.release()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseLocks()
        pool.shutdownNow()
        super.onDestroy()
    }
}
