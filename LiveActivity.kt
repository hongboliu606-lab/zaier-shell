package com.zaier.shell

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import kotlin.math.abs
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.concurrent.thread

/** 直播全屏页:点底部直播直接全屏播放,自动加载直播源播上次/第一个台;
 *  点一下屏幕出选台面板(分组+搜索+频道列表+上一台/下一台),再点消失。
 *  来源:配置 lives 字段 [{name,url,type:0}](m3u/txt 订阅) + 设置手动 live_url。 */
class LiveActivity : Activity() {
    data class Channel(val name: String, val url: String, val group: String)

    private var player: ExoPlayer? = null
    private lateinit var status: TextView
    private lateinit var groupRow: LinearLayout
    private lateinit var listView: ListView
    private lateinit var nowTv: TextView
    private lateinit var panel: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var hint: TextView
    private val channels = mutableListOf<Channel>()
    private var shown = listOf<Channel>()
    private var curGroup = "全部"
    private var curIndex = -1
    private var panelShown = false
    private lateinit var adapter: ChannelAdapter
    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable { setPanel(false) }
    private var gestureMode = "" // brightness/volume/channel
    private var startVolFrac = 0f
    private var startBrightness = 0.5f
    private var channelSwitched = false

    private fun prefs() = getSharedPreferences("zaier", MODE_PRIVATE)
    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        root.addView(playerView)

        // 中央状态提示(加载中/失败)
        status = TextView(this).apply {
            text = "正在加载直播源…"; textSize = 16f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = Ui.round(0x88000000.toInt(), 14, this@LiveActivity)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
        }
        root.addView(status)

        // 顶部栏:返回 + 当前台 + 上一台/下一台(随面板显隐)
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x66000000)
            setPadding(dp(10), dp(8), dp(14), dp(8))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
            visibility = View.GONE
            isClickable = true
        }
        topBar.addView(TextView(this).apply {
            text = "‹ 返回"; textSize = 17f; setTextColor(Color.WHITE)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { finish() }
        })
        nowTv = TextView(this).apply {
            text = "📺 直播"; textSize = 17f; setTextColor(Color.WHITE)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(10), 0, dp(10), 0) }
        }
        topBar.addView(nowTv)
        topBar.addView(Ui.chip(this, "⏮ 上一台").apply {
            setOnClickListener { step(-1); scheduleHide() }
        })
        topBar.addView(Ui.chip(this, "下一台 ⏭").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(10), 0, 0, 0) }
            setOnClickListener { step(1); scheduleHide() }
        })
        root.addView(topBar)

        // 选台面板:右侧半透明,搜索+分组+频道列表
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xB3000000.toInt())
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.42f).toInt(), -1,
                Gravity.END)
            visibility = View.GONE
            isClickable = true
        }
        panel.addView(Ui.label(this, "选台", 18f, true))
        val searchEdit = EditText(this).apply {
            hint = "搜索频道"; setSingleLine(true); textSize = 14f
            setTextColor(Color.WHITE); setHintTextColor(0xCCFFFFFF.toInt())
            background = Ui.round(0x55FFFFFF, 18, this@LiveActivity)
            minHeight = 0; minimumHeight = 0
            setPadding(dp(16), dp(7), dp(16), dp(7))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, dp(8), 0, dp(2)) }
        }
        panel.addView(searchEdit)
        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) {
                renderList(e?.toString()?.trim() ?: ""); scheduleHide()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        val groupScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(8), 0, dp(8))
        }
        groupRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        groupScroll.addView(groupRow)
        panel.addView(groupScroll)
        listView = ListView(this).apply {
            divider = null; clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        adapter = ChannelAdapter(); listView.adapter = adapter
        panel.addView(listView)
        root.addView(panel)

        // 底部小提示
        hint = TextView(this).apply {
            text = "点一下屏幕选台"; textSize = 13f; setTextColor(0xCCFFFFFF.toInt())
            background = Ui.round(0x66000000.toInt(), 12, this@LiveActivity)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                setMargins(0, 0, 0, dp(18)) }
            visibility = View.GONE
        }
        root.addView(hint)
        setContentView(root)

        // 手势:点屏切换选台面板;左1/3上下滑亮度,右1/3上下滑音量,
        // 中间1/3上滑下一台/下滑上一台
        val gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                gestureMode = ""; channelSwitched = false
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
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setPanel(!panelShown); return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent,
                                  distanceX: Float, distanceY: Float): Boolean {
                if (e1 == null || panelShown) return false
                val dx = e2.x - e1.x; val dy = e2.y - e1.y
                if (gestureMode.isEmpty()) {
                    if (abs(dy) < abs(dx) * 1.5f) return false
                    val w = resources.displayMetrics.widthPixels.toFloat()
                    gestureMode = when {
                        e1.rawX < w / 3f -> "brightness"
                        e1.rawX > w * 2f / 3f -> "volume"
                        else -> "channel"
                    }
                }
                val fracDelta = if (root.height > 0) -dy / root.height else 0f
                when (gestureMode) {
                    "volume" -> {
                        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        if (maxVol <= 0) return false
                        val frac = (startVolFrac + fracDelta).coerceIn(0f, 1f)
                        am.setStreamVolume(AudioManager.STREAM_MUSIC,
                            Math.round(frac * maxVol), 0)
                        hint.text = "🔊 音量 ${(frac * 100).toInt()}%"
                        hint.visibility = View.VISIBLE
                    }
                    "brightness" -> {
                        val v = (startBrightness + fracDelta).coerceIn(0.01f, 1f)
                        val lp = window.attributes; lp.screenBrightness = v
                        window.attributes = lp
                        hint.text = "☀️ 亮度 ${(v * 100).toInt()}%"
                        hint.visibility = View.VISIBLE
                    }
                    "channel" -> {
                        if (!channelSwitched && abs(dy) > dp(60)) {
                            channelSwitched = true
                            step(if (dy < 0) 1 else -1)
                            hint.text = if (dy < 0) "⏭ 下一台" else "⏮ 上一台"
                            hint.visibility = View.VISIBLE
                        }
                    }
                }
                return true
            }
        })
        val touch = View.OnTouchListener { _, ev ->
            gesture.onTouchEvent(ev)
            if (ev.action == MotionEvent.ACTION_UP ||
                ev.action == MotionEvent.ACTION_CANCEL) {
                if (gestureMode.isNotEmpty())
                    hint.postDelayed({ hint.visibility = View.GONE }, 600)
                gestureMode = ""
            }
            true
        }
        root.setOnTouchListener(touch)
        playerView.setOnTouchListener(touch)
        listView.setOnItemClickListener { _, _, pos, _ ->
            val ch = shown.getOrNull(pos) ?: return@setOnItemClickListener
            playChannel(channels.indexOf(ch))
            setPanel(false)
        }

        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(30000)
            .setDefaultRequestProperties(mapOf(
                "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"))
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .build()
            .also { exo ->
                playerView.player = exo
                exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        status.text = "播放失败,点屏幕换个台试试"
                        status.visibility = View.VISIBLE
                    }
                    override fun onPlaybackStateChanged(state: Int) {
                        if (state == Player.STATE_READY) {
                            status.visibility = View.GONE
                            hint.visibility = if (panelShown) View.GONE else View.VISIBLE
                            handler.postDelayed({ hint.visibility = View.GONE }, 3000)
                        }
                    }
                })
            }
        loadLives()
    }

    private fun setPanel(show: Boolean) {
        panelShown = show
        panel.visibility = if (show) View.VISIBLE else View.GONE
        topBar.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            hint.visibility = View.GONE
            // 列表滚到当前台
            val pos = shown.indexOfFirst { channels.indexOf(it) == curIndex }
            if (pos >= 0) listView.setSelection(pos)
            scheduleHide()
        } else handler.removeCallbacks(hideRunnable)
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideRunnable)
        handler.postDelayed(hideRunnable, 8000)
    }

    /** 收集订阅:手动 live_url 优先,其次配置 lives 字段。 */
    private fun loadLives() {
        val manual = prefs().getString("live_url", "")?.trim() ?: ""
        val configUrl = prefs().getString("config_url", "") ?: ""
        thread {
            val subs = mutableListOf<Pair<String, String>>()
            if (manual.isNotEmpty()) subs.add("我的订阅" to manual)
            if (configUrl.isNotEmpty()) {
                try {
                    val cfg = SpiderManager.parseConfig(
                        SpiderManager.httpGetBytes(configUrl, 15000))
                    val lives = cfg.optJSONArray("lives")
                    if (lives != null) for (i in 0 until lives.length()) {
                        val l = lives.optJSONObject(i) ?: continue
                        val u = l.optString("url")
                        if (u.isEmpty()) continue
                        subs.add(l.optString("name", "直播") to
                            SpiderManager.resolveUrl(configUrl, u))
                    }
                } catch (e: Exception) { }
            }
            if (subs.isEmpty()) {
                runOnUiThread {
                    status.text = "还没有直播源:去设置里填直播订阅地址,或换带 lives 的接口"
                }
                return@thread
            }
            val all = mutableListOf<Channel>()
            var lastErr = ""
            for ((name, url) in subs) {
                try {
                    val text = String(SpiderManager.httpGetBytes(url, 20000), Charsets.UTF_8)
                    all.addAll(parseSubscription(text, name))
                } catch (e: Exception) { lastErr = e.message ?: "" }
            }
            runOnUiThread {
                if (all.isEmpty()) {
                    status.text = "直播源加载失败${if (lastErr.isNotEmpty()) ": $lastErr" else ""}"
                    return@runOnUiThread
                }
                channels.clear(); channels.addAll(all)
                renderGroups(); renderList("")
                // 自动播放:上次频道,没有就第一个
                val last = prefs().getString("live_last", "") ?: ""
                val idx = channels.indexOfFirst { it.url == last }
                playChannel(if (idx >= 0) idx else 0)
            }
        }
    }

    private fun parseSubscription(text: String, subName: String): List<Channel> {
        val out = mutableListOf<Channel>()
        val lines = text.lines()
        if (text.contains("#EXTINF")) {
            var group = subName
            var name = ""
            for (raw in lines) {
                val line = raw.trim()
                if (line.startsWith("#EXTINF")) {
                    val m = Regex("group-title=\"([^\"]*)\"").find(line)
                    if (m != null && m.groupValues[1].isNotEmpty()) group = m.groupValues[1]
                    name = line.substringAfterLast(",").trim()
                } else if (line.isNotEmpty() && !line.startsWith("#")) {
                    if (name.isNotEmpty()) out.add(Channel(name, line, group))
                    name = ""
                }
            }
        } else {
            var group = subName
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                val parts = line.split(",", limit = 2)
                if (parts.size < 2) continue
                val a = parts[0].trim(); val b = parts[1].trim()
                if (b.startsWith("#genre#")) { group = a; continue }
                val url = b.substringBefore("$").substringBefore("#").trim()
                if (url.startsWith("http")) out.add(Channel(a, url, group))
            }
        }
        return out
    }

    private fun renderGroups() {
        groupRow.removeAllViews()
        val groups = listOf("全部") + channels.map { it.group }.distinct()
        for (g in groups) {
            val btn = TextView(this).apply {
                text = g; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(if (g == curGroup) Color.BLACK else Color.WHITE)
                background = Ui.round(if (g == curGroup) Color.WHITE else 0x55FFFFFF,
                    20, this@LiveActivity)
                setPadding(dp(18), dp(7), dp(18), dp(7))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    setMargins(0, 0, dp(10), 0) }
                setOnClickListener {
                    curGroup = g; renderGroups(); renderList(""); scheduleHide()
                }
            }
            groupRow.addView(btn)
        }
    }

    private fun renderList(kw: String) {
        shown = channels.filter {
            (curGroup == "全部" || it.group == curGroup) &&
                (kw.isEmpty() || it.name.contains(kw, true))
        }
        adapter.notifyDataSetChanged()
    }

    private fun playChannel(idx: Int) {
        val ch = channels.getOrNull(idx) ?: return
        curIndex = idx
        nowTv.text = "▶ ${ch.name}(${ch.group})"
        status.text = "正在加载: ${ch.name}"
        status.visibility = View.VISIBLE
        prefs().edit().putString("live_last", ch.url).apply()
        adapter.notifyDataSetChanged()
        player?.let { exo ->
            exo.setMediaItem(Ui.mediaItem(ch.url, "hls"))
            exo.prepare(); exo.play()
        }
    }

    private fun step(delta: Int) {
        if (channels.isEmpty()) return
        val base = if (curIndex < 0) 0 else curIndex
        playChannel((base + delta + channels.size) % channels.size)
    }

    override fun onBackPressed() {
        if (panelShown) setPanel(false) else super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        if (curIndex >= 0) player?.play()
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(hideRunnable)
        player?.release(); player = null
        super.onDestroy()
    }

    inner class ChannelAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(pos: Int) = shown[pos]
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val ch = shown[pos]
            val playing = channels.getOrNull(curIndex)?.url == ch.url
            val row = LinearLayout(this@LiveActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.round(if (playing) Ui.ACCENT else 0x33FFFFFF,
                    12, this@LiveActivity)
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }
            row.addView(TextView(this@LiveActivity).apply {
                text = (if (playing) "▶ " else "") + ch.name
                textSize = 15f
                setTextColor(if (playing) Color.BLACK else Color.WHITE)
                if (playing) setTypeface(typeface, Typeface.BOLD)
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            row.addView(TextView(this@LiveActivity).apply {
                text = ch.group; textSize = 11f
                setTextColor(if (playing) Color.BLACK else 0xCCFFFFFF.toInt())
            })
            val wrap = FrameLayout(this@LiveActivity)
            wrap.setPadding(0, dp(3), 0, dp(3))
            wrap.addView(row)
            return wrap
        }
    }
}
