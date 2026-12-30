package com.zaier.shell

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import org.json.JSONObject

/**
 * 独立搜索页面:盖在主页之上,输入即搜(防抖),结果一边搜一边流式显示,
 * 顶部进度条+已搜站数/条数;返回键/← 回主页,主页列表不动。
 */
class SearchPageView(ctx: Context, private val cb: Callbacks) : LinearLayout(ctx) {
    interface Callbacks {
        fun onBack()
        fun onSearch(kw: String, global: Boolean)
        fun onStop()
        fun onOpen(vod: JSONObject)
    }

    private fun dp(v: Int) = Ui.dp(context, v)
    private val handler = Handler(Looper.getMainLooper())
    val items = mutableListOf<JSONObject>()
    private lateinit var adapter: SearchAdapter
    private lateinit var edit: EditText
    private lateinit var scopeBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var statusTv: TextView
    private lateinit var progress: ProgressBar
    private lateinit var grid: GridView
    private lateinit var emptyTv: TextView
    private lateinit var historyBox: LinearLayout
    var global = true
        private set
    private var suppressWatch = false
    private var pendingSearch: Runnable? = null
    private var searchingNow = false

    init {
        orientation = VERTICAL
        Ui.applyBackground(context, this)
        isClickable = true // 吃掉触摸,不穿透到主页
        setPadding(dp(12), dp(10), dp(12), dp(8))

        // 顶栏:← 返回 | 输入框 | 全局/本源 | 搜
        val top = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(context).apply {
            text = "←"; textSize = 22f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER; includeFontPadding = false
            layoutParams = LayoutParams(dp(40), dp(42))
            setOnClickListener { cb.onBack() }
        })
        edit = EditText(context).apply {
            hint = "输入片名,边打边搜"; setSingleLine(true); textSize = 15f
            setTextColor(Color.WHITE); setHintTextColor(0xCCFFFFFF.toInt())
            background = Ui.round(0x55000000, 20, context)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(16), dp(9), dp(16), dp(9))
            layoutParams = LayoutParams(0, -2, 1f)
            setOnEditorActionListener { _, _, _ -> submit(); true }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (suppressWatch) return
                    // 边打边搜:停手 800ms 自动搜,打字中不轰炸 151 站
                    pendingSearch?.let { handler.removeCallbacks(it) }
                    val kw = s?.toString()?.trim().orEmpty()
                    if (kw.isEmpty()) { showHistory(); return }
                    val r = Runnable { cb.onSearch(kw, global) }
                    pendingSearch = r
                    handler.postDelayed(r, 800)
                }
            })
        }
        top.addView(edit)
        scopeBtn = Ui.chip(context, "全局", true).apply {
            textSize = 14f; setPadding(dp(13), dp(7), dp(13), dp(7))
            layoutParams = LayoutParams(-2, -2).apply { setMargins(dp(8), 0, 0, 0) }
            setOnClickListener {
                global = !global
                text = if (global) "全局" else "本源"
                edit.hint = if (global) "输入片名,边打边搜(全部站点)" else "在当前源内搜索"
                submit() // 切范围立即按新范围重搜
            }
        }
        top.addView(scopeBtn)
        top.addView(Ui.chip(context, "搜", true).apply {
            textSize = 14f; setPadding(dp(13), dp(7), dp(13), dp(7))
            layoutParams = LayoutParams(-2, -2).apply { setMargins(dp(8), 0, 0, 0) }
            setOnClickListener { submit() }
        })
        addView(top)

        // 进度行:状态文案 + 停止钮
        val progRow = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(0), dp(2))
        }
        statusTv = TextView(context).apply {
            text = "输入片名开始搜索"; textSize = 13f
            setTextColor(0xE6FFFFFF.toInt()); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, -2, 1f)
        }
        progRow.addView(statusTv)
        stopBtn = Ui.chip(context, "停止").apply {
            textSize = 13f; setPadding(dp(12), dp(5), dp(12), dp(5))
            visibility = GONE
            setOnClickListener { cb.onStop() }
        }
        progRow.addView(stopBtn)
        addView(progRow)
        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0; visibility = GONE
            layoutParams = LayoutParams(-1, dp(4)).apply { setMargins(dp(4), dp(2), dp(4), dp(4)) }
        }
        addView(progress)

        // 搜索历史(没输入时显示,点一下直接搜)
        historyBox = LinearLayout(context).apply { orientation = VERTICAL }
        addView(historyBox)

        // 结果网格:边搜边往里加
        grid = GridView(context).apply {
            numColumns = when (context.getSharedPreferences("zaier", Context.MODE_PRIVATE)
                .getString("poster_size", "medium")) {
                "small" -> 4; "large" -> 2; else -> 3 }
            horizontalSpacing = dp(12); verticalSpacing = dp(12)
            setPadding(dp(0), dp(6), dp(0), dp(6))
            clipToPadding = false
            layoutParams = LayoutParams(-1, 0, 1f)
        }
        adapter = SearchAdapter(); grid.adapter = adapter
        grid.setOnItemClickListener { _, _, pos, _ ->
            items.getOrNull(pos)?.let { cb.onOpen(it) }
        }
        addView(grid)
        emptyTv = TextView(context).apply {
            text = ""; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(0xCCFFFFFF.toInt()); visibility = GONE
            layoutParams = LayoutParams(-1, 0, 1f)
        }
        addView(emptyTv)
        showHistory()
    }

    private fun submit() {
        pendingSearch?.let { handler.removeCallbacks(it) }
        val kw = edit.text.toString().trim()
        if (kw.isNotEmpty()) cb.onSearch(kw, global)
    }

    /** 打开搜索页:预填词(可自动搜),聚焦弹键盘。 */
    fun open(prefill: String = "", autoSearch: Boolean = false) {
        visibility = VISIBLE
        if (prefill.isNotEmpty()) {
            suppressWatch = true; edit.setText(prefill)
            edit.setSelection(edit.text.length); suppressWatch = false
        }
        if (edit.text.toString().isBlank()) showHistory()
        edit.requestFocus()
        handler.postDelayed({
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
                as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(edit, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }, 120)
        if (autoSearch) submit()
    }

    fun close() {
        pendingSearch?.let { handler.removeCallbacks(it) }
        visibility = GONE
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager
        imm?.hideSoftInputFromWindow(edit.windowToken, 0)
        edit.clearFocus()
    }

    /** 开始一轮搜索:清旧结果,进度归零。 */
    fun beginSearch(kw: String) {
        items.clear(); adapter.notifyDataSetChanged()
        historyBox.visibility = GONE
        emptyTv.visibility = GONE; grid.visibility = VISIBLE
        searchingNow = true
        stopBtn.visibility = VISIBLE
        progress.visibility = VISIBLE; progress.isIndeterminate = true
        statusTv.text = "正在搜索「$kw」…"
        saveHistory(kw)
    }

    /** 流式追加一批结果(某个站刚搜完)。 */
    fun addResults(list: List<JSONObject>) {
        if (list.isEmpty()) return
        items.addAll(list)
        adapter.notifyDataSetChanged()
    }

    fun notifyResults() = adapter.notifyDataSetChanged()

    /** 进度:已搜 done/total 站,共 count 条。 */
    fun setProgress(kw: String, done: Int, total: Int, count: Int, failed: Int) {
        if (total > 0) {
            progress.isIndeterminate = false
            progress.max = total; progress.progress = done
        }
        statusTv.text = if (done >= total) {
            searchingNow = false; stopBtn.visibility = GONE
            progress.visibility = GONE
            if (count == 0) {
                grid.visibility = GONE; emptyTv.visibility = VISIBLE
                emptyTv.text = "没搜到「$kw」\n换个词试试,或切到本源搜"
            }
            "搜索「$kw」完成 · $total 站 · 共 $count 条" +
                if (failed > 0) "($failed 站无结果/超时)" else ""
        } else "搜索「$kw」· 已搜 $done/$total 站 · 共 $count 条,边搜边出…"
    }

    /** 本源搜索(单站)完成/失败。 */
    fun finishLocal(kw: String, count: Int, error: String?) {
        searchingNow = false; stopBtn.visibility = GONE; progress.visibility = GONE
        if (error != null) {
            statusTv.text = "搜索失败: $error"
            grid.visibility = GONE; emptyTv.visibility = VISIBLE
            emptyTv.text = "搜索失败\n$error"
        } else {
            statusTv.text = "搜索「$kw」· $count 条"
            if (count == 0) {
                grid.visibility = GONE; emptyTv.visibility = VISIBLE
                emptyTv.text = "本源没搜到「$kw」\n切到全局再试试"
            }
        }
    }

    fun stopped() {
        searchingNow = false; stopBtn.visibility = GONE; progress.visibility = GONE
        statusTv.text = "已停止 · 共 ${items.size} 条"
    }

    // ---------- 搜索历史 ----------
    private fun prefs() = context.getSharedPreferences("zaier", Context.MODE_PRIVATE)
    private fun historyList(): MutableList<String> =
        (prefs().getString("search_history", "") ?: "")
            .split("\n").filter { it.isNotBlank() }.toMutableList()

    private fun saveHistory(kw: String) {
        val list = historyList(); list.remove(kw); list.add(0, kw)
        prefs().edit().putString("search_history", list.take(12).joinToString("\n")).apply()
    }

    private fun showHistory() {
        if (searchingNow) return
        val list = historyList()
        historyBox.removeAllViews()
        if (list.isEmpty()) {
            historyBox.visibility = GONE
            if (items.isEmpty()) {
                grid.visibility = GONE; emptyTv.visibility = VISIBLE
                emptyTv.text = "输入片名,全部站点一起搜\n结果边搜边显示"
            }
            return
        }
        emptyTv.visibility = GONE
        if (items.isEmpty()) grid.visibility = GONE
        historyBox.visibility = VISIBLE
        val head = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(6), dp(4), dp(4))
        }
        head.addView(TextView(context).apply {
            text = "搜索历史"; textSize = 13f; setTextColor(0xCCFFFFFF.toInt())
            layoutParams = LayoutParams(0, -2, 1f)
        })
        head.addView(TextView(context).apply {
            text = "清空"; textSize = 13f; setTextColor(0xCCFFFFFF.toInt())
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener {
                prefs().edit().remove("search_history").apply(); showHistory()
            }
        })
        historyBox.addView(head)
        var row: LinearLayout? = null
        list.forEachIndexed { i, kw ->
            if (i % 4 == 0) {
                row = LinearLayout(context).apply { orientation = HORIZONTAL }
                historyBox.addView(row)
            }
            row?.addView(Ui.chip(context, kw).apply {
                textSize = 13f; setPadding(dp(14), dp(6), dp(14), dp(6))
                layoutParams = LayoutParams(-2, -2).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4)) }
                setOnClickListener {
                    suppressWatch = true; edit.setText(kw)
                    edit.setSelection(edit.text.length); suppressWatch = false
                    submit()
                }
            })
        }
    }

    inner class SearchAdapter : BaseAdapter() {
        private val palette = intArrayOf(
            Color.parseColor("#66BB6A"), Color.parseColor("#FFEE58"),
            Color.parseColor("#5C6BC0"), Color.parseColor("#8D6E63"),
            Color.parseColor("#29B6F6"), Color.parseColor("#AB47BC"),
            Color.parseColor("#FFA726"), Color.parseColor("#26A69A"))
        override fun getCount() = items.size
        override fun getItem(pos: Int) = items[pos]
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val cell: FrameLayout; val iv: ImageView
            val initial: TextView; val titleBar: TextView
            if (convertView is FrameLayout) {
                cell = convertView
                initial = cell.getChildAt(0) as TextView
                iv = cell.getChildAt(1) as ImageView
                titleBar = cell.getChildAt(2) as TextView
            } else {
                val colW = resources.displayMetrics.widthPixels / 3
                cell = FrameLayout(context).apply {
                    layoutParams = AbsListView.LayoutParams(-1, colW * 4 / 3)
                    background = Ui.round(Color.WHITE, 14, context)
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) {
                            o.setRoundRect(0, 0, v.width, v.height, dp(14).toFloat())
                        }
                    }
                }
                initial = TextView(context).apply {
                    gravity = Gravity.CENTER; textSize = 44f
                    setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
                    layoutParams = FrameLayout.LayoutParams(-1, -1)
                }
                iv = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = FrameLayout.LayoutParams(-1, -1)
                }
                titleBar = TextView(context).apply {
                    maxLines = 1; textSize = 13f; setTextColor(Color.WHITE)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.TRANSPARENT, 0xB3000000.toInt()))
                    setPadding(dp(10), dp(16), dp(10), dp(8))
                    layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
                }
                cell.addView(initial); cell.addView(iv); cell.addView(titleBar)
            }
            val vod = items[pos]
            val name = vod.optString("vod_name")
            val remarks = vod.optString("vod_remarks")
            initial.text = name.trim().take(1).ifEmpty { "影" }
            initial.setBackgroundColor(palette[kotlin.math.abs(name.hashCode()) % palette.size])
            val siteTag = vod.optString("_siteName")
            titleBar.text = (if (siteTag.isNotEmpty()) "【$siteTag】" else "") + name +
                if (remarks.isNotEmpty()) " · $remarks" else ""
            ImageLoader.load(iv, vod.optString("vod_pic"))
            return cell
        }
    }
}
