package com.zaier.shell

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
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

    private fun resumeEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences("zaier", Context.MODE_PRIVATE)
            .getBoolean("resume_play", true)

    /** 保存进度;接近结尾(剩<10秒或>95%)或刚开头(<3秒)则清掉,下次从头播。 */
    fun saveProgress(ctx: Context, id: String, pos: Long, dur: Long) {
        if (!resumeEnabled(ctx) || id.isBlank()) return
        if (pos < 3000 || (dur > 0 && (dur - pos < 10_000 || pos > dur * 95 / 100))) {
            clearProgress(ctx, id); return
        }
        val old = read(ctx, "progress")
        val out = JSONArray().put(JSONObject().put("id", id).put("pos", pos).put("dur", dur))
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("id") == id) continue
            if (out.length() < 200) out.put(o)
        }
        prefs(ctx).edit().putString("progress", out.toString()).apply()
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

    fun clearProgress(ctx: Context, id: String) {
        val old = read(ctx, "progress")
        val out = JSONArray()
        for (i in 0 until old.length()) {
            val o = old.optJSONObject(i) ?: continue
            if (o.optString("id") != id) out.put(o)
        }
        prefs(ctx).edit().putString("progress", out.toString()).apply()
    }

    fun recentCount(ctx: Context): Int = read(ctx, "recents").length()

    fun clearRecent(ctx: Context) {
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

    /** 弹列表,点一项先加载对应源再进详情。 */
    fun showList(act: Activity, title: String, name: String) {
        val arr = read(act, name)
        if (arr.length() == 0) {
            Toast.makeText(act, "还没有$title", Toast.LENGTH_SHORT).show(); return
        }
        val labels = (0 until arr.length()).map {
            val o = arr.optJSONObject(it)
            (o?.optString("name") ?: "?") + "  ·  " + (o?.optString("siteName") ?: "")
        }.toTypedArray()
        AlertDialog.Builder(act).setTitle(title)
            .setItems(labels) { _, which ->
                val o = arr.optJSONObject(which) ?: return@setItems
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
            }.show()
    }
}
