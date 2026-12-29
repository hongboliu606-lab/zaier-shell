package com.zaier.shell

import android.content.Context
import dalvik.system.DexClassLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * TVBox jar 源(csp_Xxx):下载 jar(dex)缓存,DexClassLoader 加载
 * com.github.catvod.spider.Xxx,反射适配 CatVod 常见签名(容错多签名)。
 * apiUrl 编码约定:"jar://<jar地址>#csp_Xxx"(MainActivity 拼,Store 原样存)。
 */
object JarSpider {
    private class Entry(val obj: Any, val cls: Class<*>)
    private val entries = ConcurrentHashMap<String, Entry>()
    private val loaders = ConcurrentHashMap<String, DexClassLoader>()

    fun isJarApi(apiUrl: String): Boolean =
        apiUrl.startsWith("jar://") || apiUrl.startsWith("csp_")

    fun has(key: String): Boolean = entries.containsKey(key)

    /** 同步加载(在业务线程调用)。apiUrl=jar://<url>#csp_Xxx */
    fun load(ctx: Context, key: String, apiUrl: String, extend: String) {
        val hashIdx = apiUrl.lastIndexOf('#')
        val jarUrl = apiUrl.removePrefix("jar://").let {
            if (hashIdx > 0) it.substringBeforeLast('#') else it
        }
        val api = if (hashIdx >= 0) apiUrl.substring(hashIdx + 1) else ""
        val clsName = api.removePrefix("csp_")
        require(clsName.isNotEmpty()) { "jar 源缺少类名 csp_Xxx" }
        require(jarUrl.startsWith("http")) { "jar 源缺少 jar 地址(配置 spider 字段)" }

        val jarFile = downloadJar(ctx, jarUrl)
        val loader = loaders.getOrPut(jarFile.absolutePath) {
            val optDir = File(ctx.codeCacheDir, "jar_opt").apply { mkdirs() }
            DexClassLoader(jarFile.absolutePath, optDir.absolutePath, null,
                JarSpider::class.java.classLoader)
        }
        val fullNames = listOf(
            "com.github.catvod.spider.$clsName",
            "com.github.catvod.spider.$clsName\$Companion",
            clsName
        )
        var cls: Class<*>? = null
        var lastErr: Exception? = null
        for (n in fullNames) {
            try { cls = loader.loadClass(n); break } catch (e: Exception) { lastErr = e }
        }
        val clazz = cls ?: throw Exception(
            "jar 里找不到类 com.github.catvod.spider.$clsName" +
                (lastErr?.message?.let { ": $it" } ?: ""))
        val obj = try {
            clazz.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        } catch (e: Exception) {
            // Kotlin object 单例
            try { clazz.getField("INSTANCE").get(null) }
            catch (e2: Exception) { throw Exception("实例化 $clsName 失败: ${e.message}") }
        }
        // init 多签名容错
        invokeAny(obj, "init", listOf(
            arrayOf<Any?>(ctx.applicationContext, extend),
            arrayOf<Any?>(ctx.applicationContext),
            arrayOf<Any?>(extend),
            emptyArray()
        ), required = false)
        entries[key] = Entry(obj, clazz)
    }

    private fun downloadJar(ctx: Context, jarUrl: String): File {
        // spider 字段格式: url;md5=xxx 或 url;md5值
        val parts = jarUrl.split(";")
        val url = parts[0].trim()
        val md5Want = parts.getOrNull(1)?.trim()?.removePrefix("md5=")?.lowercase() ?: ""
        val dir = File(ctx.filesDir, "jars").apply { mkdirs() }
        val name = md5(url.toByteArray()) + ".jar"
        val file = File(dir, name)
        if (file.exists() && file.length() > 0 &&
            (md5Want.isEmpty() || md5(file.readBytes()) == md5Want)) return file
        try {
            val bytes = SpiderManager.httpGetBytes(url, 30000)
            if (bytes.isEmpty()) throw Exception("jar 下载为空")
            if (md5Want.isNotEmpty() && md5(bytes) != md5Want && file.exists())
                return file // md5 不符但有旧缓存先用旧的
            val tmp = File(dir, "$name.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(file)
            file.setReadOnly() // Android 14+ 动态加载 dex 要求只读
        } catch (e: Exception) {
            if (!file.exists()) throw Exception("jar 下载失败: ${e.message}")
        }
        return file
    }

    private fun md5(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /** 同步调用,返回 JSONObject(与 py 路径同形状)。 */
    fun call(key: String, method: String, args: JSONArray): JSONObject {
        val e = entries[key] ?: throw Exception("jar 源未加载: $key")
        val ret: Any? = when (method) {
            "homeContent" -> invokeAny(e.obj, method, listOf(
                arrayOf<Any?>(args.optBoolean(0, false)),
                emptyArray()))
            "homeVideoContent" -> invokeAny(e.obj, method, listOf(emptyArray()))
            "categoryContent" -> {
                val ext = HashMap<String, String>()
                val eo = args.optJSONObject(3)
                eo?.keys()?.forEach { k -> ext[k] = eo.optString(k) }
                invokeAny(e.obj, method, listOf(
                    arrayOf<Any?>(args.optString(0), args.optString(1, "1"),
                        args.optBoolean(2, false), ext),
                    arrayOf<Any?>(args.optString(0), args.optString(1, "1"))))
            }
            "detailContent" -> {
                val ids = ArrayList<String>()
                val ia = args.optJSONArray(0)
                if (ia != null) for (i in 0 until ia.length()) ids.add(ia.optString(i))
                else ids.add(args.optString(0))
                invokeAny(e.obj, method, listOf(
                    arrayOf<Any?>(ids),
                    arrayOf<Any?>(ids.firstOrNull() ?: "")))
            }
            "searchContent" -> invokeAny(e.obj, method, listOf(
                arrayOf<Any?>(args.optString(0), args.optBoolean(1, false),
                    args.optString(2, "1")),
                arrayOf<Any?>(args.optString(0), args.optBoolean(1, false)),
                arrayOf<Any?>(args.optString(0))))
            "playerContent" -> {
                val vip = ArrayList<String>()
                val va = args.optJSONArray(2)
                if (va != null) for (i in 0 until va.length()) vip.add(va.optString(i))
                invokeAny(e.obj, method, listOf(
                    arrayOf<Any?>(args.optString(0), args.optString(1), vip),
                    arrayOf<Any?>(args.optString(0), args.optString(1))))
            }
            else -> invokeAny(e.obj, method, listOf(emptyArray()))
        }
        return when (ret) {
            null -> JSONObject()
            is JSONObject -> ret
            is JSONArray -> JSONObject().put("list", ret)
            is String -> try { JSONObject(ret) }
                catch (ex: Exception) { JSONObject().put("value", ret) }
            else -> JSONObject().put("value", ret.toString())
        }
    }

    /** 本地代理:jar localProxy(Map) 返回 Object[]{status,ctype,InputStream/byte[]} 等。 */
    fun proxy(key: String, params: JSONObject): Triple<Int, String, ByteArray> {
        val e = entries[key] ?: return Triple(502, "text/plain",
            "jar spider not loaded".toByteArray())
        val map = HashMap<String, String>()
        params.keys().forEach { k -> map[k] = params.optString(k) }
        val ret = invokeAny(e.obj, "localProxy", listOf(arrayOf<Any?>(map)))
            ?: return Triple(502, "text/plain", "empty proxy".toByteArray())
        return when (ret) {
            is Array<*> -> {
                val status = (ret.getOrNull(0) as? Number)?.toInt() ?: 200
                val ctype = ret.getOrNull(1)?.toString() ?: "application/octet-stream"
                Triple(status, ctype, toBytes(ret.getOrNull(2)))
            }
            is ByteArray -> Triple(200, "application/octet-stream", ret)
            is InputStream -> Triple(200, "application/octet-stream", ret.readBytes())
            is String -> Triple(200, "text/plain", ret.toByteArray())
            else -> Triple(200, "text/plain", ret.toString().toByteArray())
        }
    }

    private fun toBytes(v: Any?): ByteArray = when (v) {
        null -> ByteArray(0)
        is ByteArray -> v
        is InputStream -> v.use { it.readBytes() }
        is String -> v.toByteArray()
        else -> v.toString().toByteArray()
    }

    /** 按候选参数组找方法并调用;required=false 时找不到返回 null。 */
    private fun invokeAny(obj: Any, name: String,
                          candidates: List<Array<Any?>>,
                          required: Boolean = true): Any? {
        var lastErr: Exception? = null
        for (params in candidates) {
            val m = findMethod(obj.javaClass, name, params) ?: continue
            try {
                m.isAccessible = true
                return m.invoke(obj, *params)
            } catch (e: InvocationTargetException) {
                throw Exception(e.targetException?.message
                    ?: e.targetException?.toString() ?: "$name 调用失败")
            } catch (e: Exception) {
                lastErr = e
            }
        }
        if (required) throw Exception("jar 源没有方法 $name" +
            (lastErr?.message?.let { ": $it" } ?: ""))
        return null
    }

    private fun findMethod(cls: Class<*>, name: String, params: Array<Any?>): Method? {
        var c: Class<*>? = cls
        while (c != null) {
            for (m in c.declaredMethods) {
                if (m.name != name || m.parameterCount != params.size) continue
                val types = m.parameterTypes
                var ok = true
                for (i in params.indices) {
                    val p = params[i] ?: continue
                    val t = types[i]
                    val boxed = when (t) {
                        java.lang.Boolean.TYPE -> java.lang.Boolean::class.java
                        Integer.TYPE -> Integer::class.java
                        java.lang.Long.TYPE -> java.lang.Long::class.java
                        else -> t
                    }
                    if (!boxed.isInstance(p)) { ok = false; break }
                }
                if (ok) return m
            }
            c = c.superclass
        }
        return null
    }
}
