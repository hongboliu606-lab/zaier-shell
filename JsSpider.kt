package com.zaier.shell

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * CatVod 风格 JS 源引擎:WebView 跑 JS(async/fetch/setTimeout 原生支持),
 * 同步 req 桥到 HttpURLConnection。接口与 py 源统一:
 * homeContent/homeVideoContent/categoryContent/detailContent/searchContent/playerContent/localProxy。
 */
object JsSpider {
    private val main = Handler(Looper.getMainLooper())
    private val seq = AtomicInteger(0)
    private val pending = ConcurrentHashMap<String, (JSONObject?, String?) -> Unit>()
    private val webViews = ConcurrentHashMap<String, WebView>()
    @Volatile private var appCtx: Context? = null

    class Bridge {
        @JavascriptInterface
        fun result(id: String, json: String) {
            val cb = pending.remove(id) ?: return
            val obj = try {
                val t = json.trim()
                when {
                    t.startsWith("{") -> JSONObject(t)
                    t.startsWith("[") -> JSONObject().put("list", JSONArray(t))
                    t.startsWith("\"") -> JSONObject().put("value", JSONObject("{\"v\":$t}").opt("v"))
                    else -> JSONObject().put("value", t)
                }
            } catch (e: Exception) {
                JSONObject().put("value", json)
            }
            main.post { cb(obj, null) }
        }

        @JavascriptInterface
        fun error(id: String, msg: String) {
            val cb = pending.remove(id) ?: return
            main.post { cb(null, msg) }
        }

        @JavascriptInterface
        fun log(msg: String) { Log.i("JsSpider", msg) }

        /** 同步请求:JS 线程调用,返回 JSON 字符串 {code,content,headers}。 */
        @JavascriptInterface
        fun req(url: String, optionsJson: String): String {
            return try {
                val opt = if (optionsJson.isBlank()) JSONObject() else JSONObject(optionsJson)
                val conn = ShellProxy.openConnection(url)
                conn.connectTimeout = opt.optInt("timeout", 15000).coerceIn(1000, 60000)
                conn.readTimeout = conn.connectTimeout
                conn.instanceFollowRedirects = opt.optBoolean("redirect", true)
                conn.requestMethod = opt.optString("method", "GET").uppercase()
                var hasUa = false
                val headers = opt.optJSONObject("headers")
                headers?.keys()?.forEach { k ->
                    if (k.equals("User-Agent", true)) hasUa = true
                    conn.setRequestProperty(k, headers.optString(k))
                }
                if (!hasUa) conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")
                val data = opt.optString("data", "")
                if (data.isNotEmpty() && conn.requestMethod != "GET") {
                    conn.doOutput = true
                    val bytes = if (opt.optString("dataType") == "base64")
                        Base64.decode(data, Base64.DEFAULT) else data.toByteArray(Charsets.UTF_8)
                    conn.outputStream.use { it.write(bytes) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.readBytes() ?: ByteArray(0)
                val respHeaders = JSONObject()
                conn.headerFields.forEach { (k, v) ->
                    if (k != null && v.isNotEmpty()) respHeaders.put(k.lowercase(), v[0])
                }
                conn.disconnect()
                JSONObject().put("code", code)
                    .put("content", String(body, Charsets.UTF_8))
                    .put("headers", respHeaders).toString()
            } catch (e: Exception) {
                JSONObject().put("code", 0).put("content", "")
                    .put("error", SpiderManager.describeError(e)).toString()
            }
        }
    }

    val bridge = Bridge()

    private fun bootstrap(key: String): String = """
        window.__siteKey = ${JSONObject.quote(key)};
        window.console = window.console || {};
        ['log','info','warn','error','debug'].forEach(function(k){
          var old = console[k];
          console[k] = function(){ try{ AndroidBridge.log([].slice.call(arguments).map(function(a){
            return typeof a==='object'?JSON.stringify(a):String(a);}).join(' ')); }catch(e){}
            if(old) old.apply(console, arguments); };
        });
        window.req = function(url, options){
          var r = JSON.parse(AndroidBridge.req(String(url), JSON.stringify(options||{})));
          return r;
        };
        window.request = window.req;
        window.getProxyUrl = function(){ return 'http://127.0.0.1:9978/proxy?do=py&siteKey=' + window.__siteKey + '&'; };
        window.local = {
          get: function(k){ try{ return localStorage.getItem(k); }catch(e){ return null; } },
          set: function(k,v){ try{ localStorage.setItem(k,v); }catch(e){} },
          delete: function(k){ try{ localStorage.removeItem(k); }catch(e){} }
        };
        window._ = window._ || {};
        window.dayjs = window.dayjs || function(){ return { format: function(){ return ''; } }; };
        window.Uri = window.Uri || function(u){ return u; };
        window.load = window.load || function(){ throw new Error('cheerio load 暂不支持'); };
    """.trimIndent()

    /** 把 CatVod ES module 风格转成普通脚本。 */
    fun transform(src: String): String {
        var s = src
        // 去掉 import 语句(单行与多行)
        s = s.replace(Regex("(?m)^\\s*import\\s+[\\s\\S]*?from\\s+['\"][^'\"]+['\"];?\\s*$"), "")
        s = s.replace(Regex("(?m)^\\s*import\\s+['\"][^'\"]+['\"];?\\s*$"), "")
        val names = mutableListOf<String>()
        Regex("(?:export\\s+)?(?:async\\s+)?function\\s+(init|home|homeVod|category|detail|search|play|proxy|isVideoFormat|manualVideoCheck)\\s*\\(")
            .findAll(s).forEach { names.add(it.groupValues[1]) }
        s = s.replace(Regex("export\\s+default\\s+"), "window.__spider = ")
        // NodeJS 风格 JS 包:module.exports = {...} 同样接成 spider
        // (依赖 Node 内置模块的包仍跑不了,导入/检测时会明确提示)
        s = s.replace(Regex("module\\.exports\\s*=\\s*"), "window.__spider = ")
        s = s.replace(Regex("export\\s+(async\\s+function)"), "$1")
        s = s.replace(Regex("export\\s+(function)"), "$1")
        s = s.replace(Regex("export\\s+(const|let|var)"), "$1")
        s = s.replace(Regex("(?m)^\\s*export\\s*\\{[^}]*\\};?\\s*$"), "")
        val sb = StringBuilder(s)
        sb.append("\n;if(!window.__spider){window.__spider={};")
        for (n in names.distinct()) sb.append("if(typeof $n==='function')window.__spider.$n=$n;")
        sb.append("}")
        sb.append("\n;if(typeof __jsEvalReturn==='function'&&!window.__spider.home){try{window.__spider=__jsEvalReturn();}catch(e){}}")
        return sb.toString()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun load(ctx: Context, key: String, apiUrl: String, extend: String, cb: (String?) -> Unit) {
        appCtx = ctx.applicationContext
        // JS 引擎可选:设置 js_engine=quickjs 时先试 QuickJS,失败自动回退 WebView
        val prefs = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
        // QuickJS 插件被停用(插件页长按移除)就只走 WebView
        val engine = if (prefs.getBoolean("plugin_disabled_quickjs", false))
            "webview" else prefs.getString("js_engine", "webview") ?: "webview"
        if (engine == "quickjs") {
            QuickJsSpider.load(ctx, key, apiUrl, extend) { err ->
                if (err == null) cb(null)
                else {
                    Log.i("JsSpider", "QuickJS 加载失败回退 WebView: $err")
                    loadWebView(ctx, key, apiUrl, extend, cb)
                }
            }
            return
        }
        loadWebView(ctx, key, apiUrl, extend, cb)
    }

    private fun loadWebView(ctx: Context, key: String, apiUrl: String, extend: String, cb: (String?) -> Unit) {
        Thread {
            var err: String? = null
            var code: String? = null
            try {
                val dir = File(ctx.filesDir, "spiders").apply { mkdirs() }
                val file = File(dir, key.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".js")
                if (file.exists() && file.length() > 0) {
                    // 缓存优先秒开,后台刷新下次用新版
                    Thread {
                        try {
                            val bytes = SpiderManager.httpGetBytes(apiUrl, 20000)
                            if (bytes.isNotEmpty() &&
                                !bytes.contentEquals(file.readBytes())) file.writeBytes(bytes)
                        } catch (e: Exception) { }
                    }.start()
                } else {
                    val bytes = SpiderManager.httpGetBytes(apiUrl, 20000)
                    if (bytes.isNotEmpty()) file.writeBytes(bytes)
                }
                code = file.readText(Charsets.UTF_8)
                // hawk/Hamo 的 .hjs 是 AES-256-GCM 加密信封 {ver,alg,iv,cipher},
                // 解密密钥在 Hamo/映匣 App 内、订阅里不下发,壳子暂时解不开。
                val trimmed = code.trim()
                if (trimmed.startsWith("{")) {
                    val env = try { JSONObject(trimmed) } catch (e: Exception) { null }
                    if (env != null && env.has("cipher") && env.has("iv")) {
                        throw Exception("hawk 加密源(.hjs " + env.optString("alg", "AES") +
                            ")密钥在原 App 内,壳子暂无法解密;配置和站列表已能加载")
                    }
                }
            } catch (e: Exception) {
                err = SpiderManager.describeError(e)
            }
            val src = code; val e0 = err
            if (src == null) { main.post { cb(e0 ?: "JS 源下载失败") }; return@Thread }
            main.post {
                try {
                    val wv = WebView(ctx.applicationContext)
                    wv.settings.javaScriptEnabled = true
                    wv.settings.domStorageEnabled = true
                    wv.addJavascriptInterface(bridge, "AndroidBridge")
                    webViews[key]?.destroy()
                    webViews[key] = wv
                    wv.loadDataWithBaseURL("about:blank", "<html><body></body></html>", "text/html", "utf-8", null)
                    wv.postDelayed({
                        val script = bootstrap(key) + "\n" + transform(src) +
                            "\n;window.__ready = !!(window.__spider && (window.__spider.home || window.__spider.category));"
                        wv.evaluateJavascript(script) { v ->
                            // 调 init(extend),ext 可能是 JSON 字符串
                            val extJson = try {
                                val t = extend.trim()
                                if (t.startsWith("{") || t.startsWith("[")) t else JSONObject.quote(extend)
                            } catch (e: Exception) { JSONObject.quote(extend) }
                            callInternal(key, "init", "[$extJson]") { _, initErr ->
                                cb(initErr) // init 失败也报,成功 null
                            }
                        }
                    }, 300)
                } catch (e: Exception) {
                    cb(SpiderManager.describeError(e))
                }
            }
        }.start()
    }

    private val methodMap = mapOf(
        "homeContent" to "home", "homeVideoContent" to "homeVod",
        "categoryContent" to "category", "detailContent" to "detail",
        "searchContent" to "search", "playerContent" to "play"
    )

    fun call(key: String, method: String, args: JSONArray, cb: (JSONObject?, String?) -> Unit) {
        if (QuickJsSpider.has(key)) { QuickJsSpider.call(key, method, args, cb); return }
        val jsMethod = methodMap[method] ?: method
        // detail: py 传 [ids数组],JS 传单个 id
        val jsArgs = if (method == "detailContent") {
            val ids = args.optJSONArray(0)
            JSONArray().put(ids?.optString(0) ?: args.optString(0))
        } else args
        callInternal(key, jsMethod, jsArgs.toString()) { result, err ->
            if (result != null && method == "playerContent") normalizePlay(result)
            cb(result, err)
        }
    }

    fun normalizePlay(r: JSONObject) {
        // header 可能是字符串或对象,统一成对象;url 可能是数组
        val h = r.opt("header")
        if (h is String && h.isNotBlank()) {
            try { r.put("header", JSONObject(h)) } catch (e: Exception) { r.put("header", JSONObject()) }
        }
        val u = r.opt("url")
        if (u is JSONArray) {
            var picked = ""
            for (i in 0 until u.length()) {
                val s = u.optString(i)
                if (s.startsWith("http")) { picked = s; break }
            }
            r.put("url", picked)
        }
        if (!r.has("parse")) r.put("parse", 0)
    }

    private fun callInternal(key: String, jsMethod: String, argsJson: String,
                             cb: (JSONObject?, String?) -> Unit) {
        val wv = webViews[key]
        if (wv == null) { cb(null, "JS 源未加载"); return }
        val id = "c" + seq.incrementAndGet()
        pending[id] = cb
        val script = """
            (async function(){
              try{
                var sp = window.__spider;
                if(!sp) throw new Error('JS 源未初始化');
                var fn = sp[${JSONObject.quote(jsMethod)}];
                if(typeof fn !== 'function'){
                  if(${JSONObject.quote(jsMethod)}==='init' || ${JSONObject.quote(jsMethod)}==='homeVod'){
                    AndroidBridge.result('$id', '{}'); return;
                  }
                  throw new Error('JS 源没有 $jsMethod 方法');
                }
                var args = $argsJson;
                var r = await fn.apply(sp, args);
                if(typeof r === 'string'){ AndroidBridge.result('$id', r); }
                else AndroidBridge.result('$id', JSON.stringify(r === undefined ? {} : r));
              }catch(e){
                AndroidBridge.error('$id', String(e && e.stack || e));
              }
            })();
        """.trimIndent()
        main.post { wv.evaluateJavascript(script, null) }
        // 超时兜底
        main.postDelayed({
            pending.remove(id)?.let { it(null, "JS 调用超时($jsMethod)") }
        }, 60000)
    }

    /** 本地代理:同步等待 JS proxy(params),返回 (status, ctype, body)。 */
    fun proxyCall(key: String, params: JSONObject): Triple<Int, String, ByteArray> {
        if (QuickJsSpider.has(key)) return QuickJsSpider.proxyCall(key, params)
        val latch = CountDownLatch(1)
        var out = Triple(502, "text/plain", "js proxy error".toByteArray())
        callInternal(key, "proxy", JSONArray().put(params).toString()) { result, err ->
            try {
                if (result != null) {
                    val list = result.optJSONArray("list")
                    if (list != null && list.length() >= 3) {
                        // CatVod proxy 返回 [status, ctype, body] 或 [status, ctype, body, headers]
                        val bodyStr = list.optString(2)
                        val body = try {
                            if (bodyStr.startsWith("base64://"))
                                Base64.decode(bodyStr.removePrefix("base64://"), Base64.DEFAULT)
                            else bodyStr.toByteArray(Charsets.UTF_8)
                        } catch (e: Exception) { bodyStr.toByteArray(Charsets.UTF_8) }
                        out = Triple(list.optInt(0, 200), list.optString(1, "application/octet-stream"), body)
                    } else if (result.has("content") || result.has("body")) {
                        out = Triple(result.optInt("status", 200),
                            result.optString("ctype", "application/octet-stream"),
                            result.optString("content", result.optString("body")).toByteArray(Charsets.UTF_8))
                    }
                } else if (err != null) {
                    out = Triple(502, "text/plain", err.toByteArray())
                }
            } finally {
                latch.countDown()
            }
        }
        latch.await(30, TimeUnit.SECONDS)
        return out
    }
}
