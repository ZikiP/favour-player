package com.ziki.favourplayer

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 切换「喜爱」的共享入口：详情页与播放页都走这里。
 *
 * 本地立刻生效 + 广播快照让资料库同步刷新；网络补推放到后台，
 * 失败不影响本地状态，下一次同步会再试。
 */
object FavoriteActions {

    fun isFavorite(context: Context, id: String): Boolean {
        val cached = FavoriteStore(context).all()[id]
        if (cached != null) return cached
        return SyncStore(context).loadCached()?.items?.firstOrNull { it.id == id }?.favorite ?: false
    }

    /** 返回切换后的新值。 */
    fun toggle(context: Context, id: String): Boolean {
        val next = !isFavorite(context, id)
        FavoriteStore(context).set(id, next)
        // 让资料库/卡片立刻反映变化。loadCached 已叠加本地覆盖。
        SyncStore(context).loadCached()?.let(SyncBus::publishSnapshot)
        pushAsync(context)
        return next
    }

    /** 手动触发补推；失败静默，靠下一次同步兜底。 */
    fun pushAsync(context: Context, scope: CoroutineScope? = null) {
        val runner = scope ?: CoroutineScope(Dispatchers.IO)
        runner.launch(Dispatchers.IO) {
            runCatching {
                val config = SyncStore(context).loadPullConfig()
                if ((config.url.isNotBlank() || config.lanUrl.isNotBlank()) && config.token.isNotBlank()) {
                    FavoriteSync.push(context, config)
                }
            }
        }
    }
}
