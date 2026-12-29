package com.zaier.shell

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

/** 直播页:分组胶囊 + 频道列表,顶部内嵌播放,换台/搜索/全屏。
 *  来源:配置 lives 字段 [{name,url,type:0}](m3u/txt 订阅) + 设置手动 live_url。 */
class LiveActivity : Activity() {
    data class Channel(val name: String, val url: String, val group: String)

    private var player: ExoPlayer? = null
    private lateinit var status: TextView
    private lateinit var groupRow: LinearLayout
    private lateinit var listView: ListView
    private lateinit var nowTv: TextView
    private val channels = mutableListOf<Channel>()
    private var shown = listOf<Channel>()
    private var curGroup = "全部"
    private var curIndex = -1 // 在 channels 中的下标
    private lateinit var adapter: ChannelAdapter

    private fun prefs() = getSharedPreferences("zaier", MODE_PRIVATE)
    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.bgGradient()
        }
        // 顶部栏:返回 + 直播 + 订阅名
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(14), dp(6))
        }
        topBar.addView(TextView(this).apply {
            text = "‹"; textSize = 30f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { finish() }
        })
        topBar.addView(Ui.label(this, "📺 直播", 20f, true))
        nowTv = TextView(this).apply {
            text = ""; textSize = 14f; setTextColor(0xE6FFFFFF.toInt())
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(12), 0, 0, 0) }
        }
        topBar.addView(nowTv)
        root.addView(topBar)

        // 内嵌播放区 16:9
        val playBox = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(-1,
                resources.displayMetrics.widthPixels * 9 / 16)
        }
        val playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        playBox.addView(playerView)
        val fsBtn = TextView(this).apply {
            text = "⛶ 全屏"; textSize = 14f; setTextColor(Color.WHITE)
            background = Ui.roundStroke(18, this@LiveActivity)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            layoutParams = FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(14), dp(12)) }
            setOnClickListener { openFullscreen() }
        }
        playBox.addView(fsBtn)
        root.addView(playBox)

        // 换台行
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(2))
        }
        switchRow.addView(Ui.chip(this, "⏮ 上一台").apply {
            setOnClickListener { step(-1) }
        })
        switchRow.addView(Ui.chip(this, "下一台 ⏭").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(12), 0, 0, 0) }
            setOnClickListener { step(1) }
        })
        root.addView(switchRow)

        // 搜索
        val searchEdit = EditText(this).apply {
            hint = "搜索频道"; setSingleLine(true); textSize = 14f
            setTextColor(Color.WHITE); setHintTextColor(0xCCFFFFFF.toInt())
            background = Ui.round(0x55000000, 18, this@LiveActivity)
            minHeight = 0; minimumHeight = 0
            setPadding(dp(16), dp(7), dp(16), dp(7))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(dp(14), dp(6), dp(14), dp(2)) }
        }
        root.addView(searchEdit)
        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) { renderList(e?.toString()?.trim() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        // 分组胶囊
        val groupScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        groupRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        groupScroll.addView(groupRow)
        root.addView(groupScroll)

        status = TextView(this).apply {
            text = "正在加载直播源…"; textSize = 13f
            setTextColor(0xE6FFFFFF.toInt())
            setPadding(dp(16), dp(2), dp(16), dp(4))
        }
        root.addView(status)

        listView = ListView(this).apply {
            divider = null
            setPadding(dp(12), dp(2), dp(12), dp(10))
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        adapter = ChannelAdapter(); listView.adapter = adapter
        root.addView(listView)

        // 底部导航:影视 / 直播 / 设置
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(10))
        }
        fun navBtn(sym: String, label: String, selected: Boolean, act: () -> Unit) =
            TextView(this).apply {
                text = android.text.SpannableString("$sym\n$label").apply {
                    setSpan(android.text.style.AbsoluteSizeSpan(18, true), 0, sym.length, 0)
                    setSpan(android.text.style.AbsoluteSizeSpan(12, true), sym.length + 1, length, 0)
                }
                gravity = Gravity.CENTER; includeFontPadding = false; setLineSpacing(0f, 1.05f)
                setTextColor(if (selected) Ui.BG_DARK else Color.WHITE)
                if (selected) background = Ui.round(Color.WHITE, 18, this@LiveActivity)
                setPadding(0, dp(4), 0, dp(4))
                layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { setMargins(dp(14), 0, dp(14), 0) }
                setOnClickListener { act() }
            }
        bottom.addView(navBtn("🎬", "影视", false) { finish() })
        bottom.addView(navBtn("📺", "直播", true) { })
        bottom.addView(navBtn("⚙", "设置", false) {
            startActivity(Intent(this, SettingsActivity::class.java)) })
        root.addView(bottom)
        Ui.applyBarInsets(root)
        setContentView(root)

        listView.setOnItemClickListener { _, _, pos, _ ->
            val ch = shown.getOrNull(pos) ?: return@setOnItemClickListener
            playChannel(channels.indexOf(ch))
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
                        status.text = "播放失败,换个台试试: ${error.message}"
                    }
                })
            }
        loadLives()
    }

    /** 收集订阅:手动 live_url 优先,其次配置 lives 字段。 */
    private fun loadLives() {
        val manual = prefs().getString("live_url", "")?.trim() ?: ""
        val configUrl = prefs().getString("config_url", "") ?: ""
        thread {
            val subs = mutableListOf<Pair<String, String>>() // 名称 to 订阅地址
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
                        val abs = SpiderManager.resolveUrl(configUrl, u)
                        subs.add(l.optString("name", "直播") to abs)
                    }
                } catch (e: Exception) { /* 配置拉不到就只用手动订阅 */ }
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
                renderGroups()
                renderList("")
                status.text = "共 ${channels.size} 个频道,点一个开始看"
                val last = prefs().getString("live_last", "") ?: ""
                val idx = channels.indexOfFirst { it.url == last }
                if (idx >= 0) playChannel(idx)
            }
        }
    }

    /** 解析 m3u(#EXTINF group-title)或 txt(分组,#genre# / 频道,地址)。 */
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
                // 地址可能带 $ 备注,取第一段;多地址用 # 分隔也取第一段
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
                text = g; textSize = 15f; gravity = Gravity.CENTER
                setTextColor(if (g == curGroup) Ui.BG_DARK else Color.WHITE)
                background = Ui.round(if (g == curGroup) Color.WHITE else 0x66000000,
                    20, this@LiveActivity)
                setPadding(dp(20), dp(8), dp(20), dp(8))
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    setMargins(0, 0, dp(10), 0) }
                setOnClickListener { curGroup = g; renderGroups(); renderList("") }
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
        nowTv.text = "▶ ${ch.name}"
        status.text = "正在播放: ${ch.name}(${ch.group})"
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

    private fun openFullscreen() {
        val ch = channels.getOrNull(curIndex)
        if (ch == null) {
            Toast.makeText(this, "先选一个频道", Toast.LENGTH_SHORT).show(); return
        }
        player?.pause()
        // 选集=频道列表,全屏里可换台
        val eps = org.json.JSONArray()
        for (c in channels) eps.put(JSONObject().put("name", c.name).put("id", c.url))
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra("url", ch.url)
            putExtra("header", "{}")
            putExtra("format", "hls")
            putExtra("title", ch.name)
            putExtra("episodes", eps.toString())
            putExtra("epIndex", curIndex)
        })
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
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@LiveActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.removeAllViews()
            row.background = Ui.round(if (playing) Ui.ACCENT else 0x44000000, 14, this@LiveActivity)
            row.setPadding(dp(16), dp(11), dp(16), dp(11))
            row.layoutParams = AbsListView.LayoutParams(-1, -2).apply { }
            row.addView(TextView(this@LiveActivity).apply {
                text = (if (playing) "▶ " else "") + ch.name
                textSize = 16f
                setTextColor(if (playing) Ui.BG_DARK else Color.WHITE)
                if (playing) setTypeface(typeface, Typeface.BOLD)
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            row.addView(TextView(this@LiveActivity).apply {
                text = ch.group; textSize = 12f
                setTextColor(if (playing) Ui.BG_DARK else 0xCCFFFFFF.toInt())
            })
            // 行间距用外层 padding 模拟
            val wrap = FrameLayout(this@LiveActivity)
            wrap.setPadding(0, dp(4), 0, dp(4))
            wrap.addView(row)
            return wrap
        }
    }
}
