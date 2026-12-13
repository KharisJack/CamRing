package com.camring.ui.screen

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share

import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import com.camring.ui.component.Surface
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.camring.data.MediaItem
import com.camring.ui.component.ConfirmOverlay
import com.camring.ui.component.LiveBadge
import com.camring.ui.component.LocalLayerIsTop
import com.camring.ui.component.RotaryHub
import kotlin.math.pow

import com.camring.ui.component.rememberZoomState
import com.camring.ui.component.SwipeBackContainer
import com.camring.ui.component.ZoomableImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.withContext

/**
 * 看图。
 *
 * ColorOS Watch 没有系统相册，所以这是这台表上唯一能把照片看清楚的地方。
 *
 * 1. **左右滑 / 转表冠换图**；
 * 2. **双指缩放、双击放大**（spring，以点击点为锚）；
 * 3. **删除要二次确认**；
 * 4. **分享**：先落到 `Pictures/CamRing`，再调系统分享面板；
 * 5. **从左边缘右滑返回**（整页平移）。
 *
 * ## 为什么操作按钮是竖排
 *
 * 上一版是底部横排 3×40dp + 12dp 间距，总宽 144dp。在 466px 圆屏的底部，
 * 这一行会横跨弧线最窄的一段，左右两个按钮的角正好被圆弧切掉，
 * 而且视觉上是"手机底部工具栏"的形状，不是圆的。
 *
 * 竖排沿着直径方向排，正好落在圆最宽的那条线上；贴到底部时，
 * 每个按钮距离弧线的余量是均匀的。这是圆表上唯一不需要"把角藏起来"的排法。
 */
@Composable
fun ViewerScreen(
    items: List<MediaItem>,
    startIndex: Int,
    onBack: () -> Unit,
    onDelete: (MediaItem) -> Unit,
    onShare: (MediaItem) -> Unit,
) {
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    val pager = rememberPagerState(
        initialPage = startIndex.coerceIn(0, items.lastIndex),
        pageCount = { items.size },
    )

    var zoomed by remember { mutableStateOf(false) }
    var chrome by remember { mutableStateOf(true) }
    var swipingBack by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<MediaItem?>(null) }

    // 所有页共用一个缩放状态。表冠只有一份输入，翻到下一张必须归位，
    // 否则上一张放到 3×，翻过去还是 3× —— 用户会以为图坏了。
    val zoomState = rememberZoomState()
    /** 缩放时短暂显示的倍率；null = 不显示。 */
    var zoomLabel by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(pager.currentPage) {
        zoomState.reset()
        zoomed = false
    }

    /*
     * 表冠 = 缩放。
     *
     * 之前表冠是翻页，和左右滑完全重复 —— 一个连续量只用来做「上一张/下一张」
     * 这种离散动作，浪费；而看图最需要连续调节的恰恰是大小。
     *
     * 步长走乘法（每格 ×[ZOOM_PER_NOTCH]）：1→1.12 和 4→4.48 看起来一样大，
     * 加法则越放大越「转不动」。现在的表冠一格就是一格（累积与阈值都在
     * [RotaryHub] 里做完了），这里只把「格数」换成「档数」。
     */
    // 只有最上面那层吃表冠：侧滑时下层也被组合着，不能让它一起动
    val isTopLayer = LocalLayerIsTop.current
    LaunchedEffect(isTopLayer, Unit) {
        if (!isTopLayer) return@LaunchedEffect
        var last = RotaryHub.units
        snapshotFlow { RotaryHub.units }.collect { v ->
            val notches = RotaryHub.notches(last, v)
            last = v
            if (notches == 0f) return@collect
            // 连续量：0.4 格就缩 0.4 格。缩放没有「整项」可吸附，
            // 量化成整数档反而会出现「转了没反应」的台阶。
            //
            // 方向：正向（和列表往下滚同向）= **缩小**。表冠往前推是「把画面推远」，
            // 和镜头直觉一致；上一版是反的，用户反馈转着别扭。
            zoomState.scaleBy(ZOOM_PER_NOTCH.pow(-notches))
            zoomed = zoomState.isZoomed
            zoomLabel = zoomState.scale
        }
    }

    // 倍率提示：停手 1.2 秒后自己收起来，不长期占画面
    LaunchedEffect(zoomLabel) {
        if (zoomLabel != null) {
            delay(1200)
            zoomLabel = null
        }
    }

    val current = items[pager.currentPage.coerceIn(0, items.lastIndex)]

    SwipeBackContainer(
        onBack = onBack,
        // 这一页左右滑是「上一张 / 下一张」，和全屏侧滑返回是同一个手势。
        // 硬要两者都留，结果一定是翻图翻到一半页面被划走 —— 存图页的返回
        // 留在弧上那个按钮里（60° 位置，拇指正好够到）。
        enabled = false,
        onDragActive = { swipingBack = it },
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize(),
                // 放大后禁翻页（把手势留给平移），返回手势进行中也禁
                userScrollEnabled = !zoomed && !swipingBack,
            ) { page ->
                val item = items[page]
                ZoomableImage(
                    bitmap = rememberFullImage(item),
                    state = zoomState,
                    onZoomChanged = { z -> if (pager.currentPage == page) zoomed = z },
                    onTap = { chrome = !chrome },
                )
            }

            // 顶部：只放一个页码胶囊，不做整条渐变遮罩
            AnimatedVisibility(
                visible = chrome,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color.Black.copy(alpha = 0.5f),
                    modifier = Modifier.padding(top = 26.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (current.isLive) LiveBadge()
                        if (zoomLabel != null && zoomLabel!! > 1.01f) {
                            Text(
                                text = String.format(java.util.Locale.US, "%.1f×", zoomLabel),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = "${pager.currentPage + 1} / ${items.size}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.88f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // 底部：三个按钮沿圆弧排布（左 / 中 / 右），中间的贴底、两侧的抬起。
            //
            // 竖排会把 126dp 的高度全堆在直径上，正好挡住画面中心；
            // 横排会在弧线最窄处切掉两端的角。沿弧排是唯一同时满足
            //「贴底」「不挡中心」「不被裁」的解法 —— 也是 watchOS 相册的做法。
            AnimatedVisibility(
                visible = chrome,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val d = minOf(maxWidth, maxHeight)
                    val cx = maxWidth / 2
                    val cy = maxHeight / 2
                    val r = d * 0.378f   // 88/233：距边缘约 8dp，正好在弧内

                    ArcAction(cx, cy, r, 120f, Icons.Filled.Share, "分享") {
                        onShare(current)
                    }
                    ArcAction(cx, cy, r, 90f, Icons.Filled.Delete, "删除") {
                        pendingDelete = current
                    }
                    ArcAction(cx, cy, r, 60f, Icons.Filled.Close, "返回列表") {
                        onBack()
                    }
                }
            }

            ConfirmOverlay(
                visible = pendingDelete != null,
                title = "删除这张照片？",
                message = "删除后无法恢复",
                confirmLabel = "删除",
                onConfirm = {
                    pendingDelete?.let(onDelete)
                    pendingDelete = null
                },
                onDismiss = { pendingDelete = null },
            )
        }
    }
}

/**
 * 沿圆排布的一个操作按钮。
 *
 * 角度用屏幕坐标系：0° 向右、90° **向下**（y 轴朝下）。
 * 所以 90° 是正下方（贴底），120° 是左下，60° 是右下。
 * 这组角度让三个按钮沿弧线张开约 ±30°，中间那个正好压在弧底。
 */
@Composable
private fun ArcAction(
    centerX: androidx.compose.ui.unit.Dp,
    centerY: androidx.compose.ui.unit.Dp,
    radius: androidx.compose.ui.unit.Dp,
    angleDeg: Float,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
) {
    val rad = Math.toRadians(angleDeg.toDouble())
    val x = centerX + radius * cos(rad).toFloat() - 21.dp
    val y = centerY + radius * sin(rad).toFloat() - 21.dp
    Box(Modifier.offset(x = x, y = y)) {
        ViewerAction(icon = icon, description = description, onClick = onClick)
    }
}

@Composable
private fun ViewerAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(42.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = Color.White.copy(alpha = 0.15f),
            contentColor = Color.White,
        ),
    ) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(18.dp))
    }
}

/**
 * 全屏图解码：按屏幕像素的 2 倍采样，RGB_565。
 *
 * 2 倍而不是 1 倍：这张图要支持放大到 2.5×，只按屏幕尺寸采样一放大就糊成马赛克；
 * 直接解码 4000×3000 的直出图，2GB 内存的表必 OOM。
 */
@Composable
private fun rememberFullImage(item: MediaItem): ImageBitmap? {
    val context = LocalContext.current
    val state by produceState<ImageBitmap?>(initialValue = null, item.file.path, item.modifiedAt) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val screen = context.resources.displayMetrics.let { maxOf(it.widthPixels, it.heightPixels) }
                val target = screen * 2

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(item.file.path, bounds)
                if (bounds.outWidth <= 0) return@runCatching null

                var sample = 1
                while (bounds.outWidth / (sample * 2) >= target) sample *= 2

                BitmapFactory.decodeFile(
                    item.file.path,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    },
                )
            }.getOrNull()?.asImageBitmap()
        }
    }
    return state
}

/**
 * 表冠一格放大多少。
 *
 * 1.10：从 1× 到 5× 要 17 格，手腕转过约半圈 —— 和系统音量条的节奏接近。
 * 上一版 1.12 配上「一格事件走好几档」的旧换算，体感就是「轻轻一滚就巨大」；
 * 换算修好之后单格本来已经不猛了，这里再收一档，把「看得出手感」留在刻度上。
 */
private const val ZOOM_PER_NOTCH = 1.10f
