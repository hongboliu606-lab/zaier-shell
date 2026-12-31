package com.zaier.shell

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import kotlin.concurrent.thread

/** 壁纸页:主题渐变壁纸 + 自定义图片地址 + 壁纸接口列表,点选设为壳子背景。 */
class WallpaperActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var gridBox: LinearLayout

    private fun prefs() = getSharedPreferences("zaier", MODE_PRIVATE)
    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.bgGradient()
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(14), dp(6))
        }
        topBar.addView(TextView(this).apply {
            text = "‹"; textSize = 30f; setTextColor(Color.WHITE)
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { finish() }
        })
        topBar.addView(Ui.label(this, "🖼 壁纸", 20f, true))
        root.addView(topBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(24))
        }
        scroll.addView(body); root.addView(scroll)

        status = TextView(this).apply {
            text = "点一张设为壳子背景"; textSize = 13f
            setTextColor(0xE6FFFFFF.toInt())
            setPadding(0, dp(2), 0, dp(10))
        }
        body.addView(status)

        // 主题渐变壁纸
        body.addView(Ui.label(this, "主题壁纸", 16f, true).apply {
            setPadding(0, dp(4), 0, dp(10)) })
        var row: LinearLayout? = null
        Ui.THEMES.forEachIndexed { i, t ->
            if (i % 3 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        setMargins(0, 0, 0, dp(12)) }
                }
                body.addView(row)
            }
            val card = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(150), 1f).apply {
                    setMargins(dp(4), 0, dp(4), 0) }
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.parseColor(t.top), Color.parseColor(t.mid),
                        Color.parseColor(t.bottom))).apply { cornerRadius = dp(16).toFloat() }
                setOnClickListener {
                    Ui.setTheme(this@WallpaperActivity, t.key)
                    prefs().edit().putBoolean("wallpaper_on", false).apply()
                    status.text = "已换主题壁纸: ${t.name}(返回生效)"
                    Toast.makeText(this@WallpaperActivity, "已设为${t.name}", Toast.LENGTH_SHORT).show()
                }
            }
            card.addView(TextView(this).apply {
                text = "${t.emoji}\n${t.name}"; gravity = Gravity.CENTER
                textSize = 15f; setTextColor(Color.WHITE)
                layoutParams = FrameLayout.LayoutParams(-1, -1)
            })
            row?.addView(card)
        }

        // 内置壁纸:本地生成不用联网,点一张立即生效记住
        body.addView(Ui.label(this, "内置壁纸(不用联网)", 16f, true).apply {
            setPadding(0, dp(10), 0, dp(10)) })
        var wRow: LinearLayout? = null
        Ui.WALLPAPERS.forEachIndexed { i, wp ->
            if (i % 3 == 0) {
                wRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        setMargins(0, 0, 0, dp(12)) }
                }
                body.addView(wRow)
            }
            val card = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(150), 1f).apply {
                    setMargins(dp(4), 0, dp(4), 0) }
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                        o.setRoundRect(0, 0, v.width, v.height, dp(16).toFloat())
                    }
                }
                setOnClickListener {
                    thread {
                        try {
                            val bmp = Ui.renderWallpaper(wp, 1080, 1920)
                            Ui.wallpaperFile(this@WallpaperActivity)
                                .outputStream().use {
                                    bmp.compress(
                                        android.graphics.Bitmap.CompressFormat.JPEG, 92, it)
                                }
                            prefs().edit().putBoolean("wallpaper_on", true)
                                .putString("wallpaper_name", wp.name).apply()
                            runOnUiThread {
                                Ui.applyBackground(this@WallpaperActivity, root)
                                status.text = "已换内置壁纸:${wp.name},返回看效果"
                                Toast.makeText(this@WallpaperActivity,
                                    "已设为${wp.name}", Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: Exception) {
                            runOnUiThread {
                                status.text = "壁纸设置失败:${e.message}" }
                        }
                    }
                }
            }
            card.addView(ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(-1, -1)
                setImageBitmap(Ui.renderWallpaper(wp, 270, 480))
            })
            card.addView(TextView(this).apply {
                text = "${wp.emoji} ${wp.name}"; gravity = Gravity.CENTER
                textSize = 13f; setTextColor(Color.WHITE)
                setShadowLayer(6f, 0f, 2f, 0xAA000000.toInt())
                layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                    setMargins(0, 0, 0, dp(8)) }
            })
            wRow?.addView(card)
        }

        // 自定义图片 / 壁纸接口
        body.addView(Ui.label(this, "图片壁纸", 16f, true).apply {
            setPadding(0, dp(10), 0, dp(10)) })
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(Color.WHITE, 18, this@WallpaperActivity)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val edit = EditText(this).apply {
            setText(prefs().getString("wallpaper_url", "") ?: "")
            hint = "图片地址,或壁纸接口地址(返回图片链接列表)"
            textSize = 14f
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 12, this@WallpaperActivity)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = 0; minimumHeight = 0
        }
        card.addView(edit)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        btnRow.addView(Ui.chip(this, "加载", true).apply {
            setOnClickListener {
                val u = edit.text.toString().trim()
                if (u.isEmpty()) {
                    Toast.makeText(this@WallpaperActivity, "先填地址", Toast.LENGTH_SHORT).show()
                } else {
                    prefs().edit().putString("wallpaper_url", u).apply()
                    loadWallpapers(u)
                }
            }
        })
        btnRow.addView(Ui.chip(this, "恢复主题背景").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                prefs().edit().putBoolean("wallpaper_on", false).apply()
                status.text = "已恢复主题背景(返回生效)"
            }
        })
        card.addView(btnRow)
        body.addView(card)

        gridBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        body.addView(gridBox)
        Ui.applyBarInsets(root)
        setContentView(root)

        val saved = prefs().getString("wallpaper_url", "") ?: ""
        if (saved.isNotEmpty()) loadWallpapers(saved)
    }

    /** 地址是图片直接预览一张;是接口则解析出图片链接列表。 */
    private fun loadWallpapers(url: String) {
        status.text = "正在加载壁纸…"
        thread {
            val urls = mutableListOf<String>()
            try {
                val bytes = SpiderManager.httpGetBytes(url, 20000)
                val text = String(bytes, Charsets.UTF_8)
                val found = Regex("https?://[^\"'\\s<>]+?\\.(?:jpg|jpeg|png|webp)(?:\\?[^\"'\\s<>]*)?",
                    RegexOption.IGNORE_CASE).findAll(text).map { it.value }.distinct().toList()
                if (found.isNotEmpty()) urls.addAll(found)
                else if (bytes.size > 1024) urls.add(url) // 本身就是图片
            } catch (e: Exception) {
                runOnUiThread { status.text = "壁纸加载失败: ${SpiderManager.describeError(e)}" }
                return@thread
            }
            runOnUiThread {
                if (urls.isEmpty()) { status.text = "没找到壁纸图片"; return@runOnUiThread }
                status.text = "共 ${urls.size} 张,点一张设为背景"
                renderGrid(urls.take(60))
            }
        }
    }

    private fun renderGrid(urls: List<String>) {
        gridBox.removeAllViews()
        var row: LinearLayout? = null
        urls.forEachIndexed { i, u ->
            if (i % 3 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                        setMargins(0, 0, 0, dp(12)) }
                }
                gridBox.addView(row)
            }
            val iv = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(0, dp(150), 1f).apply {
                    setMargins(dp(4), 0, dp(4), 0) }
                background = Ui.round(0x44000000, 16, this@WallpaperActivity)
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                        o.setRoundRect(0, 0, v.width, v.height, dp(16).toFloat())
                    }
                }
                setOnClickListener { setWallpaper(u) }
            }
            ImageLoader.load(iv, u)
            row?.addView(iv)
        }
    }

    private fun setWallpaper(url: String) {
        status.text = "正在下载壁纸…"
        thread {
            try {
                val bytes = SpiderManager.httpGetBytes(url, 30000)
                Ui.wallpaperFile(this).writeBytes(bytes)
                prefs().edit().putBoolean("wallpaper_on", true).apply()
                runOnUiThread {
                    status.text = "壁纸已设置,返回首页看效果"
                    Toast.makeText(this, "壁纸已设置", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "壁纸下载失败: ${SpiderManager.describeError(e)}" }
            }
        }
    }
}
