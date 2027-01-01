package com.zaier.shell

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/** 在线更新:查 GitHub Release(latest),下载 APK 并拉起安装。
 *  直连友好:国内镜像优先、直连兜底,多地址轮试(关代理也能更新)。 */
object Updater {
    private const val API =
        "https://api.github.com/repos/hongboliu606-lab/zaier-shell/releases/tags/latest"

    // 实测可用镜像(2026-12-29):gh-proxy.com/gh-proxy.org 的 API+APK 都通,
    // ghproxy.net/ghproxy.com 的 APK 通。镜像挂了自动轮下一个,最后直连。
    private val API_MIRRORS = listOf(
        "https://gh-proxy.com/", "https://gh-proxy.org/", "")
    private val APK_MIRRORS = listOf(
        "https://gh-proxy.com/", "https://gh-proxy.org/",
        "https://ghproxy.net/", "https://ghproxy.com/", "")

    fun versionCode(act: Activity): Int = try {
        val pi = act.packageManager.getPackageInfo(act.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt()
        else @Suppress("DEPRECATION") pi.versionCode
    } catch (e: Exception) { 1 }

    fun versionName(act: Activity): String = try {
        act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: "1.0"
    } catch (e: Exception) { "1.0" }

    private fun fetchText(url: String): String {
        val conn = ShellProxy.openConnection(url)
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "zaier-shell")
        conn.connectTimeout = 8000; conn.readTimeout = 10000
        try {
            if (conn.responseCode !in 200..299)
                throw Exception("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().readText()
        } finally { conn.disconnect() }
    }

    /** silent=true 时无新版/失败不打扰(启动自动检查)。 */
    fun check(act: Activity, silent: Boolean) {
        if (!silent) Toast.makeText(act, "正在检查更新…", Toast.LENGTH_SHORT).show()
        thread {
            var lastErr: Exception? = null
            var rel: JSONObject? = null
            for (prefix in API_MIRRORS) {
                try {
                    val obj = JSONObject(fetchText(prefix + API))
                    if (obj.has("assets") || obj.has("name")) { rel = obj; break }
                    lastErr = Exception("镜像返回异常")
                } catch (e: Exception) { lastErr = e }
            }
            if (rel == null) {
                if (!silent) act.runOnUiThread {
                    Toast.makeText(act, "检查更新失败:${lastErr?.message}",
                        Toast.LENGTH_LONG).show()
                }
                return@thread
            }
            val name = rel.optString("name") // 崽儿壳子 build 123
            val build = Regex("build\\s*(\\d+)").find(name)
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            var apkUrl = ""; var size = 0L; var digest = "" 
            val assets = rel.optJSONArray("assets")
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                if (a.optString("name").endsWith(".apk")) {
                    apkUrl = a.optString("browser_download_url")
                    size = a.optLong("size")
                    digest = a.optString("digest") // sha256:... GitHub 给的资产哈希
                }
            }
            if (apkUrl.isEmpty()) apkUrl =
                "https://github.com/hongboliu606-lab/zaier-shell" +
                "/releases/download/latest/zaier-shell.apk"
            val cur = versionCode(act)
            act.runOnUiThread {
                if (act.isFinishing) return@runOnUiThread
                if (build > cur) {
                    AlertDialog.Builder(act)
                        .setTitle("有新版本")
                        .setMessage("当前 build $cur,最新 build $build" +
                            (if (size > 0) "(${"%.1f".format(size / 1048576.0)}MB)" else "") +
                            "\n现在下载更新吗?")
                        .setPositiveButton("下载更新") { _, _ -> download(act, apkUrl, size, digest) }
                        .setNegativeButton("以后再说", null)
                        .show()
                } else if (!silent) {
                    Toast.makeText(act, "已是最新版(build $cur)",
                        Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun download(act: Activity, url: String, expectSize: Long = 0, expectDigest: String = "") {
        @Suppress("DEPRECATION")
        val dlg = ProgressDialog(act).apply {
            setTitle("下载更新"); setMessage("准备中…")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 100; setCancelable(false); show()
        }
        thread {
            val dir = File(act.cacheDir, "update").apply { mkdirs() }
            val out = File(dir, "zaier-shell.apk")
            var lastErr: Exception? = null
            var ok = false
            for ((idx, prefix) in APK_MIRRORS.withIndex()) {
                try {
                    act.runOnUiThread {
                        dlg.progress = 0
                        dlg.setMessage(if (idx == 0) "连接中…"
                            else "换地址重试(${idx + 1}/${APK_MIRRORS.size})…")
                    }
                    val conn = ShellProxy.openConnection(prefix + url)
                    conn.instanceFollowRedirects = true
                    conn.setRequestProperty("User-Agent", "zaier-shell")
                    conn.connectTimeout = 10000; conn.readTimeout = 60000
                    if (conn.responseCode !in 200..299)
                        throw Exception("HTTP ${conn.responseCode}")
                    val total = conn.contentLengthLong
                    var done = 0L
                    conn.inputStream.use { input ->
                        out.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            var n: Int; var first = true
                            while (input.read(buf).also { n = it } > 0) {
                                if (first) { // APK 必须是 zip(PK 头),镜像报错页直接换下一个
                                    first = false
                                    if (n < 2 || buf[0] != 'P'.code.toByte() ||
                                        buf[1] != 'K'.code.toByte())
                                        throw Exception("下载内容不是 APK")
                                }
                                output.write(buf, 0, n); done += n
                                if (total > 0) {
                                    val pct = (done * 100 / total).toInt()
                                    act.runOnUiThread {
                                        dlg.progress = pct
                                        dlg.setMessage(
                                            "${done / 1048576}MB / ${total / 1048576}MB")
                                    }
                                }
                            }
                        }
                    }
                    if (done < 1024 * 1024) throw Exception("下载不完整")
                    if (expectSize > 0 && done != expectSize)
                        throw Exception("大小对不上($done/$expectSize)")
                    verifyApk(act, out, expectDigest) // 哈希+签名都对才装
                    ok = true; break
                } catch (e: Exception) { lastErr = e }
            }
            act.runOnUiThread {
                dlg.dismiss()
                if (ok) install(act, out)
                else Toast.makeText(act, "下载失败:${lastErr?.message}",
                    Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 更新包验真:GitHub 哈希对得上,且签名证书和当前装的一模一样,
     *  镜像被换包/中间人换包都装不上。 */
    private fun verifyApk(act: Activity, apk: File, expectDigest: String) {
        val want = expectDigest.removePrefix("sha256:").trim().lowercase()
        if (want.length == 64) {
            val md = MessageDigest.getInstance("SHA-256")
            apk.inputStream().use { input ->
                val buf = ByteArray(64 * 1024); var n: Int
                while (input.read(buf).also { n = it } > 0) md.update(buf, 0, n)
            }
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (got != want) throw Exception("更新包哈希对不上,已拦下")
        }
        val pm = act.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28)
            android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
        else @Suppress("DEPRECATION")
            android.content.pm.PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: throw Exception("更新包读不出来,已拦下")
        if (archive.packageName != act.packageName)
            throw Exception("更新包包名不对,已拦下")
        fun certs(pi: android.content.pm.PackageInfo): Set<String> =
            if (Build.VERSION.SDK_INT >= 28)
                pi.signingInfo?.apkContentsSigners
                    ?.map { it.toCharsString() }?.toSet() ?: emptySet()
            else @Suppress("DEPRECATION")
                pi.signatures?.map { it.toCharsString() }?.toSet() ?: emptySet()
        val cur = certs(pm.getPackageInfo(act.packageName, flags))
        val neu = certs(archive)
        if (cur.isEmpty() || neu.isEmpty() || cur != neu)
            throw Exception("更新包签名对不上,已拦下")
    }

    private fun install(act: Activity, apk: File) {
        if (Build.VERSION.SDK_INT >= 26 &&
            !act.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(act, "请允许崽播安装应用,然后再点检查更新",
                Toast.LENGTH_LONG).show()
            try {
                act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${act.packageName}")))
            } catch (e: Exception) { }
            return
        }
        val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try { act.startActivity(intent) }
        catch (e: Exception) {
            Toast.makeText(act, "拉起安装失败:${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
