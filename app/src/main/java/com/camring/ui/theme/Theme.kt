package com.camring.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.CurvedTextStyle
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Shapes
import androidx.wear.compose.material3.Typography

/**
 * 主题：Wear Compose Material 3。
 *
 * ## 为什么换成 Wear 版
 *
 * 之前整套 UI 是「手机版 material3 + 手搓圆屏适配」：`ScalingLazyColumn`、
 * `PositionIndicator`、`SwipeToDismissBox`、`TimeText`、Chip 的触控域……
 * 全部自己画。能跑，但每个都要单独调，而且数值彼此不统一。
 *
 * Wear M3 的这些组件本身就是为圆屏设计的（边缘缩放/淡出、按屏宽的留白、
 * 48dp 触控域），换过去等于把这一层交给规范。
 *
 * ## 为什么 wearable 的色板只有 29 个字段
 *
 * Wear 的 `ColorScheme` **没有** `surface` / `surfaceContainerLowest` /
 * `surfaceContainerHighest`：圆屏上只有三层容器高度（low / default / high），
 * 再多一层肉眼也分不出来。原来的五级台阶映射成三级：
 *
 *   surfaceContainerLowest → background（纯黑，AMOLED 省电）
 *   surfaceContainerLow    → surfaceContainerLow
 *   surfaceContainer       → surfaceContainer
 *   surfaceContainerHigh   → surfaceContainerHigh
 *   surfaceContainerHighest→ surfaceContainerHigh（合并）
 *
 * 另外多了 `primaryDim` / `secondaryDim` / `tertiaryDim` / `errorDim`：
 * Wear 用它表达「非激活但同色系」，比调 alpha 更稳（alpha 叠在纯黑上会发灰）。
 *
 * 深色是唯一形态：手表没有浅色模式，也不该有。
 */
private val CamRingColors = ColorScheme(
    primary = Color(0xFF9CC4FF),
    primaryDim = Color(0xFF5B7FA8),
    primaryContainer = Color(0xFF17395C),
    onPrimary = Color(0xFF00325A),
    onPrimaryContainer = Color(0xFFD6E4FF),

    secondary = Color(0xFFA8D5B4),
    secondaryDim = Color(0xFF6B8F78),
    secondaryContainer = Color(0xFF1B3A25),
    onSecondary = Color(0xFF0C2916),
    onSecondaryContainer = Color(0xFFC4EDCE),

    tertiary = Color(0xFFFFB68C),
    tertiaryDim = Color(0xFFB57B5C),
    tertiaryContainer = Color(0xFF4A2410),
    onTertiary = Color(0xFF3A1200),
    onTertiaryContainer = Color(0xFFFFDBC7),

    surfaceContainerLow = Color(0xFF101014),
    surfaceContainer = Color(0xFF17171C),
    surfaceContainerHigh = Color(0xFF202026),

    onSurface = Color(0xFFE8E6EC),
    onSurfaceVariant = Color(0xFFA6A4AF),
    outline = Color(0xFF494852),
    outlineVariant = Color(0xFF2B2B33),
    background = Color(0xFF08080A),
    onBackground = Color(0xFFE8E6EC),

    error = Color(0xFFFFB4AB),
    errorDim = Color(0xFFB0746E),
    errorContainer = Color(0xFF7A0D14),
    onError = Color(0xFF690005),
    onErrorContainer = Color(0xFFFFDAD6),
)

/**
 * Shape scale。
 *
 * 圆屏上唯一的原则：**没有直角**。Wear 的组件本身给的默认值就够圆，
 * 这里只把最小档抬高到 10dp —— 小圆角在圆屏边角上会显得「切了一刀」。
 */
private val CamRingShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private fun textStyle(
    size: Float,
    line: Float,
    letterSpacing: Float = 0f,
    family: androidx.compose.ui.text.font.FontFamily = OppoFont.medium,
) = androidx.compose.ui.text.TextStyle(
    fontFamily = family,
    fontWeight = FontWeight.Normal,
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = letterSpacing.sp,
)

private fun arcStyle(size: Float) = CurvedTextStyle(
    fontFamily = OppoFont.medium,
    fontWeight = FontWeight.Normal,
    fontSize = size.sp,
)

/**
 * 字号沿用 5.4 的值：它们是在 466px 圆屏上逐屏校过的，换主题不该顺手改字号。
 * Wear 版的 `Typography` 比手机版少了 headline 一档（手表没有「大标题」的场景），
 * 多了 `bodyExtraSmall` 和一组 `numeral*`（数字专用，等宽，用于时间/计数）。
 */
val CamRingTypography = Typography(
    displayLarge = textStyle(38f, 44f, -0.6f),
    displayMedium = textStyle(34f, 40f, -0.5f),
    displaySmall = textStyle(30f, 35f, -0.5f),

    titleLarge = textStyle(20f, 26f, -0.1f),
    titleMedium = textStyle(18f, 24f),
    titleSmall = textStyle(16f, 21f),

    bodyLarge = textStyle(15f, 22f, family = OppoFont.regular),
    bodyMedium = textStyle(14f, 20f, 0.1f, family = OppoFont.regular),
    bodySmall = textStyle(12.5f, 18f, 0.1f, family = OppoFont.regular),
    bodyExtraSmall = textStyle(11f, 15f, 0.2f, family = OppoFont.regular),

    labelLarge = textStyle(13f, 18f, 0.2f, family = OppoFont.regular),
    labelMedium = textStyle(12f, 16f, 0.3f, family = OppoFont.regular),
    labelSmall = textStyle(10.5f, 14f, 0.4f, family = OppoFont.regular),

    numeralExtraLarge = textStyle(40f, 44f, family = OppoFont.medium),
    numeralLarge = textStyle(28f, 32f, family = OppoFont.medium),
    numeralMedium = textStyle(20f, 24f, family = OppoFont.medium),
    numeralSmall = textStyle(16f, 20f, family = OppoFont.medium),
    numeralExtraSmall = textStyle(12f, 16f, family = OppoFont.medium),

    arcLarge = arcStyle(18f),
    arcMedium = arcStyle(15f),
    arcSmall = arcStyle(13f),
)

/** 语义色：Wear 的 29 个 token 表达不了的三个状态（在线 / 实况 / 危险），集中在这里。 */
object Status {
    val online = Color(0xFF8FDCA0)
    val offline = Color(0xFF7E7C88)
    val live = Color(0xFFFF9B6B)
}

/** 兼容旧引用的别名，逐步淘汰；新代码一律用 MaterialTheme.colorScheme。 */
@Deprecated("use MaterialTheme.colorScheme", ReplaceWith("MaterialTheme.colorScheme"))
object Ink {
    val Bg = Color(0xFF08080A)
    val Surface = Color(0xFF17171C)
    val SurfaceHigh = Color(0xFF202026)
    val Text = Color(0xFFE8E6EC)
    val TextDim = Color(0xFFA6A4AF)
    val TextMute = Color(0xFF7C7A85)
    val Accent = Color(0xFF9CC4FF)
    val AccentContainer = Color(0xFF17395C)
    val Ok = Color(0xFF8FDCA0)
    val Live = Color(0xFFFF9B6B)
    val Danger = Color(0xFFFFB4AB)
    val Divider = Color(0xFF2B2B33)
}

@Composable
fun CamRingTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CamRingColors,
        typography = CamRingTypography,
        shapes = CamRingShapes,
        content = content,
    )
}
