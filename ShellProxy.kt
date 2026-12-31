package com.zaier.shell

import android.content.Context
import android.util.Base64
import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 壳子单独代理:设置页「代理」行填 http/socks5 地址,开关启用,保存即时生效。
 * 覆盖面:
 *  - 装全局 ProxySelector+Authenticator:所有 HttpURLConnection 自动走代理,
 *    含 EXO 的 DefaultHttpDataSource(播放)、配置/源/直播/海报/更新;
 *  - 显式 openConnection:SpiderManager/Updater/ImageLoader/JsSpider 再兜一层;
 *  - OkHttp(jar 源兼容层 net.OkHttp / Spider.client):builder 显式加代理+认证;
 *  - py 源:runner.set_proxy 写环境变量,requests 自动走(需 PySocks,socks 才行);
 *  - IJK:FFmpeg http_proxy 选项(仅 http 代理)。
 * 本机地址(127.0.0.1/localhost)永远直连,本地代理服务 9978 不受影响。
 * 存储:SharedPreferences "zaier" 的 proxy_enabled / proxy_url。
 */
object ShellProxy {
    data class Cfg(
        val type: Proxy.Type,      // HTTP 或 SOCKS
        val scheme: String,        // http / socks5
        val host: String,
        val port: Int,
        val user: String = "",
        val pass: String = ""
    ) {
        fun javaProxy(): Proxy = Proxy(type, InetSocketAddress(host, port))
        /** 给 py requests / IJK 用的代理 URL(账号密码百分号编码)。 */
        fun url(): String {
            val auth = if (user.isEmpty()) "" else
                URLEncoder.encode(user, "UTF-8") +
                    (if (pass.isEmpty()) "" else ":" + URLEncoder.encode(pass, "UTF-8")) + "@"
            // socks5h:域名交给代理解析,绕本地 DNS 污染
            val sch = if (type == Proxy.Type.SOCKS) "socks5h" else "http"
            return "$sch://$auth$host:$port"
        }
        fun summary(): String = "$scheme://$host:$port" +
            if (user.isNotEmpty()) "(带账号)" else ""
    }

    @Volatile var current: Cfg? = null
        private set

    /** 直连优先(默认开):没填壳子代理时强制 NO_PROXY 直连,不走系统代理设置。 */
    @Volatile var directFirst: Boolean = true
        private set

    private var origSelector: ProxySelector? = null
    private var selectorInstalled = false

    /**
     * 解析代理地址:可带协议头和账号密码,也可只填 host:port(默认 http)。
     * 例:http://127.0.0.1:7890、socks5://user:pass@1.2.3.4:1080、1.2.3.4:7890
     * 解析失败返回 null。
     */
    fun parse(raw: String): Cfg? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        var scheme = "http"
        val schemeEnd = s.indexOf("://")
        if (schemeEnd > 0) {
            scheme = s.substring(0, schemeEnd).lowercase()
            s = s.substring(schemeEnd + 3)
        }
        val type = when (scheme) {
            "http", "https" -> { scheme = "http"; Proxy.Type.HTTP }
            "socks5", "socks5h", "socks" -> { scheme = "socks5"; Proxy.Type.SOCKS }
            else -> return null
        }
        s = s.substringBefore('/').substringBefore('?')
        var user = ""; var pass = ""
        val at = s.lastIndexOf('@')
        if (at >= 0) {
            val auth = s.substring(0, at)
            s = s.substring(at + 1)
            val colon = auth.indexOf(':')
            try {
                if (colon >= 0) {
                    user = URLDecoder.decode(auth.substring(0, colon), "UTF-8")
                    pass = URLDecoder.decode(auth.substring(colon + 1), "UTF-8")
                } else user = URLDecoder.decode(auth, "UTF-8")
            } catch (e: Exception) { return null }
        }
        val host: String; val port: Int
        if (s.startsWith("[")) { // IPv6 [::1]:7890
            val close = s.indexOf(']')
            if (close < 0 || close + 1 >= s.length || s[close + 1] != ':') return null
            host = s.substring(1, close)
            port = s.substring(close + 2).toIntOrNull() ?: return null
        } else {
            val colon = s.lastIndexOf(':')
            if (colon <= 0) return null
            host = s.substring(0, colon)
            port = s.substring(colon + 1).toIntOrNull() ?: return null
        }
        if (host.isEmpty() || host.any { it.isWhitespace() }) return null
        if (port !in 1..65535) return null
        return Cfg(type, scheme, host, port, user, pass)
    }

    private fun isLocal(host: String?): Boolean {
        if (host.isNullOrEmpty()) return true
        val h = host.lowercase()
        return h == "localhost" || h == "127.0.0.1" || h == "::1" ||
            h.startsWith("127.")
    }

    /**
     * 按设置应用代理:启用且地址合法就装全局 ProxySelector/Authenticator,
     * 否则恢复默认。保存后调用即时生效;各页 initCtx 也会调。
     */
    fun apply(ctx: Context) {
        val prefs = ctx.applicationContext
            .getSharedPreferences("zaier", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("proxy_enabled", false)
        val cfg = if (enabled) parse(prefs.getString("proxy_url", "") ?: "")
                  else null
        current = cfg
        directFirst = prefs.getBoolean("direct_first", true)
        if (cfg != null || directFirst) {
            if (!selectorInstalled) {
                origSelector = ProxySelector.getDefault()
                selectorInstalled = true
            }
            // 有壳子代理走代理;没有且直连优先则全部 NO_PROXY,
            // 绕开系统代理设置,国内源/接口直连(全局 VPN 仍由系统决定,App 绕不开)
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI?): MutableList<Proxy> {
                    val scheme = uri?.scheme?.lowercase()
                    if (cfg != null &&
                        (scheme == "http" || scheme == "https" ||
                         scheme == "ws" || scheme == "wss") &&
                        !isLocal(uri?.host))
                        return mutableListOf(cfg.javaProxy())
                    return mutableListOf(Proxy.NO_PROXY)
                }
                override fun connectFailed(uri: URI?, sa: SocketAddress?,
                                           ioe: IOException?) { /* 不自动切换 */ }
            })
            if (cfg != null && cfg.user.isNotEmpty()) {
                Authenticator.setDefault(object : Authenticator() {
                    override fun getPasswordAuthentication(): PasswordAuthentication? =
                        if (requestorType == RequestorType.PROXY)
                            PasswordAuthentication(cfg.user, cfg.pass.toCharArray())
                        else null
                })
            } else Authenticator.setDefault(null)
        } else if (selectorInstalled) {
            ProxySelector.setDefault(origSelector)
            Authenticator.setDefault(null)
            selectorInstalled = false
            origSelector = null
        }
        applyPython()
    }

    /** py 源 requests 走环境变量;Python 没启动时等 ensurePython 后再调。 */
    fun applyPython() {
        try {
            if (!com.chaquo.python.Python.isStarted()) return
            com.chaquo.python.Python.getInstance().getModule("runner")
                .callAttr("set_proxy", current?.url() ?: "")
        } catch (e: Exception) { }
    }

    /** 设置行右值:关闭 / 地址摘要(不露密码)。 */
    fun summary(ctx: Context): String {
        val prefs = ctx.applicationContext
            .getSharedPreferences("zaier", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("proxy_enabled", false)) return "关闭"
        val cfg = parse(prefs.getString("proxy_url", "") ?: "")
        return cfg?.summary() ?: "地址无效"
    }

    /** 显式走代理打开连接(本机地址直连);http 代理带账号时补 Proxy-Authorization。 */
    fun openConnection(url: String): HttpURLConnection {
        val u = URL(url)
        val cfg = current
        val conn = when {
            cfg != null && !isLocal(u.host) ->
                u.openConnection(cfg.javaProxy()) as HttpURLConnection
            directFirst -> // 直连优先:显式 NO_PROXY,不走系统代理
                u.openConnection(Proxy.NO_PROXY) as HttpURLConnection
            else -> u.openConnection() as HttpURLConnection
        }
        if (cfg != null && cfg.type == Proxy.Type.HTTP &&
            cfg.user.isNotEmpty() && !isLocal(u.host)) {
            val basic = Base64.encodeToString(
                "${cfg.user}:${cfg.pass}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP)
            conn.setRequestProperty("Proxy-Authorization", "Basic $basic")
        }
        return conn
    }

    /** 系统原来的 ProxySelector(装直连优先之前那个),兜底走系统代理用。 */
    fun systemSelector(): ProxySelector? =
        if (selectorInstalled) origSelector else ProxySelector.getDefault()

    /**
     * 直连优先但不把路堵死:先直连,连不上(连接超时/拒绝)OkHttp 自动换
     * 系统代理再试。饭太硬瓜子详情域名直连不通、走爸爸代理软件才通,
     * 以前强制 NO_PROXY 把系统代理也绕了,详情就一直连接超时。
     */
    fun directFallbackSelector(): ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): MutableList<Proxy> {
            val out = mutableListOf<Proxy>(Proxy.NO_PROXY)
            try {
                systemSelector()?.select(uri)?.forEach {
                    if (it.type() != Proxy.Type.DIRECT && it !in out) out.add(it)
                }
            } catch (e: Exception) { }
            return out
        }
        override fun connectFailed(uri: URI?, sa: SocketAddress?,
                                   ioe: IOException?) { }
    }

    /** OkHttp builder 加代理(jar 源兼容层用);没开代理原样返回。 */
    fun applyOkHttp(b: OkHttpClient.Builder): OkHttpClient.Builder {
        val cfg = current ?: run {
            if (directFirst) b.proxySelector(directFallbackSelector())
            return b
        }
        b.proxy(cfg.javaProxy())
        if (cfg.type == Proxy.Type.HTTP && cfg.user.isNotEmpty()) {
            b.proxyAuthenticator { _, response ->
                if (response.request().header("Proxy-Authorization") != null)
                    null // 已试过还 407,放弃防死循环
                else response.request().newBuilder()
                    .header("Proxy-Authorization",
                        Credentials.basic(cfg.user, cfg.pass))
                    .build()
            }
        }
        return b
    }

    /** 代理配置指纹:OkHttp 共享 client 靠它判断要不要按新代理重建。 */
    fun fingerprint(): String = (current?.url() ?: "") + "|direct=$directFirst"

    /** IJK(FFmpeg)只认 http 代理;socks 返回空(直连)。 */
    fun ijkProxyUrl(): String =
        current?.takeIf { it.type == Proxy.Type.HTTP }?.url() ?: ""
}
