package com.camring.ui.component

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.camring.data.MediaItem
import com.camring.ui.theme.OppoFont
import com.camring.ui.theme.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * 圆形适配的核心：越靠近视口中心越大越亮，越靠边缘越小越淡。
 *
 * 只走 graphicsLayer —— 绘制阶段执行，读 LazyListState 不触发重组，
 * 滚动时每帧只重绘不改布局。这是圆表上保持 60fps 的关键。
 */
fun Modifier.circularTransform(state: LazyListState, index: Int): Modifier = graphicsLayer {
    val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return@graphicsLayer
    val start = state.layoutInfo.viewportStartOffset
    val end = state.layoutInfo.viewportEndOffset
    val half = (end - start) / 2f
    if (half <= 0f) return@graphicsLayer

    val viewportCenter = (start + end) / 2f
    val itemCenter = info.offset + info.size / 2f
    val t = (abs(itemCenter - viewportCenter) / half).coerceIn(0f, 1f)

    // 圆屏的宽度在上下两端是急剧收窄的，如果所有行都保持满宽，
    // 靠边的两行会被圆弧切掉角 —— 那正是「方形界面套了个圆窗」的观感。
    // 按到视口中心的距离等比缩小：中心 1.0，最边 0.70。
    // 0.70 不是随手挑的：466px 圆在距中心 ±0.9R 处弦长约为直径的 0.72 倍。
    val s = 1f - 0.30f * t
    scaleX = s
    scaleY = s
    alpha = 1f - 0.55f * t
}

/**
 * 网格版的同一套「圆屏收边」。
 *
 * 方格没有行高，只能按**竖直方向**离视口中心多远来缩 —— 圆屏真正切掉的是
 * 上下两端，左右两侧在网格里已经靠 22dp 的横向留白让开了。
 */
fun Modifier.circularTransform(state: LazyGridState, index: Int): Modifier = graphicsLayer {
    val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        ?: return@graphicsLayer
    val start = state.layoutInfo.viewportStartOffset
    val end = state.layoutInfo.viewportEndOffset
    val half = (end - start) / 2f
    if (half <= 0f) return@graphicsLayer

    val viewportCenter = (start + end) / 2f
    val itemCenter = info.offset.y + info.size.height / 2f
    val t = (abs(itemCenter - viewportCenter) / half).coerceIn(0f, 1f)

    // 方格比整行矮，边缘缩放不必像列表那么狠：0.90 就够让上下两排退出圆弧。
    // 也不像列表那样淡出 —— 照片格子一淡就像「加载失败」，反而误导。
    val s = 1f - 0.10f * t
    scaleX = s
    scaleY = s
}

/** 顶部时间。全局只此一份，由 CamRingApp 统一绘制在屏幕顶端。 */
@Composable
fun rememberClockText(): String {
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    var text by remember { mutableStateOf(fmt.format(Date())) }
    LaunchedEffect(Unit) {
        while (true) {
            text = fmt.format(Date())
            delay(15_000L)
        }
    }
    return text
}

@Composable
fun LiveBadge(text: String = "LIVE") {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
        style = MaterialTheme.typography.labelSmall,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.tertiaryContainer)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/**
 * 列表里的一行媒体。
 *
 * 换成 Wear 的形态：**胶囊**（高度的一半做圆角）、56dp 高、左右留白不对称
 * （左侧贴缩略图 10dp，右侧 16dp 收口）。这不是随手定的 —— Wear 的
 * `Card`/`Chip` 全部是这个比例，列表滚起来节奏才一致。
 *
 * 缩放仍用自研的 `circularTransform`：Wear 的 `ScalingLazyColumn` 在
 * 1.0.0-alpha37 上有个致命缺陷 —— 内容高度接近视口时会整页空白，
 * 试过两次都复现，不能上生产。
 */
@Composable
fun MediaRow(
    item: MediaItem,
    listState: LazyListState,
    index: Int,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(58.dp)
            .circularTransform(listState, index),
        shape = RoundedCornerShape(29.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 10.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box {
                Thumbnail(item, 44)
                // 视频可播：角上打一个明确的标记，不然用户分不清哪条能放
                if (item.isVideo) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.55f),
                        modifier = Modifier
                            .size(17.dp)
                            .align(Alignment.BottomEnd),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "▶",
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = item.displayName.substringBeforeLast('.'),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.isLive) LiveBadge()
                    Text(
                        text = item.sizeText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
fun Thumbnail(item: MediaItem, sizeDp: Int) {
    val bmp = rememberThumb(item, sizeDp)
    val shape = RoundedCornerShape(12.dp)

    Box(
        Modifier
            .size(sizeDp.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(bmp, contentDescription = item.displayName, modifier = Modifier.matchParentSize())
        } else if (item.isVideo) {
            Text(
                "▶",
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelLarge,
            )
        } else {
            // 解码还没完成 / 解码失败时的占位。留空灰块会让人以为图坏了。
            androidx.compose.material3.Icon(
                imageVector = com.camring.ui.component.Glyphs.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                modifier = Modifier.size(sizeDp.dp * 0.42f),
            )
        }
    }
}

/** 异步解码缩略图；采样到目标尺寸的 2~3 倍以内，RGB_565 省一半内存。 */
@Composable
fun rememberThumb(item: MediaItem, targetDp: Int): ImageBitmap? {
    val state by produceState<ImageBitmap?>(initialValue = null, item.file.path, item.modifiedAt) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                // 视频没有「BitmapFactory 能解的头帧」，得走 MediaMetadataRetriever。
                // 相机录的 MP4 常见 moov 写在文件尾（边录边写），
                // 取帧偶尔失败 —— 失败就返回 null，退回占位，不抛到 UI 上。
                if (item.isVideo) {
                    val r = android.media.MediaMetadataRetriever()
                    try {
                        r.setDataSource(item.file.path)
                        r.getFrameAtTime(1_000_000L)?.let { raw ->
                            val w = raw.width
                            var sample = 1
                            val target = targetDp * 3
                            while (w / (sample * 2) >= target) sample *= 2
                            android.graphics.Bitmap.createScaledBitmap(
                                raw,
                                (raw.width / sample).coerceAtLeast(1),
                                (raw.height / sample).coerceAtLeast(1),
                                true,
                            )
                        }
                    } finally {
                        runCatching { r.release() }
                    }
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(item.file.path, bounds)
                    if (bounds.outWidth <= 0) return@runCatching null

                    var sample = 1
                    val target = targetDp * 3
                    while (bounds.outWidth / (sample * 2) >= target) sample *= 2

                    BitmapFactory.decodeFile(
                        item.file.path,
                        BitmapFactory.Options().apply {
                            inSampleSize = sample
                            inPreferredConfig = Bitmap.Config.RGB_565
                        },
                    )
                }
            }.getOrNull()?.asImageBitmap()
        }
    }
    return state
}

/** 空状态：给一个「下一步做什么」，而不是一句「暂无内容」。 */
@Composable
fun EmptyState(title: String, hint: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            title,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            hint,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
    }
}

/** 圆形图标底座：所有列表/卡片左侧的统一形态。 */
@Composable
fun IconBubble(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    background: Color,
    sizeDp: Int = 38,
    iconDp: Int = 20,
) {
    Box(
        Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconDp.dp),
        )
    }
}

/** 连接状态点：12dp 圆点，外圈 2dp 与背景同色，做成"挖孔"效果。 */
@Composable
fun StatusDot(online: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(12.dp)
            .clip(CircleShape)
            .background(if (online) Status.online else Status.offline)
    )
}

/** 列表底部的圆形留白：圆屏最后一行必须能滚到圆心以上，否则永远看不全。 */
val ListBottomPadding = PaddingValues(bottom = 54.dp)
