package com.zaier.shell

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 大图主页(与网格主页并存,顶栏「大图」/个性设置「主页样式」切换,默认网格):
 * 全屏大海报背景 + 标题/评分,下方三排小海报横滑联动(中间排大、上下排小)——
 * 滑到哪,大背景交叉淡入、标题/评分/年份/导演主演跟着换(有啥显示啥不造假),
 * 选中海报放大描边;松手只吸附到离当前位置最近的一列,定格在滑到的那张,
 * 绝不回顶部/回原位置。点选中海报或「立即播放」进详情,点旁边海报先滑到它。
 * 底部导航照咱们自己的:影视/直播/设置。左上「网格」切回网格主页,
 * 分类/搜索/源列表/收藏等原有功能都不受影响,切页不丢源/分类/位置。
 */
class BigHomeView(ctx: Context, private val cb: Callbacks) : FrameLayout(ctx) {

    interface Callbacks {
        fun onOpen(pos: Int)
        fun onLive()
        fun onSettings()
        fun onCategory()
        fun onSite()
        fun onSearch()
        fun onFav()
        fun onMenu()
        fun onNearEnd()
        fun onHome() // 切回网格主页
        fun onNav(label: String) // 底部导航(影视/直播/设置)
    }

    private fun dp(v: Int) = Ui.dp(context, v)

    private var items: List<JSONObject> = emptyList()
    private var selected = 0
    private var renderedFirstId: String? = null
    private var renderedCount = 0
    private var bgToken = 0
    private var frontIsA = true

    private val bgA: ImageView
    private val bgB: ImageView
    private val siteTv: TextView
    private val titleTv: TextView
    private val scoreTv: TextView
    private val metaTv: TextView
    private val castTv: TextView
    private val infoBox: LinearLayout
    private val strip: StripScroll
    private val rowsBox: LinearLayout
    private val rows = mutableListOf<LinearLayout>()
    private val navViews = mutableMapOf<String, TextView>()
    private var navSelected = "影院"
    private var programmaticSelect = false // 点上下排/网格定位时,滚动联动不抢选中
    private val cells = mutableListOf<View>()
    private val cellNames = mutableListOf<TextView>()
    private val borders = mutableListOf<View>()
    private val cellImages = mutableListOf<ImageView>()
    private val cellPics = mutableListOf<String>()
    private val cellLoaded = mutableListOf<Boolean>()

    private val cellW get() = dp(72)
    private val cellH get() = dp(100)
    private val pitch get() = dp(84) // 海报宽72 + 左右间距各6

    private val palette = intArrayOf(
        Color.parseColor("#37474F"), Color.parseColor("#4E342E"),
        Color.parseColor("#283593"), Color.parseColor("#00695C"),
        Color.parseColor("#6A1B9A"), Color.parseColor("#AD1457"))

    /** 横滑条:滚动回调做联动,松手后等滑动停稳再吸附到最近一张。 */
    private inner class StripScroll(ctx: Context) : HorizontalScrollView(ctx) {
        var onScrollCb: ((Int) -> Unit)? = null
        var onSettle: (() -> Unit)? = null
        private var lastX = -1
        private val settleCheck = object : Runnable {
            override fun run() {
                if (scrollX != lastX) {
                    lastX = scrollX
                    postDelayed(this, 90)
                } else onSettle?.invoke()
            }
        }
        override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
            super.onScrollChanged(l, t, oldl, oldt)
            onScrollCb?.invoke(l)
        }
        // 手感:不要摩擦,横滑惯性拉满,划得动、松手自然减速,
        // 停稳后照旧只吸附最近一张定格,不回弹不回顶部。
        override fun fling(velocityX: Int) {
            super.fling((velocityX * 1.8f).roundToInt())
        }
        override fun onDetachedFromWindow() {
            removeCallbacks(settleCheck) // 页面退出清延时回调,不漏
            super.onDetachedFromWindow()
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> removeCallbacks(settleCheck)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    lastX = -1
                    removeCallbacks(settleCheck)
                    postDelayed(settleCheck, 90)
                }
            }
            return super.onTouchEvent(e)
        }
    }

    init {
        setBackgroundColor(Color.parseColor("#101014"))
        fun bgView() = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LayoutParams(-1, -1)
            scaleX = 1.06f; scaleY = 1.06f // 略放大,联动视差平移不露边
        }
        bgA = bgView(); bgB = bgView().apply { alpha = 0f }
        addView(bgA); addView(bgB)
        // 上下压暗渐变:顶栏和标题/海报条在亮海报上也看得清
        addView(View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x73000000, 0x00000000, 0x1A000000, 0xE6000000.toInt()))
                .apply { setGradientCenter(0.5f, 0.45f) }
            layoutParams = LayoutParams(-1, -1)
        })

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(-1, -1)
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        // 内容层让系统栏,大背景仍全屏铺满
        val baseTop = content.paddingTop; val baseBottom = content.paddingBottom
        content.setOnApplyWindowInsetsListener { v, insets ->
            val top: Int; val bottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                top = bars.top; bottom = bars.bottom
            } else {
                @Suppress("DEPRECATION") top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION") bottom = insets.systemWindowInsetBottom
            }
            v.setPadding(dp(16), baseTop + top, dp(16), baseBottom + bottom)
            insets
        }
        content.requestApplyInsets()

        // 顶栏:源名(点开源列表) + 搜索/收藏/分类/菜单
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        siteTv = TextView(context).apply {
            textSize = 16f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD); maxLines = 1
            // 源名跑马灯横滚显示全名
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1; isSelected = true; isSingleLine = true
            setShadowLayer(6f, 0f, 2f, 0xAA000000.toInt())
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener { cb.onSite() }
        }
        topBar.addView(siteTv)
        fun icon(sym: String, act: () -> Unit) = TextView(context).apply {
            text = sym; textSize = 18f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER; includeFontPadding = false
            setShadowLayer(6f, 0f, 2f, 0xAA000000.toInt())
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(40))
            setOnClickListener { act() }
        }
        topBar.addView(icon("🔍") { cb.onSearch() })
        topBar.addView(icon("☆") { cb.onFav() })
        topBar.addView(icon("☰") { cb.onCategory() })
        topBar.addView(icon("⋮") { cb.onMenu() })
        content.addView(topBar)

        // 中间大面积点开详情
        content.addView(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            setOnClickListener { if (items.isNotEmpty()) cb.onOpen(selected) }
        })

        // 标题 + 评分 + 年份/地区/类型/备注 + 导演主演(源里有才显示,不编)
        infoBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        titleTv = TextView(context).apply {
            textSize = 26f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setShadowLayer(8f, 0f, 3f, 0xCC000000.toInt())
        }
        scoreTv = TextView(context).apply {
            textSize = 17f; setTextColor(Color.parseColor("#FFB300"))
            setTypeface(typeface, Typeface.BOLD)
            setShadowLayer(6f, 0f, 2f, 0xCC000000.toInt())
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(8), 0, 0, 0) }
        }
        titleRow.addView(titleTv); titleRow.addView(scoreTv)
        infoBox.addView(titleRow)
        metaTv = TextView(context).apply {
            textSize = 13f; setTextColor(0xE6FFFFFF.toInt())
            gravity = Gravity.CENTER; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setShadowLayer(5f, 0f, 2f, 0xAA000000.toInt())
            setPadding(0, dp(5), 0, 0)
        }
        infoBox.addView(metaTv)
        castTv = TextView(context).apply {
            textSize = 12f; setTextColor(0xBFFFFFFF.toInt())
            gravity = Gravity.CENTER; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setShadowLayer(5f, 0f, 2f, 0xAA000000.toInt())
            setPadding(0, dp(3), 0, 0)
        }
        infoBox.addView(castTv)
        infoBox.addView(TextView(context).apply {
            text = Ui.t(context, "▶  立即播放"); textSize = 14f
            setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(0x59FFFFFF); cornerRadius = dp(20).toFloat()
                setStroke(dp(1), 0x80FFFFFF.toInt())
            }
            setPadding(dp(22), dp(7), dp(22), dp(7))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, dp(12), 0, dp(4)) }
            setOnClickListener { if (items.isNotEmpty()) cb.onOpen(selected) }
        })
        content.addView(infoBox)

        // 三排小海报横滑条:中间排大海报(选中联动),上下排小海报半透明陪衬
        rowsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (r in 0..2) {
            val rowR = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(-2, if (r == 1) dp(120) else dp(88))
            }
            rows.add(rowR); rowsBox.addView(rowR)
        }
        strip = StripScroll(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, dp(296))
            addView(rowsBox)
            onScrollCb = { x -> onStripScroll(x) }
            onSettle = { snapToNearest() }
        }
        content.addView(strip)

        // 底部胶囊导航(毛玻璃感半透明白):照咱们自己的影视/直播/设置,不照搬别家的
        val capsule = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(0x4DFFFFFF); cornerRadius = dp(30).toFloat()
                setStroke(dp(1), 0x66FFFFFF)
            }
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LinearLayout.LayoutParams(-1, dp(60)).apply {
                setMargins(0, dp(6), 0, 0) }
        }
        fun nav(sym: String, label: String) = TextView(context).apply {
            text = android.text.SpannableString("$sym\n${Ui.t(context, label)}").apply {
                setSpan(android.text.style.AbsoluteSizeSpan(16, true), 0, sym.length, 0)
                setSpan(android.text.style.AbsoluteSizeSpan(10, true), sym.length + 1, length, 0)
            }
            gravity = Gravity.CENTER; includeFontPadding = false
            setLineSpacing(0f, 1.1f)
            setShadowLayer(4f, 0f, 1f, 0x88000000.toInt())
            layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
            setOnClickListener {
                // 点影视回网格,点大图停在当前选中海报;直播/设置跳走不改选中态
                if (label == "影院") { navSelected = label; refreshNav() }
                cb.onNav(label)
            }
            navViews[label] = this
        }
        // 影视/影院折叠成一个模式键:🎞️影院(当前),双击切影视;底栏三键
        listOf(
            "🎞️" to "影院", "📺" to "直播", "⚙" to "设置"
        ).forEach { (sym, label) -> capsule.addView(nav(sym, label)) }
        refreshNav()
        content.addView(capsule)
        addView(content)
    }

    private fun refreshNav() {
        for ((label, v) in navViews) {
            val sel = label == navSelected
            v.setTextColor(if (sel) Color.parseColor("#FFB300") else Color.WHITE)
            v.setTypeface(v.typeface, if (sel) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        // 首尾留半屏空,第一张/最后一张也能滑到正中间
        val side = ((w - dp(32) - cellW) / 2).coerceAtLeast(dp(16)) // 内容层左右各16边距
        rows.forEach { it.setPadding(side, 0, side, 0) }
        if (ow == 0) {
            // 首次显示定位到当前选中那张(切页回来还是滑到的那张,不回顶部)
            post { scrollToIndex(selected, false) }
        } else {
            // 尺寸变化(旋转/系统栏)保留当前滚动位置,停在滑到的地方不回弹
            val keepX = strip.scrollX
            post { strip.scrollTo(keepX, 0) }
        }
    }

    /** 主页列表变化时同步:换列表回第一张,追加下一页保留当前位置。 */
    fun setItems(newItems: List<JSONObject>, siteName: String) {
        siteTv.text = siteName
        items = ArrayList(newItems)
        if (items.isEmpty()) { renderedFirstId = null; renderedCount = 0; return }
        val firstId = items[0].optString("vod_id") + "|" + items[0].optString("vod_name")
        val append = firstId == renderedFirstId && items.size >= renderedCount
        if (!append) {
            rows.forEach { it.removeAllViews() }; cells.clear(); cellNames.clear(); borders.clear()
            cellImages.clear(); cellPics.clear(); cellLoaded.clear()
            renderedCount = 0; selected = minOf(1, items.size - 1) // 中间排第一张
        }
        for (i in renderedCount until items.size) addCell(i)
        renderedCount = items.size
        renderedFirstId = firstId
        if (selected >= items.size) selected = minOf(1, items.size - 1)
        post {
            // 追加下一页时不抢滚动位置,定格在用户滑到的地方;换新列表才回第一张
            if (!append) scrollToIndex(selected, false)
            applyTransforms(strip.scrollX.toFloat() / pitch)
            updateInfo(selected, animate = false)
            updateBorders()
        }
    }

    /** 主页点哪张海报,大屏就定位到哪张(无缝衔接)。 */
    fun selectIndex(i: Int) {
        if (items.isEmpty()) return
        selected = i.coerceIn(0, items.size - 1)
        programmaticSelect = true
        post {
            scrollToIndex(selected, false)
            postDelayed({ programmaticSelect = false }, 500)
            applyTransforms((selected / 3).toFloat())
            updateInfo(selected, animate = true)
            updateBorders()
        }
    }

    private fun addCell(i: Int) {
        val vod = items[i]
        val name = vod.optString("vod_name")
        val mid = i % 3 == 1 // 中间排大海报,上下排小海报
        val posterW = if (mid) cellW else dp(54)
        val posterH = if (mid) cellH else dp(70)
        // 海报在上、剧名在下面单独一行(同网格卡片),长名横滚
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(cellW, posterH + dp(16)).apply {
                setMargins(dp(6), 0, dp(6), 0) }
            setOnClickListener {
                if (i == selected) cb.onOpen(i)
                else {
                    selected = i
                    programmaticSelect = true
                    scrollToIndex(i, true)
                    postDelayed({ programmaticSelect = false }, 600)
                    updateInfo(i, animate = true)
                    updateBorders()
                }
            }
        }
        val poster = FrameLayout(context).apply {
            layoutParams = LayoutParams(posterW, posterH, Gravity.CENTER)
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat())
                }
            }
        }
        poster.addView(TextView(context).apply {
            text = name.trim().take(1).ifEmpty { "影" }
            gravity = Gravity.CENTER; textSize = if (mid) 30f else 20f
            setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            setBackgroundColor(palette[abs(name.hashCode()) % palette.size])
            layoutParams = LayoutParams(-1, -1)
        })
        val posterIv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LayoutParams(-1, -1)
            // 懒加载:滑到附近才下图,不一次拉全列表海报(卡顿大头)
        }
        poster.addView(posterIv)
        val border = View(context).apply {
            layoutParams = LayoutParams(-1, -1)
        }
        poster.addView(border)
        cell.addView(poster)
        val nameTv = TextView(context).apply {
            textSize = if (mid) 11f else 10.5f
            setTextColor(Color.WHITE)
            setShadowLayer(5f, 0f, 2f, 0xAA000000.toInt())
            setPadding(dp(2), 0, dp(2), 0)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(cellW, dp(16))
        }
        // 先静止,updateBorders 只让选中附近几张滚,免得满屏跑马灯拖卡横滑
        Ui.setNameMarquee(nameTv, name, cellW, animate = false)
        cell.addView(nameTv)
        rows[i % 3].addView(cell)
        // cells/borders 按下标对齐:追加顺序即下标顺序
        while (cells.size < i) {
            cells.add(cell); cellNames.add(nameTv); borders.add(border)
            cellImages.add(posterIv); cellPics.add(""); cellLoaded.add(true)
        }
        cells.add(cell); cellNames.add(nameTv); borders.add(border)
        cellImages.add(posterIv); cellPics.add(vod.optString("vod_pic"))
        cellLoaded.add(false)
    }

    private fun scrollToIndex(i: Int, smooth: Boolean) {
        val x = (i / 3) * pitch // 三排一列,按列滚动
        if (smooth) strip.smoothScrollTo(x, 0) else strip.scrollTo(x, 0)
    }

    private fun snapToNearest() {
        if (items.isEmpty()) return
        // 松手定格在滑动到的位置:只吸附到离当前位置最近的一列,停在当前选中那张,
        // 大图跟着定格,绝不回顶部/回原位置。
        // 注意 nearest 是列号,不能传给 scrollToIndex(它按条目号再除以3,会跳回靠前处)。
        val nearestCol = (strip.scrollX.toFloat() / pitch).roundToInt()
            .coerceIn(0, (items.size - 1) / 3)
        val targetX = nearestCol * pitch
        if (abs(strip.scrollX - targetX) > dp(2)) strip.smoothScrollTo(targetX, 0)
        if (!programmaticSelect) {
            val nearest = minOf(nearestCol * 3 + 1, items.size - 1)
            if (nearest != selected) {
                selected = nearest
                updateInfo(selected, animate = true)
                updateBorders()
            }
        }
    }

    /** 滑动中实时联动:海报缩放/透明随离中心距离连续变化,跨过半张即换大图标题。 */
    private fun onStripScroll(x: Int) {
        if (items.isEmpty()) return
        val maxCol = (items.size - 1) / 3
        val frac = (x.toFloat() / pitch).coerceIn(0f, maxCol.toFloat()) // 列位置
        applyTransforms(frac)
        // 大背景轻微视差,和手指同向但慢半拍
        val front = if (frontIsA) bgA else bgB
        front.translationX = -(frac - frac.roundToInt()) * dp(14)
        val col = frac.roundToInt().coerceIn(0, maxCol)
        val nearest = minOf(col * 3 + 1, items.size - 1) // 中间排联动大图标题
        if (!programmaticSelect && nearest != selected) {
            selected = nearest
            updateInfo(selected, animate = true)
            updateBorders()
            if (selected >= items.size - 6) cb.onNearEnd() // 滑到尾提前加载下一页
        }
    }

    /** 只加载中心列附近 ±4 列的海报,滑到哪加载到哪。 */
    private fun ensureImages(centerCol: Int) {
        val from = maxOf(0, (centerCol - 4) * 3)
        val to = minOf(cellImages.size - 1, (centerCol + 5) * 3 - 1)
        for (i in from..to) {
            if (!cellLoaded[i]) {
                cellLoaded[i] = true
                ImageLoader.load(cellImages[i], cellPics[i])
            }
        }
    }

    private fun applyTransforms(frac: Float) {
        ensureImages(frac.roundToInt())
        val centerCol = frac.roundToInt()
        for (i in cells.indices) {
            val col = i / 3
            if (abs(col - centerCol) > 7) continue
            val d = abs(col - frac).coerceAtMost(1f)
            val mid = i % 3 == 1
            val s = (1.14f - d * 0.22f) * if (mid) 1f else 0.94f
            cells[i].scaleX = s; cells[i].scaleY = s
            cells[i].alpha = (1f - d * 0.18f) * if (mid) 1f else 0.92f
            cells[i].translationY = if (mid) d * dp(7) else 0f
        }
    }

    private fun updateBorders() {
        for (i in borders.indices) {
            borders[i].background = if (i == selected) GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = dp(12).toFloat()
                setStroke(dp(2), Color.WHITE)
            } else null
        }
        // 长剧名只滚选中附近几张,远处静止,横滑不被跑马灯拖卡
        for (i in cellNames.indices) {
            val tv = cellNames[i]
            val want = abs(i - selected) <= 6 &&
                tv.ellipsize == android.text.TextUtils.TruncateAt.MARQUEE
            if (tv.isSelected != want) tv.isSelected = want
        }
    }

    private fun updateInfo(i: Int, animate: Boolean) {
        val vod = items.getOrNull(i) ?: return
        // 大标题:短名居中,太长横滚看全名(给评分留位)
        val titleAvail = resources.displayMetrics.widthPixels - dp(110)
        titleTv.maxWidth = titleAvail
        Ui.setNameMarquee(titleTv, vod.optString("vod_name"), titleAvail)
        val score = vod.optString("vod_score").ifEmpty { vod.optString("vod_douban_score") }
        scoreTv.text = if (score.isNotEmpty() && score != "0" && score != "0.0") "★ $score" else ""
        scoreTv.visibility = if (scoreTv.text.isEmpty()) View.GONE else View.VISIBLE
        val meta = listOf(
            Ui.cleanField(vod.optString("vod_year")), Ui.cleanField(vod.optString("vod_area")),
            Ui.cleanField(vod.optString("vod_class").ifEmpty { vod.optString("type_name") }),
            Ui.cleanField(vod.optString("vod_remarks"))
        ).filter { it.isNotBlank() }.distinct().joinToString("  /  ")
        metaTv.text = meta
        metaTv.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
        val cast = listOf(
            Ui.cleanField(vod.optString("vod_director")).let { if (it.isBlank()) "" else "导演 $it" },
            Ui.cleanField(vod.optString("vod_actor")).let { if (it.isBlank()) "" else "主演 $it" }
        ).filter { it.isNotBlank() }.joinToString("  ·  ")
        castTv.text = cast
        castTv.visibility = if (cast.isEmpty()) View.GONE else View.VISIBLE
        if (animate) {
            infoBox.animate().cancel()
            infoBox.alpha = 0.25f; infoBox.translationY = dp(10).toFloat()
            infoBox.animate().alpha(1f).translationY(0f).setDuration(260)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
        // 大背景交叉淡入(旧图不先清,新图好了再淡进来,不闪黑)
        val pic = vod.optString("vod_pic")
        val token = ++bgToken
        if (pic.isNotBlank()) {
            ImageLoader.loadAsync(pic) { bmp ->
                if (bmp == null || token != bgToken) return@loadAsync
                val back = if (frontIsA) bgB else bgA
                val front = if (frontIsA) bgA else bgB
                back.setImageBitmap(bmp)
                back.translationX = 0f
                back.animate().cancel(); front.animate().cancel()
                back.alpha = 0f
                back.animate().alpha(1f).setDuration(380).start()
                front.animate().alpha(0f).setDuration(380).start()
                frontIsA = !frontIsA
            }
            // 左右邻居海报预取,滑过去大图秒出
            val pics = listOfNotNull(
                items.getOrNull(i - 1)?.optString("vod_pic"),
                items.getOrNull(i + 1)?.optString("vod_pic"),
                items.getOrNull(i + 2)?.optString("vod_pic"))
            ImageLoader.prefetch(pics)
        }
    }
}
