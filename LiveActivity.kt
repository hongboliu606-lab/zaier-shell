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
    data class Channel(val name: String, val url: String, val group: String,
                       val ua: String = "", val headers: Map<String, String> = emptyMap())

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
    private var controlShown = false // 右侧点出的全屏控制层(照点播全屏样子)
    private var locked = false
    private lateinit var ctrlLayer: FrameLayout
    private lateinit var ctrlTitle: TextView
    private lateinit var ctrlInfo: TextView
    private lateinit var ctrlPlay: ImageView
    private lateinit var lockBtn: TextView
    private lateinit var adapter: ChannelAdapter
    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable { setPanel(false) }
    // hint 延时隐藏统一走本页 handler(原来手势抬起用 hint.postDelayed,
    // 走的是 View 队列,onDestroy 的 removeCallbacksAndMessages 清不到)
    private val hintHideRunnable = Runnable {
        if (::hint.isInitialized) hint.visibility = View.GONE
    }
    private fun hideHintAfter(ms: Long) {
        handler.removeCallbacks(hintHideRunnable)
        handler.postDelayed(hintHideRunnable, ms)
    }
    // 死台标记:播放失败(缓冲20秒自动下一台/播放错误重试全败)的台记下来,
    // 选台面板灰掉标「播不了」;播成功(STATE_READY)自动清除。
    // 键=频道名+地址,同名不同源(不同地址)互不误伤;持久化到 prefs,
    // 上限1000条先进先出,免得越攒越多。
    private val deadChannels = LinkedHashSet<String>()
    private fun deadKey(ch: Channel) = ch.name + "\n" + ch.url
    private fun isDead(ch: Channel) = deadKey(ch) in deadChannels
    private fun loadDeadChannels() {
        try {
            val arr = org.json.JSONArray(
                prefs().getString("live_dead_channels", "[]") ?: "[]")
            for (i in 0 until arr.length()) arr.optString(i)
                .takeIf { it.isNotEmpty() }?.let { deadChannels.add(it) }
        } catch (e: Exception) { }
    }
    private fun saveDeadChannels() {
        try {
            prefs().edit().putString("live_dead_channels",
                org.json.JSONArray(deadChannels.toList()).toString()).apply()
        } catch (e: Exception) { }
    }
    private fun markDead(ch: Channel) {
        if (!deadChannels.add(deadKey(ch))) return
        while (deadChannels.size > 1000)
            deadChannels.remove(deadChannels.first())
        saveDeadChannels()
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }
    private fun clearDead(ch: Channel) {
        if (!deadChannels.remove(deadKey(ch))) return
        saveDeadChannels()
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }
    private var gestureMode = "" // brightness/volume/channel
    private var startVolFrac = 0f
    private var startBrightness = 0.5f
    private var channelSwitched = false
    private lateinit var playerViewRef: PlayerView
    private var formatRetried = false
    private var failStreak = 0
    private var uaRetry = 0
    private val triedUrls = mutableSetOf<String>()
    private var curChannel: Channel? = null
    private var curFormat = ""
    private var liveStarted = false // 已出画面(缓存/首批频道),后台补齐不打断
    // 缓冲看门狗:20秒没出画面自动下一台(爸爸定)
    private val stallRunnable = Runnable {
        if (isFinishing || isDestroyed) return@Runnable
        val ch = curChannel ?: return@Runnable
        if (player?.playbackState == Player.STATE_READY) return@Runnable
        markDead(ch) // 缓冲20秒没画面:这台(名+地址)标播不了
        failStreak++
        if (failStreak < 10 && channels.size > 1) {
            hint.text = "缓冲20秒没画面,自动下一台"
            hint.visibility = View.VISIBLE
            hideHintAfter(3000)
            step(1)
        } else {
            status.text = "缓冲太久没画面: ${ch.name},点屏幕换个台试试"
            status.visibility = View.VISIBLE
        }
    }
    private fun armStallWatchdog() {
        handler.removeCallbacks(stallRunnable)
        handler.postDelayed(stallRunnable, 20000)
    }
    private val preloadedUrls = mutableSetOf<String>()

    companion object { private val GROUP_TITLE_RE = Regex("group-title=\"([^\"]*)\"") }

    private fun prefs() = getSharedPreferences("zaier", MODE_PRIVATE)
    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this)
        loadDeadChannels()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        playerViewRef = playerView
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
            // 右边让出横屏导航键,不和上一台/下一台重叠切边
            setPadding(dp(14), dp(8), dp(64), dp(8))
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

        // 选台面板(爸爸定版):点屏放大显示,占屏宽六成多;
        // 左列分类上下竖排一类一列,点分类右列上下竖排该类频道,两列都能滚动。
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xB3000000.toInt())
            setPadding(dp(20), dp(4), dp(14), dp(8)) // 爸爸定版:去掉选台标题,搜索/列表再往上拉
            layoutParams = FrameLayout.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.78f).toInt(), -1,
                Gravity.START)
            visibility = View.GONE
            isClickable = true
        }
        val searchEdit = EditText(this).apply {
            hint = "搜索频道"; setSingleLine(true); textSize = 14f
            setTextColor(Color.WHITE); setHintTextColor(0xCCFFFFFF.toInt())
            background = Ui.round(0x55FFFFFF, 18, this@LiveActivity)
            minHeight = 0; minimumHeight = 0
            setPadding(dp(16), dp(7), dp(16), dp(7))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, 0, 0, dp(2)) }
        }
        panel.addView(searchEdit)
        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) {
                renderList(e?.toString()?.trim() ?: ""); scheduleHide()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        // 两列:左分类竖排滚动,右频道竖排滚动
        val columns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f).apply {
                setMargins(0, dp(4), 0, 0) }
        }
        val groupScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, -1, 0.36f)
        }
        groupRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        groupScroll.addView(groupRow)
        columns.addView(groupScroll)
        listView = ListView(this).apply {
            divider = null; clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(0, -1, 0.64f).apply {
                setMargins(dp(12), 0, 0, 0) }
        }
        adapter = ChannelAdapter(); listView.adapter = adapter
        columns.addView(listView)
        panel.addView(columns)
        root.addView(panel)


        // 全屏控制层(爸爸定版):点屏幕右边出这一页,照咱们点播全屏的样子——
        // 顶栏返回+频道名、右上分辨率/时间,中央上一台/暂停/下一台,底栏锁定/选台/刷新。
        // 点左侧出两列选台面板;点空白收起;不自动消失。
        ctrlLayer = FrameLayout(this).apply {
            setBackgroundColor(0x33000000)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            visibility = View.GONE
        }
        val ctrlTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x66000000)
            setPadding(dp(12), dp(5), dp(64), dp(5))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
            isClickable = true
        }
        ctrlTop.addView(TextView(this).apply {
            text = "‹ 返回"; textSize = 14f; setTextColor(Color.WHITE)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { finish() }
        })
        ctrlTitle = TextView(this).apply {
            text = "📺 直播"; textSize = 14f; setTextColor(Color.WHITE)
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(10), 0, dp(10), 0) }
        }
        ctrlTop.addView(ctrlTitle)
        ctrlInfo = TextView(this).apply {
            text = ""; textSize = 12f; setTextColor(Color.WHITE)
            gravity = Gravity.END
        }
        ctrlTop.addView(ctrlInfo)
        ctrlLayer.addView(ctrlTop)
        // 中央三键:图标无背景,和点播全屏一致
        fun centerBtn(kind: Int, desc: String, act: () -> Unit) =
            ImageView(this).apply {
            // 照点播全屏:白图标无背景(不用⏸表情,那个带橙底),36dp比点播44再小点
            setImageDrawable(PlayIcons.drawable(this@LiveActivity, kind, 36, false))
            contentDescription = desc
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                setMargins(dp(22), 0, dp(22), 0) }
            setOnClickListener { act() }
        }
        val ctrlCenter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
        }
        ctrlCenter.addView(centerBtn(PlayIcons.PREV, "上一台") { step(-1); refreshCtrl() })
        ctrlPlay = centerBtn(PlayIcons.PAUSE, "暂停") {
            val pl = player
            if (pl != null) {
                if (pl.isPlaying) pl.pause() else pl.play()
                refreshCtrl()
            }
        }
        ctrlCenter.addView(ctrlPlay)
        ctrlCenter.addView(centerBtn(PlayIcons.NEXT, "下一台") { step(1); refreshCtrl() })
        ctrlLayer.addView(ctrlCenter)
        // 底栏:锁定/选台/刷新,比例匀
        val ctrlBottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x66000000)
            setPadding(dp(16), dp(5), dp(84), dp(6))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
            isClickable = true
        }
        fun bottomBtn(label: String, act: () -> Unit) = TextView(this).apply {
            text = label; textSize = 13f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(5), dp(6), dp(5))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener { act() }
        }
        ctrlBottom.addView(bottomBtn("🔓 锁定") { setLocked(true) })
        ctrlBottom.addView(bottomBtn("☰ 选台") { setControl(false); setPanel(true) })
        ctrlBottom.addView(bottomBtn("⏮ 上一台") { step(-1); refreshCtrl() })
        ctrlBottom.addView(bottomBtn("下一台 ⏭") { step(1); refreshCtrl() })
        // 爸爸定版:换源在刷新前面,折叠能播这个台的全部源,点一下显示列表
        ctrlBottom.addView(bottomBtn("⇄ 换源") { showSourceSwitch() })
        ctrlBottom.addView(bottomBtn("⟳ 刷新") {
            if (curIndex >= 0) playChannel(curIndex); refreshCtrl()
        })
        ctrlLayer.addView(ctrlBottom)
        root.addView(ctrlLayer)
        // 锁定后只剩右下小锁,点它解锁,其余点按滑动都不理
        lockBtn = TextView(this).apply {
            text = "🔒"; textSize = 22f; gravity = Gravity.CENTER
            contentDescription = "解锁"
            background = Ui.round(0x66000000, 22, this@LiveActivity)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(84), dp(18)) }
            visibility = View.GONE
            setOnClickListener { setLocked(false) }
        }
        root.addView(lockBtn)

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
        hideSystemBars() // 爸爸定版:直播全屏不显示手机状态栏/导航键图标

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
                if (locked) return true // 锁定时只认右下小锁
                when {
                    panelShown || controlShown -> {
                        // 点空白收起(面板/控制层本身可点,不会走到这)
                        setPanel(false); setControl(false)
                    }
                    e.rawX < resources.displayMetrics.widthPixels / 2f ->
                        setPanel(true) // 点左侧:两列选台面板
                    else -> setControl(true) // 点右边:全屏控制层
                }
                return true
            }
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent,
                                  distanceX: Float, distanceY: Float): Boolean {
                if (e1 == null || panelShown || locked) return false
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
                    hideHintAfter(600)
                gestureMode = ""
            }
            true
        }
        root.setOnTouchListener(touch)
        playerView.setOnTouchListener(touch)
        listView.setOnItemClickListener { _, _, pos, _ ->
            val ch = shown.getOrNull(pos) ?: return@setOnItemClickListener
            playChannel(channels.indexOf(ch))
            // 选台后面板不自动收,点空白处才收(爸爸定版)
        }

        loadLives()
    }


    /** 换源:同名频道在各订阅/分组里的全部源折叠成列表,点一个切换播放。 */
    private fun showSourceSwitch() {
        val cur = channels.getOrNull(curIndex) ?: return
        fun norm(n: String) = n.replace(Regex("[\\s\\(\\[（【].*$"), "")
            .replace(Regex("[^\\p{L}\\p{N}]"), "").lowercase()
        val key = norm(cur.name)
        val same = channels.withIndex().filter { norm(it.value.name) == key }
        if (same.size <= 1) {
            hint.text = "这个台只有一个源"
            hint.visibility = View.VISIBLE
            hideHintAfter(2000)
            return
        }
        val labels = same.map { (i, ch) ->
            val host = try { java.net.URI(ch.url).host ?: "" } catch (e: Exception) { "" }
            (if (i == curIndex) "▶ " else "") + ch.group +
                (if (host.isNotEmpty()) " · $host" else "") +
                (if (isDead(ch)) " · 播不了" else "")
        }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("换源 · ${cur.name}(共${same.size}个源)")
            .setItems(labels) { _, which ->
                playChannel(same[which].index); refreshCtrl(); hideSystemBars()
            }
            .setNegativeButton("取消", null)
            .setOnDismissListener { hideSystemBars() }
            .show()
    }

    private fun setControl(show: Boolean) {
        hideSystemBars()
        controlShown = show
        if (::ctrlLayer.isInitialized)
            ctrlLayer.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            if (panelShown) setPanel(false)
            hint.visibility = View.GONE
            refreshCtrl()
        }
    }

    private fun refreshCtrl() {
        if (!::ctrlTitle.isInitialized) return
        val ch = channels.getOrNull(curIndex)
        ctrlTitle.text = if (ch == null) "📺 直播"
            else "▶ ${ch.name}(${ch.group})"
        val vs = player?.videoSize
        val res = if (vs != null && vs.width > 0) "${vs.width}×${vs.height}" else ""
        val time = java.text.SimpleDateFormat("HH:mm",
            java.util.Locale.getDefault()).format(java.util.Date())
        ctrlInfo.text = listOf(res, time).filter { it.isNotEmpty() }
            .joinToString("  ")
        ctrlPlay.setImageDrawable(PlayIcons.drawable(this, if (player?.isPlaying == true) PlayIcons.PAUSE else PlayIcons.PLAY, 36, false))
        ctrlPlay.contentDescription =
            if (player?.isPlaying == true) "暂停" else "播放"
    }

    private fun setLocked(on: Boolean) {
        locked = on
        if (on) {
            setPanel(false); setControl(false)
            lockBtn.visibility = View.VISIBLE
            hint.text = "🔒 已锁定,点右下小锁解锁"
            hint.visibility = View.VISIBLE
            hideHintAfter(2000)
        } else {
            lockBtn.visibility = View.GONE
            setControl(true)
        }
    }

    private fun setPanel(show: Boolean) {
        hideSystemBars()
        panelShown = show
        if (show && controlShown) setControl(false)
        panel.visibility = if (show) View.VISIBLE else View.GONE
        topBar.visibility = View.GONE // 面板上移后顶栏不压选台/搜索框
        if (show) {
            hint.visibility = View.GONE
            // 列表滚到当前台
            val curUrl = channels.getOrNull(curIndex)?.url
            val pos = if (curUrl == null) -1 else shown.indexOfFirst { it.url == curUrl }
            if (pos >= 0) listView.setSelection(pos)
            scheduleHide()
        } else handler.removeCallbacks(hideRunnable)
    }

    private fun scheduleHide() {
        // 爸爸定版:不点空白处控制台不隐藏,不再自动消失。
        // 只点空白处(或返回键)才收起面板。
        handler.removeCallbacks(hideRunnable)
    }

    /** 收集订阅:手动 live_url 优先,其次配置 lives 字段。 */
    private fun loadLives() {
        val manual = prefs().getString("live_url", "")?.trim() ?: ""
        val configUrl = prefs().getString("config_url", "") ?: ""
        // 缓存先出画面:上次频道列表秒显示秒播,订阅后台刷新补齐
        val cached = readLiveCache(manual, configUrl)
        if (cached.isNotEmpty()) {
            channels.clear(); channels.addAll(cached)
            renderGroups(); renderList("")
            val last = prefs().getString("live_last", "") ?: ""
            val idx = channels.indexOfFirst { it.url == last }
            liveStarted = true
            playChannel(if (idx >= 0) idx else 0)
            status.text = "正在刷新直播源…"
            status.visibility = View.VISIBLE
        }
        thread {
            // (名称, 地址, ua);type3/csp 直播单独走 jar spider liveContent
            val subs = mutableListOf<Triple<String, String, String>>()
            val cspLives = mutableListOf<Triple<String, String, String>>()
            if (manual.isNotEmpty()) subs.add(Triple("我的订阅", manual, ""))
            if (configUrl.isNotEmpty()) {
                try {
                    val cfg = SpiderManager.parseConfig(
                        SpiderManager.httpGetBytes(configUrl, 15000))
                    val spiderJar = cfg.optString("spider", "")
                    val lives = cfg.optJSONArray("lives")
                    if (lives != null) for (i in 0 until lives.length()) {
                        val l = lives.optJSONObject(i) ?: continue
                        val ua = l.optString("ua").trim()
                        val api = l.optString("api")
                        val u = l.optString("url")
                        if (l.optInt("type", 0) == 3 || api.startsWith("csp_") ||
                            u.startsWith("csp_")) {
                            val cspApi = api.ifEmpty { u }
                            if (cspApi.startsWith("csp_")) {
                                var jar = l.optString("jar").ifEmpty { spiderJar }
                                if (jar.isNotEmpty()) {
                                    val ju = jar.substringBefore(";")
                                    val rest = jar.substringAfter(";", "")
                                    val abs = SpiderManager.resolveUrl(configUrl, ju)
                                    jar = if (rest.isEmpty()) abs else "$abs;$rest"
                                }
                                cspLives.add(Triple(l.optString("name", "直播"),
                                    "jar://$jar#$cspApi",
                                    l.optString("ext")))
                            }
                            continue
                        }
                        if (u.isEmpty()) continue
                        subs.add(Triple(l.optString("name", "直播"),
                            SpiderManager.resolveUrl(configUrl, u), ua))
                    }
                } catch (e: Exception) { }
            }
            if (subs.isEmpty() && cspLives.isEmpty()) {
                if (!liveStarted) runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    status.text = "还没有直播源:去设置里填直播订阅地址,或换带 lives 的接口"
                }
                return@thread
            }
            // 订阅并行拉,哪组先回来哪组先上列表先出画面,不等最慢那组;
            // 已有缓存画面时只补齐列表,不打断正在播的台。
            val jobs = subs.map { (name, url, ua) -> Triple(name, url, ua) to false } +
                cspLives.map { it to true }
            val remaining = java.util.concurrent.atomic.AtomicInteger(jobs.size)
            val fresh = java.util.Collections.synchronizedList(mutableListOf<Channel>())
            for ((job, isCsp) in jobs) {
                thread {
                    var got: List<Channel> = emptyList()
                    var err = ""
                    try {
                        got = if (isCsp) loadCspLive(job.first, job.second, job.third)
                        else parseSubscription(String(
                            SpiderManager.httpGetBytes(job.second, 12000, job.third),
                            Charsets.UTF_8), job.first, job.third)
                    } catch (e: Exception) { err = e.message ?: "" }
                    if (got.isNotEmpty()) fresh.addAll(got)
                    val lastOne = remaining.decrementAndGet() == 0
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (got.isNotEmpty()) {
                            val curUrl = curChannel?.url
                            val seen = channels.map { it.name + "|" + it.url }.toHashSet()
                            channels.addAll(got.filter {
                                (it.name + "|" + it.url) !in seen })
                            renderGroups(); renderList("")
                            if (curUrl != null)
                                curIndex = channels.indexOfFirst { it.url == curUrl }
                            if (!liveStarted && channels.isNotEmpty()) {
                                liveStarted = true
                                val last = prefs().getString("live_last", "") ?: ""
                                val idx = channels.indexOfFirst { it.url == last }
                                playChannel(if (idx >= 0) idx else 0)
                            }
                        }
                        if (lastOne) {
                            if (fresh.isNotEmpty()) {
                                // 全量刷新完以新列表为准(保住正在播的台位置)
                                val curUrl = curChannel?.url
                                channels.clear(); channels.addAll(fresh)
                                renderGroups(); renderList("")
                                if (curUrl != null)
                                    curIndex = channels.indexOfFirst { it.url == curUrl }
                                writeLiveCache(manual, configUrl, fresh)
                                if (!liveStarted && channels.isNotEmpty()) {
                                    liveStarted = true
                                    playChannel(0)
                                }
                            } else if (!liveStarted) {
                                status.text = "直播源加载失败" +
                                    if (err.isNotEmpty()) ": $err" else ""
                                status.visibility = View.VISIBLE
                            }
                        }
                    }
                }
            }
        }
    }

    private fun liveCacheFile(manual: String, configUrl: String) =
        java.io.File(filesDir, "live_cache_" +
            (manual + "|" + configUrl).hashCode() + ".json")

    private fun readLiveCache(manual: String, configUrl: String): List<Channel> {
        return try {
            val f = liveCacheFile(manual, configUrl)
            if (!f.exists()) return emptyList()
            val arr = org.json.JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val h = mutableMapOf<String, String>()
                o.optJSONObject("headers")?.let { ho ->
                    ho.keys().forEach { k -> h[k] = ho.optString(k) } }
                Channel(o.optString("name"), o.optString("url"),
                    o.optString("group"), o.optString("ua"), h)
            }.filter { it.url.startsWith("http") }
        } catch (e: Exception) { emptyList() }
    }

    private fun writeLiveCache(manual: String, configUrl: String,
                               list: List<Channel>) {
        try {
            val arr = org.json.JSONArray()
            for (ch in list) arr.put(org.json.JSONObject()
                .put("name", ch.name).put("url", ch.url)
                .put("group", ch.group).put("ua", ch.ua)
                .put("headers", org.json.JSONObject(ch.headers)))
            liveCacheFile(manual, configUrl).writeText(arr.toString())
        } catch (e: Exception) { }
    }

    /** 换台预加载:当前台出画面后,后台先拉上一台/下一台的清单,
     *  暖好 DNS/连接,真换台时首帧快一截。只拉清单不拉分片,不抢带宽。 */
    private fun preloadAdjacent() {
        if (channels.size < 2 || curIndex < 0) return
        val targets = listOf(
            channels[(curIndex + 1) % channels.size],
            channels[(curIndex - 1 + channels.size) % channels.size])
        for (ch in targets) {
            if (!preloadedUrls.add(ch.url)) continue
            thread {
                try { SpiderManager.httpGetBytes(ch.url, 5000, ch.ua) }
                catch (e: Exception) { }
            }
        }
    }

    /** type3/csp 直播:加载 jar spider 调 liveContent,解析 list 或 m3u/txt 文本。 */
    private fun loadCspLive(name: String, apiUrl: String, ext: String): List<Channel> {
        val key = "live_" + name
        val latch = java.util.concurrent.CountDownLatch(1)
        var loadErr: String? = null
        SpiderManager.loadSpider(this, key, apiUrl, ext) { err ->
            loadErr = err; latch.countDown()
        }
        latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
        if (loadErr != null) throw Exception(loadErr)
        val latch2 = java.util.concurrent.CountDownLatch(1)
        var result: org.json.JSONObject? = null
        var callErr: String? = null
        SpiderManager.call(key, "liveContent",
            org.json.JSONArray().put(ext)) { r, err ->
            result = r; callErr = err; latch2.countDown()
        }
        latch2.await(60, java.util.concurrent.TimeUnit.SECONDS)
        val res = result ?: throw Exception(callErr ?: "liveContent 返回空")
        val out = mutableListOf<Channel>()
        val list = res.optJSONArray("list")
        if (list != null) {
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val group = o.optString("group").ifEmpty {
                    o.optString("genre").ifEmpty { name } }
                val urls = o.optJSONArray("urls")
                if (urls != null) {
                    for (j in 0 until urls.length()) {
                        val u = urls.optString(j)
                        if (u.startsWith("http"))
                            out.add(Channel(o.optString("name"), u, group))
                    }
                } else {
                    val u = o.optString("url")
                    if (u.startsWith("http"))
                        out.add(Channel(o.optString("name"), u, group))
                }
            }
        }
        if (out.isEmpty()) {
            val text = res.optString("value").ifEmpty { res.toString() }
            out.addAll(parseSubscription(text, name, ""))
        }
        return out
    }

    private fun parseSubscription(text: String, subName: String,
                                  subUa: String): List<Channel> {
        val out = mutableListOf<Channel>()
        val lines = text.lines()
        if (text.contains("#EXTINF")) {
            var group = subName
            var name = ""
            var chUa = subUa
            var chHeaders = mutableMapOf<String, String>()
            for (raw in lines) {
                val line = raw.trim()
                if (line.startsWith("#EXTINF")) {
                    val m = GROUP_TITLE_RE.find(line)
                    if (m != null && m.groupValues[1].isNotEmpty()) group = m.groupValues[1]
                    name = line.substringAfterLast(",").trim()
                    chUa = subUa; chHeaders = mutableMapOf()
                } else if (line.startsWith("#EXTVLCOPT:")) {
                    val opt = line.removePrefix("#EXTVLCOPT:")
                    when {
                        opt.startsWith("http-user-agent=") ->
                            chUa = opt.removePrefix("http-user-agent=").trim()
                        opt.startsWith("http-referrer=") ->
                            chHeaders["Referer"] = opt.removePrefix("http-referrer=").trim()
                    }
                } else if (line.startsWith("#EXTHTTP:")) {
                    try {
                        val o = org.json.JSONObject(line.removePrefix("#EXTHTTP:").trim())
                        o.keys().forEach { k ->
                            if (k.equals("User-Agent", true)) chUa = o.optString(k)
                            else chHeaders[k] = o.optString(k)
                        }
                    } catch (e: Exception) { }
                } else if (line.isNotEmpty() && !line.startsWith("#")) {
                    if (name.isNotEmpty()) {
                        val (u, ua2, h2) = splitPipeHeaders(line, chUa, chHeaders)
                        out.add(Channel(name, u, group, ua2, h2))
                    }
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
                if (url.startsWith("http")) {
                    val (u, ua2, h2) = splitPipeHeaders(url, subUa, emptyMap())
                    out.add(Channel(a, u, group, ua2, h2))
                }
            }
        }
        return out
    }

    private fun renderGroups() {
        groupRow.removeAllViews()
        val groups = listOf("全部") + channels.map { it.group }.distinct()
        for (g in groups) {
            val count = if (g == "全部") channels.size
                else channels.count { it.group == g }
            val btn = TextView(this).apply {
                text = "$g\n$count 台"; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(if (g == curGroup) Color.BLACK else Color.WHITE)
                background = Ui.round(if (g == curGroup) Color.WHITE else 0x55FFFFFF,
                    16, this@LiveActivity)
                setPadding(dp(8), dp(10), dp(8), dp(10))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    setMargins(0, 0, dp(4), dp(10)) }
                setOnClickListener {
                    curGroup = g; renderGroups(); renderList(""); listView.setSelection(0); scheduleHide() // 爸爸定版:换分类小分类回顶部,不停上个记忆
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

    /** 频道地址尾巴 |User-Agent=..&Referer=.. 管道头拆出来。 */
    private fun splitPipeHeaders(raw: String, ua: String,
        headers: Map<String, String>): Triple<String, String, Map<String, String>> {
        val idx = raw.indexOf('|')
        if (idx < 0) return Triple(raw.trim(), ua, headers)
        var outUa = ua
        val outH = HashMap(headers)
        for (pair in raw.substring(idx + 1).split("&")) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq).trim()
            val v = try { java.net.URLDecoder.decode(
                pair.substring(eq + 1).trim(), "UTF-8") }
                catch (e: Exception) { pair.substring(eq + 1).trim() }
            if (k.equals("User-Agent", true) || k.equals("ua", true)) outUa = v
            else outH[k] = v
        }
        return Triple(raw.substring(0, idx).trim(), outUa, outH)
    }

    /**
     * 直播格式判定:mp4/mkv/flv 等渐进文件不能强制 HLS(虎牙等源首频道是
     * mp4 占位片,强制 hls 必失败);无扩展名多半重定向到 m3u8,默认 HLS。
     */
    private fun liveFormat(url: String): String {
        val u = url.lowercase().substringBefore("?")
        return when {
            u.endsWith(".mpd") -> "dash"
            u.endsWith(".mp4") || u.endsWith(".mkv") || u.endsWith(".avi") ||
                u.endsWith(".mov") || u.endsWith(".flv") || u.endsWith(".webm") ||
                u.endsWith(".ts") -> ""
            else -> "hls"
        }
    }

    private fun playChannel(idx: Int, keepTried: Boolean = false) {
        val ch = channels.getOrNull(idx) ?: return
        curIndex = idx
        formatRetried = false
        uaRetry = 0
        if (!keepTried) triedUrls.clear()
        triedUrls.add(ch.url)
        nowTv.text = "▶ ${ch.name}(${ch.group})"
        if (controlShown) refreshCtrl()
        status.text = "正在加载: ${ch.name}"
        status.visibility = View.VISIBLE
        prefs().edit().putString("live_last", ch.url).apply()
        adapter.notifyDataSetChanged()
        armStallWatchdog() // 这台20秒没画面自动下一台
        startLive(ch, liveFormat(ch.url))
    }

    /** 复用同一个播放器换台(原来每换台/重试都重建 ExoPlayer,卡顿明显);
     *  频道 ua/headers 通过每台自己的 MediaSource 传入。 */
    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val exo = ExoPlayer.Builder(this)
            .setAudioAttributes(Ui.audioAttributes(), true)
            .setLoadControl(Ui.liveLoadControl())
            .build()
        exo.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (controlShown) refreshCtrl() // 分辨率出来了更新控制层右上
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (controlShown) refreshCtrl()
            }
            override fun onPlayerError(error: PlaybackException) {
                if (isFinishing || isDestroyed) return
                val ch = curChannel ?: return
                var httpCode = 0
                var cause: Throwable? = error.cause
                while (cause != null) {
                    if (cause is androidx.media3.datasource
                            .HttpDataSource.InvalidResponseCodeException) {
                        httpCode = cause.responseCode; break
                    }
                    cause = cause.cause
                }
                // 1) 格式猜错先换一种再试
                if (!formatRetried && httpCode == 0) {
                    formatRetried = true
                    startLive(ch, if (curFormat == "hls") "" else "hls")
                    return
                }
                // 2) 换 UA 再试(有些 IPTV 服务按 UA 放行:bingcha/okhttp)
                val altUas = listOf("bingcha", "okhttp/4.12.0")
                if (uaRetry < altUas.size && altUas[uaRetry] != ch.ua) {
                    val ua = altUas[uaRetry++]
                    status.text = "这台播不了,换个方式重试: ${ch.name}"
                    status.visibility = View.VISIBLE
                    startLive(ch, liveFormat(ch.url), ua)
                    return
                }
                // 3) 同名频道换其它地址/源组(多线路)
                val altIdx = channels.indexOfFirst {
                    it.name == ch.name && it.url !in triedUrls }
                if (altIdx >= 0) {
                    markDead(ch) // 当前地址(名+地址)已确认播不了,同名其它源不误伤
                    status.text = "这台播不了,换线路: ${ch.name}" +
                        "(${channels[altIdx].group})"
                    status.visibility = View.VISIBLE
                    handler.postDelayed({
                        if (!isFinishing && !isDestroyed)
                            playChannel(altIdx, keepTried = true)
                    }, 800)
                    return
                }
                markDead(ch) // 格式/UA/同名线路都试完还失败:标播不了
                failStreak++
                status.text = "播放失败: ${ch.name}" +
                    if (failStreak < 10) ",自动换下一台…" else ",点屏幕换个台试试"
                status.visibility = View.VISIBLE
                if (failStreak < 10 && channels.size > 1)
                    handler.postDelayed({
                        if (!isFinishing && !isDestroyed) step(1)
                    }, 1500)
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_BUFFERING && curIndex >= 0 &&
                    player?.playWhenReady == true) {
                    // 播中卡住缓冲也算:20秒还没恢复自动下一台
                    // (起播阶段不重计时,按选台起算20秒)
                    if (failStreak == 0 && status.visibility != View.VISIBLE)
                        armStallWatchdog()
                }
                if (state == Player.STATE_READY) {
                    handler.removeCallbacks(stallRunnable)
                    failStreak = 0
                    curChannel?.let { clearDead(it) } // 播成功:清除播不了标记
                    preloadAdjacent()
                    status.visibility = View.GONE
                    hint.visibility = if (panelShown) View.GONE else View.VISIBLE
                    hideHintAfter(3000)
                }
            }
        })
        player = exo
        playerViewRef.player = exo
        return exo
    }

    private fun startLive(ch: Channel, format: String, uaOverride: String = "") {
        curChannel = ch; curFormat = format
        val headers = HashMap<String, String>()
        headers["User-Agent"] = uaOverride.ifEmpty { ch.ua.ifEmpty {
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36" } }
        headers["Accept"] = "*/*"
        headers.putAll(ch.headers)
        if (uaOverride.isNotEmpty()) headers["User-Agent"] = uaOverride
        ShellProxy.apply(this) // 直播 EXO 同样走壳子代理
        val httpFactory = Ui.httpFactory(headers)
        val exo = ensurePlayer()
        exo.setMediaSource(DefaultMediaSourceFactory(httpFactory)
            .createMediaSource(Ui.mediaItem(ch.url, format)))
        exo.prepare(); exo.play()
    }

    private fun step(delta: Int) {
        if (channels.isEmpty()) return
        val base = if (curIndex < 0) 0 else curIndex
        playChannel((base + delta + channels.size) % channels.size)
    }

    /** 沉浸式:直播全屏始终隐藏手机状态栏+导航键,控制层/选台面板出现也不显示。 */
    private fun hideSystemBars() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val controller = window.insetsController ?: return
                controller.systemBarsBehavior =
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(android.view.WindowInsets.Type.systemBars())
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility =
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
        if (hasFocus) hideSystemBars()
    }

    override fun onBackPressed() {
        when {
            locked -> setLocked(false)
            panelShown -> setPanel(false)
            controlShown -> setControl(false)
            else -> super.onBackPressed()
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (curIndex >= 0 && !isFinishing) player?.play()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(stallRunnable)
        player?.pause()
    }

    override fun onDestroy() {
        // 本页全部延时都走 handler(看门狗/hide/hint隐藏/换台延时),一并清掉
        handler.removeCallbacksAndMessages(null)
        try { player?.stop() } catch (e: Exception) { }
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
            // 复用 convertView:几千个频道滚动不新建 View,不卡
            val wrap: FrameLayout
            val row: LinearLayout
            val nameTv: TextView
            val groupTv: TextView
            if (convertView is FrameLayout && convertView.childCount > 0) {
                wrap = convertView
                row = wrap.getChildAt(0) as LinearLayout
                nameTv = row.getChildAt(0) as TextView
                groupTv = row.getChildAt(1) as TextView
            } else {
                // 频道名整行显示看全,分组名放第二行小字,不挤名字不截断
                row = LinearLayout(this@LiveActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                }
                nameTv = TextView(this@LiveActivity).apply {
                    textSize = 15f
                    maxLines = 3
                    layoutParams = LinearLayout.LayoutParams(-1, -2)
                }
                groupTv = TextView(this@LiveActivity).apply { textSize = 11f }
                row.addView(nameTv); row.addView(groupTv)
                wrap = FrameLayout(this@LiveActivity)
                wrap.setPadding(0, dp(3), 0, dp(3))
                wrap.addView(row)
            }
            val dead = isDead(ch)
            row.background = Ui.round(when {
                playing -> Ui.ACCENT
                dead -> 0x1AFFFFFF
                else -> 0x33FFFFFF
            }, 12, this@LiveActivity)
            nameTv.text = (if (playing) "▶ " else "") + ch.name +
                (if (dead) " · 播不了" else "")
            nameTv.setTextColor(when {
                playing -> Color.BLACK
                dead -> 0xFF9E9E9E.toInt()
                else -> Color.WHITE
            })
            nameTv.setTypeface(nameTv.typeface,
                if (playing) Typeface.BOLD else Typeface.NORMAL)
            groupTv.text = ch.group
            groupTv.visibility = if (ch.group.isBlank()) View.GONE else View.VISIBLE
            groupTv.setTextColor(when {
                playing -> Color.BLACK
                dead -> 0xFF757575.toInt()
                else -> 0xCCFFFFFF.toInt()
            })
            wrap.alpha = if (dead && !playing) 0.55f else 1f
            wrap.contentDescription = ch.name +
                (if (ch.group.isNotBlank()) ",${ch.group}" else "") +
                (if (dead) ",播不了" else "") +
                (if (playing) ",正在播放" else "")
            return wrap
        }
    }
}
