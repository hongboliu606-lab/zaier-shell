package com.zaier.shell

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.graphics.Color
import android.view.Gravity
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

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG_DARK)
            setPadding(Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, 16),
                Ui.dp(this@MainActivity, 16), Ui.dp(this@MainActivity, 16))
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@MainActivity, 12))
        }
        val header = Ui.label(this, "崽儿壳子", 28f, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        val settingsBtn = Ui.chip(this, "⚙").apply {
            setOnClickListener { showSettings() }
        }
        val favBtn = Ui.chip(this, "☆").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, Ui.dp(this@MainActivity, 6), 0) }
            setOnClickListener { Store.showList(this@MainActivity, "收藏", "favs") }
        }
        val recentBtn = Ui.chip(this, "🕐").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, 0, Ui.dp(this@MainActivity, 6), 0) }
            setOnClickListener { Store.showList(this@MainActivity, "最近观看", "recents") }
        }
        headerRow.addView(header); headerRow.addView(favBtn)
        headerRow.addView(recentBtn); headerRow.addView(settingsBtn)
        root.addView(headerRow)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        urlEdit = EditText(this).apply {
            setText(configUrl); hint = "配置地址"; setSingleLine(true)
            setTextColor(Color.WHITE); setHintTextColor(0xFF9FC4B8.toInt())
            background = Ui.round(Ui.CARD, 10, this@MainActivity)
            setPadding(Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 10),
                Ui.dp(this@MainActivity, 14), Ui.dp(this@MainActivity, 10))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val loadBtn = Ui.chip(this, "加载", true).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(Ui.dp(this@MainActivity, 10), 0, 0, 0) }
        }
        row.addView(urlEdit); row.addView(loadBtn)
        status = Ui.label(this, "正在加载配置…", 15f).apply {
            setPadding(0, Ui.dp(this@MainActivity, 12), 0, Ui.dp(this@MainActivity, 8))
        }
        listView = ListView(this).apply { divider = null; dividerHeight = Ui.dp(this@MainActivity, 10) }
        row.visibility = View.GONE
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

    private fun showSettings() {
        val prefs = getSharedPreferences("zaier", MODE_PRIVATE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 8),
                Ui.dp(this@MainActivity, 20), 0)
        }
        box.addView(TextView(this).apply { text = "配置源地址 (tvbox.json)" })
        val edit = EditText(this).apply {
            setText(configUrl); setSingleLine(false)
        }
        box.addView(edit)
        AlertDialog.Builder(this)
            .setTitle("设置")
            .setView(box)
            .setPositiveButton("保存并加载") { _, _ ->
                configUrl = edit.text.toString().trim()
                urlEdit.setText(configUrl)
                prefs.edit().putString("config_url", configUrl).apply()
                loadConfig()
            }
            .setNeutralButton("恢复默认") { _, _ ->
                configUrl = defaultConfig
                urlEdit.setText(configUrl)
                prefs.edit().putString("config_url", configUrl).apply()
                loadConfig()
            }
            .setNegativeButton("取消", null)
            .show()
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
                    listView.adapter = object : BaseAdapter() {
                        override fun getCount() = names.size
                        override fun getItem(p: Int) = names[p]
                        override fun getItemId(p: Int) = p.toLong()
                        override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
                            val tv = Ui.label(this@MainActivity, names[p], 19f, true)
                            tv.background = Ui.round(Ui.CARD, 14, this@MainActivity)
                            tv.setPadding(Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 18),
                                Ui.dp(this@MainActivity, 20), Ui.dp(this@MainActivity, 18))
                            tv.gravity = Gravity.CENTER_VERTICAL
                            return tv
                        }
                    }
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
