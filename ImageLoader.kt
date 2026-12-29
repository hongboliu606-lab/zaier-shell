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
    private val pool = Executors.newFixedThreadPool(6)
    private val main = Handler(Looper.getMainLooper())

    /** 内存海报缓存占用(字节)。 */
    fun memoryCacheBytes(): Long = cache.size().toLong()

    /** 清空内存海报缓存(设置页清除缓存用)。 */
    fun clearMemoryCache() { cache.evictAll() }

    fun load(iv: ImageView, url: String?) {
        iv.setImageBitmap(null)
        iv.setBackgroundColor(Color.TRANSPARENT)
        if (url.isNullOrEmpty()) { iv.tag = null; return }
        var u = url.trim()
        if (u.startsWith("//")) u = "https:$u"
        iv.tag = u
        cache.get(u)?.let { iv.setImageBitmap(it); return }
        pool.execute {
            var bmp: Bitmap? = null
            for (attempt in 0..1) {
                try {
                    val bytes = if (u.startsWith("data:")) {
                        Base64.decode(u.substringAfter("base64,", ""), Base64.DEFAULT)
                    } else fetch(u)
                    if (bytes.isNotEmpty()) {
                        bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                } catch (e: Exception) { bmp = null }
                if (bmp != null) break
                try { Thread.sleep(400) } catch (e: Exception) { }
            }
            val b = bmp
            if (b != null) {
                cache.put(u, b)
                main.post { if (iv.tag == u) iv.setImageBitmap(b) }
            }
        }
    }

    private fun fetch(u: String): ByteArray {
        val conn = URL(u).openConnection() as HttpURLConnection
        conn.connectTimeout = 12000
        conn.readTimeout = 15000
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
