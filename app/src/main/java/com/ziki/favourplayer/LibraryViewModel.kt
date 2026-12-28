package com.ziki.favourplayer

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LibraryUiState(
    val snapshot: LibrarySnapshot? = null,
    val lastReceivedAt: Long? = null,
    val pullUrl: String = "",
    val lanUrl: String = "",
    val pullToken: String = "",
    val pulling: Boolean = false,
    val pullError: String? = null,
    val pullTesting: Boolean = false,
    /** 最近一次测试连接的结果，两行：「外网 … / 局域网 …」 */
    val pullTestMessage: String? = null,
    /** 局域网自动发现的候选地址 */
    val lanCandidates: List<String> = emptyList(),
    val lanScanning: Boolean = false,
    val lanScanHint: String? = null,
    val pullTestOk: Boolean = false,
    val playback: Map<String, PlaybackProgress> = emptyMap(),
    /** 本机最近一次成功拉取的时刻（点同步成功就刷新，与数据是否变化无关） */
    val lastPulledAt: Long? = null,
    /** 这次同步推上去的字幕数 */
    val subtitlePushedCount: Int = 0,
    /** 这次同步从服务端拉下来的字幕数 */
    val subtitlePulledCount: Int = 0,
    /** 这次同步识别并清理的远端删除字幕数 */
    val subtitleDeletedCount: Int = 0,
    /** 字幕同步完成的时刻，用于界面区分「这次带回来多少」 */
    val subtitleSyncedAt: Long? = null,
)

class LibraryViewModel(app: Application) : AndroidViewModel(app) {

    private val store = SyncStore(app)
    private val playbackStore = PlaybackStore(app)
    private val connectivityManager: ConnectivityManager? =
        app.getSystemService(ConnectivityManager::class.java)
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            viewModelScope.launch { pullNow(auto = true) }
        }
    }

    private var pullJob: Job? = null
    private var subtitleJob: Job? = null
    private var highlightJob: Job? = null
    private var lastPullAttemptAt = 0L

    var state by mutableStateOf(LibraryUiState())
        private set

    init {
        val pull = store.loadRawPullConfig()
        val cached = store.loadCached()
        val clean = CleanMode.enabled
        state = LibraryUiState(
            snapshot = if (clean) null else cached,
            lastReceivedAt = if (clean) null else cached?.updatedAt,
            pullUrl = pull.url,
            lanUrl = pull.lanUrl,
            pullToken = pull.token,
            playback = if (clean) emptyMap() else playbackStore.all(),
            lastPulledAt = if (clean) null else store.loadLastPulledAt().takeIf { it > 0L },
        )

        viewModelScope.launch {
            SyncBus.snapshots.collect { snapshot ->
                if (CleanMode.enabled) return@collect
                state = state.copy(
                    snapshot = snapshot,
                    lastReceivedAt = snapshot.updatedAt,
                    pullError = null,
                )
            }
        }

        // 干净模式开关变化：打开就清空内存里的收藏和进度，关闭再恢复
        viewModelScope.launch {
            snapshotFlow { CleanMode.enabled }.collect { clean ->
                if (clean) {
                    state = state.copy(
                        snapshot = null,
                        lastReceivedAt = null,
                        lastPulledAt = null,
                        playback = emptyMap(),
                    )
                } else {
                    val restored = store.loadCached()
                    state = state.copy(
                        snapshot = restored,
                        lastReceivedAt = restored?.updatedAt,
                        playback = playbackStore.all(),
                        lastPulledAt = store.loadLastPulledAt().takeIf { it > 0L },
                    )
                    pullNow(auto = true)
                }
            }
        }

        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        }

        pullNow(auto = true)
        scanLan()
    }

    /** 后台扫一次局域网，找到服务就填进候选列表（不自动覆盖用户已填的地址）。 */
    fun scanLan() {
        if (state.lanScanning) return
        viewModelScope.launch {
            state = state.copy(lanScanning = true, lanScanHint = "正在扫描局域网…")
            val found = withContext(Dispatchers.IO) { LanDiscovery.discover() }
            state = state.copy(
                lanScanning = false,
                lanCandidates = found,
                lanScanHint = when {
                    found.isEmpty() -> "没找到，可手动填写局域网地址"
                    else -> "发现 ${found.size} 个，点选填入"
                },
            )
        }
    }

    fun onForeground() {
        refreshPlayback()
        pullNow(auto = true)
    }

    fun refreshPlayback() {
        state = state.copy(playback = playbackStore.all())
    }

    fun pullNow(auto: Boolean = false) {
        if (pullJob?.isActive == true) return
        // 干净模式不碰中间服务：连拉取都不发生
        if (CleanMode.enabled) return

        val now = System.currentTimeMillis()
        if (auto && state.pullError == null && now - lastPullAttemptAt < AUTO_PULL_INTERVAL_MS) {
            return
        }

        val config = PullConfig(state.pullUrl, state.pullToken, state.lanUrl)
        if ((config.url.isBlank() && config.lanUrl.isBlank()) || config.token.isBlank()) {
            state = state.copy(pullError = "未配置中间服务")
            return
        }

        lastPullAttemptAt = now
        pullJob = viewModelScope.launch {
            state = state.copy(pulling = true, pullError = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    // 同步前先刷新地址：在家只开 fclash 时探到局域网可达就走局域网，
                    // 否则维持外网（Tailscale）地址。探测短超时且 30 秒内复用结果。
                    SyncEndpoint.ensureFresh(config)
                    PullClient.pull(getApplication(), SyncEndpoint.effective(config))
                }
            }
            result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            result.onSuccess { pulled ->
                // 这次拉取成功的时刻，和快照本身的 updatedAt 是两回事：
                // 数据没变时点同步，这里照样会刷新，界面上就能看到刚同步过
                val pulledAt = System.currentTimeMillis()
                store.saveLastPulledAt(pulledAt)
                state = state.copy(
                    snapshot = pulled.snapshot,
                    lastReceivedAt = pulled.snapshot.updatedAt,
                    pulling = false,
                    pullError = null,
                    lastPulledAt = pulledAt,
                )
                // 快照拉完再顺带把服务端已共享的字幕落到本地：
                // 手机上调好的偏移和样式，另一台设备点一次同步就都有了
                syncSubtitles(config, pulled.snapshot)
                // 高光同理：立即同步时把本机高光推上去、服务端更新的拉下来
                syncHighlights(config, pulled.snapshot)
            }.onFailure { error ->
                state = state.copy(
                    pulling = false,
                    pullError = error.message ?: "拉取失败",
                )
            }
        }
    }

    /**
     * 点同步时把服务端已有的共享字幕全部拉回本地。
     *
     * 只处理本机收藏里出现的作品（服务端 key 是作品 URL 的摘要，按 URL 反查），
     * 失败不影响收藏本身的同步结果，只是数量上不体现。
     */
    private fun syncSubtitles(config: PullConfig, snapshot: LibrarySnapshot) {
        if (CleanMode.writesPaused) return
        val urls = snapshot.items.map { it.url }.filter { it.isNotBlank() }
        if (urls.isEmpty()) return
        if (subtitleJob?.isActive == true) return
        subtitleJob = viewModelScope.launch {
            val subtitleStore = SubtitleStore(getApplication())
            val styleStore = SubtitleStyleStore(getApplication())
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    SubtitleSync.syncAll(config, urls, subtitleStore, styleStore)
                }.getOrNull()
            } ?: return@launch
            state = state.copy(
                subtitlePushedCount = result.pushed,
                subtitlePulledCount = result.updated,
                subtitleDeletedCount = result.deleted,
                subtitleSyncedAt = System.currentTimeMillis(),
            )
        }
    }

    /**
     * 点同步时把高光做一次双向同步：本机全部推上去，服务端更新的拉下来。
     * 服务端只回作品 hash，靠快照里的 workKey 反查，所以要在快照拉完后调用。
     * 失败不影响收藏本身的同步结果。
     */
    private fun syncHighlights(config: PullConfig, snapshot: LibrarySnapshot) {
        if (CleanMode.writesPaused) return
        if (highlightJob?.isActive == true) return
        highlightJob = viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching { HighlightSync.syncAll(getApplication(), snapshot.items) }
                // 续播进度：本机推上去、服务端更新的拉回本地 PlaybackStore
                runCatching { ProgressSync.syncAll(getApplication(), snapshot.items) }
            }
            // 远端进度落地后刷新「继续观看」区
            state = state.copy(playback = PlaybackStore(getApplication()).all())
        }
    }

    /** 分别探测外网与局域网，两行都显示；任一条通就算可用。 */
    fun testPullConnection(urlText: String, lanText: String, tokenText: String) {
        val url = normalizePullUrl(urlText)
        val lanUrl = normalizePullUrl(lanText)
        if (url == null && lanUrl == null) {
            state = state.copy(pullTestOk = false, pullTestMessage = "请至少填写一个有效的中间服务地址")
            return
        }
        val token = tokenText.trim()
        if (token.isBlank()) {
            state = state.copy(pullTestOk = false, pullTestMessage = "请填写中间服务令牌")
            return
        }
        if (state.pullTesting) return

        viewModelScope.launch {
            state = state.copy(pullTesting = true, pullTestMessage = "正在测试…")
            val (wan, lan) = withContext(Dispatchers.IO) {
                val wanResult = url?.let { runCatching { PullClient.test(PullConfig(it, token)) } }
                val lanResult = lanUrl?.let { runCatching { PullClient.test(PullConfig(it, token)) } }
                wanResult to lanResult
            }
            fun line(label: String, result: Result<PullTestResult>?) = when {
                result == null -> "$label：未填写"
                result.isSuccess && result.getOrNull()?.cleanMode == true ->
                    "$label：正常 · 已暂停（干净模式）"
                result.isSuccess -> "$label：正常 · ${result.getOrNull()?.count} 条"
                else -> "$label：${result.exceptionOrNull()?.message ?: "连不上"}"
            }
            state = state.copy(
                pullTesting = false,
                pullTestOk = (wan?.isSuccess == true) || (lan?.isSuccess == true),
                pullTestMessage = listOf(
                    line("外网", wan),
                    line("局域网", lan),
                ).joinToString("\n"),
            )
        }
    }

    fun saveSyncSettings(
        pullUrlText: String,
        lanUrlText: String,
        pullTokenText: String,
    ): String? {
        val pullUrl = normalizePullUrl(pullUrlText)
        val lanUrl = if (lanUrlText.isBlank()) "" else normalizePullUrl(lanUrlText)
            ?: return "局域网地址无效（应形如 http://192.168.1.10:8789）"
        if (pullUrl == null && lanUrl.isBlank()) {
            return "请填写有效的中间服务地址（http/https）"
        }
        val pullToken = pullTokenText.trim()
        if (pullToken.isBlank()) return "请填写中间服务令牌"

        store.savePullConfig(PullConfig(pullUrl.orEmpty(), pullToken, lanUrl))
        state = state.copy(
            pullUrl = pullUrl.orEmpty(),
            lanUrl = lanUrl,
            pullToken = pullToken,
            pullError = null,
            pullTesting = false,
            pullTestMessage = null,
            pullTestOk = false,
        )
        pullNow()
        return null
    }

    override fun onCleared() {
        runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        super.onCleared()
    }

    private fun normalizePullUrl(raw: String): String? {
        val value = raw.trim().trimEnd('/')
        if (value.isEmpty()) return null
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.host.isNullOrBlank()) return null
        return value
    }

    private companion object {
        const val AUTO_PULL_INTERVAL_MS = 10_000L
    }
}
