package com.ziki.favourplayer

import android.content.Context
import org.json.JSONObject

data class PlaybackProgress(
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val revision: Long = 0L,
    val pending: Boolean = false,
) {
    val fraction: Float
        get() = if (durationMs > 0L) {
            (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        } else {
            0f
        }

    val remainingMs: Long
        get() = (durationMs - positionMs).coerceAtLeast(0L)

    val resumable: Boolean
        get() = durationMs > 0L &&
            positionMs >= MIN_RESUME_MS &&
            positionMs < durationMs - MIN_RESUME_MS

    companion object {
        const val MIN_RESUME_MS = 30_000L
    }
}

class PlaybackStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("favour_playback", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): Map<String, PlaybackProgress> {
        val root = readRoot()
        val result = LinkedHashMap<String, PlaybackProgress>()
        for (key in root.keys()) {
            val entry = root.optJSONObject(key) ?: continue
            val progress = parseEntry(entry)
            if (progress.resumable) result[key] = progress
        }
        return result
    }

    @Synchronized
    fun load(key: String): PlaybackProgress? = all()[key]

    /** 含 position=0 的本地清除墓碑，供同步判断 baseRevision。 */
    @Synchronized
    fun record(key: String): PlaybackProgress? {
        if (key.isBlank()) return null
        val entry = readRoot().optJSONObject(key) ?: return null
        return parseEntry(entry)
    }

    @Synchronized
    fun rawRevision(key: String): Long = record(key)?.revision ?: 0L

    @Synchronized
    fun pendingEntries(): Map<String, PlaybackProgress> {
        val root = readRoot()
        val result = LinkedHashMap<String, PlaybackProgress>()
        for (key in root.keys()) {
            val entry = root.optJSONObject(key) ?: continue
            val progress = parseEntry(entry)
            if (!progress.pending || progress.durationMs <= 0L) continue
            if (progress.positionMs == 0L || progress.resumable) result[key] = progress
        }
        return result
    }

    @Synchronized
    fun save(key: String, positionMs: Long, durationMs: Long) {
        val existing = record(key)
        saveInternal(
            key,
            positionMs,
            durationMs,
            System.currentTimeMillis(),
            existing?.revision ?: 0L,
            pending = true,
        )
    }

    /**
     * 旧调用兼容：按本地修改写入（保留已知修订号并标记待推）。
     * 远端落地请使用 [saveRemoteAt]。
     */
    @Synchronized
    fun saveAt(key: String, positionMs: Long, durationMs: Long, updatedAt: Long) {
        val existing = record(key)
        saveInternal(key, positionMs, durationMs, updatedAt, existing?.revision ?: 0L, pending = true)
    }

    /** 采纳服务端权威进度（含 position=0 清除），记录修订号并清待推标记。 */
    @Synchronized
    fun saveRemoteAt(
        key: String,
        positionMs: Long,
        durationMs: Long,
        updatedAt: Long,
        revision: Long,
    ) {
        saveInternal(
            key,
            positionMs,
            durationMs,
            if (updatedAt > 0L) updatedAt else System.currentTimeMillis(),
            revision.coerceAtLeast(0L),
            pending = false,
        )
    }

    /** 推送成功后仅在本地仍是发送时那条时更新修订号并清待推。 */
    @Synchronized
    fun markSyncedIfMatch(key: String, sent: PlaybackProgress, revision: Long) {
        val current = record(key) ?: return
        if (current.positionMs != sent.positionMs ||
            current.durationMs != sent.durationMs ||
            current.updatedAt != sent.updatedAt ||
            current.revision != sent.revision
        ) {
            return
        }
        saveInternal(
            key,
            current.positionMs,
            current.durationMs,
            current.updatedAt,
            revision.coerceAtLeast(0L),
            pending = false,
        )
    }

    /** 冲突/拉取时采纳服务端值；若请求期间本地又改了则保留本地新操作。 */
    @Synchronized
    fun applyRemoteIfMatch(
        key: String,
        sent: PlaybackProgress,
        positionMs: Long,
        durationMs: Long,
        updatedAt: Long,
        revision: Long,
    ) {
        val current = record(key) ?: return
        if (current.positionMs != sent.positionMs ||
            current.durationMs != sent.durationMs ||
            current.updatedAt != sent.updatedAt ||
            current.revision != sent.revision
        ) {
            return
        }
        saveRemoteAt(key, positionMs, durationMs, updatedAt, revision)
    }

    @Synchronized
    fun clear(key: String) {
        val existing = record(key) ?: return
        saveInternal(
            key,
            0L,
            existing.durationMs,
            System.currentTimeMillis(),
            existing.revision,
            pending = true,
        )
    }

    private fun saveInternal(
        key: String,
        positionMs: Long,
        durationMs: Long,
        updatedAt: Long,
        revision: Long,
        pending: Boolean,
    ) {
        if (key.isBlank() || durationMs <= 0L) return
        val root = readRoot()
        val position = positionMs.coerceIn(0L, durationMs)
        root.put(
            key,
            JSONObject()
                .put("position", position)
                .put("duration", durationMs)
                .put("updated", updatedAt)
                .put("revision", revision.coerceAtLeast(0L))
                .put("pending", pending),
        )
        trim(root)
        prefs.edit().putString(KEY_PROGRESS, root.toString()).apply()
    }

    private fun parseEntry(entry: JSONObject): PlaybackProgress = PlaybackProgress(
        positionMs = entry.optLong("position"),
        durationMs = entry.optLong("duration"),
        updatedAt = entry.optLong("updated"),
        revision = entry.optLong("revision", 0L).coerceAtLeast(0L),
        // 旧版本落盘没有 pending 字段，按待同步处理一次
        pending = entry.optBoolean("pending", true),
    )

    private fun readRoot(): JSONObject {
        val raw = prefs.getString(KEY_PROGRESS, null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
    }

    private fun trim(root: JSONObject) {
        val keys = root.keys().asSequence().sortedByDescending { key ->
            root.optJSONObject(key)?.optLong("updated") ?: 0L
        }.toList()
        if (keys.size <= MAX_ENTRIES) return
        keys.drop(MAX_ENTRIES).forEach(root::remove)
    }

    private companion object {
        const val KEY_PROGRESS = "progress"
        const val MAX_ENTRIES = 200
    }
}
