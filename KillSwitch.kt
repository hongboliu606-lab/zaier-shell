package com.zaier.shell

import android.app.Activity
import android.app.AlertDialog
import org.json.JSONObject
import kotlin.concurrent.thread

/** 远程停用开关:启动时直连检查仓库根目录 switch.json。
 *  {"enabled":true} 正常可用(默认);{"enabled":false,"message":"..."} 弹窗提示并退出。
 *  查不到/解析失败一律放行,不因网络问题误杀(离线、关代理也能用)。
 *  地址顺序:gh-proxy 镜像 raw(国内直连且内容新鲜) -> jsDelivr(国内直连,可能有缓存)
 *  -> raw 直连兜底。第一个成功解析的结果为准。 */
object KillSwitch {
    private val URLS = listOf(
        "https://gh-proxy.com/https://raw.githubusercontent.com/" +
            "hongboliu606-lab/zaier-shell/main/switch.json",
        "https://cdn.jsdelivr.net/gh/hongboliu606-lab/zaier-shell@main/switch.json",
        "https://raw.githubusercontent.com/hongboliu606-lab/zaier-shell/main/switch.json"
    )

    fun check(act: Activity) {
        thread {
            for (url in URLS) {
                try {
                    val conn = ShellProxy.openConnection(url)
                    conn.instanceFollowRedirects = true
                    conn.setRequestProperty("User-Agent", "zaier-shell")
                    conn.connectTimeout = 5000; conn.readTimeout = 5000
                    val text = try {
                        if (conn.responseCode !in 200..299) continue
                        conn.inputStream.bufferedReader().readText()
                    } finally { conn.disconnect() }
                    val obj = JSONObject(text.trim())
                    if (!obj.has("enabled")) continue
                    if (obj.optBoolean("enabled", true)) return@thread // 可用
                    val msg = obj.optString("message")
                        .ifBlank { "崽播已暂停使用。" }
                    act.runOnUiThread {
                        if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                        AlertDialog.Builder(act)
                            .setTitle("崽播已停用")
                            .setMessage(msg)
                            .setCancelable(false)
                            .setPositiveButton("退出") { _, _ ->
                                act.finishAffinity()
                            }
                            .show()
                    }
                    return@thread
                } catch (e: Exception) { /* 换下一个地址,全失败放行 */ }
            }
        }
    }
}
