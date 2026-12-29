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
import kotlin.concurrent.thread

/** 在线更新:查 GitHub Release(latest),下载 APK 并拉起安装。 */
object Updater {
    private const val API =
        "https://api.github.com/repos/hongboliu606-lab/zaier-shell/releases/tags/latest"

    fun versionCode(act: Activity): Int = try {
        val pi = act.packageManager.getPackageInfo(act.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt()
        else @Suppress("DEPRECATION") pi.versionCode
    } catch (e: Exception) { 1 }

    fun versionName(act: Activity): String = try {
        act.packageManager.getPackageInfo(act.packageName, 0).versionName ?: "1.0"
    } catch (e: Exception) { "1.0" }

    /** silent=true 时无新版/失败不打扰(启动自动检查)。 */
    fun check(act: Activity, silent: Boolean) {
        if (!silent) Toast.makeText(act, "正在检查更新…", Toast.LENGTH_SHORT).show()
        thread {
            try {
                val conn = URL(API).openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("User-Agent", "zaier-shell")
                conn.connectTimeout = 15000; conn.readTimeout = 15000
                val text = conn.inputStream.bufferedReader().readText()
                val rel = JSONObject(text)
                val name = rel.optString("name") // 崽儿壳子 build 123
                val build = Regex("build\\s*(\\d+)").find(name)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: 0
                var apkUrl = ""; var size = 0L
                val assets = rel.optJSONArray("assets")
                if (assets != null) for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    if (a.optString("name").endsWith(".apk")) {
                        apkUrl = a.optString("browser_download_url")
                        size = a.optLong("size")
                    }
                }
                val cur = versionCode(act)
                act.runOnUiThread {
                    if (act.isFinishing) return@runOnUiThread
                    if (build > cur && apkUrl.isNotEmpty()) {
                        AlertDialog.Builder(act)
                            .setTitle("有新版本")
                            .setMessage("当前 build $cur,最新 build $build" +
                                (if (size > 0) "(${"%.1f".format(size / 1048576.0)}MB)" else "") +
                                "\n现在下载更新吗?")
                            .setPositiveButton("下载更新") { _, _ -> download(act, apkUrl) }
                            .setNegativeButton("以后再说", null)
                            .show()
                    } else if (!silent) {
                        Toast.makeText(act, "已是最新版(build $cur)",
                            Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                if (!silent) act.runOnUiThread {
                    Toast.makeText(act, "检查更新失败:${e.message}",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun download(act: Activity, url: String) {
        @Suppress("DEPRECATION")
        val dlg = ProgressDialog(act).apply {
            setTitle("下载更新"); setMessage("准备中…")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 100; setCancelable(false); show()
        }
        thread {
            try {
                val dir = File(act.cacheDir, "update").apply { mkdirs() }
                val out = File(dir, "zaier-shell.apk")
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "zaier-shell")
                conn.connectTimeout = 20000; conn.readTimeout = 60000
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L; var n: Int
                        while (input.read(buf).also { n = it } > 0) {
                            output.write(buf, 0, n); done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                act.runOnUiThread {
                                    dlg.progress = pct
                                    dlg.setMessage("${done / 1048576}MB / ${total / 1048576}MB")
                                }
                            }
                        }
                    }
                }
                act.runOnUiThread { dlg.dismiss(); install(act, out) }
            } catch (e: Exception) {
                act.runOnUiThread {
                    dlg.dismiss()
                    Toast.makeText(act, "下载失败:${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun install(act: Activity, apk: File) {
        if (Build.VERSION.SDK_INT >= 26 &&
            !act.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(act, "请允许崽儿壳子安装应用,然后再点检查更新",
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
