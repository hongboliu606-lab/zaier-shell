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
    private val initErrors = ConcurrentHashMap<String, String>()

    /** 完整异常链:类名+message+cause 链+首个业务堆栈帧,别只报 message(null 时没法查)。 */
    private fun describe(t: Throwable?): String {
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
            DexClassLoader(jarFile.absolutePath, optDir.absolutePath,
                extractNativeLibs(ctx, jarFile),
                JarSpider::class.java.classLoader)
        }
        // guard 类构造器里就调 Init.getSpider()(饭太硬 BaseSpiderGuard/嗷呜同理),
        // 必须先 Init.init(application) 把 context/loader/native so 装好,
        // 否则构造器 NPE(message 为 null)。FongMi 也是加载 jar 后先 Init。
        initJar(ctx, jarFile, loader)
        // 候选类名:原名及 Guard/Amns 后缀变体(配置 csp_Xxx 与 jar 内类名常差后缀)
        val simpleCandidates = linkedSetOf(
            clsName, clsName + "Guard", clsName + "Amns",
            clsName.removeSuffix("Guard"), clsName.removeSuffix("Amns"))
        var cls: Class<*>? = null
        var lastErr: Throwable? = null
        for (n in simpleCandidates) {
            for (full in listOf("com.github.catvod.spider.$n", n)) {
                try { cls = loader.loadClass(full); break }
                catch (e: Throwable) { lastErr = e }
            }
            if (cls != null) break
        }
        if (cls == null) {
            // 枚举 dex 全部类名,按简单类名匹配(任意包名)
            val all = dexClassNames(jarFile)
            val hit = all.filter { it.substringAfterLast('.') in simpleCandidates }
                .sortedBy { if (it.startsWith("com.github.catvod.spider.")) 0 else 1 }
                .firstOrNull()
            if (hit != null) {
                try { cls = loader.loadClass(hit) } catch (e: Throwable) { lastErr = e }
            }
            if (cls == null) throw Exception(
                "jar 里找不到类 com.github.catvod.spider.$clsName" +
                    (if (hit != null) "(dex 里有 $hit 但加载失败)" else "") +
                    (lastErr?.let { ": ${describe(it)}" } ?: "") +
                    initErrorSuffix(jarFile))
        }
        val clazz = cls!!
        val app = ctx.applicationContext ?: ctx
        com.github.catvod.crawler.Spider.appContext = app
        val obj = instantiate(ctx, clazz, clsName, extend, jarFile)
        // 有些 jar 的 init 里直接用基类 context 字段/Init.context() 取
        // getSharedPreferences,字段为 null 就 NPE(Appgz.init)。init 前先注入。
        injectContext(obj, app)
        // init 多签名容错:init(Context,String) 优先;某个签名抛错再试下一个,
        // 全失败才报错(带 Init.init 失败原因)。
        val initCandidates = listOf(
            arrayOf<Any?>(app, extend),
            arrayOf<Any?>(app),
            arrayOf<Any?>(extend),
            emptyArray<Any?>()
        )
        var initErr: Throwable? = null
        var initDone = false
        for (params in initCandidates) {
            val m = findMethod(obj.javaClass, "init", params) ?: continue
            try {
                m.isAccessible = true
                m.invoke(obj, *params)
                initDone = true
                break
            } catch (e: Throwable) {
                initErr = (e as? InvocationTargetException)?.targetException ?: e
                injectContext(obj, app)
            }
        }
        if (!initDone && initErr != null) throw Exception(
            "init 调用失败: ${describe(initErr)}" + initErrorSuffix(jarFile))
        injectContext(obj, app)
        entries[key] = Entry(obj, clazz)
    }

    private fun initErrorSuffix(jarFile: File): String {
        val e = initErrors[jarFile.absolutePath]
        return if (e.isNullOrEmpty()) "" else " [Init.init 失败: $e]"
    }

    /** 把 applicationContext 注入对象层级里所有为 null 的 Context 类型字段。 */
    private fun injectContext(obj: Any, app: Context) {
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                try {
                    if (!f.type.isAssignableFrom(app.javaClass)) continue
                    f.isAccessible = true
                    val target = if (java.lang.reflect.Modifier.isStatic(f.modifiers)) null else obj
                    if (f.get(target) == null) f.set(target, app)
                } catch (e: Throwable) { /* 单字段失败不挡 */ }
            }
            c = c.superclass
        }
    }

    /** Init 类的静态 Context 字段兜底(Init.init 没存住时 Init.context() 返回 null)。 */
    private fun ensureInitContext(initCls: Class<*>, app: Context) {
        for (f in initCls.declaredFields) {
            try {
                if (!java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                if (!f.type.isAssignableFrom(app.javaClass)) continue
                f.isAccessible = true
                if (f.get(null) == null) f.set(null, app)
            } catch (e: Throwable) { }
        }
        // 单例实例的 Context 字段也注入
        try {
            val inst = try { initCls.getMethod("get").invoke(null) }
                catch (e: Throwable) {
                    try { initCls.getField("INSTANCE").get(null) } catch (e2: Throwable) { null }
                }
            if (inst != null) injectContext(inst, app)
        } catch (e: Throwable) { }
    }

    /** 反射调 jar 的 com.github.catvod.spider.Init.init(Context),成功后每 loader 一次;失败下次重试。 */
    private fun initJar(ctx: Context, jarFile: File, loader: DexClassLoader) {
        val path = jarFile.absolutePath
        if (initErrors[path] == "") return // 已成功(或无 Init 类)才跳过
        try {
            val initCls = try { loader.loadClass("com.github.catvod.spider.Init") }
                catch (e: Throwable) { null }
            if (initCls == null) { initErrors[path] = ""; return }
            val app = ctx.applicationContext ?: ctx
            com.github.catvod.crawler.Spider.appContext = app
            val m = initCls.declaredMethods.firstOrNull {
                it.name == "init" && it.parameterCount == 1 &&
                    Context::class.java.isAssignableFrom(it.parameterTypes[0])
            } ?: run { ensureInitContext(initCls, app); initErrors[path] = ""; return }
            m.isAccessible = true
            if (java.lang.reflect.Modifier.isStatic(m.modifiers)) {
                m.invoke(null, app)
            } else {
                val inst = try { initCls.getMethod("get").invoke(null) }
                    catch (e: Throwable) {
                        try { initCls.getField("INSTANCE").get(null) }
                        catch (e2: Throwable) {
                            initCls.getDeclaredConstructor()
                                .apply { isAccessible = true }.newInstance()
                        }
                    }
                m.invoke(inst, app)
            }
            ensureInitContext(initCls, app)
            initErrors[path] = ""
        } catch (e: Throwable) {
            val t = (e as? InvocationTargetException)?.targetException ?: e
            initErrors[path] = describe(t)
        }
    }

    // jar 内 lib 目录下的 .so 解压到 files/jar_libs,作 nativeLibraryDirectories。
    private fun extractNativeLibs(ctx: Context, jarFile: File): String? {
        return try {
            val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: return null
            val dir = File(ctx.filesDir, "jar_libs/" + md5(jarFile.absolutePath.toByteArray()))
            var found = false
            java.util.zip.ZipFile(jarFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (e.isDirectory || !e.name.endsWith(".so")) continue
                    if (!e.name.contains(abi) && !e.name.startsWith("lib/")) continue
                    dir.mkdirs()
                    val out = File(dir, e.name.substringAfterLast('/'))
                    if (!out.exists() || out.length() != e.size) {
                        zip.getInputStream(e).use { input ->
                            out.outputStream().use { input.copyTo(it) }
                        }
                        out.setReadOnly()
                    }
                    found = true
                }
            }
            if (found) dir.absolutePath else null
        } catch (e: Throwable) { null }
    }

    /** 构造器变体容错:无参/(Context)/(Context,String)/(String)/INSTANCE/Unsafe 兜底。 */
    private fun instantiate(ctx: Context, clazz: Class<*>, clsName: String,
                            extend: String, jarFile: File): Any {
        val app = ctx.applicationContext
        val variants: List<Array<Any?>> = listOf(
            emptyArray<Any?>(), arrayOf<Any?>(app),
            arrayOf<Any?>(app, extend), arrayOf<Any?>(extend))
        var lastErr: Throwable? = null
        for (params in variants) {
            val ctor = clazz.declaredConstructors.firstOrNull {
                it.parameterCount == params.size && it.parameterTypes.indices.all { i ->
                    params[i] == null || it.parameterTypes[i].isInstance(params[i]) ||
                        it.parameterTypes[i] == String::class.java
                }
            } ?: continue
            try {
                ctor.isAccessible = true
                return ctor.newInstance(*params)
            } catch (e: Throwable) {
                lastErr = (e as? InvocationTargetException)?.targetException ?: e
            }
        }
        try { return clazz.getField("INSTANCE").get(null)!! }
        catch (e: Throwable) { if (lastErr == null) lastErr = e }
        // 最后兜底:Unsafe 跳过构造器(普通源靠 init 补状态;guard 委托为空仍会报错,
        // 但错误会带完整链)。Android 的 Unsafe 在 sun.misc.Unsafe。
        try {
            val unsafeCls = Class.forName("sun.misc.Unsafe")
            val f = unsafeCls.getDeclaredField("theUnsafe").apply { isAccessible = true }
            val unsafe = f.get(null)
            return unsafeCls.getMethod("allocateInstance", Class::class.java)
                .invoke(unsafe, clazz)!!
        } catch (e: Throwable) { if (lastErr == null) lastErr = e }
        throw Exception("实例化 $clsName 失败: ${describe(lastErr)}" +
            initErrorSuffix(jarFile))
    }

    /** 枚举 jar 内 dex 的全部类名(解析 classes*.dex 的 class_defs,不依赖 DexFile)。 */
    private fun dexClassNames(jarFile: File): List<String> {
        val out = ArrayList<String>()
        try {
            java.util.zip.ZipFile(jarFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.name.matches(Regex("classes\\d*\\.dex"))) continue
                    val dex = zip.getInputStream(e).readBytes()
                    out.addAll(parseDexClassNames(dex))
                }
            }
        } catch (e: Exception) { /* 枚举失败不挡主流程 */ }
        return out
    }

    private fun parseDexClassNames(dex: ByteArray): List<String> {
        fun u32(o: Int) = (dex[o].toInt() and 0xff) or
            ((dex[o + 1].toInt() and 0xff) shl 8) or
            ((dex[o + 2].toInt() and 0xff) shl 16) or
            ((dex[o + 3].toInt() and 0xff) shl 24)
        fun uleb(o0: Int): Pair<Int, Int> {
            var r = 0; var s = 0; var o = o0
            while (true) {
                val b = dex[o].toInt() and 0xff; o++
                r = r or ((b and 0x7f) shl s)
                if (b and 0x80 == 0) break
                s += 7
            }
            return r to o
        }
        if (dex.size < 112) return emptyList()
        val stringSize = u32(56); val stringOff = u32(60)
        val typeSize = u32(64); val typeOff = u32(68)
        val classSize = u32(96); val classOff = u32(100)
        val strings = ArrayList<String>(stringSize)
        for (i in 0 until stringSize) {
            val (_, o) = uleb(u32(stringOff + i * 4))
            var end = o
            while (end < dex.size && dex[end].toInt() != 0) end++
            strings.add(String(dex, o, end - o, Charsets.UTF_8))
        }
        val types = (0 until typeSize).map { strings[u32(typeOff + it * 4)] }
        return (0 until classSize).map {
            types[u32(classOff + it * 32)]
                .removePrefix("L").removeSuffix(";").replace('/', '.')
        }
    }

    private fun downloadJar(ctx: Context, jarUrl: String): File {
        // spider 字段格式: url;md5;hash值 或 url;md5=hash值
        val parts = jarUrl.split(";")
        val url = parts[0].trim()
        val md5Want = parts.drop(1).map { it.trim().removePrefix("md5=").lowercase() }
            .firstOrNull { it.matches(Regex("[0-9a-f]{32}")) } ?: ""
        val dir = File(ctx.filesDir, "jars").apply { mkdirs() }
        val name = md5(url.toByteArray()) + ".jar"
        val file = File(dir, name)
        if (file.exists() && file.length() > 0 &&
            (md5Want.isEmpty() || md5(file.readBytes()) == md5Want)) return file
        try {
            var bytes = SpiderManager.httpGetBytes(url, 30000)
            if (bytes.isEmpty()) throw Exception("jar 下载为空")
            // jar 伪装成图片/尾巴藏 zip 时,从 PK 头处截取
            if (!(bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())) {
                val pk = bytes.indexOfSub(byteArrayOf(0x50, 0x4b, 0x03, 0x04))
                if (pk > 0) bytes = bytes.copyOfRange(pk, bytes.size)
            }
            if (md5Want.isNotEmpty() && md5(bytes) != md5Want && file.exists())
                return file // md5 不符但有旧缓存先用旧的
            val tmp = File(dir, "$name.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(file)
            file.setReadOnly() // Android 14+ 动态加载 dex 要求只读
        } catch (e: Exception) {
            if (!file.exists()) throw Exception("jar 下载失败: ${describe(e)}")
        }
        return file
    }

    private fun ByteArray.indexOfSub(sub: ByteArray): Int {
        outer@ for (i in 0..size - sub.size) {
            for (j in sub.indices) if (this[i + j] != sub[j]) continue@outer
            return i
        }
        return -1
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
        // guard 委托内部失败常被吞掉返回 null/空串,界面只会看到「失败: null」。
        // 分类/详情/播放返回空直接报错说清;首页/搜索空返回容忍(可能真没结果)。
        val emptyRet = ret == null || (ret is String && ret.isBlank())
        if (emptyRet && method in listOf("categoryContent", "detailContent", "playerContent"))
            throw Exception("$method 返回空(源内部失败被 guard 吞掉,常见缺壳子兼容类或源站请求失败)")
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
        // 嗷呜/饭太硬 guard 用 proxyLocal,普通 jar 用 localProxy,个别用 proxy
        var ret: Any? = null
        for (name in listOf("localProxy", "proxyLocal", "proxy")) {
            ret = invokeAny(e.obj, name, listOf(arrayOf<Any?>(map)), required = false)
            if (ret != null) break
        }
        ret ?: return Triple(502, "text/plain", "empty proxy".toByteArray())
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
        var lastErr: Throwable? = null
        for (params in candidates) {
            val m = findMethod(obj.javaClass, name, params) ?: continue
            try {
                m.isAccessible = true
                return m.invoke(obj, *params)
            } catch (e: InvocationTargetException) {
                throw Exception("$name 调用失败: ${describe(e.targetException ?: e)}")
            } catch (e: Throwable) {
                lastErr = e
            }
        }
        if (required) throw Exception("jar 源没有方法 $name" +
            (lastErr?.let { ": ${describe(it)}" } ?: ""))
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
