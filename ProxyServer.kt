package com.zaier.shell

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * 本地代理 9978:海报/播放走 /proxy?do=py&siteKey=.. 转对应 Spider.localProxy;
 * jar 源地址常只有 do=spider 甚至没 siteKey(FongMi 约定),路由到当前 jar 站
 * 的 proxyLocal/Init.proxyInvoke。支持 Range(渐进 mp4)和 jar 返回的响应头(重定向)。
 */
object ProxyServer {
    @Volatile private var running = false

    /** 最近一次代理响应片段:只留内部定位,不显示给爸爸(报错只说大白话)。 */
    @Volatile var lastSnippet: String = ""
        private set

    /** 最近一次「播放请求」拿到图片的时间:播放报错时判断是不是图片当视频。
     *  只认带播放提示的请求(清单/视频参数或 Range),海报代理不算,防误判。 */
    @Volatile private var lastImageAt: Long = 0L
    fun lastWasImage(): Boolean =
        lastImageAt > 0 && System.currentTimeMillis() - lastImageAt < 30_000L

    private fun recordSnippet(status: Int, ctype: String, body: ByteArray,
                              playHint: Boolean = false) {
        if (playHint && ctype.contains("image/", true))
            lastImageAt = System.currentTimeMillis()
        try {
            val head = body.copyOfRange(0, minOf(body.size, 600))
                .toString(Charsets.UTF_8)
                .replace(Regex("[^\\x20-\\x7E\\u4e00-\\u9fff\\r\\n]"), ".")
                .lines().filter { it.isNotBlank() }.take(4).joinToString(" / ")
            lastSnippet = "HTTP $status $ctype ${body.size}B: " + head.take(300)
        } catch (e: Throwable) { }
    }

    /**
     * jar 代理返回的 m3u8 修正:相对分片/密钥地址补全、Content-Type 修正。
     * guard 拼的播放列表常带相对地址(相对上游)或 ctype 写成 text/plain,
     * EXO 直接报 PARSING_MANIFEST_MALFORMED。params 带 url 时分片继续走
     * 本地代理(换 url 参数,保留其余参数如 siteKey/do);没有 url 参数时
     * 补成上游绝对地址直连。返回 HTML 时不改内容,只记片段供报错。
     */
    private fun fixM3u8(params: JSONObject, ctype: String, body: ByteArray):
            Pair<String, ByteArray> {
        val textHead = try {
            body.copyOfRange(0, minOf(body.size, 2048)).toString(Charsets.UTF_8)
        } catch (e: Throwable) { "" }
        val trimmed = textHead.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        val looksM3u8 = trimmed.startsWith("#EXTM3U") || trimmed.contains("#EXT-X-")
        val hintM3u8 = ctype.contains("mpegurl", true) ||
            params.optString("type").contains("m3u8", true) ||
            params.optString("format").contains("hls", true) ||
            params.optString("url").contains(".m3u8", true)
        if (!looksM3u8) {
            // 期望 m3u8 却返回 HTML/JSON:不伪造,片段已记录,播放报错能看到
            return ctype to body
        }
        if (!hintM3u8 && !trimmed.startsWith("#EXTM3U")) return ctype to body
        val baseUrl = params.optString("url").takeIf { it.startsWith("http") }
        val siteKey = params.optString("siteKey")
        fun wrap(absolute: String): String {
            if (absolute.contains("127.0.0.1") && absolute.contains("/proxy")) {
                return if (siteKey.isNotEmpty() && !absolute.contains("siteKey="))
                    absolute + (if (absolute.contains("?")) "&" else "?") +
                        "siteKey=" + java.net.URLEncoder.encode(siteKey, "UTF-8")
                else absolute
            }
            if (baseUrl == null) return absolute
            val sb = StringBuilder("http://127.0.0.1:9978/proxy?")
            val keys = ArrayList<String>()
            params.keys().forEach { keys.add(it) }
            var first = true
            for (k in keys) {
                if (k == "__range") continue
                if (!first) sb.append('&')
                first = false
                val v = if (k == "url") absolute else params.optString(k)
                sb.append(java.net.URLEncoder.encode(k, "UTF-8")).append('=')
                    .append(java.net.URLEncoder.encode(v, "UTF-8"))
            }
            if (!keys.contains("url")) {
                if (!first) sb.append('&')
                sb.append("url=").append(java.net.URLEncoder.encode(absolute, "UTF-8"))
            }
            return sb.toString()
        }
        fun resolve(uri: String): String {
            val u = uri.trim()
            if (u.isEmpty() || u.startsWith("data:")) return u
            val absolute = when {
                u.startsWith("http://") || u.startsWith("https://") -> u
                u.startsWith("//") -> "https:" + u
                baseUrl != null -> try {
                    java.net.URL(java.net.URL(baseUrl), u).toString()
                } catch (e: Throwable) { u }
                else -> u
            }
            return wrap(absolute)
        }
        val rawText = body.toString(Charsets.UTF_8).trimStart('\uFEFF')
        val lines = rawText.lines().toMutableList()
        if (lines.isEmpty() || !lines[0].trim().startsWith("#EXTM3U"))
            lines.add(0, "#EXTM3U")
        val uriAttr = Regex("URI=\"([^\"]+)\"")
        val fixed = lines.map { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> line
                t.startsWith("#") -> uriAttr.replace(line) { m ->
                    "URI=\"" + resolve(m.groupValues[1]) + "\""
                }
                else -> resolve(t)
            }
        }.joinToString("\n")
        return "application/vnd.apple.mpegurl" to fixed.toByteArray(Charsets.UTF_8)
    }

    fun start() {
        if (running) return
        running = true
        thread(isDaemon = true, name = "zaier-proxy") {
            var attempt = 0
            while (true) {
                try {
                    val server = ServerSocket()
                    server.reuseAddress = true
                    server.bind(java.net.InetSocketAddress(9978))
                    attempt = 0
                    while (true) {
                        val socket = server.accept()
                        thread(isDaemon = true) { handle(socket) }
                    }
                } catch (e: Exception) {
                    // 端口被占/被系统回收时重试,别一次失败就永久没代理
                    attempt++
                    if (attempt > 20) { running = false; break }
                    try { Thread.sleep(3000) } catch (ie: Exception) { }
                }
            }
        }
    }

    private fun handle(socket: java.net.Socket) {
        try {
            socket.soTimeout = 60000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val reqHeaders = HashMap<String, String>()
            while (true) {
                val line = reader.readLine()
                if (line.isNullOrEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) reqHeaders[line.substring(0, idx).trim().lowercase()] =
                    line.substring(idx + 1).trim()
            }
            var path = requestLine.split(" ").getOrNull(1) ?: "/"
            // 绝对地址形式 http://127.0.0.1:9978/proxy?... 也认
            val schemeIdx = path.indexOf("://")
            if (schemeIdx >= 0) {
                val slash = path.indexOf('/', schemeIdx + 3)
                path = if (slash >= 0) path.substring(slash) else "/"
            }
            val query = path.substringAfter("?", "")
            val params = JSONObject()
            for (pair in query.split("&")) {
                if (pair.isEmpty()) continue
                // jar 拼地址可能出现 &?do=.. 这种,键名前的 ? 去掉
                val k = URLDecoder.decode(pair.substringBefore("="), "UTF-8")
                    .trimStart('?', '#')
                val v = URLDecoder.decode(pair.substringAfter("=", ""), "UTF-8")
                if (k.isNotEmpty()) params.put(k, v)
            }
            // Range 头传给源(有些 proxyLocal 按 range 取片),响应再按 range 切
            reqHeaders["range"]?.let { params.put("__range", it) }
            val resp = SpiderManager.proxyRoute(params)
            var status = resp.status
            val (fixedCtype, fixedBody) = fixM3u8(params, resp.ctype, resp.body)
            var body = fixedBody
            val playHint = reqHeaders.containsKey("range") ||
                listOf("type", "format", "url").any {
                    val v = params.optString(it).lowercase()
                    v.contains("m3u8") || v.contains("hls") || v.contains("mp4") ||
                        v.contains("play") || v.contains("video")
                }
            recordSnippet(status, fixedCtype, body, playHint)
            val extra = StringBuilder()
            for ((k, v) in resp.headers) {
                if (k.equals("Content-Length", true) ||
                    k.equals("Content-Type", true) ||
                    k.equals("Connection", true)) continue
                extra.append(k).append(": ").append(v).append("\r\n")
            }
            // Range 请求:切片回 206,EXO 渐进播放 seek 靠它
            val range = reqHeaders["range"]
            if (range != null && status == 200 && body.isNotEmpty()) {
                val m = Regex("bytes=(\\d*)-(\\d*)").find(range)
                if (m != null) {
                    val total = body.size
                    var start = m.groupValues[1].toLongOrNull() ?: 0L
                    var end = m.groupValues[2].toLongOrNull() ?: (total - 1L)
                    if (m.groupValues[1].isEmpty() && m.groupValues[2].isNotEmpty()) {
                        // suffix range:最后 N 字节
                        start = maxOf(0L, total - (m.groupValues[2].toLongOrNull() ?: 0L))
                        end = total - 1L
                    }
                    start = start.coerceIn(0L, maxOf(0L, total - 1L))
                    end = end.coerceIn(start, total - 1L)
                    extra.append("Content-Range: bytes $start-$end/$total\r\n")
                    body = body.copyOfRange(start.toInt(), (end + 1).toInt())
                    status = 206
                }
            }
            val reason = when (status) {
                200 -> "OK"; 206 -> "Partial Content"
                301, 302, 303, 307, 308 -> "Redirect"
                400 -> "Bad Request"; 404 -> "Not Found"
                502 -> "Bad Gateway"; else -> "OK"
            }
            val out = socket.getOutputStream()
            val head = "HTTP/1.1 $status $reason\r\nContent-Type: $fixedCtype\r\n" +
                "Content-Length: ${body.size}\r\nAccept-Ranges: bytes\r\n" +
                extra.toString() + "Connection: close\r\n\r\n"
            out.write(head.toByteArray())
            if (!requestLine.startsWith("HEAD")) out.write(body)
            out.flush()
        } catch (e: Exception) {
            // 单个代理请求失败不影响壳子
        } finally {
            try { socket.close() } catch (e: Exception) {}
        }
    }
}
