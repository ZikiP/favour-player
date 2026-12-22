package com.ziki.favourplayer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPicture
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun PlayerControls(
    title: String,
    subtitle: String,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    speed: Float,
    qualities: List<QualityOption>,
    selectedHeight: Int,
    subtitleActive: Boolean,
    favorite: Boolean = false,
    onToggleFavorite: () -> Unit = {},
    highlightAtMs: Long? = null,
    onHighlight: () -> Unit = {},
    onOpenHighlightSettings: () -> Unit = {},
    onPickSubtitle: () -> Unit,
    onClearSubtitle: () -> Unit,
    onOpenSubtitleSettings: () -> Unit,
    controlBottom: Int,
    onTogglePlay: () -> Unit,
    onBack: () -> Unit,
    onOpenOriginal: () -> Unit,
    onLock: () -> Unit,
    onSeekStart: () -> Unit,
    onSeek: (Long) -> Unit,
    onSeekEnd: (Long) -> Unit,
    onSpeedSelected: (Float) -> Unit,
    onQualitySelected: (QualityOption?) -> Unit,
    onRotate: () -> Unit,
    onEnterPip: () -> Unit = {},
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    landscape: Boolean = true,
    reducedMotion: Boolean = false,
    topPadding: androidx.compose.ui.unit.Dp = 14.dp,
    modifier: Modifier = Modifier,
) {
    // 控件首次出现时淡入一次；不影响后续由自动隐藏逻辑触发的显隐
    var controlsEntered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { controlsEntered = true }
    val enterAlpha by animateFloatAsState(
        targetValue = if (reducedMotion || controlsEntered) 1f else 0f,
        animationSpec = tween(FavourMotion.Short, easing = FavourMotion.EaseEmphasizedDecelerate),
        label = "controlsEnter",
    )
    Box(modifier.alpha(enterAlpha)) {
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.76f), Color.Transparent),
                    ),
                )
                .statusBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = topPadding, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回", onBack)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp, end = 8.dp),
            ) {
                Text(
                    text = title.ifBlank { "Favour Player" },
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.54f),
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            if (landscape) {
                // 横屏空间充足，全部平铺
                TopAction(Icons.AutoMirrored.Rounded.OpenInNew, "打开原页", onOpenOriginal)
                TopAction(Icons.Rounded.PictureInPicture, "画中画", onEnterPip)
                TopAction(Icons.Rounded.Lightbulb, "高光设置", onOpenHighlightSettings)
                TopAction(Icons.AutoMirrored.Rounded.RotateRight, "旋转", onRotate)
                TopAction(Icons.Rounded.Lock, "锁定", onLock)
            } else {
                // 竖屏空间紧张：画中画 + 字幕 + 更多，低频项收进菜单
                TopAction(Icons.Rounded.PictureInPicture, "画中画", onEnterPip)
                PlayerMoreMenu(
                    onOpenOriginal = onOpenOriginal,
                    onHighlightSettings = onOpenHighlightSettings,
                    onRotate = onRotate,
                    onLock = onLock,
                )
            }
            TopAction(
                icon = if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                label = if (favorite) "取消喜爱" else "加入喜爱",
                onClick = onToggleFavorite,
                tint = if (favorite) PlayerColors.Fav else Color.White,
            )
            SubtitleButton(
                active = subtitleActive,
                onPick = onPickSubtitle,
                onClear = onClearSubtitle,
                onOpenSettings = onOpenSubtitleSettings,
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f)),
                    ),
                )
                .navigationBarsPadding()
                .padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = 28.dp,
                    bottom = (10 + controlBottom).dp,
                ),
        ) {
            PlayerSeekBar(
                positionMs = positionMs,
                durationMs = durationMs,
                bufferedMs = bufferedMs,
                onScrubStart = onSeekStart,
                onScrub = onSeek,
                onScrubEnd = onSeekEnd,
                highlightMs = highlightAtMs,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = formatTime(positionMs),
                    color = Color.White.copy(alpha = 0.68f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                )
                Text(
                    text = formatTime(durationMs),
                    color = Color.White.copy(alpha = 0.48f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PlayerIconButton(Icons.Rounded.Replay10, "后退 10 秒", onSkipBack)
                PlayPauseButton(isPlaying = isPlaying, onClick = onTogglePlay)
                PlayerIconButton(Icons.Rounded.Forward10, "前进 10 秒", onSkipForward)
                PlayerIconButton(
                    Icons.Rounded.Lightbulb,
                    if (highlightAtMs != null) "跳转到高光" else "记录当前位置为高光",
                    onHighlight,
                    tint = if (highlightAtMs != null) PlayerColors.Accent else Color.White,
                )
                Spacer(Modifier.weight(1f))
                SpeedChip(current = speed, onSelected = onSpeedSelected)
                QualityChip(
                    qualities = qualities,
                    selectedHeight = selectedHeight,
                    onSelected = onQualitySelected,
                )
            }
        }
    }
}

@Composable
private fun PlayerIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = Color.White,
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.09f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
    }
}

// 顶栏动作按钮：自带左侧间距，替代原来手写的 Spacer + PlayerIconButton
@Composable
private fun RowScope.TopAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    tint: Color = Color.White,
) {
    Spacer(Modifier.width(6.dp))
    PlayerIconButton(icon, label, onClick, tint)
}

// 竖屏下的低频动作折叠菜单：原页 / 高光设置 / 旋转 / 锁定
@Composable
private fun RowScope.PlayerMoreMenu(
    onOpenOriginal: () -> Unit,
    onHighlightSettings: () -> Unit,
    onRotate: () -> Unit,
    onLock: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Spacer(Modifier.width(6.dp))
    Box {
        PlayerIconButton(Icons.Rounded.Settings, "更多", onClick = { expanded = true })
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = PlayerColors.Panel,
            border = BorderStroke(1.dp, PlayerColors.Border),
        ) {
            DropdownMenuItem(
                text = { Text("打开原页", color = PlayerColors.Text) },
                onClick = { expanded = false; onOpenOriginal() },
            )
            DropdownMenuItem(
                text = { Text("高光设置", color = PlayerColors.Text) },
                onClick = { expanded = false; onHighlightSettings() },
            )
            DropdownMenuItem(
                text = { Text("旋转屏幕", color = PlayerColors.Text) },
                onClick = { expanded = false; onRotate() },
            )
            DropdownMenuItem(
                text = { Text("锁定屏幕", color = PlayerColors.Text) },
                onClick = { expanded = false; onLock() },
            )
        }
    }
}

@Composable
private fun SubtitleButton(
    active: Boolean,
    onPick: () -> Unit,
    onClear: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        PlayerIconButton(
            icon = Icons.Rounded.Subtitles,
            label = if (active) "字幕已挂载" else "挂载字幕",
            tint = if (active) PlayerColors.Accent else Color.White,
            onClick = { expanded = true },
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = PlayerColors.Panel,
            border = BorderStroke(1.dp, PlayerColors.Border),
        ) {
            DropdownMenuItem(
                text = { Text("选择字幕文件…", color = PlayerColors.Text) },
                onClick = {
                    expanded = false
                    onPick()
                },
            )
            DropdownMenuItem(
                text = { Text("字幕设置…", color = PlayerColors.Text) },
                onClick = {
                    expanded = false
                    onOpenSettings()
                },
            )
            if (active) {
                DropdownMenuItem(
                    text = { Text("关闭字幕", color = PlayerColors.Text) },
                    onClick = {
                        expanded = false
                        onClear()
                    },
                )
            }
        }
    }
}

@Composable
private fun PlayPauseButton(isPlaying: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(49.dp)
            .clip(CircleShape)
            .background(PlayerColors.Accent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = if (isPlaying) "暂停" else "播放",
            tint = PlayerColors.AccentInk,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun SpeedChip(current: Float, onSelected: (Float) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        PlayerPill(formatSpeed(current)) { expanded = true }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = PlayerColors.Panel,
            border = BorderStroke(1.dp, PlayerColors.Border),
        ) {
            PlayerPrefs.SPEEDS.forEach { rate ->
                DropdownMenuItem(
                    text = { Text(formatSpeed(rate), color = PlayerColors.Text) },
                    leadingIcon = {
                        if (rate == current) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                tint = PlayerColors.Accent,
                            )
                        } else {
                            Spacer(Modifier.size(24.dp))
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelected(rate)
                    },
                )
            }
        }
    }
}

@Composable
private fun QualityChip(
    qualities: List<QualityOption>,
    selectedHeight: Int,
    onSelected: (QualityOption?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = qualities.firstOrNull { it.height == selectedHeight }
    val label = selected?.label ?: "自动"

    Box {
        PlayerPill(label) { expanded = true }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = PlayerColors.Panel,
            border = BorderStroke(1.dp, PlayerColors.Border),
        ) {
            DropdownMenuItem(
                text = { Text("自动", color = PlayerColors.Text) },
                leadingIcon = {
                    if (selected == null) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = null,
                            tint = PlayerColors.Accent,
                        )
                    } else {
                        Spacer(Modifier.size(24.dp))
                    }
                },
                onClick = {
                    expanded = false
                    onSelected(null)
                },
            )
            qualities.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label, color = PlayerColors.Text) },
                    leadingIcon = {
                        if (selected?.height == option.height) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                tint = PlayerColors.Accent,
                            )
                        } else {
                            Spacer(Modifier.size(24.dp))
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelected(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun PlayerPill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.09f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
