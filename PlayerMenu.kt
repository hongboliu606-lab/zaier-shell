package com.zaier.shell

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * ⋮ 功能菜单面板:首页顶栏和全屏播放顶栏共用同一套。
 * 清晰度/弹幕/下载/画幅/投屏/小窗 + 设置入口。
 * 首页没在播放时,播放相关项置灰,点了提示进播放后可用;
 * 弹幕开关、画幅作用于默认设置(SharedPreferences),首页改了播放时生效。
 */
object PlayerMenu {

    interface Host {
        /** 当前是否在播放(首页 false,全屏播放 true)。 */
        val playing: Boolean
        /** 清晰度行右值,如「线路1 · 1080p」。 */
        fun qualityLabel(): String
        /** 打开清晰度(线路/画质)选择;返回 false 表示当前不可用。 */
        fun onQuality(): Boolean
        fun danmakuOn(): Boolean
        fun onDanmaku(on: Boolean)
        /** 语音翻译开关(全屏播放页实现,首页默认关)。 */
        fun voiceOn(): Boolean = false
        fun onVoice(on: Boolean) {}
        /** 下载当前集;返回 false 表示当前不可用。 */
        fun onDownload(): Boolean
        fun ratioLabel(): String
        /** 打开画幅选择(播放页弹面板,首页弹默认画幅选择框)。 */
        fun onRatio()
        /** 打开投屏(设备列表);返回 false 表示当前不可用。 */
        fun onCast(): Boolean
        /** 进小窗(画中画);返回 false 表示当前不可用。 */
        fun onPip(): Boolean
        fun onSettings()
        /** 播放信息面板(全屏播放页实现);返回 false 表示当前不可用。 */
        fun onPlayInfo(): Boolean = false
        /** 当前倍速(首页为默认倍速,播放页为当前播放倍速)。 */
        fun speed(): Float = 1f
        /** 点选倍速档位即改。 */
        fun onSpeed(s: Float) {}
    }

    /** 倍速档位(菜单顶部一行)。 */
    val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f, 3f, 5f)
    fun speedText(s: Float): String =
        (if (s % 1f == 0f) s.toInt().toString() else s.toString()) + "x"

    /** 画幅选项(原屏显比例改名,加 16:9 / 4:3 定框)。 */
    val RATIOS = listOf("原屏", "裁剪", "铺满", "16:9", "9:16", "4:3")

    fun show(act: Activity, host: Host) {
        val d = { v: Int -> Ui.dp(act, v) }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF21A1A1A.toInt())
            setPadding(d(6), d(10), d(6), d(10))
        }
        box.addView(TextView(act).apply {
            text = Ui.t(act, if (host.playing) "播放菜单" else "功能菜单")
            textSize = 17f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(d(14), d(4), d(14), d(10))
        })

        // 顶部倍速档位行:选中高亮,点选即改当前播放倍速
        val speedRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(d(14), d(2), d(14), d(8))
        }
        speedRow.addView(TextView(act).apply {
            text = Ui.t(act, "倍速"); textSize = 15f; setTextColor(Color.WHITE)
            setPadding(0, 0, d(10), 0)
        })
        val speedChips = ArrayList<TextView>()
        fun paintSpeed() {
            val cur = host.speed()
            speedChips.forEachIndexed { i, chip ->
                val sel = SPEEDS[i] == cur
                chip.setTextColor(if (sel) Color.parseColor("#1A1A1A") else Color.WHITE)
                chip.background = if (sel) Ui.round(Color.WHITE, 14, act)
                    else Ui.round(0x33FFFFFF, 14, act)
            }
        }
        for (s in SPEEDS) {
            val chip = TextView(act).apply {
                text = speedText(s); textSize = 13f; gravity = Gravity.CENTER
                setPadding(d(2), d(6), d(2), d(6))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    setMargins(d(2), 0, d(2), 0) }
                setOnClickListener {
                    host.onSpeed(s); paintSpeed()
                    Toast.makeText(act, "倍速 ${speedText(s)}",
                        Toast.LENGTH_SHORT).show()
                }
            }
            speedChips.add(chip); speedRow.addView(chip)
        }
        paintSpeed()
        box.addView(speedRow)

        lateinit var dialog: AlertDialog
        fun needPlay(): Boolean {
            if (host.playing) return true
            Toast.makeText(act, "进播放后可用", Toast.LENGTH_SHORT).show()
            return false
        }
        // 一行菜单:左图标+标题(+小字说明),右值+›;enabled=false 时置灰
        fun row(icon: String, label: String, sub: String = "",
                value: () -> String = { "" }, enabled: Boolean = true,
                click: () -> Unit): LinearLayout {
            val r = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(d(14), d(11), d(14), d(11))
                isClickable = true
                alpha = if (enabled) 1f else 0.45f
                setOnClickListener { click() }
            }
            r.addView(TextView(act).apply {
                text = icon; textSize = 18f; setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(d(34), -2)
            })
            val mid = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            mid.addView(TextView(act).apply {
                text = Ui.t(act, label); textSize = 16f; setTextColor(Color.WHITE)
            })
            if (sub.isNotEmpty()) mid.addView(TextView(act).apply {
                text = Ui.t(act, sub); textSize = 12f; setTextColor(0xB3FFFFFF.toInt())
                setPadding(0, d(2), 0, 0)
            })
            r.addView(mid)
            val valueTv = TextView(act).apply {
                text = Ui.t(act, value()); textSize = 14f
                setTextColor(0xCCFFFFFF.toInt()); maxLines = 1
            }
            r.addView(valueTv)
            r.addView(TextView(act).apply {
                text = "  ›"; textSize = 16f; setTextColor(0x99FFFFFF.toInt())
            })
            r.tag = valueTv
            box.addView(r)
            return r
        }
        fun divider() {
            box.addView(View(act).apply {
                setBackgroundColor(0x33FFFFFF)
                layoutParams = LinearLayout.LayoutParams(-1, d(1)).apply {
                    setMargins(d(14), d(6), d(14), d(6))
                }
            })
        }

        row("🎞", "清晰度", if (host.playing) "切换线路 / 画质" else "播放时切换线路 / 画质",
            { host.qualityLabel() }, host.playing) {
            if (needPlay() && host.onQuality()) dialog.dismiss()
        }
        lateinit var danmakuRow: LinearLayout
        danmakuRow = row("💬", "弹幕", "当前源无弹幕数据时不显示",
            { if (host.danmakuOn()) "开" else "关" }) {
            val on = !host.danmakuOn()
            host.onDanmaku(on)
            (danmakuRow.tag as TextView).text = if (on) "开" else "关"
        }
        lateinit var voiceRow: LinearLayout
        voiceRow = row("🎙", "语音/字幕翻译", "说话+外语字幕翻中文,底部出字幕(语音延迟约2~4秒)",
            { if (host.voiceOn()) "开" else "关" }, host.playing) {
            if (needPlay()) {
                val on = !host.voiceOn()
                host.onVoice(on)
                (voiceRow.tag as TextView).text = if (on) "开" else "关"
            }
        }
        row("⬇", "下载", if (host.playing) "选 1DM 下载 / 本地下载(壳子内置)" else "播放时下载当前集",
            enabled = host.playing) {
            if (needPlay() && host.onDownload()) dialog.dismiss()
        }
        row("🖼", "画幅", if (host.playing) "" else "默认画幅,播放时生效",
            { host.ratioLabel() }) {
            dialog.dismiss(); host.onRatio()
        }
        row("📺", "投屏", if (host.playing) "DLNA 设备 / 系统投屏" else "播放时投到电视",
            enabled = host.playing) {
            if (needPlay() && host.onCast()) dialog.dismiss()
        }
        row("🪟", "小窗播放", if (host.playing) "画中画,边看边用别的 App" else "播放时进画中画",
            enabled = host.playing) {
            if (needPlay() && host.onPip()) dialog.dismiss()
        }
        divider()
        row("⚙", "设置") {
            dialog.dismiss(); host.onSettings()
        }
        row("ℹ", "播放信息", if (host.playing) "编码/解码/网速/内存/设备" else "播放时查看",
            enabled = host.playing) {
            if (needPlay() && host.onPlayInfo()) dialog.dismiss()
        }

        dialog = AlertDialog.Builder(act)
            .setView(ScrollView(act).apply { addView(box) })
            .create()
        dialog.show()
    }

    /** 首页用:默认画幅选择框(存 player_ratio,和设置页/播放页同一键)。 */
    fun showDefaultRatio(act: Activity, onPick: (String) -> Unit = {}) {
        val prefs = act.getSharedPreferences("zaier", Activity.MODE_PRIVATE)
        val cur = prefs.getString("player_ratio", "裁剪") ?: "裁剪"
        val items = RATIOS.toTypedArray()
        AlertDialog.Builder(act)
            .setTitle("默认画幅")
            .setSingleChoiceItems(items, items.indexOf(cur)) { dlg, which ->
                prefs.edit().putString("player_ratio", items[which]).apply()
                Toast.makeText(act, "画幅:${items[which]}",
                    Toast.LENGTH_SHORT).show()
                onPick(items[which])
                dlg.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
