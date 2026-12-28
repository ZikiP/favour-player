package com.ziki.favourplayer

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * 把本机未同步的播放次数增量 PATCH 到中间服务。
 *
 * 推的是 delta 而不是总数，所以两台设备同时点播放不会互相覆盖；
 * 服务端在干净模式下拒绝写入，队列保留，下次同步重试。
 */
object OpenCountSync {

    internal fun push(context: Context, config: PullConfig) {
        if (CleanMode.writesPaused) return
        val base = PullClient.normalizeBase(config.url)
            ?: throw PullException("请填写有效的中间服务地址")
        if (config.token.isBlank()) throw PullException("请填写中间服务令牌")

        val store = OpenCountStore(context)
        val pending = store.pendingRequests()
        if (pending.isEmpty()) return

        val done = mutableListOf<OpenCountStore.PendingRequest>()
        try {
            for (request in pending) {
                val body = JSONObject()
                    .put("id", request.id)
                    .put("delta", request.delta)
                    .put("requestId", request.requestId)
                    .toString()
                    .toRequestBody("application/json".toMediaType())
                val httpRequest = Request.Builder()
                    .url("$base/api/items/open-count")
                    .header("Authorization", "Bearer ${config.token}")
                    .patch(body)
                    .build()
                try {
                    PullClient.client.newCall(httpRequest).execute().use { response ->
                        when (response.code) {
                            200, 404 -> done += request // 404：服务端已没有这条收藏，无需再推
                            401 -> throw PullException("令牌无效")
                            403 -> {
                                CleanMode.setRemote(true)
                                throw PullException("服务端已开启干净模式，已暂停同步")
                            }
                            else -> throw PullException("推送播放次数失败：HTTP ${response.code}")
                        }
                    }
                } catch (error: IOException) {
                    // 响应丢失时请求保持原 requestId 留在队列，下次重试由服务端幂等去重
                    throw PullException(PullClient.connectionMessageForPush(error))
                }
            }
        } finally {
            // 中途失败也要确认掉已成功的部分；只确认这一条 requestId，不误清后来新点的播放
            for (request in done) {
                store.confirmRequest(request.id, request.requestId, request.delta)
            }
        }
    }
}
