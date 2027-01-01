package com.zaier.shell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * 本地下载前台服务:只保活 + 常驻通知,不碰下载本身。
 * 下载仍在 Downloader 的单队列线程里跑(逻辑/顺序/落盘都不变);
 * 本服务在有排队/下载中任务时 startForeground 顶住进程,
 * 退到后台/息屏时系统不轻易杀,全部完成/失败后自动停。
 * 计数变化(入队/开下/进度/结束)时 Downloader 调 sync() 同步通知。
 *
 * 注意:必须在 AndroidManifest 注册本服务并声明权限,否则 sync() 静默
 * 降级为旧行为(普通线程下载,退后台可能被杀),下载本身不受影响:
 *   <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
 *   <uses-permission
 *       android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
 *   <service android:name=".DownloadService" android:exported="false"
 *       android:foregroundServiceType="dataSync" />
 * (foregroundServiceType 属性安卓10+ 才认,低版本系统忽略,不影响 minSdk24。)
 */
class DownloadService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 队列已空(比如刚下完最后一集又收到迟到的启动):别空挂常驻通知
        if (Downloader.downloadingCount() <= 0) {
            running = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        running = true
        try {
            val notif = buildNotification(this)
            if (Build.VERSION.SDK_INT >= 34) {
                // 安卓14 起前台服务必须带类型:dataSync(与 Manifest 声明一致)。
                // 类型值 1 = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                // 写字面量避免低版本系统找不到该常量字段(minSdk24)。
                startForeground(NOTIF_ID, notif, 1)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (e: Exception) {
            // Manifest 没声明类型/权限等:保活降级,服务自己退下,别带崩壳子
            running = false
            stopSelf(startId)
        }
        // 进程被杀时下载队列也随之没了,重启服务无事可保,不用 STICKY
        return START_NOT_STICKY
    }

    // 安卓15 起 dataSync 前台服务有 6 小时上限,到点系统回调这里;
    // 不停会被系统抛异常带崩。停保活即可,下载线程照常跑(降级)。
    // 该回调安卓15(API35)才有,低版本系统不会调,留着无害。
    override fun onTimeout(startId: Int, fgsType: Int) {
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        // 与 Downloader 每集通知(1000~2023)错开,别互相顶掉
        private const val NOTIF_ID = 990
        private const val CHANNEL = "zaier_download" // 与 Downloader 同渠道

        @Volatile
        private var running = false

        /**
         * 按当前下载计数同步服务:有任务就启动/刷新常驻通知,
         * 全部完成/失败(计数归零)就停服务撤通知。
         * 启动失败(没注册 Manifest/后台启动被系统拦等)只降级不抛错,
         * 绝不能因为保活失败把下载本身弄挂。
         */
        fun sync(ctx: Context) {
            val app = ctx.applicationContext
            try {
                if (Downloader.downloadingCount() <= 0) {
                    // 先置 false:停服务途中又入队新集时,sync 能重新拉起,
                    // 不会误以为还活着只刷通知、最后没人保活
                    val was = running; running = false
                    if (was) app.stopService(Intent(app, DownloadService::class.java))
                    return
                }
                if (running) {
                    // 已在前台:只刷通知内容,不重复 startForegroundService
                    // (退后台后重复启动可能被安卓12+ 的后台启动限制拦)
                    val nm = app.getSystemService(Context.NOTIFICATION_SERVICE)
                        as NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(app))
                    return
                }
                val intent = Intent(app, DownloadService::class.java)
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent)
                else app.startService(intent)
            } catch (e: Exception) {
                // 降级:回到旧的普通线程下载,进度仍看每集通知/设置→下载栏
            }
        }

        private fun buildNotification(ctx: Context): Notification {
            val count = Downloader.downloadingCount()
            val tasks = Downloader.tasks()
            val cur = tasks.firstOrNull { it.state == "downloading" }
                ?: tasks.firstOrNull { it.state == "queued" }
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(
                    CHANNEL, "下载", NotificationManager.IMPORTANCE_LOW))
            }
            @Suppress("DEPRECATION")
            val builder = if (Build.VERSION.SDK_INT >= 26)
                Notification.Builder(ctx, CHANNEL)
            else Notification.Builder(ctx)
            val open = PendingIntent.getActivity(
                ctx, 0,
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(
                    if (count > 1) "正在下载 $count 集" else "正在下载")
                .setContentText(cur?.let {
                    if (it.pct in 0..99) "${it.title} · ${it.pct}%"
                    else "${it.title} · ${it.note}"
                } ?: "下载中…")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
            val pct = cur?.pct ?: -1
            if (pct in 0..100) builder.setProgress(100, pct, false)
            else builder.setProgress(0, 0, true)
            return builder.build()
        }
    }
}
