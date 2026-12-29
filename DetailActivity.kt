package com.zaier.shell

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

class DetailActivity : Activity() {
    private lateinit var key: String
    private lateinit var status: TextView
    private lateinit var lineRow: LinearLayout
    private lateinit var epGrid: GridView
    private var flags = listOf<String>()
    private var episodes = listOf<List<Pair<String, String>>>() // 每条线路的 (集名, 地址)
    private var curLine = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        key = intent.getStringExtra("key") ?: ""
        val vodId = intent.getStringExtra("vodId") ?: ""
        title = intent.getStringExtra("vodName") ?: "详情"

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { text = "正在加载详情…" }
        val lineScroll = HorizontalScrollView(this)
        lineRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lineScroll.addView(lineRow)
        epGrid = GridView(this).apply {
            numColumns = 4
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(status); root.addView(lineScroll); root.addView(epGrid)
        setContentView(root)

        epGrid.setOnItemClickListener { _, _, pos, _ ->
            val ep = episodes.getOrNull(curLine)?.getOrNull(pos) ?: return@setOnItemClickListener
            play(flags.getOrElse(curLine) { "" }, ep.second)
        }

        val args = JSONArray().put(JSONArray().put(vodId))
        SpiderManager.call(key, "detailContent", args) { result, err ->
            val vod = result?.optJSONArray("list")?.optJSONObject(0)
            if (vod == null) {
                status.text = "详情加载失败: $err"
                return@call
            }
            title = vod.optString("vod_name", title.toString())
            parseLines(vod)
        }
    }

    private fun parseLines(vod: JSONObject) {
        val from = vod.optString("vod_play_from").split("\$\$\$")
        val urls = vod.optString("vod_play_url").split("\$\$\$")
        flags = from
        episodes = urls.map { line ->
            line.split("#").filter { it.isNotEmpty() }.map { ep ->
                val name = ep.substringBefore("$", ep)
                val addr = ep.substringAfter("$", ep)
                name to addr
            }
        }
        if (episodes.all { it.isEmpty() }) {
            status.text = "没有可播放的集数"
            return
        }
        lineRow.removeAllViews()
        flags.forEachIndexed { i, flag ->
            val btn = Button(this).apply {
                text = flag.ifEmpty { "线路${i + 1}" }
                setOnClickListener { showLine(i) }
            }
            lineRow.addView(btn)
        }
        showLine(0)
    }

    private fun showLine(i: Int) {
        curLine = i
        val eps = episodes.getOrElse(i) { emptyList() }
        status.text = "${flags.getOrElse(i) { "" }} · 共 ${eps.size} 集,点一集播放"
        epGrid.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1,
            eps.map { it.first })
    }

    private fun play(flag: String, epId: String) {
        status.text = "正在解析播放地址…"
        val args = JSONArray().put(flag).put(epId).put(JSONArray())
        SpiderManager.call(key, "playerContent", args) { result, err ->
            if (result == null) {
                status.text = "解析失败: $err"
                return@call
            }
            val parse = result.optInt("parse", 0)
            val url = result.optString("url")
            if (parse == 1 || url.isEmpty()) {
                status.text = "这个源需要嗅探(parse=1),简易版暂不支持,换一集或换个站试试"
                Toast.makeText(this, "暂不支持嗅探播放", Toast.LENGTH_LONG).show()
                return@call
            }
            val header = result.optJSONObject("header")?.toString() ?: "{}"
            startActivity(Intent(this, PlayerActivity::class.java).apply {
                putExtra("url", url)
                putExtra("header", header)
                putExtra("title", title.toString())
            })
        }
    }
}
