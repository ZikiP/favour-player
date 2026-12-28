package com.ziki.favourplayer

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * 把本机未同步的「喜爱」变更逐条 PATCH 到中间服务。
 *
 * 用局部接口而不是整份 PUT：改一个心不会覆盖别的设备期间新增的收藏。
 * 部分成功也保留失败的条目，等下次同步继续推。
 */
object FavoriteSync {

    /**
     * 推送待同步的最爱变更，返回服务端确认后的权威状态（id -> favorite）。
     * 请求带改动时间；服务端已有更新时间戳更大的记录时会跳过并返回当前值，
     * 调用方用返回值更新本地缓存，让界面采纳服务端权威状态。
     */
    internal fun push(
        context: Context,
        config: PullConfig,
        ids: Set<String>? = null,
    ): Map<String, FavoriteState> {
        if (CleanMode.writesPaused) return emptyMap()
        val base = PullClient.normalizeBase(config.url)
            ?: throw PullException("请填写有效的中间服务地址")
        if (config.token.isBlank()) throw PullException("请填写中间服务令牌")

        val store = FavoriteStore(context)
        val pending = store.pending().let { all -> ids?.let { all.filterKeys(it::contains) } ?: all }
        if (pending.isEmpty()) return emptyMap()

        val done = mutableMapOf<String, FavoriteChange>()
        val confirmed = mutableMapOf<String, FavoriteState>()
        try {
            for ((id, change) in pending) {
                val stamp = change.clientUpdatedAt.takeIf { it > 0L } ?: System.currentTimeMillis()
                val body = JSONObject()
                    .put("id", id)
                    .put("favorite", change.favorite)
                    .put("clientUpdatedAt", stamp)
                    .put("baseRevision", change.baseRevision)
                    .toString()
                    .toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url("$base/api/items/favorite")
                    .header("Authorization", "Bearer ${config.token}")
                    .patch(body)
                    .build()
                try {
                    PullClient.client.newCall(request).execute().use { response ->
                        when (response.code) {
                            200, 409 -> {
                                val payload = runCatching {
                                    JSONObject(response.body?.string().orEmpty())
                                }.getOrNull()
                                if (response.code == 409 &&
                                    payload?.optString("code") != "revision_conflict"
                                ) {
                                    throw PullException("推送喜爱失败：HTTP 409")
                                }
                                // 200 为写入确认；409 为修订号冲突，payload 带服务端当前权威值，
                                // 客户端采纳服务端值而不是覆盖更新的设备
                                done[id] = change
                                val favorite = payload?.optBoolean("favorite", change.favorite)
                                    ?: change.favorite
                                val revision = payload?.optLong(
                                    "favoriteRevision",
                                    payload.optLong("revision", 0L),
                                ) ?: 0L
                                confirmed[id] = FavoriteState(favorite, revision.coerceAtLeast(0L))
                            }
                            404 -> done[id] = change // 服务端已没有这条收藏，本地队列也没必要再留
                            401 -> throw PullException("令牌无效")
                            403 -> {
                                CleanMode.setRemote(true)
                                throw PullException("服务端已开启干净模式，已暂停同步")
                            }
                            else -> throw PullException("推送喜爱失败：HTTP ${response.code}")
                        }
                    }
                } catch (error: IOException) {
                    throw PullException(PullClient.connectionMessageForPush(error))
                }
            }
        } finally {
            // 只清掉与发送时一致的条目：请求期间用户又点了一次会保留新值等下次推
            if (done.isNotEmpty()) store.clearConfirmed(done)
        }
        val remaining = store.pending().keys
        return confirmed.filterKeys { it !in remaining }
    }
}
