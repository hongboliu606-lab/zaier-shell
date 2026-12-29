package com.github.catvod.net

import com.github.catvod.crawler.Spider
import com.zaier.shell.ShellProxy
import com.github.catvod.crawler.SpiderDebug
import okhttp3.Call
import okhttp3.Dns
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * CatVod 壳子兼容网络层:guard 解密载荷/普通 jar 源调
 * com.github.catvod.net.OkHttp / OkHttpUtil / OkResult / OkRequest,
 * 壳子不提供就 NoClassDefFoundError 被 guard 吞成空返回。
 * 签名合并 FongMi CatVodSpider 新旧两代(新:post 返回 String、postJson 返回
 * OkResult、string 带 respHeader/tag;旧:boolean proxy 变体、getLocation)。
 * parent-first 下壳子这份会影子掉 jar 自带同名类,所以必须真能发请求。
 */
class OkResult(
    @JvmField val code: Int,
    @JvmField val body: String,
    @JvmField val headers: Map<String, List<String>>
) {
    fun getCode(): Int = code
    fun getBody(): String = body
    fun getHeaders(): Map<String, List<String>> = headers
    fun isSuccessful(): Boolean = code in 200..299
    override fun toString(): String = body
}

const val DEFAULT_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

/** URL 里的空格/中文等非法字符百分号编码,okhttp Builder.url 遇之直接抛。 */
fun normalizeUrl(url: String): String {
    val sb = StringBuilder()
    for (ch in url.trim()) {
        when {
            ch == ' ' -> sb.append("%20")
            ch.code > 127 -> for (b in ch.toString().toByteArray(Charsets.UTF_8))
                sb.append("%%%02X".format(b))
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

class OkRequest(
    private val method: String,
    private val url: String,
    private val params: Map<String, String>?,
    private val header: Map<String, String>?,
    private val respHeader: MutableMap<String, List<String>>? = null
) {
    private var jsonBody: String? = null
    private var tag: String? = null

    constructor(method: String, url: String, json: String?,
                header: Map<String, String>?) : this(method, url, null, header, null) {
        jsonBody = json
    }

    fun tag(tag: String?): OkRequest {
        this.tag = tag
        return this
    }

    fun execute(client: OkHttpClient): OkResult {
        return try {
            val builder = Request.Builder()
            var target = url
            val body: RequestBody? = when {
                method.equals("POST", true) && jsonBody != null ->
                    RequestBody.create(MediaType.parse("application/json; charset=utf-8"), jsonBody)
                method.equals("POST", true) -> {
                    val form = FormBody.Builder()
                    params?.forEach { (k, v) -> form.add(k, v) }
                    form.build()
                }
                else -> {
                    if (!params.isNullOrEmpty()) {
                        val qs = params.entries.joinToString("&") {
                            URLEncoder.encode(it.key, "UTF-8") + "=" +
                                URLEncoder.encode(it.value, "UTF-8")
                        }
                        target += (if (target.contains("?")) "&" else "?") + qs
                    }
                    null
                }
            }
            builder.url(normalizeUrl(target))
            // 头清洗:guard 传的头常有 null/空值、非法字符、Accept-Encoding
            // (手动 gzip 会让 okhttp 不自动解压,上游内容变乱码被判 unavailable);
            // Headers.of 遇非法值直接抛,整请求就没了。逐个 add 容错。
            var hasUa = false
            header?.forEach { (k, v) ->
                val key = k?.trim().orEmpty()
                val value = v?.replace("\r", "")?.replace("\n", "")?.trim().orEmpty()
                if (key.isEmpty() || value.isEmpty()) return@forEach
                if (key.equals("Accept-Encoding", true) ||
                    key.equals("Content-Length", true) ||
                    key.equals("Connection", true)) return@forEach
                if (key.equals("User-Agent", true)) hasUa = true
                try { builder.header(key, value) } catch (e: Throwable) { }
            }
            if (!hasUa) builder.header("User-Agent", DEFAULT_UA)
            if (tag != null) builder.tag(tag)
            if (method.equals("POST", true)) builder.post(body ?: FormBody.Builder().build())
            else builder.get()
            var lastErr: Throwable? = null
            for (attempt in 0..1) {
                try {
                    return client.newCall(builder.build()).execute().use { resp ->
                        val map = resp.headers().toMultimap()
                        respHeader?.putAll(map)
                        OkResult(resp.code(), resp.body()?.string() ?: "", map)
                    }
                } catch (e: Throwable) {
                    lastErr = e
                    if (attempt == 0) Thread.sleep(300)
                }
            }
            throw lastErr ?: IOException("request failed")
        } catch (e: Throwable) {
            SpiderDebug.log(e)
            OkResult(0, "", emptyMap())
        }
    }
}

/** FongMi SSLCompat:源站证书五花八门,壳子放行(与 FongMi 行为一致)。 */
class SSLCompat : SSLSocketFactory() {
    private val factory: SSLSocketFactory by lazy {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(TM), SecureRandom())
        ctx.socketFactory
    }

    override fun getDefaultCipherSuites(): Array<String> = factory.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = factory.supportedCipherSuites
    override fun createSocket(s: java.net.Socket?, host: String?, port: Int, autoClose: Boolean) =
        factory.createSocket(s, host, port, autoClose)
    override fun createSocket(host: String?, port: Int) = factory.createSocket(host, port)
    override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int) =
        factory.createSocket(host, port, localHost, localPort)
    override fun createSocket(address: java.net.InetAddress?, port: Int) =
        factory.createSocket(address, port)
    override fun createSocket(address: java.net.InetAddress?, port: Int,
                              localAddress: java.net.InetAddress?, localPort: Int) =
        factory.createSocket(address, port, localAddress, localPort)

    companion object {
        @JvmField
        val TM: X509TrustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        @JvmField
        val VERIFIER: HostnameVerifier = HostnameVerifier { _, _ -> true }
    }
}

class OkHttp {
    companion object {
        const val POST = "POST"
        const val GET = "GET"

        private val instance: OkHttp by lazy { OkHttp() }

        @JvmStatic
        fun get(): OkHttp = instance

        @JvmStatic
        fun dns(): Dns = Spider.safeDns()

        @JvmStatic
        fun safeDns(): Dns = Spider.safeDns()

        // 共享 client 按代理指纹缓存:设置里改了代理,下次取 client 自动重建
        @Volatile private var sharedClient: OkHttpClient? = null
        @Volatile private var noRedirectClient: OkHttpClient? = null
        @Volatile private var clientProxyFp: String? = null

        private fun shared(): OkHttpClient {
            val fp = ShellProxy.fingerprint()
            sharedClient?.let { if (clientProxyFp == fp) return it }
            synchronized(this) {
                sharedClient?.let { if (clientProxyFp == fp) return it }
                val c = getBuilder().build()
                sharedClient = c
                noRedirectClient = c.newBuilder()
                    .followRedirects(false).followSslRedirects(false).build()
                clientProxyFp = fp
                return c
            }
        }

        @JvmStatic
        fun getBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
            .dns(safeDns())
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .hostnameVerifier(SSLCompat.VERIFIER)
            .sslSocketFactory(SSLCompat(), SSLCompat.TM)
            .also { ShellProxy.applyOkHttp(it) } // 壳子单独代理(jar 源请求也走)

        @JvmStatic
        fun client(): OkHttpClient = shared()

        @JvmStatic
        fun proxy(): OkHttpClient = shared()

        @JvmStatic
        fun client(proxy: Boolean): OkHttpClient = shared()

        @JvmStatic
        fun noRedirect(proxy: Boolean): OkHttpClient =
            shared().let { noRedirectClient ?: it }

        @JvmStatic
        @Throws(IOException::class)
        fun newCall(url: String): Response =
            client().newCall(Request.Builder().url(normalizeUrl(url))
                .header("User-Agent", DEFAULT_UA).build()).execute()

        @JvmStatic
        @Throws(IOException::class)
        fun newCall(url: String, header: Map<String, String>?): Response {
            val b = Request.Builder().url(normalizeUrl(url))
            var hasUa = false
            header?.forEach { (k, v) ->
                if (k.isNullOrBlank() || v.isNullOrBlank()) return@forEach
                if (k.equals("User-Agent", true)) hasUa = true
                try { b.header(k.trim(), v.replace("\r", "").replace("\n", "").trim()) }
                catch (e: Throwable) { }
            }
            if (!hasUa) b.header("User-Agent", DEFAULT_UA)
            return client().newCall(b.build()).execute()
        }

        @JvmStatic
        @Throws(IOException::class)
        fun newCall(url: String, tag: String): Response =
            client().newCall(Request.Builder().url(normalizeUrl(url))
                .header("User-Agent", DEFAULT_UA).tag(tag).build()).execute()

        @JvmStatic
        fun cancel(tag: Any?) {
            if (tag == null) return
            for (call: Call in client().dispatcher().queuedCalls())
                if (tag == call.request().tag()) call.cancel()
            for (call: Call in client().dispatcher().runningCalls())
                if (tag == call.request().tag()) call.cancel()
        }

        @JvmStatic
        fun string(url: String): String =
            OkRequest(GET, url, null as Map<String, String>?, null, null).execute(client()).body

        @JvmStatic
        fun string(proxy: Boolean, url: String): String = string(url)

        @JvmStatic
        fun string(url: String, header: Map<String, String>?): String =
            OkRequest(GET, url, null as Map<String, String>?, header, null).execute(client()).body

        @JvmStatic
        fun string(proxy: Boolean, url: String, header: Map<String, String>?): String =
            string(url, header)

        @JvmStatic
        fun string(url: String, header: Map<String, String>?,
                   respHeader: MutableMap<String, List<String>>?): String =
            OkRequest(GET, url, null as Map<String, String>?, header, respHeader).execute(client()).body

        // 注:string(url,params,header) 与 string(url,header,respHeader)
        // JVM 擦除同签名只能留一个(FongMi 新版留 respHeader 版,params 版叫 get)

        @JvmStatic
        fun string(proxy: Boolean, url: String, params: Map<String, String>?,
                   header: Map<String, String>?): String =
            OkRequest(GET, url, params, header).execute(client()).body

        @JvmStatic
        fun string(url: String, params: Map<String, String>?,
                   header: Map<String, String>?,
                   respHeader: MutableMap<String, List<String>>?): String =
            OkRequest(GET, url, params, header, respHeader).execute(client()).body

        @JvmStatic
        fun string(url: String, tag: String?, header: Map<String, String>?): String =
            OkRequest(GET, url, null as Map<String, String>?, header, null).tag(tag).execute(client()).body

        @JvmStatic
        fun string(url: String, tag: String?, params: Map<String, String>?,
                   header: Map<String, String>?,
                   respHeader: MutableMap<String, List<String>>?): String =
            OkRequest(GET, url, params, header, respHeader).tag(tag).execute(client()).body

        @JvmStatic
        fun string(client: OkHttpClient, url: String, params: Map<String, String>?,
                   header: Map<String, String>?): String =
            OkRequest(GET, url, params, header).execute(client).body

        @JvmStatic
        fun string(client: OkHttpClient, method: String, url: String, tag: String?,
                   params: Map<String, String>?, header: Map<String, String>?,
                   respHeader: MutableMap<String, List<String>>?): String =
            OkRequest(method, url, params, header, respHeader).tag(tag).execute(client).body

        @JvmStatic
        fun stringNoRedirect(url: String, header: Map<String, String>?,
                             respHeader: MutableMap<String, List<String>>?) {
            OkRequest(GET, url, null as Map<String, String>?, header, respHeader).execute(noRedirect(false))
        }

        @JvmStatic
        fun get(url: String, params: Map<String, String>?,
                header: Map<String, String>?): String =
            OkRequest(GET, url, params, header).execute(client()).body

        @JvmStatic
        fun post(url: String, params: Map<String, String>?): String =
            post(url, params, null)

        @JvmStatic
        fun post(proxy: Boolean, url: String, params: Map<String, String>?): String =
            post(url, params, null)

        @JvmStatic
        fun post(url: String, params: Map<String, String>?,
                 header: Map<String, String>?): String =
            OkRequest(POST, url, params, header).execute(client()).body

        @JvmStatic
        fun post(url: String, params: Map<String, String>?,
                 header: Map<String, String>?,
                 respHeader: MutableMap<String, List<String>>?): String =
            OkRequest(POST, url, params, header, respHeader).execute(client()).body

        @JvmStatic
        fun post(url: String, json: String): String =
            OkRequest(POST, url, json, null).execute(client()).body

        @JvmStatic
        fun post(proxy: Boolean, url: String, json: String): String = post(url, json)

        @JvmStatic
        fun postJson(url: String, json: String): OkResult = postJson(url, json, null)

        @JvmStatic
        fun postJson(url: String, json: String, header: Map<String, String>?): OkResult =
            OkRequest(POST, url, json, header).execute(client())

        @JvmStatic
        @Throws(IOException::class)
        fun getLocation(url: String, header: Map<String, String>?): String? {
            val b = Request.Builder().url(normalizeUrl(url))
            header?.forEach { (k, v) ->
                if (!k.isNullOrBlank() && !v.isNullOrBlank())
                    try { b.header(k.trim(), v.trim()) } catch (e: Throwable) { }
            }
            return noRedirect(false).newCall(b.build()).execute().use {
                getLocation(it.headers().toMultimap())
            }
        }

        @JvmStatic
        fun getLocation(headers: Map<String, List<String>>?): String? =
            headers?.get("location")?.firstOrNull() ?: headers?.get("Location")?.firstOrNull()

        @JvmStatic
        fun getRedirectLocation(headers: Map<String, List<String>>?): String? =
            getLocation(headers)
    }

    fun resetProxy() {}
}

/** 旧代 CatVodSpider 的 OkHttpUtil:签名与 OkHttp 基本一致,post/postJson 返回 String。 */
class OkHttpUtil {
    companion object {
        @JvmStatic
        fun string(url: String): String = OkHttp.string(url)

        @JvmStatic
        fun string(url: String, header: Map<String, String>?): String =
            OkHttp.string(url, header)

        @JvmStatic
        fun string(url: String, params: Map<String, String>?,
                   header: Map<String, String>?): String =
            OkHttp.get(url, params, header)

        @JvmStatic
        fun post(url: String, params: Map<String, String>?): String =
            OkHttp.post(url, params)

        @JvmStatic
        fun post(url: String, params: Map<String, String>?,
                 header: Map<String, String>?): String =
            OkHttp.post(url, params, header)

        @JvmStatic
        fun postJson(url: String, json: String): String =
            OkHttp.postJson(url, json).body

        @JvmStatic
        fun postJson(url: String, json: String, header: Map<String, String>?): String =
            OkHttp.postJson(url, json, header).body

        @JvmStatic
        fun client(): OkHttpClient = OkHttp.client()
    }
}

/** Cronet 变体:壳子没有 Cronet 引擎,委托 OkHttp 实现同签名。 */
class Cronet {
    companion object {
        @JvmStatic
        fun get(): Cronet = Cronet()

        @JvmStatic
        fun client(): OkHttpClient = OkHttp.client()

        @JvmStatic
        fun proxy(): OkHttpClient = OkHttp.client()

        @JvmStatic
        fun client(proxy: Boolean): OkHttpClient = OkHttp.client()

        @JvmStatic
        fun string(url: String): String = OkHttp.string(url)

        @JvmStatic
        fun string(proxy: Boolean, url: String): String = OkHttp.string(url)

        @JvmStatic
        fun string(url: String, header: Map<String, String>?): String =
            OkHttp.string(url, header)

        @JvmStatic
        fun string(proxy: Boolean, url: String, header: Map<String, String>?): String =
            OkHttp.string(url, header)

        @JvmStatic
        fun string(url: String, params: Map<String, String>?,
                   header: Map<String, String>?): String =
            OkHttp.get(url, params, header)

        @JvmStatic
        fun post(url: String, params: Map<String, String>?): String =
            OkHttp.post(url, params)

        @JvmStatic
        fun postJson(url: String, json: String, header: Map<String, String>?): OkResult =
            OkHttp.postJson(url, json, header)

        @JvmStatic
        fun cancel(tag: Any?) = OkHttp.cancel(tag)
    }
}
