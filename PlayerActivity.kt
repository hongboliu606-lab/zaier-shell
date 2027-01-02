package com.zaier.shell

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.util.Rational
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.common.text.CueGroup
import org.json.JSONArray
import tv.danmaku.ijk.media.player.IjkMediaPlayer
import tv.danmaku.ijk.media.player.IMediaPlayer
import tv.danmaku.ijk.media.player.misc.ITrackInfo
import org.json.JSONObject
import dev.jdtech.mpv.MPVLib
import kotlin.math.abs

/**
 * 全屏播放页:点屏幕呼出/隐藏控制层(顶部标题+返回、中间上/下集+播放暂停、
 * 底部进度条+菜单行 选集/内核/解码/倍速/画幅/☆收藏/🔁循环顺序/🔓锁定),几秒无操作自动隐藏。
 * 🔒锁定后沉浸式:控制层全藏、单击/双击/滑动禁用,只留右下角🔒点按解锁,长按倍速保留。
 * 顶栏 ⋮ 开功能菜单(清晰度/弹幕/下载/画幅/投屏/小窗/设置,与首页共用 PlayerMenu)。
 * 保留左右滑动快进、横竖屏、进度拖动;底部进度条拉满整行(无快进/快退按钮)。
 */
class PlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private var ijk: IjkMediaPlayer? = null
    private var mpvOn = false
    private var mpv: MPVLib? = null
    private var kernel = "exo"   // exo / ijk / mpv
    private lateinit var ijkSurface: SurfaceView
    private var ijkVideoW = 0
    private var ijkVideoH = 0
    private lateinit var kernelMenuBtn: TextView
    private lateinit var decodeMenuBtn: TextView
    private lateinit var root: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var hint: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var centerRow: LinearLayout
    private lateinit var bottomBox: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var playBtn: ImageView
    private lateinit var prevBtn: ImageView
    private lateinit var nextBtn: ImageView
    private lateinit var centerIcon: ImageView
    private lateinit var rotateBtn: TextView
    private lateinit var speedMenuBtn: TextView
    private lateinit var ratioMenuBtn: TextView
    private lateinit var translateBtn: TextView
    private lateinit var panel: FrameLayout
    private lateinit var lockBtn: TextView // 🔒锁定后右下角浮动解锁键
    private var locked = false   // 🔒沉浸锁定:单击/双击/滑动禁用,长按倍速保留
    private lateinit var favMenuBtn: TextView  // ☆/★收藏当前剧
    private lateinit var resLabel: TextView // 左上角真分辨率(画质显示)
    private lateinit var qualityBtn: TextView  // 底栏选集后面的画质键(点开面板)
    private var showQuality = true
    private lateinit var clockLabel: TextView // 右上角当前时间
    private var showClock = true
    private var qualityW = 0
    private var qualityH = 0
    private var qPrevRx = -1L
    private var qPrevAt = 0L

    /** 画质显示:真分辨率,下面一行帧数+已缓存秒数+网速(每秒刷);
     *  拿不到就不显示不造假;开关记住,和画质一起显隐让位。 */
    private fun updateQuality(w: Int, h: Int) {
        if (w > 0 && h > 0) { qualityW = w; qualityH = h }
        if (!::resLabel.isInitialized) return
        if (showQuality && qualityW > 0 && qualityH > 0) {
            val fps = when (kernel) {
                "ijk" -> try { ijk?.videoOutputFramesPerSecond ?: 0f }
                    catch (e: Exception) { 0f }
                "mpv" -> try {
                    (mpv?.getPropertyString("estimated-vf-fps")
                        ?: mpv?.getPropertyString("container-fps")
                        ?: "").toFloatOrNull() ?: 0f
                } catch (e: Exception) { 0f }
                else -> player?.videoFormat?.frameRate ?: 0f
            }
            val c = ctl()
            val pos = c?.currentPosition ?: 0L
            val buf = c?.bufferedPosition ?: -1L
            val bufSec = if (buf > pos) (buf - pos) / 1000 else -1L
            val now = System.currentTimeMillis()
            val rx = android.net.TrafficStats.getUidRxBytes(
                android.os.Process.myUid())
            val bps = if (rx >= 0 && qPrevRx >= 0 && now > qPrevAt)
                (rx - qPrevRx) * 1000 / (now - qPrevAt) else -1L
            qPrevRx = rx; qPrevAt = now
            val rate = when {
                bps < 0 -> ""
                bps >= 1048576 -> "%.1fMB/s".format(bps / 1048576f)
                bps >= 1024 -> "%.0fKB/s".format(bps / 1024f)
                else -> "${bps}B/s"
            }
            val line2 = listOf(
                if (fps > 0) "%.0ffps".format(fps) else "",
                if (bufSec >= 0) "缓存${bufSec}秒" else "",
                rate).filter { it.isNotEmpty() }.joinToString(" · ")
            resLabel.text = "${qualityW}×${qualityH}" +
                if (line2.isNotEmpty()) "\n$line2" else ""
            resLabel.visibility = View.VISIBLE
        } else resLabel.visibility = View.GONE
    }

    /** 右上角当前时间 HH:mm,开关记住,和画质一起让位显隐。 */
    private fun updateClock() {
        if (!::clockLabel.isInitialized) return
        if (showClock) {
            clockLabel.text = java.text.SimpleDateFormat("HH:mm",
                java.util.Locale.getDefault()).format(java.util.Date())
            clockLabel.visibility = View.VISIBLE
        } else clockLabel.visibility = View.GONE
    }
    private lateinit var loopMenuBtn: TextView // 播放模式三合一图标,点一下换一个
    // order顺序(下一集,末集停)/loop_all循环(末集回第1集)/loop_one重播(单集循环)
    private var playMode = "order"
    private var panelKind = ""   // ep / exo / speed / ratio / quality / ""
    private var lines = listOf<Pair<String, List<Pair<String, String>>>>() // 全部线路(详情页传入)
    private var curLine = 0
    private var danmakuOn = false
    private lateinit var danmakuLayer: FrameLayout
    private lateinit var voiceSub: TextView // 语音翻译底部字幕
    private lateinit var cueSub: SubtitleView // 视频自带字幕:贴屏幕最底部,不跟画面框走
    private var voiceSubHide: Runnable? = null
    private var lastCueAt = 0L // 最近有自带字幕轨的时间(语音字幕让位/OCR不抢)
    private var lastCueText = ""
    private var cueSeq = 0
    private var lastOcrText = ""
    private var ocrBusy = false
    private var castingDevice: Dlna.Device? = null
    private var longPressing = false
    private var exoListener: Player.Listener? = null
    private var analyticsListener: AnalyticsListener? = null
    private var lastHeaderJson: String? = null
    private var videoDecoder = ""
    private var audioDecoder = ""

    private var seekStartPos = 0L
    private var seekTarget = -1L
    // 滑动手势模式锁定: ""未定 / seek横滑快进 / volume右半屏纵滑音量 / brightness左半屏纵滑亮度
    private var gestureMode = ""
    private var doubleTapHintUntil = 0L // 双击提示显示到此时刻,抬手时别立刻藏掉
    private var hintHideRunnable: Runnable? = null
    private var centerHideRunnable: Runnable? = null
    private var centerHintActive = false // 中央提示显示中:中央三按钮让位,防重叠残影

    /** 中央提示与中央三按钮互斥:提示时三按钮不可见,结束按控制层状态恢复。 */
    private fun setCenterRowForHint(hintShowing: Boolean) {
        centerHintActive = hintShowing
        if (!::centerRow.isInitialized) return
        centerRow.visibility = when {
            hintShowing -> View.INVISIBLE
            controlsShown -> View.VISIBLE
            else -> View.GONE
        }
    }

    /** 中央提示互斥:文字提示(音量/亮度/快进)与双击播放图标同时只出一个,旧延时任务先取消防残影。 */
    private fun showHint(text: String, top: Boolean = false) {
        centerHideRunnable?.let { handler.removeCallbacks(it) }
        if (::centerIcon.isInitialized) {
            centerIcon.animate().cancel(); centerIcon.alpha = 1f
            centerIcon.visibility = View.GONE
        }
        doubleTapHintUntil = 0L
        hintHideRunnable?.let { handler.removeCallbacks(it) }
        hint.textSize = 20f; hint.text = text
        // 长按倍速提示固定顶部居中(横竖屏一致),其余提示居中
        hint.layoutParams = FrameLayout.LayoutParams(-2, -2,
            if (top) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER).apply {
            if (top) topMargin = Ui.dp(this@PlayerActivity, 56)
        }
        hint.animate().cancel(); hint.alpha = 1f
        hint.visibility = View.VISIBLE
        setCenterRowForHint(!top) // 居中文字提示时中央三按钮让位;顶部提示不重叠
    }
    private fun hideHint(delayMs: Long = 0L) {
        hintHideRunnable?.let { handler.removeCallbacks(it) }
        if (!::hint.isInitialized) return
        if (delayMs <= 0L) {
            hint.animate().cancel(); hint.alpha = 1f; hint.visibility = View.GONE
            setCenterRowForHint(false); return
        }
        val r = Runnable {
            hint.animate().alpha(0f).setDuration(150).withEndAction {
                hint.visibility = View.GONE; hint.alpha = 1f
                setCenterRowForHint(false)
            }.start()
        }
        hintHideRunnable = r; handler.postDelayed(r, delayMs)
    }
    private fun showCenterIcon(kind: Int) {
        hideHint()
        centerHideRunnable?.let { handler.removeCallbacks(it) }
        centerIcon.animate().cancel(); centerIcon.alpha = 1f
        centerIcon.setImageDrawable(PlayIcons.drawable(this, kind, 52, false)) // 双击提示也只留图标
        centerIcon.visibility = View.VISIBLE
        setCenterRowForHint(true) // 双击提示时隐藏中央三按钮,不重叠
        doubleTapHintUntil = System.currentTimeMillis() + 700
        val r = Runnable {
            centerIcon.animate().alpha(0f).setDuration(150).withEndAction {
                centerIcon.visibility = View.GONE; centerIcon.alpha = 1f
                setCenterRowForHint(false)
            }.start()
        }
        centerHideRunnable = r; handler.postDelayed(r, 700)
    }
    private var startVolFrac = 0f
    private var startBrightness = 0.5f
    private var landscape = true
    private var manualOrientation = false
    private var controlsShown = true
    private var speed = 1f
    private var ratio = "裁剪"
    private var decodeMode = "硬解" // 硬解 / 软解,设置 decode_mode 记住

    // 选集数据(详情页传入;没有时选集/上集/下集不可用)
    private var key = ""
    private var apiUrl = ""
    private var ext = ""
    private var flag = ""
    private var vodName = ""
    private var episodes = listOf<Pair<String, String>>()
    private var epIndex = -1
    private var curUrl = ""
    // 下一集预解析:播当前集时后台解析下一集,切集/自动下一集秒播
    private var prefetchIdx = -1
    private var prefetchUrl = ""
    private var prefetchHeader = "{}"
    private var prefetchFormat = ""
    private var prefetchAt = 0L
    private var curHeader = "{}"
    private var curFormat = ""
    private var resolving = false
    private var batchResolving = false // 批量下载逐集解析中,防重复点
    // 拿到图片/坏清单的兜底链:0正常 1重新解析 2嗅探 3换线路,防死循环
    private var curFallback = 0
    private var badHandling = false
    private val triedLines = mutableSetOf<Int>()
    // 已出画面正常播过:中途短暂缓冲/报错先同线路重连,不马上切线路/切源
    private var playedOk = false
    private var stallSeq = 0 // 中途卡死看门狗序号
    private var stallArmed = false
    private var ijkBuffering = false
    private var recoverTries = 0 // 中途报错同线路重连次数
    private var lastRecoverAt = 0L
    private var droppedFramesTotal = 0L // 播放信息:累计丢帧(EXO)
    private var rebufferCount = 0 // 播放信息:出画面后重缓冲次数
    private var sniffCancel: (() -> Unit)? = null
    private var sniffToken = 0
    private var vodId = ""
    // 列表上下文(详情页带入):单集直播类源观看中直接切上一位/下一位主播
    private var siblings = listOf<Triple<String, String, String>>() // id/名字/海报
    private var siblingIndex = -1
    private var liveStreamer = false
    private var autoSwitchBack = false
    private var watchSeq = 0 // 详情页判定:单集直播主播源才切上一位/下一位
    private var curPic = ""
    private var sibSeq = 0 // 快速连切只认最后一次
    private lateinit var nextSibLabel: TextView // 中央按钮下方:下一位名字,可点
    private var endedHandled = false
    private var playSeq = 0 // 切集序号:旧解析回调扔掉,防播A集显示B集
    private var playingIdx = -1 // 播放器里真正在播的集,解析中不许存进度
    private var pendingStartPos = 0L // 解析中退出时带回详情的定版位置
    private val saveRunnable = object : Runnable {
        override fun run() {
            saveProgress()
            handler.postDelayed(this, 5000)
        }
    }
    private fun curProgressIds(idx: Int = epIndex): List<String> {
        val ep = episodes.getOrNull(idx) ?: return emptyList()
        if (key.isEmpty()) return emptyList()
        val ids = mutableListOf<String>()
        if (vodId.isNotEmpty()) ids.add(Store.progressId(key, vodId, ep.first))
        val nt = Store.normTitle(vodName)
        if (nt.isNotEmpty()) ids.add(Store.progressId(key, "t:$nt", ep.first))
        return ids
    }
    private fun curProgressId(): String = curProgressIds().firstOrNull() ?: ""
    private fun saveProgress() {
        if (resolving || playingIdx != epIndex) return // 解析中播放器还是旧集
        val c = ctl() ?: return
        val ids = curProgressIds(); if (ids.isEmpty()) return
        try { Store.saveProgressAny(this, ids, c.currentPosition, c.duration) } catch (e: Exception) { }
    }
    private fun onEnded() {
        if (endedHandled) return
        endedHandled = true
        Store.clearProgressAny(this, curProgressIds())
        if (key.isEmpty()) return // 直播流结束不自动换台
        when (playMode) {
            "loop_one" -> { // 🔂重播:单集循环,不走下一集
                Toast.makeText(this, "重播这一集", Toast.LENGTH_SHORT).show()
                if (epIndex in episodes.indices)
                    resolveAndPlay(epIndex, 0L, resumeSaved = false)
                else { endedHandled = false; ctl()?.seekTo(0L); ctl()?.play() }
            }
            "loop_all" -> { // 🔁循环:下一集,末集回第1集;单集直播切下一位,末位回第一位
                if (liveStreamer && siblings.size > 1) {
                    endedHandled = false
                    switchSibling(if (siblingIndex + 1 < siblings.size) 1
                        else -siblingIndex)
                } else if (episodes.isEmpty()) {
                    endedHandled = false; ctl()?.seekTo(0L); ctl()?.play()
                } else if (epIndex + 1 < episodes.size) {
                    Toast.makeText(this, "自动播放下一集", Toast.LENGTH_SHORT).show()
                    resolveAndPlay(epIndex + 1, 0L, resumeSaved = false)
                } else {
                    Toast.makeText(this, "循环播放:回到第1集", Toast.LENGTH_SHORT).show()
                    resolveAndPlay(0, 0L, resumeSaved = false)
                }
            }
            else -> { // ➡️顺序:下一集,末集停(受设置自动下一集开关管)
                val autoNext = getSharedPreferences("zaier", MODE_PRIVATE)
                    .getBoolean("auto_next", true)
                if (autoNext && liveStreamer &&
                    siblingIndex + 1 < siblings.size) {
                    // 直播类单集播完(主播下播):自动切下一位
                    endedHandled = false
                    Toast.makeText(this, "自动播放下一位", Toast.LENGTH_SHORT).show()
                    switchSibling(1)
                } else if (autoNext && epIndex + 1 < episodes.size) {
                    Toast.makeText(this, "自动播放下一集", Toast.LENGTH_SHORT).show()
                    resolveAndPlay(epIndex + 1, 0L, resumeSaved = false)
                } else {
                    Toast.makeText(this, "已经是最后一集,播放完毕",
                        Toast.LENGTH_SHORT).show()
                    setControls(true)
                }
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable {
        if (ctl()?.isPlaying == true) setControls(false)
    }

    /** 当前内核的统一控制接口。 */
    private fun ctl(): PlayCtl? = when (kernel) {
        "ijk" -> ijk?.let { IjkCtl(it) }
        "mpv" -> if (mpvOn) MpvCtl() else null
        else -> player?.let { ExoCtl(it) }
    }

    private inner class MpvCtl : PlayCtl {
        override val isPlaying get() = try {
            mpv?.getPropertyBoolean("pause") == false &&
                mpv?.getPropertyBoolean("idle-active") != true
        } catch (e: Exception) { false }
        override val duration get() = try {
            ((mpv?.getPropertyDouble("duration") ?: 0.0) * 1000).toLong()
        } catch (e: Exception) { 0L }
        override val currentPosition get() = try {
            ((mpv?.getPropertyDouble("time-pos") ?: 0.0) * 1000).toLong()
        } catch (e: Exception) { 0L }
        override val bufferedPosition get() = try {
            // demuxer-cache-time = 已缓存到的时间点(秒)
            val t = mpv?.getPropertyDouble("demuxer-cache-time") ?: -1.0
            if (t > 0) (t * 1000).toLong() else -1L
        } catch (e: Exception) { -1L }
        override fun play() { try { mpv?.setPropertyBoolean("pause", false) } catch (e: Exception) { } }
        override fun pause() { try { mpv?.setPropertyBoolean("pause", true) } catch (e: Exception) { } }
        override fun seekTo(pos: Long) {
            try { mpv?.command(arrayOf("seek", (pos / 1000.0).toString(), "absolute")) }
            catch (e: Exception) { }
        }
        override fun setPlaybackSpeed(s: Float) {
            try { mpv?.setPropertyDouble("speed", s.toDouble()) } catch (e: Exception) { }
        }
    }

    private class IjkCtl(private val p: IjkMediaPlayer) : PlayCtl {
        override val isPlaying get() = try { p.isPlaying } catch (e: Exception) { false }
        override val duration get() = try { p.duration } catch (e: Exception) { 0L }
        override val currentPosition get() = try { p.currentPosition } catch (e: Exception) { 0L }
        override val bufferedPosition get() = try {
            // IJK 只有缓冲百分比(反射拿,不同版本没有就返回-1不造假)
            val pct = p.javaClass.getMethod("getBufferedPercentage")
                .invoke(p) as? Int ?: -1
            if (pct > 0 && p.duration > 0) p.duration * pct / 100 else -1L
        } catch (e: Exception) { -1L }
        override fun play() { try { p.start() } catch (e: Exception) { } }
        override fun pause() { try { p.pause() } catch (e: Exception) { } }
        override fun seekTo(pos: Long) { try { p.seekTo(pos) } catch (e: Exception) { } }
        override fun setPlaybackSpeed(s: Float) { try { p.setSpeed(s) } catch (e: Exception) { } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (getSharedPreferences("zaier", MODE_PRIVATE).getBoolean("auto_orientation", true)) {
            val vw0 = intent.getIntExtra("vw", 0); val vh0 = intent.getIntExtra("vh", 0)
            landscape = !(vw0 > 0 && vh0 > vw0)
            requestedOrientation = if (landscape)
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        curUrl = intent.getStringExtra("url") ?: ""
        curHeader = intent.getStringExtra("header") ?: "{}"
        curFormat = intent.getStringExtra("format") ?: ""
        vodName = intent.getStringExtra("title") ?: "播放"
        title = vodName
        speed = if (intent.hasExtra("speed")) intent.getFloatExtra("speed", 1f)
            else getSharedPreferences("zaier", MODE_PRIVATE).getFloat("default_speed", 1f)
        key = intent.getStringExtra("key") ?: ""
        apiUrl = intent.getStringExtra("apiUrl") ?: ""
        ext = intent.getStringExtra("ext") ?: ""
        flag = intent.getStringExtra("flag") ?: ""
        vodId = intent.getStringExtra("vodId") ?: ""
        curPic = intent.getStringExtra("pic") ?: ""
        try {
            val arr = JSONArray(intent.getStringExtra("siblings") ?: "[]")
            siblings = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Triple(o.optString("id"), o.optString("name"), o.optString("pic"))
            }
        } catch (e: Exception) { }
        siblingIndex = intent.getIntExtra("siblingIndex", -1)
        liveStreamer = intent.getBooleanExtra("liveStreamer", false)
        if (siblingIndex !in siblings.indices) { siblings = emptyList(); siblingIndex = -1 }
        epIndex = intent.getIntExtra("epIndex", -1)
        try {
            val arr = JSONArray(intent.getStringExtra("episodes") ?: "[]")
            episodes = (0 until arr.length()).map {
                val o = arr.getJSONArray(it); o.optString(0) to o.optString(1)
            }
        } catch (e: Exception) { }
        if (epIndex !in episodes.indices && episodes.isNotEmpty()) epIndex = 0
        curLine = intent.getIntExtra("curLine", 0)
        try {
            val arr = JSONArray(intent.getStringExtra("lines") ?: "[]")
            lines = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val epsArr = o.optJSONArray("eps") ?: JSONArray()
                o.optString("flag") to (0 until epsArr.length()).map { j ->
                    val e = epsArr.getJSONArray(j); e.optString(0) to e.optString(1)
                }
            }
        } catch (e: Exception) { }
        if (lines.isEmpty() && episodes.isNotEmpty()) lines = listOf(flag to episodes)
        if (curLine !in lines.indices) curLine = 0
        danmakuOn = getSharedPreferences("zaier", MODE_PRIVATE)
            .getBoolean("danmaku_on", false)
        showQuality = getSharedPreferences("zaier", MODE_PRIVATE)
            .getBoolean("show_quality", true)
        showClock = getSharedPreferences("zaier", MODE_PRIVATE)
            .getBoolean("show_clock", true)
        playMode = getSharedPreferences("zaier", MODE_PRIVATE)
            .getString("play_mode", null)
            ?: if (getSharedPreferences("zaier", MODE_PRIVATE)
                    .getBoolean("loop_one", false)) "loop_one" else "order"
        ratio = getSharedPreferences("zaier", MODE_PRIVATE)
            .getString("player_ratio", "裁剪") ?: "裁剪"
        kernel = intent.getStringExtra("kernel")
            ?: getSharedPreferences("zaier", MODE_PRIVATE)
            .getString("default_player", "exo") ?: "exo"
        decodeMode = getSharedPreferences("zaier", MODE_PRIVATE)
            .getString("decode_mode", "硬解") ?: "硬解"

        val d = { v: Int -> Ui.dp(this, v) }
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = Ui.playerView(this).apply { useController = false }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        ijkSurface = SurfaceView(this).apply { visibility = View.GONE }
        root.addView(ijkSurface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        ijkSurface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {
                try { ijk?.setSurface(h.surface) } catch (e: Exception) { }
                try { if (mpvOn) mpv?.attachSurface(h.surface) } catch (e: Exception) { }
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) { }
            override fun surfaceDestroyed(h: SurfaceHolder) {
                try { ijk?.setSurface(null) } catch (e: Exception) { }
                try { if (mpvOn) mpv?.detachSurface() } catch (e: Exception) { }
            }
        })
        danmakuLayer = FrameLayout(this).apply {
            visibility = if (danmakuOn) View.VISIBLE else View.GONE
            isClickable = false
        }
        root.addView(danmakuLayer, FrameLayout.LayoutParams(-1, -1))
        // 字幕全都靠底部:翻译字幕贴屏幕最底部(控制层出现时上移避开底栏),
        // 不悬在中间
        voiceSub = TextView(this).apply {
            // 无背景白字描边,字体缩小一点
            textSize = 16f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setBackgroundColor(Color.TRANSPARENT)
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            setPadding(d(16), d(4), d(16), d(4))
            visibility = View.GONE
            isClickable = false
        }
        root.addView(voiceSub, FrameLayout.LayoutParams(-2, -2,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = d(14); leftMargin = d(24); rightMargin = d(24)
        })
        // 视频自带字幕:不用 PlayerView 里跟画面框走的那层(竖屏悬中间),
        // 单独一层贴屏幕最底部,onCues 喂进来
        playerView.subtitleView?.visibility = View.GONE
        cueSub = SubtitleView(this).apply {
            isClickable = false
            setApplyEmbeddedStyles(false)
            setApplyEmbeddedFontSizes(false)
            setBottomPaddingFraction(0.015f)
            setFractionalTextSize(0.042f) // 字体缩小一点
            // 无背景白字描边
            setStyle(CaptionStyleCompat(Color.WHITE, Color.TRANSPARENT,
                Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK, null))
        }
        root.addView(cueSub, FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM))
        VoiceTranslate.onSubtitle = { zh ->
            // 有自带字幕轨在翻时语音字幕让位,免得两条轮着闪
            if (!(zh.isNotEmpty() &&
                System.currentTimeMillis() - lastCueAt < 5000)) showTransSub(zh)
        }
        startBurnedSubOcr() // 烧死字幕:截画面底部OCR翻译(开关开时才跑)
        VoiceTranslate.onStatus = { s ->
            Toast.makeText(this, s, Toast.LENGTH_LONG).show()
        }
        if (VoiceTranslate.isOn(this)) VoiceTranslate.start(this)
        if (VoiceTranslate.isSubOn(this)) VoiceTranslate.prepareModels(this)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyRatio()
        }

        // 顶部:返回 + 片名集名 + 横竖屏
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x99000000.toInt())
            setPadding(d(2), d(2), d(2), d(2))
        }
        topBar.addView(menuText("‹返回", 13f).apply {
            setPadding(d(4), d(8), d(2), d(8))
            maxLines = 1
            setOnClickListener { finish() }
        })
        // 剧名+集数跑马灯滚动,长了自动滚,不占满顶栏
        titleView = TextView(this).apply {
            textSize = 14f; setTextColor(Color.WHITE); maxLines = 1
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isFocusable = true; isFocusableInTouchMode = true
            maxWidth = d(210)
            minWidth = 0
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(d(4), 0, d(2), 0)
            }
        }
        topBar.addView(titleView)
        fun topIcon(kind: Int, desc: String, click: () -> Unit): ImageView =
            ImageView(this).apply {
                setImageDrawable(PlayIcons.drawable(this@PlayerActivity, kind, 21, false))
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = desc
                setPadding(d(7), d(8), d(7), d(8))
                layoutParams = LinearLayout.LayoutParams(d(36), d(40))
                setOnClickListener { click(); poke() }
            }
        // 顺序:投屏 -> 下载 -> 视频数据 -> 横竖屏 -> 调节滑杆菜单
        topBar.addView(topIcon(PlayIcons.CAST, "投屏") { doCast() })
        topBar.addView(topIcon(PlayIcons.DOWNLOAD, "下载") { doDownload() })
        topBar.addView(topIcon(PlayIcons.INFO, "视频数据") { showVideoInfo() })
        rotateBtn = menuText("竖屏", 12f).apply { setPadding(d(3), d(8), d(3), d(8)); maxLines = 1 }.apply {
            setOnClickListener {
                manualOrientation = true
                landscape = !landscape
                requestedOrientation = if (landscape)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                text = Ui.t(this@PlayerActivity, if (landscape) "竖屏" else "横屏")
                poke()
            }
        }
        topBar.addView(rotateBtn)
        // 菜单图标:调节滑杆(原三点),功能不变
        topBar.addView(topIcon(PlayIcons.SLIDERS, "菜单") { showMenu() })
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        // 左上角画质(真分辨率):在顶栏下方,不挡返回和剧名
        resLabel = TextView(this).apply {
            textSize = 12f; setTextColor(Color.WHITE)
            setBackgroundColor(0x66000000)
            setPadding(d(8), d(3), d(8), d(3))
            visibility = View.GONE
            isClickable = false
        }
        root.addView(resLabel, FrameLayout.LayoutParams(-2, -2,
            Gravity.TOP or Gravity.START).apply {
            leftMargin = d(10); topMargin = d(10)
        })
        // 控制层在时画质往下拉避开顶栏,藏起来回左上角(顺滑移动不跳)
        resLabel.translationY = Ui.dp(this, 42).toFloat()
        updateQuality(intent.getIntExtra("vw", 0), intent.getIntExtra("vh", 0))
        // 右上角当前时间:和画质同款样子/让位,开关在画质键面板里
        clockLabel = TextView(this).apply {
            textSize = 12f; setTextColor(Color.WHITE)
            setBackgroundColor(0x66000000)
            setPadding(d(8), d(3), d(8), d(3))
            visibility = View.GONE
            isClickable = false
        }
        root.addView(clockLabel, FrameLayout.LayoutParams(-2, -2,
            Gravity.TOP or Gravity.END).apply {
            rightMargin = d(10); topMargin = d(10)
        })
        clockLabel.translationY = Ui.dp(this, 42).toFloat()
        updateClock()
        // 画质下面帧数/缓存/网速+右上角时间每秒刷新(onDestroy 清 handler 自动停)
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                if (showQuality) updateQuality(0, 0)
                updateClock()
                handler.postDelayed(this, 1000)
            }
        }, 1000)

        // 中间:上一集 / 播放暂停 / 下一集 大圆按钮
        centerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        prevBtn = circleBtn(PlayIcons.PREV, 44).apply {
            setOnClickListener {
                // 单集(直播类):上下键切上一位/下一位主播;多集照旧上下集
                if (liveStreamer && siblings.size > 1) switchSibling(-1)
                else switchEp(epIndex - 1)
            }
        }
        playBtn = circleBtn(PlayIcons.PAUSE, 44).apply {
            setOnClickListener {
                val p = ctl() ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else p.play()
                refreshPlayBtn(); poke()
            }
        }
        nextBtn = circleBtn(PlayIcons.NEXT, 44).apply {
            setOnClickListener {
                if (liveStreamer && siblings.size > 1) switchSibling(1)
                else switchEp(epIndex + 1)
            }
        }
        centerRow.addView(prevBtn)
        centerRow.addView(playBtn, LinearLayout.LayoutParams(-2, -2).apply {
            setMargins(d(28), 0, d(28), 0)
        })
        centerRow.addView(nextBtn)
        root.addView(centerRow, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        // 下一位名字(单集直播类才出):在中央三按钮下方,点它直接换人
        nextSibLabel = TextView(this).apply {
            textSize = 14f; setTextColor(Color.WHITE); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setBackgroundColor(0x66000000)
            setPadding(d(14), d(6), d(14), d(6))
            visibility = View.GONE
            setOnClickListener { switchSibling(1); poke() }
        }
        root.addView(nextSibLabel, FrameLayout.LayoutParams(-2, -2,
            Gravity.CENTER).apply { topMargin = d(92) })

        // 底部:进度条(PlayerBar 拉满整行) + 菜单行
        bottomBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bottomBox.addView(PlayerBar(this, { ctl() }, speed, false, seekOnly = true))
        val menuRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0x66000000)
            setPadding(d(6), d(1), d(6), d(3))
        }
        fun menu(label: String, w: Float = 1f, click: () -> Unit): TextView =
            menuText(Ui.t(this@PlayerActivity, label), 12f).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(d(2), d(5), d(2), d(6))
                layoutParams = LinearLayout.LayoutParams(0, -2, w)
                setOnClickListener { click(); poke() }
            }
        menuRow.addView(menu("选集") { togglePanel("ep") })
        // 画质键点开面板:里面画质显示/时间显示开关+线路/画质轨
        qualityBtn = menu("画质", 1.05f) { togglePanel("quality") }
        menuRow.addView(qualityBtn)
        kernelMenuBtn = menu("内核${kernel.uppercase()}", 1.25f) { togglePanel("kernel") }
        menuRow.addView(kernelMenuBtn)
        decodeMenuBtn = menu("解码$decodeMode", 1.05f) { togglePanel("decode") }
        menuRow.addView(decodeMenuBtn)
        speedMenuBtn = menu("倍速${speedLabel(speed)}", 1.05f) { togglePanel("speed") }
        menuRow.addView(speedMenuBtn)
        ratioMenuBtn = menu("画幅$ratio", 1.05f) { togglePanel("ratio") }
        menuRow.addView(ratioMenuBtn)
        // 翻译键:点开选语音翻译/字幕翻译/关闭全部
        translateBtn = menu(translateLabel(), 1.05f) { togglePanel("translate") }
        menuRow.addView(translateBtn)
        // 锁定前面:收藏当前剧 / 循环↔顺序切换,图标位窄一点给文字项让宽
        favMenuBtn = menu(if (Store.isFav(this, key, vodId)) "★" else "☆", 0.7f) {
            toggleFav()
        }.apply { textSize = 15f }
        menuRow.addView(favMenuBtn)
        // 三模式折叠一个图标:点一下顺序➡️→循环🔁→重播🔂→顺序,图标提示跟着变
        loopMenuBtn = menu(playModeIcon(), 0.7f) {
            playMode = when (playMode) {
                "order" -> "loop_all"
                "loop_all" -> "loop_one"
                else -> "order"
            }
            getSharedPreferences("zaier", MODE_PRIVATE).edit()
                .putString("play_mode", playMode).apply()
            loopMenuBtn.text = playModeIcon()
            Toast.makeText(this, when (playMode) {
                "loop_all" -> "🔁 循环播放:播完下一集,最后一集回第1集"
                "loop_one" -> "🔂 重播:播完重播这一集"
                else -> "➡️ 顺序播放:播完自动下一集,最后一集停"
            }, Toast.LENGTH_SHORT).show()
        }.apply { textSize = 14f }
        menuRow.addView(loopMenuBtn)
        // 原「刷新」位换锁定:🔓点按进🔒沉浸锁定(解锁键是右下角浮动🔒)
        menuRow.addView(menu("🔓", 0.7f) { setLocked(true) }
            .apply { textSize = 14f })
        bottomBox.addView(menuRow)
        root.addView(bottomBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        // 选集/倍速/画幅/清晰度面板(底部上方弹出)
        panel = FrameLayout(this).apply {
            setBackgroundColor(0xCC111111.toInt())
            visibility = View.GONE
        }
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            bottomMargin = d(96)
        })

        // 控制层让出状态栏/导航栏/刘海,视频本身保持全屏。
        // 横屏时导航栏在左右一侧,只让上下会把顶栏竖屏/⋮和底部收藏/模式/锁定挤出屏幕,
        // 左右 inset 必须一起让,图标才全部可见可点。
        root.setOnApplyWindowInsetsListener { _, insets ->
            var top = 0; var bottom = 0; var left = 0; var right = 0
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                val cut = insets.getInsets(android.view.WindowInsets.Type.displayCutout())
                top = maxOf(bars.top, cut.top); bottom = maxOf(bars.bottom, cut.bottom)
                left = maxOf(bars.left, cut.left); right = maxOf(bars.right, cut.right)
            } else {
                @Suppress("DEPRECATION") top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION") bottom = insets.systemWindowInsetBottom
                @Suppress("DEPRECATION") left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION") right = insets.systemWindowInsetRight
            }
            topBar.setPadding(d(6) + left, d(4) + top, d(6) + right, d(4))
            if (::resLabel.isInitialized) {
                (resLabel.layoutParams as FrameLayout.LayoutParams).apply {
                    leftMargin = d(10) + left; topMargin = d(10) + top
                }
                resLabel.requestLayout()
            }
            if (::clockLabel.isInitialized) {
                (clockLabel.layoutParams as FrameLayout.LayoutParams).apply {
                    rightMargin = d(10) + right; topMargin = d(10) + top
                }
                clockLabel.requestLayout()
            }
            bottomBox.setPadding(left, 0, right, bottom)
            (panel.layoutParams as FrameLayout.LayoutParams).apply {
                bottomMargin = d(96) + bottom; leftMargin = left; rightMargin = right
            }
            panel.requestLayout()
            if (::lockBtn.isInitialized) {
                (lockBtn.layoutParams as FrameLayout.LayoutParams).apply {
                    rightMargin = d(16) + right; bottomMargin = d(28) + bottom
                }
                lockBtn.requestLayout()
            }
            insets
        }
        hint = TextView(this).apply {
            // 爸爸定版:快进/滑屏快进提示去掉底色,只留图标文字(加描边影看得清)
            setTextColor(Color.WHITE); textSize = 20f
            setShadowLayer(6f, 0f, 2f, 0xCC000000.toInt())
            setPadding(d(12), d(6), d(12), d(6))
            visibility = View.GONE
        }
        root.addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        centerIcon = ImageView(this).apply { visibility = View.GONE }
        root.addView(centerIcon, FrameLayout.LayoutParams(d(60), d(60), Gravity.CENTER))
        // 🔒锁定后唯一留下的键:右下角半透明圆底,点按解锁;未锁时隐藏
        lockBtn = TextView(this).apply {
            text = "🔒"; textSize = 20f; gravity = Gravity.CENTER
            background = Ui.round(0x66000000, 24, this@PlayerActivity)
            visibility = View.GONE
            setOnClickListener { setLocked(false) }
        }
        root.addView(lockBtn, FrameLayout.LayoutParams(d(48), d(48),
            Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = d(16); bottomMargin = d(28)
        })
        setContentView(root)

        // 点屏幕呼出/隐藏控制层;左右滑动快进/快退
        // 注意:onDown 和 OnTouchListener 必须返回 true 消费事件,
        // 否则 ACTION_DOWN 不被消费后,后续 MOVE/UP 不再发给本 View,
        // 单击(onSingleTapUp)永远触发不了,控制层点不出来。
        val gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                seekStartPos = ctl()?.currentPosition ?: 0L
                seekTarget = -1L
                gestureMode = ""
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                startVolFrac = if (maxVol > 0)
                    am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol else 0f
                val cur = window.attributes.screenBrightness
                startBrightness = if (cur >= 0f) cur else try {
                    Settings.System.getInt(contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS) / 255f
                } catch (ex: Exception) { 0.5f }
                return true
            }
            // 用 onSingleTapConfirmed 而非 onSingleTapUp:系统等双击超时确认是单击才触发,
            // 双击时不会先闪一下控制层;代价是单击显隐延迟约 300ms,可接受。
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) return true // 🔒锁定:单击禁用,不出控制层
                // 点一下出现,再点一下消失
                setControls(!controlsShown)
                if (controlsShown) poke()
                else handler.removeCallbacks(hideRunnable)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                // 双击暂停,再双击播放;中央大图标提示,不动控制层显隐
                if (locked) return true // 🔒锁定:双击禁用
                if (longPressing || gestureMode.isNotEmpty()) return true
                val c = ctl() ?: return true
                val kind = if (c.isPlaying) { c.pause(); PlayIcons.PAUSE }
                    else { c.play(); if (controlsShown) poke(); PlayIcons.PLAY }
                showCenterIcon(kind)
                refreshPlayBtn()
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                // 长按倍速快进,松手恢复;触发后不再走单击;已在滑动调音量/亮度/快进时不触发
                if (gestureMode.isNotEmpty()) return
                val exo = ctl() ?: return
                longPressing = true
                val lp = getSharedPreferences("zaier", MODE_PRIVATE).getFloat("longpress_speed", 3f)
                val fast = maxOf(lp, speed)
                exo.setPlaybackSpeed(fast)
                showHint("${speedLabel(fast)} 快进中", top = true)
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent,
                                  distanceX: Float, distanceY: Float): Boolean {
                if (locked) return false // 🔒锁定:滑动(快进/音量/亮度)禁用,长按倍速保留
                if (e1 == null || longPressing) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                // 首次滑动按方向锁定模式,之后整段手势不切换,避免横纵打架
                if (gestureMode.isEmpty()) {
                    gestureMode = when {
                        abs(dx) >= abs(dy) * 1.5f -> "seek"
                        abs(dy) >= abs(dx) * 1.5f ->
                            // 按起始点左右半屏分:右音量,左亮度(rawX 与屏幕宽比)
                            if (e1.rawX >= resources.displayMetrics.widthPixels / 2f)
                                "volume" else "brightness"
                        else -> return false // 斜滑未定,等方向明确
                    }
                }
                // 纵滑:上滑增大,滑满屏高约走满量程
                val fracDelta = if (root.height > 0) -dy / root.height else 0f
                when (gestureMode) {
                    "volume" -> {
                        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        if (maxVol <= 0) return false
                        val frac = (startVolFrac + fracDelta).coerceIn(0f, 1f)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC,
                            Math.round(frac * maxVol), 0)
                        showHint("🔊 音量 ${(frac * 100).toInt()}%")
                        return true
                    }
                    "brightness" -> {
                        val v = (startBrightness + fracDelta).coerceIn(0.01f, 1f)
                        val lp = window.attributes
                        lp.screenBrightness = v
                        window.attributes = lp
                        showHint("☀️ 亮度 ${(v * 100).toInt()}%")
                        return true
                    }
                    else -> { // seek 横滑快进/快退
                        val exo = ctl() ?: return false
                        val dur = exo.duration
                        if (dur <= 0) return false
                        val delta = (dx / root.width * 180_000).toLong()
                        seekTarget = (seekStartPos + delta).coerceIn(0L, dur)
                        showHint("${if (delta >= 0) "⏩" else "⏪"} " +
                            "${PlayerBar.fmt(seekTarget)} / ${PlayerBar.fmt(dur)}  " +
                            "${if (delta >= 0) "+" else ""}${delta / 1000}s")
                        return true
                    }
                }
            }
        })
        val touchListener = View.OnTouchListener { _, ev ->
            gesture.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) {
                if (longPressing) {
                    longPressing = false
                    ctl()?.setPlaybackSpeed(speed)
                    hideHint()
                } else if (seekTarget >= 0) {
                    ctl()?.seekTo(seekTarget)
                    seekTarget = -1L
                    hideHint(600)
                } else if (gestureMode == "volume" || gestureMode == "brightness") {
                    hideHint(600)
                } else if (System.currentTimeMillis() < doubleTapHintUntil) {
                    // 双击提示还没到时,别在抬手时藏掉,交给双击的延时任务收
                } else {
                    hideHint()
                }
                gestureMode = ""
            }
            true // 必须消费,否则抬起事件到不了,单击失效
        }
        playerView.setOnTouchListener(touchListener)
        ijkSurface.setOnTouchListener(touchListener)
        // 9:16 等模式下播放区外的黑边也要能点出控制层
        root.setOnTouchListener(touchListener)
        // 控制层本身挡住触摸,点按钮/面板时不误触发显隐切换
        topBar.isClickable = true
        bottomBox.isClickable = true
        panel.isClickable = true

        updateTitle()
        refreshEpBtns()
        val initPos = intent.getLongExtra("pos", 0L).let {
            if (it > 0) it else Store.loadProgressAny(this, curProgressIds())
        }
        startPlay(curUrl, curHeader, initPos)
        handler.postDelayed(saveRunnable, 5000)
        poke()
    }

    private fun menuText(text: String, size: Float): TextView = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(Color.WHITE)
        setPadding(Ui.dp(this@PlayerActivity, 12), Ui.dp(this@PlayerActivity, 6),
            Ui.dp(this@PlayerActivity, 12), Ui.dp(this@PlayerActivity, 6))
    }

    /** 中央三键:只留图标不要圆背景;触摸区比图标大一圈好点。 */
    private fun circleBtn(kind: Int, sizeDp: Int): ImageView {
        val s = Ui.dp(this, sizeDp + 12)
        return ImageView(this).apply {
            setImageDrawable(PlayIcons.drawable(this@PlayerActivity, kind, sizeDp, false))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(Ui.dp(this@PlayerActivity, 6), Ui.dp(this@PlayerActivity, 6),
                Ui.dp(this@PlayerActivity, 6), Ui.dp(this@PlayerActivity, 6))
            layoutParams = LinearLayout.LayoutParams(s, s)
        }
    }

    private fun speedLabel(s: Float): String =
        (if (s % 1f == 0f) s.toInt().toString() else s.toString()) + "x"

    private fun updateTitle() {
        val epName = episodes.getOrNull(epIndex)?.first?.let { Ui.epShort(it, epIndex, episodes.size) } ?: ""
        titleView.text = if (epName.isNotEmpty()) "$vodName · $epName" else vodName
        titleView.isSelected = true // 跑马灯滚动
    }

    private fun refreshPlayBtn() {
        if (kernel == "mpv") updateQuality(mpvVideoW(), mpvVideoH())
        playBtn.setImageDrawable(PlayIcons.drawable(this, if (ctl()?.isPlaying == true) PlayIcons.PAUSE else PlayIcons.PLAY, 44, false))
    }

    private fun refreshEpBtns() {
        if (liveStreamer && siblings.size > 1) {
            // 单集直播类:上下键是换主播,淡显按主播位置算
            prevBtn.alpha = if (siblingIndex > 0) 1f else 0.55f
            nextBtn.alpha = if (siblingIndex in 0 until siblings.size - 1) 1f else 0.55f
        } else {
            prevBtn.alpha = if (epIndex > 0) 1f else 0.55f // 第一集上一集淡一点但别太淡
            nextBtn.alpha = if (epIndex in 0 until episodes.size - 1) 1f else 0.55f
        }
        refreshNextSibLabel()
        // 选集面板开着时同步高亮
        if (::panel.isInitialized && panelKind == "ep" && panel.visibility == View.VISIBLE) {
            panelKind = ""; togglePanel("ep")
        }
    }

    private fun playModeIcon(): String = when (playMode) {
        "loop_all" -> "🔁"
        "loop_one" -> "🔂"
        else -> "➡️"
    }

    /** ☆/★收藏当前剧:已收藏再点取消。 */
    private fun toggleFav() {
        if (key.isEmpty() || vodId.isEmpty()) {
            Toast.makeText(this, "当前播放不能收藏", Toast.LENGTH_SHORT).show()
            return
        }
        if (Store.isFav(this, key, vodId)) {
            Store.removeFav(this, key, vodId)
            favMenuBtn.text = "☆"
            Toast.makeText(this, "已取消收藏", Toast.LENGTH_SHORT).show()
        } else {
            Store.addFav(this, Store.item(key, vodId, vodName,
                curPic,
                intent.getStringExtra("siteName") ?: "", apiUrl, ext))
            favMenuBtn.text = "★"
            Toast.makeText(this, "已收藏", Toast.LENGTH_SHORT).show()
        }
    }

    /** 🔓/🔒锁定切换:锁定时藏控制层+系统栏,只留右下角🔒;解锁恢复控制层。 */
    private fun setLocked(on: Boolean) {
        locked = on
        if (::lockBtn.isInitialized) lockBtn.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            handler.removeCallbacks(hideRunnable)
            setControls(false)
            showHint("🔒 已锁定,长按快进可用,点🔒解锁", top = true)
            hideHint(1500)
        } else {
            hideHint()
            setControls(true)
            poke()
        }
    }

    private fun setControls(showIn: Boolean) {
        val show = showIn && !locked // 🔒锁定时谁都不许把控制层顶出来
        controlsShown = show
        val v = if (show) View.VISIBLE else View.GONE
        topBar.visibility = v; bottomBox.visibility = v
        // 字幕贴最底部;控制层出现时上移避开底栏,藏起来落回最底部
        if (::voiceSub.isInitialized && ::cueSub.isInitialized) {
            val lift = if (show)
                -((bottomBox.height.takeIf { it > 0 } ?: Ui.dp(this, 96)) +
                    Ui.dp(this, 6)).toFloat() else 0f
            voiceSub.animate().translationY(lift).setDuration(250)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
            cueSub.animate().translationY(lift).setDuration(250)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }
        if (::resLabel.isInitialized) {
            resLabel.animate()
                .translationY(if (show) Ui.dp(this, 42).toFloat() else 0f)
                .setDuration(250)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }
        if (::clockLabel.isInitialized) {
            clockLabel.animate()
                .translationY(if (show) Ui.dp(this, 42).toFloat() else 0f)
                .setDuration(250)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }
        // 中央提示显示中时三按钮保持让位,提示结束自动恢复
        centerRow.visibility = when {
            !show -> View.GONE
            centerHintActive -> View.INVISIBLE
            else -> View.VISIBLE
        }
        refreshNextSibLabel()
        if (!show) { panel.visibility = View.GONE; panelKind = "" }
        if (show) refreshPlayBtn()
        setSystemBars(false) // 爸爸定版:点播全屏也不显示手机图标,控制层出现同样隐藏
    }

    /** 沉浸式:隐藏手机状态栏+导航按键;控制层出现也不显示手机图标。 */
    private fun setSystemBars(show: Boolean) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val controller = window.insetsController ?: return
                if (show) {
                    controller.show(android.view.WindowInsets.Type.systemBars())
                } else {
                    controller.systemBarsBehavior =
                        android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(android.view.WindowInsets.Type.systemBars())
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = if (show)
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                else
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
        } catch (e: Exception) { }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 弹窗/切后台回来后,若控制层是隐藏的,系统栏保持隐藏
        if (hasFocus) setSystemBars(false)
    }

    /** 有操作就重置自动隐藏计时(4秒)。 */
    private fun poke() {
        handler.removeCallbacks(hideRunnable)
        if (!locked) handler.postDelayed(hideRunnable, 4000)
    }

    private fun togglePanel(kind: String) {
        if (panelKind == kind && panel.visibility == View.VISIBLE) {
            panel.visibility = View.GONE; panelKind = ""; return
        }
        panelKind = kind
        panel.removeAllViews()
        val d = { v: Int -> Ui.dp(this, v) }
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(d(14), d(12), d(14), d(12))
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun addChip(label: String, selected: Boolean, click: () -> Unit) {
            val btn = Ui.chip(this, label, selected)
            btn.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, d(10), 0)
            }
            btn.setOnClickListener { click(); poke() }
            row.addView(btn)
        }
        when (kind) {
            "ep" -> {
                if (episodes.isEmpty()) {
                    row.addView(Ui.label(this, "没有选集数据", 15f))
                } else episodes.forEachIndexed { idx, ep ->
                    addChip(Ui.epShort(ep.first, idx, episodes.size), idx == epIndex) {
                        panel.visibility = View.GONE; panelKind = ""
                        switchEp(idx)
                    }
                }
            }
            "kernel" -> {
                listOf("exo" to "EXO", "ijk" to "IJK", "mpv" to "MPV").forEach { (k, label) ->
                    addChip(label, k == kernel) {
                        panel.visibility = View.GONE; panelKind = ""
                        switchKernel(k)
                    }
                }
                addChip("${kernel.uppercase()}参数", false) {
                    panelKind = ""; togglePanel("exo")
                }
            }
            "decode" -> listOf("硬解", "软解").forEach { m ->
                addChip(m, m == decodeMode) {
                    panel.visibility = View.GONE; panelKind = ""
                    switchDecode(m)
                }
            }
            "speed" -> floatArrayOf(0.5f, 1f, 1.25f, 1.5f, 2f, 3f, 5f).forEach { s ->
                addChip(speedLabel(s), s == speed) {
                    speed = s
                    ctl()?.setPlaybackSpeed(s)
                    speedMenuBtn.text = Ui.t(this, "倍速${speedLabel(s)}")
                    panel.visibility = View.GONE; panelKind = ""
                }
            }
            "translate" -> {
                addChip("语音翻译·" + if (VoiceTranslate.isOn(this)) "开" else "关",
                    VoiceTranslate.isOn(this)) {
                    setVoice(!VoiceTranslate.isOn(this@PlayerActivity))
                    refreshTranslateBtn()
                    panelKind = ""; togglePanel("translate")
                }
                addChip("字幕翻译·" + if (VoiceTranslate.isSubOn(this)) "开" else "关",
                    VoiceTranslate.isSubOn(this)) {
                    setSub(!VoiceTranslate.isSubOn(this@PlayerActivity))
                    refreshTranslateBtn()
                    panelKind = ""; togglePanel("translate")
                }
                addChip("关闭全部", false) {
                    if (VoiceTranslate.isOn(this@PlayerActivity)) setVoice(false)
                    if (VoiceTranslate.isSubOn(this@PlayerActivity)) setSub(false)
                    refreshTranslateBtn()
                    panel.visibility = View.GONE; panelKind = ""
                }
            }
            "ratio" -> PlayerMenu.RATIOS.forEach { r ->
                addChip(r, r == ratio) {
                    ratio = r
                    getSharedPreferences("zaier", MODE_PRIVATE).edit()
                        .putString("player_ratio", r).apply()
                    ratioMenuBtn.text = Ui.t(this, "画幅$r")
                    applyRatio()
                    panel.visibility = View.GONE; panelKind = ""
                }
            }
        }
        if (kind == "exo") {
            panel.addView(when (kernel) { "ijk" -> ijkInfoView(); "mpv" -> mpvInfoView(); else -> exoInfoView() })
        } else if (kind == "quality") {
            panel.addView(qualityView())
        } else {
            scroll.addView(row)
            panel.addView(scroll)
        }
        panel.visibility = View.VISIBLE
    }

    /** EXO 播放信息:内核/解码/视频音频参数。 */
    private fun exoInfoView(): View {
        val d = { v: Int -> Ui.dp(this, v) }
        val vf = player?.videoFormat
        val af = player?.audioFormat
        fun decodeType(name: String): String = when {
            name.isEmpty() -> "未知"
            name.startsWith("OMX.google") || name.startsWith("c2.android") -> "软解"
            name.startsWith("OMX.") || name.startsWith("c2.") -> "硬解"
            else -> "未知"
        }
        fun codec(codecs: String?, mime: String?): String {
            val c = (codecs ?: "").lowercase()
            return when {
                c.startsWith("avc") || c.startsWith("h264") -> "H.264"
                c.startsWith("hev") || c.startsWith("hvc") || c.startsWith("h265") -> "H.265"
                c.startsWith("av01") -> "AV1"
                c.startsWith("vp9") || c.startsWith("vp09") -> "VP9"
                c.startsWith("mp4a") -> "AAC"
                c.isNotEmpty() -> codecs!!
                else -> mime ?: "未知"
            }
        }
        fun bitrate(b: Int): String = if (b > 0) "%.2f Mbps".format(b / 1_000_000f) else "未知"
        val lines = mutableListOf<String>()
        lines.add("内核: ExoPlayer (Media3 ${MediaLibraryInfo.VERSION})")
        if (vf != null) {
            lines.add("视频: ${vf.width}×${vf.height}" +
                (if (vf.frameRate > 0) "  ${"%.0f".format(vf.frameRate)}fps" else "") +
                "  ${codec(vf.codecs, vf.sampleMimeType)}  ${bitrate(vf.bitrate)}")
        } else lines.add("视频: 未知")
        lines.add("视频解码: ${decodeType(videoDecoder)}" +
            (if (videoDecoder.isNotEmpty()) " ($videoDecoder)" else ""))
        if (af != null) {
            lines.add("音频: ${codec(af.codecs, af.sampleMimeType)}" +
                (if (af.channelCount > 0) "  ${af.channelCount}声道" else "") +
                (if (af.sampleRate > 0) "  ${af.sampleRate}Hz" else "") +
                "  ${bitrate(af.bitrate)}")
        } else lines.add("音频: 未知")
        lines.add("音频解码: ${decodeType(audioDecoder)}" +
            (if (audioDecoder.isNotEmpty()) " ($audioDecoder)" else ""))
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(12), d(16), d(12))
        }
        lines.forEach { line ->
            box.addView(TextView(this).apply {
                text = line; textSize = 15f; setTextColor(Color.WHITE)
                setPadding(0, d(3), 0, d(3))
            })
        }
        box.addView(Ui.chip(this, "关闭", false).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(8) }
            setOnClickListener { panel.visibility = View.GONE; panelKind = ""; poke() }
        })
        return box
    }

    /** 画幅:16:9/9:16/4:3 居中定框 / 原屏 FIT / 裁剪 ZOOM / 铺满 FILL。 */
    private fun fixedFrame(): Pair<Int, Int>? = when (ratio) {
        "16:9" -> 16 to 9; "9:16" -> 9 to 16; "4:3" -> 4 to 3; else -> null
    }
    private fun applyRatio() {
        if (!::playerView.isInitialized) return
        layoutIjk()
        when (ratio) {
            "原屏" -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                playerView.layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
            }
            "铺满" -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                playerView.layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
            }
            "16:9", "9:16", "4:3" -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                val rw = root.width; val rh = root.height
                val f = fixedFrame()
                if (rw > 0 && rh > 0 && f != null) {
                    var w = rw; var h = rw * f.second / f.first
                    if (h > rh) { h = rh; w = rh * f.first / f.second }
                    val cur = playerView.layoutParams
                    if (cur.width != w || cur.height != h)
                        playerView.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
                }
            }
            else -> { // 裁剪
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                playerView.layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
            }
        }
    }

    /** IJK Surface 按画幅定框:定框比例/原屏 FIT、裁剪 ZOOM、铺满 FILL。 */
    private fun layoutIjk() {
        if (!::ijkSurface.isInitialized || (kernel != "ijk" && kernel != "mpv")) return
        val rw = root.width; val rh = root.height
        if (rw <= 0 || rh <= 0) return
        var w = rw; var h = rh
        val vw = if (kernel == "mpv") mpvVideoW() else ijkVideoW
        val vh = if (kernel == "mpv") mpvVideoH() else ijkVideoH
        when (ratio) {
            "铺满" -> { }
            "16:9", "9:16", "4:3" -> {
                val f = fixedFrame()!!
                w = rw; h = rw * f.second / f.first
                if (h > rh) { h = rh; w = rh * f.first / f.second }
            }
            else -> if (vw > 0 && vh > 0) {
                val zoom = ratio == "裁剪"
                val scale = if (zoom) maxOf(rw.toFloat() / vw, rh.toFloat() / vh)
                    else minOf(rw.toFloat() / vw, rh.toFloat() / vh)
                w = (vw * scale).toInt(); h = (vh * scale).toInt()
            }
        }
        val cur = ijkSurface.layoutParams
        if (cur.width != w || cur.height != h)
            ijkSurface.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
    }

    /** 硬解/软解切换:记住设置,当前集保进度重开。 */
    private fun switchDecode(m: String) {
        if (m == decodeMode) return
        decodeMode = m
        getSharedPreferences("zaier", MODE_PRIVATE).edit()
            .putString("decode_mode", m).apply()
        decodeMenuBtn.text = Ui.t(this, "解码$m")
        Toast.makeText(this, "已切换到$m", Toast.LENGTH_SHORT).show()
        if (curUrl.isNotEmpty()) startPlay(curUrl, curHeader, ctl()?.currentPosition ?: 0L)
    }

    /** EXO 解码器偏好:硬解优先厂商解码器,软解优先系统软件解码器,另一类兜底。 */
    private fun codecSelector(): MediaCodecSelector = MediaCodecSelector { mime, secure, tunnel ->
        val infos = MediaCodecUtil.getDecoderInfos(mime, secure, tunnel)
        val soft = infos.filter {
            it.name.startsWith("OMX.google") || it.name.startsWith("c2.android")
        }
        val hard = infos.filter { it !in soft }
        if (decodeMode == "软解") soft + hard else hard + soft
    }

    private fun switchKernel(k: String) {
        if (k == kernel) return
        val pos = ctl()?.currentPosition ?: 0L
        kernel = k
        getSharedPreferences("zaier", MODE_PRIVATE).edit()
            .putString("default_player", k).apply()
        kernelMenuBtn.text = Ui.t(this, "内核${k.uppercase()}")
        Toast.makeText(this, "已切换到 ${k.uppercase()} 内核", Toast.LENGTH_SHORT).show()
        if (curUrl.isNotEmpty()) startPlay(curUrl, curHeader, pos)
    }

    /** IJK 播放信息:内核/解码/视频音频参数(同 EXO 面板样式)。 */
    private fun ijkInfoView(): View {
        val d = { v: Int -> Ui.dp(this, v) }
        val p = ijk
        val lines = mutableListOf<String>()
        lines.add("内核: IJKPlayer (FFmpeg)")
        if (p == null) {
            lines.add("未在播放")
        } else {
            val vw = try { p.videoWidth } catch (e: Exception) { 0 }
            val vh = try { p.videoHeight } catch (e: Exception) { 0 }
            val fps = try { p.videoOutputFramesPerSecond } catch (e: Exception) { 0f }
            val br = try { p.bitRate } catch (e: Exception) { 0L }
            var vCodec = ""; var aCodec = ""; var aRate = ""; var aCh = ""
            try {
                p.trackInfo?.forEach { t ->
                    val f = t.format
                    val name = f?.getString("codec_name") ?: ""
                    when (t.trackType) {
                        ITrackInfo.MEDIA_TRACK_TYPE_VIDEO -> vCodec = name
                        ITrackInfo.MEDIA_TRACK_TYPE_AUDIO -> {
                            aCodec = name
                            aRate = f?.getString("sample_rate") ?: ""
                            aCh = f?.getString("channel_layout") ?: ""
                        }
                    }
                }
            } catch (e: Exception) { }
            lines.add("视频: ${vw}×${vh}" +
                (if (fps > 0) "  ${"%.0f".format(fps)}fps" else "") +
                (if (vCodec.isNotEmpty()) "  $vCodec" else "") +
                (if (br > 0) "  ${"%.2f Mbps".format(br / 1_000_000f)}" else ""))
            lines.add(if (decodeMode == "软解") "视频解码: 软解 (FFmpeg)"
                else "视频解码: 硬解 (MediaCodec,失败自动软解)")
            lines.add("音频: " + (if (aCodec.isNotEmpty()) aCodec else "未知") +
                (if (aCh.isNotEmpty()) "  $aCh" else "") +
                (if (aRate.isNotEmpty()) "  ${aRate}Hz" else ""))
            lines.add("音频解码: 软解 (FFmpeg)")
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(12), d(16), d(12))
        }
        lines.forEach { line ->
            box.addView(TextView(this).apply {
                text = line; textSize = 15f; setTextColor(Color.WHITE)
                setPadding(0, d(3), 0, d(3))
            })
        }
        box.addView(Ui.chip(this, "关闭", false).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(8) }
            setOnClickListener { panel.visibility = View.GONE; panelKind = ""; poke() }
        })
        return box
    }

    private fun switchEp(idx: Int) {
        poke()
        if (resolving) return
        if (episodes.isEmpty()) {
            Toast.makeText(this, "没有选集数据", Toast.LENGTH_SHORT).show(); return
        }
        if (idx < 0) {
            Toast.makeText(this, "已经是第一集", Toast.LENGTH_SHORT).show(); return
        }
        if (idx >= episodes.size) {
            Toast.makeText(this, "已经是最后一集", Toast.LENGTH_SHORT).show(); return
        }
        if (idx == epIndex) return
        saveProgress()
        resolveAndPlay(idx, 0L)
    }

    private fun refreshNextSibLabel() {
        if (!::nextSibLabel.isInitialized) return
        val show = controlsShown && !locked &&
            liveStreamer && siblings.size > 1
        if (!show) { nextSibLabel.visibility = View.GONE; return }
        val next = siblings.getOrNull(siblingIndex + 1)
        nextSibLabel.text = if (next != null)
            "下一位:${next.second.ifEmpty { "主播" }} ›" else "已是最后一位"
        nextSibLabel.alpha = if (next != null) 1f else 0.55f
        nextSibLabel.visibility = View.VISIBLE
    }

    /** 全屏观看中直接换主播:拉新详情换集数据,播放器实例复用,不返回列表。 */
    private fun switchSibling(delta: Int) {
        if (!liveStreamer) return
        poke()
        if (resolving) return
        val target = siblingIndex + delta
        if (target !in siblings.indices) {
            Toast.makeText(this,
                if (delta > 0) "已经是最后一位了" else "已经是第一位了",
                Toast.LENGTH_SHORT).show()
            return
        }
        val sib = siblings[target]
        saveProgress()
        resolving = true
        val seq = ++sibSeq
        showHint("正在切换:${sib.second} …")
        val args = JSONArray().put(JSONArray().put(sib.first))
        SpiderManager.call(key, "detailContent", args) { result, err ->
            if (isFinishing || isDestroyed || seq != sibSeq) return@call
            resolving = false
            val vod = result?.optJSONArray("list")?.optJSONObject(0)
            val newFlags = vod?.optString("vod_play_from")?.split("$$$") ?: emptyList()
            val newEps = vod?.optString("vod_play_url")?.split("$$$")?.map { line ->
                line.split("#").filter { it.isNotEmpty() }.map { ep ->
                    ep.substringBefore("$", ep) to ep.substringAfter("$", ep)
                }
            } ?: emptyList()
            if (vod == null || newEps.all { it.isEmpty() }) {
                hideHint()
                Toast.makeText(this, "这位暂时播不了,换一位试试",
                    Toast.LENGTH_SHORT).show()
                return@call
            }
            siblingIndex = target
            vodId = sib.first
            curPic = sib.third
            vodName = vod.optString("vod_name", sib.second)
            title = vodName
            lines = newEps.mapIndexed { i, eps -> (newFlags.getOrNull(i) ?: "") to eps }
            curLine = 0
            flag = lines.firstOrNull()?.first ?: ""
            episodes = lines.firstOrNull()?.second ?: emptyList()
            epIndex = 0 // 让 resolveAndPlay 不去读旧进度,直播从当前时刻播
            prefetchIdx = -1; prefetchUrl = ""
            endedHandled = false
            if (::favMenuBtn.isInitialized)
                favMenuBtn.text = if (Store.isFav(this, key, vodId)) "★" else "☆"
            Store.addRecent(this, Store.item(key, vodId, vodName, curPic,
                intent.getStringExtra("siteName") ?: "", apiUrl, ext))
            updateTitle(); refreshEpBtns()
            hideHint()
            resolveAndPlay(0, 0L)
        }
    }

    private fun refreshCurrent() {
        if (epIndex in episodes.indices && key.isNotEmpty()) {
            resolveAndPlay(epIndex, ctl()?.currentPosition ?: 0L)
        } else if (curUrl.isNotEmpty()) {
            startPlay(curUrl, curHeader, ctl()?.currentPosition ?: 0L)
        }
    }

    private fun resolveAndPlay(idx: Int, posIn: Long, retried: Boolean = false,
                               attempt: Int = 0, fallback: Int = 0,
                               resumeSaved: Boolean = true) {
        val ep = episodes.getOrNull(idx) ?: return
        val seq = ++playSeq
        sniffToken++; sniffCancel?.invoke(); sniffCancel = null
        badHandling = false
        playedOk = false; recoverTries = 0; stallSeq++; stallArmed = false
        droppedFramesTotal = 0; rebufferCount = 0
        curFallback = fallback
        if (fallback == 0 && attempt == 0) triedLines.clear()
        triedLines.add(curLine)
        // 自动下一集resumeSaved=false从头;手动选集才续它上次位置
        val pos = if (posIn > 0 || !resumeSaved || idx == epIndex || key.isEmpty()) posIn
            else Store.loadProgressAny(this, curProgressIds(idx))
        pendingStartPos = pos
        Store.saveLastEp(this, key, vodId, idx, ep.first, curLine, vodName)
        // 集数真相立刻切到新集:顶栏/选集高亮/上下集键同步,不等解析完
        epIndex = idx
        resolving = true
        if (::titleView.isInitialized) { updateTitle(); refreshEpBtns() }
        if (!retried && idx != epIndex) manualOrientation = false // 换集后按新视频比例重新判断
        // 直播换台:集 id 本身就是播放地址,无需源解析
        if (key.isEmpty() && (ep.second.startsWith("http://") || ep.second.startsWith("https://"))) {
            resolving = false
            epIndex = idx; curUrl = ep.second; curHeader = "{}"
            if (curFormat.isEmpty()) curFormat = "hls"
            updateTitle(); refreshEpBtns()
            startPlay(curUrl, curHeader, pos)
            return
        }
        // 预解析命中(10分钟内):直接播,不等源解析
        if (idx == prefetchIdx && prefetchUrl.isNotEmpty() &&
            !Ui.isImageUrl(prefetchUrl) && fallback == 0 &&
            System.currentTimeMillis() - prefetchAt < 10 * 60 * 1000) {
            resolving = false
            epIndex = idx; curUrl = prefetchUrl
            curHeader = prefetchHeader; curFormat = prefetchFormat
            prefetchIdx = -1; prefetchUrl = ""
            updateTitle(); refreshEpBtns()
            startPlay(curUrl, curHeader, pos)
            prefetchNext(idx)
            return
        }
        showHint("正在解析 ${Ui.epShort(ep.first, idx, episodes.size)} …")
        val args = JSONArray().put(flag).put(ep.second).put(JSONArray())
        SpiderManager.call(key, "playerContent", args) { result, err ->
            if (isFinishing || isDestroyed || seq != playSeq) return@call
            val url = result?.optString("url") ?: ""
            if (result == null || (url.isEmpty() && result.optInt("parse", 0) != 1)) {
                // 源可能没加载(如进程重启):加载一次再重试
                if (!retried && apiUrl.isNotEmpty()) {
                    SpiderManager.loadSpider(this, key, apiUrl, ext) { loadErr ->
                        if (seq != playSeq) return@loadSpider
                        if (loadErr == null) resolveAndPlay(idx, pos, true, 0, fallback)
                        else {
                            resolving = false
                            hideHint()
                            Toast.makeText(this, "解析失败: " + SpiderManager.resultError(result, loadErr, "源加载失败"), Toast.LENGTH_LONG).show()
                        }
                    }
                } else if (attempt == 0) {
                    // 解析加强:失败自动重试一次
                    showHint("解析失败,自动重试 ${Ui.epShort(ep.first, idx, episodes.size)} …")
                    handler.postDelayed({
                        if (seq == playSeq) resolveAndPlay(idx, pos, retried, 1, fallback)
                    }, 600)
                } else if (attempt == 1 && (ep.second.startsWith("http://") ||
                        ep.second.startsWith("https://"))) {
                    // 还失败:对集网页地址嗅探兜底
                    showHint("解析失败,改嗅探 ${Ui.epShort(ep.first, idx, episodes.size)} …")
                    sniffCancel?.invoke()
                    val token = ++sniffToken
                    sniffCancel = Sniffer.sniff(this, ep.second, "{}") { sniffed, headers, sniffErr ->
                        if (isFinishing || isDestroyed || token != sniffToken) return@sniff
                        sniffCancel = null; resolving = false; hideHint()
                        if (sniffed.isNullOrEmpty() || Ui.isImageUrl(sniffed)) {
                            onBadStream(idx, maxOf(fallback, 2), pos)
                            return@sniff
                        }
                        epIndex = idx; curUrl = sniffed; curHeader = headers
                        curFormat = if (sniffed.contains(".m3u8", true)) "hls" else ""
                        updateTitle(); refreshEpBtns()
                        startPlay(curUrl, curHeader, pos); prefetchNext(idx)
                    }
                } else {
                    resolving = false
                    hideHint()
                    Toast.makeText(this, "解析失败: " + SpiderManager.resultError(result, err, "解析返回为空"), Toast.LENGTH_LONG).show()
                }
                return@call
            }
            if (result.optInt("parse", 0) == 1) {
                // parse=1:WebView 打开播放页嗅探 m3u8/mp4 直链,嗅到带 headers 播
                val pageUrl = url.ifEmpty { ep.second }
                if (!pageUrl.startsWith("http://") && !pageUrl.startsWith("https://")) {
                    resolving = false
                    hideHint()
                    Toast.makeText(this, "解析失败: 源没给播放地址", Toast.LENGTH_LONG).show()
                    return@call
                }
                showHint("正在嗅探 ${Ui.epShort(ep.first, idx, episodes.size)} …")
                sniffCancel?.invoke()
                val token = ++sniffToken
                val headerJson = result.optJSONObject("header")?.toString() ?: "{}"
                sniffCancel = Sniffer.sniff(this, pageUrl, headerJson) { sniffed, headers, sniffErr ->
                    if (isFinishing || isDestroyed || token != sniffToken) return@sniff
                    sniffCancel = null
                    resolving = false
                    hideHint()
                    if (sniffed.isNullOrEmpty() || Ui.isImageUrl(sniffed)) {
                        if (fallback >= 2) { onBadStream(idx, fallback, pos); return@sniff }
                        // 嗅探失败自动重新解析一次,互相兜底
                        if (attempt == 0) {
                            showHint("嗅探失败,重新解析 ${Ui.epShort(ep.first, idx, episodes.size)} …")
                            resolveAndPlay(idx, pos, retried, 1, fallback)
                        } else {
                            Toast.makeText(this, "嗅探失败,换一集或换个站试试",
                                Toast.LENGTH_LONG).show()
                        }
                        return@sniff
                    }
                    epIndex = idx
                    curUrl = sniffed
                    curHeader = headers
                    curFormat = if (sniffed.contains(".m3u8", true)) "hls" else ""
                    updateTitle(); refreshEpBtns()
                    startPlay(curUrl, curHeader, pos)
                    prefetchNext(idx)
                }
                return@call
            }
            if (Ui.isImageUrl(url)) {
                resolving = false; hideHint()
                onBadStream(idx, fallback, pos)
                return@call
            }
            resolving = false
            hideHint()
            epIndex = idx
            curUrl = url
            curHeader = result.optJSONObject("header")?.toString() ?: "{}"
            curFormat = result.optString("format")
            updateTitle(); refreshEpBtns()
            startPlay(curUrl, curHeader, pos)
            prefetchNext(idx)
        }
    }

    /** 后台预解析下一集播放地址(不打扰当前播放)。 */
    private fun prefetchNext(idx: Int) {
        if (Ui.preloadMode(this) == "off") return
        val next = episodes.getOrNull(idx + 1) ?: return
        if (key.isEmpty()) return
        val target = idx + 1
        val args = JSONArray().put(flag).put(next.second).put(JSONArray())
        SpiderManager.call(key, "playerContent", args) { result, _ ->
            val url = result?.optString("url") ?: ""
            if (url.isNotEmpty() && !Ui.isImageUrl(url) &&
                result?.optInt("parse", 0) != 1 &&
                epIndex == idx) {
                prefetchIdx = target; prefetchUrl = url
                prefetchHeader = result?.optJSONObject("header")?.toString() ?: "{}"
                prefetchFormat = result?.optString("format") ?: ""
                prefetchAt = System.currentTimeMillis()
                Ui.warmPreload(this@PlayerActivity, url, prefetchHeader)
            }
        }
    }

    private fun attachExoListeners(exo: ExoPlayer) {
        analyticsListener?.let { exo.removeAnalyticsListener(it) }
        exoListener?.let { exo.removeListener(it) }
        videoDecoder = ""; audioDecoder = ""
        val al = object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime, decoderName: String,
                initializedTimestampMs: Long, initializationDurationMs: Long) {
                videoDecoder = decoderName
            }
            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime, decoderName: String,
                initializedTimestampMs: Long, initializationDurationMs: Long) {
                audioDecoder = decoderName
            }
            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int, elapsedMs: Long) {
                droppedFramesTotal += droppedFrames
            }
        }
        analyticsListener = al; exo.addAnalyticsListener(al)
        val l = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (Ui.isDecoderError(error) && kernel == "exo") {
                    showHint("这个格式 EXO 解不了,换 MPV 内核…")
                    switchKernel("mpv")
                } else if (playedOk) {
                    recoverMidPlay() // 已正常播过:先重连,不马上换源
                } else if (Ui.isBadStreamError(error) || Ui.isImageUrl(curUrl)) {
                    onBadStream(epIndex, curFallback, ctl()?.currentPosition ?: 0L)
                } else {
                    Toast.makeText(this@PlayerActivity, Ui.plainPlayError(error),
                        Toast.LENGTH_LONG).show()
                }
            }
            override fun onCues(cueGroup: CueGroup) {
                if (!::cueSub.isInitialized) return
                val text = cueGroup.cues.mapNotNull { it.text?.toString() }
                    .joinToString(" ")
                    .replace(Regex("<[^>]+>"), "")
                    .replace(Regex("\\s+"), " ").trim()
                val cjk = text.count { it.code in 0x4E00..0x9FFF }
                val kana = text.count { it.code in 0x3040..0x30FF }
                val foreign = text.isNotEmpty() && !(cjk > 0 && kana == 0 &&
                    cjk >= text.count { it.isLetter() } / 2)
                if (foreign && VoiceTranslate.isSubOn(this@PlayerActivity)) {
                    // 外语字幕轨:藏原文,翻成中文贴底部显示
                    cueSub.setCues(null)
                    lastCueAt = System.currentTimeMillis()
                    if (text == lastCueText) return
                    lastCueText = text
                    val seq = ++cueSeq
                    VoiceTranslate.translateText(this@PlayerActivity, text) { zh ->
                        if (seq == cueSeq &&
                            VoiceTranslate.isSubOn(this@PlayerActivity))
                            showTransSub(zh)
                    }
                } else {
                    if (text.isNotEmpty())
                        lastCueAt = System.currentTimeMillis()
                    cueSub.setCues(cueGroup.cues)
                }
            }
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                updateQuality(videoSize.width, videoSize.height)
                if (manualOrientation) return
                if (!getSharedPreferences("zaier", MODE_PRIVATE)
                        .getBoolean("auto_orientation", true)) return
                var w = videoSize.width; var h = videoSize.height
                if (videoSize.unappliedRotationDegrees == 90 ||
                    videoSize.unappliedRotationDegrees == 270) { val t = w; w = h; h = t }
                if (w <= 0 || h <= 0) return
                landscape = w >= h
                requestedOrientation = if (landscape)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                rotateBtn.text = Ui.t(this@PlayerActivity, if (landscape) "竖屏" else "横屏")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                refreshPlayBtn()
                if (isPlaying && controlsShown) poke()
            }
            override fun onPlaybackStateChanged(state: Int) {
                AdFilter.consumeNotice()?.let {
                    Toast.makeText(this@PlayerActivity, it, Toast.LENGTH_SHORT).show()
                }
                if (state == Player.STATE_READY) {
                    watchSeq++
                    playedOk = true; stallSeq++; stallArmed = false
                    curFallback = 0; triedLines.clear(); triedLines.add(curLine)
                }
                if (state == Player.STATE_BUFFERING &&
                    player?.playWhenReady == true) {
                    if (playedOk) rebufferCount++
                    armStallWatchdog() // 中途缓冲只挂长卡死判定,短暂缓冲不切
                }
                if (state == Player.STATE_ENDED) onEnded()
            }
        }
        exoListener = l; exo.addListener(l)
    }

    /**
     * 拿到图片/坏清单自动兜底:重新解析 -> 嗅探播放页 -> 换线路 -> 大白话。
     */
    /** 中途卡死判定秒数:明显长于设定切换间隔(5~30秒 -> 45~90秒),
     *  短暂缓冲不切源。 */
    private fun stallLimitSec(): Int {
        val w = getSharedPreferences("zaier", MODE_PRIVATE)
            .getInt("switch_interval_sec", 10)
        return maxOf(w * 3, 45)
    }

    /** 已出画面后中途缓冲:卡满 stallLimitSec 且进度没动才切线路/切源。 */
    private fun armStallWatchdog() {
        if (!playedOk || stallArmed) return
        stallArmed = true
        val seq = ++stallSeq
        val posAtStart = ctl()?.currentPosition ?: 0L
        val limit = stallLimitSec()
        handler.postDelayed({
            if (seq != stallSeq || isFinishing || isDestroyed) return@postDelayed
            stallArmed = false
            val buffering = when (kernel) {
                "ijk" -> ijkBuffering
                "mpv" -> false // MPV 自带缓存重连,不挂卡死判定
                else -> player?.playbackState == Player.STATE_BUFFERING &&
                    player?.playWhenReady == true
            }
            val posNow = ctl()?.currentPosition ?: 0L
            if (buffering && posNow <= posAtStart + 1000) {
                showHint("卡住${limit}秒没动静,自动切下一条线路…")
                onBadStream(epIndex, 2, posNow, "卡住${limit}秒没动静")
            }
        }, limit * 1000L)
    }

    /** 已出画面后中途报错(分片超时/地址失效等):先同线路原地重连2次,
     *  还不行才进切线路/切源链并提示原因,不一报错就换源。 */
    private fun recoverMidPlay() {
        stallSeq++; stallArmed = false
        val now = System.currentTimeMillis()
        if (now - lastRecoverAt > 120_000) recoverTries = 0
        val pos = ctl()?.currentPosition ?: 0L
        if (recoverTries >= 2 || curUrl.isEmpty()) {
            onBadStream(epIndex, 2, pos, "播放中断,重连几次还不行")
            return
        }
        recoverTries++; lastRecoverAt = now
        showHint("播放中断,正在重连(第${recoverTries}次)…")
        val exo = player
        val wantPlay = exo?.playWhenReady ?: true
        handler.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            if (kernel == "exo" && exo != null && player === exo) {
                try {
                    exo.seekTo(pos); exo.prepare()
                    if (wantPlay) exo.play()
                } catch (e: Exception) {
                    onBadStream(epIndex, 2, pos, "播放中断,重连失败")
                }
            } else {
                startPlay(curUrl, curHeader, pos) // IJK 等:同地址保进度重开
            }
        }, 1500)
    }

    private fun onBadStream(idx: Int, fallback: Int, pos: Long, reason: String = "") {
        if (isFinishing || isDestroyed || badHandling) return
        if (idx !in episodes.indices || key.isEmpty()) {
            Toast.makeText(this, "播放失败:这个地址不是视频,换一集或换个线路试试",
                Toast.LENGTH_LONG).show()
            return
        }
        badHandling = true
        resolving = false
        val ep = episodes[idx]
        when {
            fallback < 1 -> {
                showHint("拿到的是图片,重新解析 ${Ui.epShort(ep.first, idx, episodes.size)} …")
                val seq0 = playSeq
                handler.postDelayed({
                    badHandling = false
                    if (seq0 == playSeq) resolveAndPlay(idx, pos, false, 0, 1)
                }, 500)
            }
            fallback < 2 -> {
                val page = ep.second
                if ((page.startsWith("http://") || page.startsWith("https://")) &&
                    !Ui.isImageUrl(page) && !Sniffer.isMedia(page)) {
                    showHint("拿到的是图片,改嗅探 ${Ui.epShort(ep.first, idx, episodes.size)} …")
                    sniffCancel?.invoke()
                    val token = ++sniffToken
                    sniffCancel = Sniffer.sniff(this, page, "{}") { sniffed, headers, _ ->
                        if (isFinishing || isDestroyed || token != sniffToken)
                            return@sniff
                        sniffCancel = null; badHandling = false; hideHint()
                        if (sniffed.isNullOrEmpty() || Ui.isImageUrl(sniffed)) {
                            onBadStream(idx, 2, pos); return@sniff
                        }
                        curFallback = 2
                        epIndex = idx; curUrl = sniffed; curHeader = headers
                        curFormat = if (sniffed.contains(".m3u8", true)) "hls" else ""
                        updateTitle(); refreshEpBtns()
                        startPlay(curUrl, curHeader, pos); prefetchNext(idx)
                    }
                } else {
                    badHandling = false
                    onBadStream(idx, 2, pos)
                }
            }
            else -> { // 逐条线路试,全试完回详情切源
                val nextLine = lines.indices.firstOrNull {
                    it !in triedLines && lines[it].second.isNotEmpty()
                }
                if (nextLine == null) {
                    badHandling = false
                    hideHint()
                    Toast.makeText(this,
                        (if (reason.isNotEmpty()) "$reason," else "") +
                            "所有线路都放不出来,自动切别的源…",
                        Toast.LENGTH_LONG).show()
                    autoSwitchBack = true
                    finish()
                } else {
                    triedLines.add(nextLine)
                    val line = lines[nextLine]
                    var target = line.second.indexOfFirst { it.first == ep.first }
                    if (target < 0) target = idx.coerceIn(0, line.second.size - 1)
                    val waitSec = getSharedPreferences("zaier", MODE_PRIVATE)
                        .getInt("switch_interval_sec", 10)
                    showHint((reason.ifEmpty { "这条线路放不出来" }) +
                        ",${waitSec}秒后自动切到「${line.first}」…")
                    val seq0 = playSeq
                    handler.postDelayed({
                        badHandling = false
                        if (seq0 != playSeq) return@postDelayed
                        curLine = nextLine; flag = line.first; episodes = line.second
                        resolveAndPlay(target, pos, false, 0, 3)
                    }, waitSec * 1000L)
                }
            }
        }
    }

    private fun startPlay(url: String, headerJson: String, pos: Long) {
        playingIdx = epIndex; resolving = false
        // 图片地址不喂播放器,直接进兜底链
        if (Ui.isImageUrl(url)) { onBadStream(epIndex, curFallback, pos); return }
        // 看门狗:到设定时间还没出画面才切下一条线路,不一报错就乱切;
        // 已正常播过(换内核/刷新重开)改用长卡死判定,短暂缓冲不切
        val wseq = ++watchSeq
        val waitSec = getSharedPreferences("zaier", MODE_PRIVATE)
            .getInt("switch_interval_sec", 10)
        val limitSec = if (playedOk) stallLimitSec() else waitSec
        handler.postDelayed({
            val ready = when (kernel) {
                "ijk" -> (ijk?.videoWidth ?: 0) > 0
                "mpv" -> mpvVideoW() > 0
                else -> player?.playbackState == Player.STATE_READY ||
                    player?.playWhenReady == false // 暂停中不切
            }
            if (wseq == watchSeq && !isFinishing && !isDestroyed && !ready) {
                showHint("${limitSec}秒还没出画面,自动切下一条线路…")
                onBadStream(epIndex, 2, pos, "${limitSec}秒还没出画面")
            }
        }, limitSec * 1000L)
        endedHandled = false
        if (kernel == "ijk") { startIjk(url, headerJson, pos); return }
        if (kernel == "mpv") { startMpv(url, headerJson, pos); return }
        stopMpv()
        ijk?.let { try { it.stop(); it.release() } catch (e: Exception) { } }; ijk = null
        ijkSurface.visibility = View.GONE
        playerView.visibility = View.VISIBLE
        val headers = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(headerJson)
            val it = obj.keys()
            while (it.hasNext()) { val k = it.next(); headers[k] = obj.optString(k) }
        } catch (e: Exception) { }
        ShellProxy.apply(this) // EXO 走 HttpURLConnection,全局 ProxySelector 即代理
        // 详情页交接的播放器:同地址同 header 直接接管,缓冲不断,秒出画面
        val handed = Ui.handedPlayer
        if (handed != null && Ui.handedUrl == url && Ui.handedHeader == headerJson) {
            Ui.handedPlayer = null; Ui.handedUrl = ""; Ui.handedHeader = ""
            player?.let { if (it !== handed) it.release() }
            player = handed; lastHeaderJson = headerJson
            playerView.player = handed
            attachExoListeners(handed)
            if (handed.playbackState == Player.STATE_READY) playedOk = true
            handed.setPlaybackSpeed(speed)
            if (pos > 0 && kotlin.math.abs(handed.currentPosition - pos) > 2000)
                handed.seekTo(pos)
            handed.play()
            applyRatio(); refreshPlayBtn()
            return
        }
        if (handed != null) { handed.release(); Ui.handedPlayer = null; Ui.handedUrl = ""; Ui.handedHeader = "" }
        // 同 header 切集/刷新:复用现实例换 MediaItem,不重建
        val existing = player
        if (existing != null && lastHeaderJson == headerJson) {
            playerView.player = existing
            existing.setPlaybackSpeed(speed)
            existing.setMediaItem(Ui.mediaItem(url, curFormat), pos.coerceAtLeast(0))
            existing.prepare(); existing.play()
            applyRatio(); refreshPlayBtn()
            return
        }
        val httpFactory = Ui.httpFactory(headers)
        player?.release()
        lastHeaderJson = headerJson
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(Ui.audioAttributes(), true)
            .setLoadControl(Ui.loadControl(this))
            .setRenderersFactory(VoiceTranslate.renderersFactory(this)
                .setMediaCodecSelector(codecSelector())
                .setEnableDecoderFallback(true))
            .setMediaSourceFactory(DefaultMediaSourceFactory(
                Ui.cachedFactory(this, httpFactory)))
            .build()
            .also { exo ->
                playerView.player = exo
                attachExoListeners(exo)
                if (false) exo.addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime, decoderName: String,
                        initializedTimestampMs: Long, initializationDurationMs: Long) {
                        videoDecoder = decoderName
                    }
                    override fun onAudioDecoderInitialized(
                        eventTime: AnalyticsListener.EventTime, decoderName: String,
                        initializedTimestampMs: Long, initializationDurationMs: Long) {
                        audioDecoder = decoderName
                    }
                })
                // 监听只挂 attachExoListeners 一份,防报错重复处理
                exo.setPlaybackSpeed(speed)
                exo.setMediaItem(Ui.mediaItem(url, curFormat), pos.coerceAtLeast(0))
                exo.prepare()
                exo.play()
            }
        applyRatio()
        refreshPlayBtn()
    }

    private fun startIjk(url: String, headerJson: String, pos: Long) {
        if (::cueSub.isInitialized) cueSub.setCues(null)
        stopMpv()
        player?.release(); player = null
        playerView.visibility = View.GONE
        ijkSurface.visibility = View.VISIBLE
        val headers = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(headerJson)
            val it = obj.keys()
            while (it.hasNext()) { val k = it.next(); headers[k] = obj.optString(k) }
        } catch (e: Exception) { }
        ijk?.let { try { it.stop(); it.release() } catch (e: Exception) { } }
        ijkVideoW = 0; ijkVideoH = 0
        val p = IjkMediaPlayer()
        ijk = p
        try {
            IjkMediaPlayer.loadLibrariesOnce(null)
            IjkMediaPlayer.native_profileBegin("libijkplayer.so")
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec",
                if (decodeMode == "软解") 0L else 1L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 1L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 1L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "reconnect", 1L)
            // 缓冲:最多缓存按预载秒数、起播攒够几帧再出(IJK不认的选项自动忽略)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "max_cached_duration",
                Ui.preloadSeconds(this) * 1000L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "min-frames", 5L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "timeout", 15000000L)
            ShellProxy.apply(this)
            ShellProxy.ijkProxyUrl().takeIf { it.isNotEmpty() }?.let {
                p.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "http_proxy", it) }
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "dns_cache_clear", 1L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "start-on-prepared", 0L)
            if (ijkSurface.holder.surface?.isValid == true)
                p.setSurface(ijkSurface.holder.surface)
            p.setOnPreparedListener {
                playedOk = true; watchSeq++ // 出画面了,取消看门狗
                if (pos > 0) p.seekTo(pos)
                try { p.setSpeed(speed) } catch (e: Exception) { }
                p.start(); refreshPlayBtn(); poke()
            }
            p.setOnInfoListener { _, what, _ ->
                // 701 缓冲开始 / 702 缓冲结束:中途只挂长卡死判定
                if (what == 701) { ijkBuffering = true; if (playedOk) rebufferCount++; armStallWatchdog() }
                if (what == 702) { ijkBuffering = false; stallSeq++; stallArmed = false }
                false
            }
            p.setOnVideoSizeChangedListener { _, w, h, _, _ ->
                ijkVideoW = w; ijkVideoH = h; layoutIjk(); updateQuality(w, h)
                if (!manualOrientation && w > 0 && h > 0 &&
                    getSharedPreferences("zaier", MODE_PRIVATE)
                        .getBoolean("auto_orientation", true)) {
                    landscape = w >= h
                    requestedOrientation = if (landscape)
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    rotateBtn.text = Ui.t(this, if (landscape) "竖屏" else "横屏")
                }
            }
            p.setOnErrorListener { _, _, _ ->
                // 已正常播过先同线路重连;没出过画面才进兜底链
                if (playedOk) recoverMidPlay()
                else onBadStream(epIndex, curFallback, pos)
                true
            }
            p.setOnCompletionListener { refreshPlayBtn(); onEnded() }
            if (headers.isNotEmpty()) p.setDataSource(url, headers) else p.setDataSource(url)
            p.prepareAsync()
        } catch (e: Exception) {
            Toast.makeText(this, "播放失败,换个内核或换一集试试", Toast.LENGTH_LONG).show()
        }
        applyRatio(); refreshPlayBtn()
    }


    // ---------- MPV 内核(libmpv) ----------

    private fun mpvVideoW(): Int = try {
        if (!mpvOn) 0 else mpv?.getPropertyInt("dwidth")
            ?: mpv?.getPropertyInt("width") ?: 0
    } catch (e: Exception) { 0 }
    private fun mpvVideoH(): Int = try {
        if (!mpvOn) 0 else mpv?.getPropertyInt("dheight")
            ?: mpv?.getPropertyInt("height") ?: 0
    } catch (e: Exception) { 0 }
    private fun curVideoW(): Int = if (kernel == "mpv") mpvVideoW() else ijkVideoW
    private fun curVideoH(): Int = if (kernel == "mpv") mpvVideoH() else ijkVideoH

    private fun stopMpv() {
        if (mpvOn) try { mpv?.destroy() } catch (e: Exception) { }; mpv = null
        mpvOn = false
    }

    private fun startMpv(url: String, headerJson: String, pos: Long) {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            Toast.makeText(this, "MPV 内核需要安卓 8.0+,已切回 EXO", Toast.LENGTH_LONG).show()
            kernel = "exo"
            getSharedPreferences("zaier", MODE_PRIVATE).edit()
                .putString("default_player", "exo").apply()
            kernelMenuBtn.text = Ui.t(this, "内核EXO")
            startPlay(url, headerJson, pos)
            return
        }
        player?.release(); player = null
        ijk?.let { try { it.stop(); it.release() } catch (e: Exception) { } }; ijk = null
        playerView.visibility = View.GONE
        ijkSurface.visibility = View.VISIBLE
        if (::cueSub.isInitialized) cueSub.setCues(null)
        val headers = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(headerJson)
            val it = obj.keys()
            while (it.hasNext()) { val k = it.next(); headers[k] = obj.optString(k) }
        } catch (e: Exception) { }
        stopMpv()
        try {
            ShellProxy.apply(this)
            mpv = MPVLib.create(applicationContext)
            mpvOn = true
            mpv?.setOptionString("gpu-context", "android")
            mpv?.setOptionString("hwdec", if (decodeMode == "软解") "no" else "mediacodec")
            mpv?.setOptionString("vo", "gpu")
            mpv?.setOptionString("force-window", "yes")
            mpv?.setOptionString("tls-verify", "no")
            mpv?.setOptionString("ytdl", "no")
            mpv?.setOptionString("cache", "yes")
            val preloadSec = Ui.preloadSeconds(this)
            mpv?.setOptionString("demuxer-max-bytes",
                "${(preloadSec / 2).coerceIn(16, 48)}MiB")
            mpv?.setOptionString("cache-secs", preloadSec.toString())
            mpv?.setOptionString("demuxer-readahead-secs",
                maxOf(10, preloadSec / 2).toString())
            mpv?.setOptionString("stream-buffer-size", "256KiB")
            ShellProxy.ijkProxyUrl().takeIf { it.isNotEmpty() }?.let {
                mpv?.setOptionString("http-proxy", it) }
            headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.let {
                mpv?.setOptionString("user-agent", it.value) }
            headers.entries.firstOrNull {
                it.key.equals("Referer", true) || it.key.equals("Referrer", true)
            }?.let { mpv?.setOptionString("referrer", it.value) }
            val extra = headers.entries.filter {
                !it.key.equals("User-Agent", true) &&
                    !it.key.equals("Referer", true) && it.value.isNotEmpty()
            }
            if (extra.isNotEmpty()) mpv?.setOptionString("http-header-fields",
                extra.joinToString(",") { "${it.key}: ${it.value.replace(",", " ")}" })
            mpv?.init()
            if (ijkSurface.holder.surface?.isValid == true)
                mpv?.attachSurface(ijkSurface.holder.surface)
            mpv?.addObserver(object : MPVLib.EventObserver {
                override fun eventProperty(property: String) { }
                override fun eventProperty(property: String, value: Long) { }
                override fun eventProperty(property: String, value: Double) { }
                override fun eventProperty(property: String, value: Boolean) { }
                override fun eventProperty(property: String, value: String) { }
                override fun event(eventId: Int) {
                    // MPV_EVENT_END_FILE = 7;eof-reached 为真才是播完
                    if (eventId == 7) handler.post {
                        val eof = try { mpv?.getPropertyBoolean("eof-reached") == true }
                            catch (e: Exception) { false }
                        if (eof) { refreshPlayBtn(); onEnded() }
                    }
                }
            })
            if (pos > 0) mpv?.setOptionString("start", (pos / 1000.0).toString())
            mpv?.setPropertyDouble("speed", speed.toDouble())
            mpv?.command(arrayOf("loadfile", url))
            // 自动横竖屏:等视频尺寸出来再判一次
            handler.postDelayed({
                val w = mpvVideoW(); val h = mpvVideoH()
                layoutIjk()
                if (!manualOrientation && w > 0 && h > 0 &&
                    getSharedPreferences("zaier", MODE_PRIVATE)
                        .getBoolean("auto_orientation", true)) {
                    landscape = w >= h
                    requestedOrientation = if (landscape)
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    rotateBtn.text = Ui.t(this, if (landscape) "竖屏" else "横屏")
                }
                refreshPlayBtn(); poke()
            }, 1200)
        } catch (e: Throwable) {
            Toast.makeText(this, "播放失败,换个内核或换一集试试", Toast.LENGTH_LONG).show()
        }
        applyRatio(); refreshPlayBtn()
    }

    /** MPV 播放信息:内核/解码/视频音频参数(同 EXO 面板样式)。 */
    private fun mpvInfoView(): View {
        val d = { v: Int -> Ui.dp(this, v) }
        val lines = mutableListOf<String>()
        lines.add("内核: MPV (libmpv)")
        if (!mpvOn) {
            lines.add("未在播放")
        } else {
            fun prop(name: String): String = try {
                mpv?.getPropertyString(name) ?: ""
            } catch (e: Exception) { "" }
            val fps = prop("estimated-vf-fps").ifEmpty { prop("container-fps") }
            lines.add("视频: ${mpvVideoW()}×${mpvVideoH()}" +
                (if (fps.isNotEmpty()) "  ${fps}fps" else "") +
                (prop("video-codec").takeIf { it.isNotEmpty() }?.let { "  $it" } ?: ""))
            lines.add("视频解码: " + if (decodeMode == "软解") "软解 (FFmpeg)"
                else "硬解 (MediaCodec,失败自动软解)" +
                    (prop("hwdec-current").takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""))
            lines.add("音频: " + (prop("audio-codec").ifEmpty { "未知" }) +
                (prop("audio-params/channel-count").takeIf { it.isNotEmpty() }
                    ?.let { "  ${it}声道" } ?: "") +
                (prop("audio-params/samplerate").takeIf { it.isNotEmpty() }
                    ?.let { "  ${it}Hz" } ?: ""))
            lines.add("音频解码: 软解 (FFmpeg)")
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(12), d(16), d(12))
        }
        lines.forEach { line ->
            box.addView(TextView(this).apply {
                text = line; textSize = 15f; setTextColor(Color.WHITE)
                setPadding(0, d(3), 0, d(3))
            })
        }
        box.addView(Ui.chip(this, "关闭", false).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(8) }
            setOnClickListener { panel.visibility = View.GONE; panelKind = ""; poke() }
        })
        return box
    }

    // ---------- ⋮ 功能菜单(与首页共用 PlayerMenu) ----------

    private fun showMenu() {
        PlayerMenu.show(this, object : PlayerMenu.Host {
            override val playing = true
            override fun qualityLabel(): String = this@PlayerActivity.qualityLabel()
            override fun onQuality(): Boolean {
                setControls(true); togglePanel("quality"); poke(); return true
            }
            override fun danmakuOn(): Boolean = this@PlayerActivity.danmakuOn
            override fun onDanmaku(on: Boolean) = setDanmaku(on)
            override fun voiceOn(): Boolean = VoiceTranslate.isOn(this@PlayerActivity) ||
                VoiceTranslate.isSubOn(this@PlayerActivity)
            override fun onVoice(on: Boolean) { setVoice(on); setSub(on) }
            override fun onDownload(): Boolean {
                if (curUrl.isEmpty()) {
                    Toast.makeText(this@PlayerActivity, "还没开始播放",
                        Toast.LENGTH_SHORT).show()
                    return false
                }
                doDownload()
                return true
            }
            override fun ratioLabel(): String = ratio
            override fun onRatio() {
                setControls(true); togglePanel("ratio"); poke()
            }
            override fun onCast(): Boolean {
                if (curUrl.isEmpty()) {
                    Toast.makeText(this@PlayerActivity, "还没开始播放",
                        Toast.LENGTH_SHORT).show()
                    return false
                }
                if (curUrl.contains("127.0.0.1") || curUrl.contains("://localhost")) {
                    Toast.makeText(this@PlayerActivity,
                        "当前是本地代理地址,电视够不着;可试系统投屏(镜像)",
                        Toast.LENGTH_LONG).show()
                }
                Dlna.showCastDialog(this@PlayerActivity, curUrl,
                    titleView.text.toString(), curFormat,
                    ctl()?.currentPosition ?: 0L, castingDevice) { dev ->
                    castingDevice = dev
                }
                return true
            }
            override fun onPip(): Boolean = enterPip()
            override fun onPlayInfo(): Boolean { showPlayInfo(); return true }
            override fun onSettings() {
                startActivity(Intent(this@PlayerActivity, SettingsActivity::class.java))
            }
            override fun speed(): Float = this@PlayerActivity.speed
            override fun onSpeed(s: Float) {
                speed = s
                ctl()?.setPlaybackSpeed(s)
                speedMenuBtn.text = Ui.t(this@PlayerActivity, "倍速${speedLabel(s)}")
                poke()
            }
        })
    }

    /** 点下载(顶栏图标/⋮菜单共用):先选方式(1DM/本地),再弹集数勾选页
     *  (竖排一集一行、集名前小方格打勾,默认勾当前集,全选/反选);
     *  单集剧不弹勾选页,直接下。 */
    private fun doDownload() {
        if (curUrl.isEmpty()) {
            Toast.makeText(this, "还没开始播放", Toast.LENGTH_SHORT).show(); return
        }
        val dlTitle = Downloader.epTitle(vodName,
            episodes.getOrNull(epIndex)?.first ?: "", epIndex, episodes.size)
        if (episodes.size <= 1) {
            Downloader.start(this, curUrl, curHeader, dlTitle, curFormat)
        } else {
            Downloader.chooseMode(this, dlTitle) { mode ->
                showEpisodePick(mode)
            }
        }
    }

    /** 集数勾选页:从上到下一集一集排列,小方格打勾选哪集下哪集。 */
    private fun showEpisodePick(mode: String) {
        if (batchResolving) {
            Toast.makeText(this, "正在逐集解析,稍等一下", Toast.LENGTH_SHORT).show(); return
        }
        val eps = episodes
        val d = { v: Int -> Ui.dp(this, v) }
        val selected = BooleanArray(eps.size) { it == epIndex }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF21A1A1A.toInt())
            setPadding(d(6), d(12), d(6), d(8))
        }
        box.addView(TextView(this).apply {
            text = "选择集数"; textSize = 19f; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(d(14), d(2), d(14), d(4))
        })
        val countView = TextView(this).apply {
            textSize = 14f; setTextColor(0xCCFFFFFF.toInt())
            setPadding(d(14), 0, d(14), d(8))
        }
        box.addView(countView)
        fun refreshCount() {
            countView.text = "$vodName · 共${eps.size}集," +
                "已选${selected.count { it }}集 · 上下滑动选集"
        }
        val checks = ArrayList<CheckBox>()
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        eps.forEachIndexed { idx, ep ->
            val cb = CheckBox(this).apply {
                text = Ui.epShort(ep.first, idx, eps.size); textSize = 16f
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(Color.WHITE)
                isChecked = selected[idx]
                setPadding(d(10), d(8), d(10), d(8))
                setOnCheckedChangeListener { _, on ->
                    selected[idx] = on; refreshCount()
                }
            }
            checks.add(cb); listBox.addView(cb)
        }
        val toolRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(d(14), 0, d(14), d(6))
        }
        fun toolBtn(label: String, click: () -> Unit) {
            toolRow.addView(TextView(this).apply {
                text = label; textSize = 15f; setTextColor(Ui.ACCENT)
                setPadding(d(10), d(8), d(18), d(8))
                isClickable = true; setOnClickListener { click() }
            })
        }
        toolBtn("全选") { checks.forEach { it.isChecked = true } }
        toolBtn("反选") { checks.forEach { it.isChecked = !it.isChecked } }
        toolBtn("全不选") { checks.forEach { it.isChecked = false } }
        box.addView(toolRow)
        // 横屏高度小:列表高度按屏幕算,弹窗不超屏,集数上下滚动看全
        val screenDp = resources.displayMetrics.heightPixels /
            resources.displayMetrics.density
        val listH = minOf(d(52) * eps.size,
            d((screenDp - 245).toInt().coerceIn(110, 420)))
        box.addView(ScrollView(this).apply {
            addView(listBox)
            isScrollbarFadingEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, listH)
        })
        refreshCount()
        lateinit var dlg: android.app.AlertDialog
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(d(14), d(10), d(14), d(4))
        }
        btnRow.addView(TextView(this).apply {
            text = "取消"; textSize = 16f; setTextColor(Color.WHITE)
            setPadding(d(14), d(10), d(14), d(10))
            isClickable = true; setOnClickListener { dlg.dismiss() }
        })
        btnRow.addView(TextView(this).apply {
            text = "开始下载"; textSize = 16f; setTextColor(Ui.ACCENT)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(d(14), d(10), d(14), d(10))
            isClickable = true
            setOnClickListener {
                val picked = eps.indices.filter { selected[it] }
                if (picked.isEmpty()) {
                    Toast.makeText(this@PlayerActivity, "先选几集再下载",
                        Toast.LENGTH_SHORT).show()
                } else {
                    dlg.dismiss()
                    resolveBatchDownload(picked, mode)
                }
            }
        })
        box.addView(btnRow)
        dlg = android.app.AlertDialog.Builder(this).setView(box).create()
        dlg.show()
    }

    /** 勾选的集逐集解析直链(当前集用现地址,parse=1 逐集嗅探),
     *  解析完按已选方式批量下载;失败的集跳过并报数。 */
    private fun resolveBatchDownload(picked: List<Int>, mode: String) {
        val eps = episodes
        val items = ArrayList<Downloader.BatchItem>()
        var failed = 0
        batchResolving = true
        fun next(pos: Int) {
            if (isFinishing || isDestroyed) { batchResolving = false; return }
            if (pos >= picked.size) {
                batchResolving = false
                hideHint()
                if (failed > 0) Toast.makeText(this,
                    "$failed 集解析不出来,已跳过", Toast.LENGTH_LONG).show()
                if (items.isEmpty()) {
                    Toast.makeText(this, "选的集都解析不出来,换条线路试试",
                        Toast.LENGTH_LONG).show()
                } else {
                    Downloader.startBatchWithMode(this, items, mode)
                }
                return
            }
            val epIdx = picked[pos]
            val ep = eps.getOrNull(epIdx)
            if (ep == null) { failed++; next(pos + 1); return }
            showHint("批量解析 ${pos + 1}/${picked.size}:${Ui.epShort(ep.first, epIdx, eps.size)} …")
            val epTitle = Downloader.epTitle(vodName, ep.first, epIdx, eps.size)
            if (epIdx == epIndex && curUrl.isNotEmpty() && !Ui.isImageUrl(curUrl)) {
                items.add(Downloader.BatchItem(epTitle, curUrl, curHeader, curFormat))
                next(pos + 1); return
            }
            if (key.isEmpty()) { // 直播类:集 id 本身就是地址
                if (ep.second.startsWith("http://") || ep.second.startsWith("https://"))
                    items.add(Downloader.BatchItem(epTitle, ep.second, "{}", "hls"))
                else failed++
                next(pos + 1); return
            }
            val args = JSONArray().put(flag).put(ep.second).put(JSONArray())
            SpiderManager.call(key, "playerContent", args) { result, _ ->
                if (isFinishing || isDestroyed) { batchResolving = false; return@call }
                val url = result?.optString("url") ?: ""
                val headerJson = result?.optJSONObject("header")?.toString() ?: "{}"
                val act = result?.optString("action") ?: ""
                val qr = result?.optString("qrcode")?.ifEmpty {
                    result.optString("qr") } ?: ""
                when {
                    result == null || act.isNotEmpty() || qr.isNotEmpty() -> {
                        failed++; next(pos + 1)
                    }
                    result.optInt("parse", 0) == 1 || url.isEmpty() -> {
                        val pageUrl = url.ifEmpty { ep.second }
                        if (!pageUrl.startsWith("http://") &&
                            !pageUrl.startsWith("https://")) {
                            failed++; next(pos + 1)
                        } else {
                            showHint("批量嗅探 ${pos + 1}/${picked.size}:${Ui.epShort(ep.first, epIdx, eps.size)} …")
                            Sniffer.sniff(this, pageUrl, headerJson) {
                                    sniffed, headers, _ ->
                                if (isFinishing || isDestroyed) {
                                    batchResolving = false; return@sniff
                                }
                                if (sniffed.isNullOrEmpty() || Ui.isImageUrl(sniffed))
                                    failed++
                                else items.add(Downloader.BatchItem(epTitle, sniffed,
                                    headers,
                                    if (sniffed.contains(".m3u8", true)) "hls" else ""))
                                next(pos + 1)
                            }
                        }
                    }
                    Ui.isImageUrl(url) -> { failed++; next(pos + 1) }
                    else -> {
                        items.add(Downloader.BatchItem(epTitle, url, headerJson,
                            result.optString("format")))
                        next(pos + 1)
                    }
                }
            }
        }
        next(0)
    }

    private fun doCast() {
        if (curUrl.isEmpty()) {
            Toast.makeText(this, "还没开始播放", Toast.LENGTH_SHORT).show(); return
        }
        if (curUrl.contains("127.0.0.1") || curUrl.contains("://localhost")) {
            Toast.makeText(this, "当前是本地代理地址,电视够不着;可试系统投屏(镜像)",
                Toast.LENGTH_LONG).show()
        }
        Dlna.showCastDialog(this, curUrl, titleView.text.toString(), curFormat,
            ctl()?.currentPosition ?: 0L, castingDevice) { dev -> castingDevice = dev }
    }


    /** 播放信息面板(调节菜单最下面):照参考图分段列全,每秒刷新,
     *  拿不到的写未知不编。 */
    private fun showPlayInfo() {
        var prevRx = android.net.TrafficStats.getUidRxBytes(
            android.os.Process.myUid())
        var prevAt = System.currentTimeMillis()
        val tv = TextView(this).apply {
            textSize = 13.5f; setTextIsSelectable(true)
            setPadding(Ui.dp(this@PlayerActivity, 20), Ui.dp(this@PlayerActivity, 10),
                Ui.dp(this@PlayerActivity, 20), Ui.dp(this@PlayerActivity, 10))
        }
        fun refresh() {
            val now = System.currentTimeMillis()
            val rx = android.net.TrafficStats.getUidRxBytes(
                android.os.Process.myUid())
            val speedBps = if (rx >= 0 && prevRx >= 0 && now > prevAt)
                (rx - prevRx) * 1000 / (now - prevAt) else -1L
            prevRx = rx; prevAt = now
            tv.text = buildPlayInfo(speedBps)
        }
        refresh()
        val tick = object : Runnable {
            override fun run() { refresh(); handler.postDelayed(this, 1000) }
        }
        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle("播放信息")
            .setView(android.widget.ScrollView(this).apply { addView(tv) })
            .setPositiveButton("复制全部") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText(
                    "播放信息", tv.text.toString()))
                Toast.makeText(this, "已复制播放信息", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .create()
        dlg.setOnDismissListener { handler.removeCallbacks(tick) }
        dlg.show()
        handler.postDelayed(tick, 1000)
    }

    private fun buildPlayInfo(speedBps: Long): String {
        fun mb(bytes: Long): String =
            if (bytes < 0) "未知" else "%.1f MB".format(bytes / 1048576f)
        fun rate(bps: Long): String = when {
            bps < 0 -> "未知"
            bps >= 1048576 -> "%.2f MB/s".format(bps / 1048576f)
            bps >= 1024 -> "%.0f KB/s".format(bps / 1024f)
            else -> "$bps B/s"
        }
        fun codecName(codecs: String?, mime: String?): String {
            val c = (codecs ?: "").lowercase()
            return when {
                c.startsWith("avc") || c.startsWith("h264") -> "H.264"
                c.startsWith("hev") || c.startsWith("hvc") ||
                    c.startsWith("h265") -> "H.265/HEVC"
                c.startsWith("av01") -> "AV1"
                c.startsWith("vp9") || c.startsWith("vp09") -> "VP9"
                c.startsWith("mp4a") -> "AAC"
                c.startsWith("ac-3") || c.startsWith("ec-3") -> "AC-3/E-AC-3"
                c.isNotEmpty() -> codecs!!
                !mime.isNullOrEmpty() -> mime
                else -> "未知"
            }
        }
        fun decodeType(name: String): String = when {
            name.isEmpty() -> "未知"
            name.startsWith("OMX.google") || name.startsWith("c2.android") -> "软解"
            name.startsWith("OMX.") || name.startsWith("c2.") -> "硬解"
            else -> "未知"
        }
        // ---- 视频/音频(按内核取真实值) ----
        var vCodec = "未知"; var vRes = "未知"; var vFps = "未知"
        var vBitrate = -1L; var vDecoder = "未知"
        var aCodec = "未知"; var aCh = "未知"; var aRate = "未知"
        var aBitrate = -1L; var aDecoder = "未知"
        when (kernel) {
            "ijk" -> {
                val p = ijk
                if (p != null) {
                    val vw = try { p.videoWidth } catch (e: Exception) { 0 }
                    val vh = try { p.videoHeight } catch (e: Exception) { 0 }
                    if (vw > 0) vRes = "${vw}×${vh}"
                    val fps = try { p.videoOutputFramesPerSecond }
                        catch (e: Exception) { 0f }
                    if (fps > 0) vFps = "%.0f fps".format(fps)
                    vBitrate = try { p.bitRate } catch (e: Exception) { -1L }
                    try {
                        p.trackInfo?.forEach { t ->
                            val f = t.format
                            val name = f?.getString("codec_name") ?: ""
                            when (t.trackType) {
                                ITrackInfo.MEDIA_TRACK_TYPE_VIDEO ->
                                    if (name.isNotEmpty()) vCodec = name
                                ITrackInfo.MEDIA_TRACK_TYPE_AUDIO -> {
                                    if (name.isNotEmpty()) aCodec = name
                                    f?.getString("sample_rate")?.takeIf {
                                        it.isNotEmpty() }?.let { aRate = "${it}Hz" }
                                    f?.getString("channel_layout")?.takeIf {
                                        it.isNotEmpty() }?.let { aCh = it }
                                }
                            }
                        }
                    } catch (e: Exception) { }
                }
                vDecoder = if (decodeMode == "软解") "软解 (FFmpeg)"
                    else "硬解 (MediaCodec,失败自动软解)"
                aDecoder = "软解 (FFmpeg)"
            }
            "mpv" -> {
                fun prop(n: String): String = try {
                    mpv?.getPropertyString(n) ?: "" } catch (e: Exception) { "" }
                if (mpvOn) {
                    prop("video-codec").takeIf { it.isNotEmpty() }
                        ?.let { vCodec = it }
                    if (mpvVideoW() > 0) vRes = "${mpvVideoW()}×${mpvVideoH()}"
                    prop("container-fps").ifEmpty { prop("estimated-vf-fps") }
                        .takeIf { it.isNotEmpty() }?.let { vFps = "$it fps" }
                    vBitrate = try {
                        mpv?.getPropertyInt("video-bitrate")?.toLong() ?: -1L
                    } catch (e: Exception) { -1L }
                    prop("audio-codec").takeIf { it.isNotEmpty() }
                        ?.let { aCodec = it }
                    prop("audio-params/channel-count").takeIf { it.isNotEmpty() }
                        ?.let { aCh = "${it}声道" }
                    prop("audio-params/samplerate").takeIf { it.isNotEmpty() }
                        ?.let { aRate = "${it}Hz" }
                    aBitrate = try {
                        mpv?.getPropertyInt("audio-bitrate")?.toLong() ?: -1L
                    } catch (e: Exception) { -1L }
                }
                vDecoder = if (decodeMode == "软解") "软解 (FFmpeg)"
                    else "硬解 (MediaCodec,失败自动软解)"
                aDecoder = "软解 (FFmpeg)"
            }
            else -> {
                val vf = player?.videoFormat; val af = player?.audioFormat
                if (vf != null) {
                    vCodec = codecName(vf.codecs, vf.sampleMimeType)
                    if (vf.width > 0) vRes = "${vf.width}×${vf.height}"
                    if (vf.frameRate > 0) vFps = "%.0f fps".format(vf.frameRate)
                    vBitrate = vf.bitrate.toLong()
                }
                if (af != null) {
                    aCodec = codecName(af.codecs, af.sampleMimeType)
                    if (af.channelCount > 0) aCh = "${af.channelCount}声道"
                    if (af.sampleRate > 0) aRate = "${af.sampleRate}Hz"
                    aBitrate = af.bitrate.toLong()
                }
                vDecoder = decodeType(videoDecoder) +
                    (if (videoDecoder.isNotEmpty()) " ($videoDecoder)" else "")
                aDecoder = decodeType(audioDecoder) +
                    (if (audioDecoder.isNotEmpty()) " ($audioDecoder)" else "")
            }
        }
        // ---- 状态/进度/缓冲 ----
        val c = ctl()
        val pos = c?.currentPosition ?: 0L
        val dur = c?.duration ?: 0L
        val buffered = c?.bufferedPosition ?: -1L
        val stateText = when (kernel) {
            "exo" -> when (player?.playbackState) {
                Player.STATE_READY -> if (player?.isPlaying == true) "播放中" else "已暂停"
                Player.STATE_BUFFERING -> "缓冲中"
                Player.STATE_ENDED -> "已播完"
                Player.STATE_IDLE -> "未开始"
                else -> "未知"
            }
            else -> if (c?.isPlaying == true) "播放中" else "已暂停/未知"
        }
        val dropped = when (kernel) {
            "mpv" -> try {
                (mpv?.getPropertyInt("frame-drop-count") ?: 0).toLong()
            } catch (e: Exception) { -1L }
            "ijk" -> -1L
            else -> droppedFramesTotal
        }
        // ---- 内存 ----
        val am = getSystemService(Context.ACTIVITY_SERVICE)
            as android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val pssKb = try {
            val di = android.os.Debug.MemoryInfo()
            android.os.Debug.getMemoryInfo(di); di.totalPss.toLong()
        } catch (e: Exception) { -1L }
        val rt = Runtime.getRuntime()
        val heapUsed = rt.totalMemory() - rt.freeMemory()
        // ---- 设备/网络环境 ----
        val dm = resources.displayMetrics
        val refresh = try {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay?.refreshRate ?: 0f
        } catch (e: Exception) { 0f }
        val webviewVer = try {
            android.webkit.WebView.getCurrentWebViewPackage()?.versionName ?: "未知"
        } catch (e: Exception) { "未知" }
        val chip = if (android.os.Build.VERSION.SDK_INT >= 31)
            android.os.Build.SOC_MODEL else android.os.Build.HARDWARE
        var netType = "未知"; var netEst = "未知"
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE)
                as android.net.ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (caps != null) {
                val kinds = mutableListOf<String>()
                if (caps.hasTransport(
                        android.net.NetworkCapabilities.TRANSPORT_WIFI)) kinds.add("WiFi")
                if (caps.hasTransport(
                        android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) kinds.add("移动数据")
                if (caps.hasTransport(
                        android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) kinds.add("有线")
                if (caps.hasTransport(
                        android.net.NetworkCapabilities.TRANSPORT_VPN)) kinds.add("VPN/代理隧道")
                if (kinds.isNotEmpty()) netType = kinds.joinToString("+")
                val down = caps.linkDownstreamBandwidthKbps
                if (down > 0) netEst = "%.1f Mbps(系统估算)".format(down / 1000f)
            }
        } catch (e: Exception) { }
        val directFirst = getSharedPreferences("zaier", MODE_PRIVATE)
            .getBoolean("direct_first", true)
        // ---- 结论(只按真实数值判断) ----
        val conclusion = when {
            stateText == "缓冲中" && speedBps in 0..10240 ->
                "正在缓冲且网速很低,多半是源或网络慢"
            stateText == "缓冲中" -> "正在缓冲,等缓冲攒够或换线路试试"
            dropped > 300 -> "丢帧偏多,解码可能吃力,可换软解/MPV 内核试试"
            vBitrate > 0 && speedBps in 0 until vBitrate / 8 && playedOk ->
                "当前网速低于视频码率,播久了可能卡"
            stateText == "播放中" -> "播放正常"
            else -> "数据不足,未知"
        }
        val bufText = when {
            buffered > pos -> "已缓冲到 ${PlayerBar.fmt(buffered)}" +
                "(领先 ${"%.0f".format((buffered - pos) / 1000f)}秒)"
            kernel == "exo" && player != null ->
                "已缓冲 ${player!!.bufferedPercentage}%"
            else -> "未知"
        }
        return buildString {
            append("【视频】\n")
            append("编码: $vCodec\n分辨率: $vRes\n帧率: $vFps\n")
            append("码率: ${if (vBitrate > 0) "%.2f Mbps".format(vBitrate / 1e6f) else "未知"}\n")
            append("解码器: $vDecoder\n")
            append("\n【音频】\n")
            append("编码: $aCodec\n声道: $aCh\n采样率: $aRate\n")
            append("码率: ${if (aBitrate > 0) "%.0f Kbps".format(aBitrate / 1000f) else "未知"}\n")
            append("解码: $aDecoder\n")
            append("\n【网络】\n")
            append("当前速度: ${rate(speedBps)}\n$bufText\n")
            append("\n【内存】\n")
            append("系统可用: ${mb(memInfo.availMem)} / 总 ${mb(memInfo.totalMem)}\n")
            append("本应用占用: ${if (pssKb > 0) mb(pssKb * 1024) else "未知"}\n")
            append("Java堆: 已用 ${mb(heapUsed)} / 上限 ${mb(rt.maxMemory())}\n")
            append("\n【播放状态】\n")
            append("状态: $stateText\n")
            append("进度: ${PlayerBar.fmt(pos)} / ${if (dur > 0) PlayerBar.fmt(dur) else "未知"}\n")
            append("倍速: ${speedLabel(speed)}\n")
            append("丢帧: ${if (dropped >= 0) dropped.toString() else "未知"}\n")
            append("重缓冲次数: $rebufferCount\n")
            append("\n【结论】\n$conclusion\n")
            append("\n【配置】\n")
            append("内核: ${kernel.uppercase()}" +
                (if (kernel == "exo") " (Media3 ${MediaLibraryInfo.VERSION})" else "") + "\n")
            append("解码模式: $decodeMode\n")
            append("预载: " + when (Ui.preloadMode(this@PlayerActivity)) {
                "off" -> "关闭"; "strong" -> "强力(预解析+预热开头)"
                else -> "标准(下一集预解析)" } + ";缓冲" + when (kernel) {
                "mpv" -> "缓存${Ui.preloadSeconds(this@PlayerActivity)}秒"
                "ijk" -> "最多缓存${Ui.preloadSeconds(this@PlayerActivity)}秒"
                else -> "${minOf(25, Ui.preloadSeconds(this@PlayerActivity))}~" +
                    "${Ui.preloadSeconds(this@PlayerActivity)}秒"
            } + "\n")
            append("缓存: 播放缓存已用 " +
                mb(CacheTrim.dirSize(java.io.File(cacheDir, "exo_cache"))) +
                "(封顶64MB),总封顶200MB\n")
            append("\n【设备】\n")
            append("设备: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n")
            append("系统: Android ${android.os.Build.VERSION.RELEASE}" +
                " (API ${android.os.Build.VERSION.SDK_INT})\n")
            append("芯片: ${chip.ifEmpty { "未知" }}\n")
            append("架构: ${android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "未知"}\n")
            append("屏幕: ${dm.widthPixels}×${dm.heightPixels}" +
                " ${dm.densityDpi}dpi" +
                (if (refresh > 0) " ${"%.0f".format(refresh)}Hz" else "") + "\n")
            append("WebView: $webviewVer\n")
            append("网络环境: $netType,下行 $netEst" +
                ",直连优先${if (directFirst) "开" else "关"}" +
                ",壳子代理${ShellProxy.summary(this@PlayerActivity)}")
        }
    }

    /** ⓘ 视频数据:剧名/UA/Referer/播放地址,可复制。 */
    private fun showVideoInfo() {
        val hdr = try { JSONObject(curHeader) } catch (e: Exception) { JSONObject() }
        fun h(vararg keys: String): String {
            for (k in keys) {
                val it = hdr.keys()
                while (it.hasNext()) { val kk = it.next()
                    if (kk.equals(k, true) && hdr.optString(kk).isNotEmpty())
                        return hdr.optString(kk) }
            }
            return "(无)"
        }
        val epName = episodes.getOrNull(epIndex)?.first ?: ""
        val vf = player?.videoFormat
        val res = when {
            (kernel == "ijk" || kernel == "mpv") && curVideoW() > 0 -> "${curVideoW()} x ${curVideoH()}"
            vf != null && vf.width > 0 -> "${vf.width} x ${vf.height}"
            else -> "(未知)"
        }
        val info = buildString {
            append("剧名: $vodName")
            if (epName.isNotEmpty()) append("\n集数: $epName")
            append("\n分辨率: $res")
            append("\n内核: ${kernel.uppercase()} · $decodeMode")
            if (curFormat.isNotEmpty()) append("\n格式: $curFormat")
            append("\nUser-Agent: ${h("User-Agent", "UA")}")
            append("\nReferer: ${h("Referer", "Referrer")}")
            append("\n播放地址: ${curUrl.ifEmpty { "(无)" }}")
        }
        val tv = TextView(this).apply {
            // 播放地址蓝色下划线,点地址直接复制;其余文字照常
            text = Ui.blueCopyAddress(info, curUrl) { addr ->
                val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("播放地址", addr))
                Toast.makeText(this@PlayerActivity, "已复制播放地址",
                    Toast.LENGTH_SHORT).show()
            }
            textSize = 13f
            movementMethod = android.text.method.LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            setPadding(Ui.dp(this@PlayerActivity, 20), Ui.dp(this@PlayerActivity, 14),
                Ui.dp(this@PlayerActivity, 20), Ui.dp(this@PlayerActivity, 6))
        }
        fun copy(label: String, text: String) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
            Toast.makeText(this, "已复制$label", Toast.LENGTH_SHORT).show()
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("视频数据")
            .setView(android.widget.ScrollView(this).apply { addView(tv) })
            .setPositiveButton("复制地址") { _, _ -> copy("播放地址", curUrl) }
            .setNeutralButton("复制全部") { _, _ -> copy("视频数据", info) }
            .setNegativeButton("关闭", null)
            .show()
    }

    /** 清晰度行右值:线路名 + 当前分辨率。 */
    private fun qualityLabel(): String {
        val lineName = lines.getOrNull(curLine)?.first?.ifEmpty { "线路${curLine + 1}" }
            ?: flag.ifEmpty { "" }
        val vf = player?.videoFormat
        val res = when {
            (kernel == "ijk" || kernel == "mpv") && curVideoH() > 0 -> "${curVideoH()}p"
            vf != null && vf.height > 0 -> "${vf.height}p"
            else -> ""
        }
        return listOf(lineName, res).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** 清晰度面板:线路切换(多线路时)+ EXO 画质轨选择(自适应流多档时)。 */
    private fun qualityView(): View {
        val d = { v: Int -> Ui.dp(this, v) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(12), d(16), d(12))
        }
        fun head(text: String) = TextView(this).apply {
            this.text = text; textSize = 15f; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, d(6), 0, d(8))
        }
        fun chipRow(): Pair<HorizontalScrollView, LinearLayout> {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val scroll = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            }
            return scroll to row
        }
        fun addChip(row: LinearLayout, label: String, selected: Boolean, click: () -> Unit) {
            val btn = Ui.chip(this, label, selected)
            btn.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, d(10), 0)
            }
            btn.setOnClickListener { click(); poke() }
            row.addView(btn)
        }
        // 显示开关:画质(左上分辨率+帧数缓存)/时间(右上角时钟)
        box.addView(head("显示"))
        val (dispScroll, dispRow) = chipRow()
        addChip(dispRow, "画质" + if (showQuality) "开" else "关", showQuality) {
            showQuality = !showQuality
            getSharedPreferences("zaier", MODE_PRIVATE).edit()
                .putBoolean("show_quality", showQuality).apply()
            updateQuality(0, 0)
            Toast.makeText(this,
                if (showQuality) "画质显示已打开" else "画质显示已关闭",
                Toast.LENGTH_SHORT).show()
            panelKind = ""; togglePanel("quality")
        }
        addChip(dispRow, "时间" + if (showClock) "开" else "关", showClock) {
            showClock = !showClock
            getSharedPreferences("zaier", MODE_PRIVATE).edit()
                .putBoolean("show_clock", showClock).apply()
            updateClock()
            Toast.makeText(this,
                if (showClock) "时间显示已打开" else "时间显示已关闭",
                Toast.LENGTH_SHORT).show()
            panelKind = ""; togglePanel("quality")
        }
        box.addView(dispScroll)
        // 线路
        box.addView(head("线路"))
        if (lines.size <= 1) {
            box.addView(TextView(this).apply {
                text = "只有一条线路" +
                    (lines.firstOrNull()?.first?.let { ":$it" } ?: "")
                textSize = 14f; setTextColor(0xCCFFFFFF.toInt())
            })
        } else {
            val (scroll, row) = chipRow()
            lines.forEachIndexed { idx, line ->
                addChip(row, line.first.ifEmpty { "线路${idx + 1}" }, idx == curLine) {
                    panel.visibility = View.GONE; panelKind = ""
                    switchLine(idx)
                }
            }
            box.addView(scroll)
        }
        // 画质轨(EXO 自适应流)
        box.addView(head("画质"))
        val exo = player
        val groups = if (kernel == "exo" && exo != null)
            exo.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        else emptyList()
        val trackCount = groups.sumOf { it.length }
        if (kernel == "ijk" || kernel == "mpv") {
            box.addView(TextView(this).apply {
                text = "${kernel.uppercase()} 内核不支持手动选画质,当前 ${curVideoW()}×${curVideoH()}"
                textSize = 14f; setTextColor(0xCCFFFFFF.toInt())
            })
        } else if (exo == null || trackCount <= 1) {
            val vf = exo?.videoFormat
            box.addView(TextView(this).apply {
                text = if (vf != null && vf.height > 0)
                    "当前 ${vf.width}×${vf.height},这个流只有一档画质"
                else "这个流只有一档画质"
                textSize = 14f; setTextColor(0xCCFFFFFF.toInt())
            })
        } else {
            val (scroll, row) = chipRow()
            // 本页只会给视频轨下 override,非空即手动选了画质
            val hasOverride = exo.trackSelectionParameters.overrides.isNotEmpty()
            addChip(row, "自动", !hasOverride) {
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
                Toast.makeText(this, "画质:自动", Toast.LENGTH_SHORT).show()
                panelKind = ""; togglePanel("quality")
            }
            for (g in groups) {
                for (i in 0 until g.length) {
                    if (!g.isTrackSupported(i)) continue
                    val f = g.getTrackFormat(i)
                    val label = when {
                        f.height > 0 -> "${f.height}p"
                        f.bitrate > 0 -> "%.1fMbps".format(f.bitrate / 1_000_000f)
                        else -> "画质${i + 1}"
                    } + if (f.bitrate > 0 && f.height > 0)
                        " · %.1fM".format(f.bitrate / 1_000_000f) else ""
                    addChip(row, label, hasOverride && g.isTrackSelected(i)) {
                        exo.trackSelectionParameters =
                            exo.trackSelectionParameters.buildUpon()
                                .setOverrideForType(
                                    TrackSelectionOverride(g.mediaTrackGroup, i))
                                .build()
                        Toast.makeText(this, "画质:$label", Toast.LENGTH_SHORT).show()
                        panelKind = ""; togglePanel("quality")
                    }
                }
            }
            box.addView(scroll)
        }
        box.addView(Ui.chip(this, "关闭", false).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(10) }
            setOnClickListener { panel.visibility = View.GONE; panelKind = ""; poke() }
        })
        return box
    }

    /** 全屏内切线路:尽量对上同一集(先按集名,再按序号),保留进度。 */
    private fun switchLine(idx: Int) {
        if (idx == curLine || resolving) return
        val line = lines.getOrNull(idx) ?: return
        if (line.second.isEmpty()) {
            Toast.makeText(this, "这条线路没有集数", Toast.LENGTH_SHORT).show(); return
        }
        saveProgress()
        val curEpName = episodes.getOrNull(epIndex)?.first
        var target = line.second.indexOfFirst { it.first == curEpName }
        if (target < 0) target = epIndex.coerceIn(0, line.second.size - 1)
        curLine = idx
        flag = line.first
        episodes = line.second
        Toast.makeText(this, "切换到线路:${line.first.ifEmpty { "线路${idx + 1}" }}",
            Toast.LENGTH_SHORT).show()
        resolveAndPlay(target, ctl()?.currentPosition ?: 0L)
    }

    /** 弹幕开关:存设置;当前源无弹幕数据,开启时飘一条系统提示说明。 */
    private fun setDanmaku(on: Boolean) {
        danmakuOn = on
        getSharedPreferences("zaier", MODE_PRIVATE).edit()
            .putBoolean("danmaku_on", on).apply()
        danmakuLayer.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            spawnDanmaku("弹幕已开启 · 当前源暂无弹幕数据,接入弹幕源后自动显示")
        } else {
            danmakuLayer.removeAllViews()
            Toast.makeText(this, "弹幕已关闭", Toast.LENGTH_SHORT).show()
        }
    }

    /** 翻译字幕统一显示:贴底部白字描边,6秒没新句自动藏。 */
    private fun showTransSub(zh: String) {
        if (!::voiceSub.isInitialized) return
        voiceSubHide?.let { handler.removeCallbacks(it) }
        if (zh.isEmpty()) voiceSub.visibility = View.GONE else {
            voiceSub.text = zh
            voiceSub.visibility = View.VISIBLE
            val r = Runnable { voiceSub.visibility = View.GONE }
            voiceSubHide = r; handler.postDelayed(r, 6000)
        }
    }

    /**
     * 烧死在画面里的外语字幕:每1.5秒截视频画面底部一条做OCR,翻中文显示。
     * 只在翻译开关开、正在播、没有自带字幕轨时跑;截的是视频画面本身,
     * 不含控制层和咱们的字幕,不会把自己的译文再认一遍。
     * 局限:字幕太小/太花/滚动字幕认不准;中文识别器认英文可以,
     * 日韩烧死字幕认得差;加密画面截不到就自动放弃。
     */
    private fun startBurnedSubOcr() {
        val tick = object : Runnable {
            override fun run() {
                handler.postDelayed(this, 1500)
                if (ocrBusy || !VoiceTranslate.isSubOn(this@PlayerActivity)) return
                if (ctl()?.isPlaying != true) return
                if (System.currentTimeMillis() - lastCueAt < 5000) return
                // 兼容渲染(TextureView)直接取画面位图截底部,OCR照常
                val tv = if (kernel == "exo")
                    playerView.videoSurfaceView as? android.view.TextureView else null
                if (tv != null) {
                    val w = tv.width; val h = tv.height
                    if (w <= 0 || h <= 0) return
                    val bw = minOf(w, 960)
                    val fullH = (bw.toFloat() * h / w).toInt().coerceAtLeast(8)
                    val top = (fullH * 0.70f).toInt()
                    val bh = (fullH * 0.995f).toInt() - top
                    if (bh < 8) return
                    val full = try { tv.getBitmap(bw, fullH) } catch (e: Exception) { null }
                        ?: return
                    val bmp = try {
                        android.graphics.Bitmap.createBitmap(full, 0, top, bw, bh)
                    } catch (e: Exception) { full.recycle(); return }
                    full.recycle()
                    ocrBusy = true
                    processBurnedOcr(bmp)
                    return
                }
                val sv: SurfaceView? = if (kernel == "exo")
                    playerView.videoSurfaceView as? SurfaceView else ijkSurface
                val surface = try { sv?.holder?.surface } catch (e: Exception) { null }
                if (sv == null || surface == null || !surface.isValid) return
                val w = sv.width; val h = sv.height
                if (w <= 0 || h <= 0) return
                val rect = android.graphics.Rect(0, (h * 0.70f).toInt(), w, (h * 0.995f).toInt())
                val bw = minOf(w, 960)
                val bh = (bw.toFloat() * rect.height() / w).toInt().coerceAtLeast(8)
                val bmp = try {
                    android.graphics.Bitmap.createBitmap(bw, bh,
                        android.graphics.Bitmap.Config.ARGB_8888)
                } catch (e: Exception) { return }
                ocrBusy = true
                try {
                    android.view.PixelCopy.request(surface, rect, bmp, { res ->
                        if (res != android.view.PixelCopy.SUCCESS) {
                            ocrBusy = false; bmp.recycle(); return@request
                        }
                        processBurnedOcr(bmp)
                    }, handler)
                } catch (e: Exception) { ocrBusy = false; bmp.recycle() }
            }
        }
        handler.postDelayed(tick, 2000)
    }

    /** 烧死字幕OCR:认底部一条,滤杂字,翻成功才记下防锁死英文。 */
    private fun processBurnedOcr(bmp: android.graphics.Bitmap) {
                        val img = com.google.mlkit.vision.common.InputImage
                            .fromBitmap(bmp, 0)
                        com.google.mlkit.vision.text.TextRecognition.getClient(
                            com.google.mlkit.vision.text.chinese
                                .ChineseTextRecognizerOptions.Builder().build())
                            .process(img)
                            .addOnSuccessListener { result ->
                                ocrBusy = false; bmp.recycle()
                                val lines = result.textBlocks.flatMap { it.lines }
                                    .map { it.text.trim() }
                                    .filter { ln ->
                                        // 滤水印网址/纯符号/画面杂字,只留像字幕的行
                                        val letters = ln.count { it.isLetter() }
                                        ln.length >= 3 && letters >= 3 &&
                                            letters * 2 >= ln.length &&
                                            !ln.contains("http", true) &&
                                            !ln.contains("www.", true) &&
                                            !ln.contains(".com", true)
                                    }
                                val text = lines.joinToString(" ")
                                    .replace(Regex("\\s+"), " ").trim()
                                if (text.isEmpty() || text == lastOcrText) return@addOnSuccessListener
                                // 中文为主说明是中文字幕/画面文字,不翻也不显示
                                val cjk = text.count { it.code in 0x4E00..0x9FFF }
                                val kana = text.count { it.code in 0x3040..0x30FF }
                                if (cjk > 0 && kana == 0 &&
                                    cjk >= text.count { it.isLetter() } / 2)
                                    return@addOnSuccessListener
                                // 翻成功才记下:以前先记后翻,翻失败这句
                                // 就再也不重试,一直英文没中文(爸爸反馈)
                                VoiceTranslate.translateText(
                                    this@PlayerActivity, text) { zh ->
                                    if (zh.isNotBlank() && zh != text) {
                                        lastOcrText = text
                                        if (VoiceTranslate.isSubOn(this@PlayerActivity))
                                            showTransSub(zh)
                                    }
                                }
                            }
                            .addOnFailureListener { ocrBusy = false; bmp.recycle() }
    }

    private fun translateLabel(): String =
        if (VoiceTranslate.isOn(this) || VoiceTranslate.isSubOn(this))
            "翻译开" else "翻译关"

    private fun refreshTranslateBtn() {
        if (::translateBtn.isInitialized)
            translateBtn.text = Ui.t(this, translateLabel())
    }

    /** 语音翻译开关:只 EXO 内核能抓声音,别的内核先提示切 EXO。 */
    private fun setVoice(on: Boolean) {
        getSharedPreferences("zaier", MODE_PRIVATE).edit()
            .putBoolean("voice_translate_on", on).apply()
        if (on) {
            if (kernel != "exo") {
                Toast.makeText(this,
                    "语音翻译要用 EXO 内核,已打开,切回 EXO 后生效",
                    Toast.LENGTH_LONG).show()
            }
            val lang = VoiceTranslate.langOf(this)
            Toast.makeText(this,
                "语音翻译已开(${lang.name}→中文);首次要下载约${lang.sizeMb}MB模型," +
                    "语言在设置→播放设置里换",
                Toast.LENGTH_LONG).show()
            VoiceTranslate.start(this)
        } else {
            VoiceTranslate.stop()
            if (!VoiceTranslate.isSubOn(this)) showTransSub("")
            Toast.makeText(this, "语音翻译已关闭", Toast.LENGTH_SHORT).show()
        }
        refreshTranslateBtn()
    }

    /** 字幕翻译开关:外语字幕轨+烧死字幕OCR翻中文。 */
    private fun setSub(on: Boolean) {
        VoiceTranslate.setSubOn(this, on)
        if (on) VoiceTranslate.prepareModels(this)
        lastCueText = ""; lastOcrText = ""
        if (!on && !VoiceTranslate.isOn(this)) showTransSub("")
        Toast.makeText(this,
            if (on) "字幕翻译已开:外语字幕轨和烧死字幕翻中文贴底部"
            else "字幕翻译已关闭",
            Toast.LENGTH_SHORT).show()
        refreshTranslateBtn()
    }

    private fun spawnDanmaku(text: String) {
        if (!::danmakuLayer.isInitialized || danmakuLayer.width == 0) {
            danmakuLayer.post { if (danmakuOn) spawnDanmaku(text) }
            return
        }
        val tv = TextView(this).apply {
            this.text = text; textSize = 16f; setTextColor(Color.WHITE)
            setShadowLayer(4f, 1f, 1f, Color.BLACK)
            maxLines = 1
        }
        danmakuLayer.addView(tv, FrameLayout.LayoutParams(-2, -2).apply {
            topMargin = Ui.dp(this@PlayerActivity, 48)
        })
        tv.post {
            tv.translationX = danmakuLayer.width.toFloat()
            tv.animate().translationX(-tv.width.toFloat())
                .setDuration(9000)
                .withEndAction { danmakuLayer.removeView(tv) }
                .start()
        }
    }

    /** 小窗播放(画中画)。 */
    private fun enterPip(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 26 ||
            !packageManager.hasSystemFeature(
                PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "这台手机不支持小窗播放", Toast.LENGTH_LONG).show()
            return false
        }
        val vf = player?.videoFormat
        var w = if (kernel == "ijk" || kernel == "mpv") curVideoW() else (vf?.width ?: 0)
        var h = if (kernel == "ijk" || kernel == "mpv") curVideoH() else (vf?.height ?: 0)
        if (w <= 0 || h <= 0) { w = 16; h = 9 }
        // PiP 比例系统限制约 1:2.39 ~ 2.39:1,超限钳住免得抛异常
        val ratioF = (w.toFloat() / h).coerceIn(0.42f, 2.38f)
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratioF * 100).toInt(), 100))
            .build()
        return try {
            val ok = enterPictureInPictureMode(params)
            if (!ok) Toast.makeText(this, "进小窗失败,可能被系统设置禁用",
                Toast.LENGTH_LONG).show()
            ok
        } catch (e: Exception) {
            Toast.makeText(this, "进小窗失败:${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        if (isFinishing) { // 小窗点关闭/退出:停干净
            try { ctl()?.pause() } catch (e: Exception) { }
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode) return
        ctl()?.pause()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // 小窗里只留画面;回到全屏恢复控制层
        if (isInPictureInPictureMode) setControls(false) else { setControls(true); poke() }
    }

    override fun finish() {
        saveProgress()
        // 先取进度/播放状态再交接播放器(player 置空后 ctl() 取不到,回小屏进度会丢)
        // 解析新集时退出:带回新集定版位置,不能把旧集播完位置塞给新集
        val backPos = if (resolving) pendingStartPos
            else ctl()?.currentPosition ?: 0L
        val backPlaying = ctl()?.isPlaying == true
        sniffToken++; sniffCancel?.invoke(); sniffCancel = null
        // EXO 实例交回详情页复用,回小屏缓冲不断;但小窗关闭/详情已销毁时没人接管,
        // 交出去就会后台一直出声,这种直接释放
        val inPip = android.os.Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode
        if (kernel == "exo" && player != null && Ui.detailAlive && !inPip) {
            exoListener?.let { player?.removeListener(it) }
            analyticsListener?.let { player?.removeAnalyticsListener(it) }
            Ui.handedPlayer = player; Ui.handedUrl = curUrl; Ui.handedHeader = curHeader
            playerView.player = null
            player = null
        } else {
            try { player?.stop() } catch (e: Exception) { }
            player?.release(); player = null
            ijk?.let { try { it.stop(); it.release() } catch (e: Exception) { } }; ijk = null
            stopMpv()
        }
        // 把当前集/进度/倍速/播放状态带回详情页,保持同步
        setResult(RESULT_OK, Intent().apply {
            putExtra("siblingIndex", siblingIndex)
            putExtra("vodId", vodId)
            putExtra("url", curUrl)
            putExtra("epIndex", epIndex)
            putExtra("curLine", curLine)
            putExtra("pos", backPos)
            putExtra("speed", speed)
            putExtra("playing", backPlaying)
            putExtra("autoSwitch", autoSwitchBack)
        })
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        VoiceTranslate.stop() // 出全屏停识别省电,开关记住下次进全屏自动开
        sniffToken++; sniffCancel?.invoke(); sniffCancel = null
        saveProgress()
        handler.removeCallbacksAndMessages(null)
        try { player?.stop() } catch (e: Exception) { }
        player?.release()
        player = null
        ijk?.let { try { it.stop(); it.release() } catch (e: Exception) { } }
        ijk = null
        stopMpv()
        super.onDestroy()
    }
}
