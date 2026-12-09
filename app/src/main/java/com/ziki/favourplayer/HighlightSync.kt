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

    /** 服务端高光清单里的一条摘要；at 单位是秒，和 PUT 保持一致。 */
    private data class HighlightMeta(
        val key: String,
        val at: Double,
        val clientUpdatedAt: Long,
    )

    data class SyncResult(val pushed: Int, val updated: Int)

    /**
     * 远端这条要不要落地：只有严格比本机新才用，时间戳相等保留本机。
     * 刚推上去的就是相等这种情况，避免把本机数据又当成远端改动写回来。
     */
    fun shouldApplyRemote(localStamp: Long, remoteStamp: Long): Boolean =
        remoteStamp > 0L && remoteStamp > localStamp

    /** 从收藏条目算 workKey，和播放页 / 扩展 / 服务端保持同一口径。 */
    fun workKeyOf(item: LibraryItem): String = Versions.workKey(item).ifBlank { item.id }

    /** 拉服务端高光清单（一次同步只请求一次，正文已在摘要里）。 */
    private fun list(config: PullConfig): List<HighlightMeta>? {
        val request = Request.Builder()
            .url("${config.url}/api/highlights")
            .header("Authorization", "Bearer ${config.token}")
            .get()
            .build()
        return runCatching {
            PullClient.client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val root = JSONObject(response.body?.string().orEmpty())
                val array = root.optJSONArray("highlights") ?: return@use null
                (0 until array.length()).mapNotNull { index ->
                    val row = array.optJSONObject(index) ?: return@mapNotNull null
                    val key = row.optString("key")
                    if (key.isBlank()) return@mapNotNull null
                    HighlightMeta(
                        key = key,
                        at = row.optDouble("at", -1.0),
                        clientUpdatedAt = row.optLong("clientUpdatedAt"),
                    )
                }
            }
        }.getOrNull()
    }

    /**
     * 点「立即同步」时的高光双向同步：先把本机全部高光（含删除墓碑）推上去，
     * 再把服务端更新的拉下来。阻塞调用，必须放在 IO 线程。
     *
     * 服务端只存 hash key 且不可逆，按本机收藏的 workKey 算出 hash 反查作品。
     * 干净模式跳过，干净模式由 usable() 拦住——连服务端都不碰。
     */
    fun syncAll(context: Context, items: List<LibraryItem>): SyncResult {
        val config = SyncStore(context).loadPullConfig()
        if (!usable(config)) return SyncResult(0, 0)
        val store = HighlightStore(context)
        val local = store.all()

        // 推：本机每条都推一遍，时间戳沿用本地记的，服务端自己裁决谁新。
        var pushed = 0
        for ((workKey, highlight) in local) {
            if (push(context, workKey, highlight.atMs, highlight.clientUpdatedAt)) pushed += 1
        }

        // 拉：用本机收藏的 workKey 算 hash 建反查表，服务端只回 hash。
        val metas = list(config) ?: return SyncResult(pushed, 0)
        val byHash = HashMap<String, String>()
        for (item in items) {
            val workKey = workKeyOf(item)
            if (workKey.isNotBlank()) byHash[key(workKey)] = workKey
        }

        var updated = 0
        for (meta in metas) {
            val workKey = byHash[meta.key] ?: continue
            val localStamp = local[workKey]?.clientUpdatedAt ?: 0L
            // 刚推上去的、或本机比服务端新，都不往回拉，避免覆盖本机改动
            if (!shouldApplyRemote(localStamp, meta.clientUpdatedAt)) continue
            if (!java.lang.Double.isFinite(meta.at) || meta.at < 0.0) continue
            val atMs = (meta.at * 1000.0).toLong()
            if (atMs > 0L) store.save(workKey, atMs, meta.clientUpdatedAt)
            else store.clear(workKey, meta.clientUpdatedAt)
            updated += 1
        }
        return SyncResult(pushed, updated)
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
