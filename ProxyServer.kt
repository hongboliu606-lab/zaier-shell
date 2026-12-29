package com.zaier.shell

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.URLDecoder
import kotlin.concurrent.thread

/** 本地代理 9978:海报/播放列表等走 /proxy?do=py&siteKey=.. 转给对应 Spider.localProxy。 */
object ProxyServer {
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        thread(isDaemon = true, name = "zaier-proxy") {
            try {
                val server = ServerSocket(9978)
                while (true) {
                    val socket = server.accept()
                    thread(isDaemon = true) { handle(socket) }
                }
            } catch (e: Exception) {
                running = false
            }
        }
    }

    private fun handle(socket: java.net.Socket) {
        try {
            socket.soTimeout = 30000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val requestLine = reader.readLine() ?: return
            // 读完请求头
            while (true) {
                val line = reader.readLine()
                if (line.isNullOrEmpty()) break
            }
            val path = requestLine.split(" ").getOrNull(1) ?: "/"
            val query = path.substringAfter("?", "")
            val params = JSONObject()
            var siteKey = ""
            for (pair in query.split("&")) {
                if (pair.isEmpty()) continue
                val k = URLDecoder.decode(pair.substringBefore("="), "UTF-8")
                val v = URLDecoder.decode(pair.substringAfter("=", ""), "UTF-8")
                params.put(k, v)
                if (k == "siteKey") siteKey = v
            }
            val (status, ctype, body) = if (siteKey.isEmpty())
                Triple(400, "text/plain", "missing siteKey".toByteArray())
            else SpiderManager.proxyCall(siteKey, params)
            val out = socket.getOutputStream()
            val head = "HTTP/1.1 $status OK\r\nContent-Type: $ctype\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            out.write(head.toByteArray())
            out.write(body)
            out.flush()
        } catch (e: Exception) {
            // 单个代理请求失败不影响壳子
        } finally {
            try { socket.close() } catch (e: Exception) {}
        }
    }
}
