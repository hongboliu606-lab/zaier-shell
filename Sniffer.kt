package com.zaier.shell

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * parse=1 嗅探:WebView 加载播放页,拦截 m3u8/mp4 等媒体请求,
 * 嗅到直链后回调(带 Referer/UA/Cookie 等 headers)给播放器播。
 * m3u8 立即采用;mp4 等先等 2.5 秒看有没有 m3u8,防广告视频抢先。
 * 超时(默认 25 秒)回调错误。回调都在主线程。
 */
object Sniffer {

    private val handler = Handler(Looper.getMainLooper())
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private val MEDIA_RE = Regex(
        """\.(m3u8|mpd|mp4|mkv|webm|flv|mov|avi|ts)(\?|#|$|/)|/m3u8/|type=m3u8""",
        RegexOption.IGNORE_CASE
    )
    private val AD_RE = Regex(
        """doubleclick|googlesyndication|googleads|/ads?/|advert|analytics|tracking|""" +
        """pre[-_]?roll|mid[-_]?roll|guanggao|/gg/|sponsor|qipai|casino|""" +
        """/ad[-_/]|ad[-_]video|promo|trailer|preview|sample[-_]?video""",
        RegexOption.IGNORE_CASE
    )

    private val IMAGE_RE = Regex(
        "\\.(jpg|jpeg|png|gif|webp|avif|bmp|svg|ico)(\\?|#|$|@)",
        RegexOption.IGNORE_CASE
    )

    fun isMedia(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        // 海报/封面图不是视频:图片后缀或海报路径直接过滤,
        // 防嗅探把海报 webp 当直链喂播放器(清单解析失败糊乱码)
        if (IMAGE_RE.containsMatchIn(url) || Ui.isImageUrl(url)) return false
        val low = url.lowercase()
        if ((low.contains("/poster") || low.contains("/thumb") ||
                low.contains("cover")) && !isHls(url)) return false
        if (AD_RE.containsMatchIn(url)) return false
        // .ts 分片单独没用(要有 m3u8),只认清单/整文件
        val lower = url.lowercase()
        if (lower.contains(".ts?") || lower.endsWith(".ts")) return false
        return MEDIA_RE.containsMatchIn(url)
    }

    private fun isHls(url: String): Boolean {
        val l = url.lowercase()
        return l.contains(".m3u8") || l.contains("/m3u8/") || l.contains("type=m3u8")
    }

    /**
     * 开始嗅探。返回取消函数(取消后不回调)。
     * cb(url, headerJson, err):成功 url 非空;失败 err 非空。
     */
    /** 验静态捞到的直链是不是真视频清单/文件,防广告/过期/截断地址抢先。 */
    private fun validateStatic(url: String, pageUrl: String,
                               headerJson: String): Boolean {
        return try {
            val conn = java.net.URL(url).openConnection()
                as java.net.HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 4000; conn.readTimeout = 5000
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Referer", pageUrl)
            try {
                val ck = JSONObject(headerJson).optString("Cookie")
                if (ck.isNotEmpty()) conn.setRequestProperty("Cookie", ck)
            } catch (e: Exception) { }
            val low = url.lowercase()
            if (low.contains(".mp4")) conn.setRequestProperty("Range", "bytes=0-1023")
            if (conn.responseCode !in 200..299) return false
            val ct = (conn.contentType ?: "").lowercase()
            if (ct.contains("text/html") || ct.startsWith("image/")) return false
            if (isHls(url) || low.contains(".mpd")) {
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8)
                    .use { it.readText().take(4096) }
                body.contains("#EXTM3U") || body.contains("<MPD")
            } else {
                ct.startsWith("video/") || ct.contains("octet-stream") ||
                    ct.contains("mp4")
            }
        } catch (e: Exception) { false }
    }

    fun sniff(
        ctx: Context,
        pageUrl: String,
        headerJson: String,
        timeoutMs: Long = 35_000L, // 多等一会,慢站播放器加载+点播放要时间
        cb: (String?, String, String?) -> Unit
    ): () -> Unit {
        // 播放页本身是图片:不用等超时,立刻回失败让上层重新解析/换线路
        if (Ui.isImageUrl(pageUrl) || IMAGE_RE.containsMatchIn(pageUrl)) {
            handler.post { cb(null, headerJson, "嗅探到的是图片,不是视频") }
            return { }
        }
        // 本身就是直链,不用嗅
        if (isMedia(pageUrl)) {
            handler.post { cb(pageUrl, headerJson, null) }
            return { }
        }
        var done = false
        var webView: WebView? = null
        var pendingUrl = ""
        var pendingHeaders: Map<String, String> = emptyMap()
        var pendingRunnable: Runnable? = null
        var pollRunnable: Runnable? = null
        // 静态 HTML 里捞到的直链不可靠(可能是广告/预览/过期签名):
        // 只当兜底候选,等 WebView 真嗅到的优先,3秒没等到才用它
        var staticUrl = ""
        var staticRunnable: Runnable? = null

        fun cleanup() {
            pendingRunnable?.let { handler.removeCallbacks(it) }
            pollRunnable?.let { handler.removeCallbacks(it) }
            staticRunnable?.let { handler.removeCallbacks(it) }
            webView?.let { wv ->
                try {
                    wv.stopLoading()
                    wv.webViewClient = WebViewClient()
                    wv.loadUrl("about:blank")
                    wv.destroy()
                } catch (e: Exception) { }
            }
            webView = null
        }

        fun finish(url: String?, reqHeaders: Map<String, String>, err: String?) {
            if (done) return
            done = true
            // 合并 headers:源给的打底,嗅探请求头覆盖,补 Referer/UA/Cookie
            val merged = LinkedHashMap<String, String>()
            try {
                val obj = JSONObject(headerJson)
                val it = obj.keys()
                while (it.hasNext()) { val k = it.next(); merged[k] = obj.optString(k) }
            } catch (e: Exception) { }
            for ((k, v) in reqHeaders) {
                val lk = k.lowercase()
                if (lk == "host" || lk == "connection" || lk == "content-length" ||
                    lk == "accept-encoding" || lk == "range") continue
                // 同名不同大小写先删旧的
                merged.keys.firstOrNull { it.equals(k, true) }?.let { merged.remove(it) }
                merged[k] = v
            }
            fun has(name: String) = merged.keys.any { it.equals(name, true) }
            if (!has("Referer")) merged["Referer"] = pageUrl
            if (!has("User-Agent")) merged["User-Agent"] = UA
            if (url != null && !has("Cookie")) {
                try {
                    val cookie = CookieManager.getInstance().getCookie(url)
                        ?: CookieManager.getInstance().getCookie(pageUrl)
                    if (!cookie.isNullOrEmpty()) merged["Cookie"] = cookie
                } catch (e: Exception) { }
            }
            val out = JSONObject()
            for ((k, v) in merged) out.put(k, v)
            cleanup()
            cb(url, out.toString(), err)
        }

        fun score(u: String): Int {
            val l = u.lowercase()
            var sc = u.length
            if (isHls(u) || ".mpd" in l) sc += 500
            if ("1080" in l || "720" in l || "hd" in l) sc += 200
            if ("index" in l || "playlist" in l || "master" in l) sc += 100
            return sc
        }

        fun onCandidate(url: String, reqHeaders: Map<String, String>,
                        trusted: Boolean = true) {
            if (done || !isMedia(url)) return
            if (!trusted) {
                // 静态捞到的不抢先:先存着,WebView 真嗅到就用真嗅到的
                // (带 cookie/请求头、签名新鲜);3秒没等到才用静态的兜底
                if (staticUrl.isEmpty() || score(url) > score(staticUrl))
                    staticUrl = url
                if (staticRunnable == null) {
                    val r = Runnable {
                        if (!done && pendingUrl.isEmpty() &&
                            staticUrl.isNotEmpty())
                            finish(staticUrl, emptyMap(), null)
                    }
                    staticRunnable = r
                    handler.postDelayed(r, 3000L)
                }
                return
            }
            staticRunnable?.let { handler.removeCallbacks(it) }
            staticRunnable = null
            if (isHls(url) || url.lowercase().contains(".mpd")) {
                finish(url, reqHeaders, null)
                return
            }
            // mp4 等整文件:先记下等 2.5 秒,期间来 m3u8 就换 m3u8;
            // 多个 mp4 挑更像正片的,防广告小片抢先(提速改1.2秒太短,已恢复)
            if (pendingUrl.isEmpty() || score(url) > score(pendingUrl)) {
                pendingUrl = url; pendingHeaders = reqHeaders
                pendingRunnable?.let { handler.removeCallbacks(it) }
                val r = Runnable { finish(pendingUrl, pendingHeaders, null) }
                pendingRunnable = r
                handler.postDelayed(r, 2500L)
            }
        }

        val timeout = Runnable {
            if (pendingUrl.isNotEmpty()) finish(pendingUrl, pendingHeaders, null)
            else if (staticUrl.isNotEmpty()) finish(staticUrl, emptyMap(), null)
            else finish(null, emptyMap(),
                "嗅探超时:播放页里没找到 m3u8/mp4 直链,换一集或换个站试试")
        }
        handler.postDelayed(timeout, timeoutMs)

        // 并行直抓播放页 HTML 找直链:静态页不用等 WebView 加载完,
        // 嗅到 m3u8 立刻采用;抓不到 WebView 那条路照常走
        val pageLow = pageUrl.lowercase()
        val oneTime = listOf("token=", "sign=", "auth_key=", "key=", "expires=")
            .any { pageLow.contains(it) }
        if (!oneTime) kotlin.concurrent.thread(name = "sniff-html") {
            try {
                val seen = HashSet<String>()
                val queue = ArrayDeque<String>(); queue.add(pageUrl)
                var depth = 0
                while (queue.isNotEmpty() && depth < 3 && !done) {
                    val u = queue.removeFirst(); depth++
                    if (!seen.add(u)) continue
                    val conn = java.net.URL(u).openConnection()
                        as java.net.HttpURLConnection
                    conn.instanceFollowRedirects = true
                    conn.connectTimeout = 5000; conn.readTimeout = 6000
                    conn.setRequestProperty("User-Agent", UA)
                    try {
                        val hj = JSONObject(headerJson)
                        val ref = hj.optString("Referer")
                        if (ref.isNotEmpty()) conn.setRequestProperty("Referer", ref)
                        val ck = hj.optString("Cookie")
                        if (ck.isNotEmpty()) conn.setRequestProperty("Cookie", ck)
                        val ua2 = hj.optString("User-Agent")
                        if (ua2.isNotEmpty()) conn.setRequestProperty("User-Agent", ua2)
                    } catch (e: Exception) { }
                    if (conn.responseCode !in 200..299) continue
                    val html = conn.inputStream.bufferedReader(Charsets.UTF_8)
                        .use { it.readText().take(2_000_000) }
                        .replace("\\/", "/").replace("\\u0026", "&")
                        .replace("&amp;", "&").replace("&#38;", "&")
                        .replace("&quot;", "\"")
                    val re = Regex(
                        "https?://[^\\s\"'<>\\\\]+?\\.(?:m3u8|mpd|mp4)" +
                        "(?:\\?[^\\s\"'<>\\\\]*)?", RegexOption.IGNORE_CASE)
                    // 静态候选先验真再当兜底:清单要真是 #EXTM3U/<MPD,
                    // mp4 要真是视频类型;验不过就扔,WebView 那条路继续
                    var checked = 0
                    for (m in re.findAll(html).take(20)) {
                        val cand = m.value
                        if (!isMedia(cand) || checked >= 5) continue
                        checked++
                        if (validateStatic(cand, pageUrl, headerJson)) {
                            handler.post { onCandidate(cand, emptyMap(), false) }
                            return@thread
                        }
                        if (done) return@thread
                    }
                    // iframe 播放器页再跟一层
                    val ire = Regex("<iframe[^>]+src=[\"']([^\"']+)[\"']",
                        RegexOption.IGNORE_CASE)
                    for (m in ire.findAll(html).take(3)) {
                        var src = m.groupValues[1]
                        if (src.startsWith("//")) src = "https:$src"
                        else if (src.startsWith("/"))
                            src = java.net.URL(java.net.URL(u), src).toString()
                        if (src.startsWith("http")) queue.add(src)
                    }
                }
            } catch (e: Exception) { }
        }
        handler.post {
            if (done) return@post
            try {
                ShellProxy.apply(ctx)
                val wv = WebView(ctx)
                webView = wv
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    // 不拦图片:拦了有些播放器等封面加载完才初始化,嗅不到
                    userAgentString = try {
                        JSONObject(headerJson).optString("User-Agent").ifEmpty { UA }
                    } catch (e: Exception) { UA }
                }
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?, request: WebResourceRequest?
                    ): android.webkit.WebResourceResponse? {
                        val u = request?.url?.toString() ?: return null
                        // 只拦明确的广告域名;图片/字体/脚本一律放行,
                        // 提速时全拦会把播放器脚本/封面一起拦死嗅不到
                        val lu = u.lowercase()
                        if (lu.contains("doubleclick") ||
                            lu.contains("googlesyndication") ||
                            lu.contains("googleads"))
                            return android.webkit.WebResourceResponse(
                                "text/plain", "utf-8",
                                java.io.ByteArrayInputStream(ByteArray(0)))
                        if (isMedia(u)) {
                            val headers = request.requestHeaders ?: emptyMap()
                            handler.post { onCandidate(u, headers) }
                        }
                        return null
                    }
                    override fun shouldOverrideUrlLoading(
                        view: WebView?, request: WebResourceRequest?
                    ): Boolean {
                        val u = request?.url?.toString() ?: return false
                        if (isMedia(u)) {
                            val headers = request.requestHeaders ?: emptyMap()
                            handler.post { onCandidate(u, headers) }
                            return true
                        }
                        return false
                    }
                }
                // 轮询页面:点播放键、video 标签 src、performance 资源记录
                var pollCount = 0
                val poll = object : Runnable {
                    override fun run() {
                        if (done) return
                        pollCount++
                        // 点播放键别每轮都点:会把刚播的又暂停/点开广告,
                        // 前几轮隔一轮点一次就够
                        val doClick = pollCount <= 9 && pollCount % 3 == 1
                        val js = """(function(){try{var out=[];var raw=[];
                            document.querySelectorAll('video').forEach(function(v){
                              try{v.muted=true;var p=v.play();if(p)p.catch(function(){})}catch(e){}
                              if(v.currentSrc)out.push(v.currentSrc);
                              if(v.src)out.push(v.src);});
                            document.querySelectorAll('source').forEach(function(s){
                              if(s.src)out.push(s.src);});
                            document.querySelectorAll('iframe').forEach(function(f){
                              if(f.src)raw.push(f.src);});
                            var og=document.querySelector('meta[property="og:video"],meta[property="og:video:url"]');
                            if(og&&og.content)raw.push(og.content);
                            try{performance.getEntriesByType('resource').forEach(function(r){
                              out.push(r.name);});}catch(e){}
                            try{var html=document.documentElement.innerHTML;
                              var re=/https?:\\/\\/[^\\s"'<>\\]+?\.(?:m3u8|mpd|mp4)(?:\?[^\\s"'<>\\]*)?/gi;
                              var m;var n=0;
                              while((m=re.exec(html))&&n<20){raw.push(m[0].replace(/\\\\\//g,'/').replace(/&amp;/g,'&'));n++;}
                            }catch(e){}
                            var sels=$doClick?['.vjs-big-play-button','.plyr__control--overlaid',
                              '.dplayer-play-icon','.art-control-play','.jw-icon-display',
                              '[class*=play-btn]','[class*=playBtn]','[class*=btn-play]',
                              '[id*=play]','[class*=play]']:[];
                            for(var i=0;i<sels.length;i++){
                              var b=document.querySelector(sels[i]);
                              if(b){try{b.click()}catch(e){}break;}}
                            return JSON.stringify({t:out,r:raw});}catch(e){return '{}'}})()"""
                        try {
                            wv.evaluateJavascript(js) { value ->
                                if (done || value.isNullOrEmpty() || value == "null")
                                    return@evaluateJavascript
                                try {
                                    val inner = JSONObject("{\"v\":$value}").optString("v")
                                    val obj = JSONObject(inner)
                                    val arr = obj.optJSONArray("t") ?: JSONArray()
                                    for (i in 0 until arr.length()) {
                                        val u = arr.optString(i)
                                        if (isMedia(u)) onCandidate(u, emptyMap(), true)
                                        if (done) break
                                    }
                                    val raw = obj.optJSONArray("r") ?: JSONArray()
                                    for (i in 0 until raw.length()) {
                                        val u = raw.optString(i)
                                        if (isMedia(u)) onCandidate(u, emptyMap(), false)
                                        if (done) break
                                    }
                                } catch (e: Exception) { }
                            }
                        } catch (e: Exception) { }
                        if (!done) handler.postDelayed(this, 1000L)
                    }
                }
                pollRunnable = poll
                handler.postDelayed(poll, 800L)
                // 带源给的 Referer 打开播放页
                val extra = HashMap<String, String>()
                try {
                    val obj = JSONObject(headerJson)
                    val ref = obj.optString("Referer")
                    if (ref.isNotEmpty()) extra["Referer"] = ref
                } catch (e: Exception) { }
                if (extra.isEmpty()) wv.loadUrl(pageUrl) else wv.loadUrl(pageUrl, extra)
            } catch (e: Exception) {
                handler.removeCallbacks(timeout)
                finish(null, emptyMap(), "嗅探启动失败: ${e.message ?: e.javaClass.simpleName}")
            }
        }

        return {
            handler.post {
                if (!done) {
                    done = true
                    handler.removeCallbacks(timeout)
                    cleanup()
                }
            }
        }
    }
}
