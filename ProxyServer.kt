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
            var body = resp.body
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
            val head = "HTTP/1.1 $status $reason\r\nContent-Type: ${resp.ctype}\r\n" +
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
