package com.ziki.favourplayer

import android.content.Context
import org.json.JSONObject

/** 本机高光记录；atMs 是播放位置，clientUpdatedAt 用来和服务端裁决先后。 */
data class Highlight(
    val atMs: Long,
    val clientUpdatedAt: Long,
)

/** 按作品的 workKey 存一条高光，换版本仍然共用。 */
class HighlightStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("favour_highlights", Context.MODE_PRIVATE)

    fun get(workKey: String): Highlight? {
        if (workKey.isBlank()) return null
        val raw = prefs.getString(workKey, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val at = json.optLong("atMs")
            if (at <= 0L) null else Highlight(at, json.optLong("clientUpdatedAt"))
        }.getOrNull()
    }

    /** 列出本机全部高光（含 atMs=0 的删除墓碑），供点同步时全量推给服务端。 */
    fun all(): Map<String, Highlight> {
        val out = HashMap<String, Highlight>()
        for (key in prefs.all.keys) {
            val raw = prefs.getString(key, null) ?: continue
            runCatching {
                val json = JSONObject(raw)
                out[key] = Highlight(json.optLong("atMs"), json.optLong("clientUpdatedAt"))
            }
        }
        return out
    }

    fun save(workKey: String, atMs: Long, clientUpdatedAt: Long = System.currentTimeMillis()) {
        if (workKey.isBlank() || atMs <= 0L) return
        prefs.edit()
            .putString(
                workKey,
                JSONObject()
                    .put("atMs", atMs)
                    .put("clientUpdatedAt", clientUpdatedAt)
                    .toString(),
            )
            .apply()
    }

    /** 删除也留一条 atMs=0 的墓碑，时间戳比较时才不会把新删除顶回来。 */
    fun clear(workKey: String, clientUpdatedAt: Long = System.currentTimeMillis()) {
        if (workKey.isBlank()) return
        prefs.edit()
            .putString(
                workKey,
                JSONObject()
                    .put("atMs", 0L)
                    .put("clientUpdatedAt", clientUpdatedAt)
                    .toString(),
            )
            .apply()
    }
}
