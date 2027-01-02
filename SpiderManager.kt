package com.zaier.shell

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.provider.OpenableColumns
import android.os.Looper
import android.util.Base64
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.IDN
import java.net.URL
import java.util.concurrent.Executors

/** 统一管理 Chaquopy 与 Spider 调用:业务调用单线程串行,代理调用独立线程池。 */
object SpiderManager {
    private val main = Handler(Looper.getMainLooper())
    // 业务调用线程池:不同站并行(全局搜索 151 站串行排队是搜索慢的根因),
    // 同站靠 keyLocks 串行,防源内部状态并发冲突
    private val bizExecutor = Executors.newFixedThreadPool(12)
    private val keyLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private fun lockFor(key: String): Any = keyLocks.computeIfAbsent(key) { Any() }
    private val proxyExecutor = Executors.newFixedThreadPool(8) // 海报代理并发
    // 播放分片/播放列表走单独池:主页一屏海报代理排队时不堵视频分片(缓冲慢共因)
    private val streamProxyExecutor = Executors.newFixedThreadPool(4)
    @Volatile private var started = false
    private val jsKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val jarKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    @Volatile private var appCtx: Context? = null
    /** 当前接口全部站点目录(key/站名/apiUrl/ext):详情播不出来自动切源搜索用。 */
    data class SiteEntry(val key: String, val name: String,
                         val apiUrl: String, val ext: String)
    @Volatile var siteCatalog: List<SiteEntry> = emptyList()
    // 已加载源指纹(key|api|ext):重复进站/全局搜索直接复用,不再排队重下重载
    private val loadedSpiders = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    // 分类/推荐列表缓存(5分钟):切站回来/重进秒开,后台刷新
    private data class CachedResult(val at: Long, val json: String)
    private val resultCache = java.util.concurrent.ConcurrentHashMap<String, CachedResult>()
    private fun spiderFingerprint(key: String, apiUrl: String, extend: String) =
        "$key|$apiUrl|${extend.hashCode()}"

    /** 配置本地缓存:秒开先用缓存,后台刷新写回。 */
    fun configCacheFile(ctx: Context, url: String): File {
        val dir = File(ctx.filesDir, "config_cache").apply { mkdirs() }
        val name = java.security.MessageDigest.getInstance("MD5")
            .digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, "$name.bin")
    }
    fun readConfigCache(ctx: Context, url: String): ByteArray? = try {
        val f = configCacheFile(ctx, url)
        if (f.exists() && f.length() > 0) f.readBytes() else null
    } catch (e: Exception) { null }
    fun writeConfigCache(ctx: Context, url: String, bytes: ByteArray) {
        try { if (bytes.isNotEmpty()) configCacheFile(ctx, url).writeBytes(bytes) }
        catch (e: Exception) { }
    }
    private val dohCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 记录 app Context 供 DoH 读设置;各页 onCreate 调一次。 */
    fun initCtx(ctx: Context) {
        appCtx = ctx.applicationContext
        ShellProxy.apply(ctx) // 壳子单独代理:装全局 ProxySelector,保存后即时生效
        JarSpider.ensureTvDatabase(ctx) // guard 载荷开 databases/tv 前预建
        ProxyServer.start() // jar/py 播放代理地址靠 9978,进任何页都确保在跑
    }

    fun clearDohCache() { dohCache.clear() }

    /** 本地源重导入/删除后清已加载标记与源文件缓存,下次进站用新版。 */
    fun forgetSpider(ctx: Context, key: String) {
        loadedSpiders.removeIf { it.startsWith("$key|") }
        resultCache.keys.removeIf { it.startsWith("$key|") }
        val dir = File(ctx.filesDir, "spiders")
        val safe = key.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        File(dir, "$safe.py").delete()
        File(dir, "$safe.js").delete()
    }

    /** 批量检测用:绕过列表缓存真调一次。 */
    fun callNoCache(key: String, method: String, args: JSONArray,
                    cb: (JSONObject?, String?) -> Unit) = callInternal(key, method, args, cb)

    /** 站点 api 解析(相对地址按接口地址,jar 编码 jar://地址#csp_Xxx)。 */
    fun apiUrlOf(site: JSONObject, configUrl: String, spiderJar: String): String {
        val api = site.optString("api", "")
        if (api.startsWith("csp_")) {
            var jar = site.optString("jar", "").ifEmpty { spiderJar }
            if (jar.isNotEmpty()) {
                val u = jar.substringBefore(";")
                val rest = jar.substringAfter(";", "")
                val abs = resolveUrl(configUrl, u)
                jar = if (rest.isEmpty()) abs else "$abs;$rest"
            }
            return "jar://$jar#$api"
        }
        return resolveUrl(configUrl, api)
    }

    fun extOf(site: JSONObject): String {
        val ext = site.opt("ext")?.toString() ?: ""
        return if (ext == "null") "" else ext
    }

    /** 接口显示名:配置自带 name 记下来;没有就用文件名/域名推一个。 */
    fun saveConfigName(ctx: Context, url: String, name: String) {
        if (url.isEmpty() || name.isBlank()) return
        val prefs = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
        val map = try { JSONObject(prefs.getString("config_names", "{}")) }
                  catch (e: Exception) { JSONObject() }
        if (map.optString(url) != name) {
            map.put(url, name)
            prefs.edit().putString("config_names", map.toString()).apply()
        }
    }

    fun configDisplayName(ctx: Context, url: String): String {
        val prefs = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
        val saved = try { JSONObject(prefs.getString("config_names", "{}"))
            .optString(url) } catch (e: Exception) { "" }
        if (saved.isNotBlank()) return saved
        if (url.startsWith("file://")) {
            val f = Uri.parse(url).path?.substringAfterLast('/') ?: "本地接口"
            return f.substringBeforeLast('.').ifEmpty { "本地接口" }
        }
        val host = try { URL(normalizeUrl(url)).host } catch (e: Exception) { "" }
        val tail = url.substringBefore('?').substringAfterLast('/')
        return when {
            tail.isNotBlank() && host.isNotBlank() -> "$host/$tail"
            host.isNotBlank() -> host
            else -> url.take(40)
        }
    }

    /** 下拉刷新:清分类/推荐列表缓存,下次调用真重拉源站。 */
    fun clearListCache() { resultCache.clear() }


    /** 完整异常链:类名+message+cause 链+首个业务帧,绝不只报 message(null 时没法查)。 */
    fun describeError(t: Throwable?): String {
        if (t == null) return "未知错误"
        val sb = StringBuilder()
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 6) {
            if (depth > 0) sb.append(" <- ")
            sb.append(cur.javaClass.simpleName)
            cur.message?.let { if (it.isNotBlank()) sb.append(": ").append(it) }
            cur = cur.cause
            depth++
        }
        val frame = t.stackTrace.firstOrNull {
            !it.className.startsWith("java.lang.reflect") &&
                !it.className.startsWith("jdk.internal.reflect")
        } ?: t.stackTrace.firstOrNull()
        frame?.let { sb.append(" @").append(it.className.substringAfterLast('.'))
            .append('.').append(it.methodName).append(':').append(it.lineNumber) }
        return sb.toString()
    }

    /**
     * 统一错误文案:err 优先;err 为空/字面 "null" 时从 result 的
     * msg/message/value 里取;再没有就用 fallback。杜绝界面显示「失败: null」。
     */
    /** 报错大白话:整段英文Traceback不糊脸上,只留一句人话,技术细节不显示。 */
    fun friendlyError(err: String?, siteName: String = ""): String {
        val e = err ?: ""
        val name = siteName.replace(Regex("^[^\u4e00-\u9fffA-Za-z0-9]+"), "")
            .replace(Regex("^\\[[^\\]]+\\]"), "").trim()
            .ifEmpty { "这个站" }
        return when {
            e.contains("人机验证") || e.contains("Just a moment") ||
                e.contains("challenge", true) -> "$name 触发人机验证，稍后重试"
            e.contains("timeout", true) || e.contains("timed out", true) ||
                e.contains("超时") -> "$name 连接超时，稍后重试"
            e.contains("UnknownHost") || e.contains("Unable to resolve") ->
                "$name 地址连不上，检查网络或换站"
            e.contains("502") || e.contains("503") || e.contains("Bad gateway", true) ->
                "$name 服务器暂时挂了，稍后重试"
            e.contains("404") -> "$name 内容找不到了，换个站试试"
            e.contains("403") -> "$name 被站点拒绝了，稍后重试"
            else -> {
                // 只取最后一行人话,去掉Traceback/File/异常类名前缀
                val line = e.lines().map { it.trim() }
                    .lastOrNull { it.isNotEmpty() && !it.startsWith("Traceback") &&
                        !it.startsWith("File ") && !it.startsWith("at ") } ?: ""
                val msg = line.replace(Regex("^[A-Za-z_.]+(Error|Exception):\\s*"), "")
                if (msg.isNotEmpty() && msg.length <= 60 &&
                    msg.any { it.code in 0x4e00..0x9fff }) msg
                else "$name 加载失败，稍后重试"
            }
        }
    }

    fun resultError(result: JSONObject?, err: String?, fallback: String): String {
        val e = err?.trim()
        if (!e.isNullOrEmpty() && e != "null") return friendlyError(e)
        if (result != null) {
            for (k in listOf("msg", "message", "error", "value")) {
                val v = result.opt(k)
                if (v != null && v != JSONObject.NULL) {
                    val t = v.toString().trim()
                    if (t.isNotEmpty() && t != "null") return friendlyError(t)
                }
            }
            // 原始 JSON 不糊脸上,只说大白话
            if (result.length() > 0) return fallback
        }
        return fallback
    }

    fun ensurePython(ctx: Context) {
        initCtx(ctx)
        if (!started) {
            synchronized(this) {
                if (!started) {
                    if (!Python.isStarted()) Python.start(AndroidPlatform(ctx.applicationContext))
                    started = true
                    ShellProxy.applyPython() // py 源 requests 走代理环境变量
                }
            }
        }
    }

    private fun runner() = Python.getInstance().getModule("runner")

    /** 下载 py(失败用缓存)并加载;回调在主线程,error 为 null 表示成功。 */
    fun loadSpider(ctx: Context, key: String, apiUrl: String, extend: String,
                   cb: (String?) -> Unit) {
        // 插件页长按移除=停用:对应引擎的源直接报错,不偷偷照跑
        val prefs = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
        val apiPath0 = apiUrl.substringBefore('?')
        val disabledPlugin = when {
            JarSpider.isJarApi(apiUrl) -> "jar" to "Jar"
            apiPath0.endsWith(".js", true) || apiPath0.endsWith(".hjs", true) ->
                "js" to "JS"
            else -> "python" to "Python"
        }
        if (prefs.getBoolean("plugin_disabled_" + disabledPlugin.first, false)) {
            cb(disabledPlugin.second + " 插件已停用,去设置→插件长按重新启用")
            return
        }
        val fingerprint = spiderFingerprint(key, apiUrl, extend)
        if (loadedSpiders.contains(fingerprint)) { cb(null); return } // 已加载秒回
        if (JarSpider.isJarApi(apiUrl)) {
            jarKeys.add(key); jsKeys.remove(key)
            bizExecutor.execute {
              synchronized(lockFor(key)) {
                var err: String? = null
                try { JarSpider.load(ctx, key, apiUrl, extend); loadedSpiders.add(fingerprint) }
                catch (e: Throwable) { err = describeError(e) }
                val e2 = err; main.post { cb(e2) }
              }
            }
            return
        }
        jarKeys.remove(key)
        val apiPath = apiUrl.substringBefore('?')
        if (apiPath.endsWith(".js", true) || apiPath.endsWith(".hjs", true)) {
            jsKeys.add(key)
            JsSpider.load(ctx, key, apiUrl, extend) { err ->
                if (err == null) loadedSpiders.add(fingerprint)
                cb(err)
            }
            return
        }
        jsKeys.remove(key)
        ensurePython(ctx)
        bizExecutor.execute {
          synchronized(lockFor(key)) {
            var err: String? = null
            try {
                val dir = File(ctx.filesDir, "spiders").apply { mkdirs() }
                val file = File(dir, key.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".py")
                if (file.exists() && file.length() > 0) {
                    // 缓存若是加密格式先解开(正常写的是明文)
                    val cached = file.readBytes()
                    if (ZaierCrypto.isEncrypted(cached))
                        file.writeBytes(ZaierCrypto.maybeDecrypt(cached))
                    // 缓存优先秒开;后台刷新源文件,下次进站用新版
                    proxyExecutor.execute {
                        try {
                            val bytes = ZaierCrypto.maybeDecrypt(
                                httpGetBytes(apiUrl, 15000))
                            if (bytes.isNotEmpty() &&
                                !bytes.contentEquals(file.readBytes())) file.writeBytes(bytes)
                        } catch (e: Exception) { }
                    }
                } else {
                    val bytes = ZaierCrypto.maybeDecrypt(
                        httpGetBytes(apiUrl, 15000))
                    if (bytes.isNotEmpty()) file.writeBytes(bytes)
                }
                val ret = runner().callAttr("load", key, file.absolutePath, extend).toString()
                val obj = JSONObject(ret)
                if (!obj.optBoolean("ok")) err = resultError(obj, obj.optString("error", ""), "加载失败")
                else loadedSpiders.add(fingerprint)
            } catch (e: Exception) {
                err = describeError(e)
            }
            val e2 = err
            main.post { cb(e2) }
          }
        }
    }

    /**
     * 调 Spider 方法。分类/推荐(homeContent/homeVideoContent/categoryContent)
     * 5分钟内命中缓存秒回,同时后台真调刷新缓存;详情/搜索/播放不缓存。
     */
    fun call(key: String, method: String, args: JSONArray,
             cb: (JSONObject?, String?) -> Unit) {
        val cacheable = method == "homeContent" || method == "homeVideoContent" ||
            method == "categoryContent"
        if (!cacheable) { callInternal(key, method, args, cb); return }
        val cacheKey = "$key|$method|$args"
        val hit = resultCache[cacheKey]
        if (hit != null && System.currentTimeMillis() - hit.at < 5 * 60 * 1000) {
            val cached = try { JSONObject(hit.json) } catch (e: Exception) { null }
            if (cached != null) {
                main.post { cb(cached, null) }
                callInternal(key, method, args) { result, _ ->
                    if (result != null) resultCache[cacheKey] =
                        CachedResult(System.currentTimeMillis(), result.toString())
                }
                return
            }
        }
        callInternal(key, method, args) { result, err ->
            if (result != null) resultCache[cacheKey] =
                CachedResult(System.currentTimeMillis(), result.toString())
            cb(result, err)
        }
    }

    private fun callInternal(key: String, method: String, args: JSONArray,
             cb: (JSONObject?, String?) -> Unit) {
        if (jarKeys.contains(key)) {
            bizExecutor.execute {
              synchronized(lockFor(key)) {
                var result: JSONObject? = null; var err: String? = null
                try { result = JarSpider.call(key, method, args) }
                catch (e: Throwable) { err = describeError(e) }
                val r2 = result; val e2 = err; main.post { cb(r2, e2) }
              }
            }
            return
        }
        if (jsKeys.contains(key)) { JsSpider.call(key, method, args, cb); return }
        bizExecutor.execute {
          synchronized(lockFor(key)) {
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
                } else err = resultError(obj, obj.optString("error", ""), "调用失败")
            } catch (e: Exception) {
                err = describeError(e)
            }
            val r2 = result; val e2 = err
            main.post { cb(r2, e2) }
          }
        }
    }

    /**
     * 本地代理路由:同步阻塞,由 ProxyServer 线程调用。
     * siteKey 优先;没有时 do 若是已加载站 key 就用它;
     * do=spider/jar 或什么都没有(jar 源硬编码地址)路由到当前 jar 站。
     */
    fun proxyRoute(params: JSONObject): JarSpider.ProxyResp {
        val siteKey = params.optString("siteKey")
        val doParam = params.optString("do")
        val key = when {
            siteKey.isNotEmpty() -> siteKey
            jarKeys.contains(doParam) || jsKeys.contains(doParam) -> doParam
            JarSpider.hasEntry(doParam) -> doParam
            else -> JarSpider.currentKey()
        }
        if (key.isEmpty()) return JarSpider.ProxyResp(400, "text/plain",
            "missing siteKey".toByteArray())
        if (jarKeys.contains(key) || JarSpider.hasEntry(key))
            return try { JarSpider.proxy(key, params) }
            catch (e: Throwable) { JarSpider.ProxyResp(502, "text/plain",
                ("jar proxy error: " + describeError(e)).toByteArray()) }
        if (jsKeys.contains(key)) {
            val t = JsSpider.proxyCall(key, params)
            return JarSpider.ProxyResp(t.first, t.second, t.third)
        }
        return try {
            val isImg = params.optString("type") == "img"
            val future = (if (isImg) proxyExecutor else streamProxyExecutor)
                .submit<JarSpider.ProxyResp> {
                val ret = runner().callAttr("proxy", key, params.toString()).toString()
                val obj = JSONObject(ret)
                JarSpider.ProxyResp(obj.optInt("status", 502),
                    obj.optString("ctype", "application/octet-stream"),
                    Base64.decode(obj.optString("body_b64", ""), Base64.DEFAULT))
            }
            future.get()
        } catch (e: Exception) {
            JarSpider.ProxyResp(502, "text/plain",
                ("proxy error: " + describeError(e)).toByteArray())
        }
    }

    /** 中文域名转 punycode:www.饭太硬.cc -> www.xn--sss604efuw.cc,其余原样。 */
    fun normalizeUrl(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return s
        val m = Regex("""^([A-Za-z][A-Za-z0-9+.-]*://)([^/?#]*)(.*)$""",
            RegexOption.DOT_MATCHES_ALL).matchEntire(s) ?: return s
        val (scheme, authority, rest) = m.destructured
        val at = authority.lastIndexOf('@')
        val userInfo = if (at >= 0) authority.substring(0, at + 1) else ""
        val hostPort = if (at >= 0) authority.substring(at + 1) else authority
        if (hostPort.startsWith("[")) return s // IPv6 不转
        val colon = hostPort.lastIndexOf(':')
        val host = if (colon >= 0) hostPort.substring(0, colon) else hostPort
        val port = if (colon >= 0) hostPort.substring(colon) else ""
        val asciiHost = if (host.isEmpty() || host.all { it.code < 128 }) host
            else try { IDN.toASCII(host) } catch (e: Exception) { host }
        // 路径里的中文等非 ASCII 字符百分号编码(hawk 的 .hjs 地址带中文文件名)
        val encodedRest = buildString {
            for (c in rest) {
                if (c.code < 128 && c !in " \"<>\\^`{|}") append(c)
                else if (c.code < 128)
                    append(String.format("%%%02X", c.code))
                else for (b in c.toString().toByteArray(Charsets.UTF_8))
                    append(String.format("%%%02X", b.toInt() and 0xFF))
            }
        }
        return scheme + userInfo + asciiHost + port + encodedRest
    }

    /** 相对地址按基准解析,基准和目标都先做 IDN 转码。 */
    fun resolveUrl(base: String, rel: String): String {
        val r = normalizeUrl(rel)
        if (Regex("^[A-Za-z][A-Za-z0-9+.-]*://").containsMatchIn(r)) return r
        return try { URL(URL(normalizeUrl(base)), r).toString() }
               catch (e: Exception) { r }
    }

    /**
     * 解析配置:纯 JSON 直接解析;伪装成图片的配置(嗷呜/饭太硬等接口)
     * JSON 藏在图片数据后面——先提取平衡的 {...} 子串,
     * 再试图片尾巴追加的 Base64 段解码后解析。
     */
    fun parseConfig(bytes: ByteArray): JSONObject {
        // 崽播加密接口自动解密;明文接口原样兼容
        val plain = ZaierCrypto.maybeDecrypt(bytes)
        val cfg = parseJsonText(String(plain, Charsets.UTF_8), 0)
            ?: throw Exception("配置不是有效 JSON(可能是网页或已失效)")
        return normalizeConfig(cfg)
    }

    /**
     * hawk/Hamo 订阅格式兼容:顶层没有 sites/lives/spider,
     * 是 {name, author, id, schemaVersion, modules:[{id,name,type,url,version,icon}]}。
     * 把 modules 转成 sites(key=id, api=url),其余字段原样保留。
     * 注意模块 url 多为 .hjs(AES-256-GCM 加密 JS),解密在 JsSpider 里处理/报错。
     */
    private fun normalizeConfig(cfg: JSONObject): JSONObject {
        val modules = cfg.optJSONArray("modules") ?: return cfg
        if (cfg.optJSONArray("sites")?.length()?.let { it > 0 } == true) return cfg
        val sites = JSONArray()
        for (i in 0 until modules.length()) {
            val m = modules.optJSONObject(i) ?: continue
            val url = m.optString("url", "")
            if (url.isEmpty()) continue
            val type = m.optString("type", "source")
            if (type.isNotEmpty() && type != "source") continue
            // .hjs 是 AES-256-GCM 加密源,密钥在 Hamo 客户端里壳子没有;
            // 与崽源同名的站改走崽源同名 py 源(爸爸自己的源),点站能出列表。
            // 没同名的保留 .hjs,进站时 JsSpider 给大白话报错,不假装能播。
            val mapped = HAWK_MAP[normSiteName(m.optString("name", ""))]
            sites.put(JSONObject()
                .put("key", mapped?.first ?: m.optString("id", "hawk$i"))
                .put("name", m.optString("name", "站点$i"))
                .put("type", 3)
                .put("api", if (mapped != null)
                    "https://cdn.jsdelivr.net/gh/hongboliu606-lab/tvbox@main/" +
                        mapped.second else url)
                .put("searchable", 1)
                .put("quickSearch", 1)
                .put("filterable", 1)
                .put("ext", JSONObject()
                    .put("id", m.optString("id", ""))
                    .put("version", m.optString("version", ""))
                    .put("icon", m.optString("icon", ""))
                    .toString()))
        }
        if (sites.length() > 0) cfg.put("sites", sites)
        return cfg
    }

    /** 像不像 TVBox 配置(防提取时误取内层站点对象)。 */
    private fun isConfig(o: JSONObject): Boolean =
        o.has("sites") || o.has("lives") || o.has("urls") || o.has("spider") ||
        o.has("modules")

    private fun parseJsonText(text: String, depth: Int): JSONObject? {
        val t = text.trim().trimStart('﻿')
        var fallback: JSONObject? = null
        try {
            val o = JSONObject(t)
            if (isConfig(o)) return o else fallback = o
        } catch (e: Exception) { }
        // 配置里可能有 // 注释行(饭太硬),去掉整行注释再试
        val noComment = t.lines().filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        if (noComment != t) {
            try {
                val o = JSONObject(noComment)
                if (isConfig(o)) return o else if (fallback == null) fallback = o
            } catch (e: Exception) { }
        }
        // 提取平衡括号的 JSON 对象子串(字符串/转义感知),只认配置形状
        var idx = t.indexOf('{')
        var attempts = 0
        while (idx >= 0 && attempts < 50) {
            attempts++
            val end = balancedEnd(t, idx)
            if (end > idx) {
                try {
                    val o = JSONObject(t.substring(idx, end + 1))
                    if (isConfig(o)) return o
                    if (fallback == null) fallback = o
                } catch (e: Exception) { }
            }
            idx = t.indexOf('{', idx + 1)
        }
        // 兜底:第一个 { 到最后一个 }
        val first = t.indexOf('{'); val last = t.lastIndexOf('}')
        if (first >= 0 && last > first) {
            try {
                val o = JSONObject(t.substring(first, last + 1))
                if (isConfig(o)) return o
                if (fallback == null) fallback = o
            } catch (e: Exception) { }
        }
        // 图片尾巴追加的 Base64 JSON:取最长的几段试解码
        if (depth < 2) {
            val runs = Regex("[A-Za-z0-9+/=\\r\\n]{100,}").findAll(t)
                .map { it.value.replace(Regex("\\s"), "") }
                .filter { it.length >= 100 }
                .sortedByDescending { it.length }.take(5)
            for (run in runs) {
                if (run.length % 4 == 1) continue
                try {
                    val padded = run + "=".repeat((4 - run.length % 4) % 4)
                    val decoded = Base64.decode(padded, Base64.DEFAULT)
                    val o = parseJsonText(String(decoded, Charsets.UTF_8), depth + 1)
                    if (o != null && isConfig(o)) return o
                    if (o != null && fallback == null) fallback = o
                } catch (e: Exception) { }
            }
        }
        return fallback
    }

    /** 从 start 的 { 出发找配对的 },跳过字符串内括号;找不到返回 -1。 */
    private fun balancedEnd(t: String, start: Int): Int {
        var depth = 0; var inStr = false; var esc = false
        for (i in start until t.length) {
            val c = t[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
            } else when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return i }
            }
        }
        return -1
    }

    /**
     * DoH 解析:http 地址且设置开了 DoH 时,先经所选 DNS 查 A 记录,
     * 直连 IP 并带 Host 头,绕开运营商 DNS 污染。https 因证书/SNI 校验
     * 不改连接方式(仍系统解析);解析失败静默回退原地址。
     * 选项(参考图):阿里/腾讯v4v6/腾讯链接/360/谷歌走 DoH JSON 接口
     * (已实测返回 JSON);一一四与 LNDL 移动无公开 DoH,走 UDP DNS 直查。
     */
    private fun dohEndpoint(mode: String, host: String): String? = when (mode) {
        "ali" -> "https://dns.alidns.com/resolve?name=$host&type=A"
        "tencent" -> "https://doh.pub/dns-query?name=$host&type=A"
        "tencent_link" -> "https://1.12.12.12/dns-query?name=$host&type=A"
        "dns360" -> "https://doh.360.cn/resolve?name=$host&type=A"
        "google" -> "https://dns.google/resolve?name=$host&type=A"
        else -> null
    }

    /** UDP DNS 直查 A 记录(114/LNDL移动);失败返回 null。 */
    private fun udpDnsA(server: String, host: String): String? = try {
        val tid = (System.nanoTime() and 0xFFFF).toInt()
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v shr 8); out.write(v and 0xFF) }
        u16(tid); u16(0x0100); u16(1); u16(0); u16(0); u16(0)
        host.split('.').forEach { p ->
            val b = p.toByteArray(Charsets.UTF_8); out.write(b.size); out.write(b)
        }
        out.write(0); u16(1); u16(1)
        val sock = java.net.DatagramSocket()
        sock.soTimeout = 4000
        try {
            val q = out.toByteArray()
            sock.send(java.net.DatagramPacket(q, q.size,
                java.net.InetAddress.getByName(server), 53))
            val buf = ByteArray(2048)
            val pkt = java.net.DatagramPacket(buf, buf.size)
            sock.receive(pkt)
            val d = pkt.data
            fun rd16(i: Int) = ((d[i].toInt() and 0xFF) shl 8) or (d[i + 1].toInt() and 0xFF)
            if (pkt.length < 12 || rd16(0) != tid) null else {
                var pos = 12
                fun skipName() {
                    while (pos < pkt.length) {
                        val len = d[pos].toInt() and 0xFF
                        if (len == 0) { pos++; return }
                        if (len and 0xC0 == 0xC0) { pos += 2; return }
                        pos += len + 1
                    }
                }
                repeat(rd16(4)) { skipName(); pos += 4 }
                var found: String? = null
                repeat(rd16(6)) {
                    if (found == null && pos + 10 <= pkt.length) {
                        skipName()
                        val type = rd16(pos); val rdlen = rd16(pos + 8)
                        if (type == 1 && rdlen == 4 && pos + 14 <= pkt.length) {
                            found = (0..3).joinToString(".") {
                                (d[pos + 10 + it].toInt() and 0xFF).toString() }
                        }
                        pos += 10 + rdlen
                    }
                }
                found
            }
        } finally { sock.close() }
    } catch (e: Exception) { null }

    private fun dohResolve(mode: String, host: String): String? {
        val api = dohEndpoint(mode, host)
        if (api == null) {
            val servers = when (mode) {
                "dns114" -> listOf("114.114.114.114", "114.114.115.115")
                "lndl" -> listOf("211.137.32.178", "211.140.197.58")
                else -> return null
            }
            for (s in servers) udpDnsA(s, host)?.let { return it }
            return null
        }
        return try {
            val c = ShellProxy.openConnection(api)
            c.connectTimeout = 5000; c.readTimeout = 5000
            c.setRequestProperty("Accept", "application/dns-json")
            val text = try { String(c.inputStream.readBytes(), Charsets.UTF_8) }
                       finally { c.disconnect() }
            val ans = JSONObject(text).optJSONArray("Answer")
            var found: String? = null
            if (ans != null) for (i in 0 until ans.length()) {
                val a = ans.optJSONObject(i) ?: continue
                if (a.optInt("type") == 1) { found = a.optString("data"); break }
            }
            found
        } catch (e: Exception) { null }
    }

    private fun dohUrl(raw: String, useDoh: Boolean = true): Pair<String, String?> {
        if (!useDoh) return raw to null
        if (ShellProxy.current != null) return raw to null // 开代理时域名交代理解析,不走 DoH 直连 IP
        val ctx = appCtx ?: return raw to null
        val prefs = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
        // 直连优先且用户没手动选过 DoH 时,默认腾讯 DoH 解析,绕运营商 DNS 污染;
        // 用户在设置里明确选了「关闭」则尊重关闭
        val mode = if (prefs.contains("doh")) prefs.getString("doh", "off") ?: "off"
            else if (prefs.getBoolean("direct_first", true)) "tencent" else "off"
        if (mode == "off") return raw to null
        val u = try { URL(raw) } catch (e: Exception) { return raw to null }
        if (u.protocol != "http") return raw to null
        val host = u.host ?: return raw to null
        if (host.isEmpty() || host.all { it.isDigit() || it == '.' }) return raw to null
        val cacheKey = "$mode|$host"
        val ip = dohCache[cacheKey]
            ?: dohResolve(mode, host)?.also { dohCache[cacheKey] = it }
        if (ip.isNullOrEmpty()) return raw to null
        val port = if (u.port > 0) ":${u.port}" else ""
        val path = if (u.path.isNullOrEmpty()) "/" else u.path
        val query = if (u.query.isNullOrEmpty()) "" else "?${u.query}"
        return "http://$ip$port$path$query" to host
    }

    /**
     * 导入本地文件(json/txt/m3u):复制到壳子 files/imports 目录,
     * 返回可保存的地址。kind="vod" 点播接口(校验能解析出配置,
     * txt 里只有一个网址时直接用该网址);"live" 直播订阅(校验有
     * 频道行,只有一个网址时直接用该网址)。失败抛 Exception 说明原因。
     */
    fun importLocalFile(ctx: Context, uri: Uri, kind: String): String {
        var name = "import"
        try {
            ctx.contentResolver.query(uri,
                arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
        } catch (e: Exception) { }
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty() && ext !in listOf("json", "txt", "m3u", "m3u8"))
            throw Exception("只支持 json/txt/m3u 文件,这个是 .$ext")
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw Exception("无法读取所选文件")
        if (bytes.isEmpty()) throw Exception("文件是空的")
        if (bytes.size > 20 * 1024 * 1024) throw Exception("文件太大(超过20MB)")
        val text = String(bytes, Charsets.UTF_8).trim()
        // txt 里只放了一个网址:直接当在线地址用
        val onlyUrl = text.lines().map { it.trim() }
            .filter { it.isNotEmpty() }.singleOrNull()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        if (kind == "vod") {
            if (onlyUrl != null) return onlyUrl
            try { parseConfig(bytes) } catch (e: Exception) {
                throw Exception("这个文件不是有效的点播接口配置:${e.message}")
            }
        } else {
            if (onlyUrl != null) return onlyUrl
            val hasChannel = text.contains("#EXTINF") ||
                text.lines().any { l ->
                    val s = l.trim()
                    (s.contains(",") || s.contains("，")) &&
                        (s.contains("http://") || s.contains("https://") ||
                            s.contains("#genre#"))
                }
            if (!hasChannel)
                throw Exception("这个文件里没找到直播频道(m3u/txt 订阅)")
        }
        val safe = name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .ifEmpty { "import" }.take(60)
        val dir = File(ctx.filesDir, "imports").apply { mkdirs() }
        val out = File(dir, "${kind}_${System.currentTimeMillis()}_$safe")
        out.writeBytes(bytes)
        return Uri.fromFile(out).toString()
    }

    fun httpGetBytes(url: String, timeoutMs: Int, ua: String = ""): ByteArray {
        // 本地导入文件:file:// 或绝对路径直接读(接口/订阅/相对 py 都走这里)
        val trimmed = url.trim()
        if (trimmed.startsWith("file://") || trimmed.startsWith("/")) {
            val path = if (trimmed.startsWith("file://"))
                Uri.parse(trimmed).path ?: trimmed.removePrefix("file://")
            else trimmed
            val f = File(path)
            if (!f.exists()) throw Exception("本地文件不存在:$path")
            return f.readBytes()
        }
        // 国内直连优化:连接重置/超时自动重试(第二次不用 DoH 直连 IP,
        // 排除解析到坏 IP);GitHub 地址失败自动换 jsDelivr/gh-proxy
        // 国内镜像;都失败给开代理提示,不只甩 SocketException。
        // 尝试序列:(地址, 是否DoH直连IP, UA)。DoH 把域名换成 IP+Host 头,
        // 共享主机/CDN 按虚拟主机分流时直连 IP 会 404(别的壳子走系统 DNS
        // 就能开),所以 404 不能直接放弃,要换系统 DNS 再试;okhttp UA 被
        // WAF 按 UA 分流 404 时,最后换浏览器 UA 兜底。
        data class Att(val u: String, val doh: Boolean, val ua: String)
        val attempts = mutableListOf<Att>()
        val cands = cdnCandidates(normalizeUrl(url))
        attempts.add(Att(cands[0], true, ua))
        attempts.add(Att(cands[0], false, ua)) // 换系统 DNS 直连
        cands.drop(1).forEach { attempts.add(Att(it, true, ua)) }
        if (ua.isEmpty()) attempts.add(Att(cands[0], false,
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"))
        var lastErr: Exception? = null
        for ((i, att) in attempts.withIndex()) {
            try {
                // 非最后一次尝试收短超时,坏地址不长时间卡住
                val t = if (i < attempts.size - 1)
                    minOf(timeoutMs, 10000) else timeoutMs
                return httpGetOnce(att.u, t, att.ua, att.doh)
            } catch (e: Exception) {
                lastErr = e
                val msg = e.message ?: ""
                val httpCode = Regex("^HTTP (\\d+)").find(msg)
                    ?.groupValues?.get(1)?.toIntOrNull()
                // 4xx 也继续下一次尝试:DoH 直连 IP 的 404 换系统 DNS 可能就好,
                // okhttp UA 的 404 换浏览器 UA 可能就好;都试完才报最后一个错误
                if (httpCode != null && httpCode in 400..499 &&
                    i >= attempts.size - 1) throw e
                if (i < attempts.size - 1) {
                    try { Thread.sleep(if (i == 0) 400 else 900) }
                    catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt(); throw e
                    }
                }
            }
        }
        val err = lastErr ?: Exception("请求失败")
        throw Exception(directFailHint(err), err)
    }

    /** 失败提示:直连被重置/超时多半源站在境外,提示开代理。 */
    private fun directFailHint(e: Exception): String {
        val base = describeError(e)
        val netFail = e is java.net.SocketException ||
            e is java.net.SocketTimeoutException ||
            e is java.net.UnknownHostException ||
            e is javax.net.ssl.SSLException ||
            e is java.io.EOFException ||
            (e.message ?: "").contains("reset", true) ||
            (e.message ?: "").contains("timed out", true)
        if (!netFail) return base
        return if (ShellProxy.current != null)
            "经壳子代理仍连接失败,检查代理地址/节点是否可用。原始错误:$base"
        else
            "直连失败(连接被重置/超时),已自动重试并换镜像。" +
            "源站可能在境外:开代理软件,或在设置→代理填地址再试。原始错误:$base"
    }

    /**
     * GitHub 地址的国内镜像候选(原地址在前,镜像兜底):
     * raw.githubusercontent.com <-> cdn.jsdelivr.net/gh,
     * 再加 gh-proxy.com/gh-proxy.org。非 GitHub 地址只有原地址。
     */
    private fun cdnCandidates(url: String): List<String> {
        val out = mutableListOf<String>()
        try {
            val u = URL(url)
            val seg = u.path.trim('/').split('/')
            when (u.host.lowercase()) {
                "raw.githubusercontent.com" -> if (seg.size >= 4) {
                    // 国内直连优先:jsDelivr 在前,raw 兜底,再 gh-proxy
                    val jsd = "https://cdn.jsdelivr.net/gh/${seg[0]}/${seg[1]}" +
                        "@${seg[2]}/" + seg.drop(3).joinToString("/") +
                        (if (u.query.isNullOrEmpty()) "" else "?${u.query}")
                    out.add(jsd)
                    out.add(url)
                    out.add("https://gh-proxy.com/$url")
                    out.add("https://gh-proxy.org/$url")
                }
                "cdn.jsdelivr.net" -> if (seg.size >= 4 && seg[0] == "gh" &&
                        seg[2].contains('@')) {
                    // cdn 节点缓存最顽固(源更新了还给旧版),gcore/testingcf
                    // 节点更新快且国内直连,排前面;cdn 本体留作兜底
                    out.add(url.replace("cdn.jsdelivr.net", "gcore.jsdelivr.net"))
                    out.add(url.replace("cdn.jsdelivr.net", "testingcf.jsdelivr.net"))
                    out.add(url)
                    val repo = seg[2].substringBefore('@')
                    val branch = seg[2].substringAfter('@')
                    out.add("https://raw.githubusercontent.com/${seg[1]}/" +
                        "$repo/$branch/" + seg.drop(3).joinToString("/") +
                        (if (u.query.isNullOrEmpty()) "" else "?${u.query}"))
                    out.add("https://gh-proxy.com/$url")
                }
                "github.com" -> {
                    out.add(url)
                    out.add("https://gh-proxy.com/$url")
                    out.add("https://gh-proxy.org/$url")
                }
            }
        } catch (e: Exception) { }
        if (out.isEmpty()) out.add(url)
        return out.distinct()
    }

    private fun httpGetOnce(url: String, timeoutMs: Int, ua: String,
                            useDoh: Boolean): ByteArray {
        // 手动跟随重定向:HttpURLConnection 不跟 http<->https 跨协议跳转,
        // 嗷呜等接口 302 到 https 就报 HTTP 302。相对 Location 按当前
        // 逻辑地址解析;每跳重新走 normalizeUrl(中文域名)+dohUrl。
        var logical = normalizeUrl(url)
        var hops = 0
        while (true) {
            val (realUrl, hostHeader) = dohUrl(logical, useDoh)
            val conn = ShellProxy.openConnection(realUrl)
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            // 嗷呜/饭太硬等接口按 UA 分流:okhttp 才给配置,浏览器 UA 只给网页
            conn.setRequestProperty("User-Agent", ua.ifEmpty { "okhttp/4.12.0" })
            conn.setRequestProperty("Accept-Encoding", "gzip")
            // hawk 订阅按 Accept 分流:不带 json 头只给说明网页
            conn.setRequestProperty("Accept", "application/json, */*")
            conn.setRequestProperty("Connection", "keep-alive")
            if (hostHeader != null) conn.setRequestProperty("Host", hostHeader)
            conn.instanceFollowRedirects = false
            try {
                val code = conn.responseCode
                if (code in 301..308 && code != 304) {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrEmpty())
                        throw Exception("HTTP $code 无 Location")
                    if (++hops > 5) throw Exception("HTTP $code 重定向超过5跳")
                    // DoH 直连 IP 时相对 Location 不能按 IP 解析,按逻辑地址
                    logical = normalizeUrl(URL(URL(logical), location).toString())
                    continue
                }
                if (code !in 200..299) throw Exception("HTTP " + code)
                val raw = conn.inputStream
                val stream = if ((conn.contentEncoding ?: "")
                        .contains("gzip", true))
                    java.util.zip.GZIPInputStream(raw) else raw
                return stream.readBytes()
            } finally {
                conn.disconnect()
            }
        }
    }

    /** 站名归一:去分类前缀/后缀说明/符号,供 hawk 同名站匹配崽源。 */
    private fun normSiteName(name: String): String =
        name.split(Regex("[｜|·]"))[0]
            .replace(Regex("\\[[^\\]]*\\]"), "")
            .replace(Regex("[^一-龥A-Za-z0-9]"), "")
            .lowercase()

    // hawk 同名站 -> 崽源 (key, py文件名)。key 必须与源内 siteKey 一致海报才出。
    private val HAWK_MAP: Map<String, Pair<String, String>> by lazy {
        HAWK_MAP_TEXT.lines().mapNotNull { line ->
            val p = line.split("\t")
            if (p.size == 3) p[0] to (p[1] to p[2]) else null
        }.toMap()
    }

    private const val HAWK_MAP_TEXT = """吃瓜全家桶	hd034	hd034.py
吃瓜网	hd035	hd035.py
51吃瓜	hd026	hd026.py
57吃瓜	hd028	hd028.py
91吃瓜	hd029	hd029.py
718吃瓜	hd030	hd030.py
1024吃瓜	hd032	hd032.py
抖音吃瓜	hd036	hd036.py
黑料不打烊	hd037	hd037.py
黑料网	hd039	hd039.py
黑料帝	hd038	hd038.py
爱黑料	hd033	hd033.py
911爆料	hd031	hd031.py
今日看料	hd040	hd040.py
51暗网	hd025	hd025.py
2048成人短剧	dj2048	dj2048.py
野果短剧	yeguoduanju	yeguoduanju.py
橙果短剧	chengguoduanju	chengguoduanju2.py
黄果短剧	huangguoai	huangguoai.py
黄果漫剧	hd006	hd006.py
禁果短剧	jinguoduanju	jinguoduanju.py
红果黄剧	hongguohuang18	hongguohuang18.py
夜社短剧	yesheduanju	yesheduanju.py
短剧one	duanjuone18	duanjuone18.py
稀饭动漫	hd045	hd045.py
觅番社动漫	hd044	hd044.py
成人卡通	hd043	hd043.py
xanimu卡通	hd048	hd048.py
cam4直播	hd020	hd020.py
chaturbate直播	hd022	hd022.py
chaturbate2直播	hd021	hd021.py
myfreecams直播	hd023	hd023.py
stripchat直播	hd024	hd024.py
韩国pandalive直播	hd015	hd015.py
百年直播	hd013	hd013.py
色直播聚合	hd016	hd016.py
欲火聚合直播	hd017	hd017.py
直播录屏	hd018	hd018.py
半糖直播	bantang	bantang.py
蝴蝶影院	hd117	hd117.py
missav	hd146	hd146.py
missavcn	hd147	hd147.py
lissav国产区	hd144	hd144.py
lissav日产区	hd145	hd145.py
getav	hd138	hd138.py
avtoday	hd132	hd132.py
av星球	hd131	hd131.py
123av	hd108	hd108.py
591av	hd109	hd109.py
rouav	hd150	hd150.py
疯猫av	hd113	hd113.py
91porn	hd106	hd106.py
91大赛	hd103	hd103.py
91hub	hd105	hd105.py
爱微社区	hd110	hd110.py
麻豆社	hd122	hd122.py
玩偶姐姐	hd125	hd125.py
肉视频	hd124	hd124.py
蘑菇视频	hd123	hd123.py
黄色仓库	hd119	hd119.py
尤物百科	hd127	hd127.py
sweetporn	hd152	hd152.py
tiktok	hd154	hd154.py
nuditok	hd148	hd148.py
chx站	hd135	hd135.py
b里b里	hd133	hd133.py
好色tv	hd115	hd115.py
大哥视频	hd112	hd112.py
18av	hd102	hd102.py
beeg	hd134	hd134.py
jable	hd141	hd141.py
ikanx	hd089	hd089.py
乱伦伊甸园	hd120	hd120.py
小处女	hd126	hd126.py
uu黄站	hd156	hd156.py
九合一	hd066	hd066.py
久久网	hd067	hd067.py
经典老片	hd065	hd065.py
高考模拟	hd061	hd061.py
快感研究所	hd068	hd068.py
午夜剧场	hd077	hd077.py
午夜影院	hd079	hd079.py
浮生影院	hd060	hd060.py
星空中文影院	hd080	hd080.py
bb影速播	hd085	hd085.py
5x5x影院	hd049	hd049.py
66在线	hd053	hd053.py
8x8x	hd050	hd050.py
9g8xx	hd051	hd051.py
djhole	hd086	hd086.py
pornhub	hd149	hd149.py
xvideos	hd099	hd099.py
eporner	hd136	hd136.py
xnxx	hd098	hd098.py
redtube	hd091	hd091.py
superporn	hd151	hd151.py
xhamster	hd097	hd097.py
汤头条	hd041	hd041.py
海角社区	hd063	hd063.py
海角乱伦	hd062	hd062.py
套路影视	hd076	hd076.py
花街影院	hd064	hd064.py
51黑料	hd027	hd027.py
蛋蛋魔法影视	hd058	hd058.py
涩里番	hd074	hd074.py
av01	hd130	hd130.py
神秘电影	hd075	hd075.py
快猫视频	hd069	hd069.py
kanav	hd142	hd142.py
asmr音声	hd082	hd082.py
h有声小说	hd088	hd088.py
fikfap	hd087	hd087.py
情色小说论坛	hd072	hd072.py
twixive	hd094	hd094.py
asmr月亮	hd083	hd083.py
kissjav	hd143	hd143.py
asmrhoney	hd084	hd084.py
47o	hd052	hd052.py
草莓视频	hd057	hd057.py
porn吃瓜网	hd042	hd042.py
粉蛇短视频	hd059	hd059.py
thexxx	hd093	hd093.py
uaa有爱爱	hd095	hd095.py
暗网天堂	anwang	anwang.py
teenxy	hd092	hd092.py
vv视频	hd096	hd096.py
快搜tv	hd070	hd070.py"""
}
