package com.camring.ui.screen

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import com.camring.ui.component.Surface
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as M3MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.camring.ui.component.LocalLayerIsTop
import com.camring.ui.component.RotaryHub
import com.camring.ui.component.rememberHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect

/**
 * 本地视频播放（P2 相册 / 相机视频下载完之后）。
 *
 * ## 为什么自己接 ExoPlayer
 *
 * 手表上视频这件事有两个约束：一是没有系统相册能代劳，二是相机导出的 MP4 常见
 * 1080p/4K H.264 + AAC，MediaPlayer 的容错（尤其是 moov 在文件尾的相机格式）
 * 比 ExoPlayer 差一截 —— 相机录的文件经常是边录边写的，遇到就黑屏。
 *
 * ## 交互
 *
 * - 点画面：播放 / 暂停（震动确认）；
 * - 表冠：±3 秒快进快退（这颗 ROM 方向与直觉相反，取负号）；
 * - 左上角：关闭。
 */
@Composable
fun VideoScreen(
    path: String,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    var chrome by remember { mutableStateOf(true) }
    var playing by remember { mutableStateOf(true) }
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }

    val player = remember(path) {
        runCatching {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(M3MediaItem.fromUri(Uri.fromFile(java.io.File(path))))
                playWhenReady = true
                prepare()
            }
        }.getOrNull()
    }

    DisposableEffect(player) {
        onDispose { player?.release() }
    }

    // 播放进度：250ms 一跳，够读时间，又不至于让手表一直醒着刷 UI
    LaunchedEffect(player) {
        val p = player ?: return@LaunchedEffect
        while (true) {
            pos = p.currentPosition.coerceAtLeast(0L)
            dur = p.duration.coerceAtLeast(0L)
            playing = p.isPlaying
            delay(250)
        }
    }

    // 表冠 = 快进快退（只有最上面那层才吃）
    val isTopLayer = LocalLayerIsTop.current
    LaunchedEffect(player, isTopLayer) {
        val p = player ?: return@LaunchedEffect
        if (!isTopLayer) return@LaunchedEffect
        var last = RotaryHub.units
        snapshotFlow { RotaryHub.units }.collect { v ->
            val notches = RotaryHub.notches(last, v)
            last = v
            if (notches != 0f) {
                val target = (p.currentPosition - (notches * 3000f).toLong())
                    .coerceIn(0L, p.duration.coerceAtLeast(0L))
                p.seekTo(target)
                // 震动已经由 MainActivity 在「走了一格」那一刻统一触发
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        val p = player ?: return@detectTapGestures
                        haptics.tick()
                        if (p.isPlaying) p.pause() else p.play()
                        chrome = true
                    },
                )
            },
    ) {
        if (player != null) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        this.player = player
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "这个视频解不了（文件可能不完整）",
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        AnimatedVisibility(
            visible = chrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(
                onClick = onClose,
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.38f),
                modifier = Modifier
                    .padding(top = 34.dp)
                    .size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "关闭",
                        tint = Color.White,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }

        // 底部：时间 + 播放状态
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${fmt(pos)} / ${if (dur > 0) fmt(dur) else "--:--"}",
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelMedium,
            )
            if (!playing) {
                Text(
                    text = " · 已暂停",
                    color = Color.White.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

private fun fmt(ms: Long): String {
    val s = (ms / 1000).toInt()
    return String.format("%02d:%02d", s / 60, s % 60)
}
