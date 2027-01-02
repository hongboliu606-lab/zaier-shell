package com.zaier.shell

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃日志:装全局 UncaughtExceptionHandler,崩的时候把时间/版本/线程/堆栈
 * 写进本地文件(filesDir/crash_logs/,保留最近 5 次),设置→备份恢复里可导出。
 *
 * 安装入口:Ui.loadTheme() 里调 install()(主页/详情/直播/设置/站点/壁纸
 * 各页 onCreate 都先调 loadTheme,主页一开就装上,不用改 MainActivity);
 * SettingsActivity.onCreate 也显式调一次(幂等,重复调不重复装)。
 * 局限:进程被系统回收后若直接重建到不调 loadTheme 的页面(如全屏播放页),
 * 那一次进程里 handler 可能还没装;正常从主页进则一定装了。
 * 写完日志照样交给原来的 handler(系统照常弹崩溃/杀进程,不吞崩溃)。
 */
object CrashLog {
    const val MAX_KEEP = 5

    @Volatile private var installed = false
    @Volatile private var appCtx: Context? = null

    /** 幂等安装:装过就只更新 Context,不再套一层 handler。 */
    @Synchronized
    fun install(ctx: Context) {
        appCtx = ctx.applicationContext
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val app = appCtx
                if (app != null) {
                    val now = System.currentTimeMillis()
                    writeCrash(dir(app), formatCrash(
                        timeText(now), versionName(app), thread.name, error), now)
                }
            } catch (e: Exception) { /* 写日志失败不能挡住系统处理崩溃 */ }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                // 没有原 handler 时自己收尾,别让崩了的进程半死不活挂着
                android.os.Process.killProcess(android.os.Process.myPid())
                System.exit(10)
            }
        }
    }

    fun dir(ctx: Context): File = File(ctx.filesDir, "crash_logs")

    private fun versionName(ctx: Context): String = try {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (e: Exception) { "?" }

    fun timeText(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))

    /** 纯格式化(可单测):时间/版本/线程 + 完整堆栈(含 cause 链)。 */
    fun formatCrash(timeText: String, version: String,
                    threadName: String, error: Throwable): String {
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        return "崽播崩溃日志\n" +
            "时间: $timeText\n" +
            "版本: $version\n" +
            "线程: $threadName\n" +
            "异常: ${error.javaClass.name}: ${error.message ?: ""}\n" +
            "---- 堆栈 ----\n" + sw.toString()
    }

    /** 写一条崩溃日志并只留最近 MAX_KEEP 个文件,返回写好的文件。 */
    fun writeCrash(dir: File, text: String, nowMillis: Long): File {
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
            .format(Date(nowMillis))
        var f = File(dir, "crash_$stamp.txt")
        var n = 1
        while (f.exists()) f = File(dir, "crash_${stamp}_$n.txt").also { n++ }
        f.writeText(text)
        prune(dir, MAX_KEEP)
        return f
    }

    /** 只保留最近 keep 个(按修改时间,同时间按文件名),其余删掉。 */
    fun prune(dir: File, keep: Int) {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("crash_") }
            ?: return
        if (files.size <= keep) return
        files.sortedWith(compareByDescending<File> { it.lastModified() }
                .thenByDescending { it.name })
            .drop(keep.coerceAtLeast(0))
            .forEach { try { it.delete() } catch (e: Exception) { } }
    }

    /** 已有日志文件,最新在前。 */
    fun list(ctx: Context): List<File> =
        (dir(ctx).listFiles { f -> f.isFile && f.name.startsWith("crash_") }
            ?: emptyArray())
            .sortedWith(compareByDescending<File> { it.lastModified() }
                .thenByDescending { it.name })

    fun count(ctx: Context): Int = list(ctx).size

    /** 导出用:最近几次拼成一个文本(最新在前),没有返回空串。 */
    fun exportText(ctx: Context): String =
        list(ctx).mapNotNull { f ->
            try { f.readText() } catch (e: Exception) { null }
        }.joinToString("\n\n======== 上一次崩溃 ========\n\n")
}
