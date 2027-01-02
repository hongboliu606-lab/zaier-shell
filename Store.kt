package com.zaier.shell

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** 收藏与最近观看:SharedPreferences 存 JSON 数组,最新在前。 */
object Store {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("zaier_store", Context.MODE_PRIVATE)

    private fun read(ctx: Context, name: String): JSONArray =
        try { JSONArray(prefs(ctx).getString(name, "[]")) } catch (e: Exception) { JSONArray() }

    private fun add(ctx: Context, name: String, item: JSONObject, cap: Int) {
        val old = read(ctx, name)
        val out = JSONArray().put(item)
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("key") == item.optString("key") &&
                o.optString("vodId") == item.optString("vodId")) continue
            if (out.length() < cap) out.put(o)
        }
        prefs(ctx).edit().putString(name, out.toString()).apply()
    }

    fun item(key: String, vodId: String, name: String, pic: String,
             siteName: String, apiUrl: String, ext: String): JSONObject =
        JSONObject().put("key", key).put("vodId", vodId).put("name", name)
            .put("pic", pic).put("siteName", siteName)
            .put("apiUrl", apiUrl).put("ext", ext)

    fun addFav(ctx: Context, item: JSONObject) = add(ctx, "favs", item, 200)

    fun removeFav(ctx: Context, key: String, vodId: String) {
        val old = read(ctx, "favs")
        val out = JSONArray()
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("key") == key && o.optString("vodId") == vodId) continue
            out.put(o)
        }
        prefs(ctx).edit().putString("favs", out.toString()).apply()
    }

    /** 观看历史上限 30 条,超了删最旧;设置里关了「记录观看历史」则不再记录。 */
    fun addRecent(ctx: Context, item: JSONObject) {
        val enabled = ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getBoolean("history_enabled", true)
        if (!enabled) return
        add(ctx, "recents", item, 30)
    }

    // ---- 记忆播放进度:按 站key+vod_id+集id 记录,最新在前,上限200条 ----
    fun progressId(key: String, vodId: String, epId: String): String =
        "$key\n$vodId\n$epId"

    /** 无痕只管观看历史;记忆播放单独开关(resume_play),不冲突(爸爸定版)。 */
    fun incognito(ctx: Context): Boolean =
        !ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getBoolean("history_enabled", true)

    private fun resumeEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getBoolean("resume_play", true)

    /** 剧名归一:源站 vod_id 会变(2048等),剧名兜底认同一部。 */
    fun normTitle(t: String): String =
        t.trim().lowercase().replace(Regex("[\\s\\p{Punct}]+"), "")

    /** 保存进度;接近结尾(剩<10秒或>95%)或刚开头(<3秒)则清掉,下次从头播。 */
    fun saveProgress(ctx: Context, id: String, pos: Long, dur: Long) =
        saveProgressAny(ctx, listOf(id), pos, dur)

    /** 同一集多把钥匙一起存(vod_id + 剧名),任一对上都能续;上限放宽防多源互挤。 */
    fun saveProgressAny(ctx: Context, ids: List<String>, pos: Long, dur: Long) {
        val keys = ids.filter { it.isNotBlank() }.distinct()
        if (!resumeEnabled(ctx) || keys.isEmpty()) return
        if (pos < 3000) return
        if (dur > 0 && (dur - pos < 10_000 || pos > dur * 95 / 100)) {
            clearProgressAny(ctx, keys); return
        }
        val old = read(ctx, "progress")
        val out = JSONArray()
        for (id in keys) out.put(JSONObject().put("id", id).put("pos", pos).put("dur", dur))
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("id") in keys) continue
            if (out.length() < 1000) out.put(o)
        }
        prefs(ctx).edit().putString("progress", out.toString()).commit()
    }

    /** 记住上次看到第几集(重进详情直接续那集,不是回第1集)。 */
    fun saveLastEp(ctx: Context, key: String, vodId: String, epIdx: Int,
                   epName: String, lineIdx: Int = 0, title: String = "") {
        if (!resumeEnabled(ctx) || key.isEmpty()) return
        if (vodId.isEmpty() && title.isEmpty()) return
        val e = prefs(ctx).edit()
        val v = "$epIdx\n$epName\n$lineIdx"
        if (vodId.isNotEmpty()) e.putString("lastep_$key\n$vodId", v)
        val nt = normTitle(title)
        if (nt.isNotEmpty()) e.putString("lastep_t_$key\n$nt", v)
        e.commit()
    }

    /** 返回 集序号/集名/线路序号(旧记录没线路时按0)。 */
    fun loadLastEp(ctx: Context, key: String, vodId: String,
                   title: String = ""): Triple<Int, String, Int>? {
        if (!resumeEnabled(ctx) || key.isEmpty()) return null
        val v = (if (vodId.isNotEmpty())
            prefs(ctx).getString("lastep_$key\n$vodId", null) else null)
            ?: normTitle(title).takeIf { it.isNotEmpty() }?.let {
                prefs(ctx).getString("lastep_t_$key\n$it", null) }
            ?: return null
        val parts = v.split("\n")
        val idx = parts.getOrNull(0)?.toIntOrNull() ?: return null
        return Triple(idx, parts.getOrNull(1) ?: "",
            parts.getOrNull(2)?.toIntOrNull() ?: 0)
    }

    fun loadProgress(ctx: Context, id: String): Long {
        if (!resumeEnabled(ctx) || id.isBlank()) return 0L
        val arr = read(ctx, "progress")
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != id) continue
            val pos = o.optLong("pos"); val dur = o.optLong("dur")
            if (pos < 3000) return 0L
            if (dur > 0 && (dur - pos < 10_000 || pos > dur * 95 / 100)) return 0L
            return pos
        }
        return 0L
    }

    fun loadProgressAny(ctx: Context, ids: List<String>): Long {
        for (id in ids.distinct()) {
            val p = loadProgress(ctx, id)
            if (p > 0) return p
        }
        return 0L
    }

    fun clearProgress(ctx: Context, id: String) = clearProgressAny(ctx, listOf(id))

    fun clearProgressAny(ctx: Context, ids: List<String>) {
        val keys = ids.filter { it.isNotBlank() }.toSet()
        val old = read(ctx, "progress")
        val out = JSONArray()
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("id") !in keys) out.put(o)
        }
        prefs(ctx).edit().putString("progress", out.toString()).commit()
    }

    fun recentCount(ctx: Context): Int =
        if (incognito(ctx)) 0 else read(ctx, "recents").length()

    fun clearRecent(ctx: Context) {
        prefs(ctx).edit().remove("recents").apply()
    }

    /** 关观看历史只清观看列表;记忆播放/搜索记录单独开关,不清(爸爸定版)。 */
    fun clearTraces(ctx: Context) {
        prefs(ctx).edit().remove("recents").apply()
    }
    fun isFav(ctx: Context, key: String, vodId: String): Boolean {
        val arr = read(ctx, "favs")
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("key") == key && o.optString("vodId") == vodId) return true
        }
        return false
    }

    /** 弹列表,点一项先加载对应源再进详情;收藏长按一条可删除。 */
    fun showList(act: Activity, title: String, name: String) {
        if (name == "recents" && incognito(act)) {
            Toast.makeText(act, "无痕模式,不记观看历史", Toast.LENGTH_SHORT).show(); return
        }
        val items = ArrayList<JSONObject>()
        val arr = read(act, name)
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { items.add(it) }
        if (items.isEmpty()) {
            Toast.makeText(act, "还没有$title", Toast.LENGTH_SHORT).show(); return
        }
        // 每条:左边海报图(旧收藏没图用剧名首字占位)+右边剧名/站源
        val adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(pos: Int) = items[pos]
            override fun getItemId(pos: Int) = pos.toLong()
            override fun getView(pos: Int, convertView: View?,
                                 parent: ViewGroup?): View {
                val o = items[pos]
                val name = o.optString("name").ifEmpty { "?" }
                val row: LinearLayout
                val poster: ImageView
                val place: TextView
                val titleTv: TextView
                val siteTv: TextView
                if (convertView is LinearLayout && convertView.tag is Array<*>) {
                    row = convertView
                    @Suppress("UNCHECKED_CAST")
                    val h = convertView.tag as Array<View>
                    poster = h[0] as ImageView; place = h[1] as TextView
                    titleTv = h[2] as TextView; siteTv = h[3] as TextView
                } else {
                    poster = ImageView(act).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = FrameLayout.LayoutParams(-1, -1)
                    }
                    place = TextView(act).apply {
                        gravity = Gravity.CENTER; textSize = 22f
                        setTextColor(Color.WHITE)
                        layoutParams = FrameLayout.LayoutParams(-1, -1)
                    }
                    val frame = FrameLayout(act).apply {
                        background = Ui.round(0xFF5B7C99.toInt(), 8, act)
                        layoutParams = LinearLayout.LayoutParams(
                            Ui.dp(act, 56), Ui.dp(act, 78))
                        addView(place); addView(poster)
                    }
                    titleTv = TextView(act).apply {
                        textSize = 16f; maxLines = 2
                        setTextColor(Color.parseColor("#222222"))
                    }
                    siteTv = TextView(act).apply {
                        textSize = 13f
                        setTextColor(Color.parseColor("#888888"))
                        setPadding(0, Ui.dp(act, 4), 0, 0)
                    }
                    val col = LinearLayout(act).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(Ui.dp(act, 14), 0, 0, 0)
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                        addView(titleTv); addView(siteTv)
                    }
                    row = LinearLayout(act).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(Ui.dp(act, 16), Ui.dp(act, 8),
                            Ui.dp(act, 16), Ui.dp(act, 8))
                        addView(frame); addView(col)
                        tag = arrayOf<View>(poster, place, titleTv, siteTv)
                    }
                }
                place.text = name.take(1)
                titleTv.text = name
                siteTv.text = o.optString("siteName")
                val pic = o.optString("pic")
                if (pic.isEmpty()) {
                    poster.setImageBitmap(null); poster.tag = null
                    place.visibility = View.VISIBLE
                } else {
                    ImageLoader.load(poster, pic) { ok ->
                        place.visibility = if (ok) View.GONE else View.VISIBLE
                    }
                }
                return row
            }
        }
        val list = ListView(act).apply { this.adapter = adapter }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            if (name == "favs") addView(TextView(act).apply {
                text = Ui.t(act, "长按一条可以删除")
                textSize = 13f
                setPadding(Ui.dp(act, 20), Ui.dp(act, 8), Ui.dp(act, 20), 0)
            })
            addView(list, LinearLayout.LayoutParams(-1, Ui.dp(act, 420)))
        }
        lateinit var dlg: AlertDialog
        list.setOnItemClickListener { _, _, which, _ ->
            val o = items.getOrNull(which) ?: return@setOnItemClickListener
            dlg.dismiss()
            val key = o.optString("key")
            SpiderManager.loadSpider(act, key, o.optString("apiUrl"),
                o.optString("ext")) { err ->
                if (err != null) {
                    Toast.makeText(act, "源加载失败: $err", Toast.LENGTH_LONG).show()
                } else {
                    act.startActivity(Intent(act, DetailActivity::class.java).apply {
                        putExtra("key", key)
                        putExtra("vodId", o.optString("vodId"))
                        putExtra("vodName", o.optString("name"))
                        putExtra("siteName", o.optString("siteName"))
                        putExtra("apiUrl", o.optString("apiUrl"))
                        putExtra("ext", o.optString("ext"))
                        putExtra("pic", o.optString("pic"))
                    })
                }
            }
        }
        if (name == "favs") list.setOnItemLongClickListener { _, _, which, _ ->
            val o = items.getOrNull(which) ?: return@setOnItemLongClickListener true
            AlertDialog.Builder(act)
                .setTitle("删除收藏")
                .setMessage("删掉「${o.optString("name")}」?")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除") { _, _ ->
                    removeFav(act, o.optString("key"), o.optString("vodId"))
                    items.removeAt(which)
                    adapter.notifyDataSetChanged()
                    Toast.makeText(act, "已删除收藏", Toast.LENGTH_SHORT).show()
                    if (items.isEmpty()) dlg.dismiss()
                }.show()
            true
        }
        dlg = AlertDialog.Builder(act).setTitle(Ui.t(act, title))
            .setView(box)
            .setNegativeButton("关闭", null)
            .create()
        dlg.show()
    }
}
