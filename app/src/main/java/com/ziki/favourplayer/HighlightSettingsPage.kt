package com.ziki.favourplayer

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 播放器内整屏设置页：只管这条高光，不走导航，避免 ExoPlayer 被释放。 */
@Composable
fun HighlightSettingsPage(
    highlight: Highlight?,
    onDelete: () -> Unit,
    onBack: () -> Unit,
) {
    SubPage(
        title = "高光时刻",
        subtitle = "同一作品各版本共用一条，已跨设备同步",
        onBack = onBack,
    ) {
        Text(
            text = if (highlight != null && highlight.atMs > 0L) formatTime(highlight.atMs) else "未记录",
            color = if (highlight != null && highlight.atMs > 0L) PlayerColors.Accent else PlayerColors.Muted,
            fontSize = 26.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        if (highlight != null && highlight.atMs > 0L) {
            Button(
                onClick = onDelete,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = PlayerColors.Danger,
                    contentColor = PlayerColors.Bg,
                ),
            ) {
                Text("删除高光")
            }
        }
        Text(
            text = "想换一个高光？先删除，再点播放页控制条上的灯泡按钮重新记录。",
            color = PlayerColors.Faint,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}
