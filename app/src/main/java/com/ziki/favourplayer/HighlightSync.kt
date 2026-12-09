package com.ziki.favourplayer

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 高光时刻跨设备同步。
 *
 * key 用 SHA256(基础编号) 前 24 位：和字幕/设备 ID 同风格，服务期看不到番号，
 * 同一作品的不同版本也能共用一条。时间戳大的赢，删除也是一条带时间戳的记录。
 */
object HighlightSync {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    fun key(workKey: String): String = DeviceIdentity.sha256(workKey).take(24)

    private fun endpoint(config: PullConfig, workKey: String): String =
        "${config.url}/api/highlights/${key(workKey)}"

    private fun usable(config: PullConfig): Boolean =
        !CleanMode.enabled && config.url.isNotBlank() && config.token.isNotBlank()

    /** 记录或删除后立刻推；中间服务不可达时本地记录仍然有效。 */
    fun push(context: Context, workKey: String, atMs: Long, clientUpdatedAt: Long): Boolean {
        if (workKey.isBlank()) return false
        val config = SyncStore(context).loadPullConfig()
        if (!usable(config)) return false
        val body = JSONObject()
            .put("at", atMs / 1000.0)
            .put("clientUpdatedAt", clientUpdatedAt)
            .toString()
        val request = Request.Builder()
            .url(endpoint(config, workKey))
            .header("Authorization", "Bearer ${config.token}")
            .put(body.toRequestBody(JSON))
            .build()
        return runCatching {
            PullClient.client.newCall(request).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    fun pull(context: Context, workKey: String): Highlight? {
        if (workKey.isBlank()) return null
        val config = SyncStore(context).loadPullConfig()
        if (!usable(config)) return null
        val request = Request.Builder()
            .url(endpoint(config, workKey))
            .header("Authorization", "Bearer ${config.token}")
            .get()
            .build()
        return runCatching {
            PullClient.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body?.string().orEmpty()
                val json = JSONObject(raw)
                val at = json.optDouble("at", -1.0)
                if (!java.lang.Double.isFinite(at) || at < 0.0) return@use null
                Highlight((at * 1000.0).toLong(), json.optLong("clientUpdatedAt"))
            }
        }.getOrNull()
    }

    /** 打开播放器时调用：远端更新就落地，本地更新就补传。 */
    fun reconcile(context: Context, workKey: String): Highlight? {
        if (workKey.isBlank() || CleanMode.enabled) return null
        val store = HighlightStore(context)
        val local = store.get(workKey)
        val remote = pull(context, workKey)
        val localStamp = local?.clientUpdatedAt ?: 0L
        val remoteStamp = remote?.clientUpdatedAt ?: 0L

        if (remote != null && remoteStamp > localStamp) {
            if (remote.atMs > 0L) store.save(workKey, remote.atMs, remoteStamp)
            else store.clear(workKey, remoteStamp)
            return store.get(workKey)
        }
        if (local != null && (remote == null || localStamp > remoteStamp)) {
            val stamp = if (localStamp > 0L) localStamp else System.currentTimeMillis()
            if (localStamp == 0L) store.save(workKey, local.atMs, stamp)
            push(context, workKey, local.atMs, stamp)
        }
        return local
    }
}
