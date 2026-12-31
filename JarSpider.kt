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
    /** 代理响应:status/ctype/body + 额外响应头(Location 等,重定向靠它)。 */
    data class ProxyResp(val status: Int, val ctype: String, val body: ByteArray,
                         val headers: Map<String, String> = emptyMap())

    private class Entry(val obj: Any, val cls: Class<*>, val loader: DexClassLoader,
                        val jarFile: File, val extend: String, val ctx: Context,
                        val apiUrl: String = "")
    private val entries = ConcurrentHashMap<String, Entry>()
    /** 最近加载/调用的 jar 站 key:Proxy.getUrl() 和无 siteKey 的代理地址靠它路由。 */
    @Volatile private var curKey: String = ""
    fun currentKey(): String =
        if (curKey.isNotEmpty() && entries.containsKey(curKey)) curKey
        else entries.keys.firstOrNull() ?: ""
    fun hasEntry(key: String): Boolean = entries.containsKey(key)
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
        ensureTvDatabase(ctx)
        val logMark = com.github.catvod.crawler.SpiderDebug.mark()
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
        var obj = instantiate(ctx, clazz, clsName, extend, jarFile)
        if (delegateNull(obj)) {
            // 委托为 null:Init loader 没装好(嗷呜要联网下 woshinidie.jar 解密,
            // 首次失败 loader 为 null,getSpider 返回 null)。强制重跑 Init.init
            // (清成功缓存)后再实例化一次;还空就明确报错带日志,别留到调用时 NPE。
            initErrors.remove(jarFile.absolutePath)
            initJar(ctx, jarFile, loader)
            obj = instantiate(ctx, clazz, clsName, extend, jarFile)
            if (delegateNull(obj)) throw Exception(
                "jar 源委托为空(Init.getSpider 返回 null,loader 未装好," +
                    "常见 guard 载荷下载/解密失败,检查网络后重试)" +
                    initErrorSuffix(jarFile) + guardLogs(logMark))
        }
        // 有些 jar 的 init 里直接用基类 context 字段/Init.context() 取
        // getSharedPreferences,字段为 null 就 NPE(Appgz.init)。init 前先注入。
        injectContext(obj, app)
        // FongMi 基类 siteKey 字段:部分源靠它拼代理/区分站,init 前注入
        try {
            var c: Class<*>? = obj.javaClass
            while (c != null) {
                val f = c.declaredFields.firstOrNull { it.name == "siteKey" }
                if (f != null) {
                    f.isAccessible = true
                    if (f.get(obj) == null) f.set(obj, key)
                    break
                }
                c = c.superclass
            }
        } catch (e: Throwable) { }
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
        // guard 的 init(Context,String) 委托为 null 会 NPE,旧逻辑再试基类桩
        // init(Context) 成功就把失败掩盖了,调用时才 NPE。有非基类 init 时
        // 只试非基类的,失败就如实报错。
        val hasOwnInit = initCandidates.any {
            val m = findMethod(obj.javaClass, "init", it)
            m != null && m.declaringClass.name != "com.github.catvod.crawler.Spider"
        }
        for (params in initCandidates) {
            val m = findMethod(obj.javaClass, "init", params) ?: continue
            if (hasOwnInit &&
                m.declaringClass.name == "com.github.catvod.crawler.Spider") continue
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
            "init 调用失败: ${describe(initErr)}" + initErrorSuffix(jarFile) +
                guardLogs(logMark))
        injectContext(obj, app)
        entries[key] = Entry(obj, clazz, loader, jarFile, extend, app, apiUrl)
        curKey = key
    }

    /**
     * guard 解密载荷按 FongMi 习惯直接开 databases/tv(SQLiteCantOpen:
     * 壳子从没用过 SQLite,databases 目录不存在)。加载 jar 前预建目录+空库,
     * 表按 FongMi AppDatabase 常见结构建(keep/history/site/live/config/track),
     * 已存在则不动数据。
     */
    fun ensureTvDatabase(ctx: Context) {
        try {
            val dir = File(ctx.dataDir, "databases").apply { mkdirs() }
            val dbFile = File(dir, "tv")
            val db = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
            db.use {
                it.execSQL("CREATE TABLE IF NOT EXISTS `Keep` (`key` TEXT NOT NULL, `siteKey` TEXT, `vodId` TEXT, `vodName` TEXT, `vodPic` TEXT, `createTime` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`key`))")
                it.execSQL("CREATE TABLE IF NOT EXISTS `History` (`key` TEXT NOT NULL, `siteKey` TEXT, `vodId` TEXT, `vodName` TEXT, `vodPic` TEXT, `vodFlag` TEXT, `vodRemarks` TEXT, `episodeUrl` TEXT, `position` INTEGER NOT NULL DEFAULT 0, `duration` INTEGER NOT NULL DEFAULT 0, `createTime` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`key`))")
                it.execSQL("CREATE TABLE IF NOT EXISTS `Site` (`key` TEXT NOT NULL, `name` TEXT, `api` TEXT, `ext` TEXT, PRIMARY KEY(`key`))")
                it.execSQL("CREATE TABLE IF NOT EXISTS `Live` (`name` TEXT NOT NULL, `url` TEXT, PRIMARY KEY(`name`))")
                it.execSQL("CREATE TABLE IF NOT EXISTS `Config` (`id` INTEGER NOT NULL, `name` TEXT, `url` TEXT, `json` TEXT, `type` INTEGER NOT NULL DEFAULT 0, `time` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))")
                it.execSQL("CREATE TABLE IF NOT EXISTS `Track` (`key` TEXT NOT NULL, `type` INTEGER NOT NULL DEFAULT 0, `name` TEXT, `value` TEXT, PRIMARY KEY(`key`))")
                it.execSQL("CREATE TABLE IF NOT EXISTS `Device` (`uuid` TEXT NOT NULL, PRIMARY KEY(`uuid`))")
            }
        } catch (e: Throwable) { /* 预建失败不挡加载,guard 自己会报 */ }
    }

    /** guard 委托字段(Spider 类型)为 null:Init.getSpider 没拿到真实源(嗷呜 AowuShinidie)。 */
    private fun delegateNull(obj: Any): Boolean {
        var c: Class<*>? = obj.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                try {
                    if (java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                    if (f.type.name != "com.github.catvod.crawler.Spider") continue
                    f.isAccessible = true
                    if (f.get(obj) == null) return true
                } catch (e: Throwable) { }
            }
            c = c.superclass
        }
        return false
    }

    private fun guardLogs(mark: Long): String {
        val logs = com.github.catvod.crawler.SpiderDebug.since(mark)
            .ifEmpty { com.github.catvod.crawler.SpiderDebug.recent(5) }
        return if (logs.isEmpty()) " [guard 无日志]" else " [guard日志: $logs]"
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
            // Init.init 没抛错不等于装好:嗷呜载荷下载失败时 loader 为 null,
            // getSpider 返回 null 委托。查 loader(),为空记失败,下次加载重试。
            val loaderNull = try {
                val lm = initCls.declaredMethods.firstOrNull {
                    it.name == "loader" && it.parameterCount == 0 }
                lm?.apply { isAccessible = true }?.invoke(null) == null && lm != null
            } catch (e: Throwable) { false }
            initErrors[path] = if (loaderNull)
                "Init.loader 为 null(guard 载荷下载/解密未完成)" else ""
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
        var e = entries[key] ?: throw Exception("jar 源未加载: $key")
        if (delegateNull(e.obj) && e.apiUrl.isNotEmpty()) {
            // 旧条目委托为空(loader 当时没装好):重新加载一次再调用
            load(e.ctx, key, e.apiUrl, e.extend)
            e = entries[key] ?: throw Exception("jar 源未加载: $key")
        }
        curKey = key
        val logMark = com.github.catvod.crawler.SpiderDebug.mark()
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
            "detailContent" -> detailWithRetry(e, args)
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
            "action" -> invokeAny(e.obj, method, listOf(
                arrayOf<Any?>(args.optString(0))))
            "liveContent" -> invokeAny(e.obj, method, listOf(
                arrayOf<Any?>(args.optString(0)), emptyArray()))
            else -> invokeAny(e.obj, method, listOf(emptyArray()))
        }
        // guard 委托内部失败常被吞掉返回 null/空串,界面只会看到「失败: null」。
        // 分类/详情/播放返回空直接报错说清;首页/搜索空返回容忍(可能真没结果)。
        val emptyRet = ret == null || (ret is String && ret.isBlank())
        if (emptyRet && method in listOf("categoryContent", "detailContent", "playerContent")) {
            // guard 内部失败常只打 SpiderDebug.log 就吞掉:把本次调用日志拼进报错定位
            val logs = com.github.catvod.crawler.SpiderDebug.since(logMark)
                .ifEmpty { com.github.catvod.crawler.SpiderDebug.recent(5) }
            throw Exception("$method 返回空(源内部失败被 guard 吞掉,常见缺壳子兼容类或源站请求失败)" +
                if (logs.isEmpty()) " [guard 无日志]" else " [guard日志: $logs]")
        }
        val obj = when (ret) {
            null -> JSONObject()
            is JSONObject -> ret
            is JSONArray -> JSONObject().put("list", ret)
            is String -> try { JSONObject(ret) }
                catch (ex: Exception) { JSONObject().put("value", ret) }
            else -> JSONObject().put("value", ret.toString())
        }
        if (method == "detailContent" &&
            (obj.optJSONArray("list")?.length() ?: 0) == 0 &&
            obj.optString("url").isEmpty()) {
            val logs = com.github.catvod.crawler.SpiderDebug.since(logMark)
            if (logs.isNotEmpty())
                throw Exception("$method 返回空列表 [guard日志: $logs]")
        }
        normalizeResult(key, method, obj)
        return obj
    }

    /**
     * detailContent 逐个试参数格式:guard 委托内部失败常被吞成空返回(瓜子站),
     * List<String> 返回空再试 String;还空就重新 init(ext)+homeContent 拿会话后重试。
     */
    private fun detailWithRetry(e: Entry, args: JSONArray): Any? {
        val ids = ArrayList<String>()
        val ia = args.optJSONArray(0)
        if (ia != null) for (i in 0 until ia.length()) ids.add(ia.optString(i))
        else if (args.optString(0).isNotEmpty()) ids.add(args.optString(0))
        val id = ids.firstOrNull() ?: ""
        fun usable(r: Any?): Boolean {
            if (r == null) return false
            if (r is String) {
                if (r.isBlank()) return false
                return try {
                    val o = JSONObject(r)
                    (o.optJSONArray("list")?.length() ?: 0) > 0
                } catch (ex: Exception) { false }
            }
            if (r is JSONObject) return (r.optJSONArray("list")?.length() ?: 0) > 0
            return true
        }
        fun tryAll(): Any? {
            var last: Any? = null
            for (params in listOf(arrayOf<Any?>(ids), arrayOf<Any?>(id))) {
                val m = findMethod(e.obj.javaClass, "detailContent", params) ?: continue
                try {
                    m.isAccessible = true
                    val r = m.invoke(e.obj, *params)
                    if (usable(r)) return r
                    if (r != null && r.toString().isNotBlank()) last = r
                } catch (ex: Throwable) {
                    val t = (ex as? InvocationTargetException)?.targetException ?: ex
                    throw Exception("detailContent 调用失败: ${describe(t)}")
                }
            }
            return last
        }
        val first = tryAll()
        if (first != null && usable(first)) return first
        // 会话/token 可能没建立:重新 init(带 ext)+homeContent 后再试一轮
        try {
            val app = e.ctx.applicationContext ?: e.ctx
            injectContext(e.obj, app)
            findMethod(e.obj.javaClass, "init", arrayOf<Any?>(app, e.extend))
                ?.apply { isAccessible = true }?.invoke(e.obj, app, e.extend)
            injectContext(e.obj, app)
            findMethod(e.obj.javaClass, "homeContent", arrayOf<Any?>(true))
                ?.apply { isAccessible = true }?.invoke(e.obj, true)
        } catch (ex: Throwable) { /* 重试准备失败不挡,下面照样再试 detail */ }
        val again = tryAll()
        if (again != null && usable(again)) return again
        return again ?: first ?: ""
    }

    /**
     * 规范化 jar 返回:本地代理地址补 siteKey(无 siteKey 代理端点没法路由),
     * 127.0.0.1/localhost 其它端口改 9978,相对 /proxy 补全;
     * playerContent 的 url 数组/header 字符串格式统一,缺 header 给 okhttp UA,
     * 代理 m3u8 补 format=hls(否则 EXO 按普通文件解析播放列表失败)。
     */
    private fun normalizeResult(key: String, method: String, obj: JSONObject) {
        fun fixProxyUrl(u: String): String {
            var s = u.trim()
            if (s.startsWith("/proxy?") || s.startsWith("proxy?"))
                s = "http://127.0.0.1:9978/" + s.trimStart('/')
            val m = Regex("^https?://(127\\.0\\.0\\.1|localhost)(:\\d+)?(/proxy\\?.*)$")
                .matchEntire(s) ?: return s
            s = "http://127.0.0.1:9978" + m.groupValues[3]
            if (!s.contains("siteKey="))
                s += (if (s.contains("?")) "&" else "?") +
                    "siteKey=" + java.net.URLEncoder.encode(key, "UTF-8")
            return s
        }
        fun walk(v: Any?) {
            when (v) {
                is JSONObject -> {
                    val keys = ArrayList<String>()
                    v.keys().forEach { keys.add(it) }
                    for (k in keys) {
                        val child = v.opt(k)
                        if (child is String && child.contains("/proxy?"))
                            v.put(k, fixProxyUrl(child))
                        else walk(child)
                    }
                }
                is JSONArray -> for (i in 0 until v.length()) {
                    val child = v.opt(i)
                    if (child is String && child.contains("/proxy?"))
                        v.put(i, fixProxyUrl(child))
                    else walk(child)
                }
            }
        }
        walk(obj)
        if (method != "playerContent") return
        // url 可能是数组:[名称,地址,...] 或 [地址],取第一个 http 地址
        val urlAny = obj.opt("url")
        if (urlAny is JSONArray) {
            var picked = ""
            for (i in 0 until urlAny.length()) {
                val t = urlAny.optString(i)
                if (t.startsWith("http")) { picked = t; break }
            }
            obj.put("url", fixProxyUrl(picked))
        } else if (urlAny is String) {
            obj.put("url", fixProxyUrl(urlAny))
        }
        // header 可能是 JSON 字符串或 "k:v" 数组,统一成 JSONObject
        var header = obj.optJSONObject("header")
        val headerAny = obj.opt("header")
        if (header == null && headerAny is String && headerAny.isNotBlank()) {
            header = try { JSONObject(headerAny) } catch (ex: Exception) { null }
            if (header != null) obj.put("header", header)
        }
        if (header == null && headerAny is JSONArray) {
            header = JSONObject()
            for (i in 0 until headerAny.length()) {
                val line = headerAny.optString(i)
                val idx = line.indexOf(':')
                if (idx > 0) header.put(line.substring(0, idx).trim(),
                    line.substring(idx + 1).trim())
            }
            obj.put("header", header)
        }
        val url = obj.optString("url")
        if (url.startsWith("http") && !url.contains("127.0.0.1")) {
            if (header == null) { header = JSONObject(); obj.put("header", header) }
            val hasUa = header.keys().asSequence()
                .any { it.equals("User-Agent", true) }
            if (!hasUa) header.put("User-Agent", "okhttp/4.12.0")
        }
        if (obj.optString("format").isEmpty()) {
            val u = url.lowercase()
            if (u.contains(".m3u8") || u.contains("type=m3u8") ||
                u.contains("format=hls") || u.contains("/m3u8/"))
                obj.put("format", "hls")
        }
    }

    /**
     * 本地代理:依次试 spider 的 proxyLocal/localProxy/proxy,
     * 都没有/返回空再走 jar 的 Init.proxyInvoke(Map)
     * (饭太硬 BaseSpiderGuard 没有 proxyLocal,代理全靠 Init.proxyInvoke;
     * 壳子 Proxy.proxy 也路由到这里)。返回 Object[]{status,ctype,body[,headers]}。
     */
    fun proxy(key: String, params: JSONObject): ProxyResp {
        val e = entries[key] ?: return ProxyResp(502, "text/plain",
            "jar spider not loaded: $key".toByteArray())
        curKey = key
        val map = HashMap<String, String>()
        params.keys().forEach { k -> map[k] = params.optString(k) }
        var lastErr: Throwable? = null
        for (name in listOf("proxyLocal", "localProxy", "proxy")) {
            val m = findMethod(e.obj.javaClass, name, arrayOf<Any?>(map)) ?: continue
            // 基类桩的 proxyLocal 返回空数组,不能当成功挡住 Init.proxyInvoke
            if (m.declaringClass.name == "com.github.catvod.crawler.Spider") continue
            try {
                m.isAccessible = true
                val ret = m.invoke(e.obj, map)
                if (ret != null && !(ret is Array<*> && ret.isEmpty()))
                    return toProxyResp(ret)
            } catch (ex: Throwable) {
                lastErr = (ex as? InvocationTargetException)?.targetException ?: ex
            }
        }
        // Init.proxyInvoke(Map):guard 解密载荷的代理入口
        try {
            val initCls = e.loader.loadClass("com.github.catvod.spider.Init")
            val m = initCls.declaredMethods.firstOrNull {
                it.name == "proxyInvoke" && it.parameterCount == 1
            }
            if (m != null) {
                m.isAccessible = true
                val target = if (java.lang.reflect.Modifier.isStatic(m.modifiers)) null
                    else try { initCls.getMethod("get").invoke(null) }
                        catch (ex: Throwable) {
                            try { initCls.getField("INSTANCE").get(null) }
                            catch (ex2: Throwable) { null }
                        }
                val ret = m.invoke(target, map)
                if (ret != null && !(ret is Array<*> && ret.isEmpty()))
                    return toProxyResp(ret)
            }
        } catch (ex: Throwable) {
            lastErr = (ex as? InvocationTargetException)?.targetException ?: ex
        }
        return ProxyResp(502, "text/plain",
            ("empty proxy" + (lastErr?.let { ": ${describe(it)}" } ?: "")).toByteArray())
    }

    private fun toProxyResp(ret: Any): ProxyResp = when (ret) {
        is Array<*> -> {
            val status = (ret.getOrNull(0) as? Number)?.toInt() ?: 200
            val ctype = ret.getOrNull(1)?.toString() ?: "application/octet-stream"
            val headers = HashMap<String, String>()
            when (val h = ret.getOrNull(3)) {
                is Map<*, *> -> for ((k, v) in h)
                    if (k != null && v != null) headers[k.toString()] = v.toString()
                is JSONObject -> h.keys().forEach { k -> headers[k] = h.optString(k) }
            }
            ProxyResp(status, ctype, toBytes(ret.getOrNull(2)), headers)
        }
        is ByteArray -> ProxyResp(200, "application/octet-stream", ret)
        is InputStream -> ProxyResp(200, "application/octet-stream", ret.use { it.readBytes() })
        is String -> ProxyResp(200, "text/plain", ret.toByteArray())
        else -> ProxyResp(200, "text/plain", ret.toString().toByteArray())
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
