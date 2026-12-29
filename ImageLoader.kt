package com.zaier.shell

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.Executors

/** 海报加载:内存缓存 + 线程池,支持直链/本地代理 URL/data:base64。 */
object ImageLoader {
    private val cache = LruCache<String, Bitmap>(64 * 1024 * 1024)
    private val pool = Executors.newFixedThreadPool(6)
    private val main = Handler(Looper.getMainLooper())

    fun load(iv: ImageView, url: String?) {
        iv.setImageBitmap(null)
        if (url.isNullOrEmpty()) return
        val u = if (url.startsWith("//")) "https:$url" else url
        iv.tag = u
        cache.get(u)?.let { iv.setImageBitmap(it); return }
        pool.execute {
            var bmp: Bitmap? = null
            try {
                val bytes = if (u.startsWith("data:")) {
                    Base64.decode(u.substringAfter("base64,", ""), Base64.DEFAULT)
                } else {
                    SpiderManager.httpGetBytes(u, 12000)
                }
                bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (e: Exception) {
                bmp = null
            }
            val b = bmp
            if (b != null) {
                cache.put(u, b)
                main.post { if (iv.tag == u) iv.setImageBitmap(b) }
            }
        }
    }
}
