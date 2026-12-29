package com.zaier.shell

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.widget.*
import org.json.JSONArray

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
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#A8D8D0"), Color.parseColor("#3FA97C"),
                    Color.parseColor("#2E8B74")))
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

        // ---- 接口 ----
        body.addView(section("接口"))
        val card1 = card()
        card1.addView(hintLabel("配置源地址 (tvbox.json),手动输入,壳子不内置接口"))
        urlEdit = EditText(this).apply {
            setText(prefs().getString("config_url", "") ?: "")
            hint = "https://…/tvbox.json"; textSize = 14f
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 12, this@SettingsActivity)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = 0; minimumHeight = 0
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
        card1.addView(hintLabel("配置历史(点选切换,🗑删除)").apply {
            setPadding(0, dp(18), 0, dp(8))
        })
        histBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card1.addView(histBox)
        body.addView(card1)
        renderHist()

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
        card2.addView(autoRow)
        body.addView(card2)

        // ---- 关于 ----
        body.addView(section("关于"))
        val card3 = card()
        val ver = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        } catch (e: Exception) { "1.0" }
        card3.addView(TextView(this).apply {
            text = "崽儿壳子 v$ver"; textSize = 16f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
        })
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
        card3.addView(TextView(this).apply {
            text = "纯壳,不内置接口。手动填 tvbox.json 配置地址后加载 py 源;" +
                "播放器双内核 ExoPlayer(Media3)/IJK,支持滑动快进、长按倍速、选集、屏显比例、收藏与最近观看。"
            textSize = 13f; setTextColor(Color.parseColor("#666666"))
            setPadding(0, dp(8), 0, 0)
        })
        body.addView(card3)

        Ui.applyBarInsets(root)
        setContentView(root)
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
