package com.ziki.favourplayer

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class PullConfig(
    /** 外网（Tailscale）地址。设置页里显示为「外网地址」，永远不在运行时被改写。 */
    val url: String = "",
    val token: String = "",
    /** 局域网地址，例如 http://192.168.1.23:8789。留空表示只用外网地址。 */
    val lanUrl: String = "",
)

class SyncStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("favour_receive", Context.MODE_PRIVATE)
    private val cacheFile = File(appContext.filesDir, "snapshot.json")

    /** 设置页用：原始配置，url 始终是外网地址，不掺杂运行时选中的局域网地址。 */
    fun loadRawPullConfig(): PullConfig = PullConfig(
        url = prefs.getString(KEY_PULL_URL, "").orEmpty().trim().trimEnd('/'),
        token = prefs.getString(KEY_PULL_TOKEN, "").orEmpty().trim(),
        lanUrl = prefs.getString(KEY_LAN_URL, "").orEmpty().trim().trimEnd('/'),
    )

    /**
     * 同步链路用：url 已替换成当前可达的地址（局域网优先，外网兜底）。
     * 收藏 / 字幕 / 高光 / 偏好全部走这里，不必各自判断在家还是在外。
     */
    fun loadPullConfig(): PullConfig = SyncEndpoint.effective(loadRawPullConfig())

    fun savePullConfig(config: PullConfig) {
        prefs.edit()
            .putString(KEY_PULL_URL, config.url.trim().trimEnd('/'))
            .putString(KEY_PULL_TOKEN, config.token.trim())
            .putString(KEY_LAN_URL, config.lanUrl.trim().trimEnd('/'))
            .apply()
        SyncEndpoint.invalidate()
    }

    /** 本机最近一次成功拉取的时刻；0 表示还没成功过 */
    fun loadLastPulledAt(): Long = prefs.getLong(KEY_LAST_PULLED_AT, 0L)

    fun saveLastPulledAt(timestamp: Long) {
        prefs.edit().putLong(KEY_LAST_PULLED_AT, timestamp).apply()
    }

    fun loadCached(): LibrarySnapshot? {
        if (!cacheFile.isFile) return null
        val parsed = runCatching { SnapshotParser.parse(cacheFile.readText()) }.getOrNull()
            ?: return null
        // 叠加还没推上去的本地变更：点爱心/播放后本地立刻生效，离线也能用。
        return FavoriteStore(appContext).apply(OpenCountStore(appContext).apply(parsed))
    }

    @Throws(Exception::class)
    fun saveSnapshot(raw: String): LibrarySnapshot {
        val snapshot = SnapshotParser.parse(raw)
        writeAtomically(raw)
        Log.i(TAG, "stored ${snapshot.items.size} items")
        val counts = OpenCountStore(appContext)
        counts.cleanup(snapshot)
        return FavoriteStore(appContext).apply(counts.apply(snapshot))
    }

    /**
     * 服务端确认后的最爱状态写回本地缓存，再叠加剩余待推变更。
     * 用于局部 PATCH 成功后（含冲突时采纳服务端更新的值）保持缓存与界面一致。
     */
    @Synchronized
    fun applyFavoriteStates(states: Map<String, FavoriteState>): LibrarySnapshot? {
        if (states.isEmpty()) return loadCached()
        if (!cacheFile.isFile) return null
        val raw = runCatching { cacheFile.readText() }.getOrNull() ?: return null
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val items = root.optJSONArray("items") ?: return loadCached()
        var changed = false
        for (index in 0 until items.length()) {
            val entry = items.optJSONObject(index) ?: continue
            val id = entry.optString("id").ifBlank { entry.optString("url") }
            val state = states[id] ?: continue
            if (entry.optBoolean("favorite") != state.favorite) {
                entry.put("favorite", state.favorite)
                changed = true
            }
            if (state.revision > 0L && entry.optLong("favoriteRevision", 0L) != state.revision) {
                entry.put("favoriteRevision", state.revision)
                changed = true
            }
        }
        if (changed) {
            runCatching { writeAtomically(root.toString()) }
        }
        return loadCached()
    }

    /**
     * 先写临时文件再 rename，避免写一半被杀导致 snapshot.json 变成截断的 JSON
     * （那样 loadCached 会静默返回 null，资料库看起来是空的）。
     */
    private fun writeAtomically(raw: String) {
        val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(raw.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (tmp.renameTo(cacheFile)) return
            Log.w(TAG, "snapshot rename failed, falling back to direct write")
            cacheFile.writeText(raw)
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        private const val KEY_PULL_URL = "pull_url"
        private const val KEY_PULL_TOKEN = "pull_token"
        private const val KEY_LAN_URL = "lan_url"
        private const val KEY_LAST_PULLED_AT = "last_pulled_at"
        private const val TAG = "FavourPlayer"
    }
}
