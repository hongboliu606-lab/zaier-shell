package com.zaier.shell

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import kotlin.concurrent.thread

/** 壁纸页:主题渐变 + 内置壁纸 + 本地图片(相册选图) + 图片地址/接口,点选设为壳子背景。 */
class WallpaperActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var gridBox: LinearLayout
    private lateinit var rootView: LinearLayout
    private lateinit var localPreview: ImageView
    private lateinit var localHint: TextView

    companion object { private const val REQ_LOCAL_WP = 71 }

    private fun prefs() = getSharedPreferences("zaier", MODE_PRIVATE)
    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.loadTheme(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        rootView = root
        Ui.applyBackground(this, root) // 当前壁纸(含本地图)直接当本页背景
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
                    Ui.applyBackground(this@WallpaperActivity, rootView)
                    refreshLocalCard()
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
                                .putString("wallpaper_source", "file")
                                .putString("wallpaper_name", wp.name).apply()
                            runOnUiThread {
                                Ui.applyBackground(this@WallpaperActivity, rootView)
                                refreshLocalCard()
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

        // 本地图片:相册选图做壁纸,存壳子本地记住,重启还在;
        // 单独存文件,换回内置/主题壁纸后这张还在,点预览能再用回来
        body.addView(Ui.label(this, "本地图片", 16f, true).apply {
            setPadding(0, dp(10), 0, dp(10)) })
        val localCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(Color.WHITE, 18, this@WallpaperActivity)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        localPreview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(-1, dp(170))
            background = Ui.round(0x22000000, 14, this@WallpaperActivity)
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, dp(14).toFloat())
                }
            }
            setOnClickListener { useLocalWallpaper() }
        }
        localCard.addView(localPreview)
        localHint = TextView(this).apply {
            textSize = 13f; setTextColor(Color.parseColor("#666666"))
            setPadding(0, dp(10), 0, 0)
        }
        localCard.addView(localHint)
        localCard.addView(Ui.chip(this, "🖼 添加本地图片", true).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(0, dp(12), 0, 0) }
            setOnClickListener { pickLocalImage() }
        })
        body.addView(localCard)
        refreshLocalCard()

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
                Ui.applyBackground(this@WallpaperActivity, rootView)
                refreshLocalCard()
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

    /** 打开相册/文件选一张本地图片。 */
    private fun pickLocalImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_MIME_TYPES,
                arrayOf("image/jpeg", "image/png", "image/webp"))
        }
        try { startActivityForResult(intent, REQ_LOCAL_WP) }
        catch (e: Exception) {
            Toast.makeText(this, "打不开图片选择器:${e.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_LOCAL_WP || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        status.text = "正在保存本地图片壁纸…"
        thread {
            try {
                saveLocalWallpaper(uri)
                prefs().edit().putBoolean("wallpaper_on", true)
                    .putString("wallpaper_source", "local")
                    .putString("wallpaper_name", "本地图片").apply()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Ui.applyBackground(this, rootView)
                    refreshLocalCard()
                    status.text = "已设为本地图片壁纸,返回首页看效果"
                    Toast.makeText(this, "壁纸已设置", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed)
                        status.text = "本地图片设置失败,换一张试试:${e.message}"
                }
            }
        }
    }

    /** 选中的图缩到最长边1920、按相册方向转正,存壳子本地(重启还在)。 */
    private fun saveLocalWallpaper(uri: Uri) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        } ?: throw IllegalStateException("读不到这张图片")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
            throw IllegalStateException("这不是能用的图片")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1920)
            sample *= 2
        var bmp = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null,
                BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IllegalStateException("读不到这张图片")
        // 相册竖拍照片带方向标记,不转正壁纸会躺倒
        try {
            val deg = contentResolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
            if (deg != 0f) {
                val m = Matrix().apply { postRotate(deg) }
                val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                if (rotated !== bmp) { bmp.recycle(); bmp = rotated }
            }
        } catch (e: Exception) { }
        Ui.localWallpaperFile(this).outputStream().use {
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, it)
        }
        bmp.recycle()
    }

    /** 点本地图预览:把存着的本地图再设回壁纸(换过内置/主题后也能换回)。 */
    private fun useLocalWallpaper() {
        if (!Ui.localWallpaperFile(this).exists()) { pickLocalImage(); return }
        prefs().edit().putBoolean("wallpaper_on", true)
            .putString("wallpaper_source", "local")
            .putString("wallpaper_name", "本地图片").apply()
        Ui.applyBackground(this, rootView)
        refreshLocalCard()
        status.text = "已换回本地图片壁纸,返回首页看效果"
    }

    /** 刷新本地图预览和当前状态说明。 */
    private fun refreshLocalCard() {
        if (!::localPreview.isInitialized) return
        val f = Ui.localWallpaperFile(this)
        if (f.exists() && f.length() > 0) {
            try {
                val bmp = BitmapFactory.decodeFile(f.absolutePath,
                    BitmapFactory.Options().apply { inSampleSize = 4 })
                if (bmp != null) localPreview.setImageBitmap(bmp)
            } catch (e: Exception) { }
            val using = prefs().getBoolean("wallpaper_on", false) &&
                prefs().getString("wallpaper_source", "") == "local"
            localHint.text = if (using) "当前壁纸就是这张本地图片,点「添加本地图片」可换一张"
            else "已存一张本地图片,点上面的图就能设为壁纸"
        } else {
            localPreview.setImageBitmap(null)
            localHint.text = "还没添加,点下面按钮从相册选一张做壁纸"
        }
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
                prefs().edit().putBoolean("wallpaper_on", true)
                    .putString("wallpaper_source", "file").apply()
                runOnUiThread {
                    Ui.applyBackground(this, rootView)
                    refreshLocalCard()
                    status.text = "壁纸已设置,返回首页看效果"
                    Toast.makeText(this, "壁纸已设置", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "壁纸下载失败: ${SpiderManager.describeError(e)}" }
            }
        }
    }
}
