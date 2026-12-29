package com.zaier.shell

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import app.cash.quickjs.QuickJs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * QuickJS 可选 JS 引擎(app.cash.quickjs 0.9.2)。
 * CatVod JS 源多为 async 函数 + 同步 req:这里把 async/await 剥掉后同步执行,
 * req 桥与 WebView 版共用 JsSpider.Bridge。剥不干净/用到 WebView 独有 API 的源会报错,
 * JsSpider.load 捕获后自动回退 WebView 引擎,不影响进站。
 */
object QuickJsSpider {
    private val main = Handler(Looper.getMainLooper())
    private val engines = ConcurrentHashMap<String, QuickJs>()
    // QuickJs 实例非线程安全:每个站固定单线程执行
    private val executors = ConcurrentHashMap<String, java.util.concurrent.ExecutorService>()

    interface BridgeApi {
        fun req(url: String, optionsJson: String): String
        fun log(msg: String)
    }

    private val bridgeApi = object : BridgeApi {
        override fun req(url: String, optionsJson: String): String =
            JsSpider.bridge.req(url, optionsJson)
        override fun log(msg: String) { Log.i("QuickJsSpider", msg) }
    }

    fun has(key: String): Boolean = engines.containsKey(key)

    private fun bootstrap(key: String): String = """
        var window = globalThis;
        var self = globalThis;
        window.__siteKey = ${JSONObject.quote(key)};
        var console = {
          log: function(){ AndroidBridge.log([].slice.call(arguments).map(function(a){
            return typeof a==='object'?JSON.stringify(a):String(a);}).join(' ')); },
          info: function(){}, warn: function(){}, error: function(){}, debug: function(){}
        };
        window.console = console;
        window.req = function(url, options){
          return JSON.parse(AndroidBridge.req(String(url), JSON.stringify(options||{})));
        };
        window.request = window.req;
        window.getProxyUrl = function(){ return 'http://127.0.0.1:9978/proxy?do=py&siteKey=' + window.__siteKey + '&'; };
        var __ls = {};
        window.localStorage = {
          getItem: function(k){ return __ls.hasOwnProperty(k) ? __ls[k] : null; },
          setItem: function(k,v){ __ls[k] = String(v); },
          removeItem: function(k){ delete __ls[k]; }
        };
        window.local = {
          get: function(k){ return window.localStorage.getItem(k); },
          set: function(k,v){ window.localStorage.setItem(k,v); },
          delete: function(k){ window.localStorage.removeItem(k); }
        };
        window._ = window._ || {};
        window.dayjs = window.dayjs || function(){ return { format: function(){ return ''; } }; };
        window.Uri = window.Uri || function(u){ return u; };
        window.load = window.load || function(){ throw new Error('cheerio load 暂不支持'); };
        window.setTimeout = window.setTimeout || function(fn){ if(typeof fn==='function') fn(); return 0; };
        window.clearTimeout = window.clearTimeout || function(){};
        window.setInterval = window.setInterval || function(){ return 0; };
        window.clearInterval = window.clearInterval || function(){};
    """.trimIndent()

    /** 剥 async/await:req 是同步桥,剥掉后 async 函数变同步函数可直接取返回值。 */
    private fun deAsync(src: String): String = src
        .replace(Regex("""\basync\s+(?=function\b)"""), "")
        .replace(Regex("""\basync\s+(?=\()"""), "")
        .replace(Regex("""\bawait\s+"""), "")

    fun load(ctx: Context, key: String, apiUrl: String, extend: String,
             cb: (String?) -> Unit) {
        val exec = executors.getOrPut(key) { Executors.newSingleThreadExecutor() }
        exec.execute {
            var err: String? = null
            try {
                val dir = File(ctx.filesDir, "spiders").apply { mkdirs() }
                val file = File(dir, key.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".js")
                if (file.exists() && file.length() > 0) {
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
                val code = file.readText(Charsets.UTF_8)
                val trimmed = code.trim()
                if (trimmed.startsWith("{")) {
                    val env = try { JSONObject(trimmed) } catch (e: Exception) { null }
                    if (env != null && env.has("cipher") && env.has("iv")) {
                        throw Exception("hawk 加密源(.hjs " + env.optString("alg", "AES") +
                            ")密钥在原 App 内,壳子暂无法解密;配置和站列表已能加载")
                    }
                }
                engines.remove(key)?.let { try { it.close() } catch (e: Exception) { } }
                val qjs = QuickJs.create()
                qjs.set("AndroidBridge", BridgeApi::class.java, bridgeApi)
                qjs.evaluate(bootstrap(key), "bootstrap.js")
                qjs.evaluate(deAsync(JsSpider.transform(code)), "$key.js")
                val ready = qjs.evaluate(
                    "!!(window.__spider && (window.__spider.home || window.__spider.category))",
                    "ready.js")
                if (ready != true) throw Exception("QuickJS 未找到 __spider.home/category")
                engines[key] = qjs
                // init(extend)
                val extJson = try {
                    val t = extend.trim()
                    if (t.startsWith("{") || t.startsWith("[")) t else JSONObject.quote(extend)
                } catch (e: Exception) { JSONObject.quote(extend) }
                callSync(key, "init", "[$extJson]")
            } catch (e: Throwable) {
                engines.remove(key)?.let { try { it.close() } catch (_: Exception) { } }
                err = SpiderManager.describeError(e)
            }
            val e0 = err
            main.post { cb(e0) }
        }
    }

    private val methodMap = mapOf(
        "homeContent" to "home", "homeVideoContent" to "homeVod",
        "categoryContent" to "category", "detailContent" to "detail",
        "searchContent" to "search", "playerContent" to "play"
    )

    /** 同步调用(须在该站单线程内),返回结果 JSON 对象。 */
    private fun callSync(key: String, jsMethod: String, argsJson: String): JSONObject {
        val qjs = engines[key] ?: throw Exception("QuickJS 源未加载")
        val script = """
            (function(){
              var sp = window.__spider;
              if(!sp) throw new Error('JS 源未初始化');
              var fn = sp[${JSONObject.quote(jsMethod)}];
              if(typeof fn !== 'function'){
                if(${JSONObject.quote(jsMethod)}==='init' ||
                   ${JSONObject.quote(jsMethod)}==='homeVod') return '{}';
                throw new Error('JS 源没有 $jsMethod 方法');
              }
              var r = fn.apply(sp, $argsJson);
              if(r && typeof r.then === 'function')
                throw new Error('QuickJS 同步引擎不支持 Promise 结果,请切回 WebView 引擎');
              if(typeof r === 'string') return r;
              return JSON.stringify(r === undefined ? {} : r);
            })()
        """.trimIndent()
        val out = qjs.evaluate(script, "call-$jsMethod.js")?.toString() ?: "{}"
        val t = out.trim()
        return when {
            t.startsWith("{") -> JSONObject(t)
            t.startsWith("[") -> JSONObject().put("list", JSONArray(t))
            else -> JSONObject().put("value", t)
        }
    }

    fun call(key: String, method: String, args: JSONArray,
             cb: (JSONObject?, String?) -> Unit) {
        val jsMethod = methodMap[method] ?: method
        val jsArgs = if (method == "detailContent") {
            val ids = args.optJSONArray(0)
            JSONArray().put(ids?.optString(0) ?: args.optString(0))
        } else args
        val exec = executors[key]
        if (exec == null) { cb(null, "QuickJS 源未加载"); return }
        exec.execute {
            var result: JSONObject? = null; var err: String? = null
            try {
                result = callSync(key, jsMethod, jsArgs.toString())
                if (method == "playerContent") JsSpider.normalizePlay(result)
            } catch (e: Throwable) { err = SpiderManager.describeError(e) }
            val r = result; val e0 = err
            main.post { cb(r, e0) }
        }
    }

    fun proxyCall(key: String, params: JSONObject): Triple<Int, String, ByteArray> {
        val exec = executors[key]
            ?: return Triple(502, "text/plain", "quickjs proxy error".toByteArray())
        val future = exec.submit<Triple<Int, String, ByteArray>> {
            try {
                val result = callSync(key, "proxy", JSONArray().put(params).toString())
                val list = result.optJSONArray("list")
                if (list != null && list.length() >= 3) {
                    val bodyStr = list.optString(2)
                    val body = try {
                        if (bodyStr.startsWith("base64://"))
                            Base64.decode(bodyStr.removePrefix("base64://"), Base64.DEFAULT)
                        else bodyStr.toByteArray(Charsets.UTF_8)
                    } catch (e: Exception) { bodyStr.toByteArray(Charsets.UTF_8) }
                    Triple(list.optInt(0, 200),
                        list.optString(1, "application/octet-stream"), body)
                } else if (result.has("content") || result.has("body")) {
                    Triple(result.optInt("status", 200),
                        result.optString("ctype", "application/octet-stream"),
                        result.optString("content", result.optString("body"))
                            .toByteArray(Charsets.UTF_8))
                } else Triple(502, "text/plain", "quickjs proxy empty".toByteArray())
            } catch (e: Throwable) {
                Triple(502, "text/plain",
                    SpiderManager.describeError(e).toByteArray())
            }
        }
        return try { future.get(30, java.util.concurrent.TimeUnit.SECONDS) }
        catch (e: Exception) {
            Triple(502, "text/plain", "quickjs proxy timeout".toByteArray())
        }
    }
}
