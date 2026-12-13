package com.camring.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import com.camring.ui.component.Surface
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.camring.data.CameraFile
import com.camring.data.MediaExport
import com.camring.net.CameraSession
import com.camring.ui.component.Glyphs
import com.camring.ui.component.ZoomableImage
import com.camring.ui.component.rememberHaptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 相机相册里的「点开看看」。
 *
 * ## 一进来只取缩略图
 *
 * 之前点开一张照片 = 立刻 `download` 原图。典型的直出图 1.5–4.4 MB，
 * 走相机热点要十几二十秒，而那一步用户只是**想看一眼**：
 * 「这张糊没糊、构图对不对」。为了看一眼拖几 MB 下来，既慢又占空间。
 *
 * 现在两段式：
 * 1. 进来先取 `cmd=4001` 缩略图（几 KB），一两百毫秒就能看清构图；
 * 2. 底部按钮「查看原图」才真正下载 —— 想放大看细节、想存下来，才付这个代价。
 *
 * 视频不走这条路（它必须完整下载才能播），但也先拿缩略图当封面，
 * 下载过程中不至于是一片黑。
 */
@Composable
fun CameraPreviewScreen(
    file: CameraFile,
    onBack: () -> Unit,
    /** 视频下完之后交给播放器 */
    onPlayVideo: (String) -> Unit,
    onSaved: (String) -> Unit = {},
) {
    val haptics = rememberHaptics()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current

    /** 小图：几百毫秒就有，先给用户看清楚是什么。 */
    var thumb by remember { mutableStateOf<ImageBitmap?>(null) }
    /** 原图：只有用户主动要才下。 */
    var full by remember { mutableStateOf<ImageBitmap?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }
    var localFile by remember { mutableStateOf<File?>(null) }

    /** 下原图并解码到 [full]。视频走同一条下载，但下完直接播。 */
    suspend fun fetchFull() {
        if (downloading) return
        downloading = true
        progress = 0f
        error = null
        val dest = CameraSession.previewFile(file.name)
        if (dest == null) {
            error = "没有可用的缓存目录"
            downloading = false
            return
        }
        if (!(dest.exists() && dest.length() > 1000)) {
            val ok = CameraSession.download(file.downloadUrl, dest) { progress = it }
            if (!ok) {
                error = "下载失败，相机没响应"
                downloading = false
                return
            }
        }
        localFile = dest
        if (file.isVideo) {
            downloading = false
            onPlayVideo(dest.absolutePath)
            return
        }
        val bmp = withContext(Dispatchers.IO) { decodeForScreen(dest) }
        downloading = false
        if (bmp == null) error = "这张图解不开" else full = bmp.asImageBitmap()
    }

    LaunchedEffect(file.name) {
        // 1) 缩略图：几乎必到，先有个画面
        thumb = withContext(Dispatchers.IO) {
            CameraSession.previewThumb(file)
        }?.asImageBitmap()

        // 2) 视频不下载就没法播，只能在这一步就走原图
        if (file.isVideo) fetchFull()
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val shown = full ?: thumb
        if (shown != null) {
            ZoomableImage(
                bitmap = shown,
                modifier = Modifier.fillMaxSize(),
                onTap = {},
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 36.dp),
                ) {
                    if (error == null) {
                        RingProgress(progress)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = if (file.isVideo) "正在取回 ${file.name}" else "正在取预览…",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 10.sp,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            text = error!!,
                            color = Color.White.copy(alpha = 0.88f),
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }

        // 顶部：文件名 + 一个「预览」标记。返回不在这里 —— 右滑退出（Wear 规范），
        // 圆屏左上角放不下一个既好点又不压弧线的箭头。
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 34.dp, start = 30.dp, end = 30.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = file.name.substringBeforeLast('.'),
                color = Color.White.copy(alpha = 0.8f),
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (full == null && thumb != null) {
                Spacer(Modifier.size(6.dp))
                Box(
                    Modifier
                        .background(Color.White.copy(alpha = 0.16f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text("预览", color = Color.White.copy(alpha = 0.8f), fontSize = 8.sp)
                }
            }
        }

        // 底部按钮：
        //   还没下原图 → 「查看原图」
        //   下完了     → 「保存到手表」
        //   存过了     → 「已存到手表相册」
        AnimatedVisibility(
            visible = shown != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val label = when {
                saved -> "已存到手表相册"
                full != null -> "保存到手表"
                file.isVideo -> "播放视频（${file.sizeText}）"
                else -> "查看原图 · ${file.sizeText}"
            }
            Surface(
                onClick = {
                    if (saved) return@Surface
                    haptics.confirm()
                    if (full == null) {
                        // 还没原图：这一下才真的开始下
                        scope.launch { fetchFull() }
                    } else {
                        val f = localFile ?: return@Surface
                        scope.launch(Dispatchers.IO) {
                            val uri = MediaExport.exportAuto(ctx, f)
                            withContext(Dispatchers.Main) {
                                saved = uri != null
                                if (uri != null) onSaved(f.name)
                            }
                        }
                    }
                },
                shape = RoundedCornerShape(20.dp),
                color = when {
                    saved -> MaterialTheme.colorScheme.primary
                    full != null -> MaterialTheme.colorScheme.primary
                    else -> Color.White.copy(alpha = 0.18f)
                },
                modifier = Modifier.padding(bottom = 20.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                ) {
                    if (!saved) {
                        Icon(
                            imageVector = if (full == null) Glyphs.Download else Glyphs.Download,
                            contentDescription = null,
                            tint = if (full != null) MaterialTheme.colorScheme.onPrimary else Color.White,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Text(
                        text = if (downloading) "${(progress * 100).toInt()}%" else label,
                        color = if (full != null || saved) MaterialTheme.colorScheme.onPrimary else Color.White,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

/** 按屏幕 2 倍采样解码。原图 4000×3000 直接读会 OOM。 */
private fun decodeForScreen(f: File): android.graphics.Bitmap? = runCatching {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(f.absolutePath, bounds)
    if (bounds.outWidth <= 0) return@runCatching null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= 1400) sample *= 2
    android.graphics.BitmapFactory.decodeFile(
        f.absolutePath,
        android.graphics.BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        },
    )
}.getOrNull()

/** 圆形进度条（下载百分比）。手写 Canvas，省一个依赖。 */
@Composable
private fun RingProgress(progress: Float) {
    Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2f - 3.dp.toPx()
            drawCircle(
                Color.White.copy(alpha = 0.16f),
                radius = r,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.dp.toPx()),
            )
            drawArc(
                color = Color.White,
                startAngle = -90f,
                sweepAngle = 360f * progress.coerceIn(0f, 1f),
                useCenter = false,
                topLeft = Offset(center.x - r, center.y - r),
                size = androidx.compose.ui.geometry.Size(r * 2, r * 2),
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = 3.dp.toPx(),
                    cap = StrokeCap.Round,
                ),
            )
        }
        Text(
            text = "${(progress * 100).toInt()}%",
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 10.sp,
        )
    }
}
