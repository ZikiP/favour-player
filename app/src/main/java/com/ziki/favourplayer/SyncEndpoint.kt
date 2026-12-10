package com.ziki.favourplayer

import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 中间服务地址选择：局域网优先，外网（Tailscale）兜底。
 *
 * 手机在家只想开 fclash 代理播放、不开 Tailscale 时，外网地址必然连不上；
 * 这时只要服务和手机在同一 WiFi，就能用局域网地址完成同步。两处 VPN 抢通道
 * 的问题由此绕开。
 *
 * 探测结果是进程内缓存，不写盘——网络切换（回家/出门）后最多 30 秒自动重选。
 * [SyncStore.loadPullConfig] 返回的 config.url 已经是这里选出的“当前可用地址”，
 * 所以收藏、字幕、高光、偏好等所有同步链路无需各自判断。
 */
object SyncEndpoint {

    private const val TTL_MS = 30_000L
    private const val PROBE_TIMEOUT_MS = 1_200L

    /** 配置指纹变了就立刻重探，避免用户刚改完地址还用着旧缓存。 */
    @Volatile
    private var cachedSignature: String = ""

    @Volatile
    private var cachedBase: String = ""

    @Volatile
    private var probedAt: Long = 0L

    private val probeClient by lazy {
        PullClient.client.newBuilder()
            .connectTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * 纯内存读取，主线程可调用：把原始配置里的 url 换成当前选中的可达地址。
     * 还没探测过、或配置刚改动尚未重探时，原样返回外网地址。
     */
    internal fun effective(raw: PullConfig): PullConfig {
        if (cachedBase.isEmpty() || signature(raw) != cachedSignature) return raw
        return raw.copy(url = cachedBase)
    }

    /** 在 IO 线程调用：缓存新鲜就跳过，否则探测一次局域网。 */
    fun ensureFresh(raw: PullConfig) {
        val sig = signature(raw)
        if (sig == cachedSignature &&
            cachedBase.isNotEmpty() &&
            System.currentTimeMillis() - probedAt < TTL_MS
        ) {
            return
        }
        val chosen = chooseBase(raw, reachable(raw.lanUrl))
        cachedSignature = sig
        cachedBase = chosen
        probedAt = System.currentTimeMillis()
    }

    /** 用户在设置页改了配置后调用，马上失效，下次同步重新探测。 */
    fun invalidate() {
        cachedBase = ""
        cachedSignature = ""
        probedAt = 0L
    }

    /** 纯函数，便于单测锁住「局域网可达就用局域网」的口径。 */
    internal fun chooseBase(raw: PullConfig, lanReachable: Boolean): String =
        if (lanReachable && raw.lanUrl.isNotBlank()) raw.lanUrl.trim().trimEnd('/')
        else raw.url.trim().trimEnd('/')

    private fun signature(raw: PullConfig): String =
        DeviceIdentity.sha256("${raw.url.trim()}|${raw.lanUrl.trim()}|${raw.token.trim()}")

    /** /api/health 免鉴权，返回 ok:true 就认定是自家中转服务。 */
    private fun reachable(lanUrl: String): Boolean {
        val base = PullClient.normalizeBase(lanUrl) ?: return false
        val request = Request.Builder().url("$base/api/health").get().build()
        return runCatching {
            probeClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use false
                runCatching {
                    JSONObject(response.body?.string().orEmpty()).optBoolean("ok")
                }.getOrDefault(false)
            }
        }.getOrDefault(false)
    }
}
