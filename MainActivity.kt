package com.zaier.shell

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val defaultConfig =
        "https://cdn.jsdelivr.net/gh/hongboliu606-lab/tvbox@main/tvbox.json"
    private lateinit var urlEdit: EditText
    private lateinit var status: TextView
    private lateinit var listView: ListView
    private var sites = JSONArray()
    private var configUrl = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ProxyServer.start()
        val prefs = getSharedPreferences("zaier", MODE_PRIVATE)
        configUrl = prefs.getString("config_url", defaultConfig) ?: defaultConfig

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        urlEdit = EditText(this).apply {
            setText(configUrl); hint = "配置地址"; setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val loadBtn = Button(this).apply { text = "加载" }
        row.addView(urlEdit); row.addView(loadBtn)
        status = TextView(this).apply { text = "崽儿壳子 · 正在加载配置…" }
        listView = ListView(this)
        root.addView(row); root.addView(status); root.addView(listView)
        setContentView(root)

        loadBtn.setOnClickListener {
            configUrl = urlEdit.text.toString().trim()
            prefs.edit().putString("config_url", configUrl).apply()
            loadConfig()
        }
        listView.setOnItemClickListener { _, _, pos, _ -> openSite(pos) }
        loadConfig()
    }

    private fun loadConfig() {
        status.text = "正在加载配置…"
        thread {
            try {
                val text = String(SpiderManager.httpGetBytes(configUrl, 15000), Charsets.UTF_8)
                val obj = JSONObject(text)
                val arr = obj.optJSONArray("sites") ?: JSONArray()
                runOnUiThread {
                    sites = arr
                    val names = (0 until arr.length()).map {
                        arr.optJSONObject(it)?.optString("name", "?") ?: "?"
                    }
                    listView.adapter = ArrayAdapter(this,
                        android.R.layout.simple_list_item_1, names)
                    status.text = "共 ${arr.length()} 个站,点一个进去"
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "配置加载失败: ${e.message}" }
            }
        }
    }

    private fun openSite(pos: Int) {
        val site = sites.optJSONObject(pos) ?: return
        val api = site.optString("api", "")
        if (!api.endsWith(".py")) {
            Toast.makeText(this, "简易版只支持 py 源,这个站暂不支持", Toast.LENGTH_LONG).show()
            return
        }
        val apiUrl = try { URL(URL(configUrl), api).toString() } catch (e: Exception) { api }
        val ext = site.opt("ext")?.toString() ?: ""
        startActivity(Intent(this, SiteActivity::class.java).apply {
            putExtra("key", site.optString("key", "site$pos"))
            putExtra("name", site.optString("name", "站点"))
            putExtra("apiUrl", apiUrl)
            putExtra("ext", if (ext == "null") "" else ext)
        })
    }
}
