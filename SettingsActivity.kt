package com.zaier.shell
// 设置页(主页样式网格/大图在个性设置里切换,默认网格)

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/**
 * 设置页(按 FongMi 参考图):渐变背景 + 大标题,
 * 半透明深色圆角行:配置管理(单独页,内含点播/直播/本地源导入)/壁纸/播放设置/插件/个性设置/备份恢复/DoH/缓存/版本/关于,
 * 点行进子面板(复用原有全部功能),底部影视/直播/设置导航。
 * 存储:SharedPreferences "zaier"(接口/播放/主题/DoH 等)+"zaier_store"(收藏/历史/进度)。
 */
class SettingsActivity : Activity() {
    private fun prefs() = getSharedPreferences("zaier", MODE_PRIVATE)
    private fun dp(v: Int) = Ui.dp(this, v)
    // 本页所有延时回调统一走这个 Handler:onDestroy 一把清掉
    // (批量检测超时、下载进度每秒刷新都挂这里,不留引用拖住已销毁的页面)。
    private val uiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val detectToken = Any() // 批量检测单站超时的清理标记
    /** 按 sp 算像素:AbsoluteSizeSpan 只有 dp/px 两种,dp 不跟系统字号缩放,
     *  换算成 px 时带上系统缩放,底栏字跟着系统大字走。 */
    private fun spPx(sp: Float): Int =
        android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, sp,
            resources.displayMetrics).toInt().coerceAtLeast(1)

    override fun onDestroy() {
        detectSeq++ // 作废未完成的批量检测回调
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private lateinit var body: LinearLayout
    private lateinit var scrollView: ScrollView
    private var mainScrollY = 0
    private lateinit var titleTv: TextView
    private var inPanel = false
    private var panelName = "" // 当前子面板名
    private var fromConfig = false // 从配置管理页进的子面板,返回先回配置管理页

    // 子面板控件引用(异步回调刷新用)
    private var urlEdit: EditText? = null
    private var liveEditRef: EditText? = null
    private var histBox: LinearLayout? = null
    private var pySub: TextView? = null
    private var jsSub: TextView? = null
    private var jarSub: TextView? = null
    private var cacheTv: TextView? = null
    private var cacheRowVal: TextView? = null
    private var localBox: LinearLayout? = null
    private var detectBox: LinearLayout? = null
    private var detectTv: TextView? = null
    private var detectSeq = 0 // 批量检测作废标记(停止/重开)
    // 导出备份时设的密码(留空=null=明文);选完文件写完立刻清,不常驻
    private var pendingExportPassword: String? = null

    companion object {
        private const val REQ_EXPORT = 41
        private const val REQ_IMPORT = 42
        private const val REQ_OCR = 43
        private const val REQ_IMPORT_VOD = 44
        private const val REQ_IMPORT_LIVE = 45
        private const val REQ_PY_FILE = 46
        private const val REQ_PY_TREE = 47
        private const val REQ_JS_FILE = 48
        private const val REQ_JS_TREE = 49
        private const val REQ_EXPORT_CRASH = 50
    }

    /** 选本地 json/txt/m3u 文件导入接口/直播。 */
    private fun pickImportFile(kind: String) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                "application/json", "text/plain", "text/*",
                "audio/x-mpegurl", "application/x-mpegurl",
                "application/octet-stream"))
        }
        try {
            startActivityForResult(intent,
                if (kind == "vod") REQ_IMPORT_VOD else REQ_IMPORT_LIVE)
        } catch (e: Exception) {
            Toast.makeText(this, "打不开文件选择器:${e.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    /** 输入框后面的文件夹图标:直播页点选本地文件导入。 */
    private fun importIcon(kind: String) = TextView(this).apply {
        text = "📂"; textSize = 22f; gravity = Gravity.CENTER
        setPadding(dp(10), dp(4), dp(2), dp(4))
        contentDescription = "导入文件"
        setOnClickListener { pickImportFile(kind) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this) // 崩溃日志(幂等;主页那边 Ui.loadTheme 里也装)
        Ui.loadTheme(this)
        SpiderManager.initCtx(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        Ui.applyBackground(this, root)

        // 顶栏:设置大标题(导出/导入在备份恢复行里,顶上不再放快捷键)
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(18), dp(18), dp(10))
        }
        titleTv = TextView(this).apply {
            text = "设置"; textSize = 26f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            setOnClickListener { if (inPanel) backFromPanel() }
        }
        top.addView(titleTv)
        root.addView(top)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        scrollView = scroll
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(20))
        }
        scroll.addView(body)
        root.addView(scroll)

        // 底部导航:影视 / 直播 / 设置
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(3), dp(16), dp(6))
        }
        bottom.addView(navBtn("🎬", "影视", false) { finish() })
        bottom.addView(navBtn("📺", "直播", false) {
            startActivity(Intent(this, LiveActivity::class.java)) })
        bottom.addView(navBtn("⚙", "设置", true) { if (inPanel) backFromPanel() })
        root.addView(bottom)

        Ui.applyBarInsets(root)
        setContentView(root)
        showMain()
        if (intent.getStringExtra("open_panel") == "个性设置") {
            intent.removeExtra("open_panel")
            showPanel("个性设置") { panelTheme(it) }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!inPanel && ::body.isInitialized) showMain() // 壁纸/接口等值回来刷新
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (inPanel) backFromPanel() else super.onBackPressed()
    }

    /** 子面板返回:从配置管理进的先回配置管理页,否则回设置主页原位置。 */
    private fun backFromPanel() {
        if (fromConfig && panelName != "配置管理") showConfigPage()
        else showMain()
    }

    private fun navBtn(sym: String, label: String, selected: Boolean,
                       act: () -> Unit) = TextView(this).apply {
        // 字号按 sp 换算(原来 dp 写死,系统调大字号底栏不跟着大)
        text = android.text.SpannableString("$sym\n${Ui.t(this@SettingsActivity, label)}").apply {
                    setSpan(android.text.style.AbsoluteSizeSpan(
                        spPx(16f), false), 0, sym.length, 0)
                    setSpan(android.text.style.AbsoluteSizeSpan(
                        spPx(11f), false), sym.length + 1, length, 0)
                }
        contentDescription = Ui.t(this@SettingsActivity, label) +
            if (selected) ",当前页" else ""
                gravity = Gravity.CENTER; includeFontPadding = false; setLineSpacing(0f, 1.05f)
        setTextColor(if (selected) Ui.BG_DARK else Color.WHITE)
        if (selected) background = Ui.round(Color.WHITE, 16, this@SettingsActivity)
        setPadding(0, dp(3), 0, dp(3))
        // 底栏高跟着系统字号涨一点,大字不裁(正常字号还是44dp)
        layoutParams = LinearLayout.LayoutParams(0,
            (dp(44) * (resources.displayMetrics.scaledDensity /
                resources.displayMetrics.density)).toInt()
                .coerceIn(dp(44), dp(66)), 1f)
            .apply { setMargins(dp(22), 0, dp(22), 0) }
        setOnClickListener { act() }
    }

    /** 半透明深色圆角行背景。 */
    private fun rowBg(): GradientDrawable = GradientDrawable().apply {
        setColor((Ui.CARD and 0x00FFFFFF) or 0x8C000000.toInt())
        cornerRadius = dp(10).toFloat()
    }

    /**
     * 主列表一行:左标签 + 右值(可空),可选右侧小方块按钮(历史/刷新)。
     * 返回右值 TextView 供异步刷新。
     */
    private fun menuRow(label: String, value: String, side: String? = null,
                        sideAct: (() -> Unit)? = null,
                        parent: LinearLayout = body,
                        sideDesc: String? = null,
                        act: () -> Unit): TextView {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, 0, 0, dp(14)) }
        }
        val main = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rowBg()
            setPadding(dp(20), dp(17), dp(16), dp(17))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            // 整行一个读屏说明:标题+当前值,里面两个字不再逐个念
            contentDescription = Ui.t(this@SettingsActivity, label) +
                if (value.isNotEmpty())
                    "," + Ui.t(this@SettingsActivity, value) else ""
            setOnClickListener { act() }
        }
        main.addView(TextView(this).apply {
            text = Ui.t(this@SettingsActivity, label); textSize = 18f
            setTextColor(Color.WHITE)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        val valTv = TextView(this).apply {
            text = Ui.t(this@SettingsActivity, value); textSize = 15f
            setTextColor(Color.WHITE)
            alpha = 0.9f; gravity = Gravity.END
            maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(dp(14), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        main.addView(valTv)
        wrap.addView(main)
        if (side != null) {
            wrap.addView(TextView(this).apply {
                text = side; textSize = 19f; setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = rowBg()
                setPadding(dp(16), dp(15), dp(16), dp(15))
                layoutParams = LinearLayout.LayoutParams(-2, -1).apply {
                    setMargins(dp(10), 0, 0, 0) }
                contentDescription = sideDesc ?: when (side) {
                    "⟳" -> "刷新"; "🕐" -> "历史"; else -> label
                }
                setOnClickListener { sideAct?.invoke() }
            })
        }
        parent.addView(wrap)
        return valTv
    }

    private val dohOptions = listOf(
        "off" to "关闭",
        "ali" to "悠哉阿里DNS",
        "tencent" to "悠哉v4v6腾讯DNS",
        "tencent_link" to "悠哉链接腾讯DNS",
        "dns114" to "悠哉v4一一四DNS",
        "lndl" to "LNDL移动v4v6DNS",
        "dns360" to "悠哉360DNS",
        "google" to "悠哉谷歌DNS")

    private fun dohName(): String =
        if (!prefs().contains("doh") &&
            prefs().getBoolean("direct_first", true))
            "悠哉v4v6腾讯DNS(直连默认)"
        else dohOptions.firstOrNull {
            it.first == prefs().getString("doh", "off") }?.second ?: "关闭"

    /** DoH 单选弹窗(参考图样式:圆角白卡+单选圈+取消)。 */
    private fun showDohDialog() {
        val cur = prefs().getString("doh", "off") ?: "off"
        val names = dohOptions.map { it.second }.toTypedArray()
        val sel = dohOptions.indexOfFirst { it.first == cur }.coerceAtLeast(0)
        android.app.AlertDialog.Builder(this)
            .setTitle("DoH")
            .setSingleChoiceItems(names, sel) { dlg, which ->
                val (key, name) = dohOptions[which]
                prefs().edit().putString("doh", key).apply()
                SpiderManager.clearDohCache()
                Toast.makeText(this, "DoH 已设为:$name", Toast.LENGTH_SHORT).show()
                dlg.dismiss()
                if (!inPanel) showMain()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun versionName(): String = try {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
    } catch (e: Exception) { "1.0" }

    /** 主列表(参考图顺序)。 */
    private fun showMain() {
        // 选档/开关/回车后刷新停留在当前位置,不滚回顶部;从子面板返回恢复主列表位置
        val keepY = if (::scrollView.isInitialized)
            (if (inPanel) mainScrollY else scrollView.scrollY) else 0
        inPanel = false
        panelName = ""; fromConfig = false
        titleTv.text = Ui.t(this, "设置")
        titleTv.contentDescription = Ui.t(this, "设置")
        body.removeAllViews()
        // 配置管理:像壁纸一样点开进单独页,不在设置页展开
        menuRow("配置管理", "") { showConfigPage() }
        val wp = prefs().getString("wallpaper_url", "") ?: ""
        menuRow("壁纸", if (wp.isEmpty()) "${Ui.theme.emoji} ${Ui.theme.name}" else wp,
            "⟳", {
                Ui.applyBackground(this, body.rootView)
                Toast.makeText(this, "壁纸已刷新", Toast.LENGTH_SHORT).show()
                showMain()
            }, sideDesc = "刷新壁纸") {
            startActivity(Intent(this, WallpaperActivity::class.java))
        }
        menuRow("播放设置", "") { showPanel("播放设置") { panelPlay(it) } }
        menuRow("个性设置", "") { // 右侧主题名去掉(爸爸画圈),壁纸行保留
            showPanel("个性设置") { panelTheme(it) } }
        menuRow("备份恢复", "") { showPanel("备份恢复") { panelBackup(it) } }
        menuRow("DoH", dohName()) { showDohDialog() }
        // 代理收进直连优先栏,点开才显示
        menuRow("直连优先",
            (if (prefs().getBoolean("direct_first", true)) "开" else "关") +
                " · 代理 " + ShellProxy.summary(this)) {
            showPanel("直连优先") { panelDirect(it) } }
        // 下拉刷新开关已挪进个性设置,设置主页不再单独占一栏
        // 插件行在下载正上方(爸爸定的位置)
        menuRow("插件", "") { showPanel("插件") { panelPlugins(it) } }
        val dlN = Downloader.downloadingCount()
        menuRow("下载", if (dlN > 0) "$dlN 个下载中" else "") {
            showPanel("下载") { panelDownload(it) } }
        cacheRowVal = menuRow("缓存", "计算中…") {
            showPanel("缓存") { panelCache(it) } }
        refreshCacheRow()
        menuRow("版本", versionName()) { showPanel("版本") { panelVersion(it) } }
        menuRow("关于", "mobile-arm64_v8a") { showPanel("关于") { panelAbout(it) } }
        if (::scrollView.isInitialized && keepY > 0)
            scrollView.post { if (!isDestroyed) scrollView.scrollTo(0, keepY) }
    }

    /** 配置管理单独页:里面点播/直播/本地源导入原样三行,顺序照旧;
     *  返回回设置主页原位置。 */
    private fun showConfigPage() {
        showPanel("配置管理") { box ->
            val cfg = prefs().getString("config_url", "") ?: ""
            menuRow("点播", if (cfg.isEmpty()) "未设置接口" else cfg, "🕐",
                { showPanel("接口历史") { panelHist(it) } },
                parent = box, sideDesc = "接口历史") {
                showVodDialog()
            }
            val live = prefs().getString("live_url", "") ?: ""
            menuRow("直播", if (live.isEmpty()) "用接口 lives" else live, "🕐",
                { showPanel("直播") { panelLive(it) } }, // 时钟保留:进原直播页
                parent = box, sideDesc = "直播订阅") {
                showLiveDialog() // 点行和点播一样弹输入框弹窗
            }
            menuRow("本地源导入", "", parent = box) {
                showPanel("本地源导入") { panelLocal(it) } }
        }
    }

    /** 子面板:标题变「‹ 名称」,内容填进 body,点标题/返回回上一页。 */
    private fun showPanel(name: String, build: (LinearLayout) -> Unit) {
        if (!inPanel && ::scrollView.isInitialized) mainScrollY = scrollView.scrollY
        if (!inPanel) fromConfig = false
        if (panelName == "配置管理" && name != "配置管理") fromConfig = true
        inPanel = true
        panelName = name
        titleTv.text = "‹ " + Ui.t(this, name)
        titleTv.contentDescription = Ui.t(this, name) + ",点标题返回"
        body.removeAllViews()
        build(body)
        if (::scrollView.isInitialized) scrollView.post { if (!isDestroyed) scrollView.scrollTo(0, 0) }
    }

    // ---------- 点播:点行弹窗输入配置(定版样式) ----------
    /** 点「点播」弹输入框弹窗:标题点播+输入框(文件夹在框内右侧导入本地接口)+取消/确定。 */
    private fun showVodDialog() {
        val edit = EditText(this).apply {
            setText(prefs().getString("config_url", "") ?: "")
            hint = "输入配置地址"; textSize = 14f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 10, this@SettingsActivity)
            // 右侧留出文件夹图标的位置,图标在输入框里面
            setPadding(dp(12), dp(8), dp(48), dp(8))
            minHeight = 0; minimumHeight = 0
            layoutParams = FrameLayout.LayoutParams(-1, dp(46))
        }
        urlEdit = edit
        val inputBox = FrameLayout(this).apply {
            addView(edit)
            addView(TextView(this@SettingsActivity).apply {
                text = "📂"; textSize = 20f; gravity = Gravity.CENTER
                setPadding(dp(8), dp(4), dp(10), dp(4))
                contentDescription = "导入本地接口文件"
                layoutParams = FrameLayout.LayoutParams(-2, -1,
                    Gravity.END or Gravity.CENTER_VERTICAL)
                setOnClickListener { pickImportFile("vod") }
            })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(14))
            addView(TextView(this@SettingsActivity).apply {
                text = "点播"; textSize = 20f
                setTextColor(Color.parseColor("#222222"))
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(14))
            })
            addView(inputBox)
            addView(TextView(this@SettingsActivity).apply {
                text = "点输入框里的📂导入本地接口文件"; textSize = 12f
                setTextColor(Color.parseColor("#999999"))
                setPadding(0, dp(8), 0, 0)
            })
        }
        val dlg = android.app.AlertDialog.Builder(this)
            .setView(box)
            .create()
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(16), 0, 0)
        }
        btnRow.addView(Ui.chip(this, "取消").apply {
            setOnClickListener { dlg.dismiss() }
        })
        btnRow.addView(Ui.chip(this, "确定", true).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                val u = edit.text.toString().trim()
                if (u.isEmpty()) {
                    Toast.makeText(this@SettingsActivity, "先输入接口地址",
                        Toast.LENGTH_SHORT).show()
                } else {
                    // 确定=保存并加载,直接回首页强制加载新接口
                    saveUrl(u)
                    prefs().edit().putBoolean("force_reload_config", true).apply()
                    Toast.makeText(this@SettingsActivity, "已保存,回首页加载新接口",
                        Toast.LENGTH_SHORT).show()
                    dlg.dismiss()
                    startActivity(Intent(this@SettingsActivity,
                        MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    })
                    finish()
                }
            }
        })
        box.addView(btnRow)
        dlg.show()
    }


    /** 点「直播」弹和点播同款弹窗:标题直播+输入框(文件夹在框内右侧导入本地直播文件)+取消/确定。
     *  确定=保存订阅并进直播页加载;留空确定=清空订阅,用接口 lives。 */
    private fun showLiveDialog() {
        val edit = EditText(this).apply {
            setText(prefs().getString("live_url", "") ?: "")
            hint = "输入直播订阅地址"; textSize = 14f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 10, this@SettingsActivity)
            setPadding(dp(12), dp(8), dp(48), dp(8))
            minHeight = 0; minimumHeight = 0
            layoutParams = FrameLayout.LayoutParams(-1, dp(46))
        }
        liveEditRef = edit
        val inputBox = FrameLayout(this).apply {
            addView(edit)
            addView(TextView(this@SettingsActivity).apply {
                text = "📂"; textSize = 20f; gravity = Gravity.CENTER
                setPadding(dp(8), dp(4), dp(10), dp(4))
                contentDescription = "导入本地直播文件"
                layoutParams = FrameLayout.LayoutParams(-2, -1,
                    Gravity.END or Gravity.CENTER_VERTICAL)
                setOnClickListener { pickImportFile("live") }
            })
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(18), dp(22), dp(14))
            addView(TextView(this@SettingsActivity).apply {
                text = "直播"; textSize = 20f
                setTextColor(Color.parseColor("#222222"))
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(14))
            })
            addView(inputBox)
            addView(TextView(this@SettingsActivity).apply {
                text = "点输入框里的📂导入本地直播文件,留空用接口 lives"
                textSize = 12f
                setTextColor(Color.parseColor("#999999"))
                setPadding(0, dp(8), 0, 0)
            })
        }
        val dlg = android.app.AlertDialog.Builder(this)
            .setView(box)
            .create()
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(16), 0, 0)
        }
        btnRow.addView(Ui.chip(this, "取消").apply {
            setOnClickListener { dlg.dismiss() }
        })
        btnRow.addView(Ui.chip(this, "确定", true).apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                val u = edit.text.toString().trim()
                if (u.isEmpty()) prefs().edit().remove("live_url").apply()
                else prefs().edit().putString("live_url", u).apply()
                Toast.makeText(this@SettingsActivity, "已保存,去直播页加载",
                    Toast.LENGTH_SHORT).show()
                dlg.dismiss()
                startActivity(Intent(this@SettingsActivity,
                    LiveActivity::class.java))
                finish()
            }
        })
        box.addView(btnRow)
        dlg.show()
    }

    /** 接口历史:点播行旁时钟图标进来,开关切换/删除照旧。 */
    private fun panelHist(body: LinearLayout) {
        val card1 = card()
        card1.addView(TextView(this).apply {
            text = "接口历史(开关切换,🗑删除)"; textSize = 15f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        })
        val hb = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        histBox = hb
        card1.addView(hb)
        body.addView(card1)
        renderHist()
    }

    // ---------- 本地源导入(设置主页单独一栏)+批量检测 ----------
    private fun panelLocal(body: LinearLayout) {
        // 本地源导入:单体 py / py 文件夹 / JS 包 / JS 批量(文件夹)
        val cardLocal = card()
        // 整块默认折叠只露标题,点标题才展开导入按钮和说明
        val localContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        cardLocal.addView(TextView(this).apply {
            text = "▸ " + Ui.t(this@SettingsActivity, "本地源导入(自己加源)"); textSize = 15f
            contentDescription = "本地源导入,已折叠,点开展开"
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(4))
            setOnClickListener {
                val open = localContent.visibility != View.VISIBLE
                localContent.visibility = if (open) View.VISIBLE else View.GONE
                text = (if (open) "▾ " else "▸ ") +
                    Ui.t(this@SettingsActivity, "本地源导入(自己加源)")
                contentDescription = "本地源导入," +
                    if (open) "已展开,点收起" else "已折叠,点开展开"
            }
        })
        localContent.addView(hintLabel(
            "导入的 py/JS 源会排在源列表最前面(📁标记),没填接口也能用。" +
            "JS 包用现有 JS 引擎(WebView/QuickJS)跑 CatVod 风格源;" +
            "壳子没有 Node 引擎,依赖 Node 内置模块(fs/http/crypto等)或 npm 包的" +
            "NodeJS 包跑不了,导入和批量检测时会明确提示。"))
        fun importBtn(label: String, req: Int, tree: Boolean) =
            Ui.chip(this, label).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4)) }
                setOnClickListener { pickLocalSource(req, tree) }
            }
        localContent.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(importBtn("导入.py文件", REQ_PY_FILE, false))
            addView(importBtn("导入.py文件夹", REQ_PY_TREE, true))
        })
        localContent.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(importBtn("导入JS包", REQ_JS_FILE, false))
            addView(importBtn("批量导入JS包", REQ_JS_TREE, true))
        })
        val lb = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        localBox = lb
        localContent.addView(lb)
        cardLocal.addView(localContent)
        body.addView(cardLocal)
        renderLocalSources()

        // 批量检测当前接口(+本地源)
        val cardDetect = card()
        cardDetect.addView(TextView(this).apply {
            text = "批量检测当前接口"; textSize = 15f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        })
        cardDetect.addView(hintLabel(
            "逐站加载并拉分类,看哪些站能用。站多时要等一会儿,可中途停止。"))
        val dtv = TextView(this).apply {
            text = ""; textSize = 13f
            setTextColor(Color.parseColor("#555555"))
            setPadding(0, dp(4), 0, dp(6))
        }
        detectTv = dtv
        val dRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dRow.addView(Ui.chip(this, "▶ 开始批量检测", true).apply {
            setOnClickListener { startBatchDetect() }
        })
        dRow.addView(Ui.chip(this, "停止").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                detectSeq++
                uiHandler.removeCallbacksAndMessages(detectToken)
                dtv.text = "已停止检测"
            }
        })
        cardDetect.addView(dRow)
        cardDetect.addView(dtv)
        val db = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        detectBox = db
        cardDetect.addView(db)
        body.addView(cardDetect)
    }

    /** 选本地源文件/文件夹。 */
    private fun pickLocalSource(req: Int, tree: Boolean) {
        val intent = if (tree) Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            else Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
        try { startActivityForResult(intent, req) }
        catch (e: Exception) {
            Toast.makeText(this, "打不开文件选择器:${e.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    /** 已导入本地源列表:名称+类型+删除。 */
    private fun renderLocalSources() {
        val lb = localBox ?: return
        lb.removeAllViews()
        val arr = LocalSources.registry(this)
        if (arr.length() == 0) {
            lb.addView(TextView(this).apply {
                text = "还没有导入本地源"; textSize = 13f
                setTextColor(Color.parseColor("#999999"))
            })
            return
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val key = o.optString("key")
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F2F2F2"))
                    cornerRadius = dp(16).toFloat()
                }
                setPadding(dp(16), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    setMargins(0, 0, 0, dp(8)) }
            }
            row.addView(TextView(this).apply {
                text = o.optString("name") + "  ·  " +
                    if (o.optString("kind") == "py") "🐍 py" else "🟨 JS"
                textSize = 14f; maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.parseColor("#333333"))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            row.addView(TextView(this).apply {
                text = "🗑"; textSize = 17f
                contentDescription = "删除这个本地源"
                setPadding(dp(10), dp(2), dp(10), dp(2))
                setOnClickListener {
                    LocalSources.remove(this@SettingsActivity, key)
                    prefs().edit().putBoolean("force_reload_config", true).apply()
                    renderLocalSources()
                    Toast.makeText(this@SettingsActivity, "已删除本地源",
                        Toast.LENGTH_SHORT).show()
                }
            })
            lb.addView(row)
        }
    }

    /**
     * 批量检测当前接口全部站点+本地源:逐站 loadSpider 后拉 homeContent,
     * 6 站并发、单站 15 秒超时,结果逐行更新(✓能用/△空/✕失败原因)。
     */
    private fun startBatchDetect() {
        val seq = ++detectSeq
        val url = prefs().getString("config_url", "") ?: ""
        detectTv?.text = "正在拉接口站列表…"
        detectBox?.removeAllViews()
        thread {
            var cfg = JSONObject()
            var fetchErr: String? = null
            if (url.isNotEmpty()) {
                try {
                    cfg = SpiderManager.parseConfig(
                        SpiderManager.httpGetBytes(url, 15000))
                    SpiderManager.saveConfigName(this, url, cfg.optString("name", ""))
                } catch (e: Exception) { fetchErr = SpiderManager.describeError(e) }
            }
            val spiderJar = cfg.optString("spider", "")
            val sites = mutableListOf<JSONObject>()
            val seen = mutableSetOf<String>()
            val locals = LocalSources.sites(this)
            for (i in 0 until locals.length()) locals.optJSONObject(i)?.let {
                if (seen.add(it.optString("key"))) sites.add(it) }
            val cfgSites = cfg.optJSONArray("sites") ?: JSONArray()
            for (i in 0 until cfgSites.length()) cfgSites.optJSONObject(i)?.let {
                if (seen.add(it.optString("key"))) sites.add(it) }
            runOnUiThread {
                if (isFinishing || isDestroyed || seq != detectSeq) return@runOnUiThread
                if (sites.isEmpty()) {
                    detectTv?.text = if (fetchErr != null) "接口拉取失败:$fetchErr"
                        else "没有可检测的站(先填接口或导入本地源)"
                    return@runOnUiThread
                }
                runBatchDetect(seq, url, spiderJar, sites)
            }
        }
    }

    private fun runBatchDetect(seq: Int, configUrl: String, spiderJar: String,
                               sites: List<JSONObject>) {
        val box = detectBox ?: return
        val tv = detectTv ?: return
        box.removeAllViews()
        val rows = sites.map { site ->
            val row = TextView(this).apply {
                text = "⏳ " + site.optString("name", site.optString("key"))
                textSize = 13f; maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(Color.parseColor("#666666"))
                setPadding(0, dp(3), 0, dp(3))
            }
            box.addView(row); row
        }
        var done = 0; var ok = 0; var empty = 0; var fail = 0; var skip = 0
        var inFlight = 0; var next = 0
        uiHandler.removeCallbacksAndMessages(detectToken) // 上一轮超时先清掉
        fun progress() {
            tv.text = "检测中 $done/${sites.size} · ✓能用 $ok · △空 $empty · " +
                "✕失败 $fail" + if (skip > 0) " · 跳过 $skip" else ""
            if (done >= sites.size)
                tv.text = "检测完成 ${sites.size} 站 · ✓能用 $ok · △空 $empty · " +
                    "✕失败 $fail" + if (skip > 0) " · 跳过 $skip" else ""
        }
        fun launch() {
            while (inFlight < 6 && next < sites.size && seq == detectSeq) {
                val idx = next++
                val site = sites[idx]
                val key = site.optString("key", "site$idx")
                val name = site.optString("name", key)
                val api = site.optString("api").substringBefore("?")
                if (!api.endsWith(".py") && !api.endsWith(".js") &&
                    !api.endsWith(".hjs") && !api.startsWith("csp_")) {
                    done++; skip++
                    rows[idx].text = "➖ $name · 类型不支持,跳过"
                    progress(); continue
                }
                inFlight++
                var finished = false
                fun finish(mark: String, msg: String, color: String) {
                    if (finished) return
                    finished = true; inFlight--; done++
                    if (seq != detectSeq) return
                    when (mark) { "✓" -> ok++; "△" -> empty++; else -> fail++ }
                    rows[idx].text = "$mark $name" +
                        if (msg.isNotEmpty()) " · $msg" else ""
                    rows[idx].setTextColor(Color.parseColor(color))
                    progress(); launch()
                }
                // 单站超时;带标记,停止/重开/销毁时整批清掉
                uiHandler.postDelayed(Runnable {
                    finish("✕", "超时(15秒)", "#C62828")
                }, detectToken, 15000)
                SpiderManager.loadSpider(this, key,
                    SpiderManager.apiUrlOf(site, configUrl, spiderJar),
                    SpiderManager.extOf(site)) { err ->
                    if (finished || seq != detectSeq) return@loadSpider
                    if (err != null) { finish("✕", err.take(80), "#C62828"); return@loadSpider }
                    SpiderManager.callNoCache(key, "homeContent",
                        JSONArray().put(true)) { result, callErr ->
                        if (finished || seq != detectSeq) return@callNoCache
                        val cls = result?.optJSONArray("class")?.length() ?: 0
                        val list = result?.optJSONArray("list")?.length() ?: 0
                        when {
                            result != null && (cls > 0 || list > 0) ->
                                finish("✓", "分类$cls" +
                                    if (list > 0) " · 推荐$list" else "", "#2E7D32")
                            result != null -> finish("△", "返回为空", "#EF6C00")
                            else -> finish("✕",
                                SpiderManager.resultError(result, callErr, "无返回")
                                    .take(80), "#C62828")
                        }
                    }
                }
            }
        }
        progress(); launch()
    }

    // ---------- 直播:订阅地址 ----------
    private fun panelLive(body: LinearLayout) {
        val cardLive = card()
        val liveEdit = EditText(this).apply {
            setText(prefs().getString("live_url", "") ?: "")
            hint = "https://…/live.m3u"; textSize = 14f
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 12, this@SettingsActivity)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = 0; minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        liveEditRef = liveEdit
        cardLive.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(liveEdit)
            addView(importIcon("live"))
        })
        val liveBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        liveBtnRow.addView(Ui.chip(this, "保存并加载", true).apply {
            setOnClickListener {
                prefs().edit().putString("live_url",
                    liveEdit.text.toString().trim()).apply()
                Toast.makeText(this@SettingsActivity, "已保存,去直播页加载",
                    Toast.LENGTH_SHORT).show()
                // 直接进直播页加载新订阅
                startActivity(Intent(this@SettingsActivity,
                    LiveActivity::class.java))
                finish()
            }
        })
        liveBtnRow.addView(Ui.chip(this, "清空").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                prefs().edit().remove("live_url").apply()
                liveEdit.setText("")
                Toast.makeText(this@SettingsActivity, "直播订阅已清空",
                    Toast.LENGTH_SHORT).show()
            }
        })
        cardLive.addView(liveBtnRow)
        cardLive.addView(hintLabel("留空则用接口 lives 字段").apply {
            setPadding(0, dp(12), 0, 0) })
        body.addView(cardLive)
    }

    // ---------- 个性设置(主题卡已移除,主题在壁纸页选) ----------
    // 每项和播放设置同款:单独白底圆角行「标题 · 当前值 ›」,点开选项
    private fun panelTheme(body: LinearLayout) {
        fun section(title: String, cur: String,
                    build: (LinearLayout, (String) -> Unit) -> Unit) {
            val c = card()
            val (head, arrow) = foldHead(Ui.t(this@SettingsActivity,
                if (cur.isEmpty()) title else "$title · $cur"))
            val titleTv = head.getChildAt(0) as TextView
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(0, dp(6), 0, 0)
            }
            head.setPadding(0, dp(2), 0, dp(2))
            head.setOnClickListener { toggleFold(box, arrow) }
            build(box) { v ->
                val t = Ui.t(this@SettingsActivity,
                    if (v.isEmpty()) title else "$title · $v")
                titleTv.text = t
                head.contentDescription = t +
                    if (box.visibility == View.VISIBLE)
                        ",已展开,点收起" else ",已折叠,点开展开"
            }
            c.addView(head); c.addView(box)
            body.addView(c)
        }
        fun switchSection(title: String, key: String, def: Boolean = true,
                          hint: String? = null) {
            section(title, if (prefs().getBoolean(key, def)) "开" else "关") { box, setCur ->
                if (hint != null) box.addView(hintLabel(hint))
                box.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(this@SettingsActivity).apply {
                        text = Ui.t(this@SettingsActivity, title); textSize = 15f
                        setTextColor(Color.parseColor("#222222"))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    })
                    addView(Switch(this@SettingsActivity).apply {
                        contentDescription = title + "开关"
                        isChecked = prefs().getBoolean(key, def)
                        setOnCheckedChangeListener { _, on ->
                            prefs().edit().putBoolean(key, on).apply()
                            setCur(if (on) "开" else "关")
                        }
                    })
                })
            }
        }
        // 主页样式:网格/影院切换,和底栏影院切换共用 home_style
        val bigNow = prefs().getString("home_style", "grid") == "big"
        section("模式切换", if (bigNow) "影院模式" else "影视模式") { box, setCur ->
            box.addView(hintLabel("影视模式是普通海报墙,影院模式是全屏大海报+三排小海报,和底栏同步"))
            box.addView(choiceRow(listOf("影视模式", "影院模式"),
                if (bigNow) "影院模式" else "影视模式") { pick ->
                prefs().edit().putString("home_style",
                    if (pick == "影院模式") "big" else "grid").apply()
                setCur(pick)
                Toast.makeText(this, Ui.t(this, "模式切换") + ":" +
                    Ui.t(this, pick), Toast.LENGTH_SHORT).show()
            })
        }
        switchSection("下拉刷新", "pull_refresh", true,
            "主页顶部下拉刷新当前分类")
        // 语言:中文/英文切换
        val curLang = if (prefs().getString("ui_lang", "zh") == "en")
            "English" else "中文"
        section("语言", curLang) { box, setCur ->
            box.addView(hintLabel("界面语言(源站剧名/分类不翻;长说明文字仍是中文)"))
            box.addView(choiceRow(listOf("中文", "English"), curLang) { pick ->
                val v = if (pick == "English") "en" else "zh"
                if (v != prefs().getString("ui_lang", "zh")) {
                    prefs().edit().putString("ui_lang", v).apply()
                    Toast.makeText(this, if (v == "en") "Language: English"
                        else "语言:中文", Toast.LENGTH_SHORT).show()
                    intent.putExtra("open_panel", "个性设置")
                    recreate()
                }
            })
        }
        // 图片:大小/清晰度
        val sizeMap = mapOf("小 · 4列" to "small", "中 · 3列" to "medium",
            "大 · 2列" to "large")
        val qualityMap = mapOf("省流" to "saver", "标准" to "standard",
            "高清" to "hd")
        fun curSize() = sizeMap.entries.firstOrNull {
            it.value == prefs().getString("poster_size", "medium") }?.key
            ?: "中 · 3列"
        fun curQuality() = qualityMap.entries.firstOrNull {
            it.value == prefs().getString("image_quality", "standard") }?.key
            ?: "标准"
        section("🖼 图片", "${curSize()}/${curQuality()}") { box, setCur ->
            box.addView(hintLabel("图片大小(首页网格列数)"))
            box.addView(choiceRow(sizeMap.keys.toList(), curSize()) { pick ->
                prefs().edit().putString("poster_size", sizeMap[pick]).apply()
                setCur("$pick/${curQuality()}")
                Toast.makeText(this, "图片大小:$pick,回主页生效",
                    Toast.LENGTH_SHORT).show()
            })
            box.addView(hintLabel("图片显示清晰度(省流省流量,高清最清晰)").apply {
                setPadding(0, dp(16), 0, dp(8)) })
            box.addView(choiceRow(qualityMap.keys.toList(), curQuality()) { pick ->
                val v = qualityMap[pick] ?: "standard"
                prefs().edit().putString("image_quality", v).apply()
                ImageLoader.setQuality(v)
                setCur("${curSize()}/$pick")
                Toast.makeText(this, "图片清晰度:$pick,回主页生效",
                    Toast.LENGTH_SHORT).show()
            })
        }
        // 壁纸透明度:档位调壁纸图淡浓,立即生效记住(底下透主题色)
        val alphaNow = prefs().getInt("wallpaper_alpha", 100)
        section("壁纸透明度", "$alphaNow%") { box, setCur ->
            box.addView(hintLabel("数字越小壁纸越淡,100%是不透明(没设壁纸图时看不出变化)"))
            box.addView(choiceRow(listOf("100%", "80%", "60%", "40%", "20%", "10%", "5%", "0%"),
                "$alphaNow%") { pick ->
                val v = pick.removeSuffix("%").toIntOrNull() ?: 100
                prefs().edit().putInt("wallpaper_alpha", v).apply()
                setCur(pick)
                Ui.applyBackground(this@SettingsActivity, body.rootView)
                Toast.makeText(this, "壁纸透明度:$pick", Toast.LENGTH_SHORT).show()
            })
        }
        // 重置 App:弹确认,确认才执行,只保留壳
        section("重置 App", "") { box, _ ->
            box.addView(hintLabel("只保留壳,接口/历史/收藏/设置/缓存全清,点之前先确认"))
            box.addView(Ui.chip(this, "重置 App").apply {
                setTextColor(Color.parseColor("#C62828"))
                layoutParams = LinearLayout.LayoutParams(-2, -2)
                setOnClickListener {
                    val en = Ui.lang(this@SettingsActivity) == "en"
                    android.app.AlertDialog.Builder(this@SettingsActivity)
                        .setTitle(if (en) "Reset App?" else "重置 App?")
                        .setMessage(if (en)
                            "Only the empty shell remains, like first launch. " +
                            "This clears:\n• VOD/live sources and history\n" +
                            "• Favorites, watch history and progress\n" +
                            "• All settings, cache and local sources\n" +
                            "• Downloaded voice-translate models\n" +
                            "Files in the public Download folder are kept."
                        else
                            "重置后只保留壳,回到第一次打开的空壳样子。会清掉:\n" +
                            "• 点播/直播接口和接口历史\n" +
                            "• 收藏、观看历史、播放进度\n" +
                            "• 全部设置、缓存、本地导入的源\n" +
                            "• 下载的语音翻译模型\n" +
                            "公共下载文件夹里的文件不删。")
                        .setNegativeButton(if (en) "Cancel" else "取消", null)
                        .setPositiveButton(if (en) "Reset" else "确认重置") { _, _ ->
                            listOf("zaier", "zaier_store", "catvod").forEach {
                                getSharedPreferences(it, MODE_PRIVATE)
                                    .edit().clear().commit() }
                            listOf(filesDir, cacheDir, codeCacheDir,
                                noBackupFilesDir, externalCacheDir,
                                getExternalFilesDir(null)).forEach { dir ->
                                dir?.listFiles()?.forEach { it.deleteRecursively() }
                            }
                            try {
                                android.webkit.CookieManager.getInstance()
                                    .removeAllCookies(null)
                                android.webkit.WebStorage.getInstance().deleteAllData()
                            } catch (e: Exception) { }
                            Ui.loadTheme(this@SettingsActivity)
                            Toast.makeText(this@SettingsActivity,
                                if (en) "Reset done" else "已重置,恢复出厂",
                                Toast.LENGTH_LONG).show()
                            startActivity(Intent(this@SettingsActivity,
                                MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_CLEAR_TASK
                            })
                            finish()
                        }
                        .show()
                }
            })
        }
    }

    // ---------- 播放设置 ----------
    private fun panelPlay(body: LinearLayout) {
        // 每项单独一个折叠板块:默认收起只露标题+当前选择,点开才选
        fun section(title: String, cur: String,
                    parent: LinearLayout = body,
                    build: (LinearLayout, (String) -> Unit) -> Unit) {
            val c = card()
            val (head, arrow) = foldHead(Ui.t(this@SettingsActivity, "$title · $cur"))
            val titleTv = head.getChildAt(0) as TextView
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(0, dp(6), 0, 0)
            }
            head.setPadding(0, dp(2), 0, dp(2))
            head.setOnClickListener { toggleFold(box, arrow) }
            build(box) { v ->
                val t = Ui.t(this@SettingsActivity, "$title · $v")
                titleTv.text = t
                head.contentDescription = t +
                    if (box.visibility == View.VISIBLE)
                        ",已展开,点收起" else ",已折叠,点开展开"
            }
            c.addView(head); c.addView(box)
            parent.addView(c)
        }
        fun speedText(v: Float) =
            if (v == v.toInt().toFloat()) "${v.toInt()}x" else "${v}x"
        fun switchSection(title: String, key: String, def: Boolean = true) {
            section(title, if (prefs().getBoolean(key, def)) "开" else "关") { box, setCur ->
                box.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(this@SettingsActivity).apply {
                        text = Ui.t(this@SettingsActivity, title); textSize = 15f
                        setTextColor(Color.parseColor("#222222"))
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    })
                    addView(Switch(this@SettingsActivity).apply {
                        contentDescription = title + "开关"
                        isChecked = prefs().getBoolean(key, def)
                        setOnCheckedChangeListener { _, on ->
                            prefs().edit().putBoolean(key, on).apply()
                            setCur(if (on) "开" else "关")
                        }
                    })
                })
            }
        }
        val curPlayer = when (prefs().getString("default_player", "exo")) {
            "ijk" -> "IJK"; "mpv" -> "MPV"; else -> "EXO" }
        section("默认播放内核", curPlayer) { box, setCur ->
            box.addView(hintLabel("全屏菜单也可切换"))
            box.addView(choiceRow(listOf("EXO", "IJK", "MPV"), curPlayer) { v ->
                prefs().edit().putString("default_player", v.lowercase()).apply()
                setCur(v)
            })
        }
        val curRender = if (prefs().getString("render_mode", "surface") == "texture")
            "兼容渲染" else "标准渲染"
        section("画面渲染", curRender) { box, setCur ->
            box.addView(hintLabel("标准渲染省电、帧更准、支持HDR(推荐);兼容渲染画面跟界面一起动," +
                "个别手机黑屏/闪屏/小窗异常时换它试试。只对EXO详情小屏/全屏/直播生效," +
                "IJK/MPV固定标准渲染;改完重新进播放生效。"))
            box.addView(choiceRow(listOf("标准渲染", "兼容渲染"), curRender) { v ->
                prefs().edit().putString("render_mode",
                    if (v == "兼容渲染") "texture" else "surface").apply()
                setCur(v)
            })
        }
        var curPreload = when (prefs().getString("preload_mode", "standard")) {
            "off" -> "关闭预载"; "strong" -> "强力预载"; else -> "标准预载" }
        var preloadSec = prefs().getInt("preload_seconds", 90).coerceIn(20, 100)
        section("播放预载", "$curPreload · ${preloadSec}秒") { box, setCur ->
            box.addView(hintLabel("标准预载:播当前集时后台预解析下一集,直播预拉上下台清单(默认);" +
                "强力预载再按下面秒数预热下一集开头,切集更快,多耗一点流量;" +
                "关闭预载省流量,切集时现解析。秒数也是当前播放的预载缓冲时长," +
                "越长越抗卡、越耗流量。改完下次播放/换台生效。"))
            box.addView(choiceRow(listOf("关闭预载", "标准预载", "强力预载"),
                curPreload) { v ->
                curPreload = v
                prefs().edit().putString("preload_mode", when (v) {
                    "关闭预载" -> "off"; "强力预载" -> "strong"; else -> "standard"
                }).apply()
                setCur("$curPreload · ${preloadSec}秒")
            })
            val secLabel = TextView(this).apply {
                text = "预载时长:${preloadSec}秒"; textSize = 15f
                setTextColor(Color.parseColor("#222222"))
                setPadding(0, dp(12), 0, 0)
            }
            box.addView(secLabel)
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@SettingsActivity).apply {
                    text = "20秒"; textSize = 13f
                    setTextColor(Color.parseColor("#666666"))
                })
                addView(SeekBar(this@SettingsActivity).apply {
                    contentDescription = "预载时长滑动条,20到100秒"
                    max = 80
                    progress = preloadSec - 20
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    setOnSeekBarChangeListener(object :
                        SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(sb: SeekBar?, p: Int,
                                                       fromUser: Boolean) {
                            if (!fromUser) return
                            // 5秒一档,滑起来不乱跳
                            preloadSec = 20 + ((p + 2) / 5) * 5
                            if (progress != preloadSec - 20)
                                progress = preloadSec - 20
                            secLabel.text = "预载时长:${preloadSec}秒"
                            prefs().edit().putInt("preload_seconds", preloadSec)
                                .apply()
                            setCur("$curPreload · ${preloadSec}秒")
                        }
                        override fun onStartTrackingTouch(sb: SeekBar?) { }
                        override fun onStopTrackingTouch(sb: SeekBar?) { }
                    })
                })
                addView(TextView(this@SettingsActivity).apply {
                    text = "100秒"; textSize = 13f
                    setTextColor(Color.parseColor("#666666"))
                })
            })
        }
        val curJs = if (prefs().getString("js_engine", "webview") == "quickjs")
            "QuickJS" else "WebView"
        section("JS 源引擎", curJs) { box, setCur ->
            box.addView(hintLabel("WebView 兼容最好;QuickJS 更轻,失败自动回退"))
            box.addView(choiceRow(listOf("WebView", "QuickJS"), curJs) { v ->
                prefs().edit().putString("js_engine", v.lowercase()).apply()
                setCur(v)
            })
        }
        section("默认倍速", speedText(prefs().getFloat("default_speed", 1f))) { box, setCur ->
            box.addView(hintLabel("进播放时"))
            box.addView(speedRow("default_speed", 1f) { setCur(speedText(it)) })
        }
        section("长按倍速", speedText(prefs().getFloat("longpress_speed", 3f))) { box, setCur ->
            box.addView(hintLabel("长按屏幕快进,松手恢复"))
            box.addView(speedRow("longpress_speed", 3f) { setCur(speedText(it)) })
        }
        // 默认画幅已移除(爸爸:没用);全屏画幅按钮保留,选了仍记住
        val histOn = prefs().getBoolean("history_enabled", true)
        section("🕐 历史记录",
            "${if (histOn) "开" else "关"} · ${Store.recentCount(this)}条") { box, setCur ->
            val histLabel = TextView(this).apply {
                text = "关=不记观看列表(记忆播放/搜索记录单独开关,不受影响),最多30条,当前 ${Store.recentCount(this@SettingsActivity)} 条"
                textSize = 15f
                setTextColor(Color.parseColor("#222222"))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(histLabel)
                addView(Switch(this@SettingsActivity).apply {
                    contentDescription = "历史记录开关"
                    isChecked = histOn
                    setOnCheckedChangeListener { _, on ->
                        prefs().edit().putBoolean("history_enabled", on).apply()
                        if (!on) Store.clearTraces(this@SettingsActivity) // 无痕清旧痕迹
                        setCur("${if (on) "开" else "关"} · " +
                            "${Store.recentCount(this@SettingsActivity)}条")
                        Toast.makeText(this@SettingsActivity,
                            if (on) "历史记录已开启" else "观看历史已关,记忆播放/搜索记录照常",
                            Toast.LENGTH_SHORT).show()
                    }
                })
            })
            box.addView(Ui.chip(this, "清空观看历史").apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    setMargins(0, dp(12), 0, 0) }
                setOnClickListener {
                    Store.clearRecent(this@SettingsActivity)
                    histLabel.text = "最多30条,当前 0 条"
                    setCur("${if (prefs().getBoolean("history_enabled", true)) "开" else "关"} · 0条")
                    Toast.makeText(this@SettingsActivity, "观看历史已清空",
                        Toast.LENGTH_SHORT).show()
                }
            })
        }
        // 搜索记录单独开关:与观看历史分开,关观看历史(无痕)不影响它
        switchSection("🔎 搜索记录", "search_history_enabled")
        // 去广告:摘掉 m3u8 里插进来的广告段,画面里烧死的广告水印去不掉
        switchSection("🚫 去广告", "adblock")
        switchSection("全屏按视频比例自动横竖屏", "auto_orientation")
        switchSection("播完自动播放下一集", "auto_next")
        switchSection("记忆播放进度(下次续播)", "resume_play")
        // 切换时间间隔:一条线路放不出来等几秒自动切下一条/切源
        val curInterval = prefs().getInt("switch_interval_sec", 10)
        section("⏱ 切换时间间隔", "${curInterval}秒") { box, setCur ->
            box.addView(hintLabel("自动切线路/切源等待秒数"))
            box.addView(choiceRow(listOf("5秒", "10秒", "15秒", "20秒", "30秒"),
                "${curInterval}秒") { v ->
                prefs().edit().putInt("switch_interval_sec",
                    v.removeSuffix("秒").toInt()).apply()
                setCur(v)
            })
        }
        // 语音/字幕翻译:爸爸说先放着,默认整行折叠藏起,点开才见开关+语言,
        // 功能原样保留(全屏⋮菜单也能开;模型首次开启下载一次)。
        val voiceLang = VoiceTranslate.langOf(this)
        val voiceCard = card()
        val (voiceHead, voiceArrow) = foldHead("🎙 语音/字幕翻译(先放着)")
        voiceHead.setPadding(0, dp(2), 0, dp(2))
        val voiceBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }
        voiceHead.setOnClickListener { toggleFold(voiceBox, voiceArrow) }
        voiceCard.addView(voiceHead); voiceCard.addView(voiceBox)
        body.addView(voiceCard)
        section("🎙 语音/字幕翻译",
            "${if (VoiceTranslate.isOn(this)) "开" else "关"} · ${voiceLang.name}→中文",
            parent = voiceBox) { box, setCur ->
            box.addView(hintLabel("外语说话、外语字幕轨、烧死在画面里的字幕(OCR认底部)都翻成中文," +
                "全屏底部出字幕,语音延迟约2~4秒。语音只对 EXO 内核有效;" +
                "每种语言首次开启下载一次识别模型(日语约48MB/英语约40MB/韩语约82MB,国内镜像)。"))
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@SettingsActivity).apply {
                    text = "语音翻译"; textSize = 15f
                    setTextColor(Color.parseColor("#222222"))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                addView(Switch(this@SettingsActivity).apply {
                    contentDescription = "语音/字幕翻译开关"
                    isChecked = VoiceTranslate.isOn(this@SettingsActivity) ||
                        VoiceTranslate.isSubOn(this@SettingsActivity)
                    setOnCheckedChangeListener { _, on ->
                        prefs().edit().putBoolean("voice_translate_on", on).apply()
                        VoiceTranslate.setSubOn(this@SettingsActivity, on)
                        if (!on) VoiceTranslate.stop()
                        setCur("${if (on) "开" else "关"} · " +
                            "${VoiceTranslate.langOf(this@SettingsActivity).name}→中文")
                    }
                })
            })
            box.addView(choiceRow(listOf("日语", "英语", "韩语"), voiceLang.name) { v ->
                val code = when (v) { "英语" -> "en"; "韩语" -> "ko"; else -> "ja" }
                prefs().edit().putString("voice_lang", code).apply()
                setCur("${if (VoiceTranslate.isOn(this)) "开" else "关"} · $v→中文")
            })
        }
    }

    // ---------- 插件(设置页单独一栏,只留已接入的) ----------
    private fun panelPlugins(body: LinearLayout) {
        val cardP = card()
        cardP.addView(hintLabel("长按任意插件可选择更新或移除;有更新时 ✓ 会变成 ⬆️," +
            "点两下更新图标就能更新。插件都内置在壳子里,不能单独卸载/更新," +
            "移除是停用+清理它的数据,更新随壳子在线更新一起到。"))
        pySub = pluginRow(cardP, "🐍 Python 插件", "统计中…",
            "引擎:Chaquopy 17.2.0 · Python 3.11\n已装 pip 包:requests、pycryptodome\n" +
            "py 源:api 以 .py 结尾的站点,下载缓存到本地后运行,支持 localProxy 海报代理。")
        jsSub = pluginRow(cardP, "🟨 JS 插件", "统计中…",
            "引擎:系统 WebView(Chrome 内核)JS 引擎,或 QuickJS(播放设置里切换)\n" +
            "js 源:api 以 .js 结尾的 CatVod 风格源(init/home/category/detail/search/play)," +
            "同步 req 桥接本地网络请求。")
        jarSub = pluginRow(cardP, "☕ Jar 插件", "统计中…",
            "引擎:DexClassLoader 动态加载 jar(dex)\n" +
            "jar 源:api 为 csp_Xxx 的站点,jar 地址取配置 spider 字段,下载缓存后反射调用。\n" +
            "个别混淆 jar 或依赖其他壳子基类的 jar 可能跑不了。")
        pluginRow(cardP, "🟩 NodeJS 插件", "⚠️ 未接入 · 没有 Node 引擎,JS包走现有JS引擎",
            "壳子没有 Node 运行时,依赖 Node 内置模块(fs/http/crypto/child_process等)" +
            "或 npm 包的 NodeJS 包跑不了。\n" +
            "能跑的 JS 包:CatVod 风格 JS 源(export default / module.exports 的 spider)," +
            "在设置→本地源导入里「导入JS包/批量导入JS包」," +
            "用现有 WebView/QuickJS 引擎运行;跑不了的导入和批量检测时会明确提示原因。")
        pluginRow(cardP, "🎬 MPV 插件", "✅ 已接入 · 全屏内核可选 MPV(安卓8.0+)",
            "libmpv 1.1.0(Maven dev.jdtech.mpv:libmpv,含 FFmpeg)。\n" +
            "播放设置默认内核或全屏菜单「内核」里选 MPV;硬解/软解、倍速、选集、" +
            "记忆进度、请求头、壳子代理(http)都已接。格式兼容比 EXO/IJK 更广。\n" +
            "代价:安装包变大;GPL-3.0 许可。")
        pluginRow(cardP, "⚡ QuickJS 插件", "✅ 已接入 · JS 源可选引擎",
            "app.cash.quickjs 0.9.2。播放设置「JS 源引擎」切到 QuickJS 后," +
            "js 源改用 QuickJS 同步执行(async/await 剥掉后跑同步 req 桥);" +
            "加载失败自动回退 WebView,不影响进站。\n" +
            "适合纯 req+JSON 的源;依赖浏览器 API/cheerio 的源请用 WebView。")
        pluginRow(cardP, "🔤 OCR 插件", "✅ 已接入 · 选图识字提取接口地址",
            "ML Kit 中文文字识别(离线,模型随包)。点下面「OCR 选图识字」选一张" +
            "截图/图片,识别出的文字和网址可复制;识别到网址可一键设为点播接口。")
        pluginRow(cardP, "🔳 二维码插件", "✅ 已接入 · 网盘扫码登录线路出码",
            "ZXing core 3.6.0(纯 Java,约 0.5MB,本地生成不联网)。\n" +
            "夸父/优汐/嘟嘟等网盘线路需要扫码登录时,壳子生成真二维码弹窗," +
            "扫好点重试播放;以前是空白图根本扫不了。")
        // 语音/字幕翻译插件行:爸爸说先放着,默认折叠藏起,点开才见这一行,
        // 功能原样保留(再点行展开详情)。
        val voicePluginBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val (vpHead, vpArrow) = foldHead("🎙 语音/字幕翻译插件(先放着)")
        vpHead.setPadding(dp(4), dp(13), dp(4), dp(13))
        vpHead.setOnClickListener { toggleFold(voicePluginBox, vpArrow) }
        cardP.addView(vpHead); cardP.addView(voicePluginBox)
        pluginRow(voicePluginBox, "🎙 语音/字幕翻译插件",
            "✅ 已接入 · 说话+外语字幕翻中文出字幕(全屏调节菜单开)",
            "Vosk 离线识别 + ML Kit 离线翻译,声音不出手机。\n" +
            "全屏播放点 ⋮ → 语音翻译打开,底部出中文字幕,延迟约2~4秒。\n" +
            "只对 EXO 内核有效;语言(日/英/韩)在播放设置里换," +
            "每种语言首次开启下载一次识别模型(日语约48MB/英语约40MB/韩语约82MB," +
            "走国内镜像),翻译模型约30MB由 ML Kit 下载。\n" +
            "背景音乐大、多人抢话时识别会打折。")
        val ocrBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        ocrBtnRow.addView(Ui.chip(this, "🔤 OCR 选图识字").apply {
            setOnClickListener { pickOcrImage() }
        })
        cardP.addView(ocrBtnRow)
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
                    if (n > 0) "已清理 $n 项 jar 缓存,下次进 jar 源重新下载"
                    else "没有 jar 缓存", Toast.LENGTH_SHORT).show()
                loadPluginStats()
            }
        })
        cardP.addView(jarBtnRow)
        body.addView(cardP)
        loadPluginStats()
        checkPluginUpdates() // 真查各插件最新版,有更新 ✓ 变 ⬆️
    }

    // ---------- 备份恢复 ----------
    private fun panelBackup(body: LinearLayout) {
        val c = card()
        c.addView(hintLabel("备份收藏、观看历史、记忆进度、接口与全部设置到 JSON 文件;" +
            "恢复时选该文件导入覆盖。"))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        row.addView(Ui.chip(this, "⬆ 导出备份", true).apply {
            setOnClickListener { exportBackup() } })
        row.addView(Ui.chip(this, "⬇ 导入恢复").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(10), 0, 0, 0) }
            setOnClickListener { importBackup() }
        })
        c.addView(row)
        // 崩溃日志:保留最近几次,导出成文本(照导出备份一样选位置存,可存下载文件夹)
        c.addView(hintLabel("崩溃日志保留最近${CrashLog.MAX_KEEP}次," +
            "共 ${CrashLog.count(this)} 条;导出成文本文件存到你选的位置").apply {
            setPadding(0, dp(16), 0, dp(8)) })
        c.addView(Ui.chip(this, "🧾 导出崩溃日志").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2)
            setOnClickListener { exportCrashLog() }
        })
        body.addView(c)
    }

    private fun exportCrashLog() {
        if (CrashLog.count(this) == 0) {
            Toast.makeText(this, Ui.t(this, "还没有崩溃日志"),
                Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "zaier-crash-log.txt")
        }
        try { startActivityForResult(intent, REQ_EXPORT_CRASH) }
        catch (e: Exception) {
            Toast.makeText(this, "打不开文件选择器:${e.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    private fun backupJson(): JSONObject {
        fun dump(prefName: String): JSONObject {
            val o = JSONObject()
            getSharedPreferences(prefName, MODE_PRIVATE).all.forEach { (k, v) ->
                o.put(k, v)
            }
            return o
        }
        return JSONObject()
            .put("app", "zaier-shell")
            .put("version", versionName())
            .put("zaier", dump("zaier"))
            .put("zaier_store", dump("zaier_store"))
    }

    /** 导出备份:先弹框可选设密码(留空=照旧明文JSON;设了 PBKDF2+AES-GCM 加密)。 */
    private fun exportBackup() {
        fun pwdEdit(hint: String) = EditText(this).apply {
            this.hint = Ui.t(this@SettingsActivity, hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        val pwd1 = pwdEdit("留空=不加密(明文JSON);设了密码,导入时必须输对,忘了找不回")
        val pwd2 = pwdEdit("再输一次确认")
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(pwd1); addView(pwd2)
        }
        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle(Ui.t(this, "设置备份密码"))
            .setView(box)
            .setNegativeButton(Ui.t(this, "取消"), null)
            .setPositiveButton(Ui.t(this, "导出备份"), null)
            .show()
        // 自己接确定键:两次不一样时不关框,让爸爸改对了再走
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener {
                val p1 = pwd1.text.toString()
                if (p1.isNotEmpty() && p1 != pwd2.text.toString()) {
                    Toast.makeText(this, Ui.t(this, "两次密码不一样"),
                        Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                pendingExportPassword = p1.ifEmpty { null }
                dlg.dismiss()
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (p1.isEmpty()) "application/json" else "text/plain"
                    putExtra(Intent.EXTRA_TITLE,
                        if (p1.isEmpty()) "zaier-backup.json"
                        else "zaier-backup-encrypted.txt")
                }
                try { startActivityForResult(intent, REQ_EXPORT) }
                catch (e: Exception) {
                    pendingExportPassword = null
                    Toast.makeText(this, "打不开文件选择器:${e.message}",
                        Toast.LENGTH_LONG).show()
                }
            }
    }

    /** 导入加密备份时弹框输密码;输错提示并可再试,取消则什么都不恢复。 */
    private fun promptImportPassword(text: String) {
        if (isFinishing || isDestroyed) return
        val pwd = EditText(this).apply {
            hint = Ui.t(this@SettingsActivity, "输入备份密码")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        android.app.AlertDialog.Builder(this)
            .setTitle(Ui.t(this, "输入备份密码"))
            .setMessage(Ui.t(this, "这个备份设了密码,输对才能恢复"))
            .setView(pwd)
            .setNegativeButton(Ui.t(this, "取消"), null)
            .setPositiveButton(Ui.t(this, "导入恢复")) { _, _ ->
                restoreFromText(text, pwd.text.toString())
            }
            .show()
    }

    /** 恢复一份备份文本:加密的先解密(后台线程,PBKDF2 要算一会儿)。 */
    private fun restoreFromText(text: String, password: String?) {
        thread {
            var msg: String
            var wrongPassword = false
            try {
                val plain = if (BackupCrypto.isEncrypted(text))
                    BackupCrypto.decrypt(text, password ?: "") else text
                restoreBackup(JSONObject(plain))
                msg = Ui.t(this, "恢复成功,返回首页重新加载")
            } catch (e: javax.crypto.AEADBadTagException) {
                wrongPassword = true
                msg = Ui.t(this, "密码不对,备份没恢复")
            } catch (e: IllegalArgumentException) {
                msg = "操作失败:${e.message}"
            } catch (e: Exception) {
                msg = "操作失败:${e.message}"
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                if (msg.startsWith("恢复成功") ||
                    msg.startsWith("Restored")) {
                    Ui.loadTheme(this)
                    recreate()
                } else if (wrongPassword) {
                    promptImportPassword(text) // 输错再给一次机会
                }
            }
        }
    }

    private fun importBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try { startActivityForResult(intent, REQ_IMPORT) }
        catch (e: Exception) {
            Toast.makeText(this, "打不开文件选择器:${e.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    private fun pickOcrImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try { startActivityForResult(intent, REQ_OCR) }
        catch (e: Exception) {
            Toast.makeText(this, "打不开图片选择器:${e.message}",
                Toast.LENGTH_LONG).show()
        }
    }

    /** OCR 识别结果:全文可复制;识别到网址可一键设为点播接口。 */
    private fun showOcrResult(text: String) {
        val urls = Regex("""https?://[^\s"'<>\u4e00-\u9fff]+""")
            .findAll(text).map { it.value.trimEnd('.', ',', ')', ']', '。', '，') }
            .distinct().toList()
        val tv = TextView(this).apply {
            this.text = if (text.isBlank()) "(没识别到文字,换张清晰点的图试试)" else text
            textSize = 14f; setTextIsSelectable(true)
            setPadding(dp(20), dp(14), dp(20), dp(6))
        }
        fun copy(label: String, t: String) {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText(label, t))
            Toast.makeText(this, "已复制$label", Toast.LENGTH_SHORT).show()
        }
        val builder = android.app.AlertDialog.Builder(this)
            .setTitle("OCR 识别结果")
            .setView(ScrollView(this).apply { addView(tv) })
            .setPositiveButton("复制全文") { _, _ -> copy("识别文字", text) }
            .setNegativeButton("关闭", null)
        if (urls.isNotEmpty()) {
            builder.setNeutralButton("设为接口") { _, _ ->
                val url = urls.first()
                prefs().edit().putString("config_url", url).apply()
                Toast.makeText(this, "已设为点播接口:$url\n回首页自动加载",
                    Toast.LENGTH_LONG).show()
            }
        }
        builder.show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri: Uri = data?.data ?: run {
            if (requestCode == REQ_EXPORT) pendingExportPassword = null
            return
        }
        if (resultCode != RESULT_OK) {
            if (requestCode == REQ_EXPORT) pendingExportPassword = null
            return
        }
        if (requestCode == REQ_IMPORT_VOD || requestCode == REQ_IMPORT_LIVE) {
            val kind = if (requestCode == REQ_IMPORT_VOD) "vod" else "live"
            Toast.makeText(this, "导入中…", Toast.LENGTH_SHORT).show()
            thread {
                try {
                    val addr = SpiderManager.importLocalFile(this, uri, kind)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (kind == "vod") {
                            urlEdit?.setText(addr)
                            saveUrl(addr)
                            prefs().edit()
                                .putBoolean("force_reload_config", true).apply()
                            Toast.makeText(this,
                                "接口文件已导入,回首页加载",
                                Toast.LENGTH_LONG).show()
                            startActivity(Intent(this,
                                MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                            })
                            finish()
                        } else {
                            liveEditRef?.setText(addr)
                            prefs().edit().putString("live_url", addr).apply()
                            Toast.makeText(this,
                                "直播订阅已导入,去直播页加载",
                                Toast.LENGTH_LONG).show()
                            startActivity(Intent(this, LiveActivity::class.java))
                            finish()
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed)
                            Toast.makeText(this, "导入失败:${e.message}",
                                Toast.LENGTH_LONG).show()
                    }
                }
            }
            return
        }
        if (requestCode in listOf(REQ_PY_FILE, REQ_PY_TREE, REQ_JS_FILE, REQ_JS_TREE)) {
            val kindHint = if (requestCode == REQ_PY_FILE || requestCode == REQ_PY_TREE)
                "py" else "js"
            val tree = requestCode == REQ_PY_TREE || requestCode == REQ_JS_TREE
            Toast.makeText(this, "导入中…", Toast.LENGTH_SHORT).show()
            thread {
                var msg: String
                try {
                    msg = if (tree) {
                        val r = LocalSources.importTree(this, uri, kindHint)
                        buildString {
                            append("导入成功 ${r.ok.size} 个源")
                            if (r.ok.isNotEmpty())
                                append(":").append(r.ok.take(8).joinToString("、"))
                            if (r.skipped.isNotEmpty())
                                append("\n跳过 ${r.skipped.size} 个:")
                                    .append(r.skipped.take(5).joinToString(";"))
                            if (r.warnings.isNotEmpty())
                                append("\n⚠️ ").append(r.warnings.take(3).joinToString(";"))
                            if (r.ok.isEmpty() && r.skipped.isEmpty())
                                append("(文件夹里没找到 .${kindHint} 源文件)")
                        }
                    } else {
                        val r = LocalSources.importUri(this, uri, kindHint)
                        "已导入本地源「${r.name}」,回首页源列表最前面" +
                            (r.warning?.let { "\n⚠️ $it" } ?: "")
                    }
                    prefs().edit().putBoolean("force_reload_config", true).apply()
                } catch (e: Exception) {
                    msg = "导入失败:${e.message}"
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    renderLocalSources()
                }
            }
            return
        }
        if (requestCode == REQ_OCR) {
            Toast.makeText(this, "OCR 识别中…", Toast.LENGTH_SHORT).show()
            try {
                val image = com.google.mlkit.vision.common.InputImage
                    .fromFilePath(this, uri)
                val recognizer = com.google.mlkit.vision.text.TextRecognition
                    .getClient(com.google.mlkit.vision.text.chinese
                        .ChineseTextRecognizerOptions.Builder().build())
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        if (!isFinishing && !isDestroyed) showOcrResult(result.text)
                        recognizer.close()
                    }
                    .addOnFailureListener { e ->
                        Toast.makeText(this, "OCR 失败:${e.message}",
                            Toast.LENGTH_LONG).show()
                        recognizer.close()
                    }
            } catch (e: Exception) {
                Toast.makeText(this, "OCR 失败:${e.message}", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (requestCode == REQ_IMPORT) {
            // 先读文件:加密备份要回主线程弹密码框,明文旧备份直接恢复
            thread {
                val text = try {
                    contentResolver.openInputStream(uri)?.use {
                        String(it.readBytes(), Charsets.UTF_8)
                    }
                } catch (e: Exception) { null }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (text == null) Toast.makeText(this,
                        "操作失败:无法读取所选文件", Toast.LENGTH_LONG).show()
                    else if (BackupCrypto.isEncrypted(text))
                        promptImportPassword(text)
                    else restoreFromText(text, null)
                }
            }
            return
        }
        thread {
            var msg: String
            try {
                when (requestCode) {
                    REQ_EXPORT -> {
                        val pwd = pendingExportPassword
                        val plain = backupJson().toString(2)
                        val out = if (pwd.isNullOrEmpty()) plain
                            else BackupCrypto.encrypt(plain, pwd!!)
                        contentResolver.openOutputStream(uri)?.use {
                            it.write(out.toByteArray(Charsets.UTF_8))
                        } ?: throw Exception("无法写入所选文件")
                        msg = Ui.t(this, if (pwd.isNullOrEmpty())
                            "备份已导出" else "备份已导出(已加密)")
                    }
                    REQ_EXPORT_CRASH -> {
                        val text = CrashLog.exportText(this)
                        if (text.isEmpty()) throw Exception(
                            Ui.t(this, "还没有崩溃日志"))
                        contentResolver.openOutputStream(uri)?.use {
                            it.write(text.toByteArray(Charsets.UTF_8))
                        } ?: throw Exception("无法写入所选文件")
                        msg = Ui.t(this, "崩溃日志已导出")
                    }
                    else -> msg = ""
                }
            } catch (e: Exception) {
                msg = "操作失败:${e.message}"
            } finally {
                if (requestCode == REQ_EXPORT) pendingExportPassword = null
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (msg.isNotEmpty())
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun restoreBackup(root: JSONObject) {
        fun load(prefName: String, o: JSONObject?) {
            if (o == null) return
            val ed = getSharedPreferences(prefName, MODE_PRIVATE).edit()
            ed.clear()
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                when (val v = o.opt(k)) {
                    is String -> ed.putString(k, v)
                    is Boolean -> ed.putBoolean(k, v)
                    is Int -> ed.putInt(k, v)
                    is Long -> ed.putLong(k, v)
                    is Double -> ed.putFloat(k, v.toFloat())
                    is JSONArray -> ed.putString(k, v.toString())
                    is JSONObject -> ed.putString(k, v.toString())
                }
            }
            ed.apply()
        }
        if (root.has("zaier") || root.has("zaier_store")) {
            load("zaier", root.optJSONObject("zaier"))
            load("zaier_store", root.optJSONObject("zaier_store"))
        } else {
            throw Exception("不是崽播备份文件")
        }
    }

    // ---------- 代理:壳子单独代理(http/socks5) ----------
    /** 直连优先面板:两个小板块(直连开关/壳子代理)都折叠,默认收起,点标题展开。 */
    private fun panelDirect(body: LinearLayout) {
        val c = card()
        val on = prefs().getBoolean("direct_first", true)
        val (head1, arrow1) = foldHead(
            "直连优先开关(现在${if (on) "开" else "关"})")
        val box1 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        head1.setOnClickListener { toggleFold(box1, arrow1) }
        c.addView(head1); c.addView(box1)
        box1.addView(Ui.chip(this, if (on) "直连优先:开(点关)" else "直连优先:关(点开)", on).apply {
            setOnClickListener {
                val now = !prefs().getBoolean("direct_first", true)
                prefs().edit().putBoolean("direct_first", now).apply()
                ShellProxy.apply(this@SettingsActivity)
                SpiderManager.clearDohCache()
                Toast.makeText(this@SettingsActivity,
                    if (now) "直连优先已开:不走系统代理,DoH 解析,重置自动重试换镜像"
                    else "直连优先已关:跟随系统代理设置",
                    Toast.LENGTH_LONG).show()
                showPanel("直连优先") { panelDirect(it) }
            }
        })
        box1.addView(hintLabel("开:不走系统代理、DoH 解析、连接重置自动重试换镜像;关:跟随系统代理。下方可填壳子自己的代理。").apply {
            setPadding(0, dp(8), 0, 0) })
        val (head2, arrow2) = foldHead("壳子代理")
        val box2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        head2.setOnClickListener { toggleFold(box2, arrow2) }
        c.addView(head2); c.addView(box2)
        panelProxy(box2)
        body.addView(c)
    }

    private fun panelProxy(cardP: LinearLayout) {
        cardP.addView(hintLabel("填代理地址,壳子的接口/源/直播/海报/更新/播放都走它," +
            "别的软件不受影响。格式:http://主机:端口、socks5://账号:密码@主机:端口," +
            "只填 主机:端口 默认 http。"))
        val edit = EditText(this).apply {
            setText(prefs().getString("proxy_url", "") ?: "")
            hint = "http://127.0.0.1:7890"; textSize = 13f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextColor(Color.parseColor("#222222"))
            setHintTextColor(Color.parseColor("#999999"))
            background = Ui.round(Color.parseColor("#F2F2F2"), 10, this@SettingsActivity)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            minHeight = 0; minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(-1, dp(40))
        }
        cardP.addView(edit)
        val swRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        swRow.addView(TextView(this).apply {
            text = "启用代理"; textSize = 15f
            setTextColor(Color.parseColor("#222222"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        val sw = Switch(this).apply {
            contentDescription = "启用代理开关"
            isChecked = prefs().getBoolean("proxy_enabled", false)
        }
        swRow.addView(sw)
        cardP.addView(swRow)
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        }
        btnRow.addView(Ui.chip(this, "保存并生效", true).apply {
            setOnClickListener {
                val u = edit.text.toString().trim()
                if (sw.isChecked && ShellProxy.parse(u) == null) {
                    Toast.makeText(this@SettingsActivity,
                        "代理地址格式不对,例:http://127.0.0.1:7890",
                        Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                prefs().edit().putString("proxy_url", u)
                    .putBoolean("proxy_enabled", sw.isChecked).apply()
                ShellProxy.apply(this@SettingsActivity)
                SpiderManager.clearDohCache()
                Toast.makeText(this@SettingsActivity,
                    if (sw.isChecked) "代理已启用:${ShellProxy.summary(this@SettingsActivity)}"
                    else "代理已关闭,直连",
                    Toast.LENGTH_SHORT).show()
            }
        })
        btnRow.addView(Ui.chip(this, "测试").apply {
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                setMargins(dp(10), 0, 0, 0) }
            setOnClickListener {
                val u = edit.text.toString().trim()
                val cfg = ShellProxy.parse(u)
                if (cfg == null) {
                    Toast.makeText(this@SettingsActivity, "先填对代理地址",
                        Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                // 先按输入框地址临时启用测,测完按开关状态恢复
                prefs().edit().putString("proxy_url", u)
                    .putBoolean("proxy_enabled", true).apply()
                ShellProxy.apply(this@SettingsActivity)
                Toast.makeText(this@SettingsActivity, "测试中…",
                    Toast.LENGTH_SHORT).show()
                thread {
                    val t0 = System.currentTimeMillis()
                    val msg = try {
                        val conn = ShellProxy.openConnection(
                            "https://api.github.com/zen")
                        conn.connectTimeout = 10000; conn.readTimeout = 10000
                        conn.setRequestProperty("User-Agent", "zaier-shell")
                        val code = conn.responseCode
                        conn.disconnect()
                        if (code in 200..299)
                            "代理通:${System.currentTimeMillis() - t0}ms"
                        else "代理返回 HTTP $code"
                    } catch (e: Exception) {
                        "代理不通:${SpiderManager.describeError(e)}"
                    }
                    runOnUiThread {
                        if (!sw.isChecked) {
                            prefs().edit().putBoolean("proxy_enabled", false).apply()
                            ShellProxy.apply(this@SettingsActivity)
                        }
                        Toast.makeText(this@SettingsActivity, msg,
                            Toast.LENGTH_LONG).show()
                    }
                }
            }
        })
        cardP.addView(btnRow)
        cardP.addView(hintLabel("不开壳子代理时默认直连优先:不走系统代理、" +
            "DoH 解析、连接重置自动重试、GitHub 地址换国内镜像。" +
            "开代理时 DoH 不生效(域名交代理解析);" +
            "IJK 内核只支持 http 代理,EXO 都支持。本地地址永远直连。" +
            "注意:全局 VPN 代理软件开着时流量仍走它,在代理软件里把崽播设直连/绕过才真直连。").apply {
            setPadding(0, dp(12), 0, 0) })
    }

    // ---------- DoH:见 showDohDialog 单选弹窗 ----------

    // ---------- 下载:正在下载(实时进度)+ 已下载(播放/删除) ----------
    private fun panelDownload(body: LinearLayout) {
        val cardD = card()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cardD.addView(box)
        body.addView(cardD)
        lateinit var refresh: Runnable
        refresh = Runnable {
            if (!box.isAttachedToWindow || isFinishing || isDestroyed) return@Runnable
            box.removeAllViews()
            // 下载方式:记住上次选择,这里可改(点下载时弹窗也会打勾上次的)
            box.addView(TextView(this).apply {
                text = "下载方式"; textSize = 16f
                setTextColor(Color.parseColor("#222222"))
                setTypeface(typeface, Typeface.BOLD)
            })
            box.addView(hintLabel("点下载时弹出选择,上次选的打勾;这里改的是记住的选择"))
            val modeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for ((m, label) in listOf("1dm" to "1DM 下载",
                    "local" to "本地下载(壳子内置)")) {
                val sel = Downloader.mode(this) == m
                modeRow.addView(TextView(this).apply {
                    text = (if (sel) "✓ " else "") + label; textSize = 14f
                    gravity = Gravity.CENTER
                    setTextColor(if (sel) Color.WHITE
                        else Color.parseColor("#333333"))
                    background = Ui.round(
                        if (sel) Ui.ACCENT else Color.parseColor("#E8E8E8"),
                        20, this@SettingsActivity)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                        setMargins(dp(4), dp(2), dp(4), dp(12)) }
                    setOnClickListener {
                        Downloader.setMode(this@SettingsActivity, m)
                        Toast.makeText(this@SettingsActivity,
                            "下载方式已改:$label", Toast.LENGTH_SHORT).show()
                        uiHandler.removeCallbacks(refresh); uiHandler.post(refresh)
                    }
                })
            }
            box.addView(modeRow)
            box.addView(TextView(this).apply {
                text = "正在下载 / 排队中"; textSize = 16f
                setTextColor(Color.parseColor("#222222"))
                setTypeface(typeface, Typeface.BOLD)
            })
            val tasks = Downloader.tasks()
            // 批量下载排队中的也列出来(逐个下),排在前面的先下
            val active = tasks.filter {
                it.state == "downloading" || it.state == "queued"
            }.sortedBy { it.at }
            if (active.isEmpty()) {
                box.addView(hintLabel("没有正在下载的(选 1DM 下载时进度在 1DM 里看)"))
            }
            for (t in active) {
                val pctTxt = when {
                    t.state == "queued" -> "排队中"
                    t.pct >= 0 -> "${t.pct}%"
                    else -> "…"
                }
                box.addView(TextView(this).apply {
                    text = "${t.title}  $pctTxt\n${t.note}"; textSize = 14f
                    setTextColor(Color.parseColor("#333333"))
                    setPadding(0, dp(8), 0, 0)
                })
                box.addView(ProgressBar(this, null,
                    android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100; progress = t.pct.coerceIn(0, 100)
                    isIndeterminate = t.pct < 0 || t.state == "queued"
                    layoutParams = LinearLayout.LayoutParams(-1, dp(8)).apply {
                        topMargin = dp(4) }
                })
            }
            for (t in tasks.filter { it.state != "downloading" }.take(5)) {
                box.addView(hintLabel(
                    (if (t.state == "done") "✅ " else "❌ ") + "${t.title} ${t.note}"))
            }
            box.addView(TextView(this).apply {
                text = "已下载"; textSize = 16f
                setTextColor(Color.parseColor("#222222"))
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(16), 0, 0)
            })
            val files = downloadedFiles()
            if (files.isEmpty()) box.addView(hintLabel("还没有已下载的视频(在 下载/崽儿壳子)"))
            for ((name, size, uri) in files) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8), 0, 0)
                }
                row.addView(TextView(this).apply {
                    text = "$name\n${fmtSize(size)}"; textSize = 14f
                    setTextColor(Color.parseColor("#333333"))
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                row.addView(Ui.chip(this, "▶ 播放", true).apply {
                    setOnClickListener {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "video/*")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            })
                        } catch (e: Exception) {
                            Toast.makeText(this@SettingsActivity,
                                "没有能播的应用", Toast.LENGTH_SHORT).show()
                        }
                    }
                })
                row.addView(Ui.chip(this, "🗑 删除").apply {
                    setOnClickListener {
                        android.app.AlertDialog.Builder(this@SettingsActivity)
                            .setTitle("删除下载")
                            .setMessage("删掉「$name」?")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除") { _, _ ->
                                val ok = try {
                                    contentResolver.delete(uri, null, null) > 0
                                } catch (e: Exception) { false }
                                Toast.makeText(this@SettingsActivity,
                                    if (ok) "已删除" else "删除失败",
                                    Toast.LENGTH_SHORT).show()
                                uiHandler.removeCallbacks(refresh)
                                uiHandler.post(refresh)
                            }
                            .show()
                    }
                })
                box.addView(row)
            }
            uiHandler.postDelayed(refresh, 1000)
        }
        uiHandler.post(refresh)
    }

    /** 已下载列表:MediaStore 下载/崽儿壳子 + App 外部目录兜底。 */
    private fun downloadedFiles(): List<Triple<String, Long, Uri>> {
        val out = ArrayList<Triple<String, Long, Uri>>()
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            try {
                contentResolver.query(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(android.provider.MediaStore.Downloads._ID,
                        android.provider.MediaStore.Downloads.DISPLAY_NAME,
                        android.provider.MediaStore.Downloads.SIZE),
                    "relative_path LIKE ? AND is_pending=0",
                    arrayOf("%崽儿壳子%"),
                    "date_modified DESC")?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        out.add(Triple(c.getString(1) ?: "video", c.getLong(2),
                            android.content.ContentUris.withAppendedId(
                                android.provider.MediaStore.Downloads
                                    .EXTERNAL_CONTENT_URI, id)))
                    }
                }
            } catch (e: Exception) { }
        }
        try {
            val dir = File(getExternalFilesDir(
                android.os.Environment.DIRECTORY_DOWNLOADS), "崽儿壳子")
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.forEach { f ->
                if (f.isFile) out.add(Triple(f.name, f.length(),
                    androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", f)))
            }
        } catch (e: Exception) { }
        return out
    }

    // ---------- 缓存 ----------
    private fun panelCache(body: LinearLayout) {
        val cardC = card()
        val tv = TextView(this).apply {
            text = Ui.t(this@SettingsActivity, "缓存占用计算中…"); textSize = 14f
            setTextColor(Color.parseColor("#333333"))
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        cacheTv = tv
        cardC.addView(tv)
        cardC.addView(hintLabel("总缓存封顶248MB(海报磁盘96MB),超了自动清最旧的;清除不影响收藏、历史、接口和主题").apply {
            setPadding(0, dp(8), 0, 0) })
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        btnRow.addView(Ui.chip(this, "🧹 清除缓存", true).apply {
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
                                    "已清除缓存 ${fmtSize(freed)}",
                                    Toast.LENGTH_SHORT).show()
                                showMain() // 清完自动回到上一页(设置主页)
                            }
                        }
                    }
                    .show()
            }
        })
        cardC.addView(btnRow)
        body.addView(cardC)
        refreshCacheInfo()
    }

    // ---------- 版本 ----------
    private fun panelVersion(body: LinearLayout) {
        val c = card()
        c.addView(TextView(this).apply {
            text = "崽播 v${versionName()}"; textSize = 16f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        row.addView(Ui.chip(this, "检查更新", true).apply {
            setOnClickListener { Updater.check(this@SettingsActivity, false) } })
        row.addView(TextView(this).apply {
            text = Ui.t(this@SettingsActivity, "启动时自动检查"); textSize = 14f
            setTextColor(Color.parseColor("#222222"))
            setPadding(dp(16), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(Switch(this).apply {
            contentDescription = "启动时自动检查更新开关"
            isChecked = prefs().getBoolean("auto_update", true)
            setOnCheckedChangeListener { _, on ->
                prefs().edit().putBoolean("auto_update", on).apply()
            }
        })
        c.addView(row)
        body.addView(c)
    }

    // ---------- 关于 ----------
    private fun panelAbout(body: LinearLayout) {
        val c = card()
        c.addView(TextView(this).apply {
            text = "崽播 v${versionName()}"; textSize = 16f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
        })
        c.addView(TextView(this).apply {
            text = "mobile-arm64_v8a\n纯壳,不内置接口。手动填 tvbox.json 配置地址后加载" +
                " py/js/jar 源;播放器双内核 ExoPlayer(Media3)/IJK,支持滑动快进、" +
                "长按倍速、选集、屏显比例、收藏与最近观看、直播与壁纸。"
            textSize = 13f; setTextColor(Color.parseColor("#666666"))
            setPadding(0, dp(8), 0, 0)
        })
        body.addView(c)
    }

    // ---------- 通用小件 ----------
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.round(Color.WHITE, 18, this@SettingsActivity)
        setPadding(dp(18), dp(16), dp(18), dp(16))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(0, 0, 0, dp(14)) }
    }

    private fun hintLabel(t: String) = TextView(this).apply {
        text = Ui.t(this@SettingsActivity, t); textSize = 13f; setTextColor(Color.parseColor("#666666"))
        setPadding(0, 0, 0, dp(8))
    }

    /** 白卡内折叠标题行(深字)。 */
    private fun foldHead(title: String): Pair<LinearLayout, TextView> {
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(4))
        }
        head.contentDescription =
            Ui.t(this@SettingsActivity, title) + ",已折叠,点开展开"
        head.addView(TextView(this).apply {
            text = Ui.t(this@SettingsActivity, title); textSize = 15f
            setTextColor(Color.parseColor("#222222"))
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        val arrow = TextView(this).apply {
            text = "›"; textSize = 20f
            setTextColor(Color.parseColor("#666666"))
            setPadding(dp(10), 0, dp(2), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        head.addView(arrow)
        return head to arrow
    }

    /** 渐变背景上折叠标题行(白字)。 */
    private fun foldHeadWhite(title: String): Pair<LinearLayout, TextView> {
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(10))
        }
        head.contentDescription = title + ",已折叠,点开展开"
        head.addView(TextView(this).apply {
            text = Ui.t(this@SettingsActivity, title); textSize = 17f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        val arrow = TextView(this).apply {
            text = "›"; textSize = 22f; setTextColor(Color.WHITE)
            setPadding(dp(10), 0, dp(2), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        head.addView(arrow)
        return head to arrow
    }

    private fun toggleFold(box: View, arrow: TextView) {
        val show = box.visibility != View.VISIBLE
        box.visibility = if (show) View.VISIBLE else View.GONE
        arrow.text = if (show) "⌄" else "›"
        // 读屏说明跟着折叠状态走:标题不变,只换后缀
        (arrow.parent as? View)?.let { head ->
            val base = (head.contentDescription?.toString() ?: "")
                .removeSuffix(",已折叠,点开展开")
                .removeSuffix(",已展开,点收起")
            if (base.isNotEmpty()) head.contentDescription = base +
                if (show) ",已展开,点收起" else ",已折叠,点开展开"
        }
    }

    private fun switchRow(label: String, prefKey: String, def: Boolean = true): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, 0)
        }
        row.addView(TextView(this).apply {
            text = Ui.t(this@SettingsActivity, label); textSize = 15f
            setTextColor(Color.parseColor("#222222"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        row.addView(Switch(this).apply {
            contentDescription = label + "开关"
            isChecked = prefs().getBoolean(prefKey, def)
            setOnCheckedChangeListener { _, on ->
                prefs().edit().putBoolean(prefKey, on).apply()
            }
        })
        return row
    }

    private fun speedRow(key: String, def: Float,
                         onPick: ((Float) -> Unit)? = null): HorizontalScrollView {
        val speeds = listOf(0.5f, 1f, 1.25f, 1.5f, 2f, 3f, 5f)
        val cur = prefs().getFloat(key, def)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun render(sel: Float) {
            val hsv = row.parent as? HorizontalScrollView
            val keepX = hsv?.scrollX ?: 0
            row.removeAllViews()
            speeds.forEach { s ->
                val label = if (s == s.toInt().toFloat()) "${s.toInt()}x" else "${s}x"
                row.addView(Ui.chip(this, label, s == sel).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                        setMargins(0, 0, dp(8), 0) }
                    setOnClickListener {
                        prefs().edit().putFloat(key, s).apply()
                        onPick?.invoke(s)
                        render(s)
                    }
                })
            }
            if (keepX > 0) hsv?.post { hsv.scrollTo(keepX, 0) }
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
            val hsv = row.parent as? HorizontalScrollView
            val keepX = hsv?.scrollX ?: 0
            row.removeAllViews()
            options.forEach { o ->
                row.addView(Ui.chip(this, o, o == sel).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                        setMargins(0, 0, dp(8), 0) }
                    setOnClickListener { onPick(o); render(o) }
                })
            }
            if (keepX > 0) hsv?.post { hsv.scrollTo(keepX, 0) }
        }
        render(cur)
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    // ---------- 接口历史 ----------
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

    /**
     * 接口列表(按参考图):名称 + 地址 + 开关切换 + 删除。
     * 开关开的那个是当前接口;打开别的直接切过去回首页加载,
     * 关掉当前的则停用接口(本地源仍可用)。
     */
    private fun renderHist() {
        val hb = histBox ?: return
        hb.removeAllViews()
        val cur = prefs().getString("config_url", "") ?: ""
        val h = history()
        // 当前接口不在历史里也列出来,保证开关状态对得上
        val urls = mutableListOf<String>()
        if (cur.isNotEmpty()) urls.add(cur)
        for (i in 0 until h.length()) {
            val u = h.optString(i)
            if (u.isNotEmpty() && u !in urls) urls.add(u)
        }
        if (urls.isEmpty()) {
            hb.addView(TextView(this).apply {
                text = "暂无接口,上面填地址保存后会出现在这里"; textSize = 13f
                setTextColor(Color.parseColor("#999999"))
            })
            return
        }
        for (url in urls) {
            val isCur = url == cur
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(if (isCur) Color.parseColor("#E8F5E9")
                             else Color.parseColor("#F2F2F2"))
                    cornerRadius = dp(16).toFloat()
                    if (isCur) setStroke(dp(1), Color.parseColor("#81C784"))
                }
                setPadding(dp(16), dp(10), dp(8), dp(10))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    setMargins(0, 0, 0, dp(9)) }
            }
            val nameBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener { if (!isCur) switchToConfig(url) }
            }
            nameBox.addView(TextView(this).apply {
                text = SpiderManager.configDisplayName(this@SettingsActivity, url)
                textSize = 15f; maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (isCur) Color.parseColor("#2E7D32")
                             else Color.parseColor("#222222"))
                setTypeface(typeface, Typeface.BOLD)
            })
            nameBox.addView(TextView(this).apply {
                text = url; textSize = 11f; maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setTextColor(Color.parseColor("#888888"))
                setPadding(0, dp(2), dp(8), 0)
            })
            row.addView(nameBox)
            row.addView(Switch(this).apply {
                contentDescription = "使用这个接口开关"
                isChecked = isCur
                setOnCheckedChangeListener { _, on ->
                    if (on && !isCur) switchToConfig(url)
                    else if (!on && isCur) {
                        prefs().edit().remove("config_url")
                            .putBoolean("force_reload_config", true).apply()
                        urlEdit?.setText("")
                        Toast.makeText(this@SettingsActivity,
                            "已停用当前接口(本地源仍可用)", Toast.LENGTH_SHORT).show()
                        renderHist()
                    }
                }
            })
            row.addView(TextView(this).apply {
                text = "🗑"; textSize = 17f
                contentDescription = "删除这个接口"
                setPadding(dp(8), dp(2), dp(8), dp(2))
                setOnClickListener {
                    val nh = JSONArray()
                    val c = history()
                    for (j in 0 until c.length())
                        if (c.optString(j) != url) nh.put(c.optString(j))
                    prefs().edit().putString("config_history", nh.toString()).apply()
                    if (isCur) {
                        prefs().edit().remove("config_url")
                            .putBoolean("force_reload_config", true).apply()
                        urlEdit?.setText("")
                    }
                    renderHist()
                }
            })
            hb.addView(row)
        }
    }

    /** 接口列表开关/点选:切换接口并直接回首页加载。 */
    private fun switchToConfig(url: String) {
        saveUrl(url)
        urlEdit?.setText(url)
        prefs().edit().putBoolean("force_reload_config", true).apply()
        Toast.makeText(this, "已切换接口,回首页加载", Toast.LENGTH_SHORT).show()
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        })
        finish()
    }

    // ---------- 插件统计 ----------
    /** 插件行(参考图模块管理样式):图标+名称+右侧对勾/状态,小字藏详情里点开看。 */
    private fun pluginRow(card: LinearLayout, title: String, sub: String,
                          detail: String): TextView {
        val icon = title.substringBefore(" ", "🧩")
        val name = title.substringAfter(" ", title)
        val installed = !sub.contains("未接入")
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(13), dp(4), dp(13))
        }
        head.contentDescription = name +
            (if (installed) ",已接入" else ",未接入") + ",已折叠,点开展开"
        head.addView(TextView(this).apply {
            text = icon; textSize = 21f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(40), -2)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        head.addView(TextView(this).apply {
            text = Ui.t(this@SettingsActivity, name); textSize = 16f
            setTextColor(Color.parseColor("#222222"))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        val info = PLUGIN_INFO[name]
        val disabled = info != null &&
            prefs().getBoolean("plugin_disabled_" + info.key, false)
        val statusIcon = TextView(this).apply {
            text = if (installed && !disabled) "✓" else "✕"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor(
                if (installed && !disabled) "#2E8B74" else "#BBBBBB"))
            setPadding(dp(8), 0, dp(2), 0)
            contentDescription = name + "状态"
            // 有更新时图标变 ⬆️,点两下就更新(爸爸定版)
            var lastTap = 0L
            setOnClickListener {
                val now = System.currentTimeMillis()
                if (info != null && pluginLatest[info.key] != null &&
                    now - lastTap < 450) {
                    lastTap = 0L; updatePlugin(name, info)
                } else lastTap = now
            }
        }
        if (info != null) pluginIcons[info.key] = statusIcon
        head.addView(statusIcon)
        val arrow = TextView(this).apply {
            text = "›"; textSize = 20f
            setTextColor(Color.parseColor("#999999"))
            setPadding(dp(6), 0, dp(2), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        head.addView(arrow)
        card.addView(head)
        // 小字(状态+详情)默认隐藏,点行展开
        val detailBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(44), 0, dp(8), dp(10))
            visibility = View.GONE
        }
        val subTv = TextView(this).apply {
            text = sub; textSize = 13f
            setTextColor(Color.parseColor("#2E8B74"))
        }
        detailBox.addView(subTv)
        detailBox.addView(TextView(this).apply {
            text = detail; textSize = 13f
            setTextColor(Color.parseColor("#555555"))
            setPadding(0, dp(4), 0, 0)
        })
        card.addView(detailBox)
        if (info != null) pluginSubs[info.key] = subTv
        head.setOnClickListener { toggleFold(detailBox, arrow) }
        // 长按任意插件:选择更新或者移除(爸爸定版)
        head.setOnLongClickListener {
            if (info != null) showPluginMenu(name, info, installed)
            true
        }
        return subTv
    }

    // ---------- 插件更新/移除(长按) ----------
    // 边界直说:插件都编译内置在壳子安装包里,手机上不能单独卸载某一个
    // (包不会变小),也不能单独更新某一个;能真做的是:查到新版时标 ⬆️,
    // 更新走壳子在线更新(崽儿升级插件重编译后发布);移除=停用该插件
    // 功能+清理它下载的缓存/模型,对应源/功能随即不能用,可长按重新启用。
    private data class PluginInfo(val key: String, val current: String?,
                                  val metaPath: String?, val google: Boolean = false)
    private val pluginIcons = HashMap<String, TextView>()
    private val pluginSubs = HashMap<String, TextView>()
    private val pluginLatest = HashMap<String, String>() // key -> 查到的新版

    private fun showPluginMenu(name: String, info: PluginInfo, installed: Boolean) {
        val disabled = prefs().getBoolean("plugin_disabled_" + info.key, false)
        val latest = pluginLatest[info.key]
        val items = arrayOf(
            if (latest != null) "⬆️ 更新插件(有新版 $latest)" else "更新插件")
        // 爸爸定版:底部「移除 取消」两按钮并排,移除在取消前面,字体对等
        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle(name + (info.current?.let { " · 当前 $it" } ?: ""))
            .setItems(items) { _, _ -> updatePlugin(name, info) }
            .setNeutralButton(
                if (installed && disabled) "重新启用" else "移除") { _, _ ->
                removePlugin(name, info, installed, disabled)
            }
            .setNegativeButton("取消", null).create()
        dlg.show()
        // 移除/取消两按钮字体大小一致
        for (which in intArrayOf(android.content.DialogInterface.BUTTON_NEUTRAL,
                android.content.DialogInterface.BUTTON_NEGATIVE)) {
            dlg.getButton(which)?.textSize = 16f
        }
    }

    private fun updatePlugin(name: String, info: PluginInfo) {
        val latest = pluginLatest[info.key]
        when {
            info.metaPath == null -> android.app.AlertDialog.Builder(this)
                .setTitle(name)
                .setMessage("这个插件用的是手机系统自带引擎,没有单独的版本号," +
                    "跟随系统更新,壳子这边没法单独更新它。")
                .setPositiveButton("知道了", null).show()
            latest != null -> android.app.AlertDialog.Builder(this)
                .setTitle("$name 有新版 $latest")
                .setMessage("当前 ${info.current}。插件内置在壳子里,不能在手机上" +
                    "单独换新版;崽儿把插件升级重编译后,会随壳子在线更新一起到。" +
                    "点下面检查壳子更新,有新版壳子更新完插件就是新的。")
                .setPositiveButton("检查壳子更新") { _, _ ->
                    Updater.check(this, false) }
                .setNegativeButton("知道了", null).show()
            else -> {
                Toast.makeText(this, "正在查 $name 有没有新版…",
                    Toast.LENGTH_SHORT).show()
                thread {
                    val v = fetchLatestVersion(info)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (v == null) Toast.makeText(this,
                            "查不到 $name 的最新版(网络不通),稍后再试",
                            Toast.LENGTH_LONG).show()
                        else if (compareVersion(v, info.current ?: "0") > 0) {
                            pluginLatest[info.key] = v; markPluginUpdate(info, v)
                            updatePlugin(name, info)
                        } else Toast.makeText(this,
                            "$name 已是最新版 ${info.current}",
                            Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun removePlugin(name: String, info: PluginInfo,
                             installed: Boolean, disabled: Boolean) {
        if (!installed) {
            Toast.makeText(this, "$name 还没接入,没有可移除的",
                Toast.LENGTH_SHORT).show(); return
        }
        if (disabled) {
            prefs().edit().remove("plugin_disabled_" + info.key).apply()
            pluginIcons[info.key]?.apply {
                text = "✓"; setTextColor(Color.parseColor("#2E8B74")) }
            Toast.makeText(this, "$name 已重新启用", Toast.LENGTH_SHORT).show()
            return
        }
        val effect = when (info.key) {
            "python" -> "所有 py 源将不能用(崽源大部分站是 py 源)"
            "js" -> "所有 js 源将不能用"
            "jar" -> "所有 jar 源(csp_ 站)将不能用"
            "mpv" -> "MPV 内核不能选,播放切回 EXO"
            "quickjs" -> "JS 源改用 WebView 引擎"
            "voice" -> "语音/字幕翻译关闭,已下载的识别模型删掉"
            "ocr" -> "OCR 选图识字不能用"
            "zxing" -> "网盘扫码线路出不了二维码"
            else -> "对应功能不能用"
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("移除 $name?")
            .setMessage("插件内置在壳子安装包里,不能单独卸载、包也不会变小。" +
                "移除能真做的是停用它并清理它下载的缓存/数据:$effect。" +
                "以后长按这一行可重新启用。")
            .setPositiveButton("停用并清理") { _, _ ->
                prefs().edit().putBoolean("plugin_disabled_" + info.key, true).apply()
                when (info.key) {
                    "quickjs" -> prefs().edit().putString("js_engine", "webview").apply()
                    "mpv" -> if (prefs().getString("default_player", "exo") == "mpv")
                        prefs().edit().putString("default_player", "exo").apply()
                    "voice" -> prefs().edit()
                        .putBoolean("voice_translate_on", false)
                        .putBoolean("subtitle_translate_on", false).apply()
                }
                val n = clearPluginData(info.key)
                pluginIcons[info.key]?.apply {
                    text = "✕"; setTextColor(Color.parseColor("#BBBBBB")) }
                Toast.makeText(this,
                    "$name 已停用" + if (n > 0) ",清理 $n 项数据" else "",
                    Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("取消", null).show()
    }

    private fun clearPluginData(key: String): Int {
        var n = 0
        fun del(f: File) { if (f.exists() && f.deleteRecursively()) n++ }
        when (key) {
            "python" -> File(filesDir, "spiders").listFiles()
                ?.filter { it.name.endsWith(".py") }?.forEach { del(it) }
            "js", "quickjs" -> File(filesDir, "spiders").listFiles()
                ?.filter { it.name.endsWith(".js") }?.forEach { del(it) }
            "jar" -> { del(File(filesDir, "jars")); del(File(codeCacheDir, "jar_opt")) }
            "voice" -> del(File(filesDir, "voice"))
        }
        return n
    }

    /** 打开插件页就真查一遍各插件最新版(国内镜像优先),有更新 ✓ 变 ⬆️。 */
    private fun checkPluginUpdates() {
        thread {
            for ((_, info) in PLUGIN_INFO) {
                if (info.metaPath == null || info.current == null) continue
                val v = fetchLatestVersion(info) ?: continue
                if (compareVersion(v, info.current) > 0) {
                    pluginLatest[info.key] = v
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) markPluginUpdate(info, v)
                    }
                }
            }
        }
    }

    private fun markPluginUpdate(info: PluginInfo, latest: String) {
        pluginIcons[info.key]?.apply {
            text = "⬆️"; setTextColor(Color.parseColor("#E65100"))
            contentDescription = "有更新 $latest,点两下更新"
        }
        pluginSubs[info.key]?.let { tv ->
            if (!tv.text.contains("有更新"))
                tv.text = tv.text.toString() + " · ⬆️ 有更新 $latest(点两下图标更新)"
        }
    }

    private fun fetchLatestVersion(info: PluginInfo): String? {
        val path = info.metaPath ?: return null
        val bases = if (info.google) listOf(
            "https://maven.aliyun.com/repository/google/",
            "https://dl.google.com/dl/android/maven2/")
        else listOf(
            "https://maven.aliyun.com/repository/public/",
            "https://repo.maven.apache.org/maven2/")
        for (base in bases) {
            try {
                val conn = ShellProxy.openConnection(base + path + "/maven-metadata.xml")
                conn.connectTimeout = 6000; conn.readTimeout = 8000
                conn.setRequestProperty("User-Agent", "zaier-shell")
                val xml = conn.inputStream.bufferedReader().readText()
                conn.disconnect()
                val versions = Regex("<version>([^<]+)</version>")
                    .findAll(xml).map { it.groupValues[1].trim() }
                    .filter { v -> listOf("alpha", "beta", "rc", "snapshot", "dev")
                        .none { v.lowercase().contains(it) } }
                    .toList()
                if (versions.isNotEmpty())
                    return versions.maxWithOrNull { a, b -> compareVersion(a, b) }
            } catch (e: Exception) { }
        }
        return null
    }

    private fun compareVersion(a: String, b: String): Int {
        fun parts(v: String) = v.split(Regex("[^0-9]+"))
            .filter { it.isNotEmpty() }.map { it.toLongOrNull() ?: 0L }
        val pa = parts(a); val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = (pa.getOrElse(i) { 0L }).compareTo(pb.getOrElse(i) { 0L })
            if (d != 0) return d
        }
        return 0
    }

    // 插件登记:当前版本与官方仓库路径(查更新用),与 build.gradle 对齐
    private val PLUGIN_INFO = mapOf(
            "Python 插件" to PluginInfo("python", "17.2.0", "com/chaquo/python/gradle"),
            "JS 插件" to PluginInfo("js", null, null),
            "Jar 插件" to PluginInfo("jar", null, null),
            "NodeJS 插件" to PluginInfo("nodejs", null, null),
            "MPV 插件" to PluginInfo("mpv", "1.1.0", "dev/jdtech/mpv/libmpv"),
            "QuickJS 插件" to PluginInfo("quickjs", "0.9.2",
                "app/cash/quickjs/quickjs-android"),
            "OCR 插件" to PluginInfo("ocr", "16.0.1",
                "com/google/mlkit/text-recognition-chinese", google = true),
            "二维码插件" to PluginInfo("zxing", "3.6.0", "com/google/zxing/core"),
            "语音/字幕翻译插件" to PluginInfo("voice", "0.3.75",
                "com/alphacephei/vosk-android")
        )

    private fun loadPluginStats() {
        val py = pySub ?: return
        val js = jsSub ?: return
        val jar = jarSub ?: return
        val url = prefs().getString("config_url", "") ?: ""
        val spiderDir = File(filesDir, "spiders")
        val pyCache = spiderDir.listFiles { f -> f.name.endsWith(".py") }?.size ?: 0
        val jsCache = spiderDir.listFiles { f -> f.name.endsWith(".js") }?.size ?: 0
        val jarDir = File(filesDir, "jars")
        val jarFiles = jarDir.listFiles { f -> f.name.endsWith(".jar") }?.toList()
            ?: emptyList()
        val jarMb = jarFiles.sumOf { it.length() } / 1024.0 / 1024.0
        if (url.isEmpty()) {
            py.text = "Chaquopy 17.2.0 · 未设置接口 · 本地缓存 $pyCache 个"
            js.text = "WebView JS 引擎 · 未设置接口 · 本地缓存 $jsCache 个"
            jar.text = "DexClassLoader · 未设置接口 · jar 缓存 ${jarFiles.size} 个"
            return
        }
        thread {
            var pyN = 0; var jsN = 0; var jarN = 0; var err: String? = null
            try {
                val cfg = SpiderManager.parseConfig(
                    SpiderManager.httpGetBytes(url, 15000))
                val sites = cfg.optJSONArray("sites") ?: JSONArray()
                for (i in 0 until sites.length()) {
                    val api = sites.optJSONObject(i)?.optString("api") ?: continue
                    val a = api.substringBefore("?")
                    when {
                        a.endsWith(".py", true) -> pyN++
                        a.endsWith(".js", true) || a.endsWith(".hjs", true) -> jsN++
                        a.startsWith("csp_") -> jarN++
                    }
                }
            } catch (e: Exception) { err = e.message }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (err != null) {
                    py.text = "Chaquopy 17.2.0 · 配置拉取失败 · 本地缓存 $pyCache 个"
                    js.text = "WebView JS 引擎 · 配置拉取失败 · 本地缓存 $jsCache 个"
                    jar.text = "DexClassLoader · 配置拉取失败 · jar 缓存 ${jarFiles.size} 个"
                } else {
                    py.text = "Chaquopy 17.2.0 · Python 3.11 · 当前配置 py 源 $pyN 个 · 缓存 $pyCache 个"
                    js.text = "WebView JS 引擎 · 当前配置 js 源 $jsN 个 · 缓存 $jsCache 个"
                    jar.text = "DexClassLoader · 当前配置 jar 源 $jarN 个 · " +
                        "jar 缓存 ${jarFiles.size} 个(${String.format("%.1f", jarMb)}MB)"
                }
            }
        }
    }

    // ---------- 缓存 ----------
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

    private fun cacheBreakdown(): List<Pair<String, Long>> {
        val update = dirSize(File(cacheDir, "update"))
        val exo = dirSize(File(cacheDir, "exo_cache"))
        val posters = dirSize(File(cacheDir, "posters"))
        val other = (dirSize(cacheDir) - update - exo - posters).coerceAtLeast(0) +
            dirSize(externalCacheDir)
        return listOf(
            "▶️ 播放缓存(封顶64MB)" to exo,
            "🖼 海报图片缓存(磁盘封顶96MB)" to (ImageLoader.memoryCacheBytes() + posters),
            "🌐 其他缓存" to other,
            "🐍🟨 py/js 源缓存" to dirSize(File(filesDir, "spiders")),
            "☕ jar 缓存" to (dirSize(File(filesDir, "jars")) +
                dirSize(File(codeCacheDir, "jar_opt"))),
            "⬆️ 更新包缓存" to update
        )
    }

    private fun refreshCacheRow() {
        val tv = cacheRowVal ?: return
        thread {
            val total = cacheBreakdown().sumOf { it.second }
            runOnUiThread {
                if (!isFinishing && !isDestroyed && !inPanel)
                    tv.text = fmtSize(total)
            }
        }
    }

    private fun refreshCacheInfo() {
        val tv = cacheTv ?: return
        thread {
            val parts = cacheBreakdown()
            val total = parts.sumOf { it.second }
            val text = parts.joinToString("\n") {
                    "${Ui.t(this@SettingsActivity, it.first)}:${fmtSize(it.second)}" } +
                "\n" + Ui.t(this@SettingsActivity, "合计") + ":${fmtSize(total)}"
            runOnUiThread {
                if (!isFinishing && !isDestroyed) tv.text = text
            }
        }
    }

    private fun clearAllCache(): Long {
        val before = cacheBreakdown().sumOf { it.second }
        ImageLoader.clearMemoryCache()
        Ui.clearExoCache()
        listOf(cacheDir, externalCacheDir,
            File(filesDir, "spiders"), File(filesDir, "jars"),
            File(codeCacheDir, "jar_opt")).forEach { d ->
            d?.listFiles()?.forEach { it.deleteRecursively() }
        }
        return (before - cacheBreakdown().sumOf { it.second }).coerceAtLeast(0)
    }
}
