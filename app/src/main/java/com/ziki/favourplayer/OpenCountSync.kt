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
        val pending = store.pending()
        if (pending.isEmpty()) return

        val done = mutableMapOf<String, Int>()
        try {
            for ((id, delta) in pending) {
                val body = JSONObject()
                    .put("id", id)
                    .put("delta", delta)
                    .toString()
                    .toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url("$base/api/items/open-count")
                    .header("Authorization", "Bearer ${config.token}")
                    .patch(body)
                    .build()
                try {
                    PullClient.client.newCall(request).execute().use { response ->
                        when (response.code) {
                            200 -> done[id] = delta
                            404 -> done[id] = delta // 服务端已没有这条收藏，本地记录也没必要再留
                            401 -> throw PullException("令牌无效")
                            403 -> {
                                CleanMode.setRemote(true)
                                throw PullException("服务端已开启干净模式，已暂停同步")
                            }
                            else -> throw PullException("推送播放次数失败：HTTP ${response.code}")
                        }
                    }
                } catch (error: IOException) {
                    throw PullException(PullClient.connectionMessageForPush(error))
                }
            }
        } finally {
            // 中途失败也要确认掉已成功的部分，避免下次重复累加
            for ((id, amount) in done) store.confirmed(id, amount)
        }
    }
}
