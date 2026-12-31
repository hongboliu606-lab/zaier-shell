package com.zaier.shell

import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.*
import androidx.media3.exoplayer.ExoPlayer

/** 控制条统一接口:EXO/IJK 双内核都接得上。 */
interface PlayCtl {
    val isPlaying: Boolean
    val duration: Long
    val currentPosition: Long
    /** 已缓冲到的位置(ms);拿不到返回 -1,进度条就不画缓冲段,不造假。 */
    val bufferedPosition: Long get() = -1L
    fun play(); fun pause(); fun seekTo(pos: Long); fun setPlaybackSpeed(s: Float)
}
class ExoCtl(private val p: ExoPlayer) : PlayCtl {
    override val isPlaying get() = p.isPlaying
    override val duration get() = p.duration
    override val currentPosition get() = p.currentPosition
    override val bufferedPosition get() = try { p.bufferedPosition } catch (e: Exception) { -1L }
    override fun play() = p.play()
    override fun pause() = p.pause()
    override fun seekTo(pos: Long) = p.seekTo(pos)
    override fun setPlaybackSpeed(s: Float) = p.setPlaybackSpeed(s)
}

/** 播放控制条:快退10s/播放暂停/快进10s/当前时间/可拖进度条/总时长/倍速(最高5x)。
 *  seekOnly=true(全屏):只要 当前时间+进度条+总时长 拉满整行,快进快退靠滑动手势。 */
class PlayerBar(
    ctx: Context,
    private val player: () -> PlayCtl?,
    initialSpeed: Float = 1f,
    showSpeed: Boolean = true,
    private val seekOnly: Boolean = false,
    private val onSpeed: (Float) -> Unit = {}
) : LinearLayout(ctx) {

    private val speeds = floatArrayOf(0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 5f)
    private var speedIdx = speeds.indexOfFirst { it == initialSpeed }.coerceAtLeast(0)
    private val playBtn: ImageView
    private val curText: TextView
    private val durText: TextView
    private val seek: SeekBar
    private val speedBtn: TextView
    private var dragging = false
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 500)
        }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(0x66000000)
        val d = { v: Int -> Ui.dp(ctx, v) }
        setPadding(if (seekOnly) d(12) else d(6), d(0),
            if (seekOnly) d(12) else d(6), d(0))

        fun btn(text: String, size: Float = 15f): TextView = TextView(ctx).apply {
            this.text = text; textSize = size; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(d(6), d(3), d(6), d(3))
        }
        if (!seekOnly) addView(btn("«10s", 12f).apply {
            setOnClickListener { seekBy(-10_000) }
        })
        playBtn = ImageView(ctx).apply {
            setImageDrawable(PlayIcons.drawable(ctx, PlayIcons.PAUSE, 20, false))
            layoutParams = LayoutParams(d(34), d(30))
            setPadding(d(7), d(5), d(7), d(5))
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener {
                val p = player() ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else p.play()
                refresh()
            }
        }
        if (!seekOnly) addView(playBtn)
        if (!seekOnly) addView(btn("10s»", 12f).apply {
            setOnClickListener { seekBy(10_000) }
        })
        curText = btn("00:00", if (seekOnly) 12f else 11f); addView(curText)
        seek = SeekBar(ctx).apply {
            max = 1000
            // 缓冲段:播放进度(青)后面跟一段浅白=已缓冲到的位置,实时涨
            progressTintList = android.content.res.ColorStateList.valueOf(0xFF35C4B5.toInt())
            secondaryProgressTintList =
                android.content.res.ColorStateList.valueOf(0x8CFFFFFF.toInt())
            progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(0x59FFFFFF)
            layoutParams = LayoutParams(0, -2, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        val dur = player()?.duration ?: 0L
                        if (dur > 0) curText.text = fmt(dur * progress / 1000)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { dragging = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    dragging = false
                    val p = player() ?: return
                    val dur = p.duration
                    if (dur > 0 && sb != null) p.seekTo(dur * sb.progress / 1000)
                }
            })
        }
        addView(seek)
        durText = btn("00:00", if (seekOnly) 12f else 11f); addView(durText)
        speedBtn = btn(speedLabel(), 12f).apply {
            setOnClickListener {
                speedIdx = (speedIdx + 1) % speeds.size
                val s = speeds[speedIdx]
                player()?.setPlaybackSpeed(s)
                text = speedLabel()
                onSpeed(s)
            }
        }
        if (showSpeed && !seekOnly) addView(speedBtn)
    }

    private fun speedLabel(): String {
        val s = speeds[speedIdx]
        return (if (s % 1f == 0f) s.toInt().toString() else s.toString()) + "x"
    }

    fun currentSpeed(): Float = speeds[speedIdx]

    /** 外部(⋮ 菜单倍速行)改了倍速后同步按钮显示。 */
    fun syncSpeed(s: Float) {
        val i = speeds.indexOfFirst { it == s }
        if (i >= 0) { speedIdx = i; speedBtn.text = speedLabel() }
    }

    private fun seekBy(delta: Long) {
        val p = player() ?: return
        val dur = if (p.duration > 0) p.duration else Long.MAX_VALUE
        p.seekTo((p.currentPosition + delta).coerceIn(0L, dur))
        refresh()
    }

    private fun refresh() {
        val p = player() ?: return
        playBtn.setImageDrawable(PlayIcons.drawable(context, if (p.isPlaying) PlayIcons.PAUSE else PlayIcons.PLAY, 20, false))
        val dur = p.duration
        if (dur > 0) {
            durText.text = fmt(dur)
            if (!dragging) {
                curText.text = fmt(p.currentPosition)
                seek.progress = (p.currentPosition * 1000 / dur).toInt()
            }
            val buf = p.bufferedPosition
            seek.secondaryProgress = if (buf > 0)
                (buf * 1000 / dur).toInt().coerceIn(0, 1000) else 0
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.post(ticker)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    companion object {
        fun fmt(ms: Long): String {
            val s = (ms / 1000).coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60)
            else "%02d:%02d".format(s / 60, s % 60)
        }
    }
}

/** 自绘播放图标:半透明圆底+白色图形,避开 ⏸ 等 emoji 的橙色方块渲染。 */
object PlayIcons {
    const val PLAY = 0; const val PAUSE = 1; const val PREV = 2; const val NEXT = 3
    const val CAST = 4; const val INFO = 5; const val DOWNLOAD = 6
    const val SLIDERS = 7 // 调节滑杆(全屏菜单)
    fun drawable(ctx: Context, kind: Int, sizeDp: Int, circle: Boolean): Drawable {
        val s = Ui.dp(ctx, sizeDp).coerceAtLeast(8)
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (circle) {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x73000000 }
            c.drawCircle(s / 2f, s / 2f, s / 2f, bg)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            // 没圆背景时白图标靠一层淡淡阴影在亮画面上也看得清
            if (!circle) setShadowLayer(s * 0.045f, 0f, s * 0.02f, 0xB3000000.toInt())
        }
        val cx = s / 2f; val cy = s / 2f
        fun tri(xOff: Float, w: Float, h: Float) {
            val path = Path().apply {
                moveTo(cx + xOff - w / 2, cy - h / 2)
                lineTo(cx + xOff - w / 2, cy + h / 2)
                lineTo(cx + xOff + w / 2, cy)
                close()
            }
            c.drawPath(path, paint)
        }
        fun triL(xOff: Float, w: Float, h: Float) {
            val path = Path().apply {
                moveTo(cx + xOff + w / 2, cy - h / 2)
                lineTo(cx + xOff + w / 2, cy + h / 2)
                lineTo(cx + xOff - w / 2, cy)
                close()
            }
            c.drawPath(path, paint)
        }
        when (kind) {
            PLAY -> tri(s * 0.04f, s * 0.42f, s * 0.5f)
            PAUSE -> {
                val bw = s * 0.13f; val bh = s * 0.46f; val gap = s * 0.11f
                val r = s * 0.03f
                c.drawRoundRect(cx - gap / 2 - bw, cy - bh / 2, cx - gap / 2, cy + bh / 2, r, r, paint)
                c.drawRoundRect(cx + gap / 2, cy - bh / 2, cx + gap / 2 + bw, cy + bh / 2, r, r, paint)
            }
            PREV -> { // 竖线 + 双三角朝左
                c.drawRect(cx - s * 0.30f, cy - s * 0.22f, cx - s * 0.24f, cy + s * 0.22f, paint)
                triL(-s * 0.02f, s * 0.26f, s * 0.42f); triL(s * 0.22f, s * 0.26f, s * 0.42f)
            }
            CAST -> { // 矩形屏 + 左下 WiFi 扇形(参考投屏图标)
                val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = s * 0.07f
                }
                c.drawRoundRect(s * 0.08f, s * 0.16f, s * 0.92f, s * 0.78f, s * 0.06f, s * 0.06f, stroke)
                c.drawCircle(s * 0.22f, s * 0.64f, s * 0.055f, paint)
                for (r in floatArrayOf(0.16f, 0.27f)) {
                    c.drawArc(s * 0.22f - s * r, s * 0.64f - s * r,
                        s * 0.22f + s * r, s * 0.64f + s * r, -90f, 90f, false, stroke)
                }
            }
            INFO -> { // 圆圈 + i
                val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = s * 0.07f
                }
                c.drawCircle(cx, cy, s * 0.40f, stroke)
                c.drawCircle(cx, cy - s * 0.18f, s * 0.055f, paint)
                val bw = s * 0.09f
                c.drawRoundRect(cx - bw / 2, cy - s * 0.05f, cx + bw / 2, cy + s * 0.24f,
                    bw / 2, bw / 2, paint)
            }
            DOWNLOAD -> { // 向下箭头 + 托盘
                val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; style = Paint.Style.STROKE
                    strokeWidth = s * 0.09f; strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                c.drawLine(cx, s * 0.14f, cx, s * 0.58f, stroke)
                val head = Path().apply {
                    moveTo(cx - s * 0.20f, s * 0.40f)
                    lineTo(cx, s * 0.62f)
                    lineTo(cx + s * 0.20f, s * 0.40f)
                }
                c.drawPath(head, stroke)
                val tray = Path().apply {
                    moveTo(s * 0.16f, s * 0.66f)
                    lineTo(s * 0.16f, s * 0.84f)
                    lineTo(s * 0.84f, s * 0.84f)
                    lineTo(s * 0.84f, s * 0.66f)
                }
                c.drawPath(tray, stroke)
            }
            NEXT -> {
                tri(-s * 0.22f, s * 0.26f, s * 0.42f); tri(s * 0.02f, s * 0.26f, s * 0.42f)
                c.drawRect(cx + s * 0.24f, cy - s * 0.22f, cx + s * 0.30f, cy + s * 0.22f, paint)
            }
            SLIDERS -> { // 调节滑杆:三条横线 + 错开的圆钮
                val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE; style = Paint.Style.STROKE
                    strokeWidth = s * 0.08f; strokeCap = Paint.Cap.ROUND
                }
                val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFF222222.toInt() }
                val rows = listOf(0.26f to 0.68f, 0.50f to 0.34f, 0.74f to 0.58f)
                for ((y, kx) in rows) {
                    c.drawLine(s * 0.12f, s * y, s * 0.88f, s * y, stroke)
                    c.drawCircle(s * kx, s * y, s * 0.115f, paint)
                    c.drawCircle(s * kx, s * y, s * 0.045f, hole)
                }
            }
        }
        return BitmapDrawable(ctx.resources, bmp)
    }
}
