package com.zaier.shell

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** 统一管理 Chaquopy 与 Spider 调用:业务调用单线程串行,代理调用独立线程池。 */
object SpiderManager {
    private val main = Handler(Looper.getMainLooper())
    private val bizExecutor = Executors.newSingleThreadExecutor()
    private val proxyExecutor = Executors.newFixedThreadPool(4)
    @Volatile private var started = false
    private val jsKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val jarKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun ensurePython(ctx: Context) {
        if (!started) {
            synchronized(this) {
                if (!started) {
                    if (!Python.isStarted()) Python.start(AndroidPlatform(ctx.applicationContext))
                    started = true
                }
            }
        }
    }

    private fun runner() = Python.getInstance().getModule("runner")

    /** 下载 py(失败用缓存)并加载;回调在主线程,error 为 null 表示成功。 */
    fun loadSpider(ctx: Context, key: String, apiUrl: String, extend: String,
                   cb: (String?) -> Unit) {
        if (JarSpider.isJarApi(apiUrl)) {
            jarKeys.add(key); jsKeys.remove(key)
            bizExecutor.execute {
                var err: String? = null
                try { JarSpider.load(ctx, key, apiUrl, extend) }
                catch (e: Exception) { err = e.message ?: e.toString() }
                val e2 = err; main.post { cb(e2) }
            }
            return
        }
        jarKeys.remove(key)
        if (apiUrl.substringBefore('?').endsWith(".js", true)) {
            jsKeys.add(key)
            JsSpider.load(ctx, key, apiUrl, extend, cb)
            return
        }
        jsKeys.remove(key)
        ensurePython(ctx)
        bizExecutor.execute {
            var err: String? = null
            try {
                val dir = File(ctx.filesDir, "spiders").apply { mkdirs() }
                val file = File(dir, key.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".py")
                try {
                    val bytes = httpGetBytes(apiUrl, 15000)
                    if (bytes.isNotEmpty()) file.writeBytes(bytes)
                } catch (e: Exception) {
                    if (!file.exists()) throw e
                }
                val ret = runner().callAttr("load", key, file.absolutePath, extend).toString()
                val obj = JSONObject(ret)
                if (!obj.optBoolean("ok")) err = obj.optString("error", "加载失败")
            } catch (e: Exception) {
                err = e.message ?: e.toString()
            }
            val e2 = err
            main.post { cb(e2) }
        }
    }

    /** 调 Spider 方法,args 转 JSON 数组;回调主线程 (result, error)。 */
    fun call(key: String, method: String, args: JSONArray,
             cb: (JSONObject?, String?) -> Unit) {
        if (jarKeys.contains(key)) {
            bizExecutor.execute {
                var result: JSONObject? = null; var err: String? = null
                try { result = JarSpider.call(key, method, args) }
                catch (e: Exception) { err = e.message ?: e.toString() }
                val r2 = result; val e2 = err; main.post { cb(r2, e2) }
            }
            return
        }
        if (jsKeys.contains(key)) { JsSpider.call(key, method, args, cb); return }
        bizExecutor.execute {
            var result: JSONObject? = null
            var err: String? = null
            try {
                val ret = runner().callAttr("call", key, method, args.toString()).toString()
                val obj = JSONObject(ret)
                if (obj.optBoolean("ok")) {
                    val r = obj.opt("result")
                    result = when (r) {
                        is JSONObject -> r
                        is JSONArray -> JSONObject().put("list", r)
                        else -> JSONObject().put("value", r)
                    }
                } else err = obj.optString("error", "调用失败")
            } catch (e: Exception) {
                err = e.message ?: e.toString()
            }
            val r2 = result; val e2 = err
            main.post { cb(r2, e2) }
        }
    }

    /** 本地代理:同步阻塞调用,由 ProxyServer 的线程调用。返回 (status, ctype, body)。 */
    fun proxyCall(key: String, params: JSONObject): Triple<Int, String, ByteArray> {
        if (jarKeys.contains(key)) return try { JarSpider.proxy(key, params) } catch (e: Exception) { Triple(502, "text/plain", ("jar proxy error: " + e.message).toByteArray()) }
        if (jsKeys.contains(key)) return JsSpider.proxyCall(key, params)
        return try {
            val future = proxyExecutor.submit<Triple<Int, String, ByteArray>> {
                val ret = runner().callAttr("proxy", key, params.toString()).toString()
                val obj = JSONObject(ret)
                Triple(obj.optInt("status", 502),
                    obj.optString("ctype", "application/octet-stream"),
                    Base64.decode(obj.optString("body_b64", ""), Base64.DEFAULT))
            }
            future.get()
        } catch (e: Exception) {
            Triple(502, "text/plain", ("proxy error: " + e.message).toByteArray())
        }
    }

    fun httpGetBytes(url: String, timeoutMs: Int): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) ZaierShell/1.0")
        conn.instanceFollowRedirects = true
        try {
            if (conn.responseCode !in 200..299) throw Exception("HTTP " + conn.responseCode)
            return conn.inputStream.readBytes()
        } finally {
            conn.disconnect()
        }
    }
}
