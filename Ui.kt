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

    /** 内置壁纸:本地画出来,不依赖外网图床,国内直连也能看。 */
    data class BuiltinWallpaper(val name: String, val emoji: String,
                                val top: String, val mid: String,
                                val bottom: String, val sun: String,
                                val kind: String)

    val WALLPAPERS = listOf(
        BuiltinWallpaper("星空山峦", "🌌", "#0B1026", "#1B2A52", "#0A0E1A", "#F5F3CE", "stars"),
        BuiltinWallpaper("海上日出", "🌅", "#FDE8C8", "#F7A56B", "#2E6DA4", "#FFF3B0", "sea"),
        BuiltinWallpaper("森林晨雾", "🌲", "#DDEBD2", "#7FB069", "#2D5016", "#FFFDE7", "forest"),
        BuiltinWallpaper("沙漠落日", "🏜️", "#FBE3B9", "#ED9B5A", "#9C4A1F", "#FFE8A3", "dune"),
        BuiltinWallpaper("极光之夜", "🌠", "#04121E", "#0B3D4A", "#06202B", "#B8FFD9", "aurora"),
        BuiltinWallpaper("湖畔晚霞", "🏞️", "#FBDCE5", "#C86B98", "#3E4A7A", "#FFE3EC", "sea"),
        BuiltinWallpaper("云海之巅", "☁️", "#D6EAF8", "#85B8E8", "#4A6FA5", "#FFFFFF", "cloud"),
        BuiltinWallpaper("竹林清风", "🎋", "#E3F2D8", "#8FCB9B", "#2E6B4F", "#F1FFD6", "forest"),
        BuiltinWallpaper("雪山星河", "🏔️", "#1A2340", "#3E5C8A", "#DCE9F5", "#FFFFFF", "stars")
    )

    /** 本地生成一张壁纸图:渐变天空 + 太阳/月亮 + 山峦/海浪/云层剪影。 */
    fun renderWallpaper(wp: BuiltinWallpaper, w: Int, h: Int): android.graphics.Bitmap {
        val bmp = android.graphics.Bitmap.createBitmap(
            w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.parseColor(wp.top), Color.parseColor(wp.mid),
                Color.parseColor(wp.bottom)), null,
            android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        val rnd = kotlin.random.Random(wp.name.hashCode())
        if (wp.kind == "stars" || wp.kind == "aurora") {
            paint.color = Color.WHITE
            repeat(220) {
                paint.alpha = 90 + rnd.nextInt(165)
                cv.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h * 0.62f,
                    1f + rnd.nextFloat() * w * 0.0022f, paint)
            }
            paint.alpha = 255
        }
        if (wp.kind == "aurora") {
            paint.color = Color.parseColor("#3DFFA8"); paint.alpha = 70
            val path = android.graphics.Path()
            path.moveTo(0f, h * 0.30f)
            path.cubicTo(w * 0.3f, h * 0.08f, w * 0.6f, h * 0.38f, w.toFloat(), h * 0.16f)
            path.lineTo(w.toFloat(), h * 0.34f)
            path.cubicTo(w * 0.6f, h * 0.52f, w * 0.3f, h * 0.24f, 0f, h * 0.46f)
            path.close(); cv.drawPath(path, paint)
            paint.alpha = 255
        }
        // 太阳/月亮(带光晕)
        val sunX = w * 0.72f; val sunY = h * 0.30f; val sunR = w * 0.085f
        paint.color = Color.parseColor(wp.sun); paint.alpha = 60
        cv.drawCircle(sunX, sunY, sunR * 2.1f, paint)
        paint.alpha = 255
        cv.drawCircle(sunX, sunY, sunR, paint)
        // 远近山峦/沙丘/云层三层剪影,越近越深
        val layers = listOf(0.58f to 90, 0.70f to 150, 0.83f to 225)
        for ((base, alpha) in layers) {
            paint.color = Color.parseColor(wp.bottom); paint.alpha = alpha
            val path = android.graphics.Path()
            path.moveTo(0f, h.toFloat())
            var x = 0f
            path.lineTo(0f, h * base)
            while (x < w) {
                val nx = x + w * (0.14f + rnd.nextFloat() * 0.16f)
                val ny = h * (base - 0.05f - rnd.nextFloat() * 0.10f)
                path.quadTo(x + (nx - x) / 2, ny, nx, h * (base + rnd.nextFloat() * 0.03f))
                x = nx
            }
            path.lineTo(w.toFloat(), h.toFloat()); path.close()
            cv.drawPath(path, paint)
        }
        paint.alpha = 255
        if (wp.kind == "sea") {
            paint.color = Color.WHITE; paint.alpha = 110
            paint.strokeWidth = h * 0.0022f; paint.style = android.graphics.Paint.Style.STROKE
            repeat(9) { i ->
                val y = h * (0.78f + i * 0.022f)
                cv.drawLine(w * (0.08f + rnd.nextFloat() * 0.5f), y,
                    w * (0.55f + rnd.nextFloat() * 0.4f), y, paint)
            }
            paint.style = android.graphics.Paint.Style.FILL; paint.alpha = 255
        }
        if (wp.kind == "cloud") {
            paint.color = Color.WHITE
            repeat(26) {
                paint.alpha = 70 + rnd.nextInt(110)
                cv.drawOval(rnd.nextFloat() * w * 0.85f,
                    h * (0.62f + rnd.nextFloat() * 0.32f),
                    w * (0.25f + rnd.nextFloat() * 0.4f),
                    h * (0.70f + rnd.nextFloat() * 0.32f), paint)
            }
            paint.alpha = 255
        }
        return bmp
    }

    var theme: Theme = THEMES[0]
        private set

    /** 从 SharedPreferences "zaier" 的 theme 键加载当前主题,各页面 onCreate 先调。
     *  顺手装崩溃日志(幂等):主页/详情/直播/设置等页都走这里,
     *  等于全 App 入口,不用改 MainActivity 也能在主页崩时留日志。 */
    fun loadTheme(ctx: Context): Theme {
        CrashLog.install(ctx)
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

    /** 壁纸文件(壁纸页下载/内置保存),存在则各页背景用它。 */
    fun wallpaperFile(ctx: Context) = java.io.File(ctx.filesDir, "wallpaper.jpg")

    /** 本地图片壁纸文件(相册选图存壳子本地,单独存,换内置/主题不丢)。 */
    fun localWallpaperFile(ctx: Context) =
        java.io.File(ctx.filesDir, "wallpaper_local.jpg")

    /** 根布局背景:有壁纸用壁纸图(铺满裁切),否则主题渐变。 */
    fun applyBackground(ctx: Context, root: View) {
        val prefs = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
        // wallpaper_source=local 用相册本地图,其余用下载/内置壁纸文件
        val f = if (prefs.getString("wallpaper_source", "") == "local" &&
            localWallpaperFile(ctx).exists()) localWallpaperFile(ctx)
        else wallpaperFile(ctx)
        val use = prefs.getBoolean("wallpaper_on", false)
        if (use && f.exists() && f.length() > 0) {
            try {
                val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                if (bmp != null) {
                    // 壁纸透明度(个性设置 wallpaper_alpha 百分比,默认100不透明):
                    // 壁纸图按档位变淡,底下垫主题渐变透出来
                    val alphaPct = prefs.getInt("wallpaper_alpha", 100)
                        .coerceIn(0, 100)
                    val wp = android.graphics.drawable.BitmapDrawable(
                        ctx.resources, bmp).apply {
                        gravity = android.view.Gravity.FILL
                        alpha = alphaPct * 255 / 100
                    }
                    root.background = if (alphaPct >= 100) wp else
                        android.graphics.drawable.LayerDrawable(
                            arrayOf(bgGradient(), wp))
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


    /** 界面语言:个性设置里中英切换,记住选择(ui_lang)。
     *  只翻壳子自己的界面文字;源站给的剧名/分类/集名不翻(词典精确匹配,
     *  没收录的原样显示)。 */
    fun lang(ctx: Context): String =
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getString("ui_lang", "zh") ?: "zh"

    private val EN = mapOf(
        "设置" to "Settings", "影视" to "Movies", "直播" to "Live",
        "影院" to "Cinema", "网格" to "Grid", "推荐" to "Featured",
        "配置管理" to "Sources", "点播" to "VOD Source",
        "本地源导入" to "Local Import", "壁纸" to "Wallpaper",
        "播放设置" to "Playback", "插件" to "Plugins",
        "个性设置" to "Personal", "备份恢复" to "Backup",
        "直连优先" to "Direct First", "下载" to "Download",
        "缓存" to "Cache", "版本" to "Version", "关于" to "About",
        "导出" to "Export", "导入" to "Import", "接口历史" to "Source History",
        "未设置接口" to "No source set", "用接口 lives" to "From source lives",
        "计算中…" to "Calculating…", "开" to "On", "关" to "Off",
        "代理" to "Proxy", "关闭" to "Off",
        "下拉刷新(主页顶部下拉刷新当前分类)" to "Pull to refresh",
        "🚫 去广告(和播放设置同一个开关)" to "🚫 Ad Block (same as Playback)",
        "🚫 去广告" to "🚫 Ad Block", "语言" to "Language",
        "界面语言(源站剧名/分类不翻)" to "UI language (source titles stay as-is)",
        "主页样式(网格是普通海报墙,影院是全屏大海报+三排小海报)" to "Home style (Grid / Cinema)",
        "点选立即生效,首页/详情/设置背景和主色随主题变" to "Tap to apply theme",
        "🖼 图片" to "🖼 Images", "🌆 壁纸" to "🌆 Wallpaper",
        "🖼 壁纸图片" to "🖼 Wallpaper Image",
        "图片大小(首页网格列数)" to "Poster size (grid columns)",
        "图片显示清晰度(省流省流量,高清最清晰)" to "Poster quality",
        "小 · 4列" to "S · 4 cols", "中 · 3列" to "M · 3 cols",
        "大 · 2列" to "L · 2 cols", "省流" to "Saver",
        "标准" to "Standard", "高清" to "HD",
        "默认播放内核" to "Default Player", "JS 源引擎" to "JS Engine",
        "默认倍速" to "Default Speed", "长按倍速" to "Long-press Speed",
        "默认画幅" to "Default Aspect", "🕐 历史记录" to "🕐 History",
        "全屏按视频比例自动横竖屏" to "Auto rotate by video",
        "播完自动播放下一集" to "Auto next episode",
        "记忆播放进度(下次续播)" to "Remember progress",
        "⏱ 切换时间间隔" to "⏱ Switch Interval",
        "自动切线路/切源等待秒数" to "Wait before auto switch line/source",
        "🎙 语音翻译" to "🎙 Voice Translate",
        "全屏菜单也可切换" to "Also in player menu",
        "WebView 兼容最好;QuickJS 更轻,失败自动回退" to "WebView most compatible",
        "进播放时" to "On playback start", "长按屏幕快进,松手恢复" to "Hold to fast-forward",
        "原屏" to "Original", "裁剪" to "Crop", "铺满" to "Fill",
        "硬解" to "HW", "软解" to "SW",
        "青绿默认" to "Teal", "深夜黑" to "Night", "樱花粉" to "Sakura",
        "海洋蓝" to "Ocean", "落日橙" to "Sunset", "葡萄紫" to "Grape",
        "播放菜单" to "Player Menu", "功能菜单" to "Menu", "倍速" to "Speed",
        "清晰度" to "Quality", "切换线路 / 画质" to "Switch line / quality",
        "播放时切换线路 / 画质" to "Switch while playing",
        "弹幕" to "Danmaku", "当前源无弹幕数据时不显示" to "Hidden if no danmaku data",
        "语音翻译" to "Voice Translate",
        "外语说话翻中文,底部出字幕(延迟约2~4秒)" to "Speech to Chinese subtitles",
        "选 1DM 下载 / 本地下载(壳子内置)" to "1DM / built-in download",
        "播放时下载当前集" to "Download while playing",
        "画幅" to "Aspect", "默认画幅,播放时生效" to "Default aspect",
        "投屏" to "Cast", "DLNA 设备 / 系统投屏" to "DLNA / system cast",
        "播放时投到电视" to "Cast while playing",
        "小窗播放" to "Mini Player", "画中画,边看边用别的 App" to "Picture in picture",
        "播放时进画中画" to "PiP while playing",
        "播放信息" to "Play Info", "编码/解码/网速/内存/设备" to "Codec / speed / memory / device",
        "播放时查看" to "View while playing",
        "选集" to "Episodes", "画质开" to "Quality On", "画质关" to "Quality Off",
        "竖屏" to "Portrait", "横屏" to "Landscape",
        "线路" to "Lines", "简介" to "Synopsis", "⛶ 全屏" to "⛶ Fullscreen",
        "全屏" to "Fullscreen", "正在播放" to "Playing",
        "▶  立即播放" to "▶  Play Now",
        "关键字..." to "Keyword...", "✨崽搜Ai搜" to "✨ AI Search",
        "全局" to "All", "本源" to "This Source", "全部" to "All",
        "输入片名开始搜索" to "Type a title to search",
        "历史" to "History", "热搜" to "Trending", "清空" to "Clear",
        "停止" to "Stop", "来源" to "From",
        "正在加载分类…" to "Loading categories…",
        "收藏" to "Favorites", "最近观看" to "Recent",
        "上一位" to "Previous", "下一位" to "Next",
        "频道" to "Channels", "分组" to "Groups",
        "取消" to "Cancel", "确定" to "OK", "关闭" to "Close",
        "复制全部" to "Copy All", "复制地址" to "Copy URL",
        "视频数据" to "Video Info", "菜单" to "Menu",
        "语言已切换" to "Language switched",
        "重置 App" to "Reset App",
        "主页样式" to "Home Style",
        "下拉刷新" to "Pull Refresh",
        "长按一条可以删除" to "Long-press to delete",
        "翻译开" to "Trans On", "翻译关" to "Trans Off",
        "语音翻译" to "Voice Translate", "字幕翻译" to "Subtitle Translate",
        "关闭全部" to "Turn All Off",
        "下拉刷新(主页顶部下拉刷新当前分类)" to "Pull to refresh home",
        "网格是普通海报墙,影院是全屏大海报+三排小海报" to "Grid wall / Cinema full-screen poster",
        // ---- 设置页主要行/板块/按钮(长说明文字仍中文,语言设置里已直说) ----
        "模式切换" to "Home Mode", "影视模式" to "Movies Mode",
        "影院模式" to "Cinema Mode",
        "影视模式是普通海报墙,影院模式是全屏大海报+三排小海报,和底栏同步" to
            "Movies = poster wall, Cinema = full-screen poster + 3 rows",
        "壁纸透明度" to "Wallpaper Opacity",
        "数字越小壁纸越淡,100%是不透明(没设壁纸图时看不出变化)" to
            "Lower = fainter wallpaper, 100% = opaque",
        "中文" to "Chinese", "日语" to "Japanese", "英语" to "English (voice)",
        "韩语" to "Korean",
        "界面语言(源站剧名/分类不翻;长说明文字仍是中文)" to
            "UI language (source titles stay as-is; long descriptions remain in Chinese)",
        "只保留壳,接口/历史/收藏/设置/缓存全清,点之前先确认" to
            "Keep only the shell; sources/history/favorites/settings/cache cleared",
        "清空观看历史" to "Clear Watch History",
        "导出备份" to "Export Backup", "导入恢复" to "Import / Restore",
        "导出崩溃日志" to "Export Crash Log", "崩溃日志" to "Crash Log",
        "还没有崩溃日志" to "No crash log yet",
        "崩溃日志已导出" to "Crash log exported",
        "备份已导出" to "Backup exported",
        "备份已导出(已加密)" to "Backup exported (encrypted)",
        "恢复成功,返回首页重新加载" to "Restored, reloading home",
        "密码不对,备份没恢复" to "Wrong password, backup not restored",
        "设置备份密码" to "Set Backup Password",
        "留空=不加密(明文JSON);设了密码,导入时必须输对,忘了找不回" to
            "Empty = plain JSON. With a password, import needs it; no recovery if forgotten",
        "再输一次确认" to "Enter again to confirm",
        "两次密码不一样" to "Passwords do not match",
        "输入备份密码" to "Enter Backup Password",
        "这个备份设了密码,输对才能恢复" to "This backup is password-protected",
        "清除缓存" to "Clear Cache", "检查更新" to "Check Updates",
        "启动时自动检查" to "Auto-check on launch",
        "缓存占用计算中…" to "Calculating cache…", "合计" to "Total",
        "播放缓存(封顶64MB)" to "Playback cache (64MB cap)",
        "海报图片缓存(磁盘封顶96MB)" to "Poster cache (96MB disk cap)",
        "其他缓存" to "Other cache", "py/js 源缓存" to "py/js source cache",
        "jar 缓存" to "jar cache", "更新包缓存" to "Update package cache",
        "总缓存封顶248MB(海报磁盘96MB),超了自动清最旧的;清除不影响收藏、历史、接口和主题" to
            "Total cache cap 248MB (posters 96MB on disk); oldest cleared first",
        "保存并加载" to "Save & Load", "保存并生效" to "Save & Apply",
        "测试" to "Test", "播放" to "Play", "删除" to "Delete",
        "开始批量检测" to "Start Batch Check",
        "导入.py文件" to "Import .py file", "导入.py文件夹" to "Import .py folder",
        "导入JS包" to "Import JS package", "批量导入JS包" to "Batch import JS",
        "本地源导入(自己加源)" to "Local Import (add your own)",
        "还没有导入本地源" to "No local sources imported yet",
        "OCR 选图识字" to "OCR pick image", "清理 Jar 缓存" to "Clear Jar Cache",
        "壳子代理" to "App Proxy",
        "直连优先:开(点关)" to "Direct First: On (tap to turn off)",
        "直连优先:关(点开)" to "Direct First: Off (tap to turn on)",
        "开:不走系统代理、DoH 解析、连接重置自动重试换镜像;关:跟随系统代理。下方可填壳子自己的代理。" to
            "On: bypass system proxy, DoH DNS, auto-retry via mirrors. Off: follow system proxy",
        "语音/字幕翻译" to "Voice/Subtitle Translate",
        "语音/字幕翻译(先放着)" to "Voice/Subtitle Translate (parked)",
        "语音/字幕翻译插件" to "Voice/Subtitle Translate Plugin",
        "语音/字幕翻译插件(先放着)" to "Voice/Subtitle Translate Plugin (parked)",
        "Python 插件" to "Python Plugin", "JS 插件" to "JS Plugin",
        "Jar 插件" to "Jar Plugin", "NodeJS 插件" to "NodeJS Plugin",
        "MPV 插件" to "MPV Plugin", "QuickJS 插件" to "QuickJS Plugin",
        "OCR 插件" to "OCR Plugin", "二维码插件" to "QR Code Plugin",
        "统计中…" to "Counting…",
        "壁纸已刷新" to "Wallpaper refreshed", "刷新壁纸" to "Refresh wallpaper",
        "刷新" to "Refresh", "导入文件" to "Import file",
        "留空则用接口 lives 字段" to "Empty = use source lives",
        "点输入框里的📂导入本地接口文件" to "Tap 📂 in the box to import a local source file",
        "点输入框里的📂导入本地直播文件,留空用接口 lives" to
            "Tap 📂 to import a local live file; empty = source lives",
        "来源:" to "From: ", "搜索失败" to "Search failed",
        "没搜到" to "No results"
    )

    /** 翻界面文字:中文模式原样;英文模式查词典+常见前缀,查不到原样。 */
    fun t(ctx: Context, s: String): String {
        if (lang(ctx) != "en" || s.isEmpty()) return s
        EN[s]?.let { return it }
        if (s.contains(" · ")) return s.split(" · ").joinToString(" · ") { t(ctx, it) }
        val emoji = Regex("^([^\\p{L}\\p{N}]+)(.+)$").find(s)
        if (emoji != null && EN.containsKey(emoji.groupValues[2]))
            return emoji.groupValues[1] + EN[emoji.groupValues[2]]
        Regex("^线路\\(共(\\d+)条\\)$").find(s)?.let {
            return "Lines (${it.groupValues[1]})" }
        Regex("^线路(\\d+)$").find(s)?.let { return "Line ${it.groupValues[1]}" }
        Regex("^(\\d+)秒$").find(s)?.let { return "${it.groupValues[1]}s" }
        Regex("^共(\\d+)集$").find(s)?.let { return "${it.groupValues[1]} eps" }
        Regex("^(\\d+)条$").find(s)?.let { return "${it.groupValues[1]} items" }
        Regex("^(\\d+) 个下载中$").find(s)?.let {
            return "${it.groupValues[1]} downloading" }
        Regex("^全部 \\((\\d+)\\)$").find(s)?.let {
            return "All (${it.groupValues[1]})" }
        Regex("^直连优先开关\\(现在(开|关)\\)$").find(s)?.let {
            return "Direct First (now ${if (it.groupValues[1] == "开") "On" else "Off"})" }
        Regex("^崩溃日志保留最近(\\d+)次,共 (\\d+) 条;导出成文本文件存到你选的位置$").find(s)?.let {
            return "Crash logs: last ${it.groupValues[1]} kept, ${it.groupValues[2]} now; export as text" }
        for ((zh, en) in listOf("倍速" to "Speed ", "内核" to "Kernel ",
                "解码" to "Decode ", "画幅" to "Aspect ",
                "正在播放 " to "Playing ", "站源：" to "Source: ",
                "简介\n" to "Synopsis\n")) {
            if (s.startsWith(zh)) return en + t(ctx, s.removePrefix(zh))
        }
        return s
    }

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun round(color: Int, radiusDp: Int, ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(ctx, radiusDp).toFloat()
        }

    /**
     * 剧名一行显示:放得下居中,太长横滚跑马灯看全名(不省略号截断)。
     * availPx 是这一行可用宽度;animate=false 时长名先静止(滑动飞掠中
     * 别让一排跑马灯抢帧,停稳重绑时再滚)。同文重绑不重启滚动。
     */
    fun setNameMarquee(tv: TextView, text: String, availPx: Int,
                       animate: Boolean = true) {
        if (!tv.isSingleLine) tv.isSingleLine = true
        if (tv.maxLines != 1) tv.maxLines = 1
        val inner = availPx - tv.paddingLeft - tv.paddingRight
        val tooLong = inner > 0 && tv.paint.measureText(text) > inner
        if (!tooLong) {
            // 值没变就不重设:setText/setGravity 都会触发重排重绘,滑动重绑时就是闪
            if (tv.text.toString() != text) tv.text = text
            if (tv.gravity != Gravity.CENTER) tv.gravity = Gravity.CENTER
            if (tv.ellipsize != android.text.TextUtils.TruncateAt.END)
                tv.ellipsize = android.text.TextUtils.TruncateAt.END
            if (tv.isSelected) tv.isSelected = false
            return
        }
        val same = tv.text.toString() == text &&
            tv.ellipsize == android.text.TextUtils.TruncateAt.MARQUEE
        if (!same) {
            tv.text = text
            tv.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            tv.ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            tv.marqueeRepeatLimit = -1
        }
        if (tv.isSelected != animate) tv.isSelected = animate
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
            this.text = t(ctx, text)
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

    /**
     * 详情字段清洗:源把导演/演员给成 ["游源"] 这种原始数组时拆成顿号分隔,
     * 状态英文翻中文(completed->已完结),别把原始数据糊脸上。
     */
    fun cleanField(raw: String?): String {
        var t = raw?.trim().orEmpty()
        if (t.isEmpty() || t == "null" || t == "[]") return ""
        if (t.startsWith("[") && t.endsWith("]")) {
            t = try {
                val arr = org.json.JSONArray(t)
                (0 until arr.length()).map { arr.optString(it).trim() }
                    .filter { it.isNotEmpty() }.joinToString("、")
            } catch (e: Exception) {
                t.trim('[', ']').split(",").map { it.trim().trim('"', '\'') }
                    .filter { it.isNotEmpty() }.joinToString("、")
            }
        }
        return when (t.lowercase()) {
            "completed", "complete", "finished", "ended" -> "已完结"
            "ongoing", "updating", "airing" -> "连载中"
            else -> t
        }
    }

    fun label(ctx: Context, text: String, size: Float, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            this.text = t(ctx, text)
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

    /** 直播专用缓冲:首帧优先,起播等0.3秒、卡后0.8秒续播,
     *  最大缓冲30秒(直播追实时,不囤90秒)。 */
    fun liveLoadControl(): LoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(5000, 30000, 300, 800)
        .setPrioritizeTimeOverSizeThresholds(true)
        .setBackBuffer(5000, true)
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

    /** 解码类错误(HEVC/杜比视界/4K 格式解不了):换内核试。 */
    fun isDecoderError(error: androidx.media3.common.PlaybackException): Boolean {
        val n = error.errorCodeName
        return n.contains("DECODER") || n.contains("DECODING")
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

/**
 * 备份可选密码加密(纯逻辑,不碰 Android,可单测):
 * PBKDF2-HMAC-SHA256(手写实现:系统 PBKDF2WithHmacSHA256 要安卓8+,
 * minSdk 24 的老机器没有;手写用 Mac HmacSHA256,全版本一致,
 * 密码按 UTF-8 字节)+ AES-256-GCM(随机盐16B+随机IV12B,标记头做 AAD)。
 * 文件格式(文本,三行):
 *   ZAIBO-BACKUP-ENC-V1   <- 标记头,导入靠它识别加密备份
 *   120000                <- PBKDF2 迭代次数
 *   <Base64(盐|IV|密文)>
 * 没设密码时导出照旧明文 JSON,旧明文备份导入不受影响。
 * Base64 自己写:java.util.Base64 要安卓8+,android.util.Base64 单测里是空壳。
 */
object BackupCrypto {
    const val MARKER = "ZAIBO-BACKUP-ENC-V1"
    const val ITERATIONS = 120_000
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val KEY_LEN = 32 // AES-256

    fun isEncrypted(text: String): Boolean =
        text.trimStart().startsWith(MARKER)

    fun encrypt(plain: String, password: String): String {
        require(password.isNotEmpty()) { "密码不能为空" }
        val rnd = java.security.SecureRandom()
        val salt = ByteArray(SALT_LEN).also { rnd.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { rnd.nextBytes(it) }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(
                pbkdf2(password, salt, ITERATIONS), "AES"),
            javax.crypto.spec.GCMParameterSpec(128, iv))
        cipher.updateAAD(MARKER.toByteArray(Charsets.UTF_8))
        val body = salt + iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return MARKER + "\n" + ITERATIONS + "\n" + b64Encode(body) + "\n"
    }

    /**
     * 解密。格式坏了抛 IllegalArgumentException;
     * 密码不对/内容被改抛 AEADBadTagException(GCM 校验不过),调用方分开提示。
     */
    fun decrypt(text: String, password: String): String {
        val lines = text.trim().lines().map { it.trim() }.filter { it.isNotEmpty() }
        require(lines.size >= 3 && lines[0] == MARKER) { "不是加密备份文件" }
        val iterations = lines[1].toIntOrNull()
        // 迭代次数设上下限:防有人拿改过的文件让导入卡死半天
        require(iterations != null && iterations in 10_000..2_000_000) {
            "加密备份文件损坏(迭代次数不对)" }
        val body = try {
            b64Decode(lines.drop(2).joinToString(""))
        } catch (e: Exception) {
            throw IllegalArgumentException("加密备份文件损坏(编码不对)")
        }
        require(body.size > SALT_LEN + IV_LEN + 16) { "加密备份文件损坏(太短)" }
        val salt = body.copyOfRange(0, SALT_LEN)
        val iv = body.copyOfRange(SALT_LEN, SALT_LEN + IV_LEN)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(
                pbkdf2(password, salt, iterations!!), "AES"),
            javax.crypto.spec.GCMParameterSpec(128, iv))
        cipher.updateAAD(MARKER.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(
            body.copyOfRange(SALT_LEN + IV_LEN, body.size)), Charsets.UTF_8)
    }

    /** PBKDF2-HMAC-SHA256,派生 KEY_LEN 字节(=SHA256 输出长,只需一块)。 */
    private fun pbkdf2(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(
            password.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        // U1 = HMAC(密码, 盐 || INT32_BE(1));之后 Ui = HMAC(密码, Ui-1),全部异或
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(iterations - 1) {
            u = mac.doFinal(u)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return out.copyOf(KEY_LEN)
    }

    private val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private fun b64Encode(data: ByteArray): String {
        val sb = StringBuilder((data.size + 2) / 3 * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            sb.append(B64[b0 shr 2])
            sb.append(B64[((b0 and 3) shl 4) or (b1 shr 4)])
            sb.append(if (i + 1 < data.size) B64[((b1 and 15) shl 2) or (b2 shr 6)] else '=')
            sb.append(if (i + 2 < data.size) B64[b2 and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    private fun b64Decode(s: String): ByteArray {
        val clean = s.filter { !it.isWhitespace() }
        require(clean.length % 4 == 0) { "base64 长度不对" }
        val rev = IntArray(128) { -1 }
        for (i in B64.indices) rev[B64[i].code] = i
        val out = java.io.ByteArrayOutputStream(clean.length / 4 * 3)
        var i = 0
        while (i < clean.length) {
            val pad = when {
                clean[i + 3] == '=' && clean[i + 2] == '=' -> 2
                clean[i + 3] == '=' -> 1
                else -> 0
            }
            fun v(c: Char): Int {
                if (c == '=') return 0
                require(c.code < 128 && rev[c.code] >= 0) { "base64 字符不对" }
                return rev[c.code]
            }
            val n = (v(clean[i]) shl 18) or (v(clean[i + 1]) shl 12) or
                (v(clean[i + 2]) shl 6) or v(clean[i + 3])
            out.write(n shr 16 and 0xFF)
            if (pad < 2) out.write(n shr 8 and 0xFF)
            if (pad < 1) out.write(n and 0xFF)
            i += 4
        }
        return out.toByteArray()
    }
}
