package com.ziki.favourplayer

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 字幕按「作品」跨设备共享：正文 + 样式存到中间服务，
 * 任何设备打开该作品都能拉到并自动应用。
 *
 * 与偏好同步（按设备隔离）不同，字幕是作品的属性——同一部作品、同一份字幕，
 * 偏移和样式在所有设备上应当一致，所以独立成一个按作品 key 的端点。
 *
 * 删除采用逻辑墓碑：服务端保留 deleted/deletedAt/clientUpdatedAt，
 * 旧版本上传会被跳过；只有带更新修改版本的重新上传才算明确恢复。
 */
object SubtitleSync {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    // 打开作品时拉字幕属于「顺带」，用短超时避免中间服务不可达时后台连接挂太久。
    private val downloadClient by lazy {
        PullClient.client.newBuilder().callTimeout(6, TimeUnit.SECONDS).build()
    }

    /** 作品地址 -> 服务端存储 key（SHA-256 前 24 位，和 deviceId 同风格）。 */
    internal fun keyOf(contentKey: String): String =
        DeviceIdentity.sha256(contentKey).take(24)

    /**
     * 把本机收藏里的作品地址按服务端 key 建索引，用来反查清单里的条目。
     *
     * 服务端只认 URL 摘要，不存 URL 原文，所以反查只能在本机做。
     * 同一部作品的不同版本是不同 URL，天然是两个 key。
     */
    internal fun keyIndex(contentKeys: List<String>): Map<String, String> =
        contentKeys.asSequence()
            .filter { it.isNotBlank() }
            .associateBy { keyOf(it) }

    /** 远端记录的修改版本：优先客户端改动时间，老数据退回服务端落盘时间。 */
    internal fun remoteVersion(clientUpdatedAt: Long, updatedAt: Long): Long =
        if (clientUpdatedAt > 0L) clientUpdatedAt else updatedAt.coerceAtLeast(0L)

    /**
     * 远端墓碑是否覆盖本地：本地没改过（localAt<=0）或删除版本不早于本地修改时，
     * 必须清掉本地旧字幕；本地改动严格更新时保留本地，由后续上传按恢复规则处理。
     */
    internal fun shouldClearLocalForTombstone(localAt: Long, tombstoneVersion: Long): Boolean {
        if (localAt <= 0L) return true
        return tombstoneVersion > 0L && tombstoneVersion >= localAt
    }

    /** 本地字幕是否还允许推送：已知墓碑版本不旧于本地内容时不再上传，避免旧字幕复活。 */
    internal fun shouldPushLocal(localAt: Long, deletedAt: Long): Boolean =
        deletedAt <= 0L || localAt > deletedAt

    /** 拉取某作品的共享字幕；服务端没有（404）或失败返回 null。 */
    fun download(config: PullConfig, contentKey: String): SharedSubtitle? {
        val base = PullClient.normalizeBase(config.url) ?: return null
        if (config.token.isBlank()) return null
        val request = Request.Builder()
            .url("$base/api/subtitles/${keyOf(contentKey)}")
            .header("Authorization", "Bearer ${config.token}")
            .header("Accept", "application/json")
            .get()
            .build()
        return try {
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                parseSharedSubtitle(response.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 把服务端返回的单条字幕 JSON 解出来；坏数据返回 null。 */
    internal fun parseSharedSubtitle(raw: String): SharedSubtitle? {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val deleted = root.optBoolean("deleted", false)
        val style = if (deleted) {
            null
        } else {
            root.optJSONObject("style")
                ?.takeIf { it.length() > 0 }
                ?.let { SubtitleStyleCodec.decode(it) }
        }
        return SharedSubtitle(
            name = root.optString("name"),
            text = if (deleted) "" else root.optString("text"),
            style = style,
            updatedAt = root.optLong("updatedAt", 0L),
            clientUpdatedAt = root.optLong("clientUpdatedAt", 0L),
            deleted = deleted,
            deletedAt = root.optLong("deletedAt", 0L),
            revision = root.optLong("revision", 0L).coerceAtLeast(0L),
        )
    }

    /**
     * 打开作品时决定要不要用服务端那份覆盖本地：
     * 本地没改过（localAt<=0）就直接用；改过则只认更新的一方。
     * 服务端带 clientUpdatedAt（写入方本机改动时间）时优先用它比较，
     * 没有就退回服务端落盘时间。
     */
    internal fun shouldApplyRemote(localAt: Long, remote: SharedSubtitle): Boolean {
        if (localAt <= 0L) return true
        val remoteAt = if (remote.clientUpdatedAt > 0L) remote.clientUpdatedAt else remote.updatedAt
        return remoteAt > localAt
    }

    /**
     * 基于修订号的墓碑覆盖判定：远端删除修订号严格大于本地已知修订号时清本地；
     * 相等且本地有内容说明是本地在墓碑基础上重新添加，保留等待恢复上传。
     * 任一方没有修订号时返回 null，回退旧的时间戳规则。
     */
    internal fun shouldClearLocalForTombstoneRevision(
        localRevision: Long,
        tombstoneRevision: Long,
        hasLocalContent: Boolean,
    ): Boolean? {
        if (localRevision <= 0L && tombstoneRevision <= 0L) return null
        if (tombstoneRevision <= 0L) return null
        if (localRevision <= 0L) return true
        if (tombstoneRevision > localRevision) return true
        if (tombstoneRevision == localRevision && !hasLocalContent) return true
        return false
    }

    private data class SubtitleWriteResult(
        val ok: Boolean,
        val skipped: Boolean = false,
        val deleted: Boolean = false,
        val conflict: Boolean = false,
        val clientUpdatedAt: Long = 0L,
        val deletedAt: Long = 0L,
        val updatedAt: Long = 0L,
        val revision: Long = 0L,
        val record: SharedSubtitle? = null,
    )

    private fun parseWriteResult(raw: String): SubtitleWriteResult {
        val payload = runCatching { JSONObject(raw) }.getOrNull()
        val record = payload?.optJSONObject("record")?.toString()?.let { parseSharedSubtitle(it) }
        val revision = payload?.optLong("revision", 0L) ?: 0L
        return SubtitleWriteResult(
            ok = true,
            skipped = payload?.optBoolean("skipped", false) ?: false,
            deleted = record?.deleted ?: (payload?.optBoolean("deleted", false) ?: false),
            conflict = payload?.optString("code") == "revision_conflict",
            clientUpdatedAt = record?.clientUpdatedAt
                ?: (payload?.optLong("clientUpdatedAt", 0L) ?: 0L),
            deletedAt = record?.deletedAt ?: (payload?.optLong("deletedAt", 0L) ?: 0L),
            updatedAt = record?.updatedAt ?: (payload?.optLong("updatedAt", 0L) ?: 0L),
            revision = (record?.revision?.takeIf { it > 0L }
                ?: revision).coerceAtLeast(0L),
            record = record,
        )
    }

    private fun uploadDetailed(
        config: PullConfig,
        contentKey: String,
        name: String,
        text: String,
        style: SubtitleStyle?,
        clientUpdatedAt: Long,
        baseRevision: Long = -1L,
    ): SubtitleWriteResult {
        if (CleanMode.writesPaused) return SubtitleWriteResult(false)
        val base = PullClient.normalizeBase(config.url) ?: return SubtitleWriteResult(false)
        if (config.token.isBlank()) return SubtitleWriteResult(false)
        val payload = JSONObject()
            .put("name", name)
            .put("text", text)
        // style 传 null 表示「这次不动样式」，服务端保留原有那份
        style?.let { payload.put("style", SubtitleStyleCodec.encode(it)) }
        if (clientUpdatedAt > 0L) payload.put("clientUpdatedAt", clientUpdatedAt)
        if (baseRevision >= 0L) payload.put("baseRevision", baseRevision)
        val body = payload.toString()
        val request = Request.Builder()
            .url("$base/api/subtitles/${keyOf(contentKey)}")
            .header("Authorization", "Bearer ${config.token}")
            .header("Accept", "application/json")
            .put(body.toRequestBody(JSON))
            .build()
        return try {
            PullClient.client.newCall(request).execute().use { response ->
                if (response.code == 403) {
                    CleanMode.setRemote(true)
                    return SubtitleWriteResult(false)
                }
                if (response.code == 409) {
                    val parsed = parseWriteResult(response.body?.string().orEmpty())
                    return if (parsed.conflict) parsed else SubtitleWriteResult(false)
                }
                if (!response.isSuccessful) return SubtitleWriteResult(false)
                parseWriteResult(response.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            SubtitleWriteResult(false)
        }
    }

    /**
     * 上传某作品的共享字幕；text 传空表示只更新样式、保留服务端已有正文。
     *
     * [clientUpdatedAt] 是这份字幕在本机最后改动的时间（旧协议兼容）；
     * [baseRevision] 是已知服务端修订号，新服务器用它做乐观并发校验。
     * 如果服务端已有更新墓碑或修订号冲突会返回冲突/跳过结果，不让旧数据顶掉新数据。
     */
    fun upload(
        config: PullConfig,
        contentKey: String,
        name: String,
        text: String,
        style: SubtitleStyle?,
        clientUpdatedAt: Long = 0L,
        baseRevision: Long = -1L,
    ): Boolean = uploadDetailed(
        config,
        contentKey,
        name,
        text,
        style,
        clientUpdatedAt,
        baseRevision,
    ).ok

    private fun deleteDetailed(
        config: PullConfig,
        contentKey: String,
        clientUpdatedAt: Long,
        baseRevision: Long = -1L,
    ): SubtitleWriteResult {
        if (CleanMode.writesPaused) return SubtitleWriteResult(false)
        val base = PullClient.normalizeBase(config.url) ?: return SubtitleWriteResult(false)
        if (config.token.isBlank()) return SubtitleWriteResult(false)
        val url = buildString {
            append("$base/api/subtitles/${keyOf(contentKey)}")
            val params = mutableListOf<String>()
            if (clientUpdatedAt > 0L) params += "clientUpdatedAt=$clientUpdatedAt"
            if (baseRevision >= 0L) params += "baseRevision=$baseRevision"
            if (params.isNotEmpty()) append("?").append(params.joinToString("&"))
        }
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.token}")
            .header("Accept", "application/json")
            .delete()
            .build()
        return try {
            PullClient.client.newCall(request).execute().use { response ->
                if (response.code == 403) {
                    CleanMode.setRemote(true)
                    return SubtitleWriteResult(false)
                }
                if (response.code == 409) {
                    val parsed = parseWriteResult(response.body?.string().orEmpty())
                    return if (parsed.conflict) parsed else SubtitleWriteResult(false)
                }
                if (!response.isSuccessful) return SubtitleWriteResult(false)
                parseWriteResult(response.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            SubtitleWriteResult(false)
        }
    }

    /** 删除某作品的共享字幕（逻辑墓碑）；可带本机删除版本与已知修订号。 */
    fun delete(
        config: PullConfig,
        contentKey: String,
        clientUpdatedAt: Long = 0L,
        baseRevision: Long = -1L,
    ): Boolean = deleteDetailed(config, contentKey, clientUpdatedAt, baseRevision).ok

    /**
     * 推送本地待删队列：离线删除的记录在联网后补发墓碑。
     * 成功确认（包括服务端已有更新版本/修订号冲突）后清掉待推标记。
     */
    fun pushPendingDeletes(config: PullConfig, subtitleStore: SubtitleStore): Int {
        if (CleanMode.writesPaused) return 0
        val base = PullClient.normalizeBase(config.url) ?: return 0
        if (config.token.isBlank()) return 0
        val pending = subtitleStore.pendingDeletes()
        if (pending.isEmpty()) return 0
        var done = 0
        for (item in pending.take(MAX_SYNC_ITEMS)) {
            val result = deleteDetailed(
                config,
                item.contentKey,
                item.clientUpdatedAt,
                item.baseRevision,
            )
            if (!result.ok) break
            subtitleStore.confirmPendingDelete(item.contentKey, item.clientUpdatedAt)
            if (result.deleted) {
                val version = maxOf(
                    item.clientUpdatedAt,
                    result.clientUpdatedAt,
                    subtitleStore.deletedAt(item.contentKey),
                )
                subtitleStore.recordRemoteDelete(item.contentKey, version, result.revision)
            } else {
                // 冲突时服务端是更新的正常字幕：清掉墓碑标记但不改 sharedRevision，
                // 交给同步拉取阶段按修订号下载恢复
                subtitleStore.clearDeleted(item.contentKey)
            }
            done += 1
        }
        return done
    }

    /**
     * 服务端已有的全部共享字幕清单（只有摘要，不含正文）。
     *
     * 「点同步」时先拿这份清单，再按需下载正文，避免一次性传几 MB。
     * 已删除条目也会以 deleted:true 返回，供客户端识别远端墓碑。
     */
    fun list(config: PullConfig): List<SharedSubtitleMeta> {
        val base = PullClient.normalizeBase(config.url) ?: return emptyList()
        if (config.token.isBlank()) return emptyList()
        val request = Request.Builder()
            .url("$base/api/subtitles")
            .header("Authorization", "Bearer ${config.token}")
            .header("Accept", "application/json")
            .get()
            .build()
        return try {
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                parseSubtitleList(response.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** 把服务端清单 JSON 解成条目；字段缺失或格式不对就当没有。 */
    internal fun parseSubtitleList(raw: String): List<SharedSubtitleMeta> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("subtitles") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val entry = array.optJSONObject(index) ?: continue
                val key = entry.optString("key").trim()
                if (key.isBlank()) continue
                val deleted = entry.optBoolean("deleted", false)
                add(
                    SharedSubtitleMeta(
                        key = key,
                        name = entry.optString("name"),
                        updatedAt = entry.optLong("updatedAt", 0L),
                        clientUpdatedAt = entry.optLong("clientUpdatedAt", 0L),
                        textLen = entry.optInt("textLen", 0),
                        // 空对象代表服务端没存过样式，别拿默认值把本地设置冲掉
                        style = if (deleted) {
                            null
                        } else {
                            entry.optJSONObject("style")
                                ?.takeIf { it.length() > 0 }
                                ?.let { SubtitleStyleCodec.decode(it) }
                        },
                        deleted = deleted,
                        deletedAt = entry.optLong("deletedAt", 0L),
                        revision = entry.optLong("revision", 0L).coerceAtLeast(0L),
                    ),
                )
            }
        }
    }

    private fun applyRemoteRecord(
        contentKey: String,
        remote: SharedSubtitle,
        subtitleStore: SubtitleStore,
        styleStore: SubtitleStyleStore,
        fallbackName: String = "",
    ) {
        if (remote.deleted) {
            val version = remoteVersion(remote.clientUpdatedAt, remote.updatedAt)
            subtitleStore.recordRemoteDelete(contentKey, version, remote.revision)
            if (remote.updatedAt > 0L) subtitleStore.saveSharedAt(contentKey, remote.updatedAt)
            return
        }
        if (remote.text.isNotBlank()) {
            subtitleStore.saveText(
                contentKey,
                remote.name.ifBlank { fallbackName },
                remote.text,
            )
        }
        subtitleStore.clearDeleted(contentKey)
        remote.style?.let { styleStore.save(contentKey, it) }
        // 用服务端记的改动时间对齐本地，避免下次同步又把它当成本机新改动推回去
        if (remote.clientUpdatedAt > 0L) {
            subtitleStore.markLocalAt(contentKey, remote.clientUpdatedAt)
        }
        if (remote.updatedAt > 0L) subtitleStore.saveSharedAt(contentKey, remote.updatedAt)
        if (remote.revision > 0L) subtitleStore.saveSharedRevision(contentKey, remote.revision)
    }

    /**
     * 把本机已有的字幕全部推上去。
     *
     * 这是「点同步」的前半步：挂字幕、调偏移往往发生在没开 Tailscale 的时候
     * （那会儿连不上中间服务），所以上传只能在同步时补。
     * 返回推成功的条数。
     */
    fun pushAll(
        config: PullConfig,
        subtitleStore: SubtitleStore,
        styleStore: SubtitleStyleStore,
    ): Int {
        if (CleanMode.writesPaused) return 0
        val base = PullClient.normalizeBase(config.url) ?: return 0
        if (config.token.isBlank()) return 0
        // 有正文的 + 只调过样式的，都算「已经设置好的作品」
        val keys = (subtitleStore.allKeys() + styleStore.itemKeys())
            .distinct()
            .take(MAX_SYNC_ITEMS)
        var pushed = 0
        for (contentKey in keys) {
            val local = subtitleStore.loadText(contentKey)
            val hasStyle = styleStore.hasOverride(contentKey)
            if (local == null && !hasStyle) continue
            val localAt = subtitleStore.localAt(contentKey)
            // 已知墓碑版本不旧于本地内容：旧字幕不再上传，避免复活
            if (!shouldPushLocal(localAt, subtitleStore.deletedAt(contentKey))) continue
            val baseRevision = subtitleStore.sharedRevision(contentKey)
            val result = uploadDetailed(
                config,
                contentKey,
                local?.first.orEmpty(),
                local?.second.orEmpty(),
                // 没有单独调过样式就传 null，让服务端保留原有样式
                if (hasStyle) styleStore.load(contentKey) else null,
                localAt,
                baseRevision,
            )
            if (!result.ok) continue
            if (result.conflict || result.skipped) {
                // 修订号冲突或旧协议跳过：采纳服务端当前权威记录/墓碑，不让旧本地覆盖新设备
                val remote = result.record ?: download(config, contentKey)
                if (remote != null) {
                    applyRemoteRecord(contentKey, remote, subtitleStore, styleStore)
                }
                continue
            }
            if (result.deleted) {
                val version = maxOf(result.clientUpdatedAt, subtitleStore.deletedAt(contentKey))
                subtitleStore.recordRemoteDelete(contentKey, version, result.revision)
                continue
            }
            pushed += 1
            if (result.revision > 0L) subtitleStore.saveSharedRevision(contentKey, result.revision)
            val serverAt = if (result.updatedAt > 0L) result.updatedAt else System.currentTimeMillis()
            subtitleStore.saveSharedAt(contentKey, serverAt)
        }
        return pushed
    }

    /**
     * 点同步时的字幕双向同步：
     * 1. 补推本地离线删除墓碑；
     * 2. 拉服务端清单，先识别并清理远端墓碑（旧设备本地旧字幕在这里被清掉，不再上传）；
     * 3. 推送本机仍有效的字幕（带 baseRevision 乐观并发）；
     * 4. 拉取服务端更新的正常字幕并落地。
     *
     * 只处理本机收藏里有的作品——服务端只认 URL 摘要，反查只能在本机做。
     * 阻塞调用，必须放在 IO 线程。返回统计用于界面提示。
     */
    fun syncAll(
        config: PullConfig,
        contentKeys: List<String>,
        subtitleStore: SubtitleStore,
        styleStore: SubtitleStyleStore,
    ): SubtitleSyncResult {
        if (CleanMode.writesPaused) return SubtitleSyncResult()
        if (PullClient.normalizeBase(config.url) == null || config.token.isBlank()) {
            return SubtitleSyncResult()
        }
        pushPendingDeletes(config, subtitleStore)
        val byKey = keyIndex(contentKeys)
        if (contentKeys.isEmpty()) {
            return SubtitleSyncResult(pushed = pushAll(config, subtitleStore, styleStore))
        }
        val metas = list(config)
        var deletedApplied = 0
        val activeMetas = mutableListOf<SharedSubtitleMeta>()
        for (meta in metas.take(MAX_SYNC_ITEMS)) {
            val contentKey = byKey[meta.key] ?: continue
            if (meta.deleted) {
                val tombstoneVersion = remoteVersion(meta.clientUpdatedAt, meta.updatedAt)
                val localAt = subtitleStore.localAt(contentKey)
                val localRev = subtitleStore.sharedRevision(contentKey)
                val knownDeleted = subtitleStore.deletedAt(contentKey)
                val hadLocal = localAt > 0L || subtitleStore.loadText(contentKey) != null
                val clear = shouldClearLocalForTombstoneRevision(
                    localRev,
                    meta.revision,
                    hadLocal,
                ) ?: shouldClearLocalForTombstone(localAt, tombstoneVersion)
                if (clear && (hadLocal || tombstoneVersion > knownDeleted || meta.revision > localRev)) {
                    subtitleStore.recordRemoteDelete(contentKey, tombstoneVersion, meta.revision)
                    if (meta.updatedAt > 0L) subtitleStore.saveSharedAt(contentKey, meta.updatedAt)
                    deletedApplied += 1
                }
                // 本地修改版本/修订号更新时保留本地，下面的 pushAll 会按恢复规则上传
            } else {
                activeMetas += meta
            }
        }

        val pushed = pushAll(config, subtitleStore, styleStore)
        if (activeMetas.isEmpty()) {
            return SubtitleSyncResult(pushed = pushed, deleted = deletedApplied)
        }

        var updated = 0
        var skipped = 0
        var failed = 0
        for (meta in activeMetas) {
            val contentKey = byKey[meta.key] ?: continue
            if (meta.revision > 0L) {
                val localRev = subtitleStore.sharedRevision(contentKey)
                // 列表可能拉取于本次 pushAll 之前；本地修订号已不低于列表时无需重复下载
                if (meta.revision <= localRev) {
                    skipped += 1
                    continue
                }
                val remote = download(config, contentKey)
                if (remote == null) {
                    failed += 1
                    continue
                }
                if (remote.deleted) {
                    val tombstoneVersion = remoteVersion(remote.clientUpdatedAt, remote.updatedAt)
                    val localAt = subtitleStore.localAt(contentKey)
                    val hadLocal = localAt > 0L || subtitleStore.loadText(contentKey) != null
                    val clear = shouldClearLocalForTombstoneRevision(
                        localRev,
                        remote.revision,
                        hadLocal,
                    ) ?: shouldClearLocalForTombstone(localAt, tombstoneVersion)
                    if (clear) {
                        subtitleStore.recordRemoteDelete(contentKey, tombstoneVersion, remote.revision)
                        deletedApplied += 1
                    }
                    continue
                }
                applyRemoteRecord(contentKey, remote, subtitleStore, styleStore, meta.name)
                updated += 1
                continue
            }
            // 旧服务端没有修订号：沿用时间戳裁决
            val remoteAt = remoteVersion(meta.clientUpdatedAt, meta.updatedAt)
            val deletedAt = subtitleStore.deletedAt(contentKey)
            if (deletedAt > 0L && remoteAt <= deletedAt) {
                skipped += 1
                continue
            }
            // 本机这份不比服务端旧（刚推上去的就是这种情况），不用往回拉
            if (meta.clientUpdatedAt > 0L &&
                meta.clientUpdatedAt <= subtitleStore.localAt(contentKey)
            ) {
                skipped += 1
                continue
            }
            val known = subtitleStore.sharedAt(contentKey)
            if (meta.updatedAt > 0L && known >= meta.updatedAt) {
                skipped += 1
                continue
            }
            val remote = download(config, contentKey)
            if (remote == null) {
                failed += 1
                continue
            }
            if (remote.deleted) {
                val tombstoneVersion = remoteVersion(remote.clientUpdatedAt, remote.updatedAt)
                val localAt = subtitleStore.localAt(contentKey)
                if (shouldClearLocalForTombstone(localAt, tombstoneVersion)) {
                    subtitleStore.recordRemoteDelete(contentKey, tombstoneVersion, remote.revision)
                    if (remote.updatedAt > 0L) {
                        subtitleStore.saveSharedAt(contentKey, remote.updatedAt)
                    }
                    deletedApplied += 1
                }
                continue
            }
            applyRemoteRecord(contentKey, remote, subtitleStore, styleStore, meta.name)
            updated += 1
        }
        return SubtitleSyncResult(
            pushed = pushed,
            updated = updated,
            skipped = skipped,
            failed = failed,
            deleted = deletedApplied,
        )
    }

    /** 一次同步最多处理多少部作品，防止清单异常时把界面拖住。 */
    private const val MAX_SYNC_ITEMS = 200
}

/** 服务端字幕清单里的一条摘要，正文要再单独拉。 */
data class SharedSubtitleMeta(
    val key: String,
    val name: String,
    val updatedAt: Long,
    /** 这份字幕在写入方本机最后改动的时间，用来比先后（旧协议兼容） */
    val clientUpdatedAt: Long,
    val textLen: Int,
    val style: SubtitleStyle?,
    /** 服务端逻辑删除墓碑 */
    val deleted: Boolean = false,
    val deletedAt: Long = 0L,
    /** 服务端生成的记录修订号 */
    val revision: Long = 0L,
)

/** 一次「同步字幕」的结果统计。 */
data class SubtitleSyncResult(
    /** 本机推上去的条数 */
    val pushed: Int = 0,
    /** 从服务端拉下来并覆盖本地的条数 */
    val updated: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    /** 识别并清理的远端删除（墓碑）条数 */
    val deleted: Int = 0,
)

/** 从中间服务拉到的共享字幕。text 可能为空（服务端只存了样式）；deleted=true 表示墓碑。 */
data class SharedSubtitle(
    val name: String,
    val text: String,
    val style: SubtitleStyle?,
    /** 服务端落盘时间 */
    val updatedAt: Long = 0L,
    /** 写入方本机最后改动时间，比先后用（旧协议兼容） */
    val clientUpdatedAt: Long = 0L,
    val deleted: Boolean = false,
    val deletedAt: Long = 0L,
    /** 服务端生成的记录修订号 */
    val revision: Long = 0L,
)
