package com.zaier.shell

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/**
 * 独立设置页面:接口地址/历史、播放设置、关于。
 * 存储与首页共用 SharedPreferences "zaier":
 * config_url / config_history / player_ratio(已有键);
 * default_speed / longpress_speed / auto_orientation(播放设置键)。
 */
class SettingsActivity : Activity() {
    private fun prefs() = getSharedPreferences("zaier", MODE_PRIVATE)
    private fun dp(v: Int) = Ui.dp(this, v)

    private lateinit var urlEdit: EditText
    private lateinit var histBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.bgGradient()
        }
        // 顶栏:返回 + 设置
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(12), dp(14), dp(8))
        }
        top.addView(TextView(this).apply {
            text = "‹"; textSize = 30f; setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(12), 0)
            setOnClickListener { finish() }
        })
        top.addView(Ui.logo(this, 36))
        top.addView(TextView(this).apply {
            text = "设置"; textSize = 20f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), 0, 0, 0)
        })
        root.addView(top)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(24))
        }
        scroll.addView(body)
        root.addView(scroll)

        // ---- 顶端三大板块:点播 / 直播 / 壁纸 ----
        val trio = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        fun trioBtn(sym: String, label: String, act: () -> Unit) = TextView(this).apply {
            text = "$sym\n$label"; textSize = 16f; gravity = Gravity.CENTER
            setTextColor(Ui.BG_DARK); setTypeface(typeface, Typeface.BOLD)
            background = Ui.round(Color.WHITE, 18, this@SettingsActivity)
            setPadding(dp(10), dp(16), dp(10), dp(16))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                setMargins(dp(4), 0, dp(4), 0) }
            setOnClickListener { act() }
        }
        trio.addView(trioBtn("🎬", "点播") { finish() })
        trio.addView(trioBtn("📺", "直播") {
            startActivity(Intent(this, LiveActivity::class.java)) })
        trio.addView(trioBtn("🖼", "壁纸") {
            startActivity(Intent(this, WallpaperActivity::class.java)) })
        body.addView(trio)

        // ---- 接口 ----
        body.addView(section("接口"))
        val card1 = card()
        urlEdit = EditText(this).apply {
            setText(prefs().getString("config_url", "") ?: "")
            hint = "https://…/tvbox.json"; textSize = 12.5f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 10, this@SettingsActivity)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            minHeight = 0; minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(-1, dp(40))
        }
        card1.addView(urlEdit)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        btnRow.addView(Ui.chip(this, "保存并加载", true).apply {
            setOnClickListener {
                val u = urlEdit.text.toString().trim()
                if (u.isEmpty()) {
                    Toast.makeText(this@SettingsActivity, "先输入接口地址", Toast.LENGTH_SHORT).show()
                } else {
                    saveUrl(u)
                    Toast.makeText(this@SettingsActivity, "已保存,返回首页加载", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        })
        btnRow.addView(Ui.chip(this, "清空接口").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                prefs().edit().remove("config_url").apply()
                urlEdit.setText("")
                renderHist()
                Toast.makeText(this@SettingsActivity, "接口已清空", Toast.LENGTH_SHORT).show()
            }
        })
        card1.addView(btnRow)
        // 配置历史折叠:默认收起,点「历史」展开点选切换/删除
        histBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = android.view.View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        val histHead = TextView(this).apply {
            text = "🕐 历史  ›"; textSize = 14f
            setTextColor(Color.parseColor("#555555"))
            setPadding(0, dp(14), 0, dp(4))
            setOnClickListener {
                val show = histBox.visibility != android.view.View.VISIBLE
                histBox.visibility = if (show) android.view.View.VISIBLE
                                     else android.view.View.GONE
                text = if (show) "🕐 历史(点选切换,🗑删除)  ⌄" else "🕐 历史  ›"
            }
        }
        card1.addView(histHead)
        card1.addView(histBox)
        body.addView(card1)
        renderHist()

        // ---- 直播 ----
        body.addView(section("直播"))
        val cardLive = card()
        val liveEdit = EditText(this).apply {
            setText(prefs().getString("live_url", "") ?: "")
            hint = "https://…/live.m3u"; textSize = 14f
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 12, this@SettingsActivity)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = 0; minimumHeight = 0
        }
        cardLive.addView(liveEdit)
        val liveBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        liveBtnRow.addView(Ui.chip(this, "保存直播订阅", true).apply {
            setOnClickListener {
                prefs().edit().putString("live_url", liveEdit.text.toString().trim()).apply()
                Toast.makeText(this@SettingsActivity, "已保存,去直播页看", Toast.LENGTH_SHORT).show()
            }
        })
        liveBtnRow.addView(Ui.chip(this, "清空").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                prefs().edit().remove("live_url").apply()
                liveEdit.setText("")
                Toast.makeText(this@SettingsActivity, "直播订阅已清空", Toast.LENGTH_SHORT).show()
            }
        })
        cardLive.addView(liveBtnRow)
        body.addView(cardLive)

        // ---- 主题(整栏折叠,默认收起只显示标题+当前主题,点一下展开) ----
        val themeHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(16), dp(4), dp(8))
        }
        themeHead.addView(TextView(this).apply {
            text = "主题"; textSize = 17f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        themeHead.addView(TextView(this).apply {
            text = "${Ui.theme.emoji} ${Ui.theme.name}"; textSize = 14f
            setTextColor(Color.WHITE); alpha = 0.85f
            setPadding(dp(10), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        val themeArrow = TextView(this).apply {
            text = "›"; textSize = 22f; setTextColor(Color.WHITE)
            setPadding(dp(10), 0, dp(2), 0)
        }
        themeHead.addView(themeArrow)
        body.addView(themeHead)
        val cardT = card().apply { visibility = android.view.View.GONE }
        themeHead.setOnClickListener {
            val show = cardT.visibility != android.view.View.VISIBLE
            cardT.visibility = if (show) android.view.View.VISIBLE
                               else android.view.View.GONE
            themeArrow.text = if (show) "⌄" else "›"
        }
        cardT.addView(hintLabel("点选立即生效,首页/详情/设置背景和主色随主题变"))
        var rowT: LinearLayout? = null
        Ui.THEMES.forEachIndexed { i, t ->
            if (i % 3 == 0) {
                rowT = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    if (i > 0) setPadding(0, dp(10), 0, 0)
                }
                cardT.addView(rowT)
            }
            val sel = t.key == Ui.theme.key
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.parseColor(t.top), Color.parseColor(t.mid),
                        Color.parseColor(t.bottom))).apply {
                    cornerRadius = dp(14).toFloat()
                    if (sel) setStroke(dp(3), Color.parseColor(t.accent))
                }
                setPadding(dp(6), dp(14), dp(6), dp(12))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (i % 3 != 0) setMargins(dp(10), 0, 0, 0)
                }
                setOnClickListener {
                    if (t.key != Ui.theme.key) {
                        Ui.setTheme(this@SettingsActivity, t.key)
                        Toast.makeText(this@SettingsActivity,
                            "已切换主题:${t.name}", Toast.LENGTH_SHORT).show()
                        recreate() // 立即生效;首页返回时也会重建
                    }
                }
            }
            cell.addView(TextView(this).apply {
                text = t.emoji; textSize = 26f; gravity = Gravity.CENTER
            })
            cell.addView(TextView(this).apply {
                text = if (sel) "✓ ${t.name}" else t.name
                textSize = 13f; gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(4), 0, 0)
            })
            rowT?.addView(cell)
        }
        body.addView(cardT)

        // ---- 播放设置 ----
        body.addView(section("播放设置"))
        val card2 = card()
        card2.addView(hintLabel("默认播放内核(全屏菜单也可切换)"))
        card2.addView(choiceRow(
            listOf("EXO", "IJK"),
            if (prefs().getString("default_player", "exo") == "ijk") "IJK" else "EXO"
        ) { v -> prefs().edit().putString("default_player", v.lowercase()).apply() })
        card2.addView(hintLabel("默认倍速(进播放时)").apply {
            setPadding(0, dp(16), 0, dp(8))
        })
        card2.addView(speedRow("default_speed", 1f))
        card2.addView(hintLabel("长按倍速(长按屏幕快进,松手恢复)").apply {
            setPadding(0, dp(16), 0, dp(8))
        })
        card2.addView(speedRow("longpress_speed", 3f))
        card2.addView(hintLabel("默认屏显比例").apply {
            setPadding(0, dp(16), 0, dp(8))
        })
        card2.addView(choiceRow(
            listOf("9:16", "原屏", "裁剪", "铺满"),
            prefs().getString("player_ratio", "裁剪") ?: "裁剪"
        ) { v -> prefs().edit().putString("player_ratio", v).apply() })
        // 开关区整块折叠:默认收起只显示标题行,点一下展开
        val switchHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(4))
        }
        switchHead.addView(TextView(this).apply {
            text = "播放开关"; textSize = 15f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        val switchArrow = TextView(this).apply {
            text = "›"; textSize = 20f
            setTextColor(Color.parseColor("#666666"))
            setPadding(dp(10), 0, dp(2), 0)
        }
        switchHead.addView(switchArrow)
        card2.addView(switchHead)
        val switchBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = android.view.View.GONE
        }
        switchHead.setOnClickListener {
            val show = switchBox.visibility != android.view.View.VISIBLE
            switchBox.visibility = if (show) android.view.View.VISIBLE
                                   else android.view.View.GONE
            switchArrow.text = if (show) "⌄" else "›"
        }
        val autoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        autoRow.addView(TextView(this).apply {
            text = "全屏按视频比例自动横竖屏"; textSize = 15f
            setTextColor(Color.parseColor("#222222"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        autoRow.addView(Switch(this).apply {
            isChecked = prefs().getBoolean("auto_orientation", true)
            setOnCheckedChangeListener { _, on ->
                prefs().edit().putBoolean("auto_orientation", on).apply()
            }
        })
        switchBox.addView(autoRow)
        fun switchRow(label: String, prefKey: String): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(16), 0, 0)
            }
            row.addView(TextView(this).apply {
                text = label; textSize = 15f
                setTextColor(Color.parseColor("#222222"))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            row.addView(Switch(this).apply {
                isChecked = prefs().getBoolean(prefKey, true)
                setOnCheckedChangeListener { _, on ->
                    prefs().edit().putBoolean(prefKey, on).apply()
                }
            })
            return row
        }
        switchBox.addView(switchRow("播完自动播放下一集", "auto_next"))
        switchBox.addView(switchRow("记忆播放进度(下次续播)", "resume_play"))
        val histRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        val histLabel = TextView(this).apply {
            text = "记录观看历史(最多30条,当前 ${Store.recentCount(this@SettingsActivity)} 条)"
            textSize = 15f
            setTextColor(Color.parseColor("#222222"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        histRow.addView(histLabel)
        histRow.addView(Switch(this).apply {
            isChecked = prefs().getBoolean("history_enabled", true)
            setOnCheckedChangeListener { _, on ->
                prefs().edit().putBoolean("history_enabled", on).apply()
            }
        })
        switchBox.addView(histRow)
        val clearRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        clearRow.addView(Ui.chip(this, "清空观看历史").apply {
            setOnClickListener {
                Store.clearRecent(this@SettingsActivity)
                histLabel.text = "记录观看历史(最多30条,当前 0 条)"
                Toast.makeText(this@SettingsActivity, "观看历史已清空", Toast.LENGTH_SHORT).show()
            }
        })
        switchBox.addView(clearRow)
        card2.addView(switchBox)
        body.addView(card2)

        // ---- 插件(整栏折叠,默认收起,点标题展开) ----
        val pluginHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(16), dp(4), dp(8))
        }
        pluginHead.addView(TextView(this).apply {
            text = "插件"; textSize = 17f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        val pluginArrow = TextView(this).apply {
            text = "›"; textSize = 22f; setTextColor(Color.WHITE)
            setPadding(dp(10), 0, dp(2), 0)
        }
        pluginHead.addView(pluginArrow)
        body.addView(pluginHead)
        val cardP = card().apply { visibility = android.view.View.GONE }
        pluginHead.setOnClickListener {
            val show = cardP.visibility != android.view.View.VISIBLE
            cardP.visibility = if (show) android.view.View.VISIBLE
                               else android.view.View.GONE
            pluginArrow.text = if (show) "⌄" else "›"
        }
        val pySub = pluginRow(cardP, "🐍 Python 插件", "统计中…",
            "引擎:Chaquopy 17.2.0 · Python 3.11\n已装 pip 包:requests、pycryptodome\n" +
            "py 源:api 以 .py 结尾的站点,下载缓存到本地后运行,支持 localProxy 海报代理。")
        val jsSub = pluginRow(cardP, "🟨 JS 插件", "统计中…",
            "引擎:系统 WebView(Chrome 内核)JS 引擎\n" +
            "js 源:api 以 .js 结尾的 CatVod 风格源(init/home/category/detail/search/play)," +
            "同步 req 桥接本地网络请求。")
        val jarSub = pluginRow(cardP, "☕ Jar 插件", "统计中…",
            "引擎:DexClassLoader 动态加载 jar(dex)\n" +
            "jar 源:api 为 csp_Xxx 的站点,jar 地址取配置 spider 字段,下载缓存后反射调用。\n" +
            "个别混淆 jar 或依赖其他壳子基类的 jar 可能跑不了。")
        val jarBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        jarBtnRow.addView(Ui.chip(this, "清理 Jar 缓存").apply {
            setOnClickListener {
                var n = 0
                listOf(File(filesDir, "jars"), File(codeCacheDir, "jar_opt")).forEach { d ->
                    d.listFiles()?.forEach { if (it.deleteRecursively()) n++ }
                }
                Toast.makeText(this@SettingsActivity,
                    if (n > 0) "已清理 $n 项 jar 缓存,下次进 jar 源重新下载" else "没有 jar 缓存",
                    Toast.LENGTH_SHORT).show()
                loadPluginStats(pySub, jsSub, jarSub)
            }
        })
        cardP.addView(jarBtnRow)
        body.addView(cardP)
        loadPluginStats(pySub, jsSub, jarSub)

        // ---- 存储 / 缓存(整块折叠,默认收起只显示标题行,点一下展开) ----
        val storageHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(16), dp(4), dp(8))
        }
        storageHead.addView(TextView(this).apply {
            text = "存储"; textSize = 17f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        val storageArrow = TextView(this).apply {
            text = "›"; textSize = 22f; setTextColor(Color.WHITE)
            setPadding(dp(10), 0, dp(2), 0)
        }
        storageHead.addView(storageArrow)
        body.addView(storageHead)
        val cardC = card().apply { visibility = android.view.View.GONE }
        storageHead.setOnClickListener {
            val show = cardC.visibility != android.view.View.VISIBLE
            cardC.visibility = if (show) android.view.View.VISIBLE
                               else android.view.View.GONE
            storageArrow.text = if (show) "⌄" else "›"
        }
        val cacheTv = TextView(this).apply {
            text = "缓存占用计算中…"; textSize = 14f
            setTextColor(Color.parseColor("#333333"))
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        cardC.addView(cacheTv)
        cardC.addView(hintLabel("清除不影响收藏、观看历史、接口配置和主题设置").apply {
            setPadding(0, dp(8), 0, 0)
        })
        val cacheBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        cacheBtnRow.addView(Ui.chip(this, "🧹 清除缓存", true).apply {
            setOnClickListener {
                android.app.AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("清除缓存")
                    .setMessage("清掉海报图片、py/js 源、jar 和更新包缓存?\n" +
                        "收藏、历史、接口配置、主题不会删,下次进源重新下载。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清除") { _, _ ->
                        thread {
                            val freed = clearAllCache()
                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread
                                Toast.makeText(this@SettingsActivity,
                                    "已清除缓存 ${fmtSize(freed)}", Toast.LENGTH_SHORT).show()
                                refreshCacheInfo(cacheTv)
                                loadPluginStats(pySub, jsSub, jarSub)
                            }
                        }
                    }
                    .show()
            }
        })
        cardC.addView(cacheBtnRow)
        body.addView(cardC)
        refreshCacheInfo(cacheTv)

        // ---- 关于(小字折叠,默认收起,点标题展开;检查更新常显) ----
        val aboutHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(16), dp(4), dp(8))
        }
        aboutHead.addView(TextView(this).apply {
            text = "关于"; textSize = 17f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        val aboutArrow = TextView(this).apply {
            text = "›"; textSize = 22f; setTextColor(Color.WHITE)
            setPadding(dp(10), 0, dp(2), 0)
        }
        aboutHead.addView(aboutArrow)
        body.addView(aboutHead)
        val card3 = card()
        val ver = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        } catch (e: Exception) { "1.0" }
        val aboutDetail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = android.view.View.GONE
        }
        aboutDetail.addView(TextView(this).apply {
            text = "崽儿壳子 v$ver"; textSize = 16f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
        })
        aboutHead.setOnClickListener {
            val show = aboutDetail.visibility != android.view.View.VISIBLE
            aboutDetail.visibility = if (show) android.view.View.VISIBLE
                                     else android.view.View.GONE
            aboutArrow.text = if (show) "⌄" else "›"
        }
        val updRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        updRow.addView(Ui.chip(this, "检查更新", true).apply {
            setOnClickListener { Updater.check(this@SettingsActivity, false) }
        })
        updRow.addView(TextView(this).apply {
            text = "启动时自动检查"; textSize = 14f
            setTextColor(Color.parseColor("#222222"))
            setPadding(dp(16), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        updRow.addView(Switch(this).apply {
            isChecked = prefs().getBoolean("auto_update", true)
            setOnCheckedChangeListener { _, on ->
                prefs().edit().putBoolean("auto_update", on).apply()
            }
        })
        card3.addView(updRow)
        aboutDetail.addView(TextView(this).apply {
            text = "纯壳,不内置接口。手动填 tvbox.json 配置地址后加载 py 源;" +
                "播放器双内核 ExoPlayer(Media3)/IJK,支持滑动快进、长按倍速、选集、屏显比例、收藏与最近观看。"
            textSize = 13f; setTextColor(Color.parseColor("#666666"))
            setPadding(0, dp(8), 0, 0)
        })
        card3.addView(aboutDetail)
        body.addView(card3)

        Ui.applyBarInsets(root)
        setContentView(root)
    }

    private fun dirSize(f: File?): Long {
        if (f == null || !f.exists()) return 0
        if (f.isFile) return f.length()
        return f.listFiles()?.sumOf { dirSize(it) } ?: 0
    }

    private fun fmtSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
        bytes >= 1024 -> String.format("%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /** 各类缓存占用:海报(内存+系统缓存)/源/jar/更新包。 */
    private fun cacheBreakdown(): List<Pair<String, Long>> {
        val update = dirSize(File(cacheDir, "update"))
        val sysCache = (dirSize(cacheDir) - update).coerceAtLeast(0) +
            dirSize(externalCacheDir)
        return listOf(
            "🖼 海报图片缓存" to (ImageLoader.memoryCacheBytes() + sysCache),
            "🐍🟨 py/js 源缓存" to dirSize(File(filesDir, "spiders")),
            "☕ jar 缓存" to (dirSize(File(filesDir, "jars")) +
                dirSize(File(codeCacheDir, "jar_opt"))),
            "⬆️ 更新包缓存" to update
        )
    }

    private fun refreshCacheInfo(tv: TextView) {
        thread {
            val parts = cacheBreakdown()
            val total = parts.sumOf { it.second }
            val text = parts.joinToString("\n") { "${it.first}:${fmtSize(it.second)}" } +
                "\n合计:${fmtSize(total)}"
            runOnUiThread {
                if (!isFinishing && !isDestroyed) tv.text = text
            }
        }
    }

    /** 一键清缓存,返回释放字节数。不碰收藏/历史/配置/主题/壁纸。 */
    private fun clearAllCache(): Long {
        val before = cacheBreakdown().sumOf { it.second }
        ImageLoader.clearMemoryCache()
        listOf(cacheDir, externalCacheDir,
            File(filesDir, "spiders"), File(filesDir, "jars"),
            File(codeCacheDir, "jar_opt")).forEach { d ->
            d?.listFiles()?.forEach { it.deleteRecursively() }
        }
        return (before - cacheBreakdown().sumOf { it.second }).coerceAtLeast(0)
    }

    /** 插件行:标题+状态副标题,点开展开/收起说明。返回副标题 TextView 供异步更新。 */
    private fun pluginRow(card: LinearLayout, title: String, sub: String,
                          detail: String): TextView {
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(2))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(TextView(this).apply {
            text = title; textSize = 16f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
        })
        val subTv = TextView(this).apply {
            text = sub; textSize = 13f
            setTextColor(Color.parseColor("#666666"))
            setPadding(0, dp(2), 0, 0)
        }
        texts.addView(subTv)
        head.addView(texts)
        val arrow = TextView(this).apply {
            text = "›"; textSize = 22f
            setTextColor(Color.parseColor("#999999"))
            setPadding(dp(10), 0, dp(2), 0)
        }
        head.addView(arrow)
        card.addView(head)
        val detailTv = TextView(this).apply {
            text = detail; textSize = 13f
            setTextColor(Color.parseColor("#555555"))
            setPadding(dp(4), dp(4), dp(4), dp(8))
            visibility = android.view.View.GONE
        }
        card.addView(detailTv)
        head.setOnClickListener {
            val show = detailTv.visibility != android.view.View.VISIBLE
            detailTv.visibility = if (show) android.view.View.VISIBLE
                                  else android.view.View.GONE
            arrow.text = if (show) "⌄" else "›"
        }
        return subTv
    }

    /** 后台拉当前配置统计 py/js/jar 源数量 + 本地缓存情况,回主线程更新副标题。 */
    private fun loadPluginStats(pySub: TextView, jsSub: TextView, jarSub: TextView) {
        val url = prefs().getString("config_url", "") ?: ""
        val spiderDir = File(filesDir, "spiders")
        val pyCache = spiderDir.listFiles { f -> f.name.endsWith(".py") }?.size ?: 0
        val jsCache = spiderDir.listFiles { f -> f.name.endsWith(".js") }?.size ?: 0
        val jarDir = File(filesDir, "jars")
        val jarFiles = jarDir.listFiles { f -> f.name.endsWith(".jar") }?.toList() ?: emptyList()
        val jarMb = jarFiles.sumOf { it.length() } / 1024.0 / 1024.0
        if (url.isEmpty()) {
            pySub.text = "Chaquopy 17.2.0 · 未设置接口 · 本地缓存 $pyCache 个"
            jsSub.text = "WebView JS 引擎 · 未设置接口 · 本地缓存 $jsCache 个"
            jarSub.text = "DexClassLoader · 未设置接口 · jar 缓存 ${jarFiles.size} 个"
            return
        }
        thread {
            var py = 0; var js = 0; var jar = 0; var other = 0; var err: String? = null
            try {
                val cfg = JSONObject(String(
                    SpiderManager.httpGetBytes(url, 15000), Charsets.UTF_8))
                val sites = cfg.optJSONArray("sites") ?: JSONArray()
                for (i in 0 until sites.length()) {
                    val api = sites.optJSONObject(i)?.optString("api") ?: continue
                    val a = api.substringBefore("?")
                    when {
                        a.endsWith(".py", true) -> py++
                        a.endsWith(".js", true) -> js++
                        a.startsWith("csp_") -> jar++
                        else -> other++
                    }
                }
            } catch (e: Exception) { err = e.message }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (err != null) {
                    pySub.text = "Chaquopy 17.2.0 · 配置拉取失败 · 本地缓存 $pyCache 个"
                    jsSub.text = "WebView JS 引擎 · 配置拉取失败 · 本地缓存 $jsCache 个"
                    jarSub.text = "DexClassLoader · 配置拉取失败 · jar 缓存 ${jarFiles.size} 个"
                } else {
                    pySub.text = "Chaquopy 17.2.0 · Python 3.11 · 当前配置 py 源 $py 个 · 缓存 $pyCache 个"
                    jsSub.text = "WebView JS 引擎 · 当前配置 js 源 $js 个 · 缓存 $jsCache 个"
                    jarSub.text = "DexClassLoader · 当前配置 jar 源 $jar 个 · " +
                        "jar 缓存 ${jarFiles.size} 个(${String.format("%.1f", jarMb)}MB)"
                }
            }
        }
    }

    private fun section(t: String) = TextView(this).apply {
        text = t; textSize = 17f; setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(4), dp(16), 0, dp(8))
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.round(Color.WHITE, 18, this@SettingsActivity)
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    private fun hintLabel(t: String) = TextView(this).apply {
        text = t; textSize = 13f; setTextColor(Color.parseColor("#666666"))
        setPadding(0, 0, 0, dp(8))
    }

    private fun speedRow(key: String, def: Float): HorizontalScrollView {
        val speeds = listOf(0.5f, 1f, 1.25f, 1.5f, 2f, 3f, 5f)
        val cur = prefs().getFloat(key, def)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun render(sel: Float) {
            row.removeAllViews()
            speeds.forEach { s ->
                val label = if (s == s.toInt().toFloat()) "${s.toInt()}x" else "${s}x"
                row.addView(Ui.chip(this, label, s == sel).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                        setMargins(0, 0, dp(8), 0) }
                    setOnClickListener {
                        prefs().edit().putFloat(key, s).apply()
                        render(s)
                    }
                })
            }
        }
        render(cur)
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun choiceRow(options: List<String>, cur: String,
                          onPick: (String) -> Unit): HorizontalScrollView {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun render(sel: String) {
            row.removeAllViews()
            options.forEach { o ->
                row.addView(Ui.chip(this, o, o == sel).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                        setMargins(0, 0, dp(8), 0) }
                    setOnClickListener { onPick(o); render(o) }
                })
            }
        }
        render(cur)
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun history(): JSONArray =
        try { JSONArray(prefs().getString("config_history", "[]")) }
        catch (e: Exception) { JSONArray() }

    private fun saveUrl(url: String) {
        prefs().edit().putString("config_url", url).apply()
        val old = history(); val out = JSONArray().put(url)
        for (i in 0 until old.length()) {
            val u = old.optString(i)
            if (u != url && out.length() < 10) out.put(u)
        }
        prefs().edit().putString("config_history", out.toString()).apply()
    }

    private fun renderHist() {
        histBox.removeAllViews()
        val cur = prefs().getString("config_url", "") ?: ""
        val h = history()
        if (h.length() == 0) {
            histBox.addView(TextView(this).apply {
                text = "暂无历史"; textSize = 13f
                setTextColor(Color.parseColor("#999999"))
            })
            return
        }
        for (i in 0 until h.length()) {
            val url = h.optString(i)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F2F2F2")); cornerRadius = dp(20).toFloat()
                }
                setPadding(dp(16), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    setMargins(0, 0, 0, dp(9)) }
            }
            row.addView(TextView(this).apply {
                text = url; textSize = 13f; maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setTextColor(if (url == cur) Color.parseColor("#1565C0")
                             else Color.parseColor("#333333"))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener {
                    saveUrl(url)
                    urlEdit.setText(url)
                    renderHist()
                    Toast.makeText(this@SettingsActivity,
                        "已切换,返回首页加载", Toast.LENGTH_SHORT).show()
                }
            })
            row.addView(TextView(this).apply {
                text = "🗑"; textSize = 17f
                setPadding(dp(10), dp(2), dp(10), dp(2))
                setOnClickListener {
                    val nh = JSONArray()
                    val c = history()
                    for (j in 0 until c.length())
                        if (c.optString(j) != url) nh.put(c.optString(j))
                    prefs().edit().putString("config_history", nh.toString()).apply()
                    renderHist()
                }
            })
            histBox.addView(row)
        }
    }
}
