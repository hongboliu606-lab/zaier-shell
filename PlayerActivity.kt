package com.zaier.shell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import android.content.pm.ActivityInfo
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
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import tv.danmaku.ijk.media.player.IjkMediaPlayer
import tv.danmaku.ijk.media.player.IMediaPlayer
import tv.danmaku.ijk.media.player.misc.ITrackInfo
import org.json.JSONObject
import kotlin.math.abs

/**
 * 全屏播放页:点屏幕呼出/隐藏控制层(顶部标题+返回、中间上/下集+播放暂停、
 * 底部进度条+菜单行 选集/倍速/屏显/刷新),几秒无操作自动隐藏。
 * 保留左右滑动快进、横竖屏、进度拖动、快进快退10s(PlayerBar)。
 */
class PlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private var ijk: IjkMediaPlayer? = null
    private var kernel = "exo"   // exo / ijk
    private lateinit var ijkSurface: SurfaceView
    private var ijkVideoW = 0
    private var ijkVideoH = 0
    private lateinit var kernelMenuBtn: TextView
    private lateinit var infoMenuBtn: TextView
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
    // 滑动手势模式锁定: ""未定 / seek横滑快进 / volume右半屏纵滑音量 / brightness左半屏纵滑亮度
    private var gestureMode = ""
    private var doubleTapHintUntil = 0L // 双击提示显示到此时刻,抬手时别立刻藏掉
    private var startVolFrac = 0f
    private var startBrightness = 0.5f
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
    private var resolving = false
    private var vodId = ""
    private var endedHandled = false
    private val saveRunnable = object : Runnable {
        override fun run() {
            saveProgress()
            handler.postDelayed(this, 5000)
        }
    }
    private fun curProgressId(): String {
        val ep = episodes.getOrNull(epIndex) ?: return ""
        if (key.isEmpty() || vodId.isEmpty()) return ""
        return Store.progressId(key, vodId, ep.second)
    }
    private fun saveProgress() {
        val c = ctl() ?: return
        val id = curProgressId(); if (id.isEmpty()) return
        try { Store.saveProgress(this, id, c.currentPosition, c.duration) } catch (e: Exception) { }
    }
    private fun onEnded() {
        if (endedHandled) return
        endedHandled = true
        val id = curProgressId()
        if (id.isNotEmpty()) Store.clearProgress(this, id)
        if (key.isEmpty()) return // 直播流结束不自动换台
        val autoNext = getSharedPreferences("zaier", MODE_PRIVATE).getBoolean("auto_next", true)
        if (autoNext && epIndex + 1 < episodes.size) {
            Toast.makeText(this, "自动播放下一集", Toast.LENGTH_SHORT).show()
            resolveAndPlay(epIndex + 1, 0L)
        } else {
            Toast.makeText(this, "已经是最后一集,播放完毕", Toast.LENGTH_SHORT).show()
            setControls(true)
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable {
        if (ctl()?.isPlaying == true) setControls(false)
    }

    /** 当前内核的统一控制接口。 */
    private fun ctl(): PlayCtl? = if (kernel == "ijk") ijk?.let { IjkCtl(it) }
        else player?.let { ExoCtl(it) }

    private class IjkCtl(private val p: IjkMediaPlayer) : PlayCtl {
        override val isPlaying get() = try { p.isPlaying } catch (e: Exception) { false }
        override val duration get() = try { p.duration } catch (e: Exception) { 0L }
        override val currentPosition get() = try { p.currentPosition } catch (e: Exception) { 0L }
        override fun play() { try { p.start() } catch (e: Exception) { } }
        override fun pause() { try { p.pause() } catch (e: Exception) { } }
        override fun seekTo(pos: Long) { try { p.seekTo(pos) } catch (e: Exception) { } }
        override fun setPlaybackSpeed(s: Float) { try { p.setSpeed(s) } catch (e: Exception) { } }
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
        vodId = intent.getStringExtra("vodId") ?: ""
        epIndex = intent.getIntExtra("epIndex", -1)
        try {
            val arr = JSONArray(intent.getStringExtra("episodes") ?: "[]")
            episodes = (0 until arr.length()).map {
                val o = arr.getJSONArray(it); o.optString(0) to o.optString(1)
            }
        } catch (e: Exception) { }
        if (epIndex !in episodes.indices && episodes.isNotEmpty()) epIndex = 0
        ratio = getSharedPreferences("zaier", MODE_PRIVATE)
            .getString("player_ratio", "裁剪") ?: "裁剪"
        kernel = getSharedPreferences("zaier", MODE_PRIVATE)
            .getString("default_player", "exo") ?: "exo"

        val d = { v: Int -> Ui.dp(this, v) }
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply { useController = false }
        root.addView(playerView, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        ijkSurface = SurfaceView(this).apply { visibility = View.GONE }
        root.addView(ijkSurface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        ijkSurface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {
                try { ijk?.setSurface(h.surface) } catch (e: Exception) { }
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) { }
            override fun surfaceDestroyed(h: SurfaceHolder) {
                try { ijk?.setSurface(null) } catch (e: Exception) { }
            }
        })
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
                val p = ctl() ?: return@setOnClickListener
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
        bottomBox.addView(PlayerBar(this, { ctl() }, speed, false))
        val menuRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0x66000000)
            setPadding(d(6), d(1), d(6), d(3))
        }
        fun menu(label: String, click: () -> Unit): TextView =
            menuText(label, 13f).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(d(2), d(4), d(2), d(5))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener { click(); poke() }
            }
        menuRow.addView(menu("选集") { togglePanel("ep") })
        kernelMenuBtn = menu("内核${kernel.uppercase()}") { togglePanel("kernel") }
        menuRow.addView(kernelMenuBtn)
        infoMenuBtn = menu(kernel.uppercase()) { togglePanel("exo") }
        menuRow.addView(infoMenuBtn)
        speedMenuBtn = menu("倍速${speedLabel(speed)}") { togglePanel("speed") }
        menuRow.addView(speedMenuBtn)
        ratioMenuBtn = menu("屏显$ratio") { togglePanel("ratio") }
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

        // 控制层让出状态栏/导航栏,视频本身保持全屏
        root.setOnApplyWindowInsetsListener { _, insets ->
            val top: Int; val bottom: Int
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                top = bars.top; bottom = bars.bottom
            } else {
                @Suppress("DEPRECATION") top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION") bottom = insets.systemWindowInsetBottom
            }
            topBar.setPadding(d(10), d(8) + top, d(10), d(8))
            bottomBox.setPadding(0, 0, 0, bottom)
            (panel.layoutParams as FrameLayout.LayoutParams).bottomMargin = d(96) + bottom
            panel.requestLayout()
            insets
        }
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
                // 点一下出现,再点一下消失
                setControls(!controlsShown)
                if (controlsShown) poke()
                else handler.removeCallbacks(hideRunnable)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                // 双击暂停,再双击播放;中央大图标提示,不动控制层显隐
                if (longPressing || gestureMode.isNotEmpty()) return true
                val c = ctl() ?: return true
                if (c.isPlaying) {
                    c.pause()
                    hint.text = "⏸"
                } else {
                    c.play()
                    hint.text = "▶"
                    if (controlsShown) poke()
                }
                hint.textSize = 44f
                hint.visibility = View.VISIBLE
                doubleTapHintUntil = System.currentTimeMillis() + 700
                hint.postDelayed({
                    if (System.currentTimeMillis() >= doubleTapHintUntil) {
                        hint.visibility = View.GONE
                        hint.textSize = 20f
                    }
                }, 700)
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
                hint.textSize = 20f; hint.text = "${speedLabel(fast)} 快进中"
                hint.visibility = View.VISIBLE
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent,
                                  distanceX: Float, distanceY: Float): Boolean {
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
                        hint.textSize = 20f; hint.text = "🔊 音量 ${(frac * 100).toInt()}%"
                        hint.visibility = View.VISIBLE
                        return true
                    }
                    "brightness" -> {
                        val v = (startBrightness + fracDelta).coerceIn(0.01f, 1f)
                        val lp = window.attributes
                        lp.screenBrightness = v
                        window.attributes = lp
                        hint.textSize = 20f; hint.text = "☀️ 亮度 ${(v * 100).toInt()}%"
                        hint.visibility = View.VISIBLE
                        return true
                    }
                    else -> { // seek 横滑快进/快退
                        val exo = ctl() ?: return false
                        val dur = exo.duration
                        if (dur <= 0) return false
                        val delta = (dx / root.width * 180_000).toLong()
                        seekTarget = (seekStartPos + delta).coerceIn(0L, dur)
                        hint.textSize = 20f; hint.text = "${PlayerBar.fmt(seekTarget)} / ${PlayerBar.fmt(dur)}  " +
                            "${if (delta >= 0) "+" else ""}${delta / 1000}s"
                        hint.visibility = View.VISIBLE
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
                    hint.visibility = View.GONE
                } else if (seekTarget >= 0) {
                    ctl()?.seekTo(seekTarget)
                    seekTarget = -1L
                    hint.postDelayed({ hint.visibility = View.GONE }, 600)
                } else if (gestureMode == "volume" || gestureMode == "brightness") {
                    hint.postDelayed({ hint.visibility = View.GONE }, 600)
                } else if (System.currentTimeMillis() < doubleTapHintUntil) {
                    // 双击提示还没到时,别在抬手时藏掉,交给双击的延时任务收
                } else {
                    hint.visibility = View.GONE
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
            if (it > 0) it else Store.loadProgress(this, curProgressId())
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
        playBtn.text = if (ctl()?.isPlaying == true) "⏸" else "▶"
    }

    private fun refreshEpBtns() {
        prevBtn.alpha = if (epIndex > 0) 1f else 0.35f
        nextBtn.alpha = if (epIndex in 0 until episodes.size - 1) 1f else 0.35f
        // 选集面板开着时同步高亮
        if (::panel.isInitialized && panelKind == "ep" && panel.visibility == View.VISIBLE) {
            panelKind = ""; togglePanel("ep")
        }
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
            "kernel" -> listOf("exo" to "EXO", "ijk" to "IJK").forEach { (k, label) ->
                addChip(label, k == kernel) {
                    panel.visibility = View.GONE; panelKind = ""
                    switchKernel(k)
                }
            }
            "speed" -> floatArrayOf(0.5f, 1f, 1.25f, 1.5f, 2f, 3f, 5f).forEach { s ->
                addChip(speedLabel(s), s == speed) {
                    speed = s
                    ctl()?.setPlaybackSpeed(s)
                    speedMenuBtn.text = "倍速${speedLabel(s)}"
                    panel.visibility = View.GONE; panelKind = ""
                }
            }
            "ratio" -> listOf("9:16", "原屏", "裁剪", "铺满").forEach { r ->
                addChip(r, r == ratio) {
                    ratio = r
                    getSharedPreferences("zaier", MODE_PRIVATE).edit()
                        .putString("player_ratio", r).apply()
                    ratioMenuBtn.text = "屏显$r"
                    applyRatio()
                    panel.visibility = View.GONE; panelKind = ""
                }
            }
        }
        if (kind == "exo") {
            panel.addView(if (kernel == "ijk") ijkInfoView() else exoInfoView())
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

    /** IJK Surface 按屏显比例定框:9:16/原屏 FIT、裁剪 ZOOM、铺满 FILL。 */
    private fun layoutIjk() {
        if (!::ijkSurface.isInitialized || kernel != "ijk") return
        val rw = root.width; val rh = root.height
        if (rw <= 0 || rh <= 0) return
        var w = rw; var h = rh
        val vw = ijkVideoW; val vh = ijkVideoH
        when (ratio) {
            "铺满" -> { }
            "9:16" -> { w = rh * 9 / 16; h = rh; if (w > rw) { w = rw; h = rw * 16 / 9 } }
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

    private fun switchKernel(k: String) {
        if (k == kernel) return
        val pos = ctl()?.currentPosition ?: 0L
        kernel = k
        getSharedPreferences("zaier", MODE_PRIVATE).edit()
            .putString("default_player", k).apply()
        kernelMenuBtn.text = "内核${k.uppercase()}"
        infoMenuBtn.text = k.uppercase()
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
            lines.add("视频解码: 硬解 (MediaCodec,失败自动软解)")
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

    private fun refreshCurrent() {
        if (epIndex in episodes.indices && key.isNotEmpty()) {
            resolveAndPlay(epIndex, ctl()?.currentPosition ?: 0L)
        } else if (curUrl.isNotEmpty()) {
            startPlay(curUrl, curHeader, ctl()?.currentPosition ?: 0L)
        }
    }

    private fun resolveAndPlay(idx: Int, posIn: Long, retried: Boolean = false) {
        val ep = episodes.getOrNull(idx) ?: return
        val pos = if (posIn > 0 || idx == epIndex || key.isEmpty() || vodId.isEmpty()) posIn
            else Store.loadProgress(this, Store.progressId(key, vodId, ep.second))
        resolving = true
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
                            resolving = false
                            hint.visibility = View.GONE
                            Toast.makeText(this, "解析失败: " + SpiderManager.resultError(result, loadErr, "源加载失败"), Toast.LENGTH_LONG).show()
                        }
                    }
                } else {
                    resolving = false
                    hint.visibility = View.GONE
                    Toast.makeText(this, "解析失败: " + SpiderManager.resultError(result, err, "解析返回为空"), Toast.LENGTH_LONG).show()
                }
                return@call
            }
            if (result.optInt("parse", 0) == 1) {
                resolving = false
                hint.visibility = View.GONE
                Toast.makeText(this, "这个源需要嗅探(parse=1),暂不支持", Toast.LENGTH_LONG).show()
                return@call
            }
            resolving = false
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
        endedHandled = false
        if (kernel == "ijk") { startIjk(url, headerJson, pos); return }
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
                            "播放失败: ${error.errorCodeName} ${error.message ?: ""}" +
                                if (ProxyServer.lastSnippet.isNotEmpty())
                                    "\n代理响应: ${ProxyServer.lastSnippet}" else "",
                            Toast.LENGTH_LONG).show()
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
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_ENDED) onEnded()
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

    private fun startIjk(url: String, headerJson: String, pos: Long) {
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
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec", 1L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-auto-rotate", 1L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "mediacodec-handle-resolution-change", 1L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "reconnect", 1L)
            ShellProxy.apply(this)
            ShellProxy.ijkProxyUrl().takeIf { it.isNotEmpty() }?.let {
                p.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "http_proxy", it) }
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "dns_cache_clear", 1L)
            p.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "start-on-prepared", 0L)
            if (ijkSurface.holder.surface?.isValid == true)
                p.setSurface(ijkSurface.holder.surface)
            p.setOnPreparedListener {
                if (pos > 0) p.seekTo(pos)
                try { p.setSpeed(speed) } catch (e: Exception) { }
                p.start(); refreshPlayBtn(); poke()
            }
            p.setOnVideoSizeChangedListener { _, w, h, _, _ ->
                ijkVideoW = w; ijkVideoH = h; layoutIjk()
                if (!manualOrientation && w > 0 && h > 0 &&
                    getSharedPreferences("zaier", MODE_PRIVATE)
                        .getBoolean("auto_orientation", true)) {
                    landscape = w >= h
                    requestedOrientation = if (landscape)
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    rotateBtn.text = if (landscape) "竖屏" else "横屏"
                }
            }
            p.setOnErrorListener { _, what, extra ->
                Toast.makeText(this, "IJK播放失败: $what/$extra", Toast.LENGTH_LONG).show()
                true
            }
            p.setOnCompletionListener { refreshPlayBtn(); onEnded() }
            if (headers.isNotEmpty()) p.setDataSource(url, headers) else p.setDataSource(url)
            p.prepareAsync()
        } catch (e: Exception) {
            Toast.makeText(this, "IJK启动失败: ${SpiderManager.describeError(e)}", Toast.LENGTH_LONG).show()
        }
        applyRatio(); refreshPlayBtn()
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        ctl()?.pause()
    }

    override fun finish() {
        saveProgress()
        // 把当前集/进度/倍速带回详情页,保持同步
        setResult(RESULT_OK, Intent().apply {
            putExtra("epIndex", epIndex)
            putExtra("pos", ctl()?.currentPosition ?: 0L)
            putExtra("speed", speed)
        })
        super.finish()
    }

    override fun onDestroy() {
        saveProgress()
        handler.removeCallbacks(saveRunnable)
        handler.removeCallbacks(hideRunnable)
        player?.release()
        player = null
        ijk?.let { try { it.stop(); it.release() } catch (e: Exception) { } }
        ijk = null
        super.onDestroy()
    }
}
