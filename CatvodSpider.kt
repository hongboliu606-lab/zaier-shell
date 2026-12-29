package com.github.catvod.crawler

import android.content.Context
import com.zaier.shell.ShellProxy
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.util.HashMap
import java.util.concurrent.TimeUnit

/**
 * CatVod 壳子兼容基类:jar 源的 Spider 类都继承 com.github.catvod.crawler.Spider,
 * 壳子不提供这个类,DexClassLoader 加载子类就报找不到类(如 DouDouGuard)。
 * 签名按 FongMi CatVodSpider 现行 Spider.java:siteKey 字段、proxy 开关、
 * 静态 safeDns()/client()(jar 内桩返回 null,靠壳子 parent-first 提供真实现)。
 */
open class Spider {

    @JvmField
    var siteKey: String? = null

    @JvmField
    protected var context: Context? = null

    private var proxyFlag: Boolean = false
    private var token: String? = null

    open fun proxy(proxy: Boolean): Spider {
        this.proxyFlag = proxy
        return this
    }

    open fun proxy(): Boolean = proxyFlag

    open fun getToken(): String? = token

    open fun setToken(newToken: String?) {
        token = newToken
    }

    open fun init(context: Context, extend: String) {
        this.context = context
        appContext = context.applicationContext ?: context
    }

    open fun init(context: Context) {
        this.context = context
        appContext = context.applicationContext ?: context
    }

    open fun getContext(): Context? = context ?: appContext

    open fun getName(): String = ""

    open fun homeContent(filter: Boolean): String = ""

    open fun homeVideoContent(): String = ""

    open fun categoryContent(tid: String, pg: String, filter: Boolean,
                             extend: HashMap<String, String>): String = ""

    open fun detailContent(ids: List<String>): String = ""

    open fun searchContent(key: String, quick: Boolean): String = ""

    open fun searchContent(key: String, quick: Boolean, pg: String): String = ""

    open fun playerContent(flag: String, id: String, vipFlags: List<String>): String = ""

    open fun liveContent(url: String): String = ""

    open fun action(action: String): String? = null

    open fun proxyLocal(params: Map<String, String>): Array<Any?>? = null

    open fun isVideoFormat(url: String): Boolean = false

    open fun manualVideoCheck(): Boolean = false

    open fun destroy() {}

    companion object {
        /** 壳子 applicationContext(JarSpider 加载 jar 前注入,防 jar 内 Init/context 为 null)。 */
        @JvmField
        var appContext: Context? = null

        @Volatile private var sharedClient: OkHttpClient? = null
        @Volatile private var clientProxyFp: String? = null

        private fun buildClient(): OkHttpClient {
            // 与 net.OkHttp 同待遇:放行证书/主机名、跟重定向、缺 UA 补 Chrome UA。
            // guard 载荷拿 Spider.client() 直连上游时,旧版默认校验+okhttp UA
            // 常被源站拒(upstream unavailable)。
            return com.github.catvod.net.OkHttp.getBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    val req = chain.request()
                    if (req.header("User-Agent").isNullOrBlank())
                        chain.proceed(req.newBuilder()
                            .header("User-Agent", com.github.catvod.net.DEFAULT_UA)
                            .build())
                    else chain.proceed(req)
                }
                .build()
        }

        @JvmStatic
        fun safeDns(): Dns = Dns.SYSTEM

        @JvmStatic
        fun client(): OkHttpClient {
            // 按代理指纹缓存:设置改了代理就重建(getBuilder 已带壳子代理)
            val fp = ShellProxy.fingerprint()
            sharedClient?.let { if (clientProxyFp == fp) return it }
            synchronized(this) {
                sharedClient?.let { if (clientProxyFp == fp) return it }
                val c = buildClient()
                sharedClient = c; clientProxyFp = fp
                return c
            }
        }
    }
}

/**
 * CatVod 壳子兼容日志:guard 解密出的真实代码大量调 SpiderDebug.log(...),
 * 壳子不提供就 NoClassDefFoundError。除打 logcat 外环形缓存最近日志:
 * guard 把内部失败吞成空返回时(如瓜子 detailContent 返回空),
 * JarSpider 把调用期间新增日志拼进报错定位内部失败。
 */
class SpiderDebug {
    companion object {
        private const val MAX = 60
        private val buffer = ArrayDeque<String>()
        @Volatile private var seq = 0L

        private fun record(text: String) {
            synchronized(buffer) {
                seq++
                buffer.addLast(text.take(500))
                while (buffer.size > MAX) buffer.removeFirst()
            }
        }

        /** 当前日志序号,调用前记下,失败时取 since(mark) 的新增日志。 */
        @JvmStatic
        fun mark(): Long = synchronized(buffer) { seq }

        @JvmStatic
        fun since(mark: Long, limit: Int = 8): String = synchronized(buffer) {
            val fresh = (seq - mark).toInt().coerceIn(0, buffer.size)
            if (fresh == 0) ""
            else buffer.takeLast(fresh).takeLast(limit).joinToString(" | ")
        }

        @JvmStatic
        fun recent(limit: Int = 8): String = synchronized(buffer) {
            buffer.takeLast(limit).joinToString(" | ")
        }

        @JvmStatic
        fun log(msg: String?) {
            record(msg ?: "null")
            try { android.util.Log.d("SpiderDebug", msg ?: "null") } catch (e: Throwable) { }
        }

        @JvmStatic
        fun log(e: Throwable?) {
            record("Throwable: " + (e?.let {
                it.javaClass.name + ": " + (it.message ?: "") +
                    (it.stackTrace.firstOrNull()?.let { f ->
                        " @${f.className}.${f.methodName}:${f.lineNumber}"
                    } ?: "")
            } ?: "null"))
            try { android.util.Log.d("SpiderDebug", "error", e) } catch (t: Throwable) { }
        }

        @JvmStatic
        fun log(e: Exception?) {
            log(e as Throwable?)
        }

        @JvmStatic
        fun log(obj: Any?) {
            record(obj?.toString() ?: "null")
            try { android.util.Log.d("SpiderDebug", obj?.toString() ?: "null") }
            catch (e: Throwable) { }
        }
    }
}

/** CatVod 空源桩:部分 jar/壳子约定用 SpiderNull 占位。 */
class SpiderNull : Spider()
