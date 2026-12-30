package com.zaier.shell

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 本地源导入(爸爸自己加源):单体 .py/.js 文件或整个文件夹批量导入,
 * 复制进壳子 files/local_sources 并登记,主页源列表里和接口站排在一起用。
 * JS 包说明:壳子没有 Node 引擎,CatVod 风格 JS 源(export default /
 * module.exports 的 spider)用现有 WebView/QuickJS 引擎跑;依赖 Node
 * 内置模块(fs/http/crypto/child_process 等)或 npm 包的包跑不了,导入时明确提示。
 */
object LocalSources {
    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)

    fun registry(ctx: Context): JSONArray =
        try { JSONArray(prefs(ctx).getString("local_sources", "[]")) }
        catch (e: Exception) { JSONArray() }

    /** 登记的本地站(给主页合并进源列表),返回副本。 */
    fun sites(ctx: Context): JSONArray {
        val src = registry(ctx); val out = JSONArray()
        for (i in 0 until src.length()) src.optJSONObject(i)?.let { out.put(JSONObject(it.toString())) }
        return out
    }

    fun count(ctx: Context): Int = registry(ctx).length()

    private fun saveRegistry(ctx: Context, arr: JSONArray) {
        prefs(ctx).edit().putString("local_sources", arr.toString()).apply()
    }

    private fun md5(s: String): String =
        java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }

    /** 站 key:文件名是英文就用文件名(和源内 localProxy siteKey 对上的机会大),中文名用哈希。 */
    private fun keyOf(fileName: String): String {
        val base = fileName.substringBeforeLast('.')
        val ascii = base.replace(Regex("[^A-Za-z0-9_]"), "_").trim('_')
        return if (ascii.length >= 2 && ascii.any { it.isLetter() }) ascii
               else "local_" + md5(fileName).take(8)
    }

    data class ImportResult(val name: String, val kind: String, val warning: String?)

    /**
     * 导入一个源文件内容。kindHint="py"/"js" 时只收对应后缀,"any" 都收。
     * 不是 spider 形态的直接抛错说明;Node 依赖的 JS 给 warning 但仍登记(检测时会报)。
     */
    fun importBytes(ctx: Context, fileName: String, bytes: ByteArray,
                    kindHint: String): ImportResult {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext != "py" && ext != "js")
            throw Exception("只支持 .py / .js 源文件,这个是 .$ext")
        if (kindHint == "py" && ext != "py") throw Exception("这里只导入 .py 文件")
        if (kindHint == "js" && ext != "js") throw Exception("这里只导入 JS 包(.js)")
        if (bytes.isEmpty()) throw Exception("文件是空的")
        if (bytes.size > 5 * 1024 * 1024) throw Exception("文件太大(超过5MB)")
        val text = String(bytes, Charsets.UTF_8)
        var warning: String? = null
        if (ext == "py") {
            val looksSpider = text.contains("class Spider") ||
                text.contains("def homeContent") || text.contains("def categoryContent")
            if (!looksSpider)
                throw Exception("这个 py 里没找到 Spider 类/homeContent,不像 TVBox py 源")
        } else {
            val looksSpider = Regex(
                "(home|category|detail|search|play)\\s*[:=]|function\\s+(home|category)|export\\s+default|module\\.exports")
                .containsMatchIn(text)
            val nodeDeps = Regex(
                "require\\s*\\(\\s*['\"](fs|path|http|https|crypto|child_process|os|net|stream|util|buffer)['\"]|process\\.(env|exit|argv)|__dirname|__filename")
                .containsMatchIn(text)
            if (!looksSpider && nodeDeps)
                throw Exception("这是 NodeJS 包(用了 Node 内置模块),壳子没有 Node 引擎,跑不了")
            if (!looksSpider)
                throw Exception("这个 JS 里没找到 spider 的 home/category,不像 CatVod JS 源")
            if (nodeDeps)
                warning = "用了 Node 内置模块,壳子没有 Node 引擎,可能跑不了(批量检测里能看结果)"
            if (text.contains("cheerio") || Regex("(?<![\\w.])load\\s*\\(").containsMatchIn(text))
                warning = (warning?.plus(";") ?: "") + "依赖 cheerio load(),现有 JS 引擎暂不支持"
        }
        val key = keyOf(fileName)
        val dir = File(ctx.filesDir, "local_sources").apply { mkdirs() }
        val out = File(dir, "$key.$ext")
        out.writeBytes(bytes)
        val name = fileName.substringBeforeLast('.').ifEmpty { key }
        val site = JSONObject()
            .put("key", key).put("name", "📁$name").put("type", 3)
            .put("api", Uri.fromFile(out).toString())
            .put("searchable", 1).put("quickSearch", 1).put("filterable", 1)
            .put("ext", "").put("kind", ext).put("fileName", fileName)
        val old = registry(ctx); val arr = JSONArray().put(site)
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("key") != key) arr.put(o)
        }
        saveRegistry(ctx, arr)
        SpiderManager.forgetSpider(ctx, key) // 同名重导入:清旧缓存/已加载,下次进站用新版
        return ImportResult(name, ext, warning)
    }

    fun importUri(ctx: Context, uri: Uri, kindHint: String): ImportResult {
        var name = "source"
        try {
            ctx.contentResolver.query(uri,
                arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
        } catch (e: Exception) { }
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw Exception("无法读取所选文件")
        return importBytes(ctx, name, bytes, kindHint)
    }

    data class BatchResult(val ok: List<String>, val skipped: List<String>,
                           val warnings: List<String>)

    /** 导入整个文件夹(递归):py 文件夹收 .py,JS 批量收 .js(跳过 node_modules)。 */
    fun importTree(ctx: Context, treeUri: Uri, kindHint: String): BatchResult {
        val ok = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        fun walk(docId: String, depth: Int) {
            if (depth > 6 || ok.size + skipped.size > 300) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE)
            ctx.contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (name != "node_modules" && !name.startsWith("."))
                            walk(id, depth + 1)
                        continue
                    }
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext != "py" && ext != "js") continue
                    if (kindHint == "py" && ext != "py") continue
                    if (kindHint == "js" && ext != "js") continue
                    if (name == "__init__.py") continue
                    try {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                        val bytes = ctx.contentResolver.openInputStream(docUri)
                            ?.use { it.readBytes() } ?: throw Exception("读不了")
                        val r = importBytes(ctx, name, bytes, kindHint)
                        ok.add(r.name)
                        r.warning?.let { warnings.add("${r.name}:$it") }
                    } catch (e: Exception) {
                        skipped.add("$name(${e.message})")
                    }
                }
            }
        }
        walk(rootId, 0)
        return BatchResult(ok, skipped, warnings)
    }

    fun remove(ctx: Context, key: String) {
        val old = registry(ctx); val arr = JSONArray()
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("key") == key) {
                try {
                    val path = Uri.parse(o.optString("api")).path
                    if (path != null) File(path).delete()
                } catch (e: Exception) { }
            } else arr.put(o)
        }
        saveRegistry(ctx, arr)
        SpiderManager.forgetSpider(ctx, key)
    }
}
