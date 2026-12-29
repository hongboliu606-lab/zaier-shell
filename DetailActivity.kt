package com.zaier.shell

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject

class DetailActivity : Activity() {
    private lateinit var key: String
    private lateinit var status: TextView
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var introView: TextView
    private lateinit var lineRow: LinearLayout
    private lateinit var epRow: LinearLayout
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private var flags = listOf<String>()
    private var episodes = listOf<List<Pair<String, String>>>()
    private var curLine = 0
    private var curEp = -1
    private var curUrl = ""
    private var curHeader = "{}"
    private var curFormat = ""
    private var wasPlaying = false
    private var speed = 1f
    private var loadingView: ProgressBar? = null
    private lateinit var playerBox: FrameLayout
    private var pendingFullscreen = false
    private var vodId = ""
    private val saveHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val saveRunnable = object : Runnable {
        override fun run() {
            saveProgress()
            saveHandler.postDelayed(this, 5000)
        }
    }
    private fun curProgressId(): String {
        val ep = episodes.getOrNull(curLine)?.getOrNull(curEp) ?: return ""
        if (key.isEmpty() || vodId.isEmpty()) return ""
        return Store.progressId(key, vodId, ep.second)
    }
    private fun saveProgress() {
        val p = player ?: return
        val id = curProgressId(); if (id.isEmpty()) return
        try { Store.saveProgress(this, id, p.currentPosition, p.duration) } catch (e: Exception) { }
    }
    private fun onEnded() {
        val id = curProgressId()
        if (id.isNotEmpty()) Store.clearProgress(this, id)
        val autoNext = getSharedPreferences("zaier", MODE_PRIVATE).getBoolean("auto_next", true)
        val eps = episodes.getOrNull(curLine) ?: emptyList()
        if (autoNext && curEp + 1 < eps.size) {
            status.text = "自动播放下一集…"
            playEp(curLine, curEp + 1)
        } else {
            status.text = "已经是最后一集,播放完毕"
            Toast.makeText(this, "已经是最后一集,播放完毕", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this)
        speed = getSharedPreferences("zaier", MODE_PRIVATE).getFloat("default_speed", 1f)
        key = intent.getStringExtra("key") ?: ""
        vodId = intent.getStringExtra("vodId") ?: ""
        val vodName = intent.getStringExtra("vodName") ?: "详情"
        val siteName = intent.getStringExtra("siteName") ?: ""
        title = vodName
        val d = { v: Int -> Ui.dp(this, v) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.detailGradient()
        }
        // 顶部内嵌播放器 16:9 黑底 + 右下角全屏按钮
        playerBox = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply {
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            useController = false
        }
        val screenW = resources.displayMetrics.widthPixels
        playerBox.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, screenW * 9 / 16)
        playerBox.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        val fullBtn = Button(this).apply {
            text = "⛶ 全屏"; isAllCaps = false; textSize = 15f
            setTextColor(Color.WHITE)
            background = Ui.roundStroke(20, this@DetailActivity)
            setPadding(d(18), d(6), d(18), d(6)); minHeight = 0; minimumHeight = 0
            setOnClickListener { goFullscreen() }
        }
        val loading = ProgressBar(this).apply { visibility = View.VISIBLE }
        playerBox.addView(loading, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        loadingView = loading
        playerBox.addView(fullBtn, FrameLayout.LayoutParams(-2, -2,
            Gravity.TOP or Gravity.START))
        // 恢复上次拖到的位置;没拖过则默认右下角(避开控制条)
        playerBox.post {
            val prefs = getSharedPreferences("zaier", MODE_PRIVATE)
            val lp = fullBtn.layoutParams as FrameLayout.LayoutParams
            lp.leftMargin = prefs.getInt("full_btn_x",
                playerBox.width - fullBtn.width - d(14)).coerceIn(0, maxOf(0, playerBox.width - fullBtn.width))
            lp.topMargin = prefs.getInt("full_btn_y",
                playerBox.height - fullBtn.height - d(52)).coerceIn(0, maxOf(0, playerBox.height - fullBtn.height))
            fullBtn.layoutParams = lp
        }
        var downRawX = 0f; var downRawY = 0f
        var startLeft = 0; var startTop = 0; var dragging = false
        fullBtn.setOnTouchListener { v, ev ->
            val lp = v.layoutParams as FrameLayout.LayoutParams
            when (ev.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX; downRawY = ev.rawY
                    startLeft = lp.leftMargin; startTop = lp.topMargin
                    dragging = false; true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX; val dy = ev.rawY - downRawY
                    if (!dragging && kotlin.math.hypot(dx, dy) > d(10)) dragging = true
                    if (dragging) {
                        lp.leftMargin = (startLeft + dx.toInt())
                            .coerceIn(0, maxOf(0, playerBox.width - v.width))
                        lp.topMargin = (startTop + dy.toInt())
                            .coerceIn(0, maxOf(0, playerBox.height - v.height))
                        v.layoutParams = lp
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        getSharedPreferences("zaier", MODE_PRIVATE).edit()
                            .putInt("full_btn_x", lp.leftMargin)
                            .putInt("full_btn_y", lp.topMargin).apply()
                    } else v.performClick()
                    true
                }
                else -> false
            }
        }
        playerBox.addView(PlayerBar(this, { player?.let { ExoCtl(it) } }, speed) { speed = it },
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(playerBox)

        val pad = d(18)
        titleView = Ui.label(this, vodName, 26f, true).apply {
            setPadding(pad, d(16), pad, d(4))
        }
        metaView = Ui.label(this, if (siteName.isNotEmpty()) "站源：$siteName" else "", 16f)
            .apply { setPadding(pad, 0, pad, d(6)) }
        status = Ui.label(this, "正在加载详情…", 14f).apply {
            setPadding(pad, 0, pad, d(6)); alpha = 0.85f
        }
        val lineLabel = Ui.label(this, "线路", 20f, true).apply {
            setPadding(pad, d(8), pad, d(8))
        }
        val lineScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(pad, 0, pad, 0)
        }
        lineRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lineScroll.addView(lineRow)
        val epLabel = Ui.label(this, "选集", 20f, true).apply {
            setPadding(pad, d(14), pad, d(8))
        }
        val epScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(pad, 0, pad, d(6))
        }
        epRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        epScroll.addView(epRow)
        introView = Ui.label(this, "", 15f).apply {
            setPadding(pad, d(4), pad, d(16)); maxLines = 4
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val favBtn = Ui.chip(this, if (Store.isFav(this, key, vodId)) "★ 已收藏" else "☆ 收藏")
        favBtn.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            setMargins(pad, d(6), 0, d(2)) }
        favBtn.setOnClickListener {
            Store.addFav(this, Store.item(key, vodId, titleView.text.toString(),
                intent.getStringExtra("pic") ?: "", siteName,
                intent.getStringExtra("apiUrl") ?: "",
                intent.getStringExtra("ext") ?: ""))
            favBtn.text = "★ 已收藏"
            Toast.makeText(this, "已收藏", Toast.LENGTH_SHORT).show()
        }
        root.addView(titleView); root.addView(metaView); root.addView(favBtn)
        root.addView(status)
        root.addView(lineLabel); root.addView(lineScroll)
        root.addView(epLabel); root.addView(epScroll)
        root.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) })
        root.addView(introView)
        Ui.applyBarInsets(root)
        setContentView(root)

        

        val args = JSONArray().put(JSONArray().put(vodId))
        SpiderManager.call(key, "detailContent", args) { result, err ->
            val vod = result?.optJSONArray("list")?.optJSONObject(0)
            if (vod == null) {
                status.text = "详情加载失败: " + SpiderManager.resultError(result, err, "详情返回为空")
                return@call
            }
            titleView.text = vod.optString("vod_name", vodName)
            title = titleView.text
            val remarks = vod.optString("vod_remarks")
            if (remarks.isNotEmpty() && siteName.isEmpty()) metaView.text = remarks
            val intro = vod.optString("vod_content").trim()
            introView.text = if (intro.isNotEmpty()) "简介\n$intro" else ""
            parseLines(vod)
        }
    }

    private fun parseLines(vod: JSONObject) {
        flags = vod.optString("vod_play_from").split("$$$")
        episodes = vod.optString("vod_play_url").split("$$$").map { line ->
            line.split("#").filter { it.isNotEmpty() }.map { ep ->
                ep.substringBefore("$", ep) to ep.substringAfter("$", ep)
            }
        }
        if (episodes.all { it.isEmpty() }) {
            status.text = "没有可播放的集数"
            return
        }
        showLine(0)
        playEp(0, 0)
    }

    private fun showLine(i: Int) {
        curLine = i
        lineRow.removeAllViews()
        flags.forEachIndexed { idx, flag ->
            val btn = Ui.chip(this, flag.ifEmpty { "线路${idx + 1}" })
            if (idx == i) {
                btn.background = Ui.round(Ui.BG_DARK, 10, this)
                btn.setTextColor(Ui.ACCENT)
            }
            btn.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, Ui.dp(this@DetailActivity, 10), 0)
            }
            btn.setOnClickListener { showLine(idx) }
            lineRow.addView(btn)
        }
        val eps = episodes.getOrNull(i) ?: emptyList()
        epRow.removeAllViews()
        eps.forEachIndexed { idx, ep ->
            val btn = Ui.chip(this, ep.first)
            if (i == curLine && idx == curEp) {
                btn.background = Ui.round(Ui.BG_DARK, 10, this)
                btn.setTextColor(Ui.ACCENT)
            }
            btn.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, Ui.dp(this@DetailActivity, 10), 0)
            }
            btn.setOnClickListener {
                if (i == curLine && idx == curEp && curUrl.isNotEmpty()) goFullscreen()
                else { pendingFullscreen = true; playEp(i, idx) }
            }
            epRow.addView(btn)
        }
    }

    private fun playEp(line: Int, epIdx: Int) {
        val ep = episodes.getOrNull(line)?.getOrNull(epIdx) ?: return
        if (line != curLine || epIdx != curEp) saveProgress()
        curLine = line; curEp = epIdx
        showLine(line)
        status.text = "正在解析 ${ep.first} …"
        val flag = flags.getOrNull(line) ?: ""
        val args = JSONArray().put(flag).put(ep.second).put(JSONArray())
        SpiderManager.call(key, "playerContent", args) { result, err ->
            if (isFinishing || isDestroyed) return@call
            if (result == null) {
                pendingFullscreen = false
                status.text = "解析失败: " + SpiderManager.resultError(result, err, "解析返回为空")
                return@call
            }
            val url = result.optString("url")
            if (result.optInt("parse", 0) == 1 || url.isEmpty()) {
                pendingFullscreen = false
                status.text = "这个源需要嗅探(parse=1),简易版暂不支持,换一集或换个站试试"
                return@call
            }
            curUrl = url
            curHeader = result.optJSONObject("header")?.toString() ?: "{}"
            curFormat = result.optString("format")
            status.text = "正在播放 ${ep.first}"
            Store.addRecent(this, Store.item(key,
                intent.getStringExtra("vodId") ?: "", titleView.text.toString(),
                intent.getStringExtra("pic") ?: "",
                intent.getStringExtra("siteName") ?: "",
                intent.getStringExtra("apiUrl") ?: "",
                intent.getStringExtra("ext") ?: ""))
            val resumePos = if (pendingPos > 0) pendingPos
                else Store.loadProgress(this, curProgressId())
            pendingPos = 0L
            startInline(url, curHeader, resumePos)
            if (pendingFullscreen) { pendingFullscreen = false; goFullscreen() }
        }
    }

    private fun startInline(url: String, headerJson: String, pos: Long = 0L) {
        val headers = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(headerJson)
            val it = obj.keys()
            while (it.hasNext()) { val k = it.next(); headers[k] = obj.optString(k) }
        } catch (e: Exception) { }
        ShellProxy.apply(this) // 小屏 EXO 同样走壳子代理
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000).setReadTimeoutMs(30000)
        if (headers.isNotEmpty()) httpFactory.setDefaultRequestProperties(headers)
        // 每集重建播放器以带上新 header 并挂监听(播完自动下一集靠它)
        player?.release()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory)).build()
            .also { exo ->
                playerView.player = exo
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        loadingView?.visibility = View.GONE
                        status.text = "播放失败: ${error.errorCodeName} ${error.message ?: ""}" +
                            if (ProxyServer.lastSnippet.isNotEmpty())
                                "\n代理响应: ${ProxyServer.lastSnippet}" else ""
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        loadingView?.visibility =
                            if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                        if (state == Player.STATE_BUFFERING)
                            status.text = "缓冲中… ${exo.bufferedPercentage}%"
                        if (state == Player.STATE_ENDED) onEnded()
                    }
                })
            }
        loadingView?.visibility = View.VISIBLE
        player?.apply {
            setPlaybackSpeed(speed)
            setMediaItem(Ui.mediaItem(url, curFormat))
            if (pos > 0) seekTo(pos)
            prepare(); play()
        }
    }

    private fun goFullscreen() {
        if (curUrl.isEmpty()) {
            Toast.makeText(this, "还没开始播放", Toast.LENGTH_SHORT).show()
            return
        }
        saveProgress()
        wasPlaying = player?.isPlaying == true
        val pos = player?.currentPosition ?: 0L
        player?.pause()
        val epsJson = JSONArray().apply {
            (episodes.getOrNull(curLine) ?: emptyList()).forEach { ep ->
                put(JSONArray().put(ep.first).put(ep.second))
            }
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent(this, PlayerActivity::class.java).apply {
            putExtra("url", curUrl)
            putExtra("header", curHeader)
            putExtra("format", curFormat)
            putExtra("title", title.toString())
            putExtra("pos", pos)
            putExtra("speed", speed)
            putExtra("key", key)
            putExtra("apiUrl", intent.getStringExtra("apiUrl") ?: "")
            putExtra("ext", intent.getStringExtra("ext") ?: "")
            putExtra("flag", this@DetailActivity.flags.getOrNull(curLine) ?: "")
            putExtra("episodes", epsJson.toString())
            putExtra("epIndex", curEp)
            putExtra("vodId", vodId)
        }, 1)
    }

    private var pendingPos = 0L

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || data == null) return
        speed = data.getFloatExtra("speed", speed)
        val ep = data.getIntExtra("epIndex", curEp)
        val pos = data.getLongExtra("pos", 0L)
        if (ep != curEp && ep >= 0) {
            pendingPos = pos
            playEp(curLine, ep)
        } else if (pos > 0) {
            player?.seekTo(pos)
        }
    }

    override fun onResume() {
        super.onResume()
        if (wasPlaying) player?.play()
        saveHandler.removeCallbacks(saveRunnable)
        saveHandler.postDelayed(saveRunnable, 5000)
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        saveHandler.removeCallbacks(saveRunnable)
        wasPlaying = player?.isPlaying == true
        player?.pause()
    }

    override fun onDestroy() {
        saveProgress()
        saveHandler.removeCallbacks(saveRunnable)
        player?.release(); player = null
        super.onDestroy()
    }
}
