package com.zaier.shell

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import org.json.JSONObject

/**
 * 独立搜索页面:← 返回 | 关键字 | ⌂ 主页 | 搜索按钮(点搜索才搜,不边打边搜);
 * 没搜时只显热搜胶囊,历史收进「记录」点开才出(再次打开清上次结果);
 * 搜索结果页:左列源筛选(全部+各站带条数),右列卡片(海报+标题+来源),
 * 一边搜一边流式显示,顶部进度条;返回键/←/⌂ 回主页,主页列表不动。
 */
class SearchPageView(ctx: Context, private val cb: Callbacks) : LinearLayout(ctx) {
    interface Callbacks {
        fun onBack()
        fun onHome()
        fun onVoice(ai: Boolean)
        fun onSearch(kw: String, global: Boolean)
        fun onStop()
        fun onOpen(vod: JSONObject)
    }

    private fun dp(v: Int) = Ui.dp(context, v)
    private val handler = Handler(Looper.getMainLooper())
    val items = mutableListOf<JSONObject>() // 显示的(过滤排序后)
    private val rawItems = mutableListOf<JSONObject>() // 原始结果:切精准/模糊重算用
    private var precise = true // 精准搜索(默认)/模糊搜索,记住选择
    private var filtered: List<JSONObject> = emptyList()
    private var filterSite: String? = null // null=全部
    private lateinit var adapter: SearchAdapter
    private lateinit var edit: EditText
    private lateinit var scopeBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var statusTv: TextView
    private lateinit var siteCountTv: TextView // 已搜站数数字(爸爸要数字显示)
    private lateinit var progress: ProgressBar
    private lateinit var idleScroll: ScrollView
    private lateinit var idleBox: LinearLayout
    private lateinit var resultRow: LinearLayout
    private lateinit var filterScroll: ScrollView
    private lateinit var filterBox: LinearLayout
    private lateinit var list: ListView
    private lateinit var emptyTv: TextView
    private val filterViews = LinkedHashMap<String, TextView>() // ""=全部
    var global = true
        private set
    private var lastSubmittedKw = "" // 已点搜索搜过的词:切全局/本源只重搜它
    private var searchingNow = false
    private var curKw = "" // 本轮关键词:结果按它排精准度/去无关
    private var showingHistory = false // 记录视图开着:只显历史,不显热搜


    init {
        precise = prefs().getBoolean("search_precise", true)
        orientation = VERTICAL
        Ui.applyBackground(context, this)
        isClickable = true // 吃掉触摸,不穿透到主页
        setPadding(dp(14), dp(24), dp(14), dp(8)) // 搜索框下拉一点,不贴顶

        // 顶栏:← 返回 | 关键字 | ⌂ 主页 | 搜索按钮
        val top = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(context).apply {
            text = "←"; textSize = 26f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER; includeFontPadding = false
            layoutParams = LayoutParams(dp(42), dp(46))
            setOnClickListener { cb.onBack() }
        })
        edit = EditText(context).apply {
            hint = Ui.t(context, "关键字..."); setSingleLine(true); textSize = 20f
            setTextColor(Color.WHITE); setHintTextColor(0xB3FFFFFF.toInt())
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(6), dp(8), dp(6), dp(8))
            layoutParams = LayoutParams(0, -2, 1f)
            // 爸爸定版:不边打边搜,输入完点搜索(键盘搜索键/搜索按钮)才搜
            setOnEditorActionListener { _, _, _ -> submit(); true }
        }
        top.addView(edit)
        top.addView(TextView(context).apply {
            text = "⌂"; textSize = 26f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER; includeFontPadding = false
            layoutParams = LayoutParams(dp(42), dp(46))
            setOnClickListener { cb.onHome() }
        })
        // 崽搜Ai搜原位置改搜索记录入口(爸爸定版):点开看记录,
        // 点一条记录直接搜;再点一次回结果。搜索按钮挪到下面进度行右端。
        top.addView(Ui.chip(context, "搜索记录").apply {
            textSize = 13f // 爸爸:改叫搜索记录,字缩小一点
            setPadding(dp(12), dp(7), dp(12), dp(7))
            layoutParams = LayoutParams(-2, -2)
            contentDescription = "搜索记录"
            setOnClickListener { toggleHistory() }
        })
        addView(top)

        // 进度行:状态文案 + 全局/本源 + 停止钮
        val progRow = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(0), dp(2))
        }
        statusTv = TextView(context).apply {
            text = Ui.t(context, "输入片名,点搜索"); textSize = 13f
            setTextColor(0xE6FFFFFF.toInt()); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, -2, 1f)
        }
        progRow.addView(statusTv)
        siteCountTv = TextView(context).apply {
            text = ""; textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            background = Ui.round(0x55000000, 10, context)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LayoutParams(-2, -2).apply { setMargins(dp(6), 0, 0, 0) }
            visibility = GONE
        }
        progRow.addView(siteCountTv)
        progRow.addView(Ui.chip(context, if (precise) "精准" else "模糊", precise).apply {
            textSize = 13f; setPadding(dp(12), dp(5), dp(12), dp(5))
            layoutParams = LayoutParams(-2, -2).apply { setMargins(dp(6), 0, 0, 0) }
            contentDescription = "精准搜索或模糊搜索"
            setOnClickListener {
                precise = !precise
                prefs().edit().putBoolean("search_precise", precise).apply()
                text = Ui.t(context, if (precise) "精准" else "模糊")
                background = Ui.round(
                    if (precise) Ui.ACCENT else Ui.BTN, 10, context)
                setTextColor(if (precise) Ui.BG_DARK else Ui.BTN_TEXT)
                // 已有结果立刻按新模式重算,不用重搜
                pruneAndSort(); refreshFiltered(); updateFilters()
                adapter.notifyDataSetChanged()
            }
        })
        scopeBtn = Ui.chip(context, "全局", true).apply {
            textSize = 13f; setPadding(dp(12), dp(5), dp(12), dp(5))
            layoutParams = LayoutParams(-2, -2).apply { setMargins(dp(6), 0, 0, 0) }
            setOnClickListener {
                global = !global
                text = Ui.t(context, if (global) "全局" else "本源")
                // 切范围只重搜已点搜索搜过的词;刚打还没点搜索的不偷跑
                if (edit.text.toString().trim() == lastSubmittedKw &&
                    lastSubmittedKw.isNotEmpty()) submit()
            }
        }
        progRow.addView(scopeBtn)
        stopBtn = Ui.chip(context, "停止").apply {
            textSize = 13f; setPadding(dp(12), dp(5), dp(12), dp(5))
            visibility = GONE
            layoutParams = LayoutParams(-2, -2).apply { setMargins(dp(6), 0, 0, 0) }
            setOnClickListener { cb.onStop() }
        }
        progRow.addView(stopBtn)
        // 普通搜索按钮:输入完点它才搜,按全局/本源开关范围
        progRow.addView(Ui.chip(context, "搜索", true).apply {
            textSize = 13f // 爸爸:精准/全局/搜索三按钮字一样大,搜索别大
            setPadding(dp(14), dp(5), dp(14), dp(5))
            layoutParams = LayoutParams(-2, -2).apply { setMargins(dp(6), 0, 0, 0) }
            contentDescription = "搜索"
            setOnClickListener { submit() }
        })
        addView(progRow)
        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0; visibility = GONE
            layoutParams = LayoutParams(-1, dp(4)).apply { setMargins(dp(4), dp(2), dp(4), dp(4)) }
        }
        addView(progress)

        // 没搜时:历史胶囊 + 热搜胶囊(可滚动)
        idleBox = LinearLayout(context).apply { orientation = VERTICAL }
        idleScroll = ScrollView(context).apply {
            isFillViewport = true
            layoutParams = LayoutParams(-1, 0, 1f)
            addView(idleBox)
        }
        addView(idleScroll)

        // 结果页:左列源筛选 | 右列卡片列表
        resultRow = LinearLayout(context).apply {
            orientation = HORIZONTAL; visibility = GONE
            layoutParams = LayoutParams(-1, 0, 1f)
        }
        filterBox = LinearLayout(context).apply { orientation = VERTICAL }
        filterScroll = ScrollView(context).apply {
            layoutParams = LayoutParams(dp(92), -1)
            setPadding(0, dp(4), dp(6), dp(4))
            addView(filterBox)
        }
        resultRow.addView(filterScroll)
        list = ListView(context).apply {
            divider = null; dividerHeight = dp(10)
            setPadding(dp(2), dp(6), dp(2), dp(6))
            clipToPadding = false
            layoutParams = LayoutParams(0, -1, 1f)
        }
        adapter = SearchAdapter(); list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            filtered.getOrNull(pos)?.let { cb.onOpen(it) }
        }
        resultRow.addView(list)
        addView(resultRow)

        emptyTv = TextView(context).apply {
            text = ""; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(0xCCFFFFFF.toInt()); visibility = GONE
            layoutParams = LayoutParams(-1, 0, 1f)
        }
        addView(emptyTv)
        showIdle()
    }

    private fun submit() {
        val kw = edit.text.toString().trim()
        if (kw.isNotEmpty()) {
            lastSubmittedKw = kw
            // 点搜索就先记进记录,不等搜完:本源没选源/全局没站
            // 提前返回时也记;搜索记录与观看历史分开,无痕也记
            saveHistory(kw)
            cb.onSearch(kw, global)
        } else edit.requestFocus()
    }

    /** 语音识别结果回来:填进搜索框直接搜;Ai语音顺手去掉口头禅。 */
    fun voiceResult(text: String, ai: Boolean) {
        var kw = text.trim().trim('。', '！', '？', '，', ' ')
        if (ai) {
            for (p in listOf("帮我搜一下", "帮我搜", "我想看", "我想找", "搜一下",
                    "找一下", "搜索", "搜", "找"))
                if (kw.startsWith(p) && kw.length > p.length) {
                    kw = kw.removePrefix(p).trim(); break
                }
        }
        if (kw.isEmpty()) return
        edit.setText(kw)
        edit.setSelection(edit.text.length)
        submit()
    }

    /** 打开搜索页:清掉上次结果只显历史/热搜,预填词(可自动搜),聚焦弹键盘。 */
    fun open(prefill: String = "", autoSearch: Boolean = false) {
        visibility = VISIBLE
        // 再次打开不显示上次结果:结果/左列筛选/进度/状态全清
        searchingNow = false; lastSubmittedKw = ""; showingHistory = false
        items.clear(); rawItems.clear(); filtered = emptyList(); filterSite = null
        filterViews.clear(); filterBox.removeAllViews()
        adapter.notifyDataSetChanged()
        stopBtn.visibility = GONE; progress.visibility = GONE
        siteCountTv.visibility = GONE; siteCountTv.text = ""
        statusTv.text = Ui.t(context, "输入片名,点搜索")
        edit.setText(prefill)
        edit.setSelection(edit.text.length)
        showIdle()
        edit.requestFocus()
        handler.postDelayed({
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(edit, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }, 120)
        if (autoSearch) submit()
    }

    fun close() {
        visibility = GONE
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(edit.windowToken, 0)
        edit.clearFocus()
    }

    /** 开始一轮搜索:清旧结果,进度归零,切到结果页。 */
    fun beginSearch(kw: String) {
        showingHistory = false
        curKw = kw.trim()
        items.clear(); rawItems.clear(); filtered = emptyList(); filterSite = null
        filterViews.clear(); filterBox.removeAllViews()
        adapter.notifyDataSetChanged()
        idleScroll.visibility = GONE
        emptyTv.visibility = GONE; resultRow.visibility = VISIBLE
        searchingNow = true
        siteCountTv.text = "已搜 0 站"; siteCountTv.visibility = VISIBLE
        stopBtn.visibility = VISIBLE
        progress.visibility = VISIBLE; progress.isIndeterminate = true
        statusTv.text = "正在搜索「$kw」…"
        saveHistory(kw)
        updateFilters()
    }

    /** 流式追加一批结果(某个站刚搜完)。refreshUi=false 时只收结果
     *  不刷界面(全局搜索节流刷新用),但精准过滤/排序照做,
     *  这样进度条数也是过滤后的真条数。 */
    fun addResults(listIn: List<JSONObject>, refreshUi: Boolean = true) {
        if (listIn.isEmpty()) return
        rawItems.addAll(listIn)
        pruneAndSort()
        if (!refreshUi) return
        refreshFiltered(); updateFilters()
        adapter.notifyDataSetChanged()
    }

    /** 归一化:小写、去空格标点符号,只留字/数字,比对不受写法影响。 */
    private fun norm(s: String): String =
        s.lowercase().filter { it.isLetterOrDigit() }

    /** 精准分(爸爸:搜索精准一些):完全同名最高,其次开头就是、
     *  包含关键词、分词全中、演职员/类型命中、字序对上、沾大半;
     *  0 分=无关,去掉不显示。 */
    private fun matchScore(vod: JSONObject): Int {
        val kw = norm(curKw)
        if (kw.isEmpty()) return 1
        val title = norm(vod.optString("vod_name"))
        if (title.isEmpty()) return 0
        if (title == kw) return 100
        if (title.startsWith(kw)) return 90
        if (title.contains(kw)) return 80
        // 分词全中:关键词带空格/标点拆开,每段都在标题里
        val parts = curKw.split(Regex("[\\s,，、:：;；/\\\\|·\\-]+"))
            .map { norm(it) }.filter { it.isNotEmpty() }
        if (parts.size > 1 && parts.all { title.contains(it) }) return 70
        // 按演员/导演/类型搜的:标题没有但这些字段命中,算相关
        val extra = norm(vod.optString("vod_actor") +
            vod.optString("vod_director") + vod.optString("type_name"))
        if (extra.contains(kw)) return 60
        // 字序对上(中间少字/隔字):关键词的字按顺序都在标题里
        var i = 0
        for (c in title) if (i < kw.length && c == kw[i]) i++
        if (i == kw.length) return 50
        // 沾大半:最长连续相同段占关键词六成以上(源站标题写错字时)
        if (kw.length >= 3) {
            var best = 0
            for (a in kw.indices) for (b in title.indices) {
                var n = 0
                while (a + n < kw.length && b + n < title.length &&
                    kw[a + n] == title[b + n]) n++
                if (n > best) best = n
            }
            if (best >= 2 && best * 10 >= kw.length * 6) return 40
        }
        return 0
    }

    /** 去无关+同站重复,按精准分排:同名在最前,同分标题短的靠前
     *  (更接近原名),再同分保持搜到的先后(稳定排序不乱跳)。 */
    private fun pruneAndSort() {
        if (curKw.isEmpty()) { items.clear(); items.addAll(rawItems); return }
        val seen = HashSet<String>()
        val scored = rawItems.mapNotNull { vod ->
            val score = matchScore(vod)
            // 精准:只出标题对上关键词的(同名/开头/包含/分词全中);
            // 模糊:宽松,沾边无关都留,按分排后面
            if (precise && score < 70) null else vod to score
        }.filter { (vod, _) ->
            val id = vod.optString("vod_id")
            val key = siteOf(vod) + "|" +
                if (id.isNotEmpty()) id else norm(vod.optString("vod_name"))
            seen.add(key)
        }
        items.clear()
        items.addAll(scored.sortedWith(
            compareByDescending<Pair<JSONObject, Int>> { it.second }
                .thenBy { norm(it.first.optString("vod_name")).length }
        ).map { it.first })
    }

    fun notifyResults() {
        refreshFiltered(); updateFilters()
        adapter.notifyDataSetChanged()
    }

    private fun siteOf(vod: JSONObject) =
        vod.optString("_siteName").ifEmpty { "本源" }

    private fun refreshFiltered() {
        filtered = if (filterSite == null) items.toList()
            else items.filter { siteOf(it) == filterSite }
    }

    /** 左列源筛选:全部+各站(带条数),边搜边长,点选只看该站。 */
    private fun updateFilters() {
        val counts = LinkedHashMap<String, Int>()
        for (v in items) counts[siteOf(v)] = (counts[siteOf(v)] ?: 0) + 1
        fun ensure(key: String): TextView = filterViews.getOrPut(key) {
            TextView(context).apply {
                textSize = 13f; maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(10), dp(9), dp(8), dp(9))
                layoutParams = LayoutParams(-1, -2).apply {
                    setMargins(0, dp(3), 0, dp(3)) }
                setOnClickListener {
                    filterSite = if (key.isEmpty()) null else key
                    refreshFiltered(); updateFilters()
                    adapter.notifyDataSetChanged()
                    list.setSelection(0)
                }
            }.also { filterBox.addView(it) }
        }
        ensure("").text = "全部 (${items.size})"
        for ((site, n) in counts) ensure(site).text = "$site ($n)"
        // 旧站不在本轮结果里就藏起来
        for ((key, tv) in filterViews) {
            tv.visibility = if (key.isEmpty() || counts.containsKey(key))
                VISIBLE else GONE
            val selected = (key.isEmpty() && filterSite == null) || key == filterSite
            tv.background = if (selected) Ui.round(0xE6FFFFFF.toInt(), 12, context) else null
            tv.setTextColor(if (selected) Color.parseColor("#263238") else Color.WHITE)
            tv.setTypeface(tv.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
        // 只有一个源(本源搜索)时左列没必要占地方
        filterScroll.visibility = if (counts.size > 1) VISIBLE else GONE
    }

    /** 进度:已搜 done/total 站,共 count 条。 */
    fun setProgress(kw: String, done: Int, total: Int, count: Int, failed: Int) {
        // 搜了多少站用数字显示:已搜 done/total 站,边搜边涨
        siteCountTv.text = "已搜 $done/$total 站"
        siteCountTv.visibility = VISIBLE
        siteCountTv.contentDescription = "已搜 $done 站,共 $total 站"
        if (total > 0) {
            progress.isIndeterminate = false
            progress.max = total; progress.progress = done
        }
        statusTv.text = if (done >= total) {
            searchingNow = false; stopBtn.visibility = GONE
            progress.visibility = GONE
            if (count == 0) {
                resultRow.visibility = GONE; emptyTv.visibility = VISIBLE
                emptyTv.text = "没搜到「$kw」\n换个词试试,或切到本源搜"
            }
            "搜索「$kw」完成 · 已搜 $done/$total 站 · 共 $count 条" +
                if (failed > 0) "($failed 站无结果/超时)" else ""
        } else "搜索「$kw」· 已搜 $done/$total 站 · 共 $count 条,边搜边出…"
    }

    /** 本源搜索(单站)完成/失败。 */
    fun finishLocal(kw: String, count: Int, error: String?) {
        searchingNow = false; stopBtn.visibility = GONE; progress.visibility = GONE
        if (error != null) {
            statusTv.text = "搜索失败: $error"
            resultRow.visibility = GONE; emptyTv.visibility = VISIBLE
            emptyTv.text = "搜索失败\n$error"
        } else {
            // 条数按精准过滤后算,和列表里看到的一致
            siteCountTv.text = "已搜 1/1 站"; siteCountTv.visibility = VISIBLE
            statusTv.text = "搜索「$kw」· 已搜 1/1 站 · ${items.size} 条"
            if (items.isEmpty()) {
                resultRow.visibility = GONE; emptyTv.visibility = VISIBLE
                emptyTv.text = "本源没搜到「$kw」\n切到全局再试试"
            }
        }
    }

    fun stopped() {
        searchingNow = false; stopBtn.visibility = GONE; progress.visibility = GONE
        statusTv.text = "已停止 · 共 ${items.size} 条"
    }

    // ---------- 历史 + 热搜胶囊 ----------
    private fun prefs() = context.getSharedPreferences("zaier", Context.MODE_PRIVATE)
    // 搜索记录与观看历史不冲突:无痕(关观看历史)也照常记/显搜索记录
    private fun historyList(): MutableList<String> =
        (prefs().getString("search_history", "") ?: "")
            .split("\n").filter { it.isNotBlank() }.toMutableList()

    // 搜索记录单独开关(与观看历史无关):关了不再记新的,旧记录可清空
    private fun searchHistoryEnabled() =
        prefs().getBoolean("search_history_enabled", true)

    private fun saveHistory(kwIn: String) {
        val kw = kwIn.trim()
        if (kw.isEmpty() || !searchHistoryEnabled()) return
        val list = historyList(); list.remove(kw); list.add(0, kw)
        // commit 立刻落盘:apply 是异步写,搜完马上在线更新/杀进程
        // 可能没来得及写,记录就丢了(爸爸:搜过不显示)
        prefs().edit().putString("search_history",
            list.take(12).joinToString("\n")).commit()
    }

    private fun sectionTitle(text: String, action: String? = null,
                             onAction: (() -> Unit)? = null) {
        val head = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(18), dp(2), dp(6))
        }
        head.addView(TextView(context).apply {
            this.text = text; textSize = 22f; setTextColor(Color.WHITE)
            layoutParams = LayoutParams(0, -2, 1f)
        })
        if (action != null) head.addView(TextView(context).apply {
            this.text = action; textSize = 13f; setTextColor(0xCCFFFFFF.toInt())
            setPadding(dp(10), dp(6), dp(4), dp(6))
            setOnClickListener { onAction?.invoke() }
        })
        idleBox.addView(head)
    }

    /** 胶囊流式排布:一行放不下自动换行(照截图)。 */
    private fun addCapsules(words: List<String>) {
        val maxW = resources.displayMetrics.widthPixels - dp(28)
        var row: LinearLayout? = null
        var rowW = 0
        for (kw in words) {
            val w = dp(46) + (kw.length * dp(16)).coerceAtMost(maxW - dp(10))
            if (row == null || rowW + w > maxW) {
                row = LinearLayout(context).apply { orientation = HORIZONTAL }
                idleBox.addView(row); rowW = 0
            }
            rowW += w
            row.addView(TextView(context).apply {
                text = kw; textSize = 16f; setTextColor(Color.WHITE)
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                background = Ui.round(0x55000000, 22, context)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                layoutParams = LayoutParams(-2, -2).apply {
                    setMargins(dp(5), dp(5), dp(5), dp(5)) }
                setOnClickListener {
                    edit.setText(kw)
                    edit.setSelection(edit.text.length)
                    submit()
                }
            })
        }
    }

    /** 记录入口(爸爸定版):历史收进记录里,点记录才出历史搜索
     *  记录(点一条直接搜);再点一次回结果/热搜。搜索页平时
     *  不直接显示历史区,只显热搜。 */
    private fun toggleHistory() {
        if (showingHistory) {
            showingHistory = false
            if (items.isNotEmpty() || searchingNow) {
                idleScroll.visibility = GONE
                emptyTv.visibility = GONE; resultRow.visibility = VISIBLE
            } else showIdle()
            return
        }
        showingHistory = true
        showIdle(force = true)
    }

    private fun showIdle(force: Boolean = false) {
        if (searchingNow && !force) return
        resultRow.visibility = GONE; emptyTv.visibility = GONE
        idleScroll.visibility = VISIBLE
        idleBox.removeAllViews()
        if (showingHistory) {
            // 记录视图:只出历史搜索记录 + 单独开关(不跟观看历史绑)
            val history = historyList()
            sectionTitle(Ui.t(context, "搜索记录"),
                if (history.isNotEmpty()) Ui.t(context, "清空") else null) {
                prefs().edit().remove("search_history").commit()
                showIdle(force = true) // 清完还停在记录里看空了
            }
            idleBox.addView(LinearLayout(context).apply {
                orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(2), dp(6), dp(8))
                addView(TextView(context).apply {
                    text = if (searchHistoryEnabled())
                        "记录搜索:开(关观看历史也不影响)"
                    else "记录搜索:关(新搜的不再记)"
                    textSize = 14f; setTextColor(0xE6FFFFFF.toInt())
                    layoutParams = LayoutParams(0, -2, 1f)
                })
                addView(Switch(context).apply {
                    contentDescription = "搜索记录开关"
                    isChecked = searchHistoryEnabled()
                    setOnCheckedChangeListener { _, on ->
                        prefs().edit().putBoolean(
                            "search_history_enabled", on).commit()
                        showIdle(force = true)
                    }
                })
            })
            if (history.isNotEmpty()) {
                addCapsules(history)
            } else {
                idleBox.addView(TextView(context).apply {
                    text = if (searchHistoryEnabled())
                        "还没有搜索记录,搜一次就有了"
                    else "搜索记录已关闭,打开上面开关才会记"
                    textSize = 14f
                    setTextColor(0xCCFFFFFF.toInt())
                    setPadding(dp(6), dp(4), dp(6), dp(8))
                })
            }
            return
        }
        // 平时搜索页:只显热搜,历史不直接露出来
        sectionTitle(Ui.t(context, "热搜"))
        addCapsules(listOf("开心锤锤", "战狼2", "小猪佩奇全集", "欢迎来龙餐馆",
            "新猫和老鼠 第四季", "斗罗大陆", "庆余年", "繁花"))
    }

    inner class SearchAdapter : BaseAdapter() {
        private val palette = intArrayOf(
            Color.parseColor("#66BB6A"), Color.parseColor("#FFEE58"),
            Color.parseColor("#5C6BC0"), Color.parseColor("#8D6E63"),
            Color.parseColor("#29B6F6"), Color.parseColor("#AB47BC"),
            Color.parseColor("#FFA726"), Color.parseColor("#26A69A"))

        override fun getCount() = filtered.size
        override fun getItem(pos: Int) = filtered[pos]
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val card: LinearLayout; val h: SearchCardHolder
            if (convertView is LinearLayout && convertView.tag is SearchCardHolder) {
                card = convertView; h = convertView.tag as SearchCardHolder
            } else {
                card = LinearLayout(context).apply {
                    orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    background = Ui.round(0x33FFFFFF, 14, context)
                    setPadding(dp(10), dp(10), dp(12), dp(10))
                    layoutParams = AbsListView.LayoutParams(-1, -2)
                }
                val poster = FrameLayout(context).apply {
                    layoutParams = LayoutParams(dp(72), dp(96))
                    background = Ui.round(Color.WHITE, 10, context)
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) {
                            o.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat())
                        }
                    }
                }
                val initial = TextView(context).apply {
                    gravity = Gravity.CENTER; textSize = 34f
                    setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
                    layoutParams = FrameLayout.LayoutParams(-1, -1)
                }
                val iv = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(-1, -1)
                }
                poster.addView(initial); poster.addView(iv)
                card.addView(poster)
                val texts = LinearLayout(context).apply {
                    orientation = VERTICAL
                    setPadding(dp(14), 0, 0, 0)
                    layoutParams = LayoutParams(0, -2, 1f)
                }
                val title = TextView(context).apply {
                    textSize = 16f; setTextColor(Color.WHITE); maxLines = 2
                    setTypeface(typeface, Typeface.BOLD)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                val sub = TextView(context).apply {
                    textSize = 13f; setTextColor(0xCCFFFFFF.toInt()); maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(6), 0, 0)
                }
                val remarks = TextView(context).apply {
                    textSize = 13f; setTextColor(0xB3FFFFFF.toInt()); maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(4), 0, 0)
                }
                texts.addView(title); texts.addView(sub); texts.addView(remarks)
                card.addView(texts)
                h = SearchCardHolder(initial, iv, title, sub, remarks)
                card.tag = h
            }
            val vod = filtered[pos]
            val name = vod.optString("vod_name")
            h.initial.text = name.trim().take(1).ifEmpty { "影" }
            h.initial.setBackgroundColor(
                palette[kotlin.math.abs(name.hashCode()) % palette.size])
            h.title.text = name
            h.sub.text = "来源:${siteOf(vod)}"
            val extra = listOf(vod.optString("vod_remarks"),
                vod.optString("vod_year"), vod.optString("vod_area"))
                .filter { it.isNotBlank() }.distinct().joinToString(" · ")
            h.remarks.text = extra
            h.remarks.visibility = if (extra.isEmpty()) GONE else VISIBLE
            ImageLoader.load(h.iv, vod.optString("vod_pic"))
            return card
        }
    }
}

private class SearchCardHolder(val initial: TextView, val iv: ImageView,
                               val title: TextView, val sub: TextView,
                               val remarks: TextView)
