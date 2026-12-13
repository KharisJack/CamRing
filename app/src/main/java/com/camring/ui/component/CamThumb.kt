package com.camring.ui.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.camring.net.CameraSession

/**
 * 相机文件的缩略图（cmd=4001 / 4002）。
 *
 * 相机自己出小图，44dp 的格子里够用，失败（相机忙 / URL 变了）就退回
 * 原来的类型色块，不会比以前更差。
 *
 * 加载在 [CameraSession.thumb] 里排队 + LRU，这里只管显示。传的是一串候选：
 * 同一颗芯片的不同固件对缩略图有两种写法（4001 缩略图 / 4002 预览图），
 * 逐个试，谁通用谁。
 *
 * [index] 是这一行在列表里的位置，交给会话按「离视口中心多远」排优先级 ——
 * 用户划到第 200 张时，第 200 张先出图，而不是排队等前面 199 张。
 */
@Composable
fun CamThumb(
    urls: List<String>,
    isVideo: Boolean,
    modifier: Modifier = Modifier,
    index: Int = Int.MAX_VALUE / 2,
) {
    val key = urls.firstOrNull().orEmpty()
    var bmp by remember(key) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var failed by remember(key) { mutableStateOf(false) }

    LaunchedEffect(key) {
        if (urls.isEmpty() || failed) return@LaunchedEffect
        bmp = CameraSession.thumb(urls, index)
        if (bmp == null) failed = true
    }

    val shape = RoundedCornerShape(12.dp)
    if (bmp != null) {
        Image(
            bitmap = bmp!!.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.clip(shape),
        )
    } else {
        Box(
            modifier
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isVideo -> Text(
                    "▶",
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelLarge,
                )
                // 首字符当水印，黑压压一片里至少能分出是哪张
                else -> Text(
                    text = "#",
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}
