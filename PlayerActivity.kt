package com.zaier.shell

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import kotlin.math.abs

class PlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var hint: TextView
    private var seekStartPos = 0L
    private var seekTarget = -1L
    private var landscape = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val url = intent.getStringExtra("url") ?: ""
        val headerJson = intent.getStringExtra("header") ?: "{}"
        title = intent.getStringExtra("title") ?: "播放"

        val headers = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(headerJson)
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                headers[k] = obj.optString(k)
            }
        } catch (e: Exception) {
        }

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        val view = PlayerView(this).apply {
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            useController = false
        }
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        root.addView(PlayerBar(this, { player },
            intent.getFloatExtra("speed", 1f)),
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        hint = TextView(this)
        hint.setTextColor(Color.WHITE)
        hint.textSize = 20f
        hint.setBackgroundColor(0x88000000.toInt())
        hint.setPadding(36, 18, 36, 18)
        hint.visibility = android.view.View.GONE
        root.addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        val rotateBtn = Button(this)
        rotateBtn.text = "竖屏"
        rotateBtn.alpha = 0.85f
        val lp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
        lp.setMargins(0, 24, 24, 0)
        root.addView(rotateBtn, lp)
        rotateBtn.setOnClickListener {
            landscape = !landscape
            requestedOrientation = if (landscape)
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            rotateBtn.text = if (landscape) "竖屏" else "横屏"
        }
        setContentView(root)

        // 左右滑动快进/快退:滑动时预览时间,松手跳转
        val gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                seekStartPos = player?.currentPosition ?: 0L
                seekTarget = -1L
                return false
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
                // 滑满屏宽约跳 3 分钟
                val delta = (dx / root.width * 180_000).toLong()
                seekTarget = (seekStartPos + delta).coerceIn(0L, dur)
                hint.text = "${fmt(seekTarget)} / ${fmt(dur)}  ${if (delta >= 0) "+" else ""}${delta / 1000}s"
                hint.visibility = android.view.View.VISIBLE
                return true
            }
        })
        view.setOnTouchListener { v, ev ->
            gesture.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_UP || ev.action == MotionEvent.ACTION_CANCEL) {
                if (seekTarget >= 0) {
                    player?.seekTo(seekTarget)
                    seekTarget = -1L
                    hint.postDelayed({ hint.visibility = android.view.View.GONE }, 600)
                    return@setOnTouchListener true
                }
                hint.visibility = android.view.View.GONE
            }
            false
        }

        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(30000)
        if (headers.isNotEmpty()) httpFactory.setDefaultRequestProperties(headers)

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .build()
            .also { exo ->
                view.player = exo
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        Toast.makeText(this@PlayerActivity,
                            "播放失败: ${error.message}", Toast.LENGTH_LONG).show()
                    }
                })
                exo.setPlaybackSpeed(intent.getFloatExtra("speed", 1f))
                exo.setMediaItem(MediaItem.fromUri(url))
                val pos = intent.getLongExtra("pos", 0L)
                if (pos > 0) exo.seekTo(pos)
                exo.prepare()
                exo.play()
            }
    }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60)
        else "%02d:%02d".format(s / 60, s % 60)
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
