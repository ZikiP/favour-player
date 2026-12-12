package com.ziki.favourplayer

import android.content.Context
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 跨设备续播进度同步。
 *
 * 与高光同口径：key = SHA256(作品编号) 前 24 位，服务端看不到番号；
 * position/duration 单位是秒；时间戳大的赢。干净模式连服务端都不碰。
 *
 * 本地进度仍按页面 URL 存在 PlaybackStore（继续观看区依赖这个 key），
 * 所以推的时候要把 URL 映射成 workKey，拉下来时再映射回 URL。
 */
object ProgressSync {

    private val JSON = "application/json; charset=utf-8".toMediaType()
    private const val TAG = "FavourPlayer"

    fun key(workKey: String): String = DeviceIdentity.sha256(workKey).take(24)

    private fun endpoint(config: PullConfig, workKey: String): String =
        "${config.url}/api/progress/${key(workKey)}"

    private fun usable(config: PullConfig): Boolean =
        !CleanMode.enabled && config.url.isNotBlank() && config.token.isNotBlank()

    /** 远端进度记录；positionSec<=0 表示「从头播/已看完」的清除标记。 */
    data class Record(
        val positionSec: Double,
        val durationSec: Double,
        val clientUpdatedAt: Long,
    )

    /** 推一条进度；中间服务不可达时静默失败，本地进度仍在。 */
    fun push(
        context: Context,
        workKey: String,
        positionMs: Long,
        durationMs: Long,
        clientUpdatedAt: Long,
    ): Boolean {
        if (workKey.isBlank()) return false
        val config = SyncStore(context).loadPullConfig()
        if (!usable(config)) return false
        val body = JSONObject()
            .put("position", positionMs / 1000.0)
            .put("duration", durationMs / 1000.0)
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

    fun pull(context: Context, workKey: String): Record? {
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
                val json = JSONObject(response.body?.string().orEmpty())
                val position = json.optDouble("position", -1.0)
                val duration = json.optDouble("duration", 0.0)
                if (!java.lang.Double.isFinite(position) || position < 0.0) return@use null
                Record(
                    positionSec = position,
                    durationSec = if (java.lang.Double.isFinite(duration)) duration else 0.0,
                    clientUpdatedAt = json.optLong("clientUpdatedAt"),
                )
            }
        }.getOrNull()
    }

    /** 远端这条要不要落地：只有严格比本机新才用，时间戳相等保留本机。 */
    fun shouldApplyRemote(localStamp: Long, remoteStamp: Long): Boolean =
        remoteStamp > 0L && remoteStamp > localStamp

    private data class ProgressMeta(
        val key: String,
        val positionSec: Double,
        val durationSec: Double,
        val clientUpdatedAt: Long,
    )

    private fun list(config: PullConfig): List<ProgressMeta>? {
        val request = Request.Builder()
            .url("${config.url}/api/progress")
            .header("Authorization", "Bearer ${config.token}")
            .get()
            .build()
        return runCatching {
            PullClient.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val root = JSONObject(response.body?.string().orEmpty())
                val array = root.optJSONArray("progress") ?: return@use null
                (0 until array.length()).mapNotNull { index ->
                    val row = array.optJSONObject(index) ?: return@mapNotNull null
                    val hash = row.optString("key")
                    if (hash.isBlank()) return@mapNotNull null
                    ProgressMeta(
                        key = hash,
                        positionSec = row.optDouble("position", -1.0),
                        durationSec = row.optDouble("duration", 0.0),
                        clientUpdatedAt = row.optLong("clientUpdatedAt"),
                    )
                }
            }
        }.getOrNull()
    }

    data class SyncResult(val pushed: Int, val updated: Int)

    /**
     * 点「立即同步」时的进度双向同步：
     * 先把本机全部进度（按 URL→workKey）推上去，再把服务端更新的拉下来写回本地。
     * 和收藏快照里的条目按 URL 对齐，避免给已经删掉的收藏留下进度。
     */
    fun syncAll(context: Context, items: List<LibraryItem>): SyncResult {
        val config = SyncStore(context).loadPullConfig()
        if (!usable(config)) return SyncResult(0, 0)
        val store = PlaybackStore(context)
        val local = store.all()

        // URL → workKey，以及反查表 hash → URL（多版本取一个）
        val urlToWorkKey = HashMap<String, String>()
        val hashToUrl = HashMap<String, String>()
        for (item in items) {
            val workKey = HighlightSync.workKeyOf(item)
            if (workKey.isBlank()) continue
            urlToWorkKey[item.url] = workKey
            hashToUrl.putIfAbsent(key(workKey), item.url)
        }

        // 推：本机每条进度都推一遍，时间戳沿用本地记的，服务端自己裁决谁新。
        var pushed = 0
        for ((url, progress) in local) {
            val workKey = urlToWorkKey[url] ?: continue
            if (push(context, workKey, progress.positionMs, progress.durationMs, progress.updatedAt)) {
                pushed += 1
            }
        }

        // 拉：服务端只回 hash，用反查表换回 URL 落地。
        val metas = list(config) ?: return SyncResult(pushed, 0)
        var updated = 0
        for (meta in metas) {
            val url = hashToUrl[meta.key] ?: continue
            if (!java.lang.Double.isFinite(meta.positionSec) || meta.positionSec < 0.0) continue
            val localStamp = local[url]?.updatedAt ?: 0L
            if (!shouldApplyRemote(localStamp, meta.clientUpdatedAt)) continue
            store.saveAt(
                url,
                (meta.positionSec * 1000.0).toLong(),
                (meta.durationSec * 1000.0).toLong(),
                meta.clientUpdatedAt,
            )
            updated += 1
        }
        if (updated > 0) Log.i(TAG, "progress pulled: $updated")
        return SyncResult(pushed, updated)
    }

    /**
     * 打开播放器时调用：远端更新就落地到本地，本地更新就补传。
     * 返回本机最终生效的进度（毫秒）。
     */
    fun reconcile(
        context: Context,
        workKey: String,
        url: String,
        local: PlaybackProgress?,
    ): PlaybackProgress? {
        if (workKey.isBlank() || CleanMode.enabled) return null
        val store = PlaybackStore(context)
        val remote = pull(context, workKey)
        val localStamp = local?.updatedAt ?: 0L
        val remoteStamp = remote?.clientUpdatedAt ?: 0L

        if (remote != null && remote.clientUpdatedAt > 0L && remoteStamp > localStamp) {
            val positionMs = (remote.positionSec * 1000.0).toLong()
            val durationMs = (remote.durationSec * 1000.0).toLong()
            store.saveAt(url, positionMs, durationMs, remoteStamp)
            Log.i(TAG, "progress reconciled from remote: $positionMs")
            return store.load(url)
        }
        if (local != null && (remote == null || localStamp > remoteStamp)) {
            push(context, workKey, local.positionMs, local.durationMs, localStamp)
        }
        return local
    }
}
