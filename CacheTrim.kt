package com.zaier.shell

import android.content.Context
import java.io.File
import kotlin.concurrent.thread

/**
 * 缓存上限自动清理:总缓存封顶 248MB,超了清最旧的。
 * 播放磁盘缓存单独封顶 64MB(旧版 300MB,看一个视频就涨二三百),
 * 海报磁盘缓存封顶 96MB(原 48MB,海报墙滑几屏就把旧图挤掉、回滑重下;
 * 总封顶同步 200MB→248MB,多出的 48MB 正好给海报)。
 * 只清缓存,不动收藏/历史/接口/下载文件。
 */
object CacheTrim {
    const val TOTAL_CAP = 248L * 1024 * 1024
    const val EXO_CAP = 64L * 1024 * 1024
    const val POSTER_CAP = 96L * 1024 * 1024

    fun dirSize(f: File?): Long {
        if (f == null || !f.exists()) return 0
        if (f.isFile) return f.length()
        return f.listFiles()?.sumOf { dirSize(it) } ?: 0
    }

    /** 把目录里最旧的文件删到 cap 以内(按最后修改时间)。 */
    fun trimDir(dir: File?, cap: Long) {
        if (dir == null || !dir.isDirectory) return
        try {
            val files = dir.walkTopDown().filter { it.isFile }.toList()
            var total = files.sumOf { it.length() }
            if (total <= cap) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (total <= cap) break
                val len = f.length()
                if (f.delete()) total -= len
            }
        } catch (e: Exception) { }
    }

    /** App 启动时后台跑:先压各分项,再看总量。 */
    fun trimAsync(ctx: Context) {
        val app = ctx.applicationContext
        thread {
            try {
                // 旧版播放缓存可达300MB:超封顶整目录清掉(启动时播放器还没建,安全)
                val exoDir = File(app.cacheDir, "exo_cache")
                if (dirSize(exoDir) > EXO_CAP) exoDir.deleteRecursively()
                trimDir(File(app.cacheDir, "posters"), POSTER_CAP)
                // 更新包下完装完就没用了,留最新一个
                trimDir(File(app.cacheDir, "update"), 0)
                val total = dirSize(app.cacheDir) + dirSize(app.externalCacheDir) +
                    dirSize(File(app.filesDir, "spiders")) +
                    dirSize(File(app.filesDir, "jars")) +
                    dirSize(File(app.codeCacheDir, "jar_opt"))
                if (total > TOTAL_CAP) {
                    // 先清可再生大头:播放缓存、海报、WebView 缓存
                    exoDir.deleteRecursively()
                    trimDir(File(app.cacheDir, "posters"), POSTER_CAP / 2)
                    listOf("WebView", "webview").forEach {
                        File(app.cacheDir, it).deleteRecursively() }
                    trimDir(app.externalCacheDir, 0)
                }
            } catch (e: Exception) { }
        }
    }
}
