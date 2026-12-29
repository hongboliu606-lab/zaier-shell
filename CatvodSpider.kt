package com.github.catvod.crawler

import android.content.Context
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.util.HashMap
import java.util.concurrent.TimeUnit

/**
 * CatVod 壳子兼容基类桩:jar 源的 Spider 类都继承 com.github.catvod.crawler.Spider,
 * 壳子不提供这个类,DexClassLoader 加载子类就报找不到类(如 DouDouGuard)。
 * 方法签名按 CatVod 约定(实测嗷呜/饭太硬 jar 的 dex 引用),子类 override 后
 * JarSpider 反射调用。client()/safeDns() 给 jar 内部下载/请求用。
 */
open class Spider {

    @JvmField
    protected var context: Context? = null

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

    open fun action(action: String): String = ""

    open fun proxyLocal(params: Map<String, String>): Array<Any?> = emptyArray()

    open fun isVideoFormat(url: String): Boolean = false

    open fun manualVideoCheck(): Boolean = false

    open fun destroy() {}

    open fun client(): OkHttpClient = sharedClient

    open fun safeDns(): Dns = Dns.SYSTEM

    companion object {
        /** 壳子 applicationContext(JarSpider 加载 jar 前注入,防 jar 内 Init/context 为 null)。 */
        @JvmField
        var appContext: Context? = null

        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }
    }
}
