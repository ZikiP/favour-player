package com.ziki.favourplayer

import android.content.Context
import org.json.JSONObject

/**
 * 「喜爱」的本地覆盖层 + 待同步队列。
 *
 * 用户点爱心时先写这里，界面立刻生效；服务端还没确认的变更留在队列里，
 * 下次同步补推。这样离线也能改，不会像以前那样只能只读服务端下发的值。
 *
 * 覆盖层叠加在 [SyncStore.loadCached] 的快照之上——本地文件保持服务端原样，
 * 未推送的改动单独存在这里，推送成功后移除，届时服务端已是新值。
 */
class FavoriteStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("favour_favorite_changes", Context.MODE_PRIVATE)

    /** id -> 期望的 favorite 值，既是覆盖层也是待推队列。 */
    fun all(): Map<String, Boolean> {
        val raw = prefs.getString(KEY_CHANGES, null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            buildMap {
                for (key in root.keys()) put(key, root.optBoolean(key))
            }
        }.getOrDefault(emptyMap())
    }

    fun set(id: String, favorite: Boolean) {
        val next = all().toMutableMap().apply { put(id, favorite) }
        save(next)
    }

    fun clear(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val next = all().toMutableMap().apply { ids.forEach { id -> remove(id) } }
        save(next)
    }

    fun apply(snapshot: LibrarySnapshot): LibrarySnapshot = applyTo(snapshot, all())

    private fun save(map: Map<String, Boolean>) {
        if (map.isEmpty()) {
            prefs.edit().remove(KEY_CHANGES).apply()
            return
        }
        val root = JSONObject()
        for ((id, favorite) in map) root.put(id, favorite)
        prefs.edit().putString(KEY_CHANGES, root.toString()).apply()
    }

    companion object {
        private const val KEY_CHANGES = "changes"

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
