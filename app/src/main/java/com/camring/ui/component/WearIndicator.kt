package com.camring.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.asin
import kotlin.math.max
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 滚动位置指示器 —— 和 Wear M3 官方 `ScrollIndicator` 同一套几何。
 *
 * ## 为什么是「一段短弧」而不是「一圈长刻度」
 *
 * 上一版按自己的理解画了 76° 的长弧，看起来像在屏幕右侧拉了一条进度条。
 * 官方不是这样：`ScrollIndicatorDefaults` 里
 * `indicatorHeight = 50.dp`、`indicatorWidth = 5.dp`、`gapHeight = 3.dp`、
 * `edgePadding = 2.dp` —— 换到 233dp 的表上，整段弧只有 **约 29°**，
 * 也就是右边缘一小段刻度，随滚动上下移动。腕音用的就是这个，所以对。
 *
 * ## 几何（逐行照 `IndicatorImpl.drawCurvedIndicator`）
 *
 * ```
 * usableRadius = diameter / 2 − edgePadding
 * arcRadius    = usableRadius − width / 2
 * gapSweep     = 2·asin((width + gap) / 2 / usableRadius)
 * sweep        = 2·asin(height / 2 / usableRadius) + gapSweep
 * ```
 *
 * 弧**居中**在右侧（上段从 −sweep/2 起），分三段：上灰、中白（滑块）、下灰。
 * 段与段之间空出 `gapSweep`；某段短到不足一个间隙时就退化成一个圆点
 * （半径与透明度随长度渐变）—— 这就是官方在“列表刚好一屏多一点点”时的样子。
 *
 * ## 为什么读 `layoutInfo` 而不是传 progress
 *
 * 绘制阶段读 snapshot state 是合法的：Compose 会把这次读记在 draw 作用域上，
 * 值变了只重画、不重组。列表每秒滚动几十帧，重组才是贵的。
 */
@Composable
fun EdgeScrollIndicator(
    state: LazyListState,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
) {
    WearScrollIndicator(
        modifier = modifier,
        color = color,
        read = {
            val info = state.layoutInfo
            val total = info.totalItemsCount
            val vis = info.visibleItemsInfo
            if (total <= 1 || vis.isEmpty()) null else {
                val first = vis.first()
                val itemPx = first.size.coerceAtLeast(1)
                // 第一项滚到一半也算半格：只用 index 会一格一跳
                val pos = (first.index + (-first.offset).toFloat() / itemPx) / (total - 1f)
                Display(pos, vis.size.toFloat() / total)
            }
        },
    )
}

/** 网格版：同一套外观，数据源换成 `LazyGridState`（它没有 Wear 的现成指示器）。 */
@Composable
fun EdgeScrollIndicator(
    state: LazyGridState,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
) {
    WearScrollIndicator(
        modifier = modifier,
        color = color,
        read = {
            val info = state.layoutInfo
            val total = info.totalItemsCount
            val vis = info.visibleItemsInfo
            if (total <= 1 || vis.isEmpty()) null else {
                val first = vis.first()
                val itemPx = first.size.height.coerceAtLeast(1)
                val pos = (first.index + (-first.offset.y).toFloat() / itemPx) / (total - 1f)
                Display(pos, vis.size.toFloat() / total)
            }
        },
    )
}

/** 位置 0..1、一屏占比 0..1。 */
private data class Display(val position: Float, val sizeFraction: Float)

@Composable
private fun WearScrollIndicator(
    modifier: Modifier,
    color: Color,
    read: () -> Display?,
) {
    val position = remember { Animatable(0f) }
    val fraction = remember { Animatable(0f) }

    // 官方 PositionAnimationSpec：500ms、cubic(0,0,0,1)（起步就快、末端收住）。
    // 列表连续滚动时它每帧都在追，看起来是「稍微有点惯性」的那一下。
    val spec = tween<Float>(500, easing = CubicBezierEasing(0f, 0f, 0f, 1f))

    Canvas(modifier) {
        // 在 draw 阶段读一次：内容只有一屏时也据此判定「不画」。
        // 位置本身读的是 Animatable，动画每帧只触发重绘，不触发重组。
        if (read() == null) return@Canvas
        drawWearArc(position.value, fraction.value, color)
    }

    LaunchedEffect(Unit) {
        snapshotFlow(read).distinctUntilChanged().collect { d ->
            if (d == null) return@collect
            // 第一次直接落位，别从 0 滑过来
            if (fraction.value == 0f && position.value == 0f) {
                position.snapTo(d.position)
                fraction.snapTo(d.sizeFraction)
            } else {
                position.animateTo(d.position, spec)
                fraction.animateTo(d.sizeFraction, spec)
            }
        }
    }
}

/**
 * 官方常量。
 *
 * `indicatorWidth` 在大屏（>其阈值）上是 6dp、小屏 5dp；手表都是 5dp。
 */
private val IND_HEIGHT = 50.dp
private val IND_WIDTH = 5.dp
private val IND_GAP = 3.dp
private val IND_PAD = 2.dp

private fun DrawScope.drawWearArc(progress: Float, visibleFraction: Float, color: Color) {
    // 一屏就装得下时没有“位置”可言，不画
    if (visibleFraction >= 1f) return

    val diameter = size.minDimension
    val w = IND_WIDTH.toPx()
    val pad = IND_PAD.toPx()
    // 官方：usableRadius 从屏幕半径扣掉 edgePadding，弧心线再扣半个线宽
    val usable = diameter / 2f - pad
    val arcR = usable - w / 2f
    if (arcR <= 0f) return

    val gapSweep = degreesOf(w + IND_GAP.toPx(), usable)
    val sweep = degreesOf(IND_HEIGHT.toPx(), usable) + gapSweep

    // 官方 clamp：滑块至少占 30%、最多 70% 的轨道
    val sf = visibleFraction.coerceIn(0.3f, 0.7f)
    val start = progress.coerceIn(0f, 1f) * (1f - sf)

    val center = Offset(size.width / 2f, size.height / 2f)
    val topLeft = Offset(center.x - arcR, center.y - arcR)
    val box = Size(arcR * 2f, arcR * 2f)

    val track = color.copy(alpha = 0.22f)
    val thumb = color.copy(alpha = 0.90f)

    // 三段：上（未选）、中（滑块）、下（未选），整体居中在右侧
    val topStart = -sweep / 2f
    val topSweep = sweep * start
    val midStart = topStart + topSweep
    val midSweep = sweep * sf
    val bottomStart = midStart + midSweep
    val bottomSweep = sweep * (1f - sf - start)

    segment(topStart, topSweep, track, topLeft, box, arcR, gapSweep)
    segment(midStart, midSweep, thumb, topLeft, box, arcR, gapSweep)
    segment(bottomStart, bottomSweep, track, topLeft, box, arcR, gapSweep)
}

/**
 * 一段弧。短到一个间隙都不到时画圆点 —— 官方 `drawCurvedIndicatorSegment` 的做法，
 * 半径和透明度一起从 0 渐变到线宽的一半，所以“滑块刚要出现”是淡入的，不突兀。
 */
private fun DrawScope.segment(
    startAngle: Float,
    sweep: Float,
    color: Color,
    topLeft: Offset,
    box: Size,
    radius: Float,
    gapSweep: Float,
) {
    if (sweep <= 0f) return
    if (sweep <= gapSweep) {
        val t = (sweep / gapSweep).coerceIn(0f, 1f)
        val a = Math.toRadians((startAngle + sweep / 2f).toDouble())
        drawCircle(
            color = color.copy(alpha = color.alpha * t),
            radius = (IND_WIDTH.toPx() / 2f) * t,
            center = Offset(
                topLeft.x + radius + radius * kotlin.math.cos(a).toFloat(),
                topLeft.y + radius + radius * kotlin.math.sin(a).toFloat(),
            ),
        )
    } else {
        drawArc(
            color = color,
            startAngle = startAngle + gapSweep / 2f,
            sweepAngle = max(sweep - gapSweep, 0f),
            useCenter = false,
            topLeft = topLeft,
            size = box,
            style = Stroke(width = IND_WIDTH.toPx(), cap = StrokeCap.Round),
        )
    }
}

/** 弦长 → 角度：`2·asin(弦/2 / R)`，官方 `pixelsHeightToDegrees`。 */
private fun degreesOf(chordPx: Float, radius: Float): Float =
    Math.toDegrees(2.0 * asin((chordPx / 2f / radius).toDouble())).toFloat()
