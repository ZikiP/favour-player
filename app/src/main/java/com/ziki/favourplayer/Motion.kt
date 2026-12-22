package com.ziki.favourplayer

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer

/**
 * 统一的动效组件，全部读 FavourMotion 里的时长/曲线 token。
 * 所有动画都尊重系统「减少动画」设置（通过 reducedMotion 参数由调用方传入）。
 */

/**
 * 读取系统「动画时长缩放」：用户开了「减少动画」时为 0，此时应跳过所有装饰性动效。
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

/**
 * 列表项入场：淡入 + 上移，按 index 逐项 delay（stagger）。
 * 只在首次进入组合时播放一次。
 */
@Composable
fun StaggerItem(
    index: Int,
    reducedMotion: Boolean,
    content: @Composable () -> Unit,
) {
    if (reducedMotion) {
        content()
        return
    }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        visible = true
    }
    val delayMs = (index.coerceAtMost(12) * FavourMotion.StaggerStep).coerceAtMost(480)
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = FavourMotion.Short,
            delayMillis = delayMs,
            easing = FavourMotion.EaseEmphasizedDecelerate,
        ),
        label = "staggerAlpha",
    )
    val translation by animateFloatAsState(
        targetValue = if (visible) 0f else FavourMotion.EnterOffset.value,
        animationSpec = tween(
            durationMillis = FavourMotion.Short,
            delayMillis = delayMs,
            easing = FavourMotion.EaseEmphasizedDecelerate,
        ),
        label = "staggerOffset",
    )
    Box(
        modifier = Modifier
            .alpha(alpha)
            .graphicsLayer { translationY = translation },
    ) {
        content()
    }
}

/**
 * 页面入场：淡入 + 轻微放大，用于详情页等整屏页面。
 * 只播放一次，退出由调用方直接切换（不做退场动画，避免 BackHandler 冲突）。
 */
@Composable
fun EnterPage(
    reducedMotion: Boolean,
    content: @Composable () -> Unit,
) {
    if (reducedMotion) {
        content()
        return
    }
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val alpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(FavourMotion.Medium, easing = FavourMotion.EaseEmphasizedDecelerate),
        label = "pageEnterAlpha",
    )
    val scale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.97f,
        animationSpec = tween(FavourMotion.Medium, easing = FavourMotion.EaseEmphasizedDecelerate),
        label = "pageEnterScale",
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(alpha)
            .graphicsLayer { scaleX = scale; scaleY = scale },
    ) {
        content()
    }
}

/**
 * 内容切换 crossfade：用于 Tab 切换、二级页面切换。
 */
@OptIn(androidx.compose.animation.ExperimentalAnimationApi::class)
@Composable
fun CrossfadeContent(
    targetState: Any?,
    reducedMotion: Boolean,
    content: @Composable (Any?) -> Unit,
) {
    if (reducedMotion) {
        content(targetState)
        return
    }
    AnimatedContent(
        targetState = targetState,
        transitionSpec = {
            if (reducedMotion) {
                ContentTransform(
                    targetContentEnter = fadeIn(animationSpec = tween(0)),
                    initialContentExit = fadeOut(animationSpec = tween(0)),
                )
            } else {
                fadeIn(
                    animationSpec = tween(
                        FavourMotion.Short,
                        easing = FavourMotion.EaseEmphasizedDecelerate,
                    ),
                ) togetherWith fadeOut(
                    animationSpec = tween(
                        FavourMotion.Micro,
                        easing = FavourMotion.EaseEmphasizedAccelerate,
                    ),
                )
            }
        },
        label = "crossfade",
    ) { state ->
        content(state)
    }
}
