package com.zaier.shell

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

class SiteActivity : Activity() {
    private lateinit var key: String
    private lateinit var status: TextView
    private lateinit var catRow: LinearLayout
    private lateinit var grid: GridView
    private lateinit var moreBtn: Button
    private val items = mutableListOf<JSONObject>()
    private lateinit var adapter: VodAdapter
    private var curTid: String? = null
    private var curPage = 1
    private var searching = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this)
        key = intent.getStringExtra("key") ?: ""
        title = intent.getStringExtra("name") ?: "站点"
        val apiUrl = intent.getStringExtra("apiUrl") ?: ""
        val ext = intent.getStringExtra("ext") ?: ""

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG_DARK)
            setPadding(Ui.dp(this@SiteActivity, 12), Ui.dp(this@SiteActivity, 12),
                Ui.dp(this@SiteActivity, 12), Ui.dp(this@SiteActivity, 12))
        }
        val searchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val searchEdit = EditText(this).apply {
            hint = "搜索"; setSingleLine(true)
            setTextColor(Color.WHITE); setHintTextColor(0xFF9FC4B8.toInt())
            background = Ui.round(Ui.CARD, 16, this@SiteActivity)
            textSize = 14f; minHeight = 0; minimumHeight = 0
            setPadding(Ui.dp(this@SiteActivity, 14), Ui.dp(this@SiteActivity, 5),
                Ui.dp(this@SiteActivity, 14), Ui.dp(this@SiteActivity, 5))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val searchBtn = Ui.chip(this, "搜", true).apply {
            textSize = 14f
            setPadding(Ui.dp(this@SiteActivity, 14), Ui.dp(this@SiteActivity, 5), Ui.dp(this@SiteActivity, 14), Ui.dp(this@SiteActivity, 5))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(Ui.dp(this@SiteActivity, 10), 0, 0, 0) }
        }
        searchRow.addView(searchEdit); searchRow.addView(searchBtn)
        val catScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; setPadding(0, Ui.dp(this@SiteActivity, 10), 0, Ui.dp(this@SiteActivity, 4)) }
        catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        catScroll.addView(catRow)
        status = Ui.label(this, "正在加载源…", 15f).apply {
            setPadding(0, Ui.dp(this@SiteActivity, 6), 0, Ui.dp(this@SiteActivity, 8))
        }
        grid = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = Ui.dp(this@SiteActivity, 10)
            verticalSpacing = Ui.dp(this@SiteActivity, 12)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        adapter = VodAdapter()
        grid.adapter = adapter
        moreBtn = Ui.chip(this, "加载下一页").apply { visibility = View.GONE }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.bgGradient()
            setPadding(Ui.dp(this@SiteActivity, 12), Ui.dp(this@SiteActivity, 8),
                Ui.dp(this@SiteActivity, 12), Ui.dp(this@SiteActivity, 8))
        }
        val siteLabel = Ui.label(this, "● " + title, 17f, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f); maxLines = 1
        }
        topBar.addView(siteLabel)
        listOf("☰" to { finish() },
               "☆" to { Store.showList(this@SiteActivity, "收藏", "favs") },
               "🕐" to { Store.showList(this@SiteActivity, "最近观看", "recents") }
        ).forEach { (label, act) ->
            topBar.addView(Ui.chip(this, label).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    setMargins(Ui.dp(this@SiteActivity, 6), 0, 0, 0) }
                setOnClickListener { act() }
            })
        }
        root.addView(topBar)
        root.addView(searchRow); root.addView(catScroll); root.addView(status)
        root.addView(grid); root.addView(moreBtn)
        Ui.applyBarInsets(root)
        setContentView(root)

        searchBtn.setOnClickListener {
            val kw = searchEdit.text.toString().trim()
            if (kw.isNotEmpty()) doSearch(kw)
        }
        moreBtn.setOnClickListener { if (!searching) loadCategory(curTid, curPage + 1, true) }
        grid.setOnItemClickListener { _, _, pos, _ ->
            val vod = items.getOrNull(pos) ?: return@setOnItemClickListener
            val (sibJson, sibIdx) = Ui.siblingsJson(items, vod)
            startActivity(Intent(this, DetailActivity::class.java).apply {
                putExtra("siblings", sibJson)
                putExtra("siblingIndex", sibIdx)
                putExtra("key", key)
                putExtra("vodId", vod.optString("vod_id"))
                putExtra("vodName", vod.optString("vod_name"))
                putExtra("siteName", title.toString())
                putExtra("apiUrl", intent.getStringExtra("apiUrl") ?: "")
                putExtra("ext", intent.getStringExtra("ext") ?: "")
                putExtra("pic", vod.optString("vod_pic"))
            })
        }

        SpiderManager.loadSpider(this, key, apiUrl, ext) { err ->
            if (err != null) {
                status.text = "源加载失败: $err"
            } else {
                loadHome()
            }
        }
    }

    private fun loadHome() {
        status.text = "正在加载分类…"
        SpiderManager.call(key, "homeContent", JSONArray().put(false)) { result, err ->
            if (err != null || result == null) {
                status.text = "分类加载失败: " + SpiderManager.resultError(result, err, "分类返回为空")
                loadHomeVideo()
                return@call
            }
            val classes = result.optJSONArray("class") ?: JSONArray()
            catRow.removeAllViews()
            var firstTid: String? = null
            for (i in 0 until classes.length()) {
                val c = classes.optJSONObject(i) ?: continue
                val tid = c.optString("type_id")
                if (firstTid == null) firstTid = tid
                val btn = Ui.chip(this, c.optString("type_name", tid), tid == curTid)
                btn.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    setMargins(0, 0, Ui.dp(this@SiteActivity, 8), 0) }
                btn.setOnClickListener {
                    for (j in 0 until catRow.childCount) {
                        val b = catRow.getChildAt(j) as? Button ?: continue
                        b.background = Ui.round(Ui.BTN, 10, this@SiteActivity)
                        b.setTextColor(Ui.BTN_TEXT)
                    }
                    btn.background = Ui.round(Ui.ACCENT, 10, this@SiteActivity)
                    loadCategory(tid, 1, false)
                }
                catRow.addView(btn)
            }
            // 首页推荐优先,没有再进第一个分类
            loadHomeVideo(firstTid)
        }
    }

    private fun loadHomeVideo(fallbackTid: String? = null) {
        SpiderManager.call(key, "homeVideoContent", JSONArray()) { result, err ->
            val list = result?.optJSONArray("list")
            if (list != null && list.length() > 0) {
                searching = false; curTid = null; curPage = 1
                showList(list, false)
                status.text = "首页推荐"
                moreBtn.visibility = View.GONE
            } else if (fallbackTid != null) {
                loadCategory(fallbackTid, 1, false)
            } else {
                status.text = "首页为空" + if (err != null) ": $err" else ""
            }
        }
    }

    private fun loadCategory(tid: String?, page: Int, append: Boolean) {
        if (tid == null) return
        searching = false; curTid = tid; curPage = page
        status.text = "正在加载第 $page 页…"
        val args = JSONArray().put(tid).put(page.toString()).put(false).put(JSONObject())
        SpiderManager.call(key, "categoryContent", args) { result, err ->
            val list = result?.optJSONArray("list")
            if (list == null) {
                status.text = "列表加载失败: " + SpiderManager.resultError(result, err, "列表返回为空")
                return@call
            }
            showList(list, append)
            status.text = "第 $page 页 · 共 ${items.size} 条"
            moreBtn.visibility = if (list.length() > 0) View.VISIBLE else View.GONE
        }
    }

    private fun doSearch(kw: String) {
        searching = true
        status.text = "正在搜索「$kw」…"
        val args = JSONArray().put(kw).put(false)
        SpiderManager.call(key, "searchContent", args) { result, err ->
            val list = result?.optJSONArray("list")
            if (list == null) {
                status.text = "搜索失败: " + SpiderManager.resultError(result, err, "搜索返回为空")
                return@call
            }
            showList(list, false)
            status.text = "搜索「$kw」· ${list.length()} 条"
            moreBtn.visibility = View.GONE
        }
    }

    private fun showList(list: JSONArray, append: Boolean) {
        if (!append) items.clear()
        for (i in 0 until list.length()) list.optJSONObject(i)?.let { items.add(it) }
        adapter.notifyDataSetChanged()
    }

    inner class VodAdapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(pos: Int) = items[pos]
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val cell: LinearLayout
            val iv: ImageView
            val tv: TextView
            if (convertView is LinearLayout) {
                cell = convertView
                iv = cell.getChildAt(0) as ImageView
                tv = cell.getChildAt(1) as TextView
            } else {
                cell = LinearLayout(this@SiteActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = Ui.round(Ui.CARD, 14, this@SiteActivity)
                    setPadding(Ui.dp(this@SiteActivity, 6), Ui.dp(this@SiteActivity, 6),
                        Ui.dp(this@SiteActivity, 6), Ui.dp(this@SiteActivity, 8))
                }
                iv = ImageView(this@SiteActivity).apply {
                    val colW = resources.displayMetrics.widthPixels / 3
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, colW * 3 / 2)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = Ui.round(Ui.BG_DARK, 10, this@SiteActivity)
                    clipToOutline = true
                }
                tv = TextView(this@SiteActivity).apply {
                    maxLines = 2; gravity = Gravity.CENTER; textSize = 12f
                    setTextColor(Color.WHITE)
                    setPadding(0, Ui.dp(this@SiteActivity, 6), 0, 0)
                }
                cell.addView(iv); cell.addView(tv)
            }
            val vod = items[pos]
            val remarks = vod.optString("vod_remarks")
            tv.text = vod.optString("vod_name") +
                if (remarks.isNotEmpty()) "\n$remarks" else ""
            ImageLoader.load(iv, vod.optString("vod_pic"))
            return cell
        }
    }
}
