package com.github.catvod.utils

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.widget.Toast
import com.github.catvod.crawler.Spider
import com.github.catvod.crawler.SpiderDebug
import com.google.gson.Gson
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.DecimalFormat
import java.util.Locale
import java.util.regex.Pattern
import java.util.zip.ZipInputStream

/**
 * CatVod 壳子兼容工具层:guard 解密载荷/普通 jar 源调 utils.*,
 * 壳子不提供就 NoClassDefFoundError 被 guard 吞成空返回。
 * 签名按 FongMi CatVodSpider 常用 utils 实现真功能(不是空桩):
 * Prefers 存 SharedPreferences、Path 落 app 私有目录、Util/Misc 真计算。
 * context 统一取 Spider.appContext(JarSpider 加载 jar 前注入)。
 */
internal fun catContext(): Context? = Spider.appContext

class Prefers {
    companion object {
        private fun prefs(): SharedPreferences? =
            catContext()?.getSharedPreferences("catvod", Context.MODE_PRIVATE)

        @JvmStatic
        fun getString(key: String): String = getString(key, "")

        @JvmStatic
        fun getString(key: String, defaultValue: String): String =
            prefs()?.getString(key, defaultValue) ?: defaultValue

        @JvmStatic
        fun getInt(key: String): Int = getInt(key, 0)

        @JvmStatic
        fun getInt(key: String, defaultValue: Int): Int =
            prefs()?.getInt(key, defaultValue) ?: defaultValue

        @JvmStatic
        fun getLong(key: String): Long = getLong(key, 0L)

        @JvmStatic
        fun getLong(key: String, defaultValue: Long): Long =
            prefs()?.getLong(key, defaultValue) ?: defaultValue

        @JvmStatic
        fun getFloat(key: String): Float = getFloat(key, 0f)

        @JvmStatic
        fun getFloat(key: String, defaultValue: Float): Float =
            prefs()?.getFloat(key, defaultValue) ?: defaultValue

        @JvmStatic
        fun getBoolean(key: String): Boolean = getBoolean(key, false)

        @JvmStatic
        fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            prefs()?.getBoolean(key, defaultValue) ?: defaultValue

        @JvmStatic
        fun put(key: String, obj: Any?) {
            if (obj == null) return
            val editor = prefs()?.edit() ?: return
            when (obj) {
                is String -> editor.putString(key, obj)
                is Boolean -> editor.putBoolean(key, obj)
                is Float -> editor.putFloat(key, obj)
                is Int -> editor.putInt(key, obj)
                is Long -> editor.putLong(key, obj)
                else -> editor.putString(key, obj.toString())
            }
            editor.apply()
        }

        @JvmStatic
        fun remove(key: String) {
            prefs()?.edit()?.remove(key)?.apply()
        }
    }
}

class Path {
    companion object {
        private fun check(file: File): File {
            try {
                if (!file.exists()) {
                    if (file.name.contains(".")) file.parentFile?.mkdirs()
                    else file.mkdirs()
                }
            } catch (e: Throwable) { }
            return file
        }

        @JvmStatic
        fun root(): File = check(File(catContext()?.filesDir ?: File("/data/local/tmp"), "catvod"))

        @JvmStatic
        fun rootPath(): String = root().absolutePath

        @JvmStatic
        fun tv(): File = check(File(root(), "tv"))

        @JvmStatic
        fun tv(name: String): File = check(File(tv(), name))

        @JvmStatic
        fun cache(): File = check(catContext()?.cacheDir ?: File(root(), "cache"))

        @JvmStatic
        fun cache(name: String): File = check(File(cache(), name))

        @JvmStatic
        fun download(): File =
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                ?: check(File(root(), "download"))

        @JvmStatic
        fun jar(url: String): File =
            check(File(cache(), "jar_" + Util.MD5(url) + ".jar"))

        @JvmStatic
        fun asset(fileName: String): String = Asset.read(fileName)

        @JvmStatic
        fun exists(path: String): Boolean = File(path).exists()

        @JvmStatic
        fun create(file: File): File {
            try {
                file.parentFile?.mkdirs()
                if (!file.exists()) file.createNewFile()
            } catch (e: Throwable) { }
            return file
        }

        @JvmStatic
        fun read(file: File): String = try {
            if (file.exists()) read(FileInputStream(file)) else ""
        } catch (e: Throwable) { "" }

        @JvmStatic
        fun read(path: String): String = read(File(path.removePrefix("file://")))

        @JvmStatic
        fun read(input: InputStream): String = try {
            input.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (e: Throwable) { "" }

        @JvmStatic
        fun write(file: File, data: String): File = write(file, data.toByteArray())

        @JvmStatic
        fun write(file: File, data: ByteArray): File {
            try {
                create(file)
                FileOutputStream(file).use { it.write(data) }
            } catch (e: Throwable) { SpiderDebug.log(e) }
            return file
        }

        @JvmStatic
        fun copy(input: File, out: File) {
            try {
                create(out)
                FileInputStream(input).use { copy(it, out) }
            } catch (e: Throwable) { SpiderDebug.log(e) }
        }

        @JvmStatic
        fun copy(input: InputStream, out: File) {
            try {
                create(out)
                FileOutputStream(out).use { copy(input, it) }
            } catch (e: Throwable) { SpiderDebug.log(e) }
        }

        @JvmStatic
        fun copy(input: InputStream, output: OutputStream) {
            input.copyTo(output)
            output.flush()
        }

        @JvmStatic
        fun move(input: File, out: File) {
            try {
                create(out)
                if (!input.renameTo(out)) {
                    copy(input, out)
                    input.delete()
                }
            } catch (e: Throwable) { SpiderDebug.log(e) }
        }

        @JvmStatic
        fun delete(file: File) {
            try {
                if (file.isDirectory) file.listFiles()?.forEach { delete(it) }
                file.delete()
            } catch (e: Throwable) { }
        }

        @JvmStatic
        fun list(file: File): List<File> =
            file.listFiles()?.toList() ?: emptyList()
    }
}

class Asset {
    companion object {
        @JvmStatic
        fun read(fileName: String): String = try {
            catContext()?.assets?.open(fileName)?.use {
                it.readBytes().toString(Charsets.UTF_8)
            } ?: ""
        } catch (e: Throwable) { "" }
    }
}

class Json {
    companion object {
        @JvmStatic
        fun toJson(obj: Any?): String = try {
            Gson().toJson(obj)
        } catch (e: Throwable) { "" }

        @JvmStatic
        fun <T> parse(text: String, cls: Class<T>): T? = try {
            Gson().fromJson(text, cls)
        } catch (e: Throwable) { null }

        @JvmStatic
        fun isJson(text: String?): Boolean {
            if (text.isNullOrBlank()) return false
            val t = text.trim()
            return (t.startsWith("{") && t.endsWith("}")) ||
                (t.startsWith("[") && t.endsWith("]"))
        }
    }
}

class Trans {
    companion object {
        @JvmStatic
        fun get(text: String?): String? = text

        @JvmStatic
        fun set(type: Int) {}
    }
}

class Util {
    companion object {
        @JvmField
        val RULE: Pattern = Pattern.compile(
            "http((?!http).){12,}?\\.(m3u8|mp4|flv|avi|mkv|rm|wmv|mpg|m4a|mp3)\\?.*|http((?!http).){12,}\\.(m3u8|mp4|flv|avi|mkv|rm|wmv|mpg|m4a|mp3)|http((?!http).)*?video/tos*")

        @JvmField
        val THUNDER: Pattern = Pattern.compile("(magnet|thunder|ed2k):.*")

        @JvmStatic
        fun MD5(src: String): String = MD5(src, "UTF-8")

        @JvmStatic
        fun MD5(src: String, charset: String): String = try {
            val md = MessageDigest.getInstance("MD5")
            val digest = md.digest(src.toByteArray(charset(charset)))
            BigInteger(1, digest).toString(16).padStart(32, '0')
        } catch (e: Throwable) { "" }

        @JvmStatic
        fun MD5(file: File): String = try {
            val md = MessageDigest.getInstance("MD5")
            FileInputStream(file).use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Throwable) { "" }

        @JvmStatic
        fun hex2byte(hex: String): ByteArray {
            val clean = hex.trim().removePrefix("0x")
            val out = ByteArray(clean.length / 2)
            for (i in out.indices)
                out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            return out
        }

        @JvmStatic
        fun byte2hex(bytes: ByteArray): String =
            bytes.joinToString("") { "%02x".format(it) }

        @JvmStatic
        fun base64Decode(text: String): String = try {
            String(Base64.decode(text, Base64.DEFAULT), Charsets.UTF_8)
        } catch (e: Throwable) { "" }

        @JvmStatic
        fun base64Encode(text: String): String =
            Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        @JvmStatic
        fun copy(text: String) {
            try {
                val ctx = catContext() ?: return
                val manager = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                    as? ClipboardManager ?: return
                manager.setPrimaryClip(ClipData.newPlainText("zaier", text))
                Notify.show("已复制")
            } catch (e: Throwable) { }
        }

        @JvmStatic
        fun getDigit(text: String): String = text.filter { it.isDigit() }

        @JvmStatic
        fun getExt(name: String): String {
            val clean = name.substringBefore("?").substringBefore("#")
            val idx = clean.lastIndexOf('.')
            return if (idx >= 0) clean.substring(idx + 1).lowercase(Locale.ROOT) else ""
        }

        @JvmStatic
        fun removeExt(name: String): String {
            val idx = name.lastIndexOf('.')
            return if (idx > 0) name.substring(0, idx) else name
        }

        @JvmStatic
        fun getSize(size: Double): String {
            if (size <= 0) return "0 B"
            val units = arrayOf("B", "KB", "MB", "GB", "TB")
            val groups = (Math.log10(size) / Math.log10(1024.0)).toInt()
                .coerceIn(0, units.size - 1)
            return DecimalFormat("#,##0.#").format(size / Math.pow(1024.0, groups.toDouble())) +
                " " + units[groups]
        }

        @JvmStatic
        fun substring(text: String, num: Int): String =
            if (text.length <= num) text else text.substring(0, num)

        @JvmStatic
        fun getVar(data: String, param: String): String {
            val m = Pattern.compile("var\\s+$param\\s*=\\s*['\"]([^'\"]*)['\"]")
                .matcher(data)
            return if (m.find()) m.group(1) ?: "" else ""
        }

        @JvmStatic
        fun fixUrl(base: String, src: String): String = Misc.fixUrl(base, src)

        @JvmStatic
        fun isVideoFormat(url: String): Boolean = Misc.isVideoFormat(url)

        @JvmStatic
        fun dp2px(dp: Int): Int = Utils.dp2px(dp)

        @JvmStatic
        fun toUtf8(bytes: ByteArray): ByteArray = removeBOM(bytes)

        @JvmStatic
        fun removeBOM(bytes: ByteArray): ByteArray =
            if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte())
                bytes.copyOfRange(3, bytes.size) else bytes
    }
}

class Utils {
    companion object {
        @JvmStatic
        fun dp2px(dp: Int): Int {
            val density = catContext()?.resources?.displayMetrics?.density ?: 2f
            return (dp * density + 0.5f).toInt()
        }

        @JvmStatic
        fun md5(src: String): String = Util.MD5(src)

        @JvmStatic
        fun getExt(name: String): String = Util.getExt(name)
    }
}

class Misc {
    companion object {
        const val CHROME =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        private val VIP_HOSTS = listOf(
            "iqiyi.com", "v.qq.com", "youku.com", "le.com", "tudou.com",
            "mgtv.com", "sohu.com", "acfun.cn", "bilibili.com", "baofeng.com",
            "pptv.com", "fun.tv", "wasu.cn", "56.com")

        @JvmStatic
        fun isVip(url: String): Boolean {
            val host = try { Uri.parse(url).host ?: url } catch (e: Throwable) { url }
            return VIP_HOSTS.any { host.contains(it) }
        }

        @JvmStatic
        fun isVideoFormat(url: String): Boolean {
            val clean = url.lowercase(Locale.ROOT).substringBefore("?").substringBefore("#")
            return listOf(".m3u8", ".mp4", ".flv", ".avi", ".mkv", ".rm", ".wmv",
                ".mpg", ".mpeg", ".mov", ".ts", ".m4a", ".mp3").any { clean.endsWith(it) } ||
                Util.RULE.matcher(url).find()
        }

        @JvmStatic
        fun fixUrl(base: String, src: String?): String {
            if (src.isNullOrEmpty()) return ""
            return try {
                when {
                    src.startsWith("http") || src.startsWith("data:") -> src
                    src.startsWith("//") -> (Uri.parse(base).scheme ?: "https") + ":" + src
                    else -> java.net.URL(java.net.URL(base), src).toString()
                }
            } catch (e: Throwable) {
                SpiderDebug.log(e)
                src
            }
        }

        @JvmStatic
        fun jsonParse(input: String, json: String): JSONObject? {
            return try {
                val obj = JSONObject(json)
                val url = obj.optString("url")
                if (url.isEmpty()) return null
                if (url == input && (isVip(url) || !isVideoFormat(url))) return null
                val result = JSONObject()
                result.put("parse", 0)
                result.put("url", url)
                val header = obj.optJSONObject("header") ?: obj.optJSONObject("headers")
                if (header != null) result.put("header", header.toString())
                result
            } catch (e: Throwable) {
                SpiderDebug.log(e)
                null
            }
        }

        @JvmStatic
        fun fixJsonVodHeader(headers: JSONObject?, input: String, url: String): JSONObject {
            val result = JSONObject()
            result.put("parse", 0)
            result.put("url", url)
            if (headers != null && headers.length() > 0)
                result.put("header", headers.toString())
            return result
        }
    }
}

class Notify {
    companion object {
        @JvmStatic
        fun show(text: String) {
            try {
                val ctx = catContext() ?: return
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Throwable) { }
        }
    }
}

class FileUtil {
    companion object {
        @JvmStatic
        fun unzip(zipFile: File, outDir: File) {
            try {
                outDir.mkdirs()
                ZipInputStream(FileInputStream(zipFile)).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val out = File(outDir, entry.name)
                        if (entry.isDirectory) out.mkdirs()
                        else {
                            out.parentFile?.mkdirs()
                            FileOutputStream(out).use { zip.copyTo(it) }
                        }
                        zip.closeEntry()
                    }
                }
            } catch (e: Throwable) { SpiderDebug.log(e) }
        }

        @JvmStatic
        fun openFile(file: File) {
            try {
                val ctx = catContext() ?: return
                val intent = Intent(Intent.ACTION_VIEW)
                intent.setDataAndType(Uri.fromFile(file), "application/vnd.android.package-archive")
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(intent)
            } catch (e: Throwable) { SpiderDebug.log(e) }
        }

        @JvmStatic
        fun copy(input: File, out: File) = Path.copy(input, out)

        @JvmStatic
        fun delete(file: File) = Path.delete(file)
    }
}

class QRCode {
    companion object {
        /** 真二维码(ZXing):网盘扫码登录线路靠它出码,以前空白图根本扫不了。 */
        @JvmStatic
        fun createBitmap(text: String, size: Int): Bitmap =
            createBitmap(text, size, size)

        @JvmStatic
        fun createBitmap(text: String, width: Int, height: Int): Bitmap {
            val w = width.coerceAtLeast(1); val h = height.coerceAtLeast(1)
            return try {
                val hints = mapOf(
                    com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8",
                    com.google.zxing.EncodeHintType.MARGIN to 1)
                val matrix = com.google.zxing.qrcode.QRCodeWriter()
                    .encode(text, com.google.zxing.BarcodeFormat.QR_CODE, w, h, hints)
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                for (x in 0 until w) for (y in 0 until h)
                    bmp.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK
                                       else android.graphics.Color.WHITE)
                bmp
            } catch (e: Throwable) {
                SpiderDebug.log(e)
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            }
        }
    }
}

class Image {
    companion object {
        @JvmStatic
        fun getPic(url: String?): String = url ?: ""
    }
}

class ProxyVideo {
    companion object {
        @JvmStatic
        fun proxy(url: String, headers: Map<String, String>?): String = url
    }
}

class Shell {
    companion object {
        @JvmStatic
        fun exec(command: String): String = try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            process.inputStream.readBytes().toString(Charsets.UTF_8)
        } catch (e: Throwable) { "" }
    }
}

class UrlUtil {
    companion object {
        @JvmStatic
        fun encode(text: String): String = URLEncoder.encode(text, "UTF-8")

        @JvmStatic
        fun decode(text: String): String = java.net.URLDecoder.decode(text, "UTF-8")
    }
}
