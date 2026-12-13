package com.camring.ui.component

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * 缩放状态。
 *
 * 独立成一个类是为了让「缩放 / 平移」只改这几个 snapshot state，
 * 而 `graphicsLayer` 的 lambda 在绘制阶段读它们 —— 手势过程中**不触发重组**。
 * 手表 GPU 弱，重组一次要重算整棵子树，缩放手感会直接垮掉。
 */
@Stable
class ZoomState {

    var scale by mutableFloatStateOf(1f)
        private set

    var offset by mutableStateOf(Offset.Zero)
        private set

    private var viewport = Size.Zero
    private var base = Size.Zero

    val isZoomed: Boolean get() = scale > 1.01f

    /** 容器尺寸或图片比例变化时重算基准尺寸，并把已有位移夹回边界内。 */
    fun update(viewportSize: Size, aspect: Float) {
        if (viewportSize.width <= 0f || viewportSize.height <= 0f || aspect <= 0f) return
        viewport = viewportSize
        val vAspect = viewportSize.width / viewportSize.height
        base = if (vAspect > aspect) {
            Size(viewportSize.height * aspect, viewportSize.height)
        } else {
            Size(viewportSize.width, viewportSize.width / aspect)
        }
        offset = clampOffset(offset, scale)
    }

    /**
     * 双指缩放。以两指质心为锚点，质心下的像素在缩放前后保持不动 ——
     * 「捏哪里放大哪里」，而不是永远从屏幕中心放大。
     */
    fun zoom(factor: Float, centroid: Offset, pan: Offset) {
        if (viewport == Size.Zero) return
        val old = scale
        val next = (old * factor).coerceIn(MIN_SCALE, MAX_SCALE)
        val center = Offset(viewport.width / 2f, viewport.height / 2f)
        val p = centroid - center
        val ratio = next / old

        val raw = p - (p - offset) * ratio + pan
        scale = next
        offset = if (next <= 1.001f) Offset.Zero else clampOffset(raw, next)
    }

    /** 单指平移（只在已放大时被调用）。 */
    fun pan(delta: Offset) {
        if (!isZoomed) return
        offset = clampOffset(offset + delta, scale)
    }

    /**
     * 以屏幕中心为锚做一次乘法缩放 —— 表冠用。
     *
     * 用乘法而不是加法：[scaleBy] 每次乘 1.12，从 1× 到 5× 手感是均匀的；
     * 加法（每次 +0.3）会让 1→1.3 和 4→4.3 的视觉变化差三倍，
     * 越放大越「转不动」。
     */
    fun scaleBy(factor: Float) {
        if (viewport == Size.Zero) return
        val center = Offset(viewport.width / 2f, viewport.height / 2f)
        zoom(factor, center, Offset.Zero)
    }

    /** 换图时归位。共用一个 state 的宿主必须调它，否则上一张的倍率会带过来。 */
    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    /**
     * 双击缩放。
     *
     * 上一版是直接给 scale/offset 赋值，一帧内从 1× 跳到 2.5×，
     * 观感就是"画面猛地在脸前炸开"。现在用 spring 插值：
     * 起手快、末端带一点点回弹（damping 0.78），锚点全程不动。
     */
    suspend fun toggleZoomAnimated(anchor: Offset) {
        if (viewport == Size.Zero) return

        val fromScale = scale
        val fromOffset = offset
        val toScale: Float
        val toOffset: Offset

        if (isZoomed) {
            toScale = 1f
            toOffset = Offset.Zero
        } else {
            toScale = DOUBLE_TAP_SCALE
            val center = Offset(viewport.width / 2f, viewport.height / 2f)
            val p = anchor - center
            toOffset = clampOffset(p - p * toScale, toScale)
        }

        animate(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = 0.78f,
                stiffness = 380f,
                visibilityThreshold = 0.0005f,
            ),
        ) { t, _ ->
            scale = fromScale + (toScale - fromScale) * t
            offset = Offset(
                fromOffset.x + (toOffset.x - fromOffset.x) * t,
                fromOffset.y + (toOffset.y - fromOffset.y) * t,
            )
        }

        // 动画末尾对齐到终点，避免浮点残差让 isZoomed 判断摇摆
        scale = toScale
        offset = toOffset
    }

    /** 位移夹到「图片边缘不离开容器边缘」的范围内，杜绝把图拖出屏幕后找不回来。 */
    private fun clampOffset(value: Offset, atScale: Float): Offset {
        if (viewport == Size.Zero) return value
        val maxX = max(0f, (base.width * atScale - viewport.width) / 2f)
        val maxY = max(0f, (base.height * atScale - viewport.height) / 2f)
        return Offset(
            value.x.coerceIn(-maxX, maxX),
            value.y.coerceIn(-maxY, maxY),
        )
    }

    private companion object {
        const val MIN_SCALE = 1f
        const val MAX_SCALE = 5f
        const val DOUBLE_TAP_SCALE = 2.5f
    }
}

@Composable
fun rememberZoomState(): ZoomState = remember { ZoomState() }

/**
 * 可缩放 / 可平移的整图。
 *
 * 关键在 [handleZoomGestures] 里：**单指且未放大时不消费任何事件**，
 * 让事件冒泡给外层 `HorizontalPager` 翻页；一旦双指落下或已经放大，
 * 才开始消费并自己处理。否则「左滑看下一张」永远会被手势层吃掉。
 */
@Composable
fun ZoomableImage(
    bitmap: ImageBitmap?,
    modifier: Modifier = Modifier,
    state: ZoomState = rememberZoomState(),
    onZoomChanged: (Boolean) -> Unit = {},
    onTap: () -> Unit = {},
) {
    if (bitmap == null) {
        Box(modifier.fillMaxSize())
        return
    }

    val aspect = bitmap.width.toFloat() / bitmap.height.toFloat()
    val scope = rememberCoroutineScope()
    var animJob by remember { mutableStateOf<Job?>(null) }

    Box(modifier.fillMaxSize()) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { state.update(Size(it.width.toFloat(), it.height.toFloat()), aspect) }
                .graphicsLayer {
                    scaleX = state.scale
                    scaleY = state.scale
                    translationX = state.offset.x
                    translationY = state.offset.y
                }
                .pointerInput(bitmap) {
                    detectTapGestures(
                        onTap = { onTap() },
                        onDoubleTap = { anchor ->
                            animJob?.cancel()
                            animJob = scope.launch {
                                state.toggleZoomAnimated(anchor)
                                onZoomChanged(state.isZoomed)
                            }
                        },
                    )
                }
                .pointerInput(bitmap) {
                    handleZoomGestures(
                        state = state,
                        onZoomChanged = onZoomChanged,
                        onGestureStart = { animJob?.cancel() },
                    )
                },
        )
    }
}

private suspend fun PointerInputScope.handleZoomGestures(
    state: ZoomState,
    onZoomChanged: (Boolean) -> Unit,
    onGestureStart: () -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        onGestureStart()

        var multiTouch = false

        do {
            val event = awaitPointerEvent()
            val pressed = event.changes.count { it.pressed }

            if (pressed >= 2) {
                multiTouch = true
                val zoom = event.calculateZoom()
                val pan = event.calculatePan()
                val centroid = event.calculateCentroid(useCurrent = false)
                if (zoom != 1f || pan != Offset.Zero) {
                    state.zoom(
                        factor = zoom,
                        centroid = if (centroid == Offset.Unspecified) Offset.Zero else centroid,
                        pan = pan,
                    )
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                    onZoomChanged(state.isZoomed)
                }
            } else if (multiTouch || state.isZoomed) {
                // 双指过程中抬起一根，或已放大后的单指拖动：都当作平移
                val pan = event.calculatePan()
                if (pan != Offset.Zero) {
                    state.pan(pan)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                    onZoomChanged(state.isZoomed)
                }
            }
            // 剩下的情况（单指 + 未放大）：一个事件都不消费，交给 Pager
        } while (event.changes.any { it.pressed })
    }
}
