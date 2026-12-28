package com.ziki.favourplayer

import android.content.Context
import org.json.JSONObject

/** 一条待同步的最爱变更：期望值 + 本机改动时间（旧协议）+ 已知服务端修订号。 */
data class FavoriteChange(
    val favorite: Boolean,
    val clientUpdatedAt: Long,
    val baseRevision: Long = 0L,
)

/** 服务端确认后的最爱状态与修订号。 */
data class FavoriteState(
    val favorite: Boolean,
    val revision: Long = 0L,
)

/**
 * 「喜爱」的本地覆盖层 + 待同步队列。
 *
 * 用户点爱心时先写这里，界面立刻生效；服务端还没确认的变更留在队列里，
 * 下次同步补推。这样离线也能改，不会像以前那样只能只读服务端下发的值。
 *
 * 覆盖层叠加在 [SyncStore.loadCached] 的快照之上——本地文件保持服务端原样，
 * 未推送的改动单独存在这里，服务端确认后只清掉与发送时完全一致的那条，
 * 避免推送期间用户又点了一次被误清。旧版本存的 bool 值仍可读取。
 */
class FavoriteStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("favour_favorite_changes", Context.MODE_PRIVATE)

    /** id -> 期望值 + 改动时间，既是覆盖层也是待推队列。 */
    fun pending(): Map<String, FavoriteChange> = synchronized(LOCK) {
        decodeChanges(prefs.getString(KEY_CHANGES, null).orEmpty())
    }

    /** id -> 期望的 favorite 值（兼容旧调用与覆盖层）。 */
    fun all(): Map<String, Boolean> = pending().mapValues { it.value.favorite }

    fun set(id: String, favorite: Boolean, baseRevision: Long = 0L) {
        if (id.isBlank()) return
        synchronized(LOCK) {
            val next = decodeChanges(prefs.getString(KEY_CHANGES, null).orEmpty()).toMutableMap()
            val previous = next[id]
            val stamp = nextTimestamp(previous?.clientUpdatedAt ?: 0L, System.currentTimeMillis())
            val base = if (baseRevision > 0L) baseRevision else previous?.baseRevision ?: 0L
            next[id] = FavoriteChange(favorite, stamp, base)
            save(next)
        }
    }

    /** 只移除仍与发送时一致的条目；被新点击覆盖的条目保留给下次推送。 */
    fun clearConfirmed(confirmed: Map<String, FavoriteChange>) {
        if (confirmed.isEmpty()) return
        synchronized(LOCK) {
            val current = decodeChanges(prefs.getString(KEY_CHANGES, null).orEmpty())
            val next = current.toMutableMap()
            var changed = false
            for ((id, sent) in confirmed) {
                if (next[id] == sent) {
                    next.remove(id)
                    changed = true
                }
            }
            if (changed) save(next)
        }
    }

    fun apply(snapshot: LibrarySnapshot): LibrarySnapshot = applyTo(snapshot, all())

    private fun save(map: Map<String, FavoriteChange>) {
        if (map.isEmpty()) {
            prefs.edit().remove(KEY_CHANGES).apply()
            return
        }
        prefs.edit().putString(KEY_CHANGES, encodeChanges(map)).apply()
    }

    companion object {
        private const val KEY_CHANGES = "changes"
        private val LOCK = Any()

        internal fun nextTimestamp(previous: Long, now: Long): Long =
            maxOf(now.coerceAtLeast(0L), previous.coerceAtLeast(0L) + 1L)

        /** 读取队列：同时兼容旧版本的 id -> bool 格式。 */
        internal fun decodeChanges(raw: String): Map<String, FavoriteChange> {
            if (raw.isBlank()) return emptyMap()
            val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
            return buildMap {
                for (key in root.keys()) {
                    if (key.isBlank()) continue
                    when (val value = root.opt(key)) {
                        is Boolean -> put(key, FavoriteChange(value, 0L, 0L))
                        is JSONObject -> {
                            if (!value.has("favorite")) continue
                            val favorite = value.optBoolean("favorite")
                            val stamp = value.optLong("clientUpdatedAt", 0L).coerceAtLeast(0L)
                            val base = value.optLong("baseRevision", 0L).coerceAtLeast(0L)
                            put(key, FavoriteChange(favorite, stamp, base))
                        }
                    }
                }
            }
        }

        internal fun encodeChanges(changes: Map<String, FavoriteChange>): String {
            val root = JSONObject()
            for ((id, change) in changes) {
                root.put(
                    id,
                    JSONObject()
                        .put("favorite", change.favorite)
                        .put("clientUpdatedAt", change.clientUpdatedAt)
                        .put("baseRevision", change.baseRevision),
                )
            }
            return root.toString()
        }

        /** 纯函数：把本地待推的喜爱变更叠加到服务端快照上。 */
        internal fun applyTo(snapshot: LibrarySnapshot, changes: Map<String, Boolean>): LibrarySnapshot {
            if (changes.isEmpty()) return snapshot
            return snapshot.copy(
                items = snapshot.items.map { item ->
                    changes[item.id]?.let { item.copy(favorite = it) } ?: item
                },
            )
        }
    }
}
