package com.zaier.shell

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** 全局配色与圆角控件:主题可切换(设置页「主题」栏),背景代码渐变,无外部图片。 */
object Ui {
    /** 一套主题:渐变背景三色 + 深色/卡片/按钮/强调色。 */
    data class Theme(val key: String, val name: String, val emoji: String,
                     val top: String, val mid: String, val bottom: String,
                     val dark: String, val card: String, val btn: String,
                     val btnText: String, val accent: String)

    val THEMES = listOf(
        Theme("teal", "青绿默认", "🌿", "#A8D8D0", "#3FA97C", "#2E8B74",
            "#1B4D3E", "#256F5C", "#C7D8E8", "#33475B", "#FFD166"),
        Theme("night", "深夜黑", "🌙", "#3A3F4B", "#1E2129", "#101216",
            "#0B0D10", "#262B33", "#3D4654", "#E8ECF2", "#FFD166"),
        Theme("sakura", "樱花粉", "🌸", "#FBDCE5", "#F49AC1", "#E56B9F",
            "#8E2A55", "#D9578B", "#FCE4EC", "#7A2E4D", "#FFF3B0"),
        Theme("ocean", "海洋蓝", "🌊", "#A9D6F5", "#3E8EDE", "#1D5FA8",
            "#0E3A66", "#2B6CB0", "#D6EAF8", "#1B3A5C", "#FFD166"),
        Theme("sunset", "落日橙", "🌇", "#FBD9A7", "#F08A4B", "#D95D39",
            "#7A2E12", "#C65A2E", "#FDEBD0", "#6E3410", "#FFF3B0"),
        Theme("grape", "葡萄紫", "🍇", "#D9C7F5", "#8E6BC8", "#5E3FA3",
            "#33205E", "#6D4FB0", "#E8DEF8", "#3D2A63", "#FFD166")
    )

    var theme: Theme = THEMES[0]
        private set

    /** 从 SharedPreferences "zaier" 的 theme 键加载当前主题,各页面 onCreate 先调。 */
    fun loadTheme(ctx: Context): Theme {
        val key = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getString("theme", "teal")
        theme = THEMES.firstOrNull { it.key == key } ?: THEMES[0]
        return theme
    }

    fun setTheme(ctx: Context, key: String) {
        theme = THEMES.firstOrNull { it.key == key } ?: THEMES[0]
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .edit().putString("theme", theme.key).apply()
    }

    /** 主题背景渐变(首页/设置):上浅下深三色。 */
    fun bgGradient(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.parseColor(theme.top), Color.parseColor(theme.mid),
            Color.parseColor(theme.bottom)))

    /** 壁纸文件(壁纸页下载保存),存在则各页背景用它。 */
    fun wallpaperFile(ctx: Context) = java.io.File(ctx.filesDir, "wallpaper.jpg")

    /** 根布局背景:有壁纸用壁纸图(铺满裁切),否则主题渐变。 */
    fun applyBackground(ctx: Context, root: View) {
        val f = wallpaperFile(ctx)
        val use = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getBoolean("wallpaper_on", false)
        if (use && f.exists() && f.length() > 0) {
            try {
                val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                if (bmp != null) {
                    root.background = android.graphics.drawable.BitmapDrawable(
                        ctx.resources, bmp).apply {
                        gravity = android.view.Gravity.FILL
                    }
                    return
                }
            } catch (e: Exception) { }
        }
        root.background = bgGradient()
    }

    /** 详情页背景渐变:主题中色到深色。 */
    fun detailGradient(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.parseColor(theme.mid), Color.parseColor(theme.dark)))

    val BG get() = Color.parseColor(theme.bottom)
    val BG_DARK get() = Color.parseColor(theme.dark)
    val CARD get() = Color.parseColor(theme.card)
    val BTN get() = Color.parseColor(theme.btn)
    val BTN_TEXT get() = Color.parseColor(theme.btnText)
    val ACCENT get() = Color.parseColor(theme.accent)

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun round(color: Int, radiusDp: Int, ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(ctx, radiusDp).toFloat()
        }

    fun roundStroke(radiusDp: Int, ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setStroke(dp(ctx, 1), Color.WHITE)
        }

    /** 浅色圆角按钮,selected 时高亮描边+加粗色。 */
    fun chip(ctx: Context, text: String, selected: Boolean = false): Button =
        Button(ctx).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(if (selected) BG_DARK else BTN_TEXT)
            background = if (selected) GradientDrawable().apply {
                setColor(ACCENT); cornerRadius = dp(ctx, 10).toFloat()
            } else round(BTN, 10, ctx)
            val p = dp(ctx, 6)
            setPadding(dp(ctx, 16), p, dp(ctx, 16), p)
            minHeight = 0; minimumHeight = 0
        }

    /** 圆形图标:白圆底 + 立方体 emoji,代替文字标题。 */
    fun logo(ctx: Context, sizeDp: Int): FrameLayout {
        val size = dp(ctx, sizeDp)
        return FrameLayout(ctx).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(size, size)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.WHITE)
            }
            addView(TextView(ctx).apply {
                text = "🧊"; textSize = sizeDp * 0.52f; gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            })
        }
    }

    /**
     * 列表上下文:点海报进详情时把当前列表顺序(前后各100条)一起带过去,
     * 观看中能按列表顺序切上一位/下一位主播(半糖等直播类源),不用返回列表再点。
     * 返回 JSON 字符串和当前条目在其中的位置;找不到返回空。
     */
    fun siblingsJson(list: List<JSONObject>, cur: JSONObject): Pair<String, Int> {
        val idx = list.indexOfFirst { it === cur }
        if (idx < 0 || list.size <= 1) return "" to -1
        val from = maxOf(0, idx - 100)
        val to = minOf(list.size, idx + 101)
        val arr = JSONArray()
        for (i in from until to) {
            val o = list[i]
            arr.put(JSONObject().apply {
                put("id", o.optString("vod_id"))
                put("name", o.optString("vod_name").take(60))
                put("pic", o.optString("vod_pic"))
            })
        }
        return arr.toString() to (idx - from)
    }

    /** 让出状态栏和系统导航区:根布局上下加系统栏高度的 padding。 */
    fun applyBarInsets(root: View) {
        val origTop = root.paddingTop
        val origBottom = root.paddingBottom
        val origLeft = root.paddingLeft
        val origRight = root.paddingRight
        root.setOnApplyWindowInsetsListener { v, insets ->
            val top: Int
            val bottom: Int
            val left: Int
            val right: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                top = bars.top; bottom = bars.bottom; left = bars.left; right = bars.right
            } else {
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
            }
            v.setPadding(origLeft + left, origTop + top, origRight + right, origBottom + bottom)
            insets
        }
        root.requestApplyInsets()
    }

    fun label(ctx: Context, text: String, size: Float, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = size
            setTextColor(Color.WHITE)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    /**
     * 按 format/URL 判断流类型建 MediaItem。
     * 很多源的 m3u8 是代理地址(如 .../m3u8/proxy?path=xx.m3u8),路径段没有 .m3u8 后缀,
     * MediaItem.fromUri 会误判成普通文件导致播放失败,必须显式给 mimeType。
     */
    /**
     * 快速首帧缓冲:起播只等约1秒、卡顿后约2秒就续播(默认要等更多),
     * 同时最大缓冲1分钟减少中途卡顿;回退缓冲15秒方便拖回。
     */
    fun loadControl(): LoadControl = DefaultLoadControl.Builder()
        // 爸爸报很多站缓冲慢:最大缓冲60秒->90秒,网速一抖有存货顶着少转圈;
        // 起播等0.8秒、卡后1.5秒续播,起播不拖。内存缓冲不落盘,不涨缓存。
        .setBufferDurationsMs(25000, 90000, 800, 1500)
        .setPrioritizeTimeOverSizeThresholds(true)
        .setBackBuffer(15000, true)
        .build()

    /** 播放 HTTP 工厂统一入口:源没给 UA 时补浏览器 UA(ExoPlayerLib 的 UA
     *  常被 CDN 限速/拦),连接超时6秒快失败快重试,读超时30秒容忍慢分片。 */
    fun httpFactory(headers: Map<String, String>):
            androidx.media3.datasource.DefaultHttpDataSource.Factory {
        val merged = LinkedHashMap<String, String>()
        merged["User-Agent"] = "Mozilla/5.0 (Linux; Android 13) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        merged["Accept-Language"] = "zh-CN,zh;q=0.9"
        merged.putAll(headers) // 源给的头优先,同名覆盖默认
        return androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(6000).setReadTimeoutMs(30000)
            .setDefaultRequestProperties(merged)
    }

    // 详情小屏 <-> 全屏共用同一个 EXO 实例交接:缓冲不断,切换秒出画面
    var handedPlayer: ExoPlayer? = null
    var handedUrl: String = ""
    var handedHeader: String = ""
    /** 详情页是否还活着:全屏交回播放器前确认,详情已销毁就直接释放免得后台出声。 */
    var detailAlive: Boolean = false

    /** 释放交接中无人接管的播放器(退主页/小窗关闭后残留声音的兜底)。 */
    fun releaseHanded() {
        val p = handedPlayer ?: return
        handedPlayer = null; handedUrl = ""; handedHeader = ""
        try { p.stop() } catch (e: Exception) { }
        try { p.release() } catch (e: Exception) { }
    }

    /** 播放音频属性:开音频焦点管理,退后台/被其它应用抢焦点时自动停。 */
    fun audioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()

    private var exoCache: SimpleCache? = null

    /** 共享磁盘缓存(封顶64MB):只为小屏与全屏交接和拖动,不整集落盘涨缓存。 */
    @Synchronized
    fun cachedFactory(ctx: Context, upstream: DataSource.Factory): DataSource.Factory {
        val cache = exoCache ?: try {
            SimpleCache(File(ctx.cacheDir, "exo_cache"),
                LeastRecentlyUsedCacheEvictor(CacheTrim.EXO_CAP),
                StandaloneDatabaseProvider(ctx)).also { exoCache = it }
        } catch (e: Exception) { null }
        if (cache == null) return AdFilter.wrap(ctx, upstream)
        // 去广告过滤包在缓存外层:m3u8 清单先摘广告段再喂播放器
        return AdFilter.wrap(ctx, CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            // 不再边播边写盘:每段分片落盘+64MB封顶淘汰在慢闪存上拖缓冲;
            // 已有缓存仍可读,小屏<->全屏交接靠内存缓冲不断,封顶不变。
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR))
    }

    /** 设置页清缓存前释放播放缓存,免得删了目录索引还占着。 */
    @Synchronized
    fun clearExoCache() {
        try { exoCache?.release() } catch (e: Exception) { }
        exoCache = null
    }

    /** 地址本身就是图片(海报/封面被当视频给):播放前先拦下走兜底,别喂播放器。 */
    fun isImageUrl(url: String): Boolean {
        val u = url.substringBefore("@Referer=").substringBefore("@User-Agent=")
            .substringBefore('?').substringBefore('#').lowercase()
        if (u.contains(".m3u8") || u.contains(".mpd") || u.contains(".mp4")) return false
        return Regex("\\.(jpg|jpeg|png|gif|webp|avif|bmp|svg|ico)$")
            .containsMatchIn(u)
    }

    /** 播放器报错是不是「拿到的不是视频」:清单/容器解析坏,或代理刚回了图片。 */
    fun isBadStreamError(error: androidx.media3.common.PlaybackException): Boolean {
        val n = error.errorCodeName
        return n.contains("PARSING_MANIFEST") || n.contains("PARSING_CONTAINER") ||
            ProxyServer.lastWasImage()
    }

    /** 播放失败只说大白话一句,不显示错误码和代理响应乱码。 */
    fun plainPlayError(error: androidx.media3.common.PlaybackException): String {
        val n = error.errorCodeName
        return when {
            n.contains("PARSING") || ProxyServer.lastWasImage() ->
                "播放失败:这个地址不是视频,换一集或换个线路试试"
            n.contains("BAD_HTTP_STATUS") -> "播放失败:视频地址失效了,换一集或换个线路试试"
            n.contains("NETWORK") || n.contains("TIMEOUT") ->
                "播放失败:网络连不上,检查网络后重试"
            n.contains("DECODER") || n.contains("DECODING") ->
                "播放失败:这个视频解不了,换个内核或换一集试试"
            else -> "播放失败,换一集或换个线路试试"
        }
    }

    fun mediaItem(url: String, format: String = ""): MediaItem {
        val f = format.lowercase()
        val u = url.lowercase()
        val mime = when {
            f == "hls" || f == "m3u8" || u.contains(".m3u8") || u.contains("/m3u8/") ->
                MimeTypes.APPLICATION_M3U8
            f == "dash" || f == "mpd" || u.contains(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
        return if (mime == null) MediaItem.fromUri(url)
        else MediaItem.Builder().setUri(url).setMimeType(mime).build()
    }
}
