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
 * position/duration 单位是秒。新协议以服务器修订号裁决并发，
 * 旧时间戳字段保留用于兼容旧服务端。干净模式连服务端都不碰。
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
        !CleanMode.writesPaused && config.url.isNotBlank() && config.token.isNotBlank()

    /** 远端进度记录；positionSec<=0 表示「从头播/已看完」的清除标记。 */
    data class Record(
        val positionSec: Double,
        val durationSec: Double,
        val clientUpdatedAt: Long,
        val revision: Long = 0L,
        val updatedAt: Long = 0L,
    )

    internal fun parseRecord(raw: String): Record? {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return recordFromJson(json)
    }

    private fun recordFromJson(json: JSONObject): Record? {
        val position = json.optDouble("position", -1.0)
        val duration = json.optDouble("duration", 0.0)
        if (!java.lang.Double.isFinite(position) || position < 0.0) return null
        return Record(
            positionSec = position,
            durationSec = if (java.lang.Double.isFinite(duration)) duration else 0.0,
            clientUpdatedAt = json.optLong("clientUpdatedAt"),
            revision = json.optLong("revision", 0L).coerceAtLeast(0L),
            updatedAt = json.optLong("updatedAt", 0L),
        )
    }

    private fun urlForWorkKey(context: Context, workKey: String): String? =
        SyncStore(context).loadCached()?.items
            ?.firstOrNull { HighlightSync.workKeyOf(it) == workKey }
            ?.url

    private fun recordToPlayback(record: Record): Triple<Long, Long, Long> {
        val positionMs = (record.positionSec * 1000.0).toLong()
        val durationMs = (record.durationSec * 1000.0).toLong()
        val updatedAt = if (record.updatedAt > 0L) record.updatedAt else System.currentTimeMillis()
        return Triple(positionMs, durationMs, updatedAt)
    }

    /**
     * 推一条进度；中间服务不可达时静默失败，本地进度仍在。
     * [url] 是本地 PlaybackStore 的页面地址（用于读取已知修订号），可省略时自动反查。
     */
    fun push(
        context: Context,
        workKey: String,
        positionMs: Long,
        durationMs: Long,
        clientUpdatedAt: Long,
        url: String? = null,
    ): Boolean {
        if (workKey.isBlank()) return false
        val config = SyncStore(context).loadPullConfig()
        if (!usable(config)) return false
        val store = PlaybackStore(context)
        val localKey = url ?: urlForWorkKey(context, workKey)
        val baseRevision = if (localKey != null) store.rawRevision(localKey) else 0L
        val sent = localKey?.let { key ->
            store.record(key)?.let { record ->
                record.copy(
                    positionMs = positionMs,
                    durationMs = durationMs,
                    updatedAt = clientUpdatedAt,
                    revision = baseRevision,
                    pending = true,
                )
            }
        }
        val body = JSONObject()
            .put("position", positionMs / 1000.0)
            .put("duration", durationMs / 1000.0)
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
                    val remote = payload?.optJSONObject("record")?.let { recordFromJson(it) }
                    if (payload?.optString("code") == "revision_conflict" &&
                        remote != null &&
                        localKey != null &&
                        sent != null
                    ) {
                        val (pos, dur, at) = recordToPlayback(remote)
                        store.applyRemoteIfMatch(
                            localKey,
                            sent,
                            pos,
                            dur,
                            at,
                            remote.revision,
                        )
                    }
                    return@use false
                }
                if (!response.isSuccessful) return@use false
                val payload = runCatching {
                    JSONObject(response.body?.string().orEmpty())
                }.getOrNull()
                if (payload == null) {
                    if (localKey != null && sent != null) {
                        store.markSyncedIfMatch(localKey, sent, baseRevision)
                    }
                    return@use true
                }
                if (payload.optBoolean("skipped", false)) {
                    val remote = recordFromJson(payload)
                        ?: payload.optJSONObject("record")?.let { recordFromJson(it) }
                    if (remote != null && localKey != null && sent != null) {
                        val (pos, dur, at) = recordToPlayback(remote)
                        store.applyRemoteIfMatch(
                            localKey,
                            sent,
                            pos,
                            dur,
                            at,
                            remote.revision,
                        )
                    }
                    return@use false
                }
                val revision = payload.optLong("revision", baseRevision).coerceAtLeast(0L)
                if (localKey != null && sent != null) {
                    store.markSyncedIfMatch(localKey, sent, revision)
                }
                true
            }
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
                parseRecord(response.body?.string().orEmpty())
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
        val updatedAt: Long,
        val revision: Long,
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
                        updatedAt = row.optLong("updatedAt"),
                        revision = row.optLong("revision", 0L).coerceAtLeast(0L),
                    )
                }
            }
        }.getOrNull()
    }

    data class SyncResult(val pushed: Int, val updated: Int)

    /**
     * 点「立即同步」时的进度双向同步：
     * 先把本机待推进度（按 URL→workKey）推上去，再把服务端更新的拉下来写回本地。
     * 和收藏快照里的条目按 URL 对齐，避免给已经删掉的收藏留下进度。
     */
    fun syncAll(context: Context, items: List<LibraryItem>): SyncResult {
        val config = SyncStore(context).loadPullConfig()
        if (!usable(config)) return SyncResult(0, 0)
        val store = PlaybackStore(context)

        // URL → workKey，以及反查表 hash → URL（多版本取一个）
        val urlToWorkKey = HashMap<String, String>()
        val hashToUrl = HashMap<String, String>()
        for (item in items) {
            val workKey = HighlightSync.workKeyOf(item)
            if (workKey.isBlank()) continue
            urlToWorkKey[item.url] = workKey
            hashToUrl.putIfAbsent(key(workKey), item.url)
        }

        // 推：只推本地待同步记录（含清除墓碑），带 baseRevision，冲突时采纳服务端值
        var pushed = 0
        for ((url, progress) in store.pendingEntries()) {
            val workKey = urlToWorkKey[url] ?: continue
            if (push(context, workKey, progress.positionMs, progress.durationMs, progress.updatedAt, url)) {
                pushed += 1
            }
        }

        // 拉：服务端只回 hash，用反查表换回 URL 落地。
        val metas = list(config) ?: return SyncResult(pushed, 0)
        var updated = 0
        for (meta in metas) {
            val url = hashToUrl[meta.key] ?: continue
            if (!java.lang.Double.isFinite(meta.positionSec) || meta.positionSec < 0.0) continue
            val positionMs = (meta.positionSec * 1000.0).toLong()
            val durationMs = (meta.durationSec * 1000.0).toLong()
            val updatedAt = if (meta.updatedAt > 0L) meta.updatedAt else System.currentTimeMillis()
            val localNow = store.record(url)
            if (meta.revision > 0L) {
                if (localNow == null) {
                    store.saveRemoteAt(url, positionMs, durationMs, updatedAt, meta.revision)
                    updated += 1
                    continue
                }
                if (localNow.pending && meta.revision == localNow.revision) {
                    // 推送失败但服务端基线未变：保留本地待推
                    continue
                }
                if (meta.revision > localNow.revision ||
                    (localNow.pending && meta.revision != localNow.revision)
                ) {
                    store.saveRemoteAt(url, positionMs, durationMs, updatedAt, meta.revision)
                    updated += 1
                }
                continue
            }
            // 旧服务端无修订号：沿用时间戳裁决
            val localStamp = localNow?.updatedAt ?: 0L
            if (localNow == null || shouldApplyRemote(localStamp, meta.clientUpdatedAt)) {
                store.saveRemoteAt(url, positionMs, durationMs, updatedAt, 0L)
                updated += 1
            }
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
        if (workKey.isBlank() || CleanMode.writesPaused) return null
        val store = PlaybackStore(context)
        val localNow = store.record(url) ?: local
        val remote = pull(context, workKey)
        val remoteRev = remote?.revision ?: 0L

        if (remote != null && remoteRev > 0L) {
            if (localNow == null) {
                val (pos, dur, at) = recordToPlayback(remote)
                store.saveRemoteAt(url, pos, dur, at, remoteRev)
                return store.load(url)
            }
            if (localNow.pending) {
                if (remoteRev == localNow.revision) {
                    push(context, workKey, localNow.positionMs, localNow.durationMs, localNow.updatedAt, url)
                    return store.load(url)
                }
                // 服务端修订号已变化：冲突采纳服务端权威值
                val (pos, dur, at) = recordToPlayback(remote)
                store.saveRemoteAt(url, pos, dur, at, remoteRev)
                return store.load(url)
            }
            if (remoteRev > localNow.revision) {
                val (pos, dur, at) = recordToPlayback(remote)
                store.saveRemoteAt(url, pos, dur, at, remoteRev)
                return store.load(url)
            }
            return store.load(url) ?: localNow
        }

        // 旧服务端/旧数据兼容路径：沿用时间戳
        val localStamp = localNow?.updatedAt ?: 0L
        val remoteStamp = remote?.clientUpdatedAt ?: 0L
        if (remote != null && shouldApplyRemote(localStamp, remoteStamp)) {
            val (pos, dur, at) = recordToPlayback(remote)
            store.saveRemoteAt(url, pos, dur, at, remoteRev)
            return store.load(url)
        }
        if (localNow != null && localNow.pending && (remote == null || localStamp > remoteStamp)) {
            push(context, workKey, localNow.positionMs, localNow.durationMs, localNow.updatedAt, url)
            return store.load(url)
        }
        return store.load(url) ?: localNow
    }
}
