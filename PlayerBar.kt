package com.zaier.shell

import android.content.Context
import android.graphics.Color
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
    fun play(); fun pause(); fun seekTo(pos: Long); fun setPlaybackSpeed(s: Float)
}
class ExoCtl(private val p: ExoPlayer) : PlayCtl {
    override val isPlaying get() = p.isPlaying
    override val duration get() = p.duration
    override val currentPosition get() = p.currentPosition
    override fun play() = p.play()
    override fun pause() = p.pause()
    override fun seekTo(pos: Long) = p.seekTo(pos)
    override fun setPlaybackSpeed(s: Float) = p.setPlaybackSpeed(s)
}

/** 播放控制条:快退10s/播放暂停/快进10s/当前时间/可拖进度条/总时长/倍速(最高5x)。 */
class PlayerBar(
    ctx: Context,
    private val player: () -> PlayCtl?,
    initialSpeed: Float = 1f,
    showSpeed: Boolean = true,
    private val onSpeed: (Float) -> Unit = {}
) : LinearLayout(ctx) {

    private val speeds = floatArrayOf(1f, 1.25f, 1.5f, 2f, 3f, 5f)
    private var speedIdx = speeds.indexOfFirst { it == initialSpeed }.coerceAtLeast(0)
    private val playBtn: TextView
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
        setBackgroundColor(0x99000000.toInt())
        val d = { v: Int -> Ui.dp(ctx, v) }
        setPadding(d(6), d(2), d(6), d(2))

        fun btn(text: String, size: Float = 15f): TextView = TextView(ctx).apply {
            this.text = text; textSize = size; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(d(8), d(6), d(8), d(6))
        }
        addView(btn("⏪10s", 13f).apply {
            setOnClickListener { seekBy(-10_000) }
        })
        playBtn = btn("⏸", 17f).apply {
            setOnClickListener {
                val p = player() ?: return@setOnClickListener
                if (p.isPlaying) p.pause() else p.play()
                refresh()
            }
        }
        addView(playBtn)
        addView(btn("10s⏩", 13f).apply {
            setOnClickListener { seekBy(10_000) }
        })
        curText = btn("00:00", 12f); addView(curText)
        seek = SeekBar(ctx).apply {
            max = 1000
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
        durText = btn("00:00", 12f); addView(durText)
        speedBtn = btn(speedLabel(), 13f).apply {
            setOnClickListener {
                speedIdx = (speedIdx + 1) % speeds.size
                val s = speeds[speedIdx]
                player()?.setPlaybackSpeed(s)
                text = speedLabel()
                onSpeed(s)
            }
        }
        if (showSpeed) addView(speedBtn)
    }

    private fun speedLabel(): String {
        val s = speeds[speedIdx]
        return (if (s % 1f == 0f) s.toInt().toString() else s.toString()) + "x"
    }

    fun currentSpeed(): Float = speeds[speedIdx]

    private fun seekBy(delta: Long) {
        val p = player() ?: return
        val dur = if (p.duration > 0) p.duration else Long.MAX_VALUE
        p.seekTo((p.currentPosition + delta).coerceIn(0L, dur))
        refresh()
    }

    private fun refresh() {
        val p = player() ?: return
        playBtn.text = if (p.isPlaying) "⏸" else "▶"
        val dur = p.duration
        if (dur > 0) {
            durText.text = fmt(dur)
            if (!dragging) {
                curText.text = fmt(p.currentPosition)
                seek.progress = (p.currentPosition * 1000 / dur).toInt()
            }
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
