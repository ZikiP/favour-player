package com.ziki.favourplayer

import android.content.Context
import org.json.JSONObject

/** 本机高光记录；atMs 是播放位置，revision 是已知服务端修订号，pending 表示本地有未同步修改。 */
data class Highlight(
    val atMs: Long,
    val clientUpdatedAt: Long,
    val revision: Long = 0L,
    val pending: Boolean = false,
)

/** 按作品的 workKey 存一条高光，换版本仍然共用。 */
class HighlightStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("favour_highlights", Context.MODE_PRIVATE)

    /** 包含 atMs=0 的删除墓碑，供同步内部判断；UI 用 [get]。 */
    fun getRecord(workKey: String): Highlight? {
        if (workKey.isBlank()) return null
        val raw = prefs.getString(workKey, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            Highlight(
                atMs = json.optLong("atMs"),
                clientUpdatedAt = json.optLong("clientUpdatedAt"),
                revision = json.optLong("revision", 0L).coerceAtLeast(0L),
                // 旧版本落盘没有 pending 字段，按待同步处理一次
                pending = json.optBoolean("pending", true),
            )
        }.getOrNull()
    }

    fun get(workKey: String): Highlight? {
        val record = getRecord(workKey) ?: return null
        return if (record.atMs > 0L) record else null
    }

    /** 列出本机全部高光（含 atMs=0 的删除墓碑），供点同步时全量推给服务端。 */
    fun all(): Map<String, Highlight> {
        val out = HashMap<String, Highlight>()
        for (key in prefs.all.keys) {
            getRecord(key)?.let { out[key] = it }
        }
        return out
    }

    private fun write(workKey: String, record: Highlight) {
        prefs.edit()
            .putString(
                workKey,
                JSONObject()
                    .put("atMs", record.atMs)
                    .put("clientUpdatedAt", record.clientUpdatedAt)
                    .put("revision", record.revision)
                    .put("pending", record.pending)
                    .toString(),
            )
            .apply()
    }

    fun save(workKey: String, atMs: Long, clientUpdatedAt: Long = System.currentTimeMillis()) {
        if (workKey.isBlank() || atMs <= 0L) return
        val existing = getRecord(workKey)
        write(
            workKey,
            Highlight(
                atMs = atMs,
                clientUpdatedAt = clientUpdatedAt,
                revision = existing?.revision ?: 0L,
                pending = true,
            ),
        )
    }

    /** 删除也留一条 atMs=0 的墓碑，时间戳/修订号比较时才不会把新删除顶回来。 */
    fun clear(workKey: String, clientUpdatedAt: Long = System.currentTimeMillis()) {
        if (workKey.isBlank()) return
        val existing = getRecord(workKey)
        write(
            workKey,
            Highlight(
                atMs = 0L,
                clientUpdatedAt = clientUpdatedAt,
                revision = existing?.revision ?: 0L,
                pending = true,
            ),
        )
    }

    /** 采纳服务端权威记录（修订号冲突/拉取更新），清掉待推标记。 */
    fun applyRemote(workKey: String, record: Highlight) {
        if (workKey.isBlank()) return
        write(workKey, record.copy(pending = false))
    }

    /** 推送成功后仅在本地记录仍是发送时那条时标记同步，避免覆盖请求期间的新操作。 */
    fun markSyncedIfMatch(workKey: String, sent: Highlight, revision: Long) {
        val current = getRecord(workKey) ?: return
        if (current.atMs != sent.atMs ||
            current.clientUpdatedAt != sent.clientUpdatedAt ||
            current.revision != sent.revision
        ) {
            return
        }
        write(workKey, current.copy(revision = revision, pending = false))
    }
}
