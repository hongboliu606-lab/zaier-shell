package com.zaier.shell

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import android.widget.ImageView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** 海报加载:内存缓存 + 线程池,支持直链/本地代理 URL/data:base64,失败留占位底色。 */
object ImageLoader {
    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(8) // 可见海报优先
    private val prefetchPool = Executors.newFixedThreadPool(3) // 预取低优先级,不抢可见图
    // 同一地址只下载一次:大图背景/小海报/预取经常撞同一张图,重复下载是卡顿大头
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String,
        MutableList<(Bitmap?) -> Unit>>()
    private val main = Handler(Looper.getMainLooper())

    /** 内存海报缓存占用(字节)。 */
    fun memoryCacheBytes(): Long = cache.size().toLong()

    /** 清空内存海报缓存(设置页清除缓存用)。 */
    fun clearMemoryCache() { cache.evictAll() }

    @Volatile private var diskDir: java.io.File? = null
    private fun diskFile(u: String): java.io.File? {
        val dir = diskDir ?: return null
        val name = java.security.MessageDigest.getInstance("MD5")
            .digest(u.toByteArray()).joinToString("") { "%02x".format(it) }
        return java.io.File(dir, name)
    }
    /** 各页 onCreate 调:海报磁盘缓存目录(重进/重启秒出图)。 */
    fun init(ctx: android.content.Context) {
        diskDir = java.io.File(ctx.cacheDir, "posters").apply { mkdirs() }
    }
    private val writeCount = java.util.concurrent.atomic.AtomicInteger(0)
    /** 海报落盘后偶尔压一次:封顶48MB,删最旧的,免得越攒越大。 */
    private fun maybeTrim() {
        if (writeCount.incrementAndGet() % 30 == 0)
            CacheTrim.trimDir(diskDir, CacheTrim.POSTER_CAP)
    }
    /** 预取一批海报进缓存(列表出来先把前几屏图拉好,低优先级不抢可见图)。 */
    fun prefetch(urls: List<String>) {
        for (raw in urls.take(30)) {
            var u = raw.trim(); if (u.startsWith("//")) u = "https:$u"
            if (u.isEmpty() || u.startsWith("data:") || cache.get(u) != null) continue
            requestBitmap(u, prefetchPool) { }
        }
    }

    /** 合并同地址并发请求:第一个真下载,后面的等结果一起回(主线程回调)。 */
    private fun requestBitmap(u: String,
                              exec: java.util.concurrent.ExecutorService,
                              cb: (Bitmap?) -> Unit) {
        cache.get(u)?.let { cb(it); return }
        val waiters = mutableListOf<(Bitmap?) -> Unit>()
        val existing = inFlight.putIfAbsent(u, waiters)
        if (existing != null) {
            synchronized(existing) { existing.add(cb) }
            // 若刚好已完成被移除,补一次缓存检查免得丢回调
            cache.get(u)?.let { bmp ->
                val mine = synchronized(existing) { existing.remove(cb) }
                if (mine) cb(bmp)
            }
            return
        }
        synchronized(waiters) { waiters.add(cb) }
        exec.execute {
            var bmp: Bitmap? = null
            for (attempt in 0..1) {
                try {
                    val bytes = if (u.startsWith("data:")) {
                        Base64.decode(u.substringAfter("base64,", ""), Base64.DEFAULT)
                    } else {
                        val f = diskFile(u)
                        if (attempt == 0 && f != null && f.exists() && f.length() > 0)
                            f.readBytes()
                        else fetch(u).also {
                            if (it.isNotEmpty()) try { f?.writeBytes(it); maybeTrim() }
                            catch (e: Exception) { } }
                    }
                    bmp = decode(bytes)
                } catch (e: Exception) { bmp = null }
                if (bmp != null) break
                try { Thread.sleep(150) } catch (e: Exception) { }
            }
            val b = bmp
            if (b != null) cache.put(u, b)
            val cbs = synchronized(waiters) { ArrayList(waiters) }
            inFlight.remove(u)
            main.post { cbs.forEach { it(b) } }
        }
    }

    /** 降采样解码:海报最宽540足够,解码快、占内存小。 */
    private fun decode(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 540) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    fun load(iv: ImageView, url: String?) {
        iv.setImageBitmap(null)
        iv.setBackgroundColor(Color.TRANSPARENT)
        if (url.isNullOrEmpty()) { iv.tag = null; return }
        var u = url.trim()
        if (u.startsWith("//")) u = "https:$u"
        iv.tag = u
        cache.get(u)?.let { iv.setImageBitmap(it); return }
        requestBitmap(u, pool) { b ->
            if (b != null && iv.tag == u) iv.setImageBitmap(b)
        }
    }

    /** 异步拿海报 Bitmap(大图主页背景交叉淡入用):命中缓存立即回,回调在主线程。 */
    fun loadAsync(url: String?, cb: (Bitmap?) -> Unit) {
        if (url.isNullOrEmpty()) { cb(null); return }
        var u = url.trim()
        if (u.startsWith("//")) u = "https:$u"
        cache.get(u)?.let { cb(it); return }
        requestBitmap(u, pool, cb)
    }

    private fun fetch(u: String): ByteArray {
        val conn = ShellProxy.openConnection(u)
        conn.connectTimeout = 8000
        conn.readTimeout = 10000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent",
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
        conn.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
        try {
            val origin = try {
                val parsed = URL(u); "${parsed.protocol}://${parsed.host}/"
            } catch (e: Exception) { "" }
            if (origin.isNotEmpty() && !u.contains("127.0.0.1"))
                conn.setRequestProperty("Referer", origin)
            if (conn.responseCode !in 200..299) return ByteArray(0)
            return conn.inputStream.readBytes()
        } finally { conn.disconnect() }
    }
}
