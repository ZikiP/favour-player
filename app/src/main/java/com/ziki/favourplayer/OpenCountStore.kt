package com.ziki.favourplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 播放次数的本地覆盖层 + 待推增量。
 *
 * 与 FavoriteStore 不同，计数是累加量：本地先 +1，服务端用 PATCH delta 累加。
 * 直接存「期望总数」会在两台设备同时点击时互相覆盖，也不能在推送成功后
 * 把显示值退回旧快照。所以每个 id 存两段：
 *  - confirmed：最近一次已推到服务端的数值（只增不减）
 *  - delta：本机点了但还没推上去的次数
 * 显示值 = max(快照里的服务端值, confirmed) + delta。
 *
 * 每次点击生成一条带唯一 requestId 的待推增量；推送失败或响应丢失重试时沿用
 * 同一个 requestId，服务端按 requestId 幂等重放，不会重复累加。
 */
class OpenCountStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("favour_play_count_changes", Context.MODE_PRIVATE)

    data class PendingCount(val requestId: String, val delta: Int)
    data class PendingRequest(val id: String, val requestId: String, val delta: Int)

    fun all(): Map<String, LocalCount> = decodeCounts(prefs.getString(KEY_CHANGES, null).orEmpty())

    /** 点一次播放：本地先加一，并为这次点击记录一个稳定的待推 requestId。 */
    fun record(id: String, snapshotValue: Int) {
        if (id.isBlank()) return
        synchronized(LOCK) {
            val next = all().toMutableMap()
            val previous = next[id]
            val base = nextCount(previous, snapshotValue)
            val request = PendingCount(newRequestId(), 1)
            next[id] = base.copy(requests = (previous?.requests ?: emptyList()) + request)
            save(next)
        }
    }

    /** 服务端确认了某条 requestId 的增量：移除该请求并把数值搬到 confirmed，显示不回退。 */
    fun confirmRequest(id: String, requestId: String, fallbackAmount: Int = 0) {
        if (id.isBlank() || requestId.isBlank()) return
        synchronized(LOCK) {
            val current = all()
            val entry = current[id] ?: return
            val index = entry.requests.indexOfFirst { it.requestId == requestId }
            val applied = if (index >= 0) entry.requests[index].delta else fallbackAmount
            if (applied <= 0) return
            val remaining = if (index >= 0) {
                entry.requests.filterIndexed { idx, _ -> idx != index }
            } else {
                entry.requests
            }
            val confirmed = entry.confirmed + applied
            val delta = (entry.delta - applied).coerceAtLeast(0)
            val next = current.toMutableMap()
            if (confirmed <= 0 && delta <= 0) {
                next.remove(id)
            } else {
                next[id] = LocalCount(confirmed, delta, remaining)
            }
            save(next)
        }
    }

    /** 未推的增量（汇总，兼容旧调用）。 */
    fun pending(): Map<String, Int> = all().mapValues { it.value.delta }.filterValues { it > 0 }

    /** 未推的逐条请求，每条携带持久化的 requestId。 */
    fun pendingRequests(): List<PendingRequest> =
        all().flatMap { (id, count) ->
            count.requests
                .filter { it.delta > 0 }
                .map { PendingRequest(id, it.requestId, it.delta) }
        }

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
        prefs.edit().putString(KEY_CHANGES, encodeCounts(map)).apply()
    }

    data class LocalCount(
        val confirmed: Int,
        val delta: Int,
        val requests: List<PendingCount> = emptyList(),
    )

    companion object {
        private const val KEY_CHANGES = "changes"
        private val LOCK = Any()

        internal fun newRequestId(): String = UUID.randomUUID().toString()

        internal fun legacyRequestId(id: String): String = "legacy:$id"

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

        /** 读取队列：兼容旧版 {c,d} 格式，旧待推增量会生成稳定的 legacy requestId。 */
        internal fun decodeCounts(raw: String): Map<String, LocalCount> {
            if (raw.isBlank()) return emptyMap()
            val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
            return buildMap {
                for (key in root.keys()) {
                    if (key.isBlank()) continue
                    val entry = root.optJSONObject(key) ?: continue
                    val confirmed = entry.optInt("c").coerceAtLeast(0)
                    val storedDelta = entry.optInt("d").coerceAtLeast(0)
                    val requests = mutableListOf<PendingCount>()
                    val array = entry.optJSONArray("r")
                    if (array != null) {
                        for (index in 0 until array.length()) {
                            val item = array.optJSONObject(index) ?: continue
                            val requestId = item.optString("id").trim()
                            val amount = item.optInt("d").coerceAtLeast(0)
                            if (requestId.isNotEmpty() && amount > 0) {
                                requests += PendingCount(requestId, amount)
                            }
                        }
                    }
                    if (requests.isEmpty() && storedDelta > 0) {
                        requests += PendingCount(legacyRequestId(key), storedDelta)
                    }
                    val delta = if (requests.isEmpty()) storedDelta else requests.sumOf { it.delta }
                    if (confirmed <= 0 && delta <= 0) continue
                    put(key, LocalCount(confirmed, delta, requests))
                }
            }
        }

        internal fun encodeCounts(map: Map<String, LocalCount>): String {
            val root = JSONObject()
            for ((id, count) in map) {
                if (count.confirmed <= 0 && count.delta <= 0) continue
                val entry = JSONObject()
                    .put("c", count.confirmed.coerceAtLeast(0))
                    .put("d", count.delta.coerceAtLeast(0))
                if (count.requests.isNotEmpty()) {
                    val array = JSONArray()
                    for (request in count.requests) {
                        if (request.delta <= 0 || request.requestId.isBlank()) continue
                        array.put(
                            JSONObject()
                                .put("id", request.requestId)
                                .put("d", request.delta),
                        )
                    }
                    if (array.length() > 0) entry.put("r", array)
                }
                root.put(id, entry)
            }
            return root.toString()
        }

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
