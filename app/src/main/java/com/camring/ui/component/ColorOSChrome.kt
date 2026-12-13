package com.camring.ui.component

import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 顶部弧形时钟 —— 照 ColorOS 17 的 `HeyArcTextClock` 复刻
 * （INTERACTION-GUIDE §4.3）。
 *
 * ## 为什么不是一条横排文字
 *
 * 官方的时间不是状态栏，而是「标题栏右侧的弧形时钟」：文字沿手表**上边缘**
 * 弯成一道弧，两端跟着圆形下压。这是圆表最容易被认出来的细节 ——
 * 横排文字放上去，第一眼就像「手机界面套了个圆窗」。
 *
 * ## 几何为什么用「屏幕宽为边长的正方形」
 *
 * 官方 `onDraw` 里 `mRectF.set(0, 0, w, w)`，`w` 是**屏幕宽**，
 * 再 `addArc(rect, 180f, 180f)` 取上半圆。于是圆弧半径 = 半屏宽，
 * 圆心正好落在屏幕中心，弧顶贴着屏幕上沿 —— 这也就解释了为什么这个
 * View 必须贴在屏幕最上方：它的坐标系原点就是屏幕原点。
 *
 * 所以这里的 Canvas 是**全屏**的，只在 y≈0 一带画字；不去算一个「合适的高度」，
 * 因为任何「合适的高度」都会让弧偏移。
 *
 * ## 常量（全部来自官方 style）
 *
 * | 项 | 值 |
 * |---|---|
 * | 字号 | 16sp（`hey_l_desription`）|
 * | 颜色 | `#CCFFFFFF`（`hey_clock_color`）|
 * | 字体 | `oppo_fonts_medium` |
 * | 字距 | 0.05em |
 * | 基线补偿 | `-5` |
 */
@Composable
fun ArcClock(
    modifier: Modifier = Modifier,
    color: Color = Color(0xCCFFFFFF),
    fontSize: TextUnit = 16.sp,
) {
    val text = rememberClockText()
    val density = LocalDensity.current

    // Paint / Path 不随重组重建：每帧 new 一个 Paint 在 30fps 的表上是实打实的开销
    val paint = remember(density, color, fontSize) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color.toArgb()
            textSize = with(density) { fontSize.toPx() }
            // 官方 letterSpacing = 0.05，Android Paint 里就是 em 单位，直接给
            letterSpacing = 0.05f
            typeface = runCatching { Typeface.create("oppo_fonts_medium", Typeface.NORMAL) }
                .getOrElse { Typeface.DEFAULT }
        }
    }
    val path = remember { Path() }

    Canvas(modifier) {
        val w = size.width
        if (w <= 0f) return@Canvas

        path.reset()
        path.addArc(0f, 0f, w, w, 180f, 180f)   // 上半圆：180° → 360°

        // 居中的算法：圆弧总长 = πw/2，取中点再退半个字宽。
        // 官方写法里还有一项 `(measuredWidth - textW)/2`，那是给「View 不比屏幕宽」
        // 的场合补的；这里 Canvas 就是屏幕宽，再加一次会把字推到右边去。
        val textW = paint.measureText(text)
        val arcLen = (Math.PI * w / 2.0).toFloat()
        val hOffset = arcLen / 2f - textW / 2f

        val fm = paint.fontMetrics
        // 沿路径法线方向下沉一个字高再减 5：字落在弧线**内侧**，弧顶不会被切
        val vOffset = (fm.descent - fm.ascent) - 5f

        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawTextOnPath(text, path, hOffset, vOffset, paint)
        }
    }
}

/**
 * 页面指示点 —— 照 `HeyWearPageIndicatorDrawable` 复刻（INTERACTION-GUIDE §3.1）。
 *
 * 圆屏上它不是一排横点，而是**沿圆弧排布**、且每点的半径由「离当前页多远」
 * 双向衰减：
 *
 * ```java
 * r = 3dp * clamp(1 - (|i - pos| - 1) / 30, 0, 1)
 * ```
 *
 * 也就是「当前页满半径，相邻页略小，隔远了直接消失」。比固定三点好在：
 * 页数一多也不会挤成一条线。
 *
 * ## 为什么挂在正下方
 *
 * 官方的 `RoundCanvasTransformer` 把第 0 页放在圆的 0°（右侧），整组绕圆心转；
 * 那是给「页面很多、指示器要占满外圈」的场景。本节只有三页，挂在 90°（正下方）
 * 才不会和列表右侧的滚动条抢位置 —— 常量全部照官方，只有锚点角度不同。
 */
@Composable
fun ArcPageIndicator(
    count: Int,
    position: Float,
    modifier: Modifier = Modifier,
) {
    if (count <= 1) return

    val selected = Color(0xFFFFFFFF)
    val unselected = Color(0x66FFFFFF)

    Canvas(modifier) {
        val dotR = 3.dp.toPx()
        val pad = 4.dp.toPx()
        // 圆屏：半径取短边的一半再让开 padding 与点半径（官方 arcRadius）
        val arcR = size.minDimension / 2f - pad - dotR
        if (arcR <= 0f) return@Canvas

        val cx = size.width / 2f
        val cy = size.height / 2f
        val centerIndex = (count - 1) / 2f
        // 官方 roundAngle = 5°
        val stepDeg = 5f

        for (i in 0 until count) {
            // 90° = 屏幕正下方。屏幕 y 轴向下，角度增大在视觉上是**逆时针**，
            // 所以页码要取负号，第 0 页才会落在左边 —— 和翻页方向一致。
            val deg = 90f - (i - centerIndex) * stepDeg
            val rad = Math.toRadians(deg.toDouble())

            // 官方衰减：距离当前页超过 1 之后线性淡出，30 个单位外归零
            val decay = (1f - (abs(i - position) - 1f) / 30f).coerceIn(0f, 1f)
            val r = dotR * decay
            if (r < 0.5f) continue

            drawCircle(
                color = if (abs(i - position) < 0.5f) selected else unselected,
                radius = r,
                center = Offset(
                    cx + (arcR * cos(rad)).toFloat(),
                    cy + (arcR * sin(rad)).toFloat(),
                ),
            )
        }
    }
}
