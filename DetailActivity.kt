package com.zaier.shell

import android.app.Activity
import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.util.Rational
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionOverride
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
    private lateinit var lineLabel: TextView
    private var curApiUrl = ""
    private var curExt = ""
    private val triedSiteKeys = mutableSetOf<String>()
    private var autoSwitching = false
    private var autoSwitchSeq = 0
    private var manualSeq = 0 // 长按剧名手动选源搜索序号,关弹窗即作废旧回调
    companion object {
        // 长按剧名选源结果缓存(进程内,退详情重进也算):同一部剧+同一接口
        // 10 分钟内再长按直接出上次列表,不全站重搜;过期/换剧/换接口重搜。
        // 只存上次一部的结果;knownCurrent 是上次搜索时的当前源(当时没参与
        // 搜索,切走后再长按它要能选回来),complete=false 是关弹窗时没找完
        // 的半截结果(只在已找到至少一个源时才存,免得空列表卡住 10 分钟)。
        private var manualCacheKey = ""
        private var manualCacheAt = 0L
        private var manualCacheComplete = false
        private var manualCacheRows =
            emptyList<Triple<SpiderManager.SiteEntry, JSONObject, Boolean>>()
        private var manualCacheLabels = emptyList<String>()
        private var manualCacheCurrent:
            Pair<SpiderManager.SiteEntry, JSONObject>? = null
    }
    // 手动换源要接的集:集名/集序/位置,新源详情回来在 parseLines 里对上同一集
    private var manualEpName = ""
    private var manualEpIndex = -1
    private var manualPos = 0L
    private var hasManualTarget = false
    private var watchSeq = 0 // 出画面看门狗序号
    private lateinit var epRow: LinearLayout
    private lateinit var epLabel: TextView
    private var epExpanded = false // 选集默认折叠,点标题展开竖排
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private var flags = listOf<String>()
    private var episodes = listOf<List<Pair<String, String>>>()
    private var curLine = 0 // 正在播/正在解析的线路(集数唯一真相)
    private var curEp = -1
    private var viewLine = 0 // 选集区正在看的线路,点线路只看不播,不许改curLine
    private var playSeq = 0 // 切集序号:旧解析回调回来直接扔,防播A集显示B集
    private var resolvingEp = false // 解析中:播放器里还是旧集,禁止存进度到新集名下
    private var playingLine = -1 // 播放器里真正在播的线路/集
    private var playingEp = -1
    private var endedHandled = false // 一集播完只处理一次,防重复ENDED跳集
    private var curUrl = ""
    private var prefetchKey = ""
    private var prefetchUrl = ""
    private var prefetchHeader = "{}"
    private var prefetchFormat = ""
    private var prefetchAt = 0L
    private var curHeader = "{}"
    private var curFormat = ""
    private var wasPlaying = false
    private var speed = 1f
    private var loadingView: ProgressBar? = null
    private lateinit var playerBox: FrameLayout
    private var detailBar: PlayerBar? = null
    private lateinit var detailRoot: LinearLayout
    private lateinit var danmakuLayer: FrameLayout
    private lateinit var detailTopBar: LinearLayout
    private lateinit var qualityView: TextView // 小屏左上角真分辨率

    private fun updateQuality(w: Int, h: Int) {
        if (!::qualityView.isInitialized) return
        val show = getSharedPreferences("zaier", MODE_PRIVATE)
            .getBoolean("show_quality", true)
        if (show && w > 0 && h > 0) {
            qualityView.text = "${w}×${h}"
            qualityView.contentDescription = "画质 ${w}×${h}"
            qualityView.visibility = View.VISIBLE
        } else if (!show) qualityView.visibility = View.GONE
    }
    private lateinit var detailTopTitle: TextView
    private var detailTopShown = true
    private val detailHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val detailHideTop = Runnable { setDetailTop(false) }
    private var castingDevice: Dlna.Device? = null
    private var exoListener: Player.Listener? = null
    private var lastHeaderJson: String? = null
    private var inPip = false
    private var pendingFullscreen = false
    private var epTapArmed = "" // 选集第一下只选集小屏播,第二下点同一集才全屏
    private var pendingKernel = ""
    private var sniffCancel: (() -> Unit)? = null
    private var sniffToken = 0
    // 拿到图片/坏清单的兜底链:0正常 1重新解析 2嗅探 3换线路,防死循环
    private var curFallback = 0
    private var badHandling = false
    private val triedLines = mutableSetOf<Int>()
    // 已出画面正常播过:中途短暂缓冲/报错先同线路重连,不马上切线路/切源
    private var playedOk = false
    private var stallSeq = 0 // 中途卡死看门狗序号
    private var stallArmed = false
    private var recoverTries = 0 // 中途报错同线路重连次数
    private var lastRecoverAt = 0L
    private var vodId = ""
    // 列表上下文(主页/搜索带入):观看中按列表顺序切上一位/下一位主播,不用返回列表
    private var siblings = listOf<Triple<String, String, String>>() // id/名字/海报
    private var siblingIndex = -1
    private var curPic = ""
    private var curSiteName = ""
    private var detailSeq = 0 // 快速连切主播时只认最后一次详情返回
    private var detailOk = false // 详情加载成功才可能显示上一位/下一位
    private var batchResolving = false // 批量逐集解析中,防重复点
    private lateinit var sibRow: LinearLayout
    private lateinit var prevSibBtn: Button
    private lateinit var nextSibBtn: Button
    private lateinit var lowerScroll: ScrollView
    private val saveHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val saveRunnable = object : Runnable {
        override fun run() {
            saveProgress()
            saveHandler.postDelayed(this, 5000)
        }
    }
    private fun curProgressId(): String {
        val ep = episodes.getOrNull(curLine)?.getOrNull(curEp) ?: return ""
        if (key.isEmpty()) return ""
        // vodId 为空的源用剧名兜底,不然进度根本存不下
        val vid = vodId.ifEmpty {
            if (::titleView.isInitialized) titleView.text.toString() else "" }
        if (vid.isEmpty()) return ""
        return Store.progressId(key, vid, ep.first)
    }
    private fun saveProgress() {
        // 解析新集时播放器里还是旧集:这时存会把旧集位置写到新集名下,记忆全乱
        if (resolvingEp || playingLine != curLine || playingEp != curEp) return
        val p = player ?: return
        val id = curProgressId(); if (id.isEmpty()) return
        try { Store.saveProgress(this, id, p.currentPosition, p.duration) } catch (e: Exception) { }
    }
    private fun onEnded() {
        if (endedHandled || resolvingEp) return
        endedHandled = true
        val id = curProgressId()
        if (id.isNotEmpty()) Store.clearProgress(this, id)
        val autoNext = getSharedPreferences("zaier", MODE_PRIVATE).getBoolean("auto_next", true)
        val eps = episodes.getOrNull(curLine) ?: emptyList()
        if (autoNext && curEp + 1 < eps.size) {
            status.text = "自动播放下一集…"
            playEp(curLine, curEp + 1, startPos = 0L) // 自动下一集从头,不读它旧进度
        } else if (autoNext && isLiveStreamer() && siblingIndex + 1 < siblings.size) {
            // 直播类单集播完(主播下播):自动切下一位,不用返回列表
            status.text = "自动播放下一位…"
            switchSiblingTo(siblingIndex + 1)
        } else {
            status.text = "已经是最后一集,播放完毕"
            Toast.makeText(this, "已经是最后一集,播放完毕", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Ui.detailAlive = true
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this)
        speed = getSharedPreferences("zaier", MODE_PRIVATE).getFloat("default_speed", 1f)
        key = intent.getStringExtra("key") ?: ""
        vodId = intent.getStringExtra("vodId") ?: ""
        val vodName = intent.getStringExtra("vodName") ?: "详情"
        val siteName = intent.getStringExtra("siteName") ?: ""
        curSiteName = siteName
        curPic = intent.getStringExtra("pic") ?: ""
        curApiUrl = intent.getStringExtra("apiUrl") ?: ""
        curExt = intent.getStringExtra("ext") ?: ""
        try {
            val arr = JSONArray(intent.getStringExtra("siblings") ?: "[]")
            siblings = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Triple(o.optString("id"), o.optString("name"), o.optString("pic"))
            }
        } catch (e: Exception) { }
        siblingIndex = intent.getIntExtra("siblingIndex", -1)
        if (siblingIndex !in siblings.indices) { siblings = emptyList(); siblingIndex = -1 }
        title = vodName
        val d = { v: Int -> Ui.dp(this, v) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.detailGradient()
        }
        detailRoot = root
        // 顶部内嵌播放器 16:9 黑底 + 右下角全屏按钮
        playerBox = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply {
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            useController = false
            contentDescription = "播放画面,点按显示或隐藏顶栏"
        }
        val screenW = resources.displayMetrics.widthPixels
        playerBox.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, screenW * 9 / 16)
        playerBox.addView(playerView, FrameLayout.LayoutParams(-1, -1))
        val fullBtn = Button(this).apply {
            text = Ui.t(this@DetailActivity, "⛶ 全屏"); isAllCaps = false; textSize = 15f
            contentDescription = "全屏播放,可拖动位置"
            setTextColor(Color.WHITE)
            background = Ui.roundStroke(20, this@DetailActivity)
            setPadding(d(18), d(6), d(18), d(6)); minHeight = 0; minimumHeight = 0
            setOnClickListener { goFullscreen() }
        }
        val loading = ProgressBar(this).apply {
            visibility = View.VISIBLE; contentDescription = "正在加载"
        }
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
        val bar = PlayerBar(this, { player?.let { ExoCtl(it) } }, speed) { speed = it }
        detailBar = bar
        playerBox.addView(bar,
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        // 弹幕层(开关在 ⋮ 菜单,当前源无弹幕数据时只飘系统提示)
        danmakuLayer = FrameLayout(this).apply {
            visibility = if (getSharedPreferences("zaier", MODE_PRIVATE)
                    .getBoolean("danmaku_on", false)) View.VISIBLE else View.GONE
            isClickable = false
        }
        playerBox.addView(danmakuLayer, FrameLayout.LayoutParams(-1, -1))
        // 小屏顶栏:返回/剧名集数(跑马灯)/投屏/下载/ⓘ/⋮,点小屏显隐
        detailTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x99000000.toInt())
            setPadding(d(6), d(4), d(6), d(4))
            isClickable = true
        }
        detailTopBar.addView(TextView(this).apply {
            text = "‹返回"; textSize = 15f; setTextColor(Color.WHITE)
            contentDescription = "返回"
            setPadding(d(6), d(4), d(6), d(4))
            setOnClickListener { finish() }
        })
        detailTopTitle = TextView(this).apply {
            text = vodName; textSize = 15f; setTextColor(Color.WHITE)
            maxLines = 1; isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isFocusable = true; isFocusableInTouchMode = true
            minWidth = 0
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(d(4), 0, d(2), 0) }
            contentDescription = "剧名,长按看所有能播的源手动换源"
            setOnLongClickListener { showManualSourcePicker(); true }
        }
        detailTopBar.addView(detailTopTitle)
        fun topIcon(kind: Int, desc: String, click: () -> Unit): ImageView =
            ImageView(this).apply {
                setImageDrawable(PlayIcons.drawable(this@DetailActivity, kind, 24, false))
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = desc
                setPadding(d(8), d(8), d(8), d(8))
                layoutParams = LinearLayout.LayoutParams(d(40), d(44))
                setOnClickListener { click(); pokeDetailTop() }
            }
        // 顺序:投屏 -> 下载 -> 视频数据 -> ⋮
        detailTopBar.addView(topIcon(PlayIcons.CAST, "投屏") { doCastDetail() })
        detailTopBar.addView(topIcon(PlayIcons.DOWNLOAD, "下载") { doDownloadDetail() })
        detailTopBar.addView(topIcon(PlayIcons.INFO, "视频数据") { showInfoDetail() })
        detailTopBar.addView(TextView(this).apply {
            text = "⋮"; textSize = 20f; setTextColor(Color.WHITE)
            contentDescription = "更多菜单"
            gravity = Gravity.CENTER
            setPadding(0, d(6), 0, d(6))
            layoutParams = LinearLayout.LayoutParams(d(36), d(44))
            setOnClickListener { showDetailMenu(); pokeDetailTop() }
        })
        playerBox.addView(detailTopBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        // 左上角画质(真分辨率):顶栏下方,不挡返回和剧名;开关在全屏底栏选集后面
        qualityView = TextView(this).apply {
            textSize = 12f; setTextColor(Color.WHITE)
            setBackgroundColor(0x66000000)
            setPadding(d(8), d(3), d(8), d(3))
            visibility = View.GONE
            isClickable = false
            contentDescription = "画质"
        }
        playerBox.addView(qualityView, FrameLayout.LayoutParams(-2, -2,
            Gravity.TOP or Gravity.START).apply {
            leftMargin = d(10); topMargin = d(10)
        })
        qualityView.translationY = Ui.dp(this, 42).toFloat()
        // 点小屏切换顶栏显隐
        playerView.setOnClickListener { setDetailTop(!detailTopShown) }
        pokeDetailTop()
        applyDetailRatio()
        root.addView(playerBox)

        val pad = d(18)
        titleView = Ui.label(this, vodName, 26f, true).apply {
            setPadding(pad, d(16), pad, d(4))
            // 爸爸定版:长按剧名显示所有能播这部剧的源,手动点选换源
            contentDescription = "剧名,长按看所有能播的源手动换源"
            setOnLongClickListener { showManualSourcePicker(); true }
        }
        val manualHint = Ui.label(this, "长按剧名:看所有能播的源,手动换源", 12f).apply {
            setPadding(pad, 0, pad, d(2)); alpha = 0.7f
        }
        metaView = Ui.label(this, if (siteName.isNotEmpty()) "站源：$siteName" else "", 16f)
            .apply { setPadding(pad, 0, pad, d(6)) }
        status = Ui.label(this, "正在加载详情…", 14f).apply {
            setPadding(pad, 0, pad, d(6)); alpha = 0.85f
        }
        lineLabel = Ui.label(this, "线路", 20f, true).apply {
            setPadding(pad, d(8), pad, d(8))
        }
        val lineScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(pad, 0, pad, 0)
        }
        lineRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lineScroll.addView(lineRow)
        epLabel = Ui.label(this, "▸ 选集", 20f, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        // 选集折叠:默认只露标题(带当前集),点开集数从上到下竖排
        val epHeadRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, d(14), pad, d(8))
            isClickable = true
            contentDescription = "选集,已收起,点按展开"
            addView(epLabel)
            setOnClickListener { v ->
                epExpanded = !epExpanded
                epRow.visibility = if (epExpanded) View.VISIBLE else View.GONE
                v.contentDescription =
                    if (epExpanded) "选集,已展开,点按收起" else "选集,已收起,点按展开"
                updateEpHead()
            }
        }
        epRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(pad, 0, pad, d(6))
        }
        introView = Ui.label(this, "", 15f).apply {
            // 简介不限行:下半部分可上拉滚动,剧情简介完整看
            setPadding(pad, d(4), pad, d(24))
        }
        // 详情页收藏按钮已去掉(爸爸要求),全屏收藏星保留
        // 上一位/下一位:按进详情前的列表顺序切(半糖等直播源换主播不用返回列表),
        // 下一位按钮带名字,一眼知道换到谁;没有列表上下文(收藏/最近进的)不显示。
        sibRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE // 详情出来确认是单集直播主播源后才显示
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(pad, d(8), pad, d(2)) }
        }
        prevSibBtn = Ui.chip(this, "‹ 上一位").apply {
            contentDescription = "上一位"
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(0, 0, d(10), 0) }
            setOnClickListener { switchSibling(-1) }
        }
        nextSibBtn = Ui.chip(this, "下一位 ›").apply {
            contentDescription = "下一位"
            layoutParams = LinearLayout.LayoutParams(0, -2, 2f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { switchSibling(1) }
        }
        sibRow.addView(prevSibBtn); sibRow.addView(nextSibBtn)
        refreshSiblingBtns()
        // 下半部分(标题/站源/收藏/线路/选集/简介)装进可滚动区:
        // 上面播放屏大小位置不动,手指在下半部分上滑内容滚动,
        // 简介再长、选集再多都能拉着看完,不带动播放器。
        val lower = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        lower.addView(titleView); lower.addView(manualHint); lower.addView(metaView)
        lower.addView(sibRow)
        lower.addView(status)
        lower.addView(lineLabel); lower.addView(lineScroll)
        lower.addView(epHeadRow); lower.addView(epRow)
        lower.addView(introView)
        lowerScroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            addView(lower, ViewGroup.LayoutParams(-1, -2))
        }
        root.addView(lowerScroll)
        Ui.applyBarInsets(root)
        setContentView(root)

        loadDetail()
        // 主页长按海报/剧名进来:直接弹手动选源列表
        if (intent.getBooleanExtra("manualPicker", false))
            titleView.post { showManualSourcePicker() }
    }

    /**
     * 上一位/下一位只给半糖这类单集直播主播源:详情加载成功、每条线路只有一集,
     * 且站名/key/线路名/集名带直播主播特征。普通影视(多集/单集电影)、
     * 详情加载失败时都不显示,免得瓜子这类普通站也冒出换主播按钮。
     */
    private fun isLiveStreamer(): Boolean {
        if (!detailOk) return false
        val maxEps = episodes.maxOfOrNull { it.size } ?: 0
        if (maxEps != 1) return false
        val hay = (curSiteName + " " + key + " " + flags.joinToString(" ") + " " +
            episodes.flatten().joinToString(" ") { it.first }).lowercase()
        return listOf("直播", "主播", "半糖", "bantang", "pandalive", "cam4",
            "chaturbate", "stripchat", "myfreecams", "live").any { hay.contains(it) }
    }

    private fun refreshSiblingBtns() {
        if (!::sibRow.isInitialized) return
        sibRow.visibility = if (siblings.size > 1 && isLiveStreamer())
            View.VISIBLE else View.GONE
        if (siblings.size <= 1 || !isLiveStreamer()) return
        val w = "位"
        val prev = siblings.getOrNull(siblingIndex - 1)
        val next = siblings.getOrNull(siblingIndex + 1)
        prevSibBtn.text = if (prev != null) "‹ 上一$w" else "已是第一$w"
        prevSibBtn.contentDescription =
            if (prev != null) "上一$w" else "已是第一$w"
        prevSibBtn.alpha = if (prev != null) 1f else 0.45f
        nextSibBtn.text = when {
            next == null -> "已是最后一位".replace("位", w)
            next.second.isNotEmpty() -> "下一$w:${next.second} ›"
            else -> "下一$w ›"
        }
        nextSibBtn.contentDescription = when {
            next == null -> "已是最后一位".replace("位", w)
            next.second.isNotEmpty() -> "下一$w:${next.second}"
            else -> "下一$w"
        }
        nextSibBtn.alpha = if (next != null) 1f else 0.45f
    }

    private fun switchSibling(delta: Int) {
        val target = siblingIndex + delta
        if (target !in siblings.indices) {
            Toast.makeText(this,
                if (delta > 0) "已经是最后一位了" else "已经是第一位了",
                Toast.LENGTH_SHORT).show()
            return
        }
        switchSiblingTo(target)
    }

    /** 观看中直接换到列表里另一条(主播):不返回列表,播放器实例复用。 */
    private fun switchSiblingTo(idx: Int, keepUrl: String = "", keepPos: Long = 0L,
                                keepPlaying: Boolean = true, keepEp: Int = 0,
                                keepLine: Int = 0) {
        val sib = siblings.getOrNull(idx) ?: return
        saveProgress()
        siblingIndex = idx
        vodId = sib.first
        curPic = sib.third
        if (sib.second.isNotEmpty()) {
            titleView.text = sib.second
            title = sib.second
        }
        status.text = "正在切换:${sib.second} …"
        loadingView?.visibility = View.VISIBLE
        detailOk = false
        curUrl = ""; curEp = -1; curLine = 0
        flags = emptyList(); episodes = emptyList()
        prefetchKey = ""; prefetchUrl = ""
        lineRow.removeAllViews(); epRow.removeAllViews()
        introView.text = ""
        refreshSiblingBtns()
        updateDetailTopTitle()
        lowerScroll.smoothScrollTo(0, 0)
        loadDetail(keepUrl, keepPos, keepPlaying, keepEp, keepLine)
    }

    /**
     * 拉当前 vodId 的详情并自动播放第一集。
     * keepUrl 非空 = 全屏里已换好主播交回:接回同一播放器继续播,不重新解析不断缓冲。
     */
    private fun loadDetail(keepUrl: String = "", keepPos: Long = 0L,
                           keepPlaying: Boolean = true, keepEp: Int = 0,
                           keepLine: Int = 0) {
        detailOk = false; refreshSiblingBtns()
        val seq = ++detailSeq
        val args = JSONArray().put(JSONArray().put(vodId))
        SpiderManager.call(key, "detailContent", args) { result, err ->
            if (seq != detailSeq || isFinishing || isDestroyed) return@call
            val vod = result?.optJSONArray("list")?.optJSONObject(0)
            if (vod == null) {
                loadingView?.visibility = View.GONE
                refreshSiblingBtns()
                if (hasManualTarget) {
                    // 手动选的源详情失败:不自动乱切,爸爸长按剧名再选
                    hasManualTarget = false
                    status.text = "这个源详情加载失败,长按剧名再选别的源"
                } else {
                    status.text = "详情加载失败: " + SpiderManager.resultError(result, err, "详情返回为空")
                    tryAutoSwitchSource()
                }
                return@call
            }
            titleView.text = vod.optString("vod_name", titleView.text.toString())
            title = titleView.text
            // 详情信息行:站源/年份/地区/类型/状态/导演/演员,数组字段拆开、英文状态翻中文
            val metaParts = mutableListOf<String>()
            if (curSiteName.isNotEmpty()) metaParts.add("站源：$curSiteName")
            listOf("vod_year", "vod_area", "vod_class", "type_name", "vod_remarks")
                .map { Ui.cleanField(vod.optString(it)) }
                .filter { it.isNotEmpty() }.distinct()
                .forEach { if (it !in metaParts) metaParts.add(it) }
            Ui.cleanField(vod.optString("vod_director"))
                .let { if (it.isNotEmpty()) metaParts.add("导演 $it") }
            Ui.cleanField(vod.optString("vod_actor"))
                .let { if (it.isNotEmpty()) metaParts.add("主演 $it") }
            if (metaParts.isNotEmpty()) metaView.text = metaParts.joinToString("  ·  ")
            val intro = vod.optString("vod_content").trim()
            introView.text = if (intro.isNotEmpty()) "简介\n$intro" else ""
            parseLines(vod, autoPlay = keepUrl.isEmpty())
            refreshSiblingBtns()
            if (keepUrl.isNotEmpty() && episodes.isNotEmpty()) {
                curLine = keepLine.coerceIn(0, maxOf(0, episodes.size - 1))
                curEp = keepEp.coerceIn(0, maxOf(0, (episodes.getOrNull(curLine)?.size ?: 1) - 1))
                syncEpUi()
                curUrl = keepUrl
                curHeader = Ui.handedHeader.ifEmpty { curHeader }
                status.text = "正在播放 " +
                    (episodes.getOrNull(curLine)?.getOrNull(curEp)?.first ?: "")
                startInline(curUrl, curHeader, keepPos, autoPlay = keepPlaying)
            }
        }
    }


    /** 网盘扫码登录弹窗:action 先调源拿二维码,qr 图片地址就加载、文本就生成二维码。 */
    private fun showQrLogin(action: String, qr: String, msg: String,
                            line: Int, epIdx: Int) {
        loadingView?.visibility = View.GONE
        status.text = msg.ifEmpty { "这条线路需要扫码登录" }
        fun showDialog(qrText: String, qrImg: String, text: String) {
            if (isFinishing || isDestroyed) return
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@DetailActivity, 260), Ui.dp(this@DetailActivity, 260))
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.WHITE)
                contentDescription = "登录二维码,用对应网盘 App 扫描"
            }
            when {
                qrImg.startsWith("http") -> ImageLoader.load(iv, qrImg)
                qrText.isNotEmpty() -> iv.setImageBitmap(
                    com.github.catvod.utils.QRCode.createBitmap(qrText, 720))
                else -> iv.visibility = View.GONE
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(Ui.dp(this@DetailActivity, 20), Ui.dp(this@DetailActivity, 12),
                    Ui.dp(this@DetailActivity, 20), Ui.dp(this@DetailActivity, 4))
                addView(iv)
                addView(Ui.label(this@DetailActivity,
                    text.ifEmpty { "用对应网盘 App 扫码登录,扫好点重试" }, 14f).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, Ui.dp(this@DetailActivity, 10), 0, 0)
                })
            }
            AlertDialog.Builder(this)
                .setTitle("扫码登录")
                .setView(box)
                .setPositiveButton("扫好了,重试播放") { _, _ -> playEp(line, epIdx) }
                .setNegativeButton("关闭", null)
                .show()
        }
        if (action.isNotEmpty()) {
            status.text = "正在获取登录二维码…"
            SpiderManager.call(key, "action", JSONArray().put(action)) { result, _ ->
                val r = result ?: JSONObject()
                val img = listOf("qrcode", "qr", "image", "pic", "url")
                    .map { r.optString(it) }.firstOrNull { it.startsWith("http") } ?: ""
                val txt = listOf("qrcode", "qr", "text", "content", "url")
                    .map { r.optString(it) }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("http") } ?: ""
                showDialog(txt.ifEmpty { qr }, img, r.optString("msg").ifEmpty { msg })
            }
        } else showDialog(qr, if (qr.startsWith("http")) qr else "", msg)
    }

    private fun normTitle(t: String): String =
        t.lowercase().replace(Regex("[\\s\\p{Punct}·・\\-—_《》「」【】()（）]"), "")

    /**
     * 播不出来自动切源:同片名去其他源搜,标题完全对上自动切过去并提示;
     * 只有疑似同名时弹列表让爸爸选,防同名不同片。最多切 3 个源防死循环。
     */
    /**
     * 定版兜底顺序:一条线路放不出来自动切下一条线路(提示切哪条),
     * 所有线路都试完才自动切别的源。
     */
    private fun tryNextLineOrSource(epName: String = "", immediate: Boolean = false,
                                     reason: String = "") {
        val nextLine = episodes.indices.firstOrNull {
            it !in triedLines && episodes[it].isNotEmpty() }
        if (nextLine == null) { tryAutoSwitchSource(reason); return }
        triedLines.add(nextLine)
        val eps = episodes[nextLine]
        var target = eps.indexOfFirst { it.first == epName }
        if (target < 0) target = curEp.coerceIn(0, eps.size - 1)
        val lineName = flags.getOrNull(nextLine) ?: "线路${nextLine + 1}"
        val waitSec = if (immediate) 0 else getSharedPreferences("zaier", MODE_PRIVATE)
            .getInt("switch_interval_sec", 10)
        val why = reason.ifEmpty { "这条线路放不出来" }
        status.text = if (waitSec > 0) "$why,${waitSec}秒后自动切到「$lineName」…"
            else "$why,自动切到「$lineName」…"
        Toast.makeText(this, "自动切线路:$lineName", Toast.LENGTH_SHORT).show()
        val seq0 = playSeq
        detailHandler.postDelayed({
            if (seq0 == playSeq) playEp(nextLine, target, 0, 3)
        }, waitSec * 1000L)
    }

    private fun tryAutoSwitchSource(reason: String = "") {
        if (autoSwitching || isFinishing || isDestroyed) return
        val title = titleView.text.toString().trim()
        if (title.isEmpty()) return
        triedSiteKeys.add(key)
        if (triedSiteKeys.size > 3) {
            status.text = "换了几个源都没播出来,换一集或换个站试试"
            return
        }
        val catalog = SpiderManager.siteCatalog
            .filter { it.key.isNotEmpty() && it.key !in triedSiteKeys }
        if (catalog.isEmpty()) return
        autoSwitching = true
        val seq = ++autoSwitchSeq
        status.text = (if (reason.isNotEmpty()) "$reason," else "") +
            "去其他源找《$title》…"
        loadingView?.visibility = View.VISIBLE
        val norm = normTitle(title)
        val fuzzy = mutableListOf<Pair<SpiderManager.SiteEntry, JSONObject>>()
        var done = 0; var inFlight = 0; var next = 0
        fun finishSearch() {
            if (seq != autoSwitchSeq || !autoSwitching) return
            autoSwitching = false
            loadingView?.visibility = View.GONE
            if (fuzzy.isEmpty()) {
                status.text = "其他源也没找到《$title》,换一集或换个站试试"
                return
            }
            val names = fuzzy.map {
                "${it.first.name} · ${it.second.optString("vod_name")}" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("找到疑似同名,选一个源播放")
                .setItems(names) { _, which ->
                    val (entry, vod) = fuzzy[which]
                    switchToSource(entry, vod)
                }
                .setNegativeButton("不切了", null)
                .show()
        }
        detailHandler.postDelayed({ finishSearch() },
            maxOf(9000L, getSharedPreferences("zaier", MODE_PRIVATE)
                .getInt("switch_interval_sec", 10) * 1000L))
        fun launch() {
            while (inFlight < 12 && next < catalog.size &&
                   seq == autoSwitchSeq && autoSwitching) {
                val entry = catalog[next++]
                inFlight++
                var finished = false
                fun finish(list: JSONArray?) {
                    if (finished) return
                    finished = true; inFlight--; done++
                    if (seq != autoSwitchSeq || !autoSwitching) return
                    if (list != null) {
                        for (j in 0 until list.length()) {
                            val vod = list.optJSONObject(j) ?: continue
                            val n = normTitle(vod.optString("vod_name"))
                            if (n.isEmpty()) continue
                            if (n == norm) {
                                autoSwitchSeq++
                                autoSwitching = false
                                switchToSource(entry, vod)
                                return
                            }
                            if (n.contains(norm) || norm.contains(n)) {
                                synchronized(fuzzy) {
                                    if (fuzzy.size < 12 &&
                                        fuzzy.none { it.first.key == entry.key })
                                        fuzzy.add(entry to vod)
                                }
                            }
                        }
                    }
                    if (done >= catalog.size) finishSearch() else launch()
                }
                detailHandler.postDelayed({ finish(null) }, 10000)
                SpiderManager.loadSpider(this, entry.key, entry.apiUrl, entry.ext) { err ->
                    if (finished) return@loadSpider
                    if (err != null) { finish(null); return@loadSpider }
                    SpiderManager.call(entry.key, "searchContent",
                        JSONArray().put(title).put(true)) { result, _ ->
                        finish(result?.optJSONArray("list"))
                    }
                }
            }
        }
        launch()
    }

    /**
     * 长按剧名手动选源(爸爸定版):去全部源搜这部剧,能播的源边找边列,
     * 当前源置顶标明,同名完全对上的排前面、疑似同名标「疑似」排后面;
     * 点哪个切哪个,接同一集同一位置。不等全部搜完,关弹窗即停。
     */
    private fun showManualSourcePicker() {
        val title = titleView.text.toString().trim()
        if (title.isEmpty()) return
        val catalogAll = SpiderManager.siteCatalog
        val catalog = catalogAll
            .filter { it.key.isNotEmpty() && it.key != key }
        // 缓存身份:剧名(归一化)+接口指纹(全部站点的 key/api),换剧/换接口不命中
        val cacheKey = normTitle(title) + "|" + catalogAll.size + "|" +
            catalogAll.joinToString(",") { "${it.key}|${it.apiUrl}" }.hashCode()
        val cacheAge = System.currentTimeMillis() - manualCacheAt
        val cacheHit = manualCacheKey == cacheKey &&
            cacheAge in 0 until 10 * 60 * 1000L
        if (catalog.isEmpty() && !cacheHit) {
            Toast.makeText(this, "接口还没加载完,稍等再长按剧名",
                Toast.LENGTH_SHORT).show()
            return
        }
        // 记住现在播到哪集哪秒,切过去接着播;解析中播放器还是旧集,不取位置防串
        val epName = episodes.getOrNull(curLine)?.getOrNull(curEp)?.first ?: ""
        val epIndex = curEp
        val pos = if (!resolvingEp && playingLine == curLine && playingEp == curEp)
            (player?.currentPosition ?: 0L) else 0L
        val seq = ++manualSeq
        autoSwitchSeq++; autoSwitching = false // 手动选时停掉自动切源搜索
        // rows: (源, 片, 是否疑似);null 源 = 当前源占位行
        val rows = mutableListOf<Triple<SpiderManager.SiteEntry?, JSONObject?, Boolean>>()
        rows.add(Triple(null, null, false))
        val labels = mutableListOf(
            "▶ 当前源:${curSiteName.ifEmpty { key }} · $title")
        if (cacheHit) {
            // 直接出上次列表不重搜:当前源那行去掉(已置顶占位),上次的当前源
            // 若已切走则补回来能选回去;命中不刷新时间,满 10 分钟照样过期重搜
            val cached = manualCacheRows.zip(manualCacheLabels)
                .filter { it.first.first.key != key }.toMutableList()
            val prev = manualCacheCurrent
            if (prev != null && prev.first.key != key &&
                cached.none { it.first.first.key == prev.first.key }) {
                val row = Triple(prev.first, prev.second, false) to
                    "${prev.first.name} · $title"
                val firstFuzzy = cached.indexOfFirst { it.first.third }
                if (firstFuzzy >= 0) cached.add(firstFuzzy, row) else cached.add(row)
            }
            cached.forEach { rows.add(it.first); labels.add(it.second) }
        }
        val progress = TextView(this).apply {
            text = if (cacheHit) {
                val found = rows.size - 1
                when {
                    found == 0 -> "上次找的结果(10分钟内没重搜):其他源没找到《$title》"
                    manualCacheComplete ->
                        "上次找的结果(10分钟内没重搜):共 $found 个源能播,点一个切换(接同一集)"
                    else ->
                        "上次没找完的结果(10分钟内没重搜):已找到 $found 个源,点一个切换(接同一集)"
                }
            } else "正在去其他源找《$title》…已搜 0/${catalog.size} 站"
            textSize = 14f
            setPadding(Ui.dp(this@DetailActivity, 20), Ui.dp(this@DetailActivity, 12),
                Ui.dp(this@DetailActivity, 20), Ui.dp(this@DetailActivity, 4))
        }
        val listView = ListView(this)
        val adapter = ArrayAdapter(this,
            android.R.layout.simple_list_item_1, labels)
        listView.adapter = adapter
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(progress)
            addView(listView, LinearLayout.LayoutParams(-1,
                (resources.displayMetrics.heightPixels * 0.55).toInt()))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("手动换源 · 《$title》")
            .setView(box)
            .setNegativeButton("不换了", null)
            .create()
        dialog.setOnDismissListener { if (seq == manualSeq) manualSeq++ }
        listView.setOnItemClickListener { _, _, which, _ ->
            val (entry, vod, _) = rows.getOrNull(which) ?: return@setOnItemClickListener
            if (entry == null || vod == null) {
                Toast.makeText(this, "这就是现在播的源", Toast.LENGTH_SHORT).show()
                return@setOnItemClickListener
            }
            dialog.dismiss()
            switchToSource(entry, vod, manual = true,
                epName = epName, epIndex = epIndex, pos = pos)
        }
        dialog.show()
        if (cacheHit) return // 出上次列表即可,不全站重搜;关弹窗作废逻辑同上
        val norm = normTitle(title)
        // 当前源本身确定能播这部剧:记进缓存,切走后再长按能选回来
        val knownCurrent = if (key.isNotEmpty() && vodId.isNotEmpty())
            SpiderManager.SiteEntry(key, curSiteName.ifEmpty { key },
                curApiUrl, curExt) to JSONObject()
                .put("vod_id", vodId).put("vod_name", title)
                .put("vod_pic", curPic)
        else null
        fun snapshotCache(complete: Boolean) {
            // 没找完又一个没找到不存,免得空列表把后面 10 分钟卡住;
            // 关弹窗后迟到回调已被 seq 作废,不会再走到这里污染缓存
            if (rows.size <= 1 && !complete) return
            manualCacheKey = cacheKey
            manualCacheAt = System.currentTimeMillis()
            manualCacheComplete = complete
            manualCacheRows = rows.drop(1).mapNotNull { (e, v, f) ->
                if (e != null && v != null) Triple(e, v, f) else null }
            manualCacheLabels = labels.drop(1).toList()
            manualCacheCurrent = knownCurrent
        }
        var done = 0; var inFlight = 0; var next = 0
        fun refreshProgress() {
            val found = rows.size - 1
            progress.text = if (done >= catalog.size)
                if (found > 0) "找完了:共 $found 个源能播,点一个切换(接同一集)"
                else "找完了:其他源没找到《$title》"
            else "正在找…已搜 $done/${catalog.size} 站,找到 $found 个源,点一个就能切"
        }
        fun launch() {
            while (inFlight < 12 && next < catalog.size && seq == manualSeq) {
                val entry = catalog[next++]
                inFlight++
                var finished = false
                fun finish(list: JSONArray?) {
                    if (finished) return
                    finished = true; inFlight--; done++
                    if (seq != manualSeq) return
                    if (list != null) {
                        var exact: JSONObject? = null
                        var fuzzy: JSONObject? = null
                        for (j in 0 until list.length()) {
                            val vod = list.optJSONObject(j) ?: continue
                            val n = normTitle(vod.optString("vod_name"))
                            if (n.isEmpty()) continue
                            if (n == norm) { exact = vod; break }
                            if (fuzzy == null &&
                                (n.contains(norm) || norm.contains(n))) fuzzy = vod
                        }
                        val vod = exact ?: fuzzy
                        if (vod != null) {
                            val isFuzzy = exact == null
                            val extra = listOf(vod.optString("vod_remarks"),
                                vod.optString("vod_year"))
                                .filter { it.isNotEmpty() }.distinct()
                                .joinToString(" · ")
                            val label = (if (isFuzzy) "疑似:" else "") +
                                "${entry.name} · ${vod.optString("vod_name")}" +
                                if (extra.isNotEmpty()) "($extra)" else ""
                            // 同名排疑似前面:插到第一个疑似行之前
                            var at = rows.size
                            if (!isFuzzy) {
                                val firstFuzzy = rows.indexOfFirst { it.third }
                                if (firstFuzzy >= 0) at = firstFuzzy
                            }
                            rows.add(at, Triple(entry, vod, isFuzzy))
                            labels.add(at, label)
                            adapter.notifyDataSetChanged()
                        }
                    }
                    snapshotCache(complete = done >= catalog.size)
                    refreshProgress()
                    if (done < catalog.size) launch()
                }
                detailHandler.postDelayed({ finish(null) }, 10000)
                SpiderManager.loadSpider(this, entry.key, entry.apiUrl, entry.ext) { err ->
                    if (finished) return@loadSpider
                    if (err != null) { finish(null); return@loadSpider }
                    SpiderManager.call(entry.key, "searchContent",
                        JSONArray().put(title).put(true)) { result, _ ->
                        finish(result?.optJSONArray("list"))
                    }
                }
            }
        }
        refreshProgress()
        launch()
    }

    /** 集名里抠集号:第4集/第4-4集/4 -> 4,手动换源对同一集用。 */
    private fun epNumber(name: String): Int? =
        Regex("第\\s*(\\d+)").find(name)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("^(\\d+)\\s*$").find(name.trim())?.groupValues?.get(1)?.toIntOrNull()

    /** 切到另一个源的同名片:换 key/vodId 重拉详情自动播,提示切到哪个源。
     *  manual=true 是长按剧名手动选的:接同一集同一位置,失败不自动乱切。 */
    private fun switchToSource(entry: SpiderManager.SiteEntry, vod: JSONObject,
                               manual: Boolean = false, epName: String = "",
                               epIndex: Int = -1, pos: Long = 0L) {
        saveProgress() // 先存旧源这集位置,再换
        if (manual) {
            // 手动选的不受自动切源最多3个限制;旧源记下,免得自动兜底又切回去
            val oldKey = key
            triedSiteKeys.clear()
            triedSiteKeys.add(oldKey); triedSiteKeys.add(entry.key)
            manualEpName = epName; manualEpIndex = epIndex; manualPos = pos
            hasManualTarget = true
        } else triedSiteKeys.add(entry.key)
        key = entry.key
        vodId = vod.optString("vod_id")
        curSiteName = entry.name
        curApiUrl = entry.apiUrl; curExt = entry.ext
        curPic = vod.optString("vod_pic")
        siblings = emptyList(); siblingIndex = -1
        curUrl = ""; curEp = -1; curLine = 0; curFallback = 0
        flags = emptyList(); episodes = emptyList()
        lineRow.removeAllViews(); epRow.removeAllViews()
        metaView.text = "站源：${entry.name}"
        status.text = if (manual) "已手动切到 ${entry.name},接同一集播放…"
            else "已自动切到 ${entry.name} 播放…"
        Toast.makeText(this, "已切到 ${entry.name}", Toast.LENGTH_SHORT).show()
        loadingView?.visibility = View.VISIBLE
        SpiderManager.loadSpider(this, key, curApiUrl, curExt) { err ->
            if (isFinishing || isDestroyed) return@loadSpider
            if (err != null) {
                if (manual) {
                    hasManualTarget = false
                    loadingView?.visibility = View.GONE
                    status.text = "${entry.name} 加载失败,长按剧名再选别的源"
                } else {
                    status.text = "${entry.name} 加载失败,继续找其他源…"
                    tryAutoSwitchSource()
                }
            } else loadDetail()
        }
    }

    private fun parseLines(vod: JSONObject, autoPlay: Boolean = true) {
        // 线路一条不丢:from/url 条数对齐补齐,空线路也显示(网盘扫码线常空集占位),
        // 不合并不去重不截断;集分隔 # 只认后面带 $ 的,防地址锚点切碎集。
        val fromArr = vod.optJSONArray("vod_play_from")
        val rawFlags = if (fromArr != null)
            (0 until fromArr.length()).map { fromArr.optString(it) }
        else vod.optString("vod_play_from").split("$$$")
        val urlArr = vod.optJSONArray("vod_play_url")
        val rawLines = if (urlArr != null)
            (0 until urlArr.length()).map { urlArr.optString(it) }
        else vod.optString("vod_play_url").split("$$$")
        val n = maxOf(rawFlags.size, rawLines.size)
        flags = (0 until n).map {
            rawFlags.getOrNull(it)?.trim().orEmpty().ifEmpty { "线路${it + 1}" } }
        episodes = (0 until n).map { li ->
            val line = rawLines.getOrNull(li).orEmpty()
            if (line.isBlank()) emptyList()
            else line.split(Regex("#(?=[^#]*\\$)")).filter { it.isNotBlank() }.map { ep ->
                val t = ep.trim()
                if (t.contains("$")) t.substringBefore("$") to t.substringAfter("$")
                else t to t
            }
        }
        if (::lineLabel.isInitialized)
            lineLabel.text = Ui.t(this, if (n > 1) "线路（共${n}条）" else "线路")
        detailOk = episodes.any { it.isNotEmpty() }
        refreshSiblingBtns()
        if (episodes.all { it.isEmpty() }) {
            status.text = "没有可播放的集数"
            return
        }
        if (autoPlay) {
            // 重进续上次那集那条线(先按集名对,集序变了也不错位),没有记录才第1集
            val vid = vodId.ifEmpty { titleView.text.toString() }
            val last = Store.loadLastEp(this, key, vid)
            var startLine = episodes.indices.firstOrNull {
                episodes[it].isNotEmpty() } ?: 0
            var startEp = 0
            if (last != null) {
                val savedLine = last.third.coerceIn(0, maxOf(0, episodes.size - 1))
                val inSaved = episodes.getOrNull(savedLine)
                    ?.indexOfFirst { it.first == last.second } ?: -1
                if (inSaved >= 0) {
                    startLine = savedLine; startEp = inSaved
                } else {
                    // 保存的线路没这集名:去其他线路按集名找
                    for (li in episodes.indices) {
                        val j = episodes[li].indexOfFirst { it.first == last.second }
                        if (j >= 0) { startLine = li; startEp = j; break }
                    }
                    if (startEp == 0 && last.first in
                        (episodes.getOrNull(savedLine)?.indices ?: IntRange.EMPTY)) {
                        startLine = savedLine; startEp = last.first
                    }
                }
            }
            if (hasManualTarget) {
                // 长按剧名手动换源:优先接同一集(集名对上 > 集号对上 > 同集序),
                // 位置带过去;对不上才用上面重进续集的算法,不乱跳集
                hasManualTarget = false
                var found: Pair<Int, Int>? = null
                if (manualEpName.isNotEmpty()) {
                    for (li in episodes.indices) {
                        val j = episodes[li].indexOfFirst { it.first == manualEpName }
                        if (j >= 0) { found = li to j; break }
                    }
                    if (found == null) {
                        val num = epNumber(manualEpName)
                        if (num != null) for (li in episodes.indices) {
                            val j = episodes[li].indexOfFirst {
                                epNumber(it.first) == num }
                            if (j >= 0) { found = li to j; break }
                        }
                    }
                }
                if (found == null && manualEpIndex >= 0) {
                    val li = episodes.indices.firstOrNull {
                        episodes[it].isNotEmpty() } ?: 0
                    if (episodes.getOrNull(li)?.isNotEmpty() == true)
                        found = li to manualEpIndex.coerceIn(
                            0, episodes[li].size - 1)
                }
                if (found != null) { startLine = found.first; startEp = found.second }
                curLine = startLine; curEp = startEp
                showLine(startLine)
                playEp(startLine, startEp,
                    startPos = if (manualPos > 0) manualPos else null)
                manualPos = 0L; manualEpName = ""; manualEpIndex = -1
            } else {
                curLine = startLine; curEp = startEp
                showLine(startLine); playEp(startLine, startEp)
            }
        }
        else showLine(curLine.coerceIn(0, maxOf(0, episodes.size - 1)))
    }

    private fun showLine(i: Int) {
        viewLine = i // 只切换选集区看哪条线,不动正在播的curLine/curEp
        lineRow.removeAllViews()
        flags.forEachIndexed { idx, flag ->
            val btn = Ui.chip(this, flag.ifEmpty { "线路${idx + 1}" })
            if (idx == i) {
                btn.background = Ui.round(Ui.BG_DARK, 10, this)
                btn.setTextColor(Ui.ACCENT)
            }
            btn.contentDescription = "线路:${flag.ifEmpty { "线路${idx + 1}" }}" +
                if (idx == i) ",正在看这条线的选集" else ""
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
            btn.contentDescription = "选集:${ep.first}" +
                if (i == curLine && idx == curEp) ",正在播放" else ""
            btn.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            btn.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, 0, 0, Ui.dp(this@DetailActivity, 8))
            }
            btn.setOnClickListener {
                if (eps.size == 1) {
                    // 只有一集:点一下直接默认切换大屏,不用点两下
                    if (i == curLine && idx == curEp && curUrl.isNotEmpty())
                        goFullscreen()
                    else { pendingFullscreen = true; playEp(i, idx) }
                    return@setOnClickListener
                }
                val key = "$i|$idx"
                if (epTapArmed == key && i == curLine && idx == curEp) {
                    // 第二下点同一集:确认切换大屏(还在解析就解析完再进)
                    if (curUrl.isNotEmpty()) goFullscreen()
                    else pendingFullscreen = true
                } else {
                    // 第一一下只确认选哪一集,小屏播,不直接切大屏
                    epTapArmed = key
                    pendingFullscreen = false
                    if (i != curLine || idx != curEp) playEp(i, idx)
                    else android.widget.Toast.makeText(this@DetailActivity,
                        "已选${ep.first},再点一次全屏",
                        android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            epRow.addView(btn)
        }
        updateEpHead()
    }

    /** 选集标题/高亮/正在播放/顶栏全部对上当前集,防播着六集显示一集。 */
    private fun syncEpUi() {
        showLine(curLine)
        updateEpHead()
        updateDetailTopTitle()
        val ep = episodes.getOrNull(curLine)?.getOrNull(curEp)?.first ?: ""
        if (ep.isNotEmpty() && !status.text.toString().startsWith("续播"))
            status.text = "正在播放 $ep"
    }

    /** 选集折叠标题:▸/▾ 选集 · 当前集(共N集),点标题展开/收起竖排集数。 */
    private fun updateEpHead() {
        if (!::epLabel.isInitialized) return
        val eps = episodes.getOrNull(curLine) ?: emptyList()
        val cur = eps.getOrNull(curEp)?.first ?: ""
        epLabel.text = (if (epExpanded) "▾ " else "▸ ") +
            Ui.t(this, "选集") +
            (if (cur.isNotEmpty()) " · $cur" else "") +
            (if (eps.size > 1) Ui.t(this, "（共${eps.size}集）") else "")
    }

    private fun playEp(line: Int, epIdx: Int, attempt: Int = 0, fallback: Int = 0,
                       startPos: Long? = null) {
        val ep = episodes.getOrNull(line)?.getOrNull(epIdx) ?: return
        val seq = ++playSeq
        if (startPos != null) { pendingPos = startPos; pendingForce = true }
        sniffToken++; sniffCancel?.invoke(); sniffCancel = null
        badHandling = false
        playedOk = false; recoverTries = 0; stallSeq++; stallArmed = false
        curFallback = fallback
        if (fallback == 0 && attempt == 0) triedLines.clear()
        triedLines.add(line)
        if (line != curLine || epIdx != curEp) saveProgress() // 先存旧集,再换真相
        curLine = line; curEp = epIdx; resolvingEp = true
        Store.saveLastEp(this, key,
            vodId.ifEmpty { titleView.text.toString() }, epIdx, ep.first, line)
        syncEpUi()
        // 看门狗:到设定时间还没出画面(一直缓冲/解析卡住)才自动切下一条线路,
        // 不一报错就乱切;出了画面(READY)在 syncPlaybackUi 里取消。
        val wseq = ++watchSeq
        val waitSec = getSharedPreferences("zaier", MODE_PRIVATE)
            .getInt("switch_interval_sec", 10)
        detailHandler.postDelayed({
            if (seq == playSeq && wseq == watchSeq && !isFinishing && !isDestroyed && !playedOk &&
                player?.playWhenReady != false &&
                player?.playbackState != Player.STATE_READY &&
                player?.playbackState != Player.STATE_ENDED) {
                status.text = "${waitSec}秒还没出画面,自动切下一条线路…"
                tryNextLineOrSource(ep.first, immediate = true)
            }
        }, waitSec * 1000L)
        // 预解析命中直接播
        if (attempt == 0 && fallback == 0 && prefetchKey == "$line|$epIdx" &&
            prefetchUrl.isNotEmpty() && !Ui.isImageUrl(prefetchUrl) &&
            System.currentTimeMillis() - prefetchAt < 10 * 60 * 1000) {
            curUrl = prefetchUrl; curHeader = prefetchHeader
            curFormat = prefetchFormat; prefetchKey = ""; prefetchUrl = ""
            status.text = "正在播放 ${ep.first}"
            val resumePos = if (pendingForce || pendingPos > 0) pendingPos
                else Store.loadProgress(this, curProgressId())
            pendingPos = 0L; pendingForce = false
            startInline(curUrl, curHeader, resumePos)
            if (pendingFullscreen) { pendingFullscreen = false; goFullscreen() }
            prefetchNext(line, epIdx)
            return
        }
        status.text = "正在解析 ${ep.first} …"
        val flag = flags.getOrNull(line) ?: ""
        val args = JSONArray().put(flag).put(ep.second).put(JSONArray())
        SpiderManager.call(key, "playerContent", args) { result, err ->
            if (isFinishing || isDestroyed || seq != playSeq) return@call
            if (result == null) {
                // 解析加强:失败自动重试一次;还失败且集地址是网页就嗅探兜底
                if (attempt == 0) {
                    status.text = "解析失败,自动重试 ${ep.first} …"
                    detailHandler.postDelayed({
                        if (seq == playSeq) playEp(line, epIdx, 1)
                    }, 600)
                } else if (attempt == 1 && (ep.second.startsWith("http://") ||
                        ep.second.startsWith("https://"))) {
                    sniffFallback(line, epIdx, ep.first, ep.second, "{}", fallback)
                } else {
                    pendingFullscreen = false
                    status.text = "解析失败: " + SpiderManager.resultError(result, err, "解析返回为空")
                    tryNextLineOrSource(ep.first)
                }
                return@call
            }
            val url = result.optString("url")
            val headerJson = result.optJSONObject("header")?.toString() ?: "{}"
            // 网盘扫码线路(夸父/优汐/嘟嘟等):源回 action/qrcode/扫码提示弹扫码登录
            val act = result.optString("action")
            val qr = result.optString("qrcode").ifEmpty { result.optString("qr") }
            val msg = result.optString("msg").ifEmpty { result.optString("message") }
            if (act.isNotEmpty() || qr.isNotEmpty() ||
                (url.isEmpty() && (msg.contains("扫码") || msg.contains("登录")))) {
                showQrLogin(act, qr, msg, line, epIdx)
                return@call
            }
            if (result.optInt("parse", 0) == 1 || url.isEmpty()) {
                // parse=1:WebView 打开播放页嗅探 m3u8/mp4 直链
                val pageUrl = url.ifEmpty { ep.second }
                if (!pageUrl.startsWith("http://") && !pageUrl.startsWith("https://")) {
                    pendingFullscreen = false
                    status.text = "解析失败: 源没给播放地址,换一集或换个站试试"
                    tryNextLineOrSource(ep.first)
                    return@call
                }
                status.text = "正在嗅探 ${ep.first} …"
                loadingView?.visibility = View.VISIBLE
                sniffCancel?.invoke()
                val token = ++sniffToken
                sniffCancel = Sniffer.sniff(this, pageUrl, headerJson) { sniffed, headers, sniffErr ->
                    if (isFinishing || isDestroyed || token != sniffToken) return@sniff
                    sniffCancel = null
                    if (sniffed.isNullOrEmpty() || Ui.isImageUrl(sniffed)) {
                        if (fallback >= 2) { onBadStream(line, epIdx, fallback); return@sniff }
                        // 嗅探失败自动重新解析一次(换新地址再嗅),互相兜底
                        if (attempt == 0) {
                            status.text = "嗅探失败,重新解析 ${ep.first} …"
                            playEp(line, epIdx, 1, fallback)
                        } else {
                            pendingFullscreen = false
                            loadingView?.visibility = View.GONE
                            status.text = "嗅探失败,换一集或换个站试试"
                            tryNextLineOrSource(ep.first)
                        }
                        return@sniff
                    }
                    playResolved(line, epIdx, ep.first, sniffed, headers,
                        if (sniffed.contains(".m3u8", true)) "hls" else "", fallback, seq)
                }
                return@call
            }
            if (Ui.isImageUrl(url)) { onBadStream(line, epIdx, fallback); return@call }
            playResolved(line, epIdx, ep.first, url, headerJson,
                result.optString("format"), fallback, seq)
        }
    }

    /** 解析彻底失败时对集网页地址嗅探兜底。 */
    private fun sniffFallback(line: Int, epIdx: Int, epName: String,
                              pageUrl: String, headerJson: String,
                              fallback: Int = 2, seq: Int = playSeq) {
        status.text = "正在嗅探 $epName …"
        loadingView?.visibility = View.VISIBLE
        sniffCancel?.invoke()
        val token = ++sniffToken
        sniffCancel = Sniffer.sniff(this, pageUrl, headerJson) { sniffed, headers, sniffErr ->
            if (isFinishing || isDestroyed || token != sniffToken) return@sniff
            sniffCancel = null
            if (sniffed.isNullOrEmpty() || Ui.isImageUrl(sniffed)) {
                onBadStream(line, epIdx, fallback)
                return@sniff
            }
            playResolved(line, epIdx, epName, sniffed, headers,
                if (sniffed.contains(".m3u8", true)) "hls" else "", fallback, seq)
        }
    }

    /**
     * 拿到图片/坏清单自动兜底:重新解析 -> 嗅探播放页 -> 换线路 -> 大白话。
     * 爸爸不用手动点,也不糊错误码乱码。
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
        val posAtStart = player?.currentPosition ?: 0L
        val limit = stallLimitSec()
        detailHandler.postDelayed({
            if (seq != stallSeq || isFinishing || isDestroyed) return@postDelayed
            stallArmed = false
            val exo = player ?: return@postDelayed
            if (!exo.playWhenReady) return@postDelayed // 暂停中不切
            if (exo.playbackState == Player.STATE_BUFFERING &&
                exo.currentPosition <= posAtStart + 1000) {
                val epName = episodes.getOrNull(curLine)?.getOrNull(curEp)?.first ?: ""
                status.text = "卡住${limit}秒没动静,自动切下一条线路…"
                Toast.makeText(this, "卡住太久,自动切线路",
                    Toast.LENGTH_SHORT).show()
                tryNextLineOrSource(epName, immediate = true,
                    reason = "卡住${limit}秒没动静")
            }
        }, limit * 1000L)
    }

    /** 已出画面后中途报错(分片超时/地址失效等):先同线路原地重连2次,
     *  还不行才进切线路/切源链并提示原因,不一报错就换源。 */
    private fun recoverMidPlay() {
        stallSeq++; stallArmed = false
        val now = System.currentTimeMillis()
        if (now - lastRecoverAt > 120_000) recoverTries = 0
        val exo = player
        if (exo == null || recoverTries >= 2) {
            onBadStream(curLine, curEp, 2, "播放中断,重连几次还不行")
            return
        }
        recoverTries++; lastRecoverAt = now
        val pos = exo.currentPosition
        val wantPlay = exo.playWhenReady
        status.text = "播放中断,正在重连(第${recoverTries}次)…"
        loadingView?.visibility = View.VISIBLE
        detailHandler.postDelayed({
            if (isFinishing || isDestroyed || player !== exo) return@postDelayed
            try {
                exo.seekTo(pos); exo.prepare()
                if (wantPlay) exo.play()
            } catch (e: Exception) {
                onBadStream(curLine, curEp, 2, "播放中断,重连失败")
            }
        }, 1500)
    }

    private fun onBadStream(line: Int, epIdx: Int, fallback: Int, reason: String = "") {
        if (isFinishing || isDestroyed || badHandling) return
        val ep = episodes.getOrNull(line)?.getOrNull(epIdx)
        if (ep == null) {
            loadingView?.visibility = View.GONE
            status.text = "播放失败:这个地址不是视频,换一集或换个线路试试"
            return
        }
        badHandling = true
        val epName = ep?.first ?: ""
        loadingView?.visibility = View.VISIBLE
        when {
            fallback < 1 -> {
                status.text = "拿到的是图片,重新解析 $epName …"
                val seq0 = playSeq
                detailHandler.postDelayed({
                    badHandling = false
                    if (seq0 == playSeq) playEp(line, epIdx, 0, 1)
                }, 500)
            }
            fallback < 2 -> {
                val page = ep?.second ?: ""
                if ((page.startsWith("http://") || page.startsWith("https://")) &&
                    !Ui.isImageUrl(page) && !Sniffer.isMedia(page)) {
                    status.text = "拿到的是图片,改嗅探 $epName …"
                    badHandling = false
                    sniffFallback(line, epIdx, epName, page, "{}", 2)
                } else {
                    badHandling = false
                    onBadStream(line, epIdx, 2)
                }
            }
            else -> {
                badHandling = false
                pendingFullscreen = false
                loadingView?.visibility = View.GONE
                status.text = reason.ifEmpty { "这条线路放不出来" } + "…"
                tryNextLineOrSource(epName, reason = reason)
            }
        }
    }

    /** 拿到直链后统一播放(普通解析/嗅探共用)。 */
    private fun playResolved(line: Int, epIdx: Int, epName: String,
                             url: String, headerJson: String, format: String,
                             fallback: Int = 0, seq: Int = playSeq) {
        if (seq != playSeq || line != curLine || epIdx != curEp) return // 旧集回调扔掉
        if (Ui.isImageUrl(url)) { onBadStream(line, epIdx, fallback); return }
        curUrl = url
        curHeader = headerJson
        curFormat = format
        status.text = "正在播放 $epName"
        Store.addRecent(this, Store.item(key,
            vodId, titleView.text.toString(),
            curPic,
            curSiteName,
            curApiUrl,
            curExt))
        val resumePos = if (pendingForce || pendingPos > 0) pendingPos
            else Store.loadProgress(this, curProgressId())
        pendingPos = 0L; pendingForce = false
        if (resumePos > 3000) status.text = "续播上次位置 ${resumePos / 60000}分${(resumePos / 1000) % 60}秒 · $epName"
        startInline(url, curHeader, resumePos)
        if (pendingFullscreen) { pendingFullscreen = false; goFullscreen() }
        prefetchNext(line, epIdx)
    }

    /** 后台预解析下一集,自动下一集/手动切集秒播。 */
    private fun prefetchNext(line: Int, epIdx: Int) {
        val next = episodes.getOrNull(line)?.getOrNull(epIdx + 1) ?: return
        val flag = flags.getOrNull(line) ?: ""
        val args = JSONArray().put(flag).put(next.second).put(JSONArray())
        SpiderManager.call(key, "playerContent", args) { result, _ ->
            val url = result?.optString("url") ?: ""
            if (url.isNotEmpty() && !Ui.isImageUrl(url) &&
                result?.optInt("parse", 0) != 1 &&
                curLine == line && curEp == epIdx) {
                prefetchKey = "$line|${epIdx + 1}"; prefetchUrl = url
                prefetchHeader = result?.optJSONObject("header")?.toString() ?: "{}"
                prefetchFormat = result?.optString("format") ?: ""
                prefetchAt = System.currentTimeMillis()
            }
        }
    }

    /** 同步缓冲转圈/状态字与真实播放状态:已 READY 就藏转圈清「缓冲中」,
     *  防全屏交回同一播放器时无状态事件、转圈和缓冲中0%残留。 */
    private fun syncPlaybackUi(exo: ExoPlayer) {
        AdFilter.consumeNotice()?.let {
            Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
        }
        exo.videoFormat?.let { updateQuality(it.width, it.height) }
        if (exo.playbackState == Player.STATE_READY) {
            watchSeq++ // 出画面了,取消看门狗
            playedOk = true; stallSeq++; stallArmed = false // 恢复播放,取消卡死判定
            curFallback = 0; triedLines.clear(); triedLines.add(curLine)
        }
        if (exo.playbackState == Player.STATE_BUFFERING && exo.playWhenReady)
            armStallWatchdog() // 中途缓冲只挂长卡死判定,短暂缓冲不切
        val buffering = exo.playbackState == Player.STATE_BUFFERING
        loadingView?.visibility = if (buffering) View.VISIBLE else View.GONE
        if (buffering) {
            status.text = "缓冲中… ${exo.bufferedPercentage}%"
        } else if (status.text.toString().startsWith("缓冲中")) {
            val ep = episodes.getOrNull(curLine)?.getOrNull(curEp)?.first ?: ""
            status.text = if (ep.isNotEmpty()) "正在播放 $ep" else "正在播放"
        }
    }

    private fun attachDetailListener(exo: ExoPlayer) {
        exoListener?.let { exo.removeListener(it) }
        val l = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (Ui.isDecoderError(error) && curUrl.isNotEmpty()) {
                    // 4K/蓝光 HEVC/杜比视界 EXO 解不了:自动全屏换 MPV 内核试
                    status.text = "这个格式 EXO 解不了,换 MPV 内核播放…"
                    Toast.makeText(this@DetailActivity,
                        "换 MPV 内核播放", Toast.LENGTH_SHORT).show()
                    pendingKernel = "mpv"
                    goFullscreen()
                } else if (playedOk) {
                    recoverMidPlay() // 已正常播过:先重连,不马上换源
                } else if (Ui.isBadStreamError(error) || Ui.isImageUrl(curUrl)) {
                    onBadStream(curLine, curEp, curFallback)
                } else if (curFallback < 3) {
                    onBadStream(curLine, curEp, maxOf(curFallback, 2))
                } else {
                    loadingView?.visibility = View.GONE
                    status.text = Ui.plainPlayError(error)
                    tryNextLineOrSource(
                        episodes.getOrNull(curLine)?.getOrNull(curEp)?.first ?: "")
                }
            }
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                updateQuality(videoSize.width, videoSize.height)
            }
            override fun onPlaybackStateChanged(state: Int) {
                syncPlaybackUi(exo)
                if (state == Player.STATE_ENDED) onEnded()
            }
        }
        exoListener = l
        exo.addListener(l)
    }

    private fun startInline(url: String, headerJson: String, pos: Long = 0L,
                            autoPlay: Boolean = true) {
        playingLine = curLine; playingEp = curEp
        resolvingEp = false; endedHandled = false
        val headers = mutableMapOf<String, String>()
        try {
            val obj = JSONObject(headerJson)
            val it = obj.keys()
            while (it.hasNext()) { val k = it.next(); headers[k] = obj.optString(k) }
        } catch (e: Exception) { }
        ShellProxy.apply(this) // 小屏 EXO 同样走壳子代理
        val httpFactory = Ui.httpFactory(headers)
        // 复用播放器实例:全屏交回的 / 同 header 的现实例直接换 MediaItem,不重建不重缓冲
        val handed = Ui.handedPlayer
        if (handed != null && Ui.handedHeader == headerJson) {
            val handedUrl = Ui.handedUrl
            Ui.handedPlayer = null; Ui.handedUrl = ""; Ui.handedHeader = ""
            player?.let { if (it !== handed) it.release() }
            player = handed; lastHeaderJson = headerJson
            playerView.player = handed
            attachDetailListener(handed)
            handed.apply {
                setPlaybackSpeed(speed)
                if (handedUrl == url || handed.currentMediaItem?.localConfiguration?.uri?.toString() == url) {
                    if (pos > 0 && kotlin.math.abs(handed.currentPosition - pos) > 2000) seekTo(pos)
                } else {
                    setMediaItem(Ui.mediaItem(url, curFormat), pos.coerceAtLeast(0))
                    prepare()
                }
                if (autoPlay) play() else pause()
            }
            // 同一集交回已 READY 时不会有状态事件,主动同步藏转圈
            syncPlaybackUi(handed)
            playerView.post { if (player === handed) syncPlaybackUi(handed) }
            return
        }
        if (handed != null) { handed.release(); Ui.handedPlayer = null; Ui.handedUrl = ""; Ui.handedHeader = "" }
        val existing = player
        if (existing != null && lastHeaderJson == headerJson) {
            playerView.player = existing
            attachDetailListener(existing)
            loadingView?.visibility = View.VISIBLE
            existing.apply {
                setPlaybackSpeed(speed)
                setMediaItem(Ui.mediaItem(url, curFormat), pos.coerceAtLeast(0))
                prepare(); if (autoPlay) play() else pause()
            }
            playerView.post { if (player === existing) syncPlaybackUi(existing) }
            return
        }
        player?.release()
        lastHeaderJson = headerJson
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(Ui.audioAttributes(), true)
            .setLoadControl(Ui.loadControl())
            .setRenderersFactory(VoiceTranslate.renderersFactory(this))
            .setMediaSourceFactory(DefaultMediaSourceFactory(
                Ui.cachedFactory(this, httpFactory))).build()
            .also { exo ->
                playerView.player = exo
                attachDetailListener(exo)
                if (false) exo.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        loadingView?.visibility = View.GONE
                        status.text = Ui.plainPlayError(error)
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
            setMediaItem(Ui.mediaItem(url, curFormat), pos.coerceAtLeast(0))
            prepare(); if (autoPlay) play() else pause()
        }
        player?.let { exo ->
            playerView.post { if (player === exo) syncPlaybackUi(exo) } }
    }

    private fun goFullscreen() {
        if (resolvingEp) {
            Toast.makeText(this, "正在解析这一集,等一下", Toast.LENGTH_SHORT).show()
            return
        }
        if (curUrl.isEmpty()) {
            Toast.makeText(this, "还没开始播放", Toast.LENGTH_SHORT).show()
            return
        }
        saveProgress()
        wasPlaying = player?.isPlaying == true
        val pos = player?.currentPosition ?: 0L
        // 把播放器实例交接给全屏页复用(缓冲不断);详情页不再持有,避免 onStop 暂停/释放
        val vw = player?.videoFormat?.width ?: 0
        val vh = player?.videoFormat?.height ?: 0
        exoListener?.let { l -> player?.removeListener(l) }
        Ui.handedPlayer = player; Ui.handedUrl = curUrl; Ui.handedHeader = curHeader
        playerView.player = null
        player = null
        val epsJson = JSONArray().apply {
            (episodes.getOrNull(curLine) ?: emptyList()).forEach { ep ->
                put(JSONArray().put(ep.first).put(ep.second))
            }
        }
        // 全部线路一起传过去,全屏里「清晰度」能切线路
        val linesJson = JSONArray().apply {
            episodes.forEachIndexed { i, eps ->
                put(JSONObject().apply {
                    put("flag", flags.getOrNull(i) ?: "")
                    put("eps", JSONArray().apply {
                        eps.forEach { ep -> put(JSONArray().put(ep.first).put(ep.second)) }
                    })
                })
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
            putExtra("apiUrl", curApiUrl)
            putExtra("ext", curExt)
            putExtra("flag", this@DetailActivity.flags.getOrNull(curLine) ?: "")
            putExtra("episodes", epsJson.toString())
            putExtra("lines", linesJson.toString())
            putExtra("curLine", curLine)
            putExtra("epIndex", curEp)
            putExtra("vodId", vodId)
            putExtra("pic", curPic)
            putExtra("siteName", curSiteName)
            putExtra("siblings", JSONArray().apply {
                siblings.forEach { s -> put(JSONObject().apply {
                    put("id", s.first); put("name", s.second); put("pic", s.third) }) }
            }.toString())
            putExtra("siblingIndex", siblingIndex)
            putExtra("liveStreamer", isLiveStreamer())
            if (pendingKernel.isNotEmpty()) putExtra("kernel", pendingKernel); pendingKernel = ""
            putExtra("vw", vw); putExtra("vh", vh)
        }, 1)
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    private var pendingPos = 0L
    private var pendingForce = false // pendingPos是定版位置(含0),不再读旧进度

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || data == null) return
        speed = data.getFloatExtra("speed", speed)
        val ep = data.getIntExtra("epIndex", curEp)
        val line = data.getIntExtra("curLine", curLine)
        val pos = data.getLongExtra("pos", 0L)
        val playing = data.getBooleanExtra("playing", true)
        wasPlaying = playing
        if (data.getBooleanExtra("autoSwitch", false)) {
            // 全屏所有线路都放不出来:回详情自动切别的源
            triedLines.addAll(episodes.indices)
            status.text = "所有线路都放不出来,自动切别的源…"
            tryAutoSwitchSource()
            return
        }
        val sibIdx = data.getIntExtra("siblingIndex", siblingIndex)
        val backUrl = data.getStringExtra("url") ?: ""
        if (backUrl.isNotEmpty()) curUrl = backUrl // 全屏换过线路/地址也同步,防回小屏播旧址
        if (Ui.handedHeader.isNotEmpty()) curHeader = Ui.handedHeader
        if (sibIdx != siblingIndex && sibIdx in siblings.indices) {
            // 全屏里换了主播:详情页同步到新主播,接回同一播放器继续播
            switchSiblingTo(sibIdx, keepUrl = backUrl,
                keepPos = pos, keepPlaying = playing, keepEp = ep, keepLine = line)
        } else if ((ep != curEp || line != curLine) && ep >= 0) {
            playEp(line, ep, startPos = pos)
        } else if (Ui.handedPlayer != null) {
            // 全屏交回同一集播放器:直接接回小屏,缓冲不断,同步进度/播放状态
            if (ep >= 0) { curLine = line; curEp = ep }
            syncEpUi()
            startInline(curUrl, curHeader, pos, autoPlay = playing)
        } else {
            if (ep >= 0) { curLine = line; curEp = ep }
            syncEpUi()
            if (pos > 0) player?.seekTo(pos)
            if (playing) player?.play() else player?.pause()
            player?.let { syncPlaybackUi(it) }
        }
    }

    // ---------- 右上角 ⋮ 功能菜单(作用于当前播放集) ----------

    private fun curEpTitle(): String {
        val eps = episodes.getOrNull(curLine) ?: emptyList()
        val ep = eps.getOrNull(curEp)?.first ?: ""
        val vod = if (::titleView.isInitialized) titleView.text.toString()
            else title.toString()
        return Downloader.epTitle(vod, ep, curEp, eps.size)
    }

    private fun setDetailTop(show: Boolean) {
        detailTopShown = show
        if (::detailTopBar.isInitialized)
            detailTopBar.visibility = if (show) View.VISIBLE else View.GONE
        // 顶栏出来画质顺滑往下拉避开返回/剧名,藏起来回左上角
        if (::qualityView.isInitialized) {
            qualityView.animate()
                .translationY(if (show) Ui.dp(this, 42).toFloat() else 0f)
                .setDuration(250)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }
        if (show) pokeDetailTop() else detailHandler.removeCallbacks(detailHideTop)
    }
    private fun pokeDetailTop() {
        detailHandler.removeCallbacks(detailHideTop)
        detailHandler.postDelayed(detailHideTop, 4000)
    }
    private fun updateDetailTopTitle() {
        if (!::detailTopTitle.isInitialized) return
        val ep = episodes.getOrNull(curLine)?.getOrNull(curEp)?.first ?: ""
        val name = if (::titleView.isInitialized) titleView.text.toString() else title.toString()
        detailTopTitle.text = if (ep.isNotEmpty()) "$name · $ep" else name
        detailTopTitle.isSelected = true
    }
    /** 点下载:先选方式(1DM/本地),再弹集数勾选页(竖排小方格,默认勾当前集);
     *  单集剧不弹勾选页,直接下。 */
    private fun doDownloadDetail() {
        if (curUrl.isEmpty()) {
            Toast.makeText(this, "还没开始播放", Toast.LENGTH_SHORT).show(); return
        }
        val eps = episodes.getOrNull(curLine) ?: emptyList()
        if (eps.size <= 1) {
            Downloader.start(this, curUrl, curHeader, curEpTitle(), curFormat)
        } else {
            Downloader.chooseMode(this, curEpTitle()) { mode ->
                showBatchDownload(defaultAll = false, mode = mode)
            }
        }
    }

    /** 批量下载:多选当前线路集数(默认全选,全选/反选),逐集解析后入队。 */
    private fun showBatchDownload(defaultAll: Boolean = false, mode: String? = null) {
        val eps = episodes.getOrNull(curLine) ?: emptyList()
        if (eps.isEmpty()) {
            Toast.makeText(this, "这一条线路没有集数", Toast.LENGTH_SHORT).show(); return
        }
        if (batchResolving) {
            Toast.makeText(this, "正在逐集解析,稍等一下", Toast.LENGTH_SHORT).show(); return
        }
        val d = { v: Int -> Ui.dp(this, v) }
        val selected = BooleanArray(eps.size) { defaultAll || it == curEp }
        val lineName = flags.getOrNull(curLine)?.ifEmpty { "线路${curLine + 1}" }
            ?: "线路${curLine + 1}"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF21A1A1A.toInt())
            setPadding(d(6), d(12), d(6), d(8))
        }
        box.addView(TextView(this).apply {
            text = (if (mode != null) "选择集数" else "批量下载") + " · $lineName"
            textSize = 19f; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(d(14), d(2), d(14), d(4))
        })
        val countView = TextView(this).apply {
            textSize = 14f; setTextColor(0xCCFFFFFF.toInt())
            setPadding(d(14), 0, d(14), d(8))
        }
        box.addView(countView)
        fun refreshCount() {
            countView.text = "${titleView.text} · 共${eps.size}集," +
                "已选${selected.count { it }}集 · 上下滑动选集"
        }
        val checks = ArrayList<CheckBox>()
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        eps.forEachIndexed { idx, ep ->
            val cb = CheckBox(this).apply {
                text = ep.first; textSize = 16f; setTextColor(Color.WHITE)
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
        lateinit var dlg: AlertDialog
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
                    Toast.makeText(this@DetailActivity, "先选几集再下载",
                        Toast.LENGTH_SHORT).show()
                } else {
                    dlg.dismiss()
                    resolveBatch(curLine, picked, mode)
                }
            }
        })
        box.addView(btnRow)
        dlg = AlertDialog.Builder(this).setView(box).create()
        dlg.show()
    }

    /** 批量逐集解析直链(当前集已播的直接用现地址,parse=1 的逐集嗅探),
     *  解析完交给 Downloader.startBatch 二选一入队;失败的集跳过并报数。 */
    private fun resolveBatch(line: Int, picked: List<Int>, mode: String? = null) {
        val eps = episodes.getOrNull(line) ?: return
        val flag = flags.getOrNull(line) ?: ""
        val vodName = titleView.text.toString()
        val items = ArrayList<Downloader.BatchItem>()
        var failed = 0
        batchResolving = true
        fun next(pos: Int) {
            if (isFinishing || isDestroyed) { batchResolving = false; return }
            if (pos >= picked.size) {
                batchResolving = false
                if (failed > 0) Toast.makeText(this,
                    "$failed 集解析不出来,已跳过", Toast.LENGTH_LONG).show()
                if (items.isEmpty()) {
                    status.text = "批量下载:选的集都解析不出来,换条线路试试"
                    Toast.makeText(this, "选的集都解析不出来,换条线路试试",
                        Toast.LENGTH_LONG).show()
                } else {
                    if (mode == null) {
                        status.text = "批量下载 ${items.size} 集已解析好,选下载方式"
                        Downloader.startBatch(this, items)
                    } else {
                        status.text = "已解析好 ${items.size} 集,开始下载"
                        Downloader.startBatchWithMode(this, items, mode)
                    }
                }
                return
            }
            val epIdx = picked[pos]
            val ep = eps.getOrNull(epIdx)
            if (ep == null) { failed++; next(pos + 1); return }
            status.text = "批量解析 ${pos + 1}/${picked.size}:${ep.first} …"
            val epTitle = Downloader.epTitle(vodName, ep.first, epIdx, eps.size)
            if (line == curLine && epIdx == curEp && curUrl.isNotEmpty() &&
                !Ui.isImageUrl(curUrl)) {
                items.add(Downloader.BatchItem(epTitle, curUrl, curHeader, curFormat))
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
                            status.text = "批量嗅探 ${pos + 1}/${picked.size}:${ep.first} …"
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
    private fun doCastDetail() {
        if (curUrl.isEmpty()) {
            Toast.makeText(this, "还没开始播放", Toast.LENGTH_SHORT).show(); return
        }
        if (curUrl.contains("127.0.0.1") || curUrl.contains("://localhost")) {
            Toast.makeText(this, "当前是本地代理地址,电视够不着;可试系统投屏(镜像)",
                Toast.LENGTH_LONG).show()
        }
        Dlna.showCastDialog(this, curUrl, curEpTitle(), curFormat,
            player?.currentPosition ?: 0L, castingDevice) { dev -> castingDevice = dev }
    }
    private fun showInfoDetail() {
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
        val vf = player?.videoFormat
        val res = if (vf != null && vf.width > 0) "${vf.width} x ${vf.height}" else "(未知)"
        val info = buildString {
            append("剧名: ${titleView.text}")
            val ep = episodes.getOrNull(curLine)?.getOrNull(curEp)?.first ?: ""
            if (ep.isNotEmpty()) append("\n集数: $ep")
            append("\n分辨率: $res")
            if (curFormat.isNotEmpty()) append("\n格式: $curFormat")
            append("\nUser-Agent: ${h("User-Agent", "UA")}")
            append("\nReferer: ${h("Referer", "Referrer")}")
            append("\n播放地址: ${curUrl.ifEmpty { "(无)" }}")
        }
        val tv = TextView(this).apply {
            text = info; textSize = 13f; setTextIsSelectable(true)
            setPadding(Ui.dp(this@DetailActivity, 20), Ui.dp(this@DetailActivity, 14),
                Ui.dp(this@DetailActivity, 20), Ui.dp(this@DetailActivity, 6))
        }
        fun copy(label: String, text: String) {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
            Toast.makeText(this, "已复制$label", Toast.LENGTH_SHORT).show()
        }
        AlertDialog.Builder(this).setTitle("视频数据")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("复制地址") { _, _ -> copy("播放地址", curUrl) }
            .setNeutralButton("复制全部") { _, _ -> copy("视频数据", info) }
            .setNegativeButton("关闭", null).show()
    }

    private fun showDetailMenu() {
        PlayerMenu.show(this, object : PlayerMenu.Host {
            override val playing: Boolean get() = curUrl.isNotEmpty()
            override fun qualityLabel(): String {
                val lineName = flags.getOrNull(curLine)?.ifEmpty { "线路${curLine + 1}" } ?: ""
                val vf = player?.videoFormat
                val res = if (vf != null && vf.height > 0) "${vf.height}p" else ""
                return listOf(lineName, res).filter { it.isNotEmpty() }
                    .joinToString(" · ")
            }
            override fun onQuality(): Boolean { showQualityDialog(); return true }
            override fun danmakuOn(): Boolean = getSharedPreferences("zaier", MODE_PRIVATE)
                .getBoolean("danmaku_on", false)
            override fun onDanmaku(on: Boolean) {
                getSharedPreferences("zaier", MODE_PRIVATE).edit()
                    .putBoolean("danmaku_on", on).apply()
                danmakuLayer.visibility = if (on) View.VISIBLE else View.GONE
                if (on) spawnDanmaku("弹幕已开启 · 当前源暂无弹幕数据,接入弹幕源后自动显示")
                else {
                    danmakuLayer.removeAllViews()
                    Toast.makeText(this@DetailActivity, "弹幕已关闭",
                        Toast.LENGTH_SHORT).show()
                }
            }
            override fun onDownload(): Boolean {
                doDownloadDetail()
                return true
            }
            override fun ratioLabel(): String = getSharedPreferences("zaier", MODE_PRIVATE)
                .getString("player_ratio", "裁剪") ?: "裁剪"
            override fun onRatio() =
                PlayerMenu.showDefaultRatio(this@DetailActivity) { applyDetailRatio() }
            override fun onCast(): Boolean {
                if (curUrl.contains("127.0.0.1") || curUrl.contains("://localhost")) {
                    Toast.makeText(this@DetailActivity,
                        "当前是本地代理地址,电视够不着;可试系统投屏(镜像)",
                        Toast.LENGTH_LONG).show()
                }
                Dlna.showCastDialog(this@DetailActivity, curUrl, curEpTitle(),
                    curFormat, player?.currentPosition ?: 0L, castingDevice) { dev ->
                    castingDevice = dev
                }
                return true
            }
            override fun onPip(): Boolean = enterPip()
            override fun onSettings() {
                startActivity(Intent(this@DetailActivity, SettingsActivity::class.java))
            }
            override fun speed(): Float = this@DetailActivity.speed
            override fun onSpeed(s: Float) {
                speed = s
                player?.setPlaybackSpeed(s)
                detailBar?.syncSpeed(s)
            }
        })
    }

    /** 清晰度:切线路(对上同一集)+ EXO 画质轨。 */
    private fun showQualityDialog() {
        val d = { v: Int -> Ui.dp(this, v) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF21A1A1A.toInt())
            setPadding(d(16), d(12), d(16), d(12))
        }
        lateinit var dialog: AlertDialog
        fun head(text: String) = TextView(this).apply {
            this.text = text; textSize = 15f; setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, d(6), 0, d(8))
        }
        fun chipRow(): Pair<HorizontalScrollView, LinearLayout> {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            return HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false; addView(row)
            } to row
        }
        fun addChip(row: LinearLayout, label: String, selected: Boolean,
                    click: () -> Unit) {
            val btn = Ui.chip(this, label, selected)
            btn.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, d(10), 0)
            }
            btn.setOnClickListener { click() }
            row.addView(btn)
        }
        box.addView(head("线路"))
        if (flags.size <= 1) {
            box.addView(TextView(this).apply {
                text = "只有一条线路" + (flags.firstOrNull()?.let { ":$it" } ?: "")
                textSize = 14f; setTextColor(0xCCFFFFFF.toInt())
            })
        } else {
            val (scroll, row) = chipRow()
            flags.forEachIndexed { idx, flag ->
                addChip(row, flag.ifEmpty { "线路${idx + 1}" }, idx == curLine) {
                    dialog.dismiss()
                    if (idx != curLine) {
                        val curName = episodes.getOrNull(curLine)
                            ?.getOrNull(curEp)?.first
                        val eps = episodes.getOrNull(idx) ?: emptyList()
                        var target = eps.indexOfFirst { it.first == curName }
                        if (target < 0) target = curEp.coerceIn(0, maxOf(0, eps.size - 1))
                        val keepPos = if (resolvingEp) 0L
                            else player?.currentPosition ?: 0L
                        Toast.makeText(this, "切换到线路:${flag.ifEmpty { "线路${idx + 1}" }}",
                            Toast.LENGTH_SHORT).show()
                        playEp(idx, target, startPos = keepPos)
                    }
                }
            }
            box.addView(scroll)
        }
        box.addView(head("画质"))
        val exo = player
        val groups = exo?.currentTracks?.groups
            ?.filter { it.type == C.TRACK_TYPE_VIDEO } ?: emptyList()
        if (exo == null || groups.sumOf { it.length } <= 1) {
            val vf = exo?.videoFormat
            box.addView(TextView(this).apply {
                text = if (vf != null && vf.height > 0)
                    "当前 ${vf.width}×${vf.height},这个流只有一档画质"
                else "这个流只有一档画质"
                textSize = 14f; setTextColor(0xCCFFFFFF.toInt())
            })
        } else {
            val (scroll, row) = chipRow()
            val hasOverride = exo.trackSelectionParameters.overrides.isNotEmpty()
            addChip(row, "自动", !hasOverride) {
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
                Toast.makeText(this, "画质:自动", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            for (g in groups) for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val label = (if (f.height > 0) "${f.height}p"
                    else if (f.bitrate > 0) "%.1fMbps".format(f.bitrate / 1_000_000f)
                    else "画质${i + 1}") +
                    if (f.bitrate > 0 && f.height > 0)
                        " · %.1fM".format(f.bitrate / 1_000_000f) else ""
                addChip(row, label, hasOverride && g.isTrackSelected(i)) {
                    exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .build()
                    Toast.makeText(this, "画质:$label", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
            box.addView(scroll)
        }
        dialog = AlertDialog.Builder(this)
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("关闭", null)
            .create()
        dialog.show()
    }

    /** 小屏画幅:原屏 FIT / 裁剪 ZOOM / 铺满 FILL;定框比例在 16:9 框内居中。 */
    private fun applyDetailRatio() {
        if (!::playerView.isInitialized || !::playerBox.isInitialized) return
        val ratio = getSharedPreferences("zaier", MODE_PRIVATE)
            .getString("player_ratio", "裁剪") ?: "裁剪"
        val frame = when (ratio) {
            "16:9" -> 16 to 9; "9:16" -> 9 to 16; "4:3" -> 4 to 3; else -> null
        }
        if (frame == null) {
            playerView.resizeMode = when (ratio) {
                "原屏" -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                "铺满" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                else -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
            playerView.layoutParams = FrameLayout.LayoutParams(-1, -1)
        } else {
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            playerBox.post {
                val bw = playerBox.width; val bh = playerBox.height
                if (bw > 0 && bh > 0) {
                    var w = bw; var h = bw * frame.second / frame.first
                    if (h > bh) { h = bh; w = bh * frame.first / frame.second }
                    playerView.layoutParams =
                        FrameLayout.LayoutParams(w, h, Gravity.CENTER)
                }
            }
        }
    }

    private fun spawnDanmaku(text: String) {
        if (danmakuLayer.width == 0) {
            danmakuLayer.post { spawnDanmaku(text) }; return
        }
        val tv = TextView(this).apply {
            this.text = text; textSize = 15f; setTextColor(Color.WHITE)
            setShadowLayer(4f, 1f, 1f, Color.BLACK)
            maxLines = 1
        }
        danmakuLayer.addView(tv, FrameLayout.LayoutParams(-2, -2).apply {
            topMargin = Ui.dp(this@DetailActivity, 40)
        })
        tv.post {
            tv.translationX = danmakuLayer.width.toFloat()
            tv.animate().translationX(-tv.width.toFloat())
                .setDuration(9000)
                .withEndAction { danmakuLayer.removeView(tv) }
                .start()
        }
    }

    /** 小窗播放(画中画):小窗里只留播放器。 */
    private fun enterPip(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 26 ||
            !packageManager.hasSystemFeature(
                PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "这台手机不支持小窗播放", Toast.LENGTH_LONG).show()
            return false
        }
        val vf = player?.videoFormat
        var w = vf?.width ?: 0; var h = vf?.height ?: 0
        if (w <= 0 || h <= 0) { w = 16; h = 9 }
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

    override fun onResume() {
        super.onResume()
        Ui.detailAlive = true
        // wasPlaying 只用一次:退主页后旧标记残留会让下次进来自己出声
        val resume = wasPlaying; wasPlaying = false
        if (resume && !isFinishing) player?.play()
        player?.let { syncPlaybackUi(it) } // 回小屏藏残留转圈/缓冲中
        saveHandler.removeCallbacks(saveRunnable)
        saveHandler.postDelayed(saveRunnable, 5000)
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        saveHandler.removeCallbacks(saveRunnable)
        if (isFinishing) { // 退主页/小窗点关闭:停干净,不留声音
            wasPlaying = false
            try { player?.stop() } catch (e: Exception) { }
            return
        }
        wasPlaying = player?.isPlaying == true
        if (android.os.Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode) return
        player?.pause()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!inPip && ::playerBox.isInitialized) {
            val w = resources.displayMetrics.widthPixels
            val h = resources.displayMetrics.heightPixels
            playerBox.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                minOf(w * 9 / 16, h * 3 / 5))
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (!::detailRoot.isInitialized) return
        // 小窗里只留播放器,回来恢复详情内容
        for (i in 0 until detailRoot.childCount) {
            val child = detailRoot.getChildAt(i)
            if (child !== playerBox)
                child.visibility = if (inPip) View.GONE else View.VISIBLE
        }
        playerBox.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            if (inPip) ViewGroup.LayoutParams.MATCH_PARENT
            else minOf(resources.displayMetrics.widthPixels * 9 / 16,
                resources.displayMetrics.heightPixels * 3 / 5))
    }

    override fun onDestroy() {
        sniffToken++; sniffCancel?.invoke(); sniffCancel = null
        manualSeq++; autoSwitchSeq++ // 作废选源/自动切源的迟到回调,免得碰已销毁页面
        saveProgress()
        // 两个 Handler 的延时回调全清(顶栏隐藏/切线路/搜索超时/定时存进度等),
        // 不留回调在页面销毁后还跑
        detailHandler.removeCallbacksAndMessages(null)
        saveHandler.removeCallbacksAndMessages(null)
        wasPlaying = false
        Ui.detailAlive = false
        try { player?.stop() } catch (e: Exception) { }
        player?.release(); player = null
        Ui.releaseHanded() // 交接中没人接管的也停掉,免得退主页还有声音
        super.onDestroy()
    }
}
