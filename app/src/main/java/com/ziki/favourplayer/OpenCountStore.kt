package com.ziki.favourplayer

import android.content.Context
import org.json.JSONObject

/**
 * 播放次数的本地覆盖层 + 待推增量。
 *
 * 与 FavoriteStore 不同，计数是累加量：本地先 +1，服务端用 PATCH delta 累加。
 * 直接存「期望总数」会在两台设备同时点击时互相覆盖，也不能在推送成功后
 * 把显示值退回旧快照。所以每个 id 存两段：
 *  - confirmed：最近一次已推到服务端的数值（只增不减）
 *  - delta：本机点了但还没推上去的次数
 * 显示值 = max(快照里的服务端值, confirmed) + delta。
 * 推送成功把 delta 搬到 confirmed，界面数字不回退；下次拉到新快照后清理旧记录。
 */
class OpenCountStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("favour_play_count_changes", Context.MODE_PRIVATE)

    fun all(): Map<String, LocalCount> {
        val raw = prefs.getString(KEY_CHANGES, null).orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            buildMap {
                for (key in root.keys()) {
                    val entry = root.optJSONObject(key) ?: continue
                    put(
                        key,
                        LocalCount(
                            confirmed = entry.optInt("c").coerceAtLeast(0),
                            delta = entry.optInt("d").coerceAtLeast(0),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyMap())
    }

    /** 点一次播放：本地先加一，记入待推增量。 */
    fun record(id: String, snapshotValue: Int) {
        val next = all().toMutableMap()
        next[id] = nextCount(next[id], snapshotValue)
        save(next)
    }

    /** 服务端确认了 amount 次累加：搬到 confirmed，显示数字保持不变。 */
    fun confirmed(id: String, amount: Int) {
        if (amount <= 0) return
        val current = all()[id] ?: return
        val next = all().toMutableMap().apply {
            val confirmed = current.confirmed + amount
            val delta = (current.delta - amount).coerceAtLeast(0)
            if (confirmed == 0 && delta == 0) {
                remove(id)
            } else {
                put(id, LocalCount(confirmed, delta))
            }
        }
        save(next)
    }

    /** 未推的增量，供同步时 PATCH。 */
    fun pending(): Map<String, Int> = all().mapValues { it.value.delta }.filterValues { it > 0 }

    fun apply(snapshot: LibrarySnapshot): LibrarySnapshot = applyTo(snapshot, all())

    /** 拉取到新快照后，丢掉服务端已经追上的旧记录，避免存储无限膨胀。 */
    fun cleanup(snapshot: LibrarySnapshot) {
        val byId = snapshot.items.associate { it.id to it.openCount }
        val next = all().filter { (id, count) ->
            val serverValue = byId[id] ?: return@filter false
            count.delta > 0 || count.confirmed > serverValue
        }
        save(next)
    }

    private fun save(map: Map<String, LocalCount>) {
        if (map.isEmpty()) {
            prefs.edit().remove(KEY_CHANGES).apply()
            return
        }
        val root = JSONObject()
        for ((id, count) in map) {
            root.put(id, JSONObject().put("c", count.confirmed).put("d", count.delta))
        }
        prefs.edit().putString(KEY_CHANGES, root.toString()).apply()
    }

    data class LocalCount(val confirmed: Int, val delta: Int)

    companion object {
        private const val KEY_CHANGES = "changes"

        /**
         * 点一次播放后的新计数状态。只在首次记录时取服务端基线；
         * 已有记录时不能拿叠加后的显示值当基线，否则连续点击会把待推
         * 增量滚进 confirmed，数字越加越快。
         */
        internal fun nextCount(current: LocalCount?, snapshotValue: Int): LocalCount =
            LocalCount(
                confirmed = current?.confirmed ?: snapshotValue,
                delta = (current?.delta ?: 0) + 1,
            )

        /** 纯函数：叠加本地未推增量到服务端快照。 */
        internal fun applyTo(snapshot: LibrarySnapshot, changes: Map<String, LocalCount>): LibrarySnapshot {
            if (changes.isEmpty()) return snapshot
            return snapshot.copy(
                items = snapshot.items.map { item ->
                    val local = changes[item.id] ?: return@map item
                    item.copy(openCount = maxOf(item.openCount, local.confirmed) + local.delta)
                },
            )
        }
    }
}
