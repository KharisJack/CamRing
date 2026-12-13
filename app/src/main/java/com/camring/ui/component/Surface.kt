package com.camring.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.LocalContentColor
import androidx.wear.compose.material3.MaterialTheme

/**
 * 容器基元。
 *
 * ## 为什么自己留了一个 `Surface`
 *
 * Wear Material 3（1.0.0-alpha37）只提供 `Modifier.surface(...)`，**没有**容器式
 * 的 `Surface` composable —— 它要到 1.5 才加回来。而项目里 40 多处「圆角底 + 点击」
 * 的容器全是按 M3 `Surface` 的签名写的。
 *
 * 与其把每一处都改写成 `Card(colors = CardDefaults.cardColors(...))`（Wear 的 Card
 * 没有 `color` 参数，还得一个个搬），不如在这里留一个形状完全一致的基元：
 * 裁剪 → 底色 → 边框 → 阴影 → 点击，语义和 M3 的 `Surface` 一一对应。
 *
 * 这不影响「用 Wear 的规范」：这些容器本身没有 Wear 特有的行为，
 * 真正吃规范的是 Chip / Button / ScrollIndicator / ScalingLazyColumn，
 * 那些都用的 Wear 官方组件。
 */
@Composable
fun Surface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(24.dp),
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = 0.dp,
    border: BorderStroke? = null,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val interactions = interactionSource ?: remember { MutableInteractionSource() }
    SurfaceBox(
        modifier = modifier
            .shadow(shadowElevation, shape, clip = false)
            .clip(shape)
            .background(color)
            .then(if (border != null) Modifier.border(border, shape) else Modifier)
            .clickable(
                enabled = enabled,
                interactionSource = interactions,
                indication = null,
                onClick = onClick,
            ),
        contentColor = contentColor,
        content = content,
    )
}

@Composable
fun Surface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    tonalElevation: Dp = 0.dp,
    shadowElevation: Dp = 0.dp,
    border: BorderStroke? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    SurfaceBox(
        modifier = modifier
            .shadow(shadowElevation, shape, clip = false)
            .clip(shape)
            .background(color)
            .then(if (border != null) Modifier.border(border, shape) else Modifier),
        contentColor = contentColor,
        content = content,
    )
}

@Composable
private fun SurfaceBox(
    modifier: Modifier,
    contentColor: Color,
    content: @Composable BoxScope.() -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(modifier = modifier, content = content)
    }
}
