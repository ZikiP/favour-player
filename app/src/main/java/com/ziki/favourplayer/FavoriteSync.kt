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

    internal fun push(context: Context, config: PullConfig, ids: Set<String>? = null) {
        if (CleanMode.enabled) return
        val base = PullClient.normalizeBase(config.url)
            ?: throw PullException("请填写有效的中间服务地址")
        if (config.token.isBlank()) throw PullException("请填写中间服务令牌")

        val store = FavoriteStore(context)
        val pending = store.all().let { all -> ids?.let { all.filterKeys(it::contains) } ?: all }
        if (pending.isEmpty()) return

        val done = mutableListOf<String>()
        try {
            for ((id, favorite) in pending) {
                val body = JSONObject()
                    .put("id", id)
                    .put("favorite", favorite)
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
                            200 -> done.add(id)
                            404 -> done.add(id) // 服务端已没有这条收藏，本地队列也没必要再留
                            401 -> throw PullException("令牌无效")
                            else -> throw PullException("推送喜爱失败：HTTP ${response.code}")
                        }
                    }
                } catch (error: IOException) {
                    throw PullException(PullClient.connectionMessageForPush(error))
                }
            }
        } finally {
            // 中途失败也要把已成功的清掉，避免下次重复推（PATCH 本身幂等，但少一次请求）
            if (done.isNotEmpty()) store.clear(done)
        }
    }
}
