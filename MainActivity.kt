package com.zaier.shell

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

/** 首页:直接进当前源的分类+海报页,顶部栏/源弹窗/底部导航/设置。 */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var catRow: LinearLayout
    private lateinit var catScroll: HorizontalScrollView
    private lateinit var grid: GridView
    private lateinit var gridWrap: FrameLayout
    private lateinit var refreshHint: TextView
    private lateinit var moreBtn: Button
    private lateinit var siteNameTv: TextView
    private lateinit var searchRow: LinearLayout
    private lateinit var searchEdit: EditText
    private var setupEdit: EditText? = null
    private val items = mutableListOf<JSONObject>()
    private lateinit var adapter: VodAdapter
    private var sites = JSONArray()
    private var configUrl = ""
    private var spiderJar = "" // 配置 spider 字段:jar 地址;md5
    private var curSite: JSONObject? = null
    private var curKey = ""
    private var curTid: String? = null
    private var curPage = 1
    private var searching = false
    private var globalSearch = true // 默认全局搜索全部站点,可切回本源
    private var searchSeq = 0 // 丢弃过期搜索回调
    private var curCatIndex = -1 // 当前高亮的分类胶囊下标,-1=首页推荐/无
    // 搜索前页面快照:搜索后按返回键先恢复它,再按返回才退出
    private class SearchSnapshot(
        val siteKey: String,
        val items: List<JSONObject>,
        val tid: String?,
        val page: Int,
        val hasMore: Boolean,
        val statusText: String,
        val catIndex: Int,
        val scrollPos: Int,
        val scrollOffset: Int
    )
    private var searchSnapshot: SearchSnapshot? = null
    private var loadingPage = false // 防重复触发加载下一页
    private var hasMore = false // 当前分类是否还有下一页
    private var loadSeq = 0 // 丢弃过期分类请求回调
    private lateinit var rootLayout: LinearLayout
    private var setupBox: LinearLayout? = null
    private lateinit var bigHome: BigHomeView // 大图主页层(与网格主页并存,顶栏/个性设置切换)
    private lateinit var searchPage: SearchPageView // 独立搜索页面(边搜边显示)
    private var bigSuppressed = false // 临时让开大图(搜索恢复等),不改主页样式选择
    private var bigManualGrid = false // 兼容旧逻辑:手动回网格后不再被旧回调拉回大图
    private var bigExiting = false // 大图淡出动画中,sync别抢着隐藏
    private var bigAnimSeq = 0 // 快速来回切时旧动画的收尾别藏掉新页面
    private lateinit var filterBtn: FrameLayout // 右下悬浮钮:静止链接/滑动漏斗
    private lateinit var filterBadge: TextView
    private lateinit var linkIcon: TextView
    private lateinit var funnelIcon: View
    private var fabLinkMode = true // true=链接入口,false=筛选漏斗;按方向:上滑筛选/下滑链接
    private var homeFilters: JSONObject? = null // homeContent 返回的 filters(按 tid 分组)
    private val catFilters = mutableMapOf<String, JSONArray>() // categoryContent 返回的 filters
    private val selectedFilters = mutableMapOf<String, MutableMap<String, String>>() // tid -> key -> v

    private var gridScrolling = false // 网格滑动中:跑马灯先停,停稳再滚
    // 本次手指已明显移动(滑动而非点按):抬手/长按计时都不许误触发进详情或选源。
    // 横滑切分类/下拉刷新会吞掉 MOVE,网格收不到移动就取消不了长按计时,
    // 爸爸2027-01-02视频:滑一下切分类就弹手动选源进详情播放,根子在这。
    private var gridGestureMoved = false
    private var lastPrefetchAt = -1
    private var builtLang = "zh" // 建页时的语言,切换后回主页重建
    // 本页所有延时回调统一走这个 Handler:onDestroy 一把清掉,
    // 不留引用拖住已销毁的页面(全局搜索超时/节流刷新都挂这里)。
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val searchTimeoutToken = Any() // 全局搜索单站超时/节流的清理标记
    private var pullRebound: Runnable? = null // 下拉刷新收回动画的延时任务
    // 分页追加时若正在滑动:先记账不通知网格,停稳再一次性补上,
    // 免得飞滑中途整表重排打断惯性、已显示的格子跟着重绑。
    private var pendingAppendOld = -1
    private var pendingAppendAdded = 0
    private fun prefs() = getSharedPreferences("zaier", MODE_PRIVATE)
    /** 按 sp 算像素:AbsoluteSizeSpan 只有 dp/px 两种,dp 不跟系统字号缩放,
     *  换算成 px 时带上系统缩放,底栏字跟着系统大字走。 */
    private fun spPx(sp: Float): Int =
        android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, sp,
            resources.displayMetrics).toInt().coerceAtLeast(1)

    override fun onDestroy() {
        // 先作废未完成的搜索/加载回调,再清掉所有延时任务和动画,
        // 免得页面销毁后回调还摸已死的控件、引用拖住整页不回收。
        searchSeq++; loadSeq++
        uiHandler.removeCallbacksAndMessages(null)
        if (::grid.isInitialized) {
            grid.animate().cancel()
            pullRebound?.let { grid.removeCallbacks(it) }
            pullRebound = null
        }
        if (::refreshHint.isInitialized) refreshHint.animate().cancel()
        if (::bigHome.isInitialized) bigHome.animate().cancel()
        ImageLoader.deferLoads = false // 飞滑延后标记别带到下一页
        super.onDestroy()
    }
    private fun posterColumns() = when (prefs().getString("poster_size", "medium")) {
        "small" -> 4; "large" -> 2; else -> 3 }
    private fun dp(v: Int) = Ui.dp(this, v)

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int,
                                  data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 45 || requestCode == 46) {
            if (resultCode == RESULT_OK) {
                val txt = data?.getStringArrayListExtra(
                    RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
                if (txt.isNotBlank() && ::searchPage.isInitialized)
                    searchPage.voiceResult(txt, requestCode == 46)
            }
            return
        }
        if (requestCode != 44 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        Toast.makeText(this, "导入中…", Toast.LENGTH_SHORT).show()
        thread {
            try {
                val addr = SpiderManager.importLocalFile(this, uri, "vod")
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    setupEdit?.setText(addr)
                    configUrl = addr
                    prefs().edit().putString("config_url", addr).apply()
                    addHistory(addr)
                    Toast.makeText(this, "接口文件已导入,正在加载",
                        Toast.LENGTH_LONG).show()
                    hideSetup()
                    loadConfig()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed)
                        Toast.makeText(this, "导入失败:${e.message}",
                            Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** 顶栏 ⋮ 功能菜单(与全屏播放共用 PlayerMenu);首页没在播放,
     *  清晰度/下载/投屏/小窗置灰,弹幕/画幅改默认设置,设置入口保留。 */
    private fun showTopMenu() {
        PlayerMenu.show(this, object : PlayerMenu.Host {
            override val playing = false
            override fun qualityLabel(): String = ""
            override fun onQuality(): Boolean = false
            override fun danmakuOn(): Boolean = prefs().getBoolean("danmaku_on", false)
            override fun onDanmaku(on: Boolean) {
                prefs().edit().putBoolean("danmaku_on", on).apply()
                Toast.makeText(this@MainActivity,
                    if (on) "弹幕已开启(当前源无弹幕数据时不显示)" else "弹幕已关闭",
                    Toast.LENGTH_SHORT).show()
            }
            override fun onDownload(): Boolean = false
            override fun ratioLabel(): String =
                prefs().getString("player_ratio", "裁剪") ?: "裁剪"
            override fun onRatio() = PlayerMenu.showDefaultRatio(this@MainActivity)
            override fun onCast(): Boolean = false
            override fun onPip(): Boolean = false
            override fun onSettings() {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
            override fun speed(): Float = prefs().getFloat("default_speed", 1f)
            override fun onSpeed(s: Float) {
                prefs().edit().putFloat("default_speed", s).apply()
            }
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this); builtLang = Ui.lang(this)
        KillSwitch.check(this) // 远程停用开关:停用时弹窗退出,查不到放行
        SpiderManager.initCtx(this)
        ImageLoader.init(this)
        CacheTrim.trimAsync(this) // 缓存封顶200MB,超了后台清旧
        ProxyServer.start()
        if (prefs().getBoolean("auto_update", true)) Updater.check(this, true)
        // 两种主页并存:网格是默认,大图在顶栏/个性设置里切换并记住选择。
        // 老版本的大图开关不再决定主页样式,没选过样式的一律先网格。
        if (!prefs().getBoolean("big_home_removed_v1", false)) {
            prefs().edit().putBoolean("big_home", false)
                .putBoolean("big_home_removed_v1", true).apply()
        }
        configUrl = prefs().getString("config_url", "") ?: "" // 无内置接口,首次打开由用户填

        val root = LinearLayout(this).apply { rootLayout = this
            orientation = LinearLayout.VERTICAL
        }
        Ui.applyBackground(this, root)
        // 顶部栏:圆形图标 + 源名 | 搜索 收藏 源列表 最近
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(6), dp(2)) // 右侧收一点,源名区域拉大
        }
        topBar.addView(Ui.logo(this, 28).apply {
            contentDescription = "历史接口,点开切换"
            setOnClickListener { showHistoryPicker() } // 点图标弹历史接口切换
        })
        siteNameTv = TextView(this).apply {
            text = "加载中…"; textSize = 17f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD); maxLines = 1
            // 源名跑马灯横滚显示全名,不再只剩省略号
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1; isSelected = true; isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(10), 0, dp(4), 0) }
            contentDescription = "当前源,点开选源"
            setOnClickListener { showSitePicker() }
        }
        topBar.addView(siteNameTv)
        // 右侧图标统一盒子(等宽等高、等间距),字号按字形光学微调,看着大小一致
        fun iconBtn(sym: String, size: Float = 18f, desc: String,
                    act: () -> Unit) = TextView(this).apply {
            text = sym; textSize = size; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER; includeFontPadding = false
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            contentDescription = desc // 纯图标钮:读屏靠这个念,不然只念符号
            setOnClickListener { act() }
        }
        topBar.addView(iconBtn("🔍", 16f, "搜索") { openSearchPage() }) // 独立搜索页面
        topBar.addView(iconBtn("☆", 19f, "收藏") { Store.showList(this, "收藏", "favs") })
        // 爸爸定版:历史时钟和☰换位置,时钟在前、☰在后,盒子等宽均匀
        topBar.addView(iconBtn("🕐", 16f, "最近观看") { Store.showList(this, "最近观看", "recents") })
        // ☰ 点开小分类面板(底部升起);长按仍开源列表,点源名也可开
        topBar.addView(iconBtn("☰", 18f, "小分类,长按开源列表") { showCategoryPanel() }.apply {
            setOnLongClickListener { showSitePicker(); true }
        })
        // ⋮ 已移除(爸爸:没用),设置走底栏
        root.addView(topBar)

        // 搜索行(默认隐藏)
        searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(dp(12), dp(1), dp(12), dp(2))
        }
        searchEdit = EditText(this).apply {
            hint = "全局搜索全部站点"; setSingleLine(true); textSize = 14f
            setTextColor(Color.WHITE); setHintTextColor(0xCCFFFFFF.toInt())
            background = Ui.round(0x55000000, 18, this@MainActivity)
            minHeight = 0; minimumHeight = 0
            setPadding(dp(14), dp(7), dp(14), dp(7))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnEditorActionListener { _, _, _ -> doSearchFromBox(); true }
        }
        val scopeBtn = Ui.chip(this, "全局", true).apply {
            textSize = 14f; setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(8), 0, 0, 0) }
            setOnClickListener {
                globalSearch = !globalSearch
                text = if (globalSearch) "全局" else "本源"
                searchEdit.hint = if (globalSearch) "全局搜索全部站点" else "在当前源内搜索"
            }
        }
        searchRow.addView(scopeBtn)
        val searchBtn = Ui.chip(this, "搜", true).apply {
            textSize = 14f; setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(8), 0, 0, 0) }
            setOnClickListener { doSearchFromBox() }
        }
        searchRow.addView(searchEdit, 0); searchRow.addView(searchBtn)
        root.addView(searchRow)

        // 分类胶囊
        catScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(10), dp(2), dp(10), dp(2))
        }
        catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        catScroll.addView(catRow)
        root.addView(catScroll)

        status = TextView(this).apply {
            text = "正在加载配置…"; textSize = 12f; setTextColor(0xE6FFFFFF.toInt())
            setPadding(dp(14), dp(2), dp(14), dp(2))
        }
        root.addView(status)

        grid = GridView(this).apply {
            numColumns = posterColumns()
            horizontalSpacing = dp(12); verticalSpacing = dp(12)
            setPadding(dp(12), dp(2), dp(12), dp(4))
            clipToPadding = false
            // 爸爸2027-01-02反馈:上下太滑。摩擦小步0.008->0.014,
            // 惯性1.5->1.3,松手收得住一点,又不回到费劲的老样子。
            setFriction(0.014f)
            setVelocityScale(1.3f)
            isSmoothScrollbarEnabled = false
            isScrollingCacheEnabled = false // 圆角裁剪下绘制缓存反而拖帧
            cacheColorHint = android.graphics.Color.TRANSPARENT
            selector = android.graphics.drawable.ColorDrawable(
                android.graphics.Color.TRANSPARENT) // 按压高亮层每帧合成,去掉
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        adapter = VodAdapter(); grid.adapter = adapter
        // 下拉刷新:海报网格外包一层,顶部居中提示
        gridWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        gridWrap.addView(grid)
        refreshHint = TextView(this).apply {
            text = "下拉刷新"; textSize = 13f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); visibility = View.GONE
            background = Ui.round(0x66000000, 14, this@MainActivity)
            setPadding(dp(14), dp(5), dp(14), dp(5))
            layoutParams = FrameLayout.LayoutParams(-2, -2,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                setMargins(0, dp(8), 0, 0) }
        }
        gridWrap.addView(refreshHint)
        root.addView(gridWrap)
        moreBtn = Ui.chip(this, "加载下一页").apply {
            textSize = 14f; setPadding(dp(18), dp(6), dp(18), dp(6))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setMargins(0, dp(1), 0, dp(3)) }
            setOnClickListener { loadMore() }
        }
        root.addView(moreBtn)
        // 上滑到底部自动加载下一页(提前一屏触发,按钮保留作兜底)
        grid.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: AbsListView?, s: Int) {
                // 惯性飞滑时新海报先不下载解码,停下补图,滑动不掉帧
                val fling = s == AbsListView.OnScrollListener.SCROLL_STATE_FLING
                ImageLoader.deferLoads = fling
                gridScrolling = s != AbsListView.OnScrollListener.SCROLL_STATE_IDLE
                if (gridScrolling) {
                    // 已在滚的跑马灯也先停下,滑动中不每帧重绘十几格标题
                    for (i in 0 until grid.childCount)
                        (grid.getChildAt(i) as? LinearLayout)
                            ?.getChildAt(1)?.isSelected = false
                }
                if (!gridScrolling) {
                    syncFabAtTop() // 停稳只在最顶部定链接,其余保持刚才滑动方向定的样子
                    flushPendingAppend() // 滑动中攒下的新页停稳再补进网格
                    // 停稳只重绑屏幕上这几格补图+恢复跑马灯,不整表重绑
                    // (整表还会连带同步影院页,停一下卡一下)
                    val first = grid.firstVisiblePosition
                    for (i in 0 until grid.childCount) {
                        val pos = first + i
                        if (pos in items.indices)
                            adapter.getView(pos, grid.getChildAt(i), grid)
                    }
                }
            }
            override fun onScroll(v: AbsListView?, first: Int, visible: Int, total: Int) {
                syncFabAtTop() // 滑回最顶部变回链接,方向切换在触摸里
                if (total > 0 && first + visible >= total - 6) loadMore()
                // 提前把下面两排海报拉进缓存,滑到时直接上图不现解码
                val ahead = first + visible
                if (ahead > lastPrefetchAt + visible && ahead < total) {
                    lastPrefetchAt = ahead
                    val cols = adapter.colsCached()
                    val cellW = (resources.displayMetrics.widthPixels -
                        dp(24) - dp(12) * (cols - 1)) / cols
                    val pics = (ahead until minOf(total, ahead + visible * 2))
                        .map { items[it].optString("vod_pic") }
                    ImageLoader.prefetch(pics, ImageLoader.cellTargetW(cellW))
                }
            }
        })

        // 左右滑切分类:左滑下一分类、右滑上一分类;横向占优才锁定,不抢上下滚动
        // 下拉刷新:列表在顶部时下拉,松开刷新当前分类/推荐(设置可关)
        var swipeDownX = 0f; var swipeDownY = 0f; var swipeLock = false; var swipeAnchorX = 0f
        var pullLock = false
        // 下拉刷新手感:拉伸加长(最长约110dp)+非线性阻尼(越拉越沉)+松手回弹动画
        val pullTrigger = dp(130).toFloat() // 松手触发刷新的手指距离(原72)
        val pullMax = dp(110).toFloat()     // 网格最多下移(原48)
        fun pullOffset(pull: Float): Float =
            pullMax * (1f - kotlin.math.exp(-pull / dp(150).toFloat()))
        fun reboundTo(target: Float, dur: Long, then: (() -> Unit)? = null) {
            grid.animate().cancel()
            grid.animate().translationY(target).setDuration(dur)
                .setInterpolator(android.view.animation.OvershootInterpolator(0.9f))
                .withEndAction { then?.invoke() }.start()
        }
        grid.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeDownX = e.x; swipeDownY = e.y; swipeLock = false; swipeAnchorX = e.x
                    pullLock = false; gridGestureMoved = false
                    grid.animate().cancel() // 新触摸打断回弹,避免动画抢手势
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - swipeDownX; val dy = e.y - swipeDownY
                    // 手指挪过一小段就算滑动:之后长按计时/抬手点击一律不触发
                    if (!gridGestureMoved && kotlin.math.hypot(dx, dy) > dp(10))
                        gridGestureMoved = true
                    // 横滑/下拉锁定后 MOVE 被这里吞掉,网格收不到移动,
                    // 它在按下时排的长按计时就没人取消,滑着滑着会弹选源。
                    // 锁定瞬间给网格补一个取消事件,把长按和按压状态清掉。
                    fun cancelGridPress() {
                        val c = MotionEvent.obtain(e)
                        c.action = MotionEvent.ACTION_CANCEL
                        v.onTouchEvent(c); c.recycle()
                    }
                    // 爸爸2027-01-02反馈左右切分类太费劲:锁定门槛24->16dp,
                    // 横向占优1.5->1.25倍,轻轻横滑就认,不抢正经上下滚。
                    if (!swipeLock && !pullLock && kotlin.math.abs(dx) > dp(16) &&
                        kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.25f) {
                        swipeLock = true
                        swipeAnchorX = e.x
                        cancelGridPress()
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    // 连滑切分类:每滑过约48dp(原72)进一个分类,不松手能连着过多个,
                    // 停在哪算哪,胶囊高亮跟着走;到头就停,不反复弹提示。
                    if (swipeLock) {
                        val step = dp(48).toFloat()
                        while (swipeAnchorX - e.x >= step) {
                            if (!switchCategoryBySwipe(1, quiet = true)) break
                            swipeAnchorX -= step
                        }
                        while (e.x - swipeAnchorX >= step) {
                            if (!switchCategoryBySwipe(-1, quiet = true)) break
                            swipeAnchorX += step
                        }
                    }
                    // 爸爸2027-01-02定:上滑显示筛选,下滑显示链接入口。
                    // 手指方向为准(飞滑松手后保持),横滑切分类不掺和。
                    if (!swipeLock && kotlin.math.abs(dy) > dp(24) &&
                        kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.2f) {
                        setFabByDirection(up = dy < 0)
                    }
                    if (!swipeLock && !searching &&
                        prefs().getBoolean("pull_refresh", true) &&
                        dy > dp(10) && dy > kotlin.math.abs(dx) * 1.5f &&
                        grid.firstVisiblePosition == 0 &&
                        (grid.getChildAt(0)?.top ?: 0) >= grid.paddingTop - dp(2)) {
                        pullLock = true
                        cancelGridPress()
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (pullLock) {
                        val pull = dy.coerceAtLeast(0f)
                        val off = pullOffset(pull)
                        grid.translationY = off
                        // 提示胶囊随拉伸下移、淡入、微放大,到触发点变「松开刷新」
                        refreshHint.text = if (pull > pullTrigger) "松开刷新" else "下拉刷新"
                        refreshHint.visibility = View.VISIBLE
                        refreshHint.translationY = off * 0.55f
                        refreshHint.alpha = (0.35f + off / pullMax * 0.65f).coerceAtMost(1f)
                        val s = 0.92f + off / pullMax * 0.13f
                        refreshHint.scaleX = s; refreshHint.scaleY = s
                    }
                    swipeLock || pullLock
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = e.y - swipeDownY
                    val was = swipeLock || pullLock
                    val doRefresh = pullLock && e.actionMasked == MotionEvent.ACTION_UP &&
                        dy > pullTrigger
                    swipeLock = false; pullLock = false
                    if (doRefresh) {
                        // 先回弹停在刷新位,提示变「刷新中」,稍后再丝滑收回
                        refreshHint.text = "刷新中…"
                        refreshHint.alpha = 1f
                        refreshHint.animate().cancel()
                        refreshHint.animate().translationY(dp(34).toFloat())
                            .scaleX(1f).scaleY(1f).setDuration(260)
                            .setInterpolator(android.view.animation.DecelerateInterpolator())
                            .start()
                        reboundTo(dp(62).toFloat(), 300) {
                            refreshCurrent()
                            // 记下这个延时任务,onDestroy 时能撤掉
                            pullRebound?.let { grid.removeCallbacks(it) }
                            val r = Runnable {
                                pullRebound = null
                                reboundTo(0f, 380)
                                refreshHint.animate().alpha(0f).translationY(0f)
                                    .setDuration(300).withEndAction {
                                        refreshHint.visibility = View.GONE
                                        refreshHint.alpha = 1f
                                    }.start()
                            }
                            pullRebound = r
                            grid.postDelayed(r, 420)
                        }
                    } else if (grid.translationY > 0f) {
                        // 没拉够:带一点过冲回弹收回,不再瞬间跳回
                        reboundTo(0f, 340)
                        refreshHint.animate().cancel()
                        refreshHint.animate().alpha(0f).translationY(0f)
                            .scaleX(0.92f).scaleY(0.92f).setDuration(260)
                            .withEndAction {
                                refreshHint.visibility = View.GONE
                                refreshHint.alpha = 1f
                            }.start()
                    } else {
                        refreshHint.visibility = View.GONE
                    }
                    was
                }
                else -> swipeLock || pullLock
            }
        }

        // 底部导航:首页 / 最近 / 设置
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(3), dp(10), dp(5))
        }
        fun navBtn(sym: String, label: String, selected: Boolean, act: () -> Unit): TextView =
            TextView(this).apply {
                // 字号按 sp 换算(原来 dp 写死,系统调大字号底栏不跟着大)
                text = android.text.SpannableString("$sym\n${Ui.t(this@MainActivity, label)}").apply {
                    setSpan(android.text.style.AbsoluteSizeSpan(
                        spPx(if (sym == "⚙") 17f else 15f), false), 0, sym.length, 0) // 齿轮字形偏小,放大到与影视/直播一致
                    setSpan(android.text.style.AbsoluteSizeSpan(
                        spPx(10f), false), sym.length + 1, length, 0)
                }
                contentDescription = Ui.t(this@MainActivity, label) +
                    if (selected) ",当前页" else ""
                gravity = Gravity.CENTER; includeFontPadding = false; setLineSpacing(0f, 1.05f)
                setTextColor(if (selected) Ui.BG_DARK else Color.WHITE)
                if (selected) background = Ui.round(Color.WHITE, 16, this@MainActivity)
                setPadding(0, dp(2), 0, dp(2))
                // 底栏高跟着系统字号涨一点,大字不裁(正常字号还是44dp)
                layoutParams = LinearLayout.LayoutParams(0,
                    (dp(44) * (resources.displayMetrics.scaledDensity /
                        resources.displayMetrics.density)).toInt()
                        .coerceIn(dp(44), dp(66)), 1f)
                    .apply { setMargins(dp(8), 0, dp(8), 0) }
                setOnClickListener { act() }
            }
        // 影视/影院折叠成一个模式键(显示当前模式):单击回主页,双击切换模式;底栏三键
        var modeTapAt = 0L
        bottom.addView(navBtn("🎬", "影视", true) {
            val now = System.currentTimeMillis()
            if (now - modeTapAt < 350) { modeTapAt = 0L; setHomeStyle(big = true) }
            else modeTapAt = now // 单击:已在影视主页,不重置列表和滚动位置
        }.apply { contentDescription = "影视,当前页,双击切影院" })
        bottom.addView(navBtn("📺", "直播", false) { startActivity(Intent(this, LiveActivity::class.java)) })
        bottom.addView(navBtn("⚙", "设置", false) { startActivity(Intent(this, SettingsActivity::class.java)) })
        root.addView(bottom)
        Ui.applyBarInsets(root)
        // 右下漏斗悬浮钮:当前分类有细分类筛选时才显示
        val frame = FrameLayout(this)
        frame.addView(root, FrameLayout.LayoutParams(-1, -1))
        // 大图主页层盖在原主页上(开关关时完全隐藏,原主页照旧)
        bigHome = BigHomeView(this, object : BigHomeView.Callbacks {
            override fun onOpen(pos: Int) = openVod(pos)
            override fun onLive() {
                startActivity(Intent(this@MainActivity, LiveActivity::class.java)) }
            override fun onSettings() {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
            override fun onCategory() = showCategoryPanel()
            override fun onSite() = showSitePicker()
            override fun onSearch() = openSearchPage()
            override fun onFav() = Store.showList(this@MainActivity, "收藏", "favs")
            override fun onMenu() = showTopMenu()
            override fun onNearEnd() = loadMore()
            override fun onHome() = exitBigHome() // 切回网格主页(记住样式选择)
            private var cinemaTapAt = 0L
            override fun onNav(label: String) {
                // 影院底栏三键:模式键单击停主页,双击切回影视;直播/设置
                when (label) {
                    "影院" -> {
                        val now = System.currentTimeMillis()
                        if (now - cinemaTapAt < 350) {
                            cinemaTapAt = 0L; exitBigHome()
                        } else cinemaTapAt = now
                    }
                    "直播" -> startActivity(Intent(this@MainActivity, LiveActivity::class.java))
                    "设置" ->
                        startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                }
            }
        }).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        frame.addView(bigHome)
        filterBtn = FrameLayout(this).apply {
            visibility = View.GONE
            background = Ui.round(Color.parseColor("#E6E0F5"), 16, this@MainActivity)
            elevation = dp(6).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44),
                Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(16), dp(68)) }
            // 可拖动:拖过阈值移动并记住位置,轻点开筛选不误触
            translationX = prefs().getFloat("filter_btn_x", 0f)
            translationY = prefs().getFloat("filter_btn_y", 0f)
            var downX = 0f; var downY = 0f; var startTx = 0f; var startTy = 0f
            var dragging = false
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY
                        startTx = v.translationX; startTy = v.translationY
                        dragging = false; true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - downX; val dy = e.rawY - downY
                        if (!dragging && kotlin.math.hypot(dx, dy) > dp(8)) dragging = true
                        if (dragging) {
                            val parent = v.parent as? View
                            val maxTx = 0f
                            val minTx = if (parent != null)
                                -(parent.width - v.width - dp(16)).toFloat() else -2000f
                            val minTy = if (parent != null)
                                -(parent.height - v.height - dp(68)).toFloat() else -2000f
                            v.translationX = (startTx + dx).coerceIn(minTx, maxTx)
                            v.translationY = (startTy + dy).coerceIn(minTy, 0f)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragging) {
                            prefs().edit()
                                .putFloat("filter_btn_x", v.translationX)
                                .putFloat("filter_btn_y", v.translationY).apply()
                        } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                            if (fabLinkMode) showLinkDialog() else showFilterPanel()
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        funnelIcon = FunnelView(this).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        filterBtn.addView(funnelIcon)
        linkIcon = TextView(this).apply {
            text = "🔗"; textSize = 20f; gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        filterBtn.addView(linkIcon)
        // 说明挂在整个悬浮钮上,里面的图标/角标不再重复念
        filterBtn.contentDescription = "打开链接"
        filterBadge = TextView(this).apply {
            textSize = 11f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); visibility = View.GONE
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.parseColor("#E53935")) }
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20),
                Gravity.TOP or Gravity.END)
        }
        filterBtn.addView(filterBadge)
        frame.addView(filterBtn)
        // 独立搜索页面盖在最上面:边搜边显示,结果不混进主页
        searchPage = SearchPageView(this, object : SearchPageView.Callbacks {
            override fun onBack() = closeSearchPage()
            override fun onHome() = closeSearchPage()
            override fun onVoice(ai: Boolean) {
                // 系统语音识别(不用录音权限,识别界面是系统的)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                    putExtra(RecognizerIntent.EXTRA_PROMPT,
                        if (ai) "说出想看的片名" else "请说话")
                }
                try { startActivityForResult(intent, if (ai) 46 else 45) }
                catch (e: Exception) {
                    Toast.makeText(this@MainActivity,
                        "这台手机没有语音识别,打字搜吧", Toast.LENGTH_SHORT).show()
                }
            }
            override fun onSearch(kw: String, global: Boolean) {
                globalSearch = global
                if (global && sites.length() > 0) doGlobalSearch(kw) else doLocalSearch(kw)
            }
            override fun onStop() {
                searchSeq++; searching = false
                uiHandler.removeCallbacksAndMessages(searchTimeoutToken)
                searchPage.stopped()
            }
            override fun onOpen(vod: JSONObject) = openVodItem(vod)
        }).apply {
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        frame.addView(searchPage)
        setContentView(frame)

        grid.setOnItemClickListener { _, _, pos, _ ->
            // 滑动后抬手不算点按,不进详情(爸爸:滑一下就播放)
            if (gridGestureMoved) return@setOnItemClickListener
            // 网格主页点哪个海报直接进哪个详情
            openVod(pos)
        }
        grid.setOnItemLongClickListener { _, _, pos, _ ->
            // 手指已在滑就不是长按:横滑切分类/上下滚时不弹选源
            if (gridGestureMoved) return@setOnItemLongClickListener true
            // 爸爸定版:长按剧名/海报显示所有能播的源,进详情自动弹手动选源
            openVod(pos, manualPicker = true); true
        }
        if (configUrl.isEmpty() && LocalSources.count(this) == 0) {
            siteNameTv.text = Ui.t(this, "未设置接口")
            status.text = "请先填接口地址"
            showSetup()
        } else loadConfig()
    }

    /** 点海报进详情(网格与大图主页共用):全局搜索结果带各自站点信息,普通列表用当前站。 */
    private fun openVod(pos: Int, manualPicker: Boolean = false) {
        val vod = items.getOrNull(pos) ?: return
        openVodItem(vod, manualPicker)
    }

    private fun openVodItem(vod: JSONObject, manualPicker: Boolean = false) {
        // 全局搜索结果带各自站点信息;普通列表用当前站
        val itemKey = vod.optString("_siteKey").ifEmpty { curKey }
        val itemSiteName = vod.optString("_siteName")
            .ifEmpty { curSite?.optString("name") ?: "" }
        val itemApi = vod.optString("_apiUrl")
            .ifEmpty { curSite?.let { apiUrlOf(it) } ?: "" }
        val itemExt = if (vod.has("_ext")) vod.optString("_ext")
                      else curSite?.let { extOf(it) } ?: ""
        // 带上当前列表顺序:观看中按顺序切上一位/下一位(直播类源换主播不用返回)
        val sibList = if (items.any { it === vod }) items
            else searchPage.items.filter { it.optString("_siteKey") == itemKey }
        val (sibJson, sibIdx) = Ui.siblingsJson(sibList, vod)
        fun openDetail() {
            startActivity(Intent(this, DetailActivity::class.java).apply {
                putExtra("siblings", sibJson)
                putExtra("siblingIndex", sibIdx)
                putExtra("key", itemKey)
                putExtra("vodId", vod.optString("vod_id"))
                putExtra("vodName", vod.optString("vod_name"))
                putExtra("siteName", itemSiteName)
                putExtra("apiUrl", itemApi)
                putExtra("ext", itemExt)
                putExtra("pic", vod.optString("vod_pic"))
                putExtra("manualPicker", manualPicker)
            })
        }
        if (itemKey == curKey || itemApi.isEmpty()) openDetail()
        else {
            status.text = "正在加载源「$itemSiteName」…"
            SpiderManager.loadSpider(this, itemKey, itemApi, itemExt) { err ->
                if (err != null) status.text = "源加载失败: $err" else openDetail()
            }
        }
    }

    /** 主页样式:网格(默认)/大图,两种并存,选择记住。 */
    private fun homeStyleBig(): Boolean =
        prefs().getString("home_style", "grid") == "big"

    /** 顶栏/设置切换主页样式:只换样式层,不重载源/分类/列表,
     *  网格滚动位置和大图选中海报都保留,来回切不回顶部。 */
    private fun setHomeStyle(big: Boolean) {
        prefs().edit().putString("home_style", if (big) "big" else "grid").apply()
        bigManualGrid = !big; bigSuppressed = false
        if (!big) {
            // 切回网格:大图淡出,网格就在下面原位置,不闪屏不回顶
            if (::bigHome.isInitialized && bigHome.visibility == View.VISIBLE) {
                bigExiting = true
                val seq = ++bigAnimSeq
                bigHome.animate().cancel()
                bigHome.animate().alpha(0f).scaleX(0.98f).scaleY(0.98f).setDuration(240)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .withEndAction {
                        if (seq != bigAnimSeq) return@withEndAction
                        bigHome.visibility = View.GONE
                        bigHome.alpha = 1f; bigHome.scaleX = 1f; bigHome.scaleY = 1f
                        bigExiting = false; updateFilterBtn()
                    }.start()
                return
            }
        }
        if (big && ::bigHome.isInitialized) {
            bigAnimSeq++; bigExiting = false
            bigHome.animate().cancel()
            bigHome.alpha = 1f; bigHome.scaleX = 1f; bigHome.scaleY = 1f
        }
        syncBigHome()
    }

    /** 大图左上「网格」/返回键:切回网格主页并记住,下次打开还是网格。 */
    private fun exitBigHome() {
        if (!::bigHome.isInitialized || bigHome.visibility != View.VISIBLE) return
        setHomeStyle(big = false)
    }

    /** 大图主页显隐同步:样式选大图+有列表+不在空壳页才盖上,数据跟当前列表走。
     *  列表没换时 setItems 只追加不重置,大图停在滑到的那张;网格在下面不动。 */
    private fun syncBigHome() {
        if (!::bigHome.isInitialized) return
        if (bigExiting) return // 淡出动画中别抢
        val setupShowing = setupBox?.visibility == View.VISIBLE
        val show = homeStyleBig() && !bigSuppressed && !setupShowing &&
            items.isNotEmpty() && curSite != null
        if (show) {
            bigHome.setItems(items, curSite?.optString("name") ?: "")
            if (bigHome.visibility != View.VISIBLE) {
                bigHome.animate().cancel()
                bigHome.alpha = 0f; bigHome.scaleX = 0.98f; bigHome.scaleY = 0.98f
                bigHome.visibility = View.VISIBLE
                bigHome.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .start()
            }
        } else if (bigHome.visibility == View.VISIBLE) {
            bigHome.visibility = View.GONE
            bigHome.alpha = 1f; bigHome.scaleX = 1f; bigHome.scaleY = 1f
        }
        updateFilterBtn()
    }

    override fun onResume() {
        super.onResume()
        Ui.releaseHanded() // 已回主页:交接播放器若还残留就是后台声音源,停掉
        val themeKey = prefs().getString("theme", "teal")
        if (themeKey != Ui.theme.key) { recreate(); return } // 设置页换了主题,重建生效
        if (Ui.lang(this) != builtLang) { recreate(); return } // 语言切换回主页立即生效
        Ui.applyBackground(this, rootLayout) // 壁纸可能刚换
        flushPendingAppend() // 滑动中攒下的新页,回主页别丢账
        if (::grid.isInitialized && grid.numColumns != posterColumns()) grid.numColumns = posterColumns() // 图片大小设置
        // 图片清晰度换档:同步到加载器并重绑网格,回主页立即看得出变化
        val imgQ = prefs().getString("image_quality", "standard") ?: "standard"
        if (imgQ != ImageLoader.quality) {
            ImageLoader.setQuality(imgQ)
            if (::adapter.isInitialized) adapter.notifyDataSetChanged()
        }
        val saved = prefs().getString("config_url", "") ?: ""
        val force = prefs().getBoolean("force_reload_config", false)
        if (force) prefs().edit().remove("force_reload_config").apply()
        if (saved != configUrl || force) {
            configUrl = saved
            if (configUrl.isEmpty() && LocalSources.count(this) == 0) {
                sites = JSONArray(); curSite = null; curKey = ""; curTid = null
                items.clear(); adapter.notifyDataSetChanged()
                catRow.removeAllViews()
                siteNameTv.text = Ui.t(this, "未设置接口")
                status.text = "请先填接口地址"
                updateFilterBtn()
                showSetup()
            } else {
                hideSetup()
                loadConfig()
            }
        }
        bigSuppressed = false; bigManualGrid = !homeStyleBig()
        syncBigHome() // 回主页/重启按记住的模式:影视或影院固定,位置保留
    }

    /** 空壳默认启动页:崽壳图标+名字+填接口入口,背景随主题渐变。 */
    private fun hideSetup() {
        setupBox?.visibility = View.GONE
        (catRow.parent as? View)?.visibility = View.VISIBLE
        searchRow.visibility = View.GONE // 搜索行默认隐藏,别吃返回键
        gridWrap.visibility = View.VISIBLE
        status.visibility = View.VISIBLE
        updateFilterBtn() // 回主页网格:悬浮钮恢复
    }

    private fun showSetup() {
        if (::bigHome.isInitialized) bigHome.visibility = View.GONE
        (catRow.parent as? View)?.visibility = View.GONE
        searchRow.visibility = View.GONE
        gridWrap.visibility = View.GONE
        moreBtn.visibility = View.GONE
        status.visibility = View.GONE
        if (setupBox != null) {
            setupBox?.visibility = View.VISIBLE
            updateFilterBtn() // 空壳页不是主页:悬浮钮藏
            return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            setPadding(dp(28), dp(36), dp(28), dp(24))
        }
        // 大图标:白圆底 + 播放键,呼应崽壳桌面图标
        box.addView(FrameLayout(this).apply {
            val size = dp(112)
            layoutParams = LinearLayout.LayoutParams(size, size)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.WHITE)
                setStroke(dp(3), Ui.ACCENT)
            }
            addView(TextView(this@MainActivity).apply {
                text = "▶"; textSize = 52f; gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#E53935"))
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            })
        })
        box.addView(TextView(this).apply {
            text = "崽播"; textSize = 34f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(18), 0, 0)
        })
        box.addView(TextView(this).apply {
            text = "纯壳 · 不内置接口\n填上你的 tvbox.json 配置地址就能看"
            textSize = 14f; gravity = Gravity.CENTER
            setTextColor(0xE6FFFFFF.toInt())
            setPadding(0, dp(10), 0, dp(26))
        })
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(Color.WHITE, 20, this@MainActivity)
            setPadding(dp(20), dp(20), dp(20), dp(20))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        card.addView(TextView(this).apply {
            text = "填接口地址"; textSize = 18f
            setTextColor(Ui.BG_DARK); setTypeface(typeface, Typeface.BOLD)
        })
        val edit = EditText(this).apply {
            hint = "https://…/tvbox.json"; textSize = 14f
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 12, this@MainActivity)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = 0; minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        setupEdit = edit
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, dp(14), 0, 0) }
            addView(edit)
            addView(TextView(this@MainActivity).apply {
                text = "📂"; textSize = 22f; gravity = Gravity.CENTER
                setPadding(dp(10), dp(4), dp(2), dp(4))
                contentDescription = "导入接口文件"
                setOnClickListener {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                            "application/json", "text/plain", "text/*",
                            "application/octet-stream"))
                    }
                    try { startActivityForResult(intent, 44) }
                    catch (e: Exception) {
                        Toast.makeText(this@MainActivity,
                            "打不开文件选择器:${e.message}",
                            Toast.LENGTH_LONG).show()
                    }
                }
            })
        })
        card.addView(Ui.chip(this, "确定并加载", true).apply {
            textSize = 16f
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, dp(14), 0, 0) }
            setOnClickListener {
                val u = edit.text.toString().trim()
                if (u.isEmpty()) {
                    Toast.makeText(this@MainActivity, "先粘贴接口地址", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                configUrl = u
                prefs().edit().putString("config_url", u).apply()
                addHistory(u)
                hideSetup()
                loadConfig()
            }
        })
        box.addView(card)
        box.addView(TextView(this).apply {
            text = "⚙ 去设置里换主题 / 管接口"
            textSize = 14f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(16), dp(20), dp(16), dp(10))
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        })
        setupBox = box
        // 插在状态行下方,占满剩余高度
        rootLayout.addView(box, 4)
        updateFilterBtn() // 空壳页不是主页:悬浮钮藏
    }

    private fun apiUrlOf(site: JSONObject): String =
        SpiderManager.apiUrlOf(site, configUrl, spiderJar)
    private fun extOf(site: JSONObject): String = SpiderManager.extOf(site)

    private fun applyConfig(cfg: JSONObject, switch: Boolean) {
        spiderJar = cfg.optString("spider", "")
        SpiderManager.saveConfigName(this, configUrl, cfg.optString("name", ""))
        // 本地导入源排在前面,和接口站一起出现在源列表(同 key 本地优先)
        val arr = JSONArray()
        val seenKeys = mutableSetOf<String>()
        val locals = LocalSources.sites(this)
        for (i in 0 until locals.length()) locals.optJSONObject(i)?.let {
            if (seenKeys.add(it.optString("key"))) arr.put(it) }
        val cfgSites = cfg.optJSONArray("sites") ?: JSONArray()
        for (i in 0 until cfgSites.length()) cfgSites.optJSONObject(i)?.let {
            if (seenKeys.add(it.optString("key"))) arr.put(it) }
        sites = arr
        SpiderManager.siteCatalog = (0 until arr.length()).mapNotNull { i ->
            val st = arr.optJSONObject(i) ?: return@mapNotNull null
            val api0 = st.optString("api").substringBefore("?")
            if (!api0.endsWith(".py") && !api0.endsWith(".js") &&
                !api0.endsWith(".hjs") && !api0.startsWith("csp_"))
                return@mapNotNull null
            SpiderManager.SiteEntry(st.optString("key"), st.optString("name"),
                apiUrlOf(st), extOf(st))
        }
        if (!switch) return // 后台刷新只更新站列表,不打断正在看的站
        val lastKey = prefs().getString("lastSiteKey_" + configUrl.hashCode(), null)
            ?: prefs().getString("lastSiteKey", "") ?: ""
        var pick: JSONObject? = null
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val api0 = s.optString("api").substringBefore("?"); if (!api0.endsWith(".py") && !api0.endsWith(".js") && !api0.endsWith(".hjs") && !api0.startsWith("csp_")) continue
            if (pick == null) pick = s
            if (s.optString("key") == lastKey) { pick = s; break }
        }
        if (pick != null) switchSite(pick)
        else status.text = "配置里没有可用的 py/js/jar 源"
    }

    private fun loadConfig() {
        if (configUrl.isEmpty()) {
            if (LocalSources.count(this) > 0) {
                hideSetup(); applyConfig(JSONObject(), true)
            } else showSetup()
            return
        }
        val url = configUrl
        // 缓存秒开:先用本地配置进站,后台拉新配置更新站列表
        val cached = SpiderManager.readConfigCache(this, url)
        var usedCache = false
        if (cached != null) {
            try {
                applyConfig(SpiderManager.parseConfig(cached), true)
                usedCache = true
            } catch (e: Exception) { }
        }
        if (!usedCache) status.text = "正在加载配置…"
        thread {
            try {
                val bytes = SpiderManager.httpGetBytes(url, 15000)
                val cfg = SpiderManager.parseConfig(bytes)
                SpiderManager.writeConfigCache(this, url, bytes)
                if (url != configUrl) return@thread
                runOnUiThread { applyConfig(cfg, !usedCache) }
            } catch (e: Exception) {
                if (!usedCache) runOnUiThread {
                    status.text = "配置加载失败: ${SpiderManager.describeError(e)}(点⚙换地址)" }
            }
        }
    }

    private fun switchSite(site: JSONObject) {
        curSite = site
        curKey = site.optString("key", "site")
        siteNameTv.text = site.optString("name", "站点")
        siteNameTv.contentDescription =
            "当前源 ${site.optString("name", "站点")},点开选源"
        prefs().edit().putString("lastSiteKey", curKey)
            .putString("lastSiteKey_" + configUrl.hashCode(), curKey).apply()
        items.clear(); adapter.notifyDataSetChanged()
        catRow.removeAllViews()
        searchSnapshot = null; searching = false; curCatIndex = -1; curTid = null; curPage = 1
        homeFilters = null; catFilters.clear(); selectedFilters.clear()
        updateFilterBtn()
        loadingPage = false; hasMore = false; loadSeq++; searchSeq++
        moreBtn.visibility = View.GONE
        status.text = "正在加载源…"
        SpiderManager.loadSpider(this, curKey, apiUrlOf(site), extOf(site)) { err ->
            if (curSite !== site) return@loadSpider
            if (err != null) status.text = "源加载失败: $err" else loadHome()
        }
    }

    /** 源列表弹窗:透明底透出海报,半透明白胶囊条+右侧刷新圆钮,当前源紫字。 */
    private fun showSitePicker() {
        if (sites.length() == 0) {
            Toast.makeText(this, "源列表还没加载好", Toast.LENGTH_SHORT).show(); return
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
        }
        val kw = EditText(this).apply {
            hint = "关键字…  🔍"; setSingleLine(true); textSize = 15f
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#888888"))
            background = Ui.round(0xE6FFFFFF.toInt(), 26, this@MainActivity)
            setPadding(dp(20), dp(11), dp(20), dp(11))
            minHeight = 0; minimumHeight = 0
        }
        box.addView(kw)
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(460))
            setPadding(0, dp(12), 0, 0)
            isVerticalScrollBarEnabled = false
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listBox); box.addView(scroll)
        val dlg = AlertDialog.Builder(this).setView(box).create()
        // 记忆滚动位置(按接口分别记):下次打开停在上次位置,没记过则定位到当前源
        val posKey = "sitePickerScroll_" + configUrl.hashCode()
        var curRow: View? = null
        var restoring = false
        fun savePos() {
            if (kw.text.isNullOrBlank())
                prefs().edit().putInt(posKey, scroll.scrollY).apply()
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            if (!restoring) savePos()
        }
        dlg.setOnDismissListener { savePos() }
        fun openSite(s: JSONObject, refresh: Boolean) {
            savePos()
            val api1 = s.optString("api").substringBefore("?")
            if (!api1.endsWith(".py") && !api1.endsWith(".js") && !api1.endsWith(".hjs") && !api1.startsWith("csp_")) {
                Toast.makeText(this@MainActivity,
                    "只支持 py/js/jar 源,这个站暂不支持", Toast.LENGTH_LONG).show()
            } else {
                if (refresh) SpiderManager.clearListCache()
                dlg.dismiss(); switchSite(s)
            }
        }
        fun render(filter: String) {
            listBox.removeAllViews()
            curRow = null
            for (i in 0 until sites.length()) {
                val s = sites.optJSONObject(i) ?: continue
                val name = s.optString("name", "?")
                if (filter.isNotEmpty() && !name.contains(filter, true)) continue
                val isCur = s.optString("key") == curKey
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        setMargins(0, 0, 0, dp(10)) }
                }
                val tv = TextView(this).apply {
                    text = name; textSize = 16f; gravity = Gravity.CENTER
                    setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(if (isCur) Color.parseColor("#5E35B1")
                        else Color.parseColor("#333333"))
                    if (isCur) setTypeface(typeface, Typeface.BOLD)
                    background = GradientDrawable().apply {
                        setColor(0xD9FFFFFF.toInt()); cornerRadius = dp(26).toFloat()
                        if (isCur) setStroke(dp(1), Color.parseColor("#B39DDB"))
                    }
                    setPadding(dp(16), dp(13), dp(16), dp(13))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    setOnClickListener { openSite(s, false) }
                }
                val refreshBtn = TextView(this).apply {
                    text = "⟳"; textSize = 20f; gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#333333"))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(0xE6FFFFFF.toInt())
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                        setMargins(dp(8), 0, 0, 0) }
                    contentDescription = "刷新这个源"
                    setOnClickListener { openSite(s, true) }
                }
                row.addView(tv); row.addView(refreshBtn)
                if (isCur) curRow = row
                listBox.addView(row)
            }
            if (filter.isEmpty()) {
                // 恢复上次滚动位置;没记过就滚到当前源附近
                restoring = true
                scroll.post {
                    val saved = prefs().getInt(posKey, -1)
                    val target = if (saved >= 0) saved
                        else curRow?.let { maxOf(0, it.top - dp(60)) } ?: 0
                    val maxY = maxOf(0, listBox.height - scroll.height)
                    scroll.scrollTo(0, target.coerceIn(0, maxY))
                    restoring = false
                }
            }
        }
        render("")
        kw.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) { render(e?.toString()?.trim() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        dlg.show()
        dlg.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0.25f)
            val w = (resources.displayMetrics.widthPixels * 0.96).toInt()
            setLayout(w, android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    /**
     * 小分类面板:点顶栏 ☰ 从底部升起,占屏高三分之一,
     * 全部分类三列胶囊排开(不用左右滑),点选复用胶囊的切换逻辑。
     */
    private fun showCategoryPanel() {
        if (catRow.childCount == 0) {
            Toast.makeText(this, "分类还没加载好", Toast.LENGTH_SHORT).show(); return
        }
        val panelH = resources.displayMetrics.heightPixels / 3
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xF2F5F5F5.toInt())
                val r = dp(24).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            setPadding(dp(16), dp(12), dp(16), dp(20))
        }
        val dlg = AlertDialog.Builder(this).setView(box).create()
        // 标题行:小分类 + 当前源名 + 关闭
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = "小分类"; textSize = 17f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
        })
        titleRow.addView(TextView(this).apply {
            text = siteNameTv.text; textSize = 13f; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#888888"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(10), 0, dp(6), 0) }
        })
        titleRow.addView(TextView(this).apply {
            text = "✕"; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#666666"))
            setPadding(dp(10), dp(2), dp(4), dp(2))
            contentDescription = "关闭小分类"
            setOnClickListener { dlg.dismiss() }
        })
        box.addView(titleRow)
        // 分类三列排开,可上下滑
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            setPadding(0, dp(12), 0, 0)
            isVerticalScrollBarEnabled = false
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listBox); box.addView(scroll)
        var row: LinearLayout? = null
        for (i in 0 until catRow.childCount) {
            if (i % 3 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        setMargins(0, 0, 0, dp(10)) }
                }
                listBox.addView(row)
            }
            val name = (catRow.getChildAt(i) as? TextView)?.text?.toString() ?: "分类${i + 1}"
            val isCur = i == curCatIndex
            row?.addView(TextView(this).apply {
                text = name; textSize = 15f; gravity = Gravity.CENTER
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(if (isCur) Color.parseColor("#5E35B1")
                    else Color.parseColor("#333333"))
                if (isCur) setTypeface(typeface, Typeface.BOLD)
                background = GradientDrawable().apply {
                    setColor(if (isCur) 0xFFFFFFFF.toInt() else 0xD9FFFFFF.toInt())
                    cornerRadius = dp(24).toFloat()
                    if (isCur) setStroke(dp(1), Color.parseColor("#B39DDB"))
                }
                setPadding(dp(8), dp(11), dp(8), dp(11))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    setMargins(if (i % 3 == 0) 0 else dp(8), 0, 0, 0) }
                setOnClickListener {
                    dlg.dismiss()
                    // 复用顶部胶囊的加载/高亮/回顶部逻辑
                    if (i in 0 until catRow.childCount)
                        catRow.getChildAt(i).performClick()
                }
            })
        }
        // 最后一行不满三列时补空位,胶囊宽度保持一致
        val rem = catRow.childCount % 3
        if (rem != 0) repeat(3 - rem) {
            row?.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    setMargins(dp(8), 0, 0, 0) }
            })
        }
        dlg.show()
        dlg.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setDimAmount(0.25f)
            setGravity(Gravity.BOTTOM)
            setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, panelH)
        }
        // 从底部升起动画
        box.translationY = panelH.toFloat()
        box.animate().translationY(0f).setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    /** 设置:配置地址改/保存/清空/历史。 */
    private fun showSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(Color.parseColor("#F2F2F2"), 22, this@MainActivity)
            setPadding(dp(20), dp(18), dp(20), dp(14))
        }
        box.addView(TextView(this).apply {
            text = "设置"; textSize = 20f; setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
        })
        box.addView(TextView(this).apply {
            text = "配置源地址 (tvbox.json)"; textSize = 13f
            setTextColor(Color.parseColor("#666666"))
            setPadding(0, dp(14), 0, dp(6))
        })
        val edit = EditText(this).apply {
            setText(configUrl); textSize = 14f
            hint = "输入配置源地址 (tvbox.json)"
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            setSingleLine(false)
            background = Ui.round(Color.WHITE, 14, this@MainActivity)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        box.addView(edit)
        val dlg = AlertDialog.Builder(this).setView(box).create()
        fun applyUrl(url: String) {
            val u = url.trim(); if (u.isEmpty()) return
            configUrl = u
            prefs().edit().putString("config_url", u).apply()
            addHistory(u)
            dlg.dismiss(); loadConfig()
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        btnRow.addView(Ui.chip(this, "保存并加载", true).apply {
            setOnClickListener { applyUrl(edit.text.toString()) }
        })
        btnRow.addView(Ui.chip(this, "清空接口").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                configUrl = ""
                prefs().edit().remove("config_url").apply()
                sites = JSONArray(); curSite = null; curKey = ""
                items.clear(); adapter.notifyDataSetChanged()
                catRow.removeAllViews()
                siteNameTv.text = Ui.t(this@MainActivity, "未设置接口")
                status.text = "请先填接口地址"
                dlg.dismiss(); showSetup()
            }
        })
        box.addView(btnRow)
        val hist = history()
        if (hist.length() > 0) {
            box.addView(TextView(this).apply {
                text = "配置历史(点选切换)"; textSize = 13f
                setTextColor(Color.parseColor("#666666"))
                setPadding(0, dp(18), 0, dp(8))
            })
            val scroll = ScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(-1, dp(220))
            }
            val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            scroll.addView(listBox); box.addView(scroll)
            fun renderHist() {
                listBox.removeAllViews()
                val h = history()
                for (i in 0 until h.length()) {
                    val url = h.optString(i)
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = GradientDrawable().apply {
                            setColor(Color.WHITE); cornerRadius = dp(20).toFloat()
                            setStroke(dp(1), Color.parseColor("#DDDDDD"))
                        }
                        setPadding(dp(16), dp(8), dp(8), dp(8))
                        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                            setMargins(0, 0, 0, dp(9)) }
                    }
                    row.addView(TextView(this).apply {
                        text = url; textSize = 13f; maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                        setTextColor(if (url == configUrl) Color.parseColor("#1565C0")
                                     else Color.parseColor("#333333"))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        setOnClickListener { applyUrl(url) }
                    })
                    row.addView(TextView(this).apply {
                        text = "🗑"; textSize = 17f
                        contentDescription = "删除这个接口"
                        setPadding(dp(10), dp(2), dp(10), dp(2))
                        setOnClickListener {
                            val nh = JSONArray()
                            val cur = history()
                            for (j in 0 until cur.length())
                                if (cur.optString(j) != url) nh.put(cur.optString(j))
                            prefs().edit().putString("config_history", nh.toString()).apply()
                            renderHist()
                        }
                    })
                    listBox.addView(row)
                }
            }
            renderHist()
        }
        dlg.show()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    /** 点左上角图标:历史接口切换弹窗,胶囊条点选切换、🗑删除。 */
    private fun showHistoryPicker() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(Color.parseColor("#F2F2F2"), 22, this@MainActivity)
            setPadding(dp(18), dp(16), dp(18), dp(12))
        }
        box.addView(TextView(this).apply {
            text = "历史接口"; textSize = 18f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(10))
        })
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(360))
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listBox); box.addView(scroll)
        val dlg = AlertDialog.Builder(this).setView(box).create()
        fun render() {
            listBox.removeAllViews()
            val h = history()
            if (h.length() == 0) {
                listBox.addView(TextView(this).apply {
                    text = "还没有历史接口,去设置里填一个吧"
                    textSize = 14f; gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#888888"))
                    setPadding(dp(10), dp(24), dp(10), dp(24))
                })
                return
            }
            for (i in 0 until h.length()) {
                val url = h.optString(i)
                val isCur = url == configUrl
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = GradientDrawable().apply {
                        setColor(Color.WHITE); cornerRadius = dp(20).toFloat()
                        setStroke(dp(1), Color.parseColor("#DDDDDD"))
                    }
                    setPadding(dp(16), dp(10), dp(8), dp(10))
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        setMargins(0, 0, 0, dp(9)) }
                }
                val nameBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                nameBox.addView(TextView(this).apply {
                    text = (if (isCur) "✓ " else "") +
                        SpiderManager.configDisplayName(this@MainActivity, url)
                    textSize = 15f; maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(if (isCur) Color.parseColor("#1565C0")
                                 else Color.parseColor("#222222"))
                    setTypeface(typeface, Typeface.BOLD)
                })
                nameBox.addView(TextView(this).apply {
                    text = url; textSize = 11f; maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    setTextColor(Color.parseColor("#888888"))
                })
                row.addView(nameBox.apply {
                    setOnClickListener {
                        configUrl = url
                        prefs().edit().putString("config_url", url).apply()
                        addHistory(url)
                        dlg.dismiss(); hideSetup(); loadConfig()
                    }
                })
                row.addView(TextView(this).apply {
                    text = "🗑"; textSize = 17f
                    contentDescription = "删除这个接口"
                    setPadding(dp(10), dp(2), dp(10), dp(2))
                    setOnClickListener {
                        val nh = JSONArray()
                        val cur = history()
                        for (j in 0 until cur.length())
                            if (cur.optString(j) != url) nh.put(cur.optString(j))
                        prefs().edit().putString("config_history", nh.toString()).apply()
                        render()
                    }
                })
                listBox.addView(row)
            }
        }
        render()
        dlg.show()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    private fun history(): JSONArray =
        try { JSONArray(prefs().getString("config_history", "[]")) }
        catch (e: Exception) { JSONArray() }

    private fun addHistory(url: String) {
        val old = history(); val out = JSONArray().put(url)
        for (i in 0 until old.length()) {
            val u = old.optString(i)
            if (u != url && out.length() < 10) out.put(u)
        }
        prefs().edit().putString("config_history", out.toString()).apply()
    }

    /** 进入搜索前保存当前页面(分类/列表/页码/滚动位置);已在搜索中则保留最初快照。 */
    private fun saveSearchSnapshot() {
        if (searching || searchSnapshot != null) return
        val firstChild = grid.getChildAt(0)
        searchSnapshot = SearchSnapshot(
            siteKey = curKey,
            items = ArrayList(items),
            tid = curTid,
            page = curPage,
            hasMore = hasMore,
            statusText = status.text.toString(),
            catIndex = curCatIndex,
            scrollPos = grid.firstVisiblePosition,
            scrollOffset = (firstChild?.top ?: 0) - grid.paddingTop
        )
    }

    /** 恢复搜索前页面;无快照返回 false。 */
    private fun restoreSearchSnapshot(): Boolean {
        val snap = searchSnapshot ?: return false
        searchSnapshot = null
        searchSeq++; loadSeq++ // 作废未完成的搜索/加载回调
        searching = false; loadingPage = false
        if (!bigManualGrid) bigSuppressed = false
        curTid = snap.tid; curPage = snap.page; hasMore = snap.hasMore
        curCatIndex = snap.catIndex
        items.clear(); items.addAll(snap.items)
        adapter.notifyDataSetChanged()
        status.text = snap.statusText
        highlightCat(snap.catIndex)
        updateMoreBtn(); updateFilterBtn()
        searchRow.visibility = View.GONE
        hideKeyboard()
        grid.post { if (!isDestroyed) grid.setSelectionFromTop(snap.scrollPos, snap.scrollOffset) }
        syncBigHome() // 搜索前在大图就无缝回大图,在网格就停网格
        return true
    }

    /** 左右滑切分类:点目标胶囊,复用其加载/高亮逻辑;边界/搜索中不动。 */
    private fun switchCategoryBySwipe(delta: Int, quiet: Boolean = false): Boolean {
        if (searching || catRow.childCount == 0) return false
        val cur = if (curCatIndex >= 0) curCatIndex else 0
        val target = cur + delta
        if (target !in 0 until catRow.childCount) {
            if (!quiet) Toast.makeText(this,
                if (delta > 0) "已经是最后一个分类" else "已经是第一个分类",
                Toast.LENGTH_SHORT).show()
            return false
        }
        catRow.getChildAt(target).performClick()
        return true
    }

    private fun highlightCat(idx: Int) {
        for (j in 0 until catRow.childCount) {
            val b = catRow.getChildAt(j) as? TextView ?: continue
            if (j == idx) {
                b.background = Ui.round(0xF2FFFFFF.toInt(), 22, this)
                b.setTextColor(Color.parseColor("#5E35B1"))
                b.setTypeface(b.typeface, Typeface.BOLD)
            } else {
                b.background = Ui.round(0xB3FFFFFF.toInt(), 22, this)
                b.setTextColor(Color.parseColor("#333333"))
                b.setTypeface(b.typeface, Typeface.NORMAL)
            }
        }
        // 胶囊同步滚动到可见区(左右滑切分类时跟上)
        if (idx in 0 until catRow.childCount && ::catScroll.isInitialized) {
            val child = catRow.getChildAt(idx)
            catScroll.post {
                val target = (child.left - dp(24)).coerceAtLeast(0)
                catScroll.smoothScrollTo(target, 0)
            }
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(searchEdit.windowToken, 0)
        searchEdit.clearFocus()
    }

    /** 返回键:搜索后先回搜索前页面;搜索框开着先收起;否则退出。 */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 独立搜索页面按返回:关搜索页回主页(主页列表没动过)
        if (::searchPage.isInitialized && searchPage.visibility == View.VISIBLE) {
            closeSearchPage(); return
        }
        // 影院模式固定:返回键不切回影视模式,直接退出;切回走底栏影视/个性设置模式切换
        if (::bigHome.isInitialized && bigHome.visibility == View.VISIBLE) {
            super.onBackPressed(); return
        }
        if (restoreSearchSnapshot()) return
        if (searchRow.visibility == View.VISIBLE) {
            searchRow.visibility = View.GONE
            hideKeyboard()
            if (!bigManualGrid) bigSuppressed = false; syncBigHome()
            return
        }
        super.onBackPressed()
    }

    override fun onRequestPermissionsResult(requestCode: Int,
            permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == QrScan.REQ_CAMERA)
            QrScan.onPermissionResult(grantResults.firstOrNull() ==
                android.content.pm.PackageManager.PERMISSION_GRANTED)
    }

    /** 打开独立搜索页面(结果边搜边显示,不混主页)。 */
    private fun openSearchPage(prefill: String = "", autoSearch: Boolean = false) {
        if (!::searchPage.isInitialized) return
        searchPage.open(prefill, autoSearch)
        updateFilterBtn() // 悬浮钮只在主页:进搜索页立刻藏
    }

    /** 关搜索页面回主页:停掉未完搜索,主页大图/网格原样恢复。 */
    private fun closeSearchPage() {
        searchSeq++ // 作废未完成的搜索回调
        uiHandler.removeCallbacksAndMessages(searchTimeoutToken)
        searching = false
        searchPage.close()
        if (!bigManualGrid) bigSuppressed = false
        syncBigHome() // 含 updateFilterBtn:回主页悬浮钮恢复显示
    }

    private fun doSearchFromBox() {
        val kw = searchEdit.text.toString().trim()
        openSearchPage(kw, autoSearch = kw.isNotEmpty())
    }

    private fun doLocalSearch(kw: String) {
        if (curKey.isEmpty()) { searchPage.finishLocal(kw, 0, "还没选源"); return }
        searching = true
        val seq = ++searchSeq
        searchPage.beginSearch(kw)
        SpiderManager.call(curKey, "searchContent", JSONArray().put(kw).put(false)) { result, err ->
            if (seq != searchSeq) return@call
            searching = false
            val list = result?.optJSONArray("list")
            if (list == null) {
                searchPage.finishLocal(kw, 0,
                    SpiderManager.resultError(result, err, "搜索返回为空")); return@call
            }
            val out = mutableListOf<JSONObject>()
            for (j in 0 until list.length()) list.optJSONObject(j)?.let { out.add(it) }
            searchPage.addResults(out)
            searchPage.finishLocal(kw, out.size, null)
        }
    }

    /**
     * 全局搜索:遍历接口全部 py/js/jar 站点 searchContent。
     * 最多 12 站并发(底层业务线程池并行,同站串行),逐站出结果先显示;
     * 单站 12 秒超时跳过(超时后其结果丢弃);quick=true 快速搜索少翻页。
     */
    private fun doGlobalSearch(kw: String) {
        val targets = mutableListOf<JSONObject>()
        val seen = mutableSetOf<String>()
        for (i in 0 until sites.length()) {
            val site = sites.optJSONObject(i) ?: continue
            val api = site.optString("api").substringBefore("?")
            if (!api.endsWith(".py") && !api.endsWith(".js") && !api.endsWith(".hjs") && !api.startsWith("csp_")) continue
            if (site.optInt("searchable", 1) == 0) continue
            val key = site.optString("key", "site$i")
            if (!seen.add(key)) continue
            targets.add(site)
        }
        // 当前站排最前,结果先出
        targets.sortByDescending { it.optString("key") == curKey }
        if (targets.isEmpty()) { doLocalSearch(kw); return }
        searching = true
        val seq = ++searchSeq
        // 上一轮搜索的超时/节流任务先清掉,不让它们拖着旧结果和页面
        uiHandler.removeCallbacksAndMessages(searchTimeoutToken)
        searchPage.beginSearch(kw) // 独立搜索页:清旧结果,边搜边出
        val total = targets.size
        var done = 0; var failed = 0; var inFlight = 0; var next = 0
        var lastNotify = 0L; var notifyPending = false
        fun notifyThrottled() {
            val now = System.currentTimeMillis()
            if (now - lastNotify > 400) {
                lastNotify = now; searchPage.notifyResults()
            } else if (!notifyPending) {
                notifyPending = true
                uiHandler.postDelayed(Runnable {
                    notifyPending = false
                    if (seq == searchSeq) {
                        lastNotify = System.currentTimeMillis()
                        searchPage.notifyResults()
                    }
                }, searchTimeoutToken, 420)
            }
        }
        fun progress() {
            if (seq != searchSeq) return
            if (done >= total) searching = false
            searchPage.setProgress(kw, done, total, searchPage.items.size, failed)
        }
        fun launch() {
            while (inFlight < 12 && next < total && seq == searchSeq) {
                val site = targets[next++]
                val key = site.optString("key", "site")
                val siteName = site.optString("name", key)
                val apiUrl = apiUrlOf(site); val ext = extOf(site)
                inFlight++
                var finished = false
                fun finish(list: JSONArray?) {
                    if (finished) return
                    finished = true; inFlight--; done++
                    if (seq != searchSeq) return
                    if (list == null) failed++
                    else {
                        val batch = mutableListOf<JSONObject>()
                        for (j in 0 until list.length()) {
                            val vod = list.optJSONObject(j) ?: continue
                            vod.put("_siteKey", key).put("_siteName", siteName)
                                .put("_apiUrl", apiUrl).put("_ext", ext)
                            batch.add(vod)
                        }
                        // 边搜边显示:进搜索页先精准过滤排序(同名优先、
                        // 去无关),界面刷新仍节流,进度条数是过滤后的
                        if (batch.isNotEmpty()) {
                            searchPage.addResults(batch, refreshUi = false)
                            notifyThrottled()
                        }
                    }
                    progress(); launch()
                }
                // 单站超时跳过;带标记,停搜/关页/销毁时整批清掉
                uiHandler.postDelayed(Runnable { finish(null) },
                    searchTimeoutToken, 12000)
                SpiderManager.loadSpider(this, key, apiUrl, ext) { err ->
                    if (finished) return@loadSpider
                    if (err != null) { finish(null); return@loadSpider }
                    SpiderManager.call(key, "searchContent",
                        JSONArray().put(kw).put(true)) { result, callErr ->
                        finish(result?.optJSONArray("list"))
                    }
                }
            }
        }
        progress(); launch()
    }

    private fun loadHome() {
        status.text = "正在加载分类…"
        val key = curKey
        // filter=true 才能拿到细分类 filters
        SpiderManager.call(key, "homeContent", JSONArray().put(true)) { result, err ->
            if (key != curKey) return@call
            if (err != null || result == null) {
                status.text = SpiderManager.friendlyError(err ?: SpiderManager.resultError(result, err, "分类返回为空"), siteNameTv.text.toString()); loadHomeVideo(); return@call
            }
            val classes = result.optJSONArray("class") ?: JSONArray()
            homeFilters = result.optJSONObject("filters")
            catRow.removeAllViews()
            // 大分类最前面加「推荐」页(homeVideoContent)
            catRow.addView(catCapsule(Ui.t(this, "推荐")) {
                curCatIndex = 0; highlightCat(0)
                loadHomeVideo()
            })
            var firstTid: String? = null
            for (i in 0 until classes.length()) {
                val c = classes.optJSONObject(i) ?: continue
                val tid = c.optString("type_id")
                if (firstTid == null) firstTid = tid
                catRow.addView(catCapsule(c.optString("type_name", tid)) {
                    curCatIndex = catRow.indexOfChild(it)
                    highlightCat(curCatIndex)
                    loadCategory(tid, 1, false)
                })
            }
            loadHomeVideo(firstTid)
        }
    }

    private fun loadHomeVideo(fallbackTid: String? = null) {
        searching = false; searchSnapshot = null; curTid = null
        updateFilterBtn()
        val key = curKey
        val seq = ++loadSeq // 连滑过推荐时,旧推荐结果别盖掉后面停住的分类
        SpiderManager.call(key, "homeVideoContent", JSONArray()) { result, err ->
            if (key != curKey || seq != loadSeq) return@call
            val list = result?.optJSONArray("list")
            if (list != null && list.length() > 0) {
                searching = false; searchSnapshot = null; loadSeq++
                curTid = null; curPage = 1; hasMore = false; curCatIndex = 0
                highlightCat(0)
                showList(list, false)
                status.text = "首页推荐"
                moreBtn.visibility = View.GONE
                updateFilterBtn()
            } else if (fallbackTid != null) {
                curCatIndex = 1; highlightCat(1)
                loadCategory(fallbackTid, 1, false)
            } else {
                curTid = null; updateFilterBtn()
                status.text = SpiderManager.friendlyError(err ?: SpiderManager.resultError(result, err, "推荐返回为空"), siteNameTv.text.toString())
            }
        }
    }

    /** 下拉刷新:清列表缓存,重拉当前分类第一页或首页推荐。 */
    private fun refreshCurrent() {
        if (curKey.isEmpty() || searching) return
        SpiderManager.clearListCache()
        status.text = "正在刷新…"
        val tid = curTid
        if (tid != null) loadCategory(tid, 1, false) else loadHomeVideo()
    }

    /** 滑动到底/点按钮加载下一页:防重复,到底提示。 */
    private fun loadMore() {
        if (searching || loadingPage || !hasMore || curTid == null) return
        loadCategory(curTid, curPage + 1, true)
    }

    private fun updateMoreBtn() {
        when {
            loadingPage && hasMore -> {
                moreBtn.text = "加载中…"; moreBtn.isEnabled = false
                moreBtn.visibility = View.VISIBLE
            }
            hasMore -> {
                moreBtn.text = "加载下一页"; moreBtn.isEnabled = true
                moreBtn.visibility = View.VISIBLE
            }
            items.isNotEmpty() && !searching && curTid != null -> {
                moreBtn.text = "— 到底了 —"; moreBtn.isEnabled = false
                moreBtn.visibility = View.VISIBLE
            }
            else -> moreBtn.visibility = View.GONE
        }
    }

    private fun loadCategory(tid: String?, page: Int, append: Boolean) {
        if (tid == null || (append && loadingPage)) return
        val seq = ++loadSeq; searchSeq++ // 打断未完成的全局搜索
        searching = false; curTid = tid
        if (!append) searchSnapshot = null // 主动进分类,搜索快照作废
        if (!append) { hasMore = true; curPage = page }
        loadingPage = true
        status.text = if (append) "正在加载第 $page 页…" else "正在加载第 $page 页…"
        updateMoreBtn()
        updateFilterBtn()
        val key = curKey
        val extend = JSONObject()
        selectedFilters[tid]?.forEach { (k, v) -> if (v.isNotEmpty()) extend.put(k, v) }
        val args = JSONArray().put(tid).put(page.toString())
            .put(filterGroupsFor(tid).isNotEmpty()).put(extend)
        SpiderManager.call(key, "categoryContent", args) { result, err ->
            if (seq != loadSeq || key != curKey) return@call
            loadingPage = false
            // 有些源在 categoryContent 里返回 filters
            val rf = result?.opt("filters")
            when (rf) {
                is JSONArray -> if (rf.length() > 0) catFilters[tid] = rf
                is JSONObject -> rf.optJSONArray(tid)?.let {
                    if (it.length() > 0) catFilters[tid] = it }
            }
            updateFilterBtn()
            val list = result?.optJSONArray("list")
            if (list == null) {
                status.text = SpiderManager.friendlyError(err ?: SpiderManager.resultError(result, err, "列表返回为空"), siteNameTv.text.toString())
                updateMoreBtn(); return@call
            }
            if (list.length() == 0) {
                hasMore = false
                if (!append) showList(list, false)
                status.text = if (items.isEmpty()) "这一类是空的"
                              else "到底了 · 共 ${items.size} 条"
                updateMoreBtn(); return@call
            }
            curPage = page
            showList(list, append)
            val pageCount = result.optInt("pagecount", 0)
            hasMore = pageCount <= 0 || page < pageCount
            status.text = if (hasMore) "第 $page 页 · 共 ${items.size} 条"
                          else "到底了 · 共 ${items.size} 条"
            updateMoreBtn()
        }
    }

    private fun catCapsule(name: String, act: (View) -> Unit): TextView =
        TextView(this).apply {
            text = name; textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#333333"))
            background = Ui.round(0xB3FFFFFF.toInt(), 22, this@MainActivity)
            setPadding(dp(20), dp(8), dp(20), dp(8))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, dp(8), 0) }
            setOnClickListener { act(this) }
        }

    /** 当前分类的细分类筛选组(home filters 优先,其次 category 返回的)。 */
    private fun filterGroupsFor(tid: String?): List<JSONObject> {
        if (tid == null) return emptyList()
        val arr = homeFilters?.optJSONArray(tid) ?: catFilters[tid] ?: return emptyList()
        val out = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) {
            val g = arr.optJSONObject(i) ?: continue
            if (g.optJSONArray("value")?.length()?.let { it > 0 } == true) out.add(g)
        }
        return out
    }

    /** 悬浮钮按滑动方向(爸爸2027-01-02定):上滑=筛选漏斗,下滑=🔗链接入口,
        停稳保持刚才方向的样子不乱变;滑回最顶部/切分类新列表=链接(好进去);
        没筛选的分类一直是链接。 */
    private fun setFabByDirection(up: Boolean) {
        if (!::filterBtn.isInitialized) return
        val hasFilter = curTid != null && filterGroupsFor(curTid).isNotEmpty()
        val link = !up || !hasFilter
        if (link != fabLinkMode) setFabLinkMode(link)
    }

    private fun syncFabAtTop() {
        if (!::filterBtn.isInitialized || !::grid.isInitialized) return
        val firstChildTop = grid.getChildAt(0)?.top ?: grid.paddingTop
        val atTop = grid.firstVisiblePosition == 0 &&
            firstChildTop >= grid.paddingTop - 2
        val hasFilter = curTid != null && filterGroupsFor(curTid).isNotEmpty()
        if ((atTop || !hasFilter) && !fabLinkMode) setFabLinkMode(true)
    }

    private fun setFabLinkMode(link: Boolean) {
        fabLinkMode = link
        if (!::linkIcon.isInitialized) return
        linkIcon.visibility = if (link) View.VISIBLE else View.GONE
        funnelIcon.visibility = if (link) View.GONE else View.VISIBLE
        filterBtn.contentDescription = if (link) "打开链接" else "筛选"
        updateFilterBtn()
    }

    private fun updateFilterBtn() {
        if (!::filterBtn.isInitialized) return
        // 悬浮钮只在主页显示(网格/影院都算主页):上滑漏斗/下滑链接
        // (无筛选时一直是链接)。搜索页是盖在主页上的层,悬浮钮带
        // elevation 会浮到搜索页上面(爸爸截图),所以搜索页开着必藏;
        // 空壳填接口页也不是主页,同样藏。详情/设置/直播是别的页面,
        // 本来就看不到这个钮。关搜索页回主页由 closeSearchPage 恢复。
        val hasFilter = curTid != null && filterGroupsFor(curTid).isNotEmpty()
        if (!hasFilter && !fabLinkMode) fabLinkMode = true
        val show = !(::searchPage.isInitialized &&
                searchPage.visibility == View.VISIBLE) &&
            setupBox?.visibility != View.VISIBLE
        filterBtn.visibility = if (show) View.VISIBLE else View.GONE
        if (::linkIcon.isInitialized) {
            linkIcon.visibility = if (fabLinkMode) View.VISIBLE else View.GONE
            funnelIcon.visibility = if (fabLinkMode) View.GONE else View.VISIBLE
        }
        val n = curTid?.let { selectedFilters[it]?.values?.count { v -> v.isNotEmpty() } } ?: 0
        if (filterBadge.text.toString() != n.toString())
            filterBadge.text = n.toString() // 同值不重设,滚动中少一次重绘
        filterBadge.visibility = if (show && !fabLinkMode && n > 0) View.VISIBLE else View.GONE
        filterBadge.importantForAccessibility =
            View.IMPORTANT_FOR_ACCESSIBILITY_NO
        filterBtn.contentDescription = when {
            fabLinkMode -> "打开链接"
            n > 0 -> "筛选,已选 $n 项"
            else -> "筛选"
        }
    }

    /** 单个链接入口:粘贴后自动分辨 视频直链播放/网页嗅探/接口加载。 */
    private fun showLinkDialog() {
        val clip = (getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
            ?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
        val edit = EditText(this).apply {
            hint = "粘贴单个链接(视频/网页/接口都行)"; textSize = 14f
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 12, this@MainActivity)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = 0; minimumHeight = 0
            if (clip.contains("http")) setText(clip.trim())
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, dp(12), 0, 0) }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(Color.WHITE, 22, this@MainActivity)
            setPadding(dp(20), dp(18), dp(20), dp(14))
            addView(TextView(this@MainActivity).apply {
                text = "🔗 打开链接"; textSize = 18f
                setTextColor(Color.parseColor("#222222"))
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(edit)
        }
        val dlg = AlertDialog.Builder(this).setView(box).create()
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
            // 扫码按钮(爸爸选的位置:链接入口弹窗里),扫到链接直接播/加载
            addView(Ui.chip(this@MainActivity, "📷 扫码").apply {
                contentDescription = "扫二维码"
                setOnClickListener {
                    QrScan.show(this@MainActivity) { text ->
                        val url = Regex("https?://[^\\s\"'<>]+").find(text)?.value
                            ?.trimEnd(')', ']', '}', ',', '。', '，') ?: ""
                        if (url.isNotEmpty()) { dlg.dismiss(); openSingleLink(url) }
                        else {
                            edit.setText(text)
                            Toast.makeText(this@MainActivity,
                                "扫到的不是链接,已填进输入框",
                                Toast.LENGTH_LONG).show()
                        }
                    }
                } })
            addView(View(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
            addView(Ui.chip(this@MainActivity, "取消").apply {
                setOnClickListener { dlg.dismiss() } })
            addView(Ui.chip(this@MainActivity, "打开", true).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    setMargins(dp(10), 0, 0, 0) }
                setOnClickListener {
                    val raw = edit.text.toString().trim()
                    val url = Regex("https?://[^\\s\"'<>]+").find(raw)?.value
                        ?.trimEnd(')', ']', '}', ',', '。', '，') ?: ""
                    if (url.isEmpty()) {
                        Toast.makeText(this@MainActivity, "没找到链接,粘贴后再点打开",
                            Toast.LENGTH_SHORT).show(); return@setOnClickListener
                    }
                    dlg.dismiss(); openSingleLink(url)
                } })
        }
        box.addView(btnRow)
        dlg.show()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    private fun playLink(url: String, header: String = "{}") {
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra("url", url); putExtra("header", header)
            putExtra("title", "链接播放"); putExtra("siteName", "链接")
        })
    }

    private fun openSingleLink(url: String) {
        if (Sniffer.isMedia(url)) { playLink(url); return } // 视频直链直接播
        val low = url.lowercase().substringBefore("?").substringBefore("#")
        val looksConfig = low.endsWith(".json") || low.endsWith(".hawk") ||
            low.contains("tvbox") || low.contains("/config")
        if (looksConfig) { loadLinkAsConfig(url); return }
        // 不确定:先探一下是不是接口(JSON/加密配置),不是就当网页嗅探
        Toast.makeText(this, "正在打开链接…", Toast.LENGTH_SHORT).show()
        thread {
            var isConfig = false
            try {
                val bytes = SpiderManager.httpGetBytes(url, 8000)
                if (bytes.size < 8 * 1024 * 1024) {
                    val cfg = SpiderManager.parseConfig(bytes)
                    isConfig = (cfg.optJSONArray("sites")?.length() ?: 0) > 0 ||
                        (cfg.optJSONArray("lives")?.length() ?: 0) > 0
                }
            } catch (e: Exception) { }
            runOnUiThread {
                if (isConfig) loadLinkAsConfig(url)
                else {
                    Toast.makeText(this, "网页链接,正在嗅探视频…", Toast.LENGTH_SHORT).show()
                    Sniffer.sniff(this, url, "{}") { u, header, err ->
                        if (!u.isNullOrEmpty()) playLink(u, header)
                        else Toast.makeText(this,
                            "这个链接没嗅到视频" + (err?.let { ":$it" } ?: ""),
                            Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun loadLinkAsConfig(url: String) {
        configUrl = url
        prefs().edit().putString("config_url", url).apply()
        addHistory(url); hideSetup(); loadConfig()
        Toast.makeText(this, "接口链接,正在加载", Toast.LENGTH_SHORT).show()
    }

    /** 细分类筛选面板:各组横排选项,确定后带 filter 参数刷新当前分类。 */
    private fun showFilterPanel() {
        val tid = curTid ?: return
        val groups = filterGroupsFor(tid)
        if (groups.isEmpty()) return
        val draft = HashMap(selectedFilters[tid] ?: emptyMap())
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(Color.parseColor("#F2F2F2"), 22, this@MainActivity)
            setPadding(dp(18), dp(16), dp(18), dp(12))
        }
        box.addView(TextView(this).apply {
            text = "筛选"; textSize = 18f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
        })
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(420))
            setPadding(0, dp(8), 0, 0)
        }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listBox); box.addView(scroll)
        val dlg = AlertDialog.Builder(this).setView(box).create()
        fun render() {
            listBox.removeAllViews()
            for (g in groups) {
                val gKey = g.optString("key")
                val gName = g.optString("name", gKey)
                listBox.addView(TextView(this).apply {
                    text = gName; textSize = 14f
                    setTextColor(Color.parseColor("#666666"))
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(0, dp(12), 0, dp(6))
                })
                val rowScroll = HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                }
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                rowScroll.addView(row); listBox.addView(rowScroll)
                val values = g.optJSONArray("value") ?: JSONArray()
                for (i in 0 until values.length()) {
                    val item = values.opt(i)
                    val n: String; val v: String
                    if (item is JSONObject) {
                        n = item.optString("n", item.optString("name", item.optString("v")))
                        v = item.optString("v", item.optString("value", ""))
                    } else { n = item?.toString() ?: ""; v = n }
                    val selected = (draft[gKey] ?: "") == v
                    row.addView(TextView(this).apply {
                        text = n; textSize = 14f; gravity = Gravity.CENTER
                        setTextColor(if (selected) Color.WHITE else Color.parseColor("#333333"))
                        background = GradientDrawable().apply {
                            setColor(if (selected) Ui.BG_DARK else Color.WHITE)
                            cornerRadius = dp(18).toFloat()
                            setStroke(dp(1), Color.parseColor("#DDDDDD"))
                        }
                        setPadding(dp(16), dp(7), dp(16), dp(7))
                        layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                            setMargins(0, 0, dp(8), 0) }
                        setOnClickListener { draft[gKey] = v; render() }
                    })
                }
            }
        }
        render()
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(14), 0, 0)
        }
        btnRow.addView(Ui.chip(this, "重置").apply {
            setOnClickListener { draft.clear(); render() }
        })
        btnRow.addView(Ui.chip(this, "确定", true).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                val cleaned = draft.filterValues { it.isNotEmpty() }
                if (cleaned.isEmpty()) selectedFilters.remove(tid)
                else selectedFilters[tid] = cleaned.toMutableMap()
                dlg.dismiss()
                loadCategory(tid, 1, false)
            }
        })
        box.addView(btnRow)
        dlg.show()
        dlg.window?.setBackgroundDrawableResource(android.R.color.transparent)
    }

    /** 漏斗图标(代码绘制,避免 emoji 字形缺失)。 */
    inner class FunnelView(ctx: android.content.Context) : View(ctx) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4A3F78"); style = android.graphics.Paint.Style.FILL
        }
        override fun onDraw(canvas: android.graphics.Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val path = android.graphics.Path().apply {
                moveTo(w * 0.08f, h * 0.12f)
                lineTo(w * 0.92f, h * 0.12f)
                lineTo(w * 0.60f, h * 0.55f)
                lineTo(w * 0.60f, h * 0.92f)
                lineTo(w * 0.40f, h * 0.92f)
                lineTo(w * 0.40f, h * 0.55f)
                close()
            }
            canvas.drawPath(path, paint)
        }
    }

    /** 滑动中攒下的分页追加,停稳/回主页时补通知网格(只补新页,不动已显示的)。 */
    private fun flushPendingAppend() {
        if (pendingAppendAdded <= 0 || !::adapter.isInitialized) return
        val old = pendingAppendOld.coerceAtLeast(0)
        val added = pendingAppendAdded
        pendingAppendOld = -1; pendingAppendAdded = 0
        adapter.notifyAppended(old, added)
    }

    private fun showList(list: JSONArray, append: Boolean) {
        val oldSize = items.size
        if (!append) {
            items.clear()
            pendingAppendOld = -1; pendingAppendAdded = 0 // 新列表盖掉旧账
        }
        val pics = mutableListOf<String>()
        var added = 0
        for (i in 0 until list.length()) list.optJSONObject(i)?.let {
            items.add(it); pics.add(it.optString("vod_pic")); added++ }
        when {
            append && added == 0 -> Unit // 空页:什么都不用动,位置原样
            append && gridScrolling -> {
                // 飞滑/拖动中不整表重排打断惯性:先记账,停稳 flushPendingAppend 补上。
                // 数据已进 items,影院页照常增量追加,不等网格。
                if (pendingAppendOld < 0) pendingAppendOld = oldSize
                pendingAppendAdded += added
                syncBigHome()
            }
            append -> adapter.notifyAppended(oldSize, added)
            else -> adapter.notifyDataSetChanged()
        }
        if (!append) { lastPrefetchAt = -1; grid.post { if (!isDestroyed) { grid.setSelection(0); if (!fabLinkMode) setFabLinkMode(true) } } } // 切小分类/新列表回到顶部,悬浮钮变回链接
        // 前几屏海报提前拉进缓存,档位和格子一致免得滑到还要重解
        // (预取走低优先级池;飞滑时可见格的下载/解码由 ImageLoader.deferLoads 拦着)
        val cols = adapter.colsCached()
        val cellW = (resources.displayMetrics.widthPixels -
            dp(24) - dp(12) * (cols - 1)) / cols
        ImageLoader.prefetch(pics, ImageLoader.cellTargetW(cellW))
    }

    inner class VodAdapter : BaseAdapter() {
        // 列数/格宽只在列表变化时算一次:以前每格绑定都读设置+重算,滑动时白费主线程
        private var cachedCols = 0
        private var cachedColW = 0
        fun colsCached(): Int {
            if (cachedCols == 0) refreshDims()
            return cachedCols
        }
        private fun refreshDims() {
            cachedCols = posterColumns()
            cachedColW = (resources.displayMetrics.widthPixels -
                dp(24) - dp(12) * (cachedCols - 1)) / cachedCols
        }
        private val palette = intArrayOf(
            Color.parseColor("#66BB6A"), Color.parseColor("#FFEE58"),
            Color.parseColor("#5C6BC0"), Color.parseColor("#8D6E63"),
            Color.parseColor("#29B6F6"), Color.parseColor("#AB47BC"),
            Color.parseColor("#FFA726"), Color.parseColor("#26A69A"))
        override fun notifyDataSetChanged() {
            // 整表刷新只留给换源/换分类/搜索恢复/清清晰度这类真换列表的场合
            pendingAppendOld = -1; pendingAppendAdded = 0
            refreshDims()
            super.notifyDataSetChanged()
            syncBigHome() // 列表一变大图主页跟着变(换分类/搜索恢复)
        }

        /**
         * 分页追加专用:只多了尾巴上 [added] 条,前面一条没动。
         * GridView/BaseAdapter 没有局部插入通知,只能用 notifyDataSetChanged
         * 告诉它总数变了;但先记下首个可见位+偏移,排版后若位置漂了就恢复,
         * 已显示的格子靠 getView 的 bindKey 不重设文字、同图不重解,
         * 效果等同只追加新格,不丢位置、不整屏闪。真局部通知要换 RecyclerView。
         */
        fun notifyAppended(oldSize: Int, added: Int) {
            if (added <= 0) return
            refreshDims()
            val first = if (::grid.isInitialized) grid.firstVisiblePosition else 0
            val offset = if (::grid.isInitialized)
                (grid.getChildAt(0)?.top ?: grid.paddingTop) - grid.paddingTop
            else 0
            super.notifyDataSetChanged()
            if (oldSize > 0 && ::grid.isInitialized) {
                grid.post {
                    // 排版后位置漂了才拉回;还在滑动就不抢手势
                    if (gridScrolling || first !in items.indices) return@post
                    val nowOffset = (grid.getChildAt(0)?.top
                        ?: grid.paddingTop) - grid.paddingTop
                    if (grid.firstVisiblePosition != first ||
                        kotlin.math.abs(nowOffset - offset) > 2)
                        grid.setSelectionFromTop(first, offset)
                }
            }
            syncBigHome() // 影院页增量追加新格,停在滑到的那张
        }
        override fun getCount() = items.size
        override fun getItem(pos: Int) = items[pos]
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            // 卡片照爸爸截图:海报在上,剧名在海报下面单独一行(不再压图),
            // 长剧名横滚跑马灯看全名,短名居中;备注小字条压海报底保留。
            if (cachedCols == 0) refreshDims()
            val cols = cachedCols
            val colW = cachedColW
            val posterH = colW * 4 / 3
            // 剧名字号是 sp,条高跟着系统字号涨,大字不被裁(正常字号还是27dp)
            val fontRatio = resources.displayMetrics.scaledDensity /
                resources.displayMetrics.density
            val nameH = (dp(27) * fontRatio).toInt()
                .coerceIn(dp(27), dp(42))
            val cell: LinearLayout
            val poster: FrameLayout
            val iv: ImageView
            val initial: TextView
            val remarksBar: TextView
            val nameBar: TextView
            if (convertView is LinearLayout && convertView.childCount == 2) {
                cell = convertView
                poster = cell.getChildAt(0) as FrameLayout
                initial = poster.getChildAt(0) as TextView
                iv = poster.getChildAt(1) as ImageView
                remarksBar = poster.getChildAt(2) as TextView
                nameBar = cell.getChildAt(1) as TextView
            } else {
                cell = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = Ui.round(0x59000000, 14, this@MainActivity)
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) {
                            o.setRoundRect(0, 0, v.width, v.height, dp(14).toFloat())
                        }
                    }
                }
                poster = FrameLayout(this@MainActivity).apply {
                    // 读屏说明挂在整格上,海报/占位字/备注不再逐个念
                    importantForAccessibility =
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
                initial = TextView(this@MainActivity).apply {
                    gravity = Gravity.CENTER; textSize = 44f
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, Typeface.BOLD)
                    layoutParams = FrameLayout.LayoutParams(-1, -1)
                }
                iv = ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(-1, -1)
                }
                // 备注(集数/年份等)小字条:照截图压海报左下,浅紫底深紫字
                remarksBar = TextView(this@MainActivity).apply {
                    maxLines = 1; textSize = 11f
                    setTextColor(Color.parseColor("#4527A0"))
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    background = GradientDrawable().apply {
                        setColor(0xD9C5CAE9.toInt())
                        cornerRadii = floatArrayOf(0f, 0f,
                            dp(8).toFloat(), dp(8).toFloat(), 0f, 0f, 0f, 0f)
                    }
                    setPadding(dp(8), dp(2), dp(8), dp(2))
                    layoutParams = FrameLayout.LayoutParams(
                        -2, -2, Gravity.BOTTOM or Gravity.LEFT)
                }
                poster.addView(initial); poster.addView(iv); poster.addView(remarksBar)
                nameBar = TextView(this@MainActivity).apply {
                    setTextColor(Color.WHITE)
                    setPadding(dp(8), 0, dp(8), 0)
                    includeFontPadding = false
                    importantForAccessibility =
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                cell.addView(poster); cell.addView(nameBar)
            }
            // 列数设置(小4/中3/大2)联动:卡高随列宽走,回收格也按新尺寸重排
            val totalH = posterH + nameH
            val lp = cell.layoutParams as? AbsListView.LayoutParams
            if (lp == null || lp.height != totalH)
                cell.layoutParams = AbsListView.LayoutParams(-1, totalH)
            val plp = poster.layoutParams as? LinearLayout.LayoutParams
            if (plp == null || plp.height != posterH)
                poster.layoutParams = LinearLayout.LayoutParams(-1, posterH)
            val nlp = nameBar.layoutParams as? LinearLayout.LayoutParams
            if (nlp == null || nlp.height != nameH)
                nameBar.layoutParams = LinearLayout.LayoutParams(-1, nameH)
            val remarksMaxW = (colW * 0.88f).toInt()
            if (remarksBar.maxWidth != remarksMaxW)
                remarksBar.maxWidth = remarksMaxW // 同值不重设,免得白触发重排
            val vod = items[pos]
            val name = vod.optString("vod_name")
            val remarks = vod.optString("vod_remarks")
            val pic = vod.optString("vod_pic")
            val siteTag = vod.optString("_siteName")
            // 同一格内容没变(停稳重绑/分页追加后重绑/回收到同一条):
            // 文字备注全不重设,只切跑马灯开关+补海报(飞滑延后的那张),
            // 免得整屏重绘闪一下、跑马灯从头滚。滑动状态不进 bindKey,
            // 不然一滑一停每格都当新内容重设一遍。
            val bindKey = "$cols|$siteTag|$name|$remarks|$pic"
            if (cell.tag != bindKey) {
                cell.tag = bindKey
                cell.contentDescription = listOf(siteTag, name, remarks)
                    .filter { it.isNotEmpty() }.joinToString(",")
                val first = name.trim().take(1).ifEmpty { "影" }
                if (initial.text.toString() != first) initial.text = first
                initial.textSize = when (cols) { 2 -> 56f; 4 -> 34f; else -> 44f }
                initial.setBackgroundColor(palette[abs(name.hashCode()) % palette.size])
                if (remarksBar.text.toString() != remarks) remarksBar.text = remarks
                val rv = if (remarks.isEmpty()) View.GONE else View.VISIBLE
                if (remarksBar.visibility != rv) remarksBar.visibility = rv
                nameBar.textSize = when (cols) { 2 -> 15f; 4 -> 12f; else -> 13.5f }
                // 跑马灯:停稳才滚。十几格同时跑马灯每帧重绘是滑动发卡大头,
                // 滑动中先静止显示,停稳重绑自动恢复滚动,长名照样看全。
                Ui.setNameMarquee(nameBar,
                    (if (siteTag.isNotEmpty()) "【$siteTag】" else "") + name, colW,
                    animate = !gridScrolling)
            } else {
                // 内容没变:只按滑动状态切跑马灯,不重设文字/字号/底色
                val wantMarquee = !gridScrolling &&
                    nameBar.ellipsize == android.text.TextUtils.TruncateAt.MARQUEE
                if (nameBar.isSelected != wantMarquee)
                    nameBar.isSelected = wantMarquee
            }
            // 同图已显示时 ImageLoader 直接返回不重解;飞滑中 deferLoads
            // 拦下载/解码,旧图顶着,停稳重绑再补(核对已有,保持不动)。
            val shown = ImageLoader.load(iv, pic) { ok ->
                initial.visibility = if (ok) View.INVISIBLE else View.VISIBLE
            }
            // 已同步上图、或旧图还顶着(新图加载中):占位字藏起来不闪;
            // 一张图都没有才露占位字。
            initial.visibility =
                if (shown || iv.drawable != null) View.INVISIBLE else View.VISIBLE
            return cell
        }
        private fun abs(v: Int) = if (v < 0) -v else v
    }
}
