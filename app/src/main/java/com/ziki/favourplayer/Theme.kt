package com.ziki.favourplayer

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 影院琥珀设计语言的色彩 token。
 *
 * 中性灰阶（canvas → text）承载信息层级；琥珀色阶（Soft → Ink）只用于
 * 「可交互 / 当前状态 / 品牌」三类语义，其余一律中性色——这是克制感的基础。
 * 语义色（Success/Warning/Danger/Info）只用于状态反馈。
 *
 * 字段名保持向后兼容；Web 两端（插件管理页 / PWA）的 CSS 变量与本对象一一对应。
 */
object PlayerColors {
    // 中性灰阶
    val Canvas = Color(0xFF0B0D10)
    val Bg = Color(0xFF0E1014)          // 兼容旧名 = Canvas
    val Surface = Color(0xFF14171C)
    val Panel = Color(0xFF161A21)       // 兼容旧名 = Surface
    val PanelSoft = Color(0xFF1D2129)   // Raised
    val Border = Color(0xFF262B36)
    val BorderStrong = Color(0xFF333A48)
    val Muted = Color(0xFF98A2B3)
    val Faint = Color(0xFF6B7486)
    val Text = Color(0xFFF4F5F8)

    // 琥珀强调色阶
    val AccentSoft = Color(0xFF2A2115)
    val AccentLine = Color(0xFF6B4A1F)
    val Accent = Color(0xFFE7A54B)      // brand
    val AccentHover = Color(0xFFF2BE75)
    val AccentInk = Color(0xFF1A1207)

    // 语义色
    val Success = Color(0xFF58D39C)
    val Warning = Color(0xFFE7A54B)
    val Danger = Color(0xFFFF6B6B)
    val Info = Color(0xFF7B93FF)
    val Fav = Color(0xFFFF657D)
}

/**
 * 间距阶梯：4 的倍数，组件内边距与列表间距统一取这些值。
 * Web 两端通过 --space-* CSS 变量对齐。
 */
object FavourSpacing {
    val Xs = 4.dp
    val Sm = 8.dp
    val Md = 12.dp
    val Lg = 16.dp
    val Xl = 24.dp
    val Xxl = 32.dp
}

/**
 * 圆角阶梯：与 Web 的 --border-radius-md/lg/xl 对应。
 */
object FavourRadius {
    val Sm = 8.dp
    val Md = 12.dp
    val Lg = 16.dp
    val Xl = 26.dp
}

/**
 * 统一动效语言。
 *
 * 时长三层：微反馈 120ms（按压/勾选）、内容过渡 240ms（展开/筛选）、
 * 页面转场 400ms（详情页/Tab）。两条 Emphasized 曲线贯穿进出场。
 *
 * Web 两端的 --dur-* / --ease-* CSS 变量与本对象一一对应。
 */
object FavourMotion {
    // 时长
    val Micro = 120
    val Short = 240
    val Medium = 400

    // 缓动曲线：进入快、减速停；退出急、不拖沓
    val EaseEmphasizedDecelerate: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val EaseEmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
    val EaseStandard: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)

    // 常用位移量
    val EnterOffset = 8.dp     // 卡片入场的上移距离
    val StaggerStep = 40       // 列表逐项入场间隔（ms）
}

private val Palette = darkColorScheme(
    primary = PlayerColors.Accent,
    onPrimary = PlayerColors.AccentInk,
    secondary = PlayerColors.Accent,
    onSecondary = PlayerColors.AccentInk,
    background = PlayerColors.Bg,
    onBackground = PlayerColors.Text,
    surface = PlayerColors.Panel,
    onSurface = PlayerColors.Text,
    surfaceVariant = PlayerColors.PanelSoft,
    onSurfaceVariant = PlayerColors.Muted,
    outline = PlayerColors.Border,
    outlineVariant = PlayerColors.BorderStrong,
    error = PlayerColors.Danger,
)

private val Type = Typography(
    displaySmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 19.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 14.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
)

private val FavourShapes = Shapes(
    extraSmall = RoundedCornerShape(FavourRadius.Sm),
    small = RoundedCornerShape(FavourRadius.Md),
    medium = RoundedCornerShape(FavourRadius.Lg),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(FavourRadius.Xl),
)

@Composable
fun FavourPlayerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Palette,
        typography = Type,
        shapes = FavourShapes,
        content = content,
    )
}
