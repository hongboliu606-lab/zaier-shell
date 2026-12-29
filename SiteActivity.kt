package com.zaier.shell

import android.app.Activity
import android.content.Intent
import android.os.Bundle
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
        key = intent.getStringExtra("key") ?: ""
        title = intent.getStringExtra("name") ?: "站点"
        val apiUrl = intent.getStringExtra("apiUrl") ?: ""
        val ext = intent.getStringExtra("ext") ?: ""

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val searchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val searchEdit = EditText(this).apply {
            hint = "搜索"; setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val searchBtn = Button(this).apply { text = "搜" }
        searchRow.addView(searchEdit); searchRow.addView(searchBtn)
        val catScroll = HorizontalScrollView(this)
        catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        catScroll.addView(catRow)
        status = TextView(this).apply { text = "正在加载源…" }
        grid = GridView(this).apply {
            numColumns = 3
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        adapter = VodAdapter()
        grid.adapter = adapter
        moreBtn = Button(this).apply { text = "加载下一页"; visibility = View.GONE }
        root.addView(searchRow); root.addView(catScroll); root.addView(status)
        root.addView(grid); root.addView(moreBtn)
        setContentView(root)

        searchBtn.setOnClickListener {
            val kw = searchEdit.text.toString().trim()
            if (kw.isNotEmpty()) doSearch(kw)
        }
        moreBtn.setOnClickListener { if (!searching) loadCategory(curTid, curPage + 1, true) }
        grid.setOnItemClickListener { _, _, pos, _ ->
            val vod = items.getOrNull(pos) ?: return@setOnItemClickListener
            startActivity(Intent(this, DetailActivity::class.java).apply {
                putExtra("key", key)
                putExtra("vodId", vod.optString("vod_id"))
                putExtra("vodName", vod.optString("vod_name"))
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
                status.text = "分类加载失败: $err"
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
                val btn = Button(this).apply {
                    text = c.optString("type_name", tid)
                    setOnClickListener { loadCategory(tid, 1, false) }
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
                status.text = "列表加载失败: $err"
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
                status.text = "搜索失败: $err"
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
                    setPadding(6, 6, 6, 6)
                }
                iv = ImageView(this@SiteActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 320)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                tv = TextView(this@SiteActivity).apply {
                    maxLines = 2; gravity = Gravity.CENTER; textSize = 12f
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
