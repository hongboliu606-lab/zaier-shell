package com.github.catvod.spider

import com.zaier.shell.JarSpider
import org.json.JSONObject

/**
 * CatVod 壳子兼容 Proxy 桩:FongMi 壳子提供 com.github.catvod.spider.Proxy,
 * jar 源(尤其 guard 解密出的真实代码)调 Proxy.getUrl() 拼本地代理播放地址,
 * 壳子代理端点再调 Proxy.proxy(params) 转给 jar 的 proxyLocal/Init.proxyInvoke。
 * 壳子不提供这个类时,jar 拼出的地址要么缺 siteKey 被代理端点拒(400),
 * 要么 getUrl NoSuchMethodError 被 guard 吞掉。饭太硬/嗷呜 jar 自带的 Proxy
 * 只有 proxy(Map) 没有 getUrl,parent-first 下壳子这份会影子掉 jar 那份,
 * 所以 proxy(Map) 必须自己路由回 jar(见 JarSpider.proxyInvokeCurrent)。
 */
class Proxy {
    companion object {
        /** 本地代理基地址,带 do=spider 和当前站 siteKey,后面直接拼参数即可。 */
        @JvmStatic
        fun getUrl(): String {
            val key = JarSpider.currentKey()
            val base = "http://127.0.0.1:9978/proxy?do=spider&"
            return if (key.isEmpty()) base
            else base + "siteKey=" + java.net.URLEncoder.encode(key, "UTF-8") + "&"
        }

        @JvmStatic
        fun getPort(): Int = 9978

        @JvmStatic
        fun getUrl(local: Boolean): String = getUrl()

        /** FongMi Proxy.init():壳子代理端口固定 9978,无需探测。 */
        @JvmStatic
        fun init() {}

        /** 壳子代理端点转调:路由到当前 jar 站的 proxyLocal/Init.proxyInvoke。 */
        @JvmStatic
        fun proxy(params: Map<String, String>): Array<Any?> {
            val json = JSONObject()
            for ((k, v) in params) json.put(k, v)
            val key = params["siteKey"]?.takeIf { it.isNotEmpty() }
                ?: JarSpider.currentKey()
            if (key.isEmpty()) return arrayOf(502, "text/plain", "no jar spider")
            val resp = JarSpider.proxy(key, json)
            return arrayOf(resp.status, resp.ctype, resp.body)
        }
    }
}
