package com.zaier.shell

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
    // 内存缓存按堆大小给:720档海报一张约3MB,原48MB只装十几张,
    // 滑两屏就把刚看的挤掉、回滑重解码,是发卡大头。给到堆的1/6,封顶128MB。
    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 6).coerceIn(
            48L * 1024 * 1024, 128L * 1024 * 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(8) // 可见海报优先
    private val prefetchPool = Executors.newFixedThreadPool(4) // 预取低优先级,不抢可见图
    /** 快速滑动(惯性)中:新海报先不下载,停下再补,滑动跟手不掉帧。 */
    @Volatile var deferLoads: Boolean = false
    /** 显示清晰度(个性设置):saver省流 / standard标准(默认,偏清晰) / hd高清。 */
    @Volatile var quality: String = "standard"
        private set
    fun setQuality(q: String) {
        if (q != quality) { quality = q; cache.evictAll() } // 换档清内存图,立即按新档重解
    }
    /** 格子海报解码宽:按格子实际像素倍数,档位越高越清。
     *  归到固定档(540/720/1080/1440):以前每种格宽一个缓存键,
     *  预取的图和格子要的对不上键,滑动时等于没缓存、张张重解闪占位。 */
    fun cellTargetW(cellW: Int): Int = when (quality) {
        "saver" -> 540
        "hd" -> if (cellW * 3 > 1260) 1440 else 1080
        else -> if (cellW * 2 > 900) 1080 else 720
    }
    private fun bigTargetW() = when (quality) {
        "saver" -> 720; "hd" -> 1440; else -> 1080
    }
    private fun prefetchTargetW() = when (quality) {
        "saver" -> 540; "hd" -> 1080; else -> 720
    }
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
        quality = ctx.getSharedPreferences("zaier", android.content.Context.MODE_PRIVATE)
            .getString("image_quality", "standard") ?: "standard"
    }
    private val writeCount = java.util.concurrent.atomic.AtomicInteger(0)
    /** 海报落盘后偶尔压一次:磁盘封顶96MB(CacheTrim.POSTER_CAP),删最旧的,免得越攒越大。 */
    private fun maybeTrim() {
        if (writeCount.incrementAndGet() % 30 == 0)
            CacheTrim.trimDir(diskDir, CacheTrim.POSTER_CAP)
    }
    /** 预取一批海报进缓存(列表出来先把前几屏图拉好,低优先级不抢可见图)。 */
    fun prefetch(urls: List<String>, targetW: Int = prefetchTargetW()) {
        for (raw in urls.take(36)) { // 预取前几屏,低优先级线程不抢可见海报;滑过去时已在缓存不闪
            var u = raw.trim(); if (u.startsWith("//")) u = "https:$u"
            if (u.isEmpty() || u.startsWith("data:") ||
                cache.get(cacheKey(u, targetW)) != null) continue
            requestBitmap(u, prefetchPool, targetW) { }
        }
    }

    /** 合并同地址并发请求:第一个真下载,后面的等结果一起回(主线程回调)。 */
    /** 缓存按清晰度分档:小图缓存不冒充大图,大屏背景拿1080档,格子拿720档。 */
    private fun cacheKey(u: String, targetW: Int) = u + "#" + targetW

    private fun requestBitmap(u: String,
                              exec: java.util.concurrent.ExecutorService,
                              targetW: Int = 720,
                              cb: (Bitmap?) -> Unit) {
        val key = cacheKey(u, targetW)
        cache.get(key)?.let { cb(it); return }
        val waiters = mutableListOf<(Bitmap?) -> Unit>()
        val existing = inFlight.putIfAbsent(key, waiters)
        if (existing != null) {
            synchronized(existing) { existing.add(cb) }
            // 若刚好已完成被移除,补一次缓存检查免得丢回调
            cache.get(key)?.let { bmp ->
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
                    if (u.startsWith("data:")) {
                        bmp = decode(Base64.decode(
                            u.substringAfter("base64,", ""), Base64.DEFAULT), targetW)
                    } else {
                        val f = diskFile(u)
                        if (attempt == 0 && f != null && f.exists() && f.length() > 0) {
                            val cachedBytes = f.readBytes()
                            bmp = decode(cachedBytes, targetW)
                            if (bmp == null) decryptDxImage(cachedBytes)?.let { bmp = decode(it, targetW) }
                            // 磁盘里存的是坏图/错误页:删掉,下一次尝试走网络
                            if (bmp == null) try { f.delete() } catch (e: Exception) { }
                        } else {
                            // 地址里带小尺寸参数的图床:先试大图地址,失败回原地址
                            var bytes = ByteArray(0)
                            val big = if (quality == "saver") null
                                else upgradeThumbUrl(u, targetW)
                            if (big != null) {
                                try { bytes = fetch(big) } catch (e: Exception) { }
                                if (decode(bytes, targetW) == null) bytes = ByteArray(0)
                            }
                            if (bytes.isEmpty()) bytes = fetch(u)
                            bmp = decode(bytes, targetW)
                            if (bmp == null) { // dx158图床整图AES加密:解密再解
                                val dec = decryptDxImage(bytes)
                                if (dec != null) { bmp = decode(dec, targetW); if (bmp != null) bytes = dec }
                            }
                            if (bmp == null) { // 本地代理拿不到图:拆出原图地址直连再试
                                val real = unwrapProxyPic(u)
                                if (real != null && real != u) {
                                    var b2 = fetch(real)
                                    bmp = decode(b2, targetW)
                                    if (bmp == null) {
                                        val dec = decryptDxImage(b2)
                                        if (dec != null) { bmp = decode(dec, targetW); if (bmp != null) b2 = dec }
                                    }
                                    if (bmp != null) bytes = b2
                                }
                            }
                            // 解得开才落盘,免得把403错误页缓存住永远出不来
                            if (bmp != null && bytes.isNotEmpty())
                                try { f?.writeBytes(bytes); maybeTrim() }
                                catch (e: Exception) { }
                        }
                    }
                } catch (e: Exception) { bmp = null }
                if (bmp != null) break
                try { Thread.sleep(150) } catch (e: Exception) { }
            }
            // 转硬件位图:绘制直接走GPU不占CPU拷贝,滑动每帧画十几张大图顺很多。
            // 转换在后台线程做;转不了(老机器/特殊格式)就用原图,不降清晰度。
            var b = bmp
            if (b != null && android.os.Build.VERSION.SDK_INT >= 26 &&
                b.config != Bitmap.Config.HARDWARE) {
                try {
                    val hw = b.copy(Bitmap.Config.HARDWARE, false)
                    if (hw != null) { if (hw !== b) b.recycle(); b = hw }
                } catch (e: Exception) { }
            }
            if (b != null) cache.put(key, b)
            val cbs = synchronized(waiters) { ArrayList(waiters) }
            inFlight.remove(key)
            main.post { cbs.forEach { it(b) } }
        }
    }

    /**
     * 按格子实际像素x2解码(720档起步,大屏1080档):以前压到480宽,
     * 三列格子约360px、放大裁切就糙。原图比目标小就原样解不放大造假;
     * 原图大先2的幂降采样再精确缩到目标宽(带滤波),清晰且不占爆内存。
     * 磁盘缓存存的是原图字节,不二次压缩。
     */
    private fun decode(bytes: ByteArray, targetW: Int = 720): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888 // 不用565,免得色带发糙
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: return null
        if (bmp.width > targetW * 5 / 4) {
            val h = (bmp.height.toLong() * targetW / bmp.width).toInt()
                .coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bmp, targetW, h, true)
            if (scaled !== bmp) bmp.recycle()
            return scaled
        }
        return bmp
    }

    /** 图床小图地址换大图:w=/width=/size= 小参数或 _宽x高 后缀提到目标宽。
     *  签名地址改了可能失效,调用方失败自动回原地址。 */
    private fun upgradeThumbUrl(u: String, targetW: Int): String? {
        var out = u
        val param = Regex("([?&](?:w|width|size|thumb|resize)=)(\\d+)")
        out = param.replace(out) { m ->
            val v = m.groupValues[2].toIntOrNull() ?: 0
            if (v in 1 until targetW) m.groupValues[1] + targetW else m.value
        }
        val suffix = Regex("_(\\d{2,4})x(\\d{2,4})(?=\\.)")
        out = suffix.replace(out) { m ->
            val w = m.groupValues[1].toIntOrNull() ?: 0
            val h = m.groupValues[2].toIntOrNull() ?: 0
            if (w in 1 until targetW && h > 0)
                "_" + targetW + "x" + (h * targetW / w) else m.value
        }
        return if (out != u) out else null
    }

    // 每个 ImageView 当前真正显示的是哪张图(tag 只记最后请求的地址,
    // 飞滑延后/加载中时两者不一样)。只在主线程读写。
    private val displayed = java.util.WeakHashMap<ImageView, String>()

    /**
     * 加载海报,返回 true=已同步显示(缓存命中/同图)。
     * 防闪三条:同图已显示直接返回不重载;缓存命中同步上图不先清;
     * 缓存没命中也不清回收格的旧图,新图到了直接换,中间不露占位闪一下。
     * 只有真失败才清旧图露占位。
     */
    fun load(iv: ImageView, url: String?, onResult: ((Boolean) -> Unit)? = null): Boolean {
        if (url.isNullOrEmpty()) {
            iv.tag = null; displayed.remove(iv)
            iv.setImageBitmap(null); onResult?.invoke(false); return false
        }
        var u = url.trim()
        if (u.startsWith("//")) u = "https:$u"
        else if (!u.startsWith("http") && !u.startsWith("data:") &&
            u.contains(".") && !u.startsWith("/")) u = "https://$u" // 裸域名相对图补协议
        if (iv.tag == u && displayed[iv] == u && iv.drawable != null) {
            onResult?.invoke(true); return true // 同图已在显示,重绑不重载不闪
        }
        iv.tag = u
        // 格子实际像素x2解码:量不到宽按三列估,归固定档
        val cellW = if (iv.width > 0) iv.width
            else iv.context.resources.displayMetrics.widthPixels / 3
        val targetW = cellTargetW(cellW)
        cache.get(cacheKey(u, targetW))?.let {
            iv.setImageBitmap(it); displayed[iv] = u
            onResult?.invoke(true); return true
        }
        // 别的档缓存里有这张图(预取/大图拉过):先同步显示它不闪占位,
        // 档不够再后台补高清档,到了同图无缝换。
        for (w in intArrayOf(1440, 1080, 720, 540)) {
            if (w == targetW) continue
            val hit = cache.get(cacheKey(u, w)) ?: continue
            iv.setImageBitmap(hit); displayed[iv] = u
            onResult?.invoke(true)
            if (w < targetW && !deferLoads) requestBitmap(u, pool, targetW) { b ->
                if (b != null && iv.tag == u) iv.setImageBitmap(b)
            }
            return true
        }
        if (deferLoads) { onResult?.invoke(false); return false } // 飞滑中不下载,旧图先顶着,停下重绑补
        requestBitmap(u, pool, targetW) { b ->
            if (iv.tag != u) return@requestBitmap
            if (b != null) {
                iv.setImageBitmap(b); displayed[iv] = u; onResult?.invoke(true)
            } else {
                // 真失败才清旧图露占位,免得错图一直顶着新标题
                displayed.remove(iv); iv.setImageBitmap(null)
                onResult?.invoke(false)
                // 失败不永不重试:1.5秒后同一格还显示这张图就再拉一次
                iv.postDelayed({
                    if (iv.tag == u && displayed[iv] != u && !deferLoads)
                        requestBitmap(u, pool, targetW) { b2 ->
                            if (b2 != null && iv.tag == u) {
                                iv.setImageBitmap(b2); displayed[iv] = u
                                onResult?.invoke(true)
                            }
                        }
                }, 1500)
            }
        }
        return false
    }

    /** 异步拿海报 Bitmap(大图主页背景交叉淡入用):命中缓存立即回,回调在主线程。 */
    fun loadAsync(url: String?, cb: (Bitmap?) -> Unit) {
        if (url.isNullOrEmpty()) { cb(null); return }
        var u = url.trim()
        if (u.startsWith("//")) u = "https:$u"
        cache.get(cacheKey(u, bigTargetW()))?.let { cb(it); return }
        requestBitmap(u, pool, bigTargetW(), cb)
    }

    /** dx158系图床(91/黄果等)整图AES-128-CBC加密,密钥固定藏在站点crypto-worker.js里;
     *  网页靠Worker解密成blob,壳子直接加载密文必然占位。解不开返回null不造假。 */
    private fun decryptDxImage(bytes: ByteArray): ByteArray? {
        if (bytes.size < 32 || bytes.size % 16 != 0) return null
        // 已是明文图就不动
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return null
        if (bytes.size > 12 && String(bytes, 0, 4) == "RIFF") return null
        return try {
            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE,
                javax.crypto.spec.SecretKeySpec("f5d965df75336270".toByteArray(), "AES"),
                javax.crypto.spec.IvParameterSpec("97b60394abc2fbe1".toByteArray()))
            val out = cipher.doFinal(bytes)
            val ok = (out[0] == 0xFF.toByte() && out[1] == 0xD8.toByte()) ||
                String(out, 0, 4) == "RIFF" || String(out, 0, 4) == "\u0089PNG" ||
                String(out, 0, 4) == "GIF8"
            if (ok) out else null
        } catch (e: Exception) { null }
    }

    /** 本地代理海报地址拆原图:9978的url参数(明文或base64)、源自起代理的u参数。 */
    private fun unwrapProxyPic(u: String): String? {
        if (!u.contains("127.0.0.1")) return null
        return try {
            val q = u.substringAfter("?", "")
            val params = q.split("&").mapNotNull {
                val i = it.indexOf('='); if (i <= 0) null
                else it.substring(0, i) to java.net.URLDecoder.decode(it.substring(i + 1), "UTF-8")
            }.toMap()
            val raw = params["url"] ?: params["u"] ?: return null
            if (raw.startsWith("http")) raw
            else try {
                val dec = String(Base64.decode(raw, Base64.DEFAULT))
                if (dec.startsWith("http")) dec else null
            } catch (e: Exception) { null }
        } catch (e: Exception) { null }
    }

    private fun fetch(rawUrl: String): ByteArray {
        // TVBox海报头约定:地址@Referer=..@User-Agent=.. ,拆出来当请求头,不拼进地址
        var u = rawUrl
        val extraHeaders = HashMap<String, String>()
        val atIdx = u.indexOf("@Referer=").let { if (it >= 0) it else u.indexOf("@User-Agent=") }
        if (atIdx > 0) {
            val suffix = u.substring(atIdx + 1); u = u.substring(0, atIdx)
            for (part in suffix.split("@")) {
                val i = part.indexOf('=')
                if (i > 0) extraHeaders[part.substring(0, i)] = try {
                    java.net.URLDecoder.decode(part.substring(i + 1), "UTF-8")
                } catch (e: Exception) { part.substring(i + 1) }
            }
        }
        // 先带图片站自己的 Referer;被防盗链拒(403/404)再不带 Referer 重试一次。
        // Accept 不写 avif:很多手机 BitmapFactory 解不了 avif,CDN 给了 avif 就永远空白。
        val origin = try {
            val parsed = URL(u); "${parsed.protocol}://${parsed.host}/"
        } catch (e: Exception) { "" }
        val referers = if (origin.isNotEmpty() && !u.contains("127.0.0.1"))
            listOf(origin, "") else listOf("")
        for (ref in referers) {
            val conn = ShellProxy.openConnection(u)
            conn.connectTimeout = 6000
            conn.readTimeout = 10000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            conn.setRequestProperty("Accept", "image/webp,image/png,image/jpeg,image/*,*/*;q=0.8")
            if (ref.isNotEmpty()) conn.setRequestProperty("Referer", ref)
            for ((k, v) in extraHeaders) conn.setRequestProperty(k, v)
            try {
                if (conn.responseCode in 200..299) {
                    val bytes = conn.inputStream.readBytes()
                    if (bytes.isNotEmpty()) return bytes
                }
            } catch (e: Exception) {
                if (ref == referers.last()) throw e
            } finally { conn.disconnect() }
        }
        return ByteArray(0)
    }
}
