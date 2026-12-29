package com.zaier.shell

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * 全屏播放页:点屏幕呼出/隐藏控制层(顶部标题+返回、中间上/下集+播放暂停、
 * 底部进度条+菜单行 选集/倍速/屏显/刷新),几秒无操作自动隐藏。
 * 保留左右滑动快进、横竖屏、进度拖动、快进快退10s(PlayerBar)。
 */
class PlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var root: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var hint: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var centerRow: LinearLayout
    private lateinit var bottomBox: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var playBtn: TextView
    private lateinit var prevBtn: TextView
    private lateinit var nextBtn: TextView
    private lateinit var rotateBtn: TextView
    private lateinit var speedMenuBtn: TextView
    private lateinit var ratioMenuBtn: TextView
    private lateinit var panel: FrameLayout
    private var panelKind = ""   // ep / exo / speed / ratio / ""
    private var longPressing = false
    private var videoDecoder = ""
    private var audioDecoder = ""

    private var seekStartPos = 0L
    private var seekTarget = -1L
    private var landscape = true
    private var manualOrientation = false
    private var controlsShown = true
    private var speed = 1f
    private var ratio = "裁剪"

    // 选集数据(详情页传入;没有时选集/上集/下集不可用)
    private var key = ""
    private var apiUrl = ""
    private var ext = ""
    private var flag = ""
    private var vodName = ""
    private var episodes = listOf<Pair<String, String>>()
    private var epIndex = -1
    private var curUrl = ""
    private var curHeader = "{}"
    private var curFormat = ""

    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable {
        if (player?.isPlaying == true) setControls(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (getSharedPreferences("zaier", MODE_PRIVATE).getBoolean("auto_orientation", true))
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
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
        epIndex = intent.getIntExtra("epIndex", -1)
        try {
            val arr = JSONArray(intent.getStringExtra("episodes") ?: "[]")
            episodes = (0 until arr.length()).map {
                val o = arr.getJSONArray(it); o.optString(0) to o.optString(1)
            }
        } catch (e: Exception) { }
        ratio = getSharedPreferences("zaier", MODE_PRIVATE)
            .getString("player_ratio", "裁剪") ?: "裁剪"

        val d = { v: Int -> Ui.dp(this, v) }
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply { useController = false }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyRatio() }

        // 顶部:返回 + 片名集名 + 横竖屏
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x99000000.toInt())
            setPadding(d(10), d(8), d(10), d(8))
        }
        topBar.addView(menuText("‹ 返回", 17f).apply {
            setOnClickListener { finish() }
        })
        titleView = TextView(this).apply {
            textSize = 17f; setTextColor(Color.WHITE); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(d(10), 0, d(10), 0)
            }
        }
        topBar.addView(titleView)
        rotateBtn = menuText("竖屏", 15f).apply {
            setOnClickListener {
                manualOrientation = true
                landscape = !landscape
                requestedOrientation = if (landscape)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                text = if (landscape) "竖屏" else "横屏"
                poke()
            }
        }
        topBar.addView(rotateBtn)
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // 中间:上一集 / 播放暂停 / 下一集 大圆按钮
        centerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        prevBtn = circleBtn("⏮", 52).apply {
            setOnClickListener { switchEp(epIndex - 1) }
        }
        playBtn = circleBtn("⏸", 68).apply {
            setOnClickListener {
                val p = player ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else p.play()
                refreshPlayBtn(); poke()
            }
        }
        nextBtn = circleBtn("⏭", 52).apply {
            setOnClickListener { switchEp(epIndex + 1) }
        }
        centerRow.addView(prevBtn)
        centerRow.addView(playBtn, LinearLayout.LayoutParams(-2, -2).apply {
            setMargins(d(36), 0, d(36), 0)
        })
        centerRow.addView(nextBtn)
        root.addView(centerRow, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        // 底部:进度条(PlayerBar,含快进快退10s) + 菜单行
        bottomBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bottomBox.addView(PlayerBar(this, { player }, speed, false))
        val menuRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0x99000000.toInt())
            setPadding(d(6), d(4), d(6), d(8))
        }
        fun menu(label: String, click: () -> Unit): TextView =
            menuText(label, 16f).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener { click(); poke() }
            }
        menuRow.addView(menu("选集") { togglePanel("ep") })
        menuRow.addView(menu("EXO") { togglePanel("exo") })
        speedMenuBtn = menu("倍速 ${speedLabel(speed)}") { togglePanel("speed") }
        menuRow.addView(speedMenuBtn)
        ratioMenuBtn = menu("屏显 $ratio") { togglePanel("ratio") }
        menuRow.addView(ratioMenuBtn)
        menuRow.addView(menu("刷新") { refreshCurrent() })
        bottomBox.addView(menuRow)
        root.addView(bottomBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        // 选集/倍速/屏显面板(底部上方弹出)
        panel = FrameLayout(this).apply {
            setBackgroundColor(0xCC111111.toInt())
            visibility = View.GONE
        }
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            bottomMargin = d(96)
        })

        hint = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 20f
            setBackgroundColor(0x88000000.toInt())
            setPadding(d(36), d(18), d(36), d(18))
            visibility = View.GONE
        }
        root.addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        setContentView(root)

        // 点屏幕呼出/隐藏控制层;左右滑动快进/快退
        // 注意:onDown 和 OnTouchListener 必须返回 true 消费事件,
        // 否则 ACTION_DOWN 不被消费后,后续 MOVE/UP 不再发给本 View,
        // 单击(onSingleTapUp)永远触发不了,控制层点不出来。
        val gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                seekStartPos = player?.currentPosition ?: 0L
                seekTarget = -1L
                return true
            }
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                // 点一下出现,再点一下消失
                setControls(!controlsShown)
                if (controlsShown) poke()
                else handler.removeCallbacks(hideRunnable)
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                // 长按倍速快进,松手恢复;触发后不再走单击
                val exo = player ?: return
                longPressing = true
                val lp = getSharedPreferences("zaier", MODE_PRIVATE).getFloat("longpress_speed", 3f)
                val fast = maxOf(lp, speed)
                exo.setPlaybackSpeed(fast)
                hint.text = "${speedLabel(fast)} 快进中"
                hint.visibility = View.VISIBLE
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent,
                                  distanceX: Float, distanceY: Float): Boolean {
                val exo = player ?: return false
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dx) < abs(dy) * 1.5f) return false
                val dur = exo.duration
                if (dur <= 0) return false
                val delta = (dx / root.width * 180_000).toLong()
                seekTarget = (seekStartPos + delta).coerceIn(0L, dur)
                hint.text = "${PlayerBar.fmt(seekTarget)} / ${PlayerBar.fmt(dur)}  " +
                    "${if (delta >= 0) "+" else ""}${delta / 1000}s"
                hint.visibility = View.VISIBLE
                return true
            }
        })
        val touchListener = View.OnTouchListener { _, ev ->
            gesture.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) {
                if (longPressing) {
                    longPressing = false
                    player?.setPlaybackSpeed(speed)
                    hint.visibility = View.GONE
                } else if (seekTarget >= 0) {
                    player?.seekTo(seekTarget)
                    seekTarget = -1L
                    hint.postDelayed({ hint.visibility = View.GONE }, 600)
                } else {
                    hint.visibility = View.GONE
                }
            }
            true // 必须消费,否则抬起事件到不了,单击失效
        }
        playerView.setOnTouchListener(touchListener)
        // 9:16 等模式下播放区外的黑边也要能点出控制层
        root.setOnTouchListener(touchListener)
        // 控制层本身挡住触摸,点按钮/面板时不误触发显隐切换
        topBar.isClickable = true
        bottomBox.isClickable = true
        panel.isClickable = true

        updateTitle()
        refreshEpBtns()
        startPlay(curUrl, curHeader, intent.getLongExtra("pos", 0L))
        poke()
    }

    private fun menuText(text: String, size: Float): TextView = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(Color.WHITE)
        setPadding(Ui.dp(this@PlayerActivity, 12), Ui.dp(this@PlayerActivity, 6),
            Ui.dp(this@PlayerActivity, 12), Ui.dp(this@PlayerActivity, 6))
    }

    private fun circleBtn(text: String, sizeDp: Int): TextView {
        val s = Ui.dp(this, sizeDp)
        return TextView(this).apply {
            this.text = text; textSize = sizeDp * 0.42f
            setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(0x66000000)
            }
            layoutParams = LinearLayout.LayoutParams(s, s)
        }
    }

    private fun speedLabel(s: Float): String =
        (if (s % 1f == 0f) s.toInt().toString() else s.toString()) + "x"

    private fun updateTitle() {
        val epName = episodes.getOrNull(epIndex)?.first ?: ""
        titleView.text = if (epName.isNotEmpty()) "$vodName  $epName" else vodName
    }

    private fun refreshPlayBtn() {
        playBtn.text = if (player?.isPlaying == true) "⏸" else "▶"
    }

    private fun refreshEpBtns() {
        prevBtn.alpha = if (epIndex > 0) 1f else 0.35f
        nextBtn.alpha = if (epIndex in 0 until episodes.size - 1) 1f else 0.35f
    }

    private fun setControls(show: Boolean) {
        controlsShown = show
        val v = if (show) View.VISIBLE else View.GONE
        topBar.visibility = v; centerRow.visibility = v; bottomBox.visibility = v
        if (!show) { panel.visibility = View.GONE; panelKind = "" }
        if (show) refreshPlayBtn()
    }

    /** 有操作就重置自动隐藏计时(4秒)。 */
    private fun poke() {
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, 4000)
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
                    addChip(ep.first, idx == epIndex) {
                        panel.visibility = View.GONE; panelKind = ""
                        switchEp(idx)
                    }
                }
            }
            "speed" -> floatArrayOf(0.5f, 1f, 1.25f, 1.5f, 2f, 3f, 5f).forEach { s ->
                addChip(speedLabel(s), s == speed) {
                    speed = s
                    player?.setPlaybackSpeed(s)
                    speedMenuBtn.text = "倍速 ${speedLabel(s)}"
                    panel.visibility = View.GONE; panelKind = ""
                }
            }
            "ratio" -> listOf("9:16", "原屏", "裁剪", "铺满").forEach { r ->
                addChip(r, r == ratio) {
                    ratio = r
                    getSharedPreferences("zaier", MODE_PRIVATE).edit()
                        .putString("player_ratio", r).apply()
                    ratioMenuBtn.text = "屏显 $r"
                    applyRatio()
                    panel.visibility = View.GONE; panelKind = ""
                }
            }
        }
        if (kind == "exo") {
            panel.addView(exoInfoView())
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

    /** 屏显比例:9:16 居中定框 / 原屏 FIT / 裁剪 ZOOM / 铺满 FILL。 */
    private fun applyRatio() {
        if (!::playerView.isInitialized) return
        when (ratio) {
            "原屏" -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                playerView.layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
            }
            "铺满" -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                playerView.layoutParams = FrameLayout.LayoutParams(-1, -1, Gravity.CENTER)
            }
            "9:16" -> {
                playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                val rw = root.width; val rh = root.height
                if (rw > 0 && rh > 0) {
                    var w = rh * 9 / 16; var h = rh
                    if (w > rw) { w = rw; h = rw * 16 / 9 }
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

    private fun switchEp(idx: Int) {
        if (idx == epIndex || idx !in episodes.indices) { poke(); return }
        resolveAndPlay(idx, 0L)
        poke()
    }

    private fun refreshCurrent() {
        if (epIndex in episodes.indices && key.isNotEmpty()) {
            resolveAndPlay(epIndex, player?.currentPosition ?: 0L)
        } else if (curUrl.isNotEmpty()) {
            startPlay(curUrl, curHeader, player?.currentPosition ?: 0L)
        }
    }

    private fun resolveAndPlay(idx: Int, pos: Long, retried: Boolean = false) {
        val ep = episodes.getOrNull(idx) ?: return
        if (!retried && idx != epIndex) manualOrientation = false // 换集后按新视频比例重新判断
        hint.text = "正在解析 ${ep.first} …"
        hint.visibility = View.VISIBLE
        val args = JSONArray().put(flag).put(ep.second).put(JSONArray())
        SpiderManager.call(key, "playerContent", args) { result, err ->
            if (isFinishing || isDestroyed) return@call
            val url = result?.optString("url") ?: ""
            if (result == null || url.isEmpty()) {
                // 源可能没加载(如进程重启):加载一次再重试
                if (!retried && apiUrl.isNotEmpty()) {
                    SpiderManager.loadSpider(this, key, apiUrl, ext) { loadErr ->
                        if (loadErr == null) resolveAndPlay(idx, pos, true)
                        else {
                            hint.visibility = View.GONE
                            Toast.makeText(this, "解析失败: $err", Toast.LENGTH_LONG).show()
                        }
                    }
                } else {
                    hint.visibility = View.GONE
                    Toast.makeText(this, "解析失败: $err", Toast.LENGTH_LONG).show()
                }
                return@call
            }
            if (result.optInt("parse", 0) == 1) {
                hint.visibility = View.GONE
                Toast.makeText(this, "这个源需要嗅探(parse=1),暂不支持", Toast.LENGTH_LONG).show()
                return@call
            }
            hint.visibility = View.GONE
            epIndex = idx
            curUrl = url
            curHeader = result.optJSONObject("header")?.toString() ?: "{}"
            curFormat = result.optString("format")
            updateTitle(); refreshEpBtns()
            startPlay(curUrl, curHeader, pos)
        }
    }

    private fun startPlay(url: String, headerJson: String, pos: Long) {
        val headers = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(headerJson)
            val it = obj.keys()
            while (it.hasNext()) { val k = it.next(); headers[k] = obj.optString(k) }
        } catch (e: Exception) { }
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000).setReadTimeoutMs(30000)
        if (headers.isNotEmpty()) httpFactory.setDefaultRequestProperties(headers)
        player?.release()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .build()
            .also { exo ->
                playerView.player = exo
                videoDecoder = ""; audioDecoder = ""
                exo.addAnalyticsListener(object : AnalyticsListener {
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
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Toast.makeText(this@PlayerActivity,
                            "播放失败: ${error.message}", Toast.LENGTH_LONG).show()
                    }
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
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
                        rotateBtn.text = if (landscape) "竖屏" else "横屏"
                    }
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        refreshPlayBtn()
                        if (isPlaying && controlsShown) poke()
                    }
                })
                exo.setPlaybackSpeed(speed)
                exo.setMediaItem(Ui.mediaItem(url, curFormat))
                if (pos > 0) exo.seekTo(pos)
                exo.prepare()
                exo.play()
            }
        applyRatio()
        refreshPlayBtn()
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun finish() {
        // 把当前集/进度/倍速带回详情页,保持同步
        setResult(RESULT_OK, Intent().apply {
            putExtra("epIndex", epIndex)
            putExtra("pos", player?.currentPosition ?: 0L)
            putExtra("speed", speed)
        })
        super.finish()
    }

    override fun onDestroy() {
        handler.removeCallbacks(hideRunnable)
        player?.release()
        player = null
        super.onDestroy()
    }
}
