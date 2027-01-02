package com.zaier.shell

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * 播放菜单的真功能实现:下载到本地 + DLNA 投屏。
 * 下载自写(不走 DownloadManager):才能带源的 header、走壳子代理设置、
 * 以及 m3u8 分片合并。mp4 等直链流式写文件;m3u8 解析后逐片下载拼成
 * .ts(带 EXT-X-MAP 的 fMP4 拼 .mp4),AES-128 分片自动解密。
 * 落点:系统「下载/崽儿壳子」目录(MediaStore,安卓10+免权限);
 * 更低版本落 App 外部目录 Download/崽儿壳子。进度走通知栏。
 * 下载中由 DownloadService 前台服务保活+常驻通知(计数变化时 sync),
 * 退后台/息屏不轻易被系统杀;手动划掉 App 仍可能中断。
 * 限制:直播流(无 ENDLIST)不下。
 */
object Downloader {
    private val main = Handler(Looper.getMainLooper())
    private val active = ConcurrentHashMap.newKeySet<String>()
    // 本地下载单队列:批量加入也逐个下,不一窝蜂抢带宽/写盘
    private val queue = Executors.newSingleThreadExecutor { r ->
        Thread(r, "zaier-download-queue").apply { isDaemon = true }
    }

    /** 下载任务登记:设置页「下载」栏实时读这里(正在下载进度%/完成/失败)。 */
    class Task(val title: String, val url: String) {
        @Volatile var pct: Int = -1
        @Volatile var note: String = "准备中…"
        @Volatile var state: String = "queued" // queued/downloading/done/failed
        @Volatile var at: Long = System.currentTimeMillis()
    }
    private val taskMap = ConcurrentHashMap<String, Task>()
    fun tasks(): List<Task> = taskMap.values.sortedByDescending { it.at }
    fun downloadingCount(): Int =
        taskMap.values.count { it.state == "downloading" || it.state == "queued" }

    // 下载方式:"1dm"=外部 1DM,"local"=壳子内置;记住上次选择,弹窗/设置里可改
    fun mode(ctx: Context): String =
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getString("download_mode", "local") ?: "local"

    fun setMode(ctx: Context, m: String) {
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE).edit()
            .putString("download_mode", m).apply()
    }

    /** 下载文件名统一拼剧名+集数:集名是纯数字补「第N集」,
     *  多集剧集名没带集数信息时补序号,单集不硬凑。 */
    fun epTitle(vod: String, epName: String, index: Int, total: Int): String {
        val v = vod.trim()
        val ep = epName.trim()
        val epLabel = when {
            ep.isEmpty() -> if (total > 1) "第${index + 1}集" else ""
            ep.all { it.isDigit() } -> "第${ep}集"
            total > 1 && !ep.contains("集") && !ep.contains(v) ->
                "$ep 第${index + 1}集"
            else -> ep
        }
        return when {
            epLabel.isEmpty() -> v
            epLabel.contains(v) && v.isNotEmpty() -> epLabel
            v.isEmpty() -> epLabel
            else -> "$v $epLabel"
        }
    }

    fun hasExternal(act: Activity): Boolean =
        listOf("idm.internet.download.manager.plus",
            "idm.internet.download.manager",
            "idm.internet.download.manager.adm.lite").any {
            try { act.packageManager.getPackageInfo(it, 0); true }
            catch (e: Exception) { false }
        }

    /**
     * 交给外部下载器 1DM+/1DM(用户装的 base APK 实测:
     * 包名 idm.internet.download.manager.plus,Downloader 活动导出,
     * 收 VIEW http/https/magnet、SEND/SENDTO)。带上播放 header
     * (HTTP_HEADERS Bundle + headers 数组,防盗链尽力而为)。
     * 没装/本地代理地址/启动失败返回 false,走壳子内置下载兜底。
     */
    fun tryExternal(act: Activity, url: String, headerJson: String,
                    title: String, quiet: Boolean = false): Boolean {
        if (url.contains("127.0.0.1") || url.contains("://localhost")) return false
        if (!url.startsWith("http://") && !url.startsWith("https://") &&
            !url.startsWith("magnet:")) return false
        val pkg = externalPkg(act) ?: return false
        return try {
            val headers = parseHeaders(headerJson, url)
            val bundle = Bundle()
            headers.forEach { (k, v) -> bundle.putString(k, v) }
            val arr = ArrayList<String>()
            headers.forEach { (k, v) -> arr.add(k); arr.add(v) }
            // 文件名带剧名+集数:只给 title 时 1DM 用地址里的文件名,集数就没了;
            // 官方多文件接口的 filename 数组单集也带上,逼它用咱的名字
            val base = title.replace(Regex("[\\\\/:*?\"<>|]+"), "_").trim()
            val ext = extOf(url, "")
            val fileName = if (url.startsWith("magnet:") ||
                base.lowercase().endsWith(".$ext")) base else "$base.$ext"
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                setClassName(pkg, "idm.internet.download.manager.Downloader")
                putExtra("android.media.intent.extra.HTTP_HEADERS", bundle)
                putExtra("headers", arr.toTypedArray())
                putExtra(Intent.EXTRA_TITLE, title)
                putExtra("title", title)
                putExtra("filename", fileName)
                putExtra("file_name", fileName)
                putExtra("url_list", arrayListOf(url))
                putExtra("url_list.filename", arrayListOf(fileName))
                putExtra("video_list", arrayListOf(url))
                putExtra("video_list.filename", arrayListOf(fileName))
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            act.startActivity(intent)
            if (!quiet) toast(act, "已交给 1DM 下载:$title", true)
            true
        } catch (e: Exception) { false }
    }

    private fun externalPkg(act: Activity): String? =
        listOf("idm.internet.download.manager.plus",
            "idm.internet.download.manager",
            "idm.internet.download.manager.adm.lite").firstOrNull {
            try { act.packageManager.getPackageInfo(it, 0); true }
            catch (e: Exception) { false }
        }

    /**
     * 多集一次发给 1DM(官方多文件接口,versionCode 157+):
     * url_list / url_list.filename 两个 String 数组,data 放第一集地址(会被忽略)。
     * 以前逐个发 intent:第一集把 1DM 拉到前台后,本 App 退到后台,
     * 后面几集的 startActivity 被安卓后台启动限制吞掉,只剩第一集。
     * 返回成功发出的集数,启动失败返回 -1。
     */
    fun tryExternalBatch(act: Activity, items: List<BatchItem>): Int {
        val valid = items.filter {
            (it.url.startsWith("http://") || it.url.startsWith("https://") ||
                it.url.startsWith("magnet:")) &&
                !it.url.contains("127.0.0.1") && !it.url.contains("://localhost")
        }
        if (valid.isEmpty()) return 0
        if (valid.size == 1) {
            val it = valid[0]
            return if (tryExternal(act, it.url, it.headerJson, it.title,
                    quiet = true)) 1 else -1
        }
        val pkg = externalPkg(act) ?: return -1
        return try {
            // 各集 header 合并(同源基本一致,先到先得),防盗链尽力而为
            val headers = LinkedHashMap<String, String>()
            for (item in valid)
                for ((k, v) in parseHeaders(item.headerJson, item.url))
                    if (headers.keys.none { it.equals(k, true) }) headers[k] = v
            val bundle = Bundle()
            headers.forEach { (k, v) -> bundle.putString(k, v) }
            val arr = ArrayList<String>()
            headers.forEach { (k, v) -> arr.add(k); arr.add(v) }
            val urls = ArrayList(valid.map { it.url })
            val names = ArrayList(valid.map { item ->
                val base = item.title.replace(Regex("[\\\\/:*?\"<>|]+"), "_").trim()
                val ext = extOf(item.url, "")
                if (item.url.startsWith("magnet:") ||
                    base.lowercase().endsWith(".$ext")) base else "$base.$ext"
            })
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(valid[0].url)).apply {
                setClassName(pkg, "idm.internet.download.manager.Downloader")
                putExtra("url_list", urls)
                putExtra("url_list.filename", names)
                putExtra("video_list", urls)
                putExtra("video_list.filename", names)
                putExtra("android.media.intent.extra.HTTP_HEADERS", bundle)
                putExtra("headers", arr.toTypedArray())
                putExtra("extra_headers", bundle)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            act.startActivity(intent)
            valid.size
        } catch (e: Exception) { -1 }
    }

    private fun toast(ctx: Context, msg: String, long: Boolean = false) {
        main.post {
            Toast.makeText(ctx.applicationContext, msg,
                if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 下载入口(顶栏下载图标/⋮菜单/详情小屏共用):先弹选择,
     * 1DM 下载 / 本地下载(壳子内置),上次选择打勾记住,每次可改。
     */
    fun start(act: Activity, url: String, headerJson: String,
              title: String, format: String) {
        if (url.isEmpty()) { toast(act, "还没开始播放"); return }
        if (!url.startsWith("http://") && !url.startsWith("https://") &&
            !url.startsWith("magnet:")) {
            toast(act, "这个地址不能下载"); return
        }
        if (act.isFinishing || act.isDestroyed) return
        val last = mode(act)
        val isProxy = url.contains("127.0.0.1") || url.contains("://localhost")
        val idmLabel = "1DM 下载" + when {
            isProxy -> "(本地代理地址用不了)"
            !hasExternal(act) -> "(未安装)"
            last == "1dm" -> "(上次选择)"
            else -> ""
        }
        val localLabel = "本地下载(壳子内置)" + when {
            url.startsWith("magnet:") -> "(磁力用不了)"
            isProxy -> "(本地代理地址用不了)"
            last == "local" -> "(上次选择)"
            else -> ""
        }
        showChoice(act, "下载方式", title, idmLabel, localLabel, last) { which ->
            if (which == 0) {
                when {
                    isProxy -> {
                        toast(act, "本地代理地址 1DM 够不着,选本地下载试试", true)
                        start(act, url, headerJson, title, format)
                    }
                    !hasExternal(act) -> {
                        toast(act, "还没装 1DM,选本地下载吧", true)
                        start(act, url, headerJson, title, format)
                    }
                    tryExternal(act, url, headerJson, title) -> setMode(act, "1dm")
                    else -> {
                        toast(act, "1DM 没打开,选本地下载试试", true)
                        start(act, url, headerJson, title, format)
                    }
                }
            } else {
                if (url.startsWith("magnet:")) {
                    toast(act, "本地下载不支持磁力,选 1DM 下载", true)
                    start(act, url, headerJson, title, format)
                } else {
                    setMode(act, "local")
                    startLocal(act, url, headerJson, title, format)
                }
            }
        }
    }

    /** 批量下载的一集(详情页逐集解析好直链后交给这里)。 */
    data class BatchItem(val title: String, val url: String,
                         val headerJson: String, val format: String)

    /**
     * 批量下载入口:同样二选一(1DM/本地)不丢。本地逐个进单队列排队下,
     * 进度在设置→下载栏看;1DM 用官方多文件接口一次发过去(逐个发会被后台限制吞集)。
     */
    fun startBatch(act: Activity, items: List<BatchItem>) {
        if (items.isEmpty()) { toast(act, "没有可下载的集数"); return }
        if (act.isFinishing || act.isDestroyed) return
        val last = mode(act)
        val proxyN = items.count {
            it.url.contains("127.0.0.1") || it.url.contains("://localhost") }
        val magnetN = items.count { it.url.startsWith("magnet:") }
        val idmLabel = "1DM 下载(多集一次发)" + when {
            !hasExternal(act) -> "(未安装)"
            proxyN > 0 -> "(${proxyN}集本地代理地址用不了)"
            last == "1dm" -> "(上次选择)"
            else -> ""
        }
        val localLabel = "本地下载(壳子内置,排队逐个下)" + when {
            magnetN > 0 -> "(${magnetN}集磁力用不了)"
            proxyN > 0 -> "(${proxyN}集本地代理地址用不了)"
            last == "local" -> "(上次选择)"
            else -> ""
        }
        showChoice(act, "批量下载 ${items.size} 集", items.first().title,
            idmLabel, localLabel, last) { which ->
            dispatchBatch(act, items, if (which == 0) "1dm" else "local") {
                startBatch(act, items)
            }
        }
    }

    /** 先选下载方式(全屏/详情点下载:选完方式再弹集数勾选页)。 */
    fun chooseMode(act: Activity, title: String, cb: (String) -> Unit) {
        if (act.isFinishing || act.isDestroyed) return
        val last = mode(act)
        val idmLabel = "1DM 下载" + when {
            !hasExternal(act) -> "(未安装)"
            last == "1dm" -> "(上次选择)"
            else -> ""
        }
        val localLabel = "本地下载(壳子内置)" +
            if (last == "local") "(上次选择)" else ""
        showChoice(act, "下载方式", title, idmLabel, localLabel, last) { which ->
            if (which == 0 && !hasExternal(act)) {
                toast(act, "还没装 1DM,选本地下载吧", true)
                chooseMode(act, title, cb)
            } else {
                val m = if (which == 0) "1dm" else "local"
                setMode(act, m); cb(m)
            }
        }
    }

    /** 已选好方式的批量下载(集数勾选页确认后走这里,不再弹方式选择)。 */
    fun startBatchWithMode(act: Activity, items: List<BatchItem>, mode: String) {
        if (items.isEmpty()) { toast(act, "没有可下载的集数"); return }
        if (act.isFinishing || act.isDestroyed) return
        dispatchBatch(act, items, mode) {
            chooseMode(act, items.first().title) { startBatchWithMode(act, items, it) }
        }
    }

    private fun dispatchBatch(act: Activity, items: List<BatchItem>,
                              mode: String, retry: () -> Unit) {
            if (mode == "1dm") {
                if (!hasExternal(act)) {
                    toast(act, "还没装 1DM,选本地下载吧", true)
                    retry()
                } else {
                    setMode(act, "1dm")
                    // 多集一次发(官方 url_list 接口):逐个发会被后台启动限制吞掉后面的集
                    val sent = tryExternalBatch(act, items)
                    when {
                        sent < 0 -> {
                            toast(act, "1DM 没打开,选本地下载试试", true)
                            retry()
                        }
                        sent == 0 -> {
                            toast(act, "这些集都是本地代理地址,1DM 够不着,选本地下载吧", true)
                            retry()
                        }
                        else -> toast(act, "已把 $sent 集一次发给 1DM" +
                            if (sent < items.size)
                                ",${items.size - sent} 集发不了(本地代理/地址不对)" else "",
                            true)
                    }
                }
            } else {
                setMode(act, "local")
                var queued = 0
                for (item in items)
                    if (startLocal(act, item.url, item.headerJson, item.title,
                            item.format, quiet = true)) queued++
                val skipped = items.size - queued
                toast(act, "已加入下载队列 $queued 集,排队逐个下," +
                    "进度在设置→下载栏看" +
                    if (skipped > 0) ";$skipped 集跳过(正在下载/地址不能下)" else "",
                    true)
            }
    }

    /** 下载方式二选一弹窗(单集/批量共用,上次选择打勾,每次可改)。
     *  注意:setMessage 与 setSingleChoiceItems 同时用时安卓只显示消息、藏掉选项,
     *  故自绘弹窗:标题+片名+两行白字选项(●=上次选择),点哪行用哪种。 */
    private fun showChoice(act: Activity, heading: String, sub: String,
                           idmLabel: String, localLabel: String, last: String,
                           choose: (Int) -> Unit) {
        val d = { v: Int -> Ui.dp(act, v) }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF21A1A1A.toInt())
            setPadding(d(6), d(12), d(6), d(8))
        }
        box.addView(TextView(act).apply {
            text = heading; textSize = 19f; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(d(14), d(2), d(14), d(4))
        })
        if (sub.isNotEmpty()) box.addView(TextView(act).apply {
            text = sub; textSize = 14f; setTextColor(0xCCFFFFFF.toInt())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(d(14), d(0), d(14), d(8))
        })
        lateinit var dlg: AlertDialog
        fun optionRow(label: String, selected: Boolean, which: Int) {
            box.addView(TextView(act).apply {
                text = (if (selected) "● " else "○ ") + label
                textSize = 17f; setTextColor(Color.WHITE)
                setPadding(d(14), d(13), d(14), d(13))
                isClickable = true
                setOnClickListener { dlg.dismiss(); choose(which) }
            })
        }
        optionRow(idmLabel, last == "1dm", 0)
        optionRow(localLabel, last != "1dm", 1)
        dlg = AlertDialog.Builder(act)
            .setView(box)
            .setNegativeButton("取消", null)
            .create()
        dlg.show()
    }

    /** 本地下载(壳子内置):带 header、走壳子代理、m3u8 分片合并。
     *  进单队列排队逐个下(批量时不并发),返回是否已入队。 */
    private fun startLocal(act: Activity, url: String, headerJson: String,
                           title: String, format: String,
                           quiet: Boolean = false): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            if (!quiet) toast(act, "这个地址不能下载"); return false
        }
        if (url.contains("127.0.0.1") || url.contains("://localhost")) {
            if (!quiet) toast(act, "本地代理地址不能直接下载,换个源试试", true)
            return false
        }
        // 按集名+地址登记:多选时哪怕两集地址相同也不丢集
        val taskKey = "$title|$url"
        if (!active.add(taskKey)) {
            if (!quiet) toast(act, "这一集正在下载中"); return false
        }
        val task = Task(title, url); task.note = "排队中…"; taskMap[taskKey] = task
        // 计数变了:拉起/刷新前台保活服务(失败自动降级,不影响入队)
        DownloadService.sync(act.applicationContext)
        if (Build.VERSION.SDK_INT >= 33 &&
            act.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            try {
                act.requestPermissions(
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 77)
            } catch (e: Exception) { }
        }
        val appCtx = act.applicationContext
        if (!quiet) toast(act, if (downloadingCount() > 1)
            "已加入下载队列:$title(进度在设置→下载栏看)"
            else "开始下载:$title(进度看通知栏)")
        queue.execute {
            task.state = "downloading"; task.note = "准备中…"
            DownloadService.sync(appCtx)
            var sink: Sink? = null
            var wake: PowerManager.WakeLock? = null
            val notifId = 1000 + (taskKey.hashCode() and 0x3FF)
            try {
                ShellProxy.apply(appCtx)
                try {
                    val pm = appCtx.getSystemService(Context.POWER_SERVICE) as PowerManager
                    wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zaier:download")
                    wake?.acquire(2 * 60 * 60 * 1000L)
                } catch (e: Exception) { }
                val headers = parseHeaders(headerJson, url)
                val isHls = format.lowercase() in listOf("hls", "m3u8") ||
                    url.lowercase().contains(".m3u8") || url.lowercase().contains("/m3u8/")
                val baseName = sanitize(title)
                notify(appCtx, notifId, title, "准备中…", -1)
                var lastPct = -1
                val progress: (Int, String) -> Unit = { pct, note ->
                    task.pct = pct; task.note = note
                    if (pct != lastPct) {
                        lastPct = pct
                        notify(appCtx, notifId, title, note, pct)
                        // 常驻通知的百分比跟着走(已在前台时只刷通知)
                        DownloadService.sync(appCtx)
                    }
                }
                val doneName: String
                if (isHls) {
                    // 先探 playlist 决定扩展名(ts / fMP4 的 mp4)
                    val plan = planHls(url, headers, 0)
                    val ext = if (plan.hasMap) "mp4" else "ts"
                    val sk = Sink(appCtx, "$baseName.$ext",
                        if (ext == "mp4") "video/mp4" else "video/mp2t")
                    sink = sk
                    downloadHls(plan, headers, sk.out, progress)
                    doneName = sk.displayName
                } else {
                    val opened = openFinal(url, headers)
                    val conn = opened.conn
                    val ctype = (conn.contentType ?: "").lowercase()
                    if (ctype.contains("mpegurl") || ctype.contains("x-mpegurl") ||
                        opened.finalUrl.lowercase().contains(".m3u8")) {
                        // 直链其实是 m3u8(代理地址常见):读出文本当 playlist 处理
                        val text = conn.inputStream.bufferedReader().use { it.readText() }
                        conn.disconnect()
                        val plan = parseHls(text, opened.finalUrl, headers, 0)
                        val ext = if (plan.hasMap) "mp4" else "ts"
                        val sk = Sink(appCtx, "$baseName.$ext",
                            if (ext == "mp4") "video/mp4" else "video/mp2t")
                        sink = sk
                        downloadHls(plan, headers, sk.out, progress)
                        doneName = sk.displayName
                    } else {
                        val ext = extOf(url, ctype)
                        val sk = Sink(appCtx, "$baseName.$ext", mimeOf(ext, ctype))
                        sink = sk
                        val total = conn.contentLengthLong
                        conn.inputStream.use { input ->
                            val buf = ByteArray(64 * 1024)
                            var got = 0L
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                sk.out.write(buf, 0, n)
                                got += n
                                if (total > 0) progress(
                                    (got * 100 / total).toInt(),
                                    "${mb(got)} / ${mb(total)}")
                                else progress(-1, "已下载 ${mb(got)}")
                            }
                        }
                        conn.disconnect()
                        if (sk.bytesWritten() < 1024) throw Exception("文件太小,可能不是视频")
                        doneName = sk.displayName
                    }
                }
                sink?.finish(title)
                task.state = "done"; task.pct = 100; task.note = "下载完成:$doneName"
                notify(appCtx, notifId, title, "下载完成", 100, done = true)
                toast(appCtx, "下载完成:下载/崽儿壳子/$doneName", true)
            } catch (e: Exception) {
                task.state = "failed"; task.note = "下载失败:${e.message}"
                try { sink?.abort() } catch (x: Exception) { }
                notify(appCtx, notifId, title, "下载失败:${e.message}", -2, done = true)
                toast(appCtx, "下载失败:${e.message ?: e.javaClass.simpleName}", true)
            } finally {
                active.remove(taskKey)
                try { if (wake?.isHeld == true) wake.release() } catch (e: Exception) { }
                // 本集已 done/failed 不再计数:还有排队的就刷新常驻通知,
                // 全部结束计数归零则停前台服务撤通知
                DownloadService.sync(appCtx)
            }
        }
        return true
    }

    private fun mb(n: Long): String = "%.1fMB".format(n / 1024f / 1024f)

    private fun sanitize(name: String): String {
        val s = name.replace(Regex("[\\\\/:*?\"<>|]+"), " ")
            .replace(Regex("\\s+"), " ").trim(' ', '.')
        val v = s.ifEmpty { "video" }
        // 太长截中间保尾巴:集数在名字最后,不能截没了
        return if (v.length <= 80) v else v.take(50) + "…" + v.takeLast(28)
    }

    private fun extOf(url: String, ctype: String): String {
        val path = url.substringBefore('?').lowercase()
        for (e in listOf("mp4", "mkv", "webm", "flv", "ts", "mov", "avi", "m4v"))
            if (path.endsWith(".$e")) return e
        return when {
            ctype.contains("mp4") -> "mp4"
            ctype.contains("webm") -> "webm"
            ctype.contains("x-flv") -> "flv"
            ctype.contains("mp2t") -> "ts"
            else -> "mp4"
        }
    }

    private fun mimeOf(ext: String, ctype: String): String =
        if (ctype.startsWith("video/")) ctype.substringBefore(';')
        else when (ext) {
            "mkv" -> "video/x-matroska"; "webm" -> "video/webm"
            "flv" -> "video/x-flv"; "ts" -> "video/mp2t"
            "mov" -> "video/quicktime"; "avi" -> "video/x-msvideo"
            else -> "video/mp4"
        }

    private fun parseHeaders(headerJson: String, url: String = ""): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        try {
            val obj = JSONObject(headerJson)
            val it = obj.keys()
            while (it.hasNext()) { val k = it.next(); map[k] = obj.optString(k) }
        } catch (e: Exception) { }
        if (map.keys.none { it.equals("User-Agent", true) })
            map["User-Agent"] = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        // 播放时源给了 Referer 就用源的;没给补地址源站,防盗链 403/404 常见
        if (map.keys.none { it.equals("Referer", true) } && url.startsWith("http")) {
            try {
                val u = URL(url)
                map["Referer"] = "${u.protocol}://${u.host}/"
            } catch (e: Exception) { }
        }
        if (map.keys.none { it.equals("Accept", true) }) map["Accept"] = "*/*"
        return map
    }

    private class Opened(val conn: HttpURLConnection, val finalUrl: String)

    /**
     * 带播放 header 打开连接,走壳子代理;手动跟重定向(含跨协议),
     * 返回最终地址——m3u8 相对分片必须按重定向后的地址补全,
     * 按原地址补会 404。
     */
    private fun openFinal(url: String, headers: Map<String, String>): Opened {
        var current = SpiderManager.normalizeUrl(url)
        var hops = 0
        while (true) {
            val conn = ShellProxy.openConnection(current)
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = false
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            val code = conn.responseCode
            if (code in 301..308 && code != 304) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrEmpty()) throw Exception("HTTP $code 无 Location")
                if (++hops > 8) throw Exception("重定向超过8跳")
                current = SpiderManager.normalizeUrl(
                    URL(URL(current), location).toString())
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                throw Exception(if (code == 404)
                    "HTTP 404 地址失效(播放地址可能过期,重新播放这一集再下载,或换线路)"
                    else "HTTP $code")
            }
            return Opened(conn, current)
        }
    }

    private fun open(url: String, headers: Map<String, String>): HttpURLConnection =
        openFinal(url, headers).conn

    private fun fetchText(url: String, headers: Map<String, String>): Pair<String, String> {
        val opened = openFinal(url, headers)
        try {
            return opened.conn.inputStream.bufferedReader().use { it.readText() } to
                opened.finalUrl
        } finally { opened.conn.disconnect() }
    }

    private fun fetchBytes(url: String, headers: Map<String, String>): ByteArray {
        var last: Exception? = null
        // 403/404 常是 UA/防盗链:依次换桌面 Chrome、okhttp UA 重试
        val altUas = listOf(null,
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0 Safari/537.36",
            "okhttp/4.12.0")
        for ((attempt, ua) in altUas.withIndex()) {
            try {
                val h = if (ua == null) headers else headers.toMutableMap().apply {
                    keys.filter { it.equals("User-Agent", true) }.toList()
                        .forEach { remove(it) }
                    put("User-Agent", ua)
                }
                val conn = open(url, h)
                try {
                    return conn.inputStream.use { it.readBytes() }
                } finally { conn.disconnect() }
            } catch (e: Exception) {
                last = e
                if (attempt < altUas.size - 1) Thread.sleep(600L * (attempt + 1))
            }
        }
        throw last ?: Exception("下载分片失败")
    }

    // ---------- m3u8 ----------

    private class HlsPlan(
        val segments: List<String>,
        val keyUrl: String?,       // AES-128 密钥地址,null=不加密
        val keyIv: ByteArray?,     // 显式 IV,null=用分片序号
        val mediaSequence: Long,
        val mapUrl: String?        // EXT-X-MAP 初始化段(fMP4)
    ) { val hasMap get() = mapUrl != null }

    private fun planHls(url: String, headers: Map<String, String>, depth: Int): HlsPlan {
        val (text, finalUrl) = fetchText(url, headers)
        return parseHls(text, finalUrl, headers, depth) // 分片按最终地址补全
    }

    private fun parseHls(text: String, baseUrl: String,
                         headers: Map<String, String>, depth: Int): HlsPlan {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.none { it.startsWith("#EXTM3U") } && lines.none { it.startsWith("#EXT-X-") })
            throw Exception("不是有效的 m3u8")
        // 主 playlist:挑码率最高的变体
        var bestUrl: String? = null
        var bestBw = -1L
        for (i in lines.indices) {
            val l = lines[i]
            if (l.startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)
                    ?.toLongOrNull() ?: 0L
                val uri = lines.getOrNull(i + 1)?.takeIf { !it.startsWith("#") }
                if (uri != null && bw >= bestBw) { bestBw = bw; bestUrl = resolve(baseUrl, uri) }
            }
        }
        if (bestUrl != null) {
            if (depth >= 3) throw Exception("m3u8 嵌套太深")
            return planHls(bestUrl, headers, depth + 1)
        }
        if (lines.none { it.startsWith("#EXT-X-ENDLIST") })
            throw Exception("直播/未完结的流不能下载")
        var keyUrl: String? = null
        var keyIv: ByteArray? = null
        var seq = 0L
        var mapUrl: String? = null
        val segs = mutableListOf<String>()
        for (l in lines) {
            when {
                l.startsWith("#EXT-X-MEDIA-SEQUENCE:") ->
                    seq = l.substringAfter(':').trim().toLongOrNull() ?: 0L
                l.startsWith("#EXT-X-MAP:") ->
                    Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1)?.let {
                        mapUrl = resolve(baseUrl, it)
                    }
                l.startsWith("#EXT-X-KEY:") -> {
                    val method = Regex("METHOD=([^,]+)").find(l)?.groupValues?.get(1)
                        ?.trim()?.uppercase() ?: "NONE"
                    when (method) {
                        "NONE" -> { keyUrl = null; keyIv = null }
                        "AES-128" -> {
                            val uri = Regex("URI=\"([^\"]+)\"").find(l)?.groupValues?.get(1)
                                ?: throw Exception("加密分片缺少密钥地址")
                            keyUrl = resolve(baseUrl, uri)
                            keyIv = Regex("IV=0[xX]([0-9a-fA-F]+)").find(l)
                                ?.groupValues?.get(1)?.let { hex ->
                                    val padded = hex.padStart(32, '0').takeLast(32)
                                    ByteArray(16) { i ->
                                        padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                                    }
                                }
                        }
                        else -> throw Exception("不支持的加密方式 $method")
                    }
                }
                !l.startsWith("#") -> segs.add(resolve(baseUrl, l))
            }
        }
        if (segs.isEmpty()) throw Exception("m3u8 里没有分片")
        return HlsPlan(segs, keyUrl, keyIv, seq, mapUrl)
    }

    private fun resolve(base: String, ref: String): String =
        try { URL(URL(base), ref).toString() } catch (e: Exception) { ref }

    private fun downloadHls(plan: HlsPlan, headers: Map<String, String>,
                            out: OutputStream, progress: (Int, String) -> Unit) {
        val key = plan.keyUrl?.let { fetchBytes(it, headers) }
        if (key != null && key.size != 16) throw Exception("密钥长度不对")
        plan.mapUrl?.let { out.write(fetchBytes(it, headers)) }
        val total = plan.segments.size
        plan.segments.forEachIndexed { idx, segUrl ->
            var data = fetchBytes(segUrl, headers)
            if (key != null) {
                val iv = plan.keyIv ?: ByteArray(16).also { b ->
                    var s = plan.mediaSequence + idx
                    for (i in 15 downTo 0) { b[i] = (s and 0xFF).toByte(); s = s shr 8 }
                }
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"),
                    IvParameterSpec(iv))
                data = cipher.doFinal(data)
            }
            out.write(data)
            progress((idx + 1) * 100 / total, "分片 ${idx + 1}/$total")
        }
        out.flush()
    }

    // ---------- 落盘 ----------

    /** 输出汇:安卓10+ 走 MediaStore 下载目录,低版本走 App 外部目录。 */
    private class Sink(ctx: Context, fileName: String, mime: String) {
        val displayName: String
        val out: OutputStream
        private var uri: Uri? = null
        private var file: File? = null
        private var written = 0L
        private val appCtx = ctx.applicationContext

        init {
            var stream: OutputStream? = null
            var name = fileName
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/崽儿壳子")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    uri = appCtx.contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    stream = uri?.let { appCtx.contentResolver.openOutputStream(it) }
                } catch (e: Exception) { uri = null; stream = null }
            }
            if (stream == null) {
                val dir = File(appCtx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: appCtx.filesDir, "崽儿壳子").apply { mkdirs() }
                var f = File(dir, fileName)
                var i = 1
                while (f.exists()) {
                    val dot = fileName.lastIndexOf('.')
                    name = if (dot > 0) fileName.substring(0, dot) + "($i)" +
                        fileName.substring(dot) else "$fileName($i)"
                    f = File(dir, name); i++
                }
                file = f
                stream = FileOutputStream(f)
            }
            displayName = name
            val raw: OutputStream = stream ?: throw Exception("创建下载文件失败")
            out = object : OutputStream() {
                override fun write(b: Int) { raw.write(b); written++ }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    raw.write(b, off, len); written += len
                }
                override fun flush() = raw.flush()
                override fun close() = raw.close()
            }
        }

        fun bytesWritten(): Long = written

        fun finish(metaTitle: String = "") {
            try { out.flush(); out.close() } catch (e: Exception) { }
            // 剧名+集数写进 MP4 标题元数据(©nam),不重编码;
            // 发出去改了文件名,播放器/相册详情里还能看清哪集。ts 写不了。
            if (metaTitle.isNotBlank() &&
                displayName.lowercase().let {
                    it.endsWith(".mp4") || it.endsWith(".m4v") || it.endsWith(".mov")
                }) {
                try { writeMp4Title(metaTitle) } catch (e: Exception) { }
            }
            uri?.let {
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    appCtx.contentResolver.update(it, values, null, null)
                } catch (e: Exception) { }
            }
        }

        fun abort() {
            try { out.close() } catch (e: Exception) { }
            uri?.let { try { appCtx.contentResolver.delete(it, null, null) } catch (e: Exception) { } }
            file?.let { try { it.delete() } catch (e: Exception) { } }
        }

        /** 往 MP4 的 moov 里塞 udta/meta/ilst/©nam 标题,不重编码不搬视频数据。
         *  moov 在 mdat 前面时插入会挪动 mdat,同步修正 stco/co64 分块偏移。 */
        private fun writeMp4Title(metaTitle: String) {
            val pfd = uri?.let {
                appCtx.contentResolver.openFileDescriptor(it, "rw")
            }
            val raf = when {
                file != null -> java.io.RandomAccessFile(file, "rw")
                pfd != null -> java.io.RandomAccessFile(
                    "/proc/self/fd/${pfd.fd}", "rw")
                else -> null
            }
            val ch = raf?.channel ?: return
            try {
                val total = ch.size()
                if (total < 16) return
                fun readAt(pos: Long, len: Int): ByteArray {
                    val buf = java.nio.ByteBuffer.allocate(len)
                    var p = pos
                    while (buf.hasRemaining()) {
                        val n = ch.read(buf, p); if (n < 0) break; p += n
                    }
                    return buf.array()
                }
                fun u32(b: ByteArray, off: Int): Long =
                    ((b[off].toLong() and 0xFF) shl 24) or
                        ((b[off + 1].toLong() and 0xFF) shl 16) or
                        ((b[off + 2].toLong() and 0xFF) shl 8) or
                        (b[off + 3].toLong() and 0xFF)
                fun atomSize(pos: Long): Long {
                    val h = readAt(pos, 16)
                    val s = u32(h, 0)
                    return when {
                        s == 1L -> (u32(h, 8) shl 32) or u32(h, 12)
                        s == 0L -> total - pos
                        else -> s
                    }
                }
                var moovPos = -1L; var moovSize = 0L; var mdatPos = -1L
                var pos = 0L
                while (pos + 8 <= total) {
                    val size = atomSize(pos)
                    if (size < 8) break
                    val type = String(readAt(pos + 4, 4), Charsets.ISO_8859_1)
                    if (type == "moov") { moovPos = pos; moovSize = size }
                    if (type == "mdat" && mdatPos < 0) mdatPos = pos
                    pos += size
                }
                if (moovPos < 0 || moovSize > 64L * 1024 * 1024) return
                val moov = readAt(moovPos, moovSize.toInt())
                // 构造 ©nam 标题盒
                val titleBytes = metaTitle.toByteArray(Charsets.UTF_8)
                fun box(type: ByteArray, payload: ByteArray): ByteArray {
                    val b = java.nio.ByteBuffer.allocate(8 + payload.size)
                    b.putInt(8 + payload.size); b.put(type); b.put(payload)
                    return b.array()
                }
                val dataBox = box("data".toByteArray(Charsets.ISO_8859_1),
                    java.nio.ByteBuffer.allocate(8 + titleBytes.size)
                        .putInt(1).putInt(0).put(titleBytes).array())
                val namBox = box(byteArrayOf(0xA9.toByte()) +
                    "nam".toByteArray(Charsets.ISO_8859_1), dataBox)
                val ilst = box("ilst".toByteArray(Charsets.ISO_8859_1), namBox)
                val hdlr = box("hdlr".toByteArray(Charsets.ISO_8859_1),
                    java.nio.ByteBuffer.allocate(24)
                        .putInt(0).putInt(0)
                        .put("mdir".toByteArray(Charsets.ISO_8859_1))
                        .putInt(0).putInt(0).putInt(0).array())
                val meta = box("meta".toByteArray(Charsets.ISO_8859_1),
                    ByteArray(4) + hdlr + ilst)
                val udta = box("udta".toByteArray(Charsets.ISO_8859_1), meta)
                val delta = udta.size
                // moov 在 mdat 前:修正分块偏移,否则播放器找错位置
                if (mdatPos > moovPos) {
                    var i = 8
                    while (i + 8 <= moov.size) {
                        val t = String(moov, i + 4, 4, Charsets.ISO_8859_1)
                        if (t == "stco" || t == "co64") {
                            val count = u32(moov, i + 12).toInt()
                            val entrySize = if (t == "stco") 4 else 8
                            var e = i + 16
                            for (k in 0 until count) {
                                if (e + entrySize > moov.size) break
                                if (entrySize == 4) {
                                    val v = u32(moov, e) + delta
                                    moov[e] = (v shr 24).toByte()
                                    moov[e + 1] = (v shr 16).toByte()
                                    moov[e + 2] = (v shr 8).toByte()
                                    moov[e + 3] = v.toByte()
                                } else {
                                    var v = 0L
                                    for (j in 0 until 8)
                                        v = (v shl 8) or (moov[e + j].toLong() and 0xFF)
                                    v += delta
                                    for (j in 7 downTo 0) {
                                        moov[e + j] = v.toByte(); v = v shr 8
                                    }
                                }
                                e += entrySize
                            }
                            i = e
                        } else i++
                    }
                }
                // 新 moov 头(改大小)+旧内容+udta,写回;后面内容整体后挪
                val newMoov = java.nio.ByteBuffer.allocate(moov.size + delta)
                newMoov.put(moov); newMoov.put(udta)
                val arr = newMoov.array()
                val ns = arr.size.toLong()
                arr[0] = (ns shr 24).toByte(); arr[1] = (ns shr 16).toByte()
                arr[2] = (ns shr 8).toByte(); arr[3] = ns.toByte()
                // 把 moov 之后的内容后挪 delta(从尾往前搬,分块)
                val tailStart = moovPos + moovSize
                var remain = total - tailStart
                val chunk = 256 * 1024
                while (remain > 0) {
                    val n = minOf(chunk.toLong(), remain).toInt()
                    val src = tailStart + remain - n
                    val data = readAt(src, n)
                    ch.write(java.nio.ByteBuffer.wrap(data), src + delta)
                    remain -= n
                }
                ch.write(java.nio.ByteBuffer.wrap(arr), moovPos)
                ch.force(true)
            } finally {
                try { ch.close() } catch (e: Exception) { }
                try { pfd?.close() } catch (e: Exception) { }
                try { raf?.close() } catch (e: Exception) { }
            }
        }
    }

    private fun notify(ctx: Context, id: Int, title: String, note: String,
                       pct: Int, done: Boolean = false) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(
                    "zaier_download", "下载", NotificationManager.IMPORTANCE_LOW))
            }
            @Suppress("DEPRECATION")
            val builder = if (Build.VERSION.SDK_INT >= 26)
                android.app.Notification.Builder(ctx, "zaier_download")
            else android.app.Notification.Builder(ctx)
            builder.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(note)
                .setOngoing(!done)
            if (!done && pct in 0..100) builder.setProgress(100, pct, false)
            else if (!done) builder.setProgress(0, 0, true)
            nm.notify(id, builder.build())
        } catch (e: Exception) { }
    }
}

/**
 * DLNA 投屏:SSDP 发现局域网 MediaRenderer(电视/盒子),SOAP AVTransport
 * 下发播放地址。局域网请求一律直连(绕壳子代理)。另提供系统投屏入口
 * (镜像)。限制:源的 header/Referer 没法传给电视,防盗链的流电视端
 * 可能播不了;本地代理(127.0.0.1)地址电视也够不着,会提前提醒。
 */
object Dlna {
    data class Device(val name: String, val controlUrl: String, val location: String)

    private val main = Handler(Looper.getMainLooper())

    fun mimeOf(url: String, format: String): String {
        val u = url.lowercase(); val f = format.lowercase()
        return when {
            f == "hls" || f == "m3u8" || u.contains(".m3u8") || u.contains("/m3u8/") ->
                "application/vnd.apple.mpegurl"
            u.contains(".mp4") -> "video/mp4"
            u.contains(".mkv") -> "video/x-matroska"
            u.contains(".ts") -> "video/mp2t"
            else -> "video/*"
        }
    }

    /** 投屏面板:系统投屏入口 + DLNA 设备列表(边搜边出)。 */
    fun showCastDialog(act: Activity, url: String, title: String, format: String,
                       posMs: Long, current: Device?,
                       onCast: (Device?) -> Unit) {
        val d = { v: Int -> Ui.dp(act, v) }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF21A1A1A.toInt())
            setPadding(d(6), d(10), d(6), d(10))
        }
        box.addView(TextView(act).apply {
            text = "投屏"; textSize = 17f; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(d(14), d(4), d(14), d(10))
        })
        lateinit var dialog: AlertDialog
        fun row(label: String, sub: String, click: () -> Unit): TextView {
            val tv = TextView(act).apply {
                text = if (sub.isEmpty()) label else "$label\n$sub"
                textSize = 16f; setTextColor(Color.WHITE)
                setPadding(d(14), d(11), d(14), d(11))
                isClickable = true
                setOnClickListener { click() }
            }
            box.addView(tv)
            return tv
        }
        if (current != null) {
            row("⏹ 停止投屏", "正在投到 ${current.name}") {
                dialog.dismiss()
                stop(act, current) { ok ->
                    onCast(null)
                    Toast.makeText(act, if (ok) "已停止投屏" else "停止失败,电视可能已断开",
                        Toast.LENGTH_SHORT).show()
                }
            }
        }
        row("📱 系统投屏(镜像)", "打开系统投屏设置,整屏镜像到电视") {
            dialog.dismiss()
            try {
                act.startActivity(android.content.Intent(Settings.ACTION_CAST_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(act, "这台手机没有系统投屏设置页", Toast.LENGTH_LONG).show()
            }
        }
        val status = TextView(act).apply {
            text = "正在搜索局域网投屏设备…(手机和电视要在同一 WiFi)"
            textSize = 13f; setTextColor(0xB3FFFFFF.toInt())
            setPadding(d(14), d(10), d(14), d(6))
        }
        box.addView(status)
        val deviceBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        box.addView(deviceBox)

        dialog = AlertDialog.Builder(act)
            .setView(ScrollView(act).apply { addView(box) })
            .setNegativeButton("关闭", null)
            .create()
        dialog.show()

        // 重新搜索设备(爸爸追加):没搜到/电视刚开时不用关面板重进,
        // 点它清掉旧列表重搜;序号防上一轮迟到结果混进来
        var scanSeq = 0
        fun scan() {
            val seq = ++scanSeq
            deviceBox.removeAllViews()
            status.text = "正在搜索局域网投屏设备…(手机和电视要在同一 WiFi)"
            discover(act,
            onDevice = { dev ->
                if (!dialog.isShowing || seq != scanSeq) return@discover
                status.text = "点设备开始投屏:"
                val tv = TextView(act).apply {
                    text = "📺 ${dev.name}"
                    textSize = 16f; setTextColor(Color.WHITE)
                    setPadding(d(14), d(11), d(14), d(11))
                    isClickable = true
                    gravity = Gravity.CENTER_VERTICAL
                    setOnClickListener {
                        dialog.dismiss()
                        Toast.makeText(act, "正在投到 ${dev.name} …",
                            Toast.LENGTH_SHORT).show()
                        cast(act, dev, url, title, mimeOf(url, format), posMs) { ok, msg ->
                            if (ok) onCast(dev)
                            Toast.makeText(act, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                deviceBox.addView(tv)
            },
            onDone = { found ->
                if (dialog.isShowing && seq == scanSeq && found == 0)
                    status.text = "没搜到投屏设备。确认电视开了 DLNA/投屏功能," +
                        "且和手机在同一 WiFi;也可以用上面的系统投屏," +
                        "或点下面重新搜索。"
            })
        }
        // 重新搜索按钮放设备列表下面,搜没搜到都看得见
        box.addView(TextView(act).apply {
            text = "🔄 重新搜索设备"; textSize = 16f; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            background = Ui.round(0x33FFFFFF, 12, act)
            setPadding(d(14), d(12), d(14), d(12))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(d(14), d(10), d(14), d(4)) }
            isClickable = true
            contentDescription = "重新搜索投屏设备"
            setOnClickListener { scan() }
        })
        scan()
    }

    /** SSDP M-SEARCH 发现 MediaRenderer,逐个回调(主线程),约 4 秒收尾。 */
    fun discover(ctx: Context, onDevice: (Device) -> Unit, onDone: (Int) -> Unit) {
        val appCtx = ctx.applicationContext
        thread(name = "zaier-ssdp") {
            var lock: WifiManager.MulticastLock? = null
            val seen = mutableSetOf<String>()
            var found = 0
            try {
                try {
                    val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as WifiManager
                    lock = wm.createMulticastLock("zaier-dlna").apply {
                        setReferenceCounted(false); acquire()
                    }
                } catch (e: Exception) { }
                val socket = DatagramSocket()
                socket.soTimeout = 1000
                val targets = listOf(
                    "urn:schemas-upnp-org:device:MediaRenderer:1",
                    "urn:schemas-upnp-org:service:AVTransport:1")
                val group = InetAddress.getByName("239.255.255.250")
                fun search() {
                    for (st in targets) {
                        val msg = "M-SEARCH * HTTP/1.1\r\n" +
                            "HOST: 239.255.255.250:1900\r\n" +
                            "MAN: \"ssdp:discover\"\r\n" +
                            "MX: 3\r\nST: $st\r\n\r\n"
                        val bytes = msg.toByteArray(Charsets.UTF_8)
                        try {
                            socket.send(DatagramPacket(bytes, bytes.size, group, 1900))
                        } catch (e: Exception) { }
                    }
                }
                search()
                val deadline = System.currentTimeMillis() + 4000
                var resent = false
                val buf = ByteArray(8192)
                while (System.currentTimeMillis() < deadline) {
                    if (!resent && System.currentTimeMillis() > deadline - 2500) {
                        search(); resent = true
                    }
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (e: Exception) { continue }
                    val resp = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    val location = Regex("(?im)^LOCATION:\\s*(\\S+)").find(resp)
                        ?.groupValues?.get(1)?.trim() ?: continue
                    if (!seen.add(location)) continue
                    val dev = fetchDevice(location) ?: continue
                    found++
                    main.post { onDevice(dev) }
                }
                socket.close()
            } catch (e: Exception) { }
            try { if (lock?.isHeld == true) lock.release() } catch (e: Exception) { }
            main.post { onDone(found) }
        }
    }

    /** 拉设备描述 XML,取 friendlyName 和 AVTransport 的 controlURL。 */
    private fun fetchDevice(location: String): Device? {
        return try {
            val conn = URL(location).openConnection(Proxy.NO_PROXY) as HttpURLConnection
            conn.connectTimeout = 3000; conn.readTimeout = 3000
            val xml = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val name = Regex("<friendlyName>([^<]+)</friendlyName>").find(xml)
                ?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: "投屏设备"
            val urlBase = Regex("<URLBase>([^<]+)</URLBase>").find(xml)
                ?.groupValues?.get(1)?.trim()
            // 在 AVTransport 服务块里找 controlURL
            var control: String? = null
            for (m in Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL)
                .findAll(xml)) {
                val block = m.groupValues[1]
                if (block.contains("AVTransport")) {
                    control = Regex("<controlURL>([^<]+)</controlURL>").find(block)
                        ?.groupValues?.get(1)?.trim()
                    if (control != null) break
                }
            }
            if (control.isNullOrEmpty()) return null
            val base = if (!urlBase.isNullOrEmpty()) urlBase else location
            val controlUrl = URL(URL(base), control).toString()
            Device(name, controlUrl, location)
        } catch (e: Exception) { null }
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    private fun soap(dev: Device, action: String, bodyInner: String): Boolean {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
            bodyInner + "</u:$action></s:Body></s:Envelope>"
        val conn = URL(dev.controlUrl).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        conn.connectTimeout = 5000; conn.readTimeout = 8000
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        conn.setRequestProperty("SOAPACTION",
            "\"urn:schemas-upnp-org:service:AVTransport:1#$action\"")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        try { conn.inputStream.use { it.readBytes() } } catch (e: Exception) {
            try { conn.errorStream?.use { it.readBytes() } } catch (x: Exception) { }
        }
        conn.disconnect()
        return code in 200..299
    }

    /** 下发地址并播放;posMs>0 时稍后 Seek 到当前进度。回调主线程。 */
    fun cast(ctx: Context, dev: Device, url: String, title: String,
             mime: String, posMs: Long, cb: (Boolean, String) -> Unit) {
        thread(name = "zaier-cast") {
            var ok = false
            var msg = ""
            try {
                val didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
                    "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
                    "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
                    "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
                    "<dc:title>${xmlEscape(title)}</dc:title>" +
                    "<upnp:class>object.item.videoItem</upnp:class>" +
                    "<res protocolInfo=\"http-get:*:$mime:*\">${xmlEscape(url)}</res>" +
                    "</item></DIDL-Lite>"
                val setOk = soap(dev, "SetAVTransportURI",
                    "<InstanceID>0</InstanceID>" +
                        "<CurrentURI>${xmlEscape(url)}</CurrentURI>" +
                        "<CurrentURIMetaData>${xmlEscape(didl)}</CurrentURIMetaData>")
                if (!setOk) throw Exception("电视拒绝了播放地址")
                Thread.sleep(300)
                val playOk = soap(dev, "Play",
                    "<InstanceID>0</InstanceID><Speed>1</Speed>")
                if (!playOk) throw Exception("电视没开始播放")
                ok = true
                msg = "已投到 ${dev.name},手机端可以暂停了"
                if (posMs > 5000) {
                    Thread.sleep(1500)
                    val totalSec = posMs / 1000
                    val rel = "%d:%02d:%02d".format(totalSec / 3600,
                        (totalSec % 3600) / 60, totalSec % 60)
                    try {
                        soap(dev, "Seek", "<InstanceID>0</InstanceID>" +
                            "<Unit>REL_TIME</Unit><Target>$rel</Target>")
                    } catch (e: Exception) { }
                }
            } catch (e: Exception) {
                msg = "投屏失败:${e.message ?: e.javaClass.simpleName}。" +
                    "防盗链的源电视端可能播不了,换个源或用系统镜像。"
            }
            main.post { cb(ok, msg) }
        }
    }

    fun stop(ctx: Context, dev: Device, cb: (Boolean) -> Unit) {
        thread(name = "zaier-cast-stop") {
            val ok = try {
                soap(dev, "Stop", "<InstanceID>0</InstanceID>")
            } catch (e: Exception) { false }
            main.post { cb(ok) }
        }
    }
}
