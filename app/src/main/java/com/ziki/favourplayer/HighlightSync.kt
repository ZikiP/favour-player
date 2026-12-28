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
 * 同一作品的不同版本也能共用一条。新协议以服务器修订号裁决并发，
 * 旧时间戳字段保留用于兼容旧服务端；删除也是一条带修订号的墓碑记录。
 */
object HighlightSync {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    fun key(workKey: String): String = DeviceIdentity.sha256(workKey).take(24)

    private fun endpoint(config: PullConfig, workKey: String): String =
        "${config.url}/api/highlights/${key(workKey)}"

    private fun usable(config: PullConfig): Boolean =
        !CleanMode.writesPaused && config.url.isNotBlank() && config.token.isNotBlank()

    /** 把服务端高光 JSON 解成记录；at 单位是秒，revision 缺失时按 0 兼容旧数据。 */
    internal fun parseHighlightRecord(raw: String): Highlight? {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return highlightFromJson(json)
    }

    private fun highlightFromJson(json: JSONObject): Highlight? {
        val at = json.optDouble("at", -1.0)
        if (!java.lang.Double.isFinite(at) || at < 0.0) return null
        return Highlight(
            atMs = (at * 1000.0).toLong(),
            clientUpdatedAt = json.optLong("clientUpdatedAt"),
            revision = json.optLong("revision", 0L).coerceAtLeast(0L),
            pending = false,
        )
    }

    /** 记录或删除后立刻推；中间服务不可达时本地记录仍然有效。返回是否成功写入。 */
    fun push(context: Context, workKey: String, atMs: Long, clientUpdatedAt: Long): Boolean {
        if (workKey.isBlank()) return false
        val config = SyncStore(context).loadPullConfig()
        if (!usable(config)) return false
        val store = HighlightStore(context)
        val local = store.getRecord(workKey)
        val baseRevision = local?.revision ?: 0L
        val sent = Highlight(atMs, clientUpdatedAt, baseRevision, pending = true)
        val body = JSONObject()
            .put("at", atMs / 1000.0)
            .put("clientUpdatedAt", clientUpdatedAt)
            .put("baseRevision", baseRevision)
            .toString()
        val request = Request.Builder()
            .url(endpoint(config, workKey))
            .header("Authorization", "Bearer ${config.token}")
            .put(body.toRequestBody(JSON))
            .build()
        return runCatching {
            PullClient.client.newCall(request).execute().use { response ->
                if (response.code == 403) {
                    CleanMode.setRemote(true)
                    return@use false
                }
                if (response.code == 409) {
                    val payload = runCatching {
                        JSONObject(response.body?.string().orEmpty())
                    }.getOrNull()
                    val record = payload?.optJSONObject("record")?.let { highlightFromJson(it) }
                    if (payload?.optString("code") == "revision_conflict" && record != null) {
                        val current = store.getRecord(workKey)
                        if (current != null &&
                            current.atMs == sent.atMs &&
                            current.clientUpdatedAt == sent.clientUpdatedAt &&
                            current.revision == sent.revision
                        ) {
                            store.applyRemote(workKey, record)
                        }
                    }
                    return@use false
                }
                if (!response.isSuccessful) return@use false
                val payload = runCatching {
                    JSONObject(response.body?.string().orEmpty())
                }.getOrNull()
                if (payload == null) {
                    // 旧服务端没有返回 JSON 时按成功处理
                    store.markSyncedIfMatch(workKey, sent, baseRevision)
                    return@use true
                }
                if (payload.optBoolean("skipped", false)) {
                    val record = highlightFromJson(payload)
                    if (record != null) {
                        val current = store.getRecord(workKey)
                        if (current != null &&
                            current.atMs == sent.atMs &&
                            current.clientUpdatedAt == sent.clientUpdatedAt &&
                            current.revision == sent.revision
                        ) {
                            store.applyRemote(workKey, record)
                        }
                    }
                    return@use false
                }
                val revision = payload.optLong("revision", baseRevision).coerceAtLeast(0L)
                store.markSyncedIfMatch(workKey, sent, revision)
                true
            }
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
                parseHighlightRecord(response.body?.string().orEmpty())
            }
        }.getOrNull()
    }

    /** 服务端高光清单里的一条摘要；at 单位是秒，和 PUT 保持一致。 */
    private data class HighlightMeta(
        val key: String,
        val at: Double,
        val clientUpdatedAt: Long,
        val revision: Long,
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
                        revision = row.optLong("revision", 0L).coerceAtLeast(0L),
                    )
                }
            }
        }.getOrNull()
    }

    private fun applyRemoteMeta(store: HighlightStore, workKey: String, meta: HighlightMeta): Boolean {
        if (!java.lang.Double.isFinite(meta.at) || meta.at < 0.0) return false
        store.applyRemote(
            workKey,
            Highlight(
                atMs = (meta.at * 1000.0).toLong(),
                clientUpdatedAt = meta.clientUpdatedAt,
                revision = meta.revision,
                pending = false,
            ),
        )
        return true
    }

    /**
     * 点「立即同步」时的高光双向同步：先把本机待推（含删除墓碑）推上去，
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

        // 推：只推本机待同步的修改，请求带已知 baseRevision，冲突时由 push 采纳服务端值
        var pushed = 0
        for ((workKey, highlight) in local) {
            if (!highlight.pending) continue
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
            val localNow = store.getRecord(workKey)
            if (meta.revision > 0L) {
                // 新协议：服务器修订号权威
                if (localNow == null) {
                    if (applyRemoteMeta(store, workKey, meta)) updated += 1
                    continue
                }
                if (localNow.pending && meta.revision == localNow.revision) {
                    // 推送失败但服务端基线未变：保留本地待推，下一次继续
                    continue
                }
                if (meta.revision > localNow.revision ||
                    (localNow.pending && meta.revision != localNow.revision)
                ) {
                    if (applyRemoteMeta(store, workKey, meta)) updated += 1
                }
                continue
            }
            // 旧服务端没有修订号：沿用时间戳裁决
            val localStamp = localNow?.clientUpdatedAt ?: 0L
            if (localNow == null || shouldApplyRemote(localStamp, meta.clientUpdatedAt)) {
                if (applyRemoteMeta(store, workKey, meta)) updated += 1
            }
        }
        return SyncResult(pushed, updated)
    }

    /** 打开播放器时调用：远端更新就落地，本地更新就补传。 */
    fun reconcile(context: Context, workKey: String): Highlight? {
        if (workKey.isBlank() || CleanMode.writesPaused) return null
        val store = HighlightStore(context)
        val local = store.getRecord(workKey)
        val remote = pull(context, workKey)
        if (remote != null && remote.revision > 0L) {
            if (local == null) {
                store.applyRemote(workKey, remote)
                return store.get(workKey)
            }
            if (local.pending) {
                if (remote.revision == local.revision) {
                    push(context, workKey, local.atMs, local.clientUpdatedAt)
                    return store.get(workKey)
                }
                // 服务端修订号已变化：冲突按服务端权威值落地
                store.applyRemote(workKey, remote)
                return store.get(workKey)
            }
            if (remote.revision > local.revision) {
                store.applyRemote(workKey, remote)
                return store.get(workKey)
            }
            return store.get(workKey)
        }

        // 旧服务端/旧数据兼容路径：沿用时间戳
        val localStamp = local?.clientUpdatedAt ?: 0L
        val remoteStamp = remote?.clientUpdatedAt ?: 0L
        if (remote != null && remoteStamp > localStamp) {
            store.applyRemote(workKey, remote)
            return store.get(workKey)
        }
        if (local != null && (remote == null || localStamp > remoteStamp)) {
            val stamp = if (localStamp > 0L) localStamp else System.currentTimeMillis()
            if (localStamp == 0L) {
                if (local.atMs > 0L) store.save(workKey, local.atMs, stamp)
                else store.clear(workKey, stamp)
            }
            push(context, workKey, local.atMs, stamp)
        }
        return store.get(workKey)
    }
}
