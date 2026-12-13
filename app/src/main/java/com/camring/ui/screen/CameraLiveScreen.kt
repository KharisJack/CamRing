package com.camring.ui.screen

import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import com.camring.ui.component.Surface
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.camring.net.LivePlayer
import com.camring.ui.component.Glyphs
import com.camring.ui.component.LocalLayerIsTop
import com.camring.ui.component.RotaryHub
import com.camring.ui.component.rememberHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 拍摄档位。照片走 `cmd=1001`，视频走 `cmd=2001`。 */
enum class CaptureMode { PHOTO, VIDEO }

/**
 * 相机取景页。
 *
 * ## 画面从哪来
 *
 * 554 的 RTSP 流，`H.264 → MediaCodec → TextureView`（见 [LivePlayer]）。
 * 这里只负责把 Surface 递过去、把手势叠上去，不碰协议。
 *
 * ## 等比显示（v5.0 修的）
 *
 * 上一版 `TextureView` 直接 `fillMaxSize()`：466×466 的圆屏上，16:9 的流被
 * 横向拉宽 40%。能看见画面，但看构图、认字全废 —— 用户的原话是「强行拉伸
 * 撑满之后可读性太差了」。
 *
 * 现在按解码器吐出来的真实尺寸做信箱：宽拉满，高按比例算，上下留黑边。
 * 尺寸没出来之前先按 16:9 占位，不会先抖一下再变。
 *
 * ## 变焦
 *
 * 滑块和表冠都调 [onZoom]，画面在本地裁切放大。这台相机没有 WiFi 变焦命令（`3031` 菜单树、`3014` 状态表、
 * 官方命令目录、D9 Ultra 的 APK 四处都查过），所以倍率只在本地放大画面，
 * 指示器上会写清楚是哪一种，不让用户以为照片也跟着变了。
 */
@Composable
fun CameraLiveScreen(
    onClose: () -> Unit,
    onOpenGallery: () -> Unit,
    onCapture: () -> Unit,
    /** RTSP 状态（连接中 / 找到流 / 失败原因） */
    status: String = "",
    /** 分辨率 · 帧率 · 码率 */
    stats: String = "",
    /** 是否已经出画面 */
    streaming: Boolean = false,
    /** JPEG 流时的位图（H.264 走 Surface，这里为 null） */
    jpegFrame: ImageBitmap? = null,
    /** 视频宽高比（宽/高）；0 表示还不知道，按 16:9 占位 */
    aspect: Float = 16f / 9f,
    /** 变焦是否真的下发给了相机（false = 只是画面裁切） */
    zoomIsReal: Boolean = false,
    /** 变焦变化回调（1.0–8.0） */
    onZoom: (Float) -> Unit = {},
    /** 参数按钮是否可用：只有直连且相机交过菜单树才有意义 */
    onOpenParams: () -> Unit = {},
    /** 失败后重连。终端错误（流名全 404）不会再自己重试，得用户点一下 */
    onRetry: () -> Unit = {},
    /** 拍摄档位 */
    mode: CaptureMode = CaptureMode.PHOTO,
    onModeChange: (CaptureMode) -> Unit = {},
    /** 正在录像 */
    recording: Boolean = false,
    /** 已录秒数（相机 `2016` 报的，不是本地数出来的） */
    recSeconds: Int = 0,
    /** 相机正在忙的那一步：切模式 / 起录 / 停录。空串 = 不忙 */
    busy: String = "",
    /** 视频档下按快门：起录 / 停录 */
    onToggleRecord: () -> Unit = {},
) {
    var zoomTarget by remember { mutableFloatStateOf(1f) }
    var flash by remember { mutableFloatStateOf(0f) }
    var shotCount by remember { mutableIntStateOf(0) }
    var chrome by remember { mutableStateOf(true) }
    /** 点倍率指示器展开的变焦滑块。 */
    var sliderOpen by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()

    /** 变焦吸附档：指示器上点一下就到，不用拖准。 */
    val detents = listOf(1f, 2f, 4f, 8f)

    /**
     * @param notify 是否在跨档时震一下。滑块拖动要（手指没有别的反馈），
     *               表冠不要 —— 表冠每一格已经由 Activity 统一震过了。
     */
    fun applyZoom(z: Float, notify: Boolean = true) {
        var v = z.coerceIn(1f, 8f)
        for (d in detents) if (kotlin.math.abs(v - d) < 0.22f) v = d
        val old = zoomTarget
        zoomTarget = v
        // 每跨过 0.5 一档震一下，和表冠滚动的段落感一致
        if (notify && (old * 2).roundToInt() != (v * 2).roundToInt()) haptics.notch()
        onZoom(v)
    }

    // 表冠 = 变焦。这颗 ROM 的投递方向与相机直觉相反，取负号。
    // 一格 0.10×：从 1× 转到 2× 要十格，够细也不会转半天没反应。
    // 只有最上面那层吃表冠：侧滑时下层也被组合着，不能让它一起动
    val isTopLayer = LocalLayerIsTop.current
    LaunchedEffect(isTopLayer, Unit) {
        if (!isTopLayer) return@LaunchedEffect
        var last = RotaryHub.units
        snapshotFlow { RotaryHub.units }.collect { v ->
            val notches = RotaryHub.notches(last, v)
            last = v
            if (notches != 0f) applyZoom(zoomTarget - notches * 0.10f, notify = false)
        }
    }
    val zoom by animateFloatAsState(zoomTarget, spring(0.9f, 620f), label = "zoom")

    val scope = rememberCoroutineScope()
    val flashAlpha by animateFloatAsState(flash, tween(if (flash > 0f) 30 else 280), label = "flash")

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .pointerInput(Unit) { detectTapGestures(onTap = { chrome = !chrome }) }
    ) {
        // ── 取景画面：等比信箱，不拉伸 ─────────────────────────────
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // 横的流按宽度撑、竖的流按高度撑，两种都不越出圆屏
            val a = if (aspect > 0.1f) aspect else 16f / 9f
            Box(
                Modifier
                    .then(if (a >= 1f) Modifier.fillMaxWidth() else Modifier.fillMaxHeight())
                    .aspectRatio(a)
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                    }
                    .clipToBounds(),
            ) {
                // 只有真的开始连了才创建 TextureView。
                // 一是省掉没流时的图层开销，二是 Robolectric 画不了 TextureView，
                // 截图测试需要这一屏不带平台视图。
                if (streaming || status.isNotBlank()) {
                    LiveTexture(Modifier.fillMaxSize())
                }

                // JPEG 流（少数固件）没有 Surface，用位图叠上来
                if (jpegFrame != null) {
                    Image(
                        bitmap = jpegFrame,
                        contentDescription = "取景",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            if (!streaming) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 36.dp),
                    ) {
                        Text(
                            text = if (status.isBlank()) "正在打开取景…" else status,
                            color = Color.White.copy(alpha = 0.88f),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "RTSP · 554",
                            color = Color.White.copy(alpha = 0.30f),
                            fontSize = 9.sp,
                        )
                        // 终态失败后不再自动重连，留一个明确入口
                        if (status.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                onClick = {
                                    haptics.tick()
                                    onRetry()
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White.copy(alpha = 0.12f),
                            ) {
                                Text(
                                    text = "再试一次",
                                    color = Color.White.copy(alpha = 0.85f),
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 三分构图网格 + 中心十字
        Canvas(Modifier.fillMaxSize()) {
            val c = Color.White.copy(alpha = 0.07f)
            for (i in 1..2) {
                val x = size.width * i / 3f
                val y = size.height * i / 3f
                drawLine(c, Offset(x, 0f), Offset(x, size.height), 1f)
                drawLine(c, Offset(0f, y), Offset(size.width, y), 1f)
            }
            val cx = size.width / 2f
            val cy = size.height / 2f
            val arm = 9.dp.toPx()
            drawLine(Color.White.copy(alpha = 0.22f), Offset(cx - arm, cy), Offset(cx + arm, cy), 1.4f)
            drawLine(Color.White.copy(alpha = 0.22f), Offset(cx, cy - arm), Offset(cx, cy + arm), 1.4f)
        }

        // ── 顶部：关闭 / 倍率 / 码流信息 ───────────────────────────
        AnimatedVisibility(
            visible = chrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Column(
                modifier = Modifier
                    .padding(top = 26.dp, start = 26.dp, end = 26.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 三段式：左关闭 / 中档位 / 右倍率。
                //
                // 不能用 SpaceBetween —— 左右两块的宽度不一样（34dp 圆钮 vs
                // 40dp 倍率胶囊），中间那块会被「剩余空间的中心」带偏，
                // 看着就是整体偏左。改成 Box + 三个锚点，中轴永远是屏幕中轴。
                Box(Modifier.fillMaxWidth()) {
                    CircleIconButton(
                        onClick = onClose,
                        modifier = Modifier.align(Alignment.CenterStart),
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "关闭取景",
                            tint = Color.White,
                            modifier = Modifier.size(17.dp),
                        )
                    }

                    // 档位放顶部：底部一列已经有快门、相册、参数三样，
                    // 再塞一个分段控件会顶到画面中间去（圆屏上尤其难看）。
                    // 下面那行是**画幅**：切档切成功没有，看它比看画面快
                    // （拍照 4:3、录像 16:9，相机自己会把取景流换掉）。
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        ModeSwitch(mode = mode, enabled = !recording && busy.isBlank()) {
                            haptics.confirm()
                            onModeChange(it)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = ratioLabel(aspect),
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 8.sp,
                        )
                    }

                    // 倍率指示器：点一下展开右侧滑块（1×–8×）。
                    // 这台相机没有 WiFi 变焦命令，倍率只做画面裁切 —— 滑块底下
                    // 直接写「画面」，不假装是镜头在动。
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.Black.copy(alpha = 0.38f))
                            .clickable {
                                haptics.tick()
                                sliderOpen = !sliderOpen
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "${(zoomTarget * 10).roundToInt() / 10f}×",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.92f),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                if (stats.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(7.dp),
                        color = Color.Black.copy(alpha = 0.35f),
                    ) {
                        Text(
                            text = stats,
                            color = Color.White.copy(alpha = 0.70f),
                            fontSize = 8.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }

        // ── 录像中：顶部红点 + 计时 ─────────────────────────────────
        AnimatedVisibility(
            visible = recording,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                modifier = Modifier.padding(top = 76.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Canvas(Modifier.size(7.dp)) { drawCircle(Color(0xFFE4483C)) }
                Text(
                    text = formatDuration(recSeconds),
                    color = Color.White,
                    fontSize = 11.sp,
                )
            }
        }

        // ── 相机正在忙：切档 / 起录 / 停录 ─────────────────────────
        //
        // 这一段是 v5.1 最难受的地方：拨到「录像」之后要等相机重建管线
        // （真机 4–6 秒），这段时间里画面还是旧画幅、快门按下去也没反应，
        // 看起来就是「点了没用」。现在明确告诉用户在等什么。
        AnimatedVisibility(
            visible = busy.isNotBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            BusyPill(busy, Modifier.padding(bottom = 104.dp))
        }

        // ── 底部：档位 / 相册 / 快门 / 参数 ─────────────────────────
        AnimatedVisibility(
            visible = chrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier.padding(bottom = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Surface(
                        onClick = {
                            haptics.tick()
                            onOpenGallery()
                        },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.10f),
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Glyphs.Image,
                                contentDescription = "打开相册",
                                tint = Color.White.copy(alpha = 0.75f),
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }

                    Spacer(Modifier.width(30.dp))

                    ShutterButton(recording = recording, mode = mode, enabled = busy.isBlank()) {
                        if (mode == CaptureMode.VIDEO) {
                            onToggleRecord()
                        } else {
                            scope.launch {
                                flash = 0.92f
                                shotCount += 1
                                onCapture()
                                delay(70)
                                flash = 0f
                            }
                        }
                    }

                    Spacer(Modifier.width(30.dp))

                    Surface(
                        onClick = {
                            haptics.tick()
                            onOpenParams()
                        },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.10f),
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Glyphs.Sliders,
                                contentDescription = "拍摄参数",
                                tint = Color.White.copy(alpha = 0.75f),
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))

                Text(
                    text = when {
                        recording -> "点快门停止 · 表冠变焦"
                        mode == CaptureMode.VIDEO -> "点快门开始录像 · 表冠变焦"
                        shotCount > 0 -> "已拍 $shotCount 张"
                        else -> "点倍率调焦 · 表冠微调"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.42f),
                )
            }
        }

        // ── 变焦滑块（点倍率指示器展开） ─────────────────────────
        AnimatedVisibility(
            visible = sliderOpen && chrome,
            enter = fadeIn(tween(140)),
            exit = fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            ZoomSlider(
                zoom = zoomTarget,
                detents = detents,
                real = zoomIsReal,
                onChange = { applyZoom(it) },
            )
        }

        if (flashAlpha > 0.01f) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = flashAlpha }) {
                Canvas(Modifier.fillMaxSize()) { drawRect(Color.White) }
            }
        }
    }
}

/** 照片 / 视频 两档切换。胶囊分段控件，符合 Wear 的 32dp 触控高度。 */
@Composable
private fun ModeSwitch(mode: CaptureMode, enabled: Boolean, onChange: (CaptureMode) -> Unit) {
    Surface(
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.38f),
    ) {
        Row(Modifier.padding(3.dp)) {
            for (m in CaptureMode.entries) {
                val on = m == mode
                Surface(
                    onClick = { if (enabled && !on) onChange(m) },
                    shape = CircleShape,
                    color = if (on) Color.White.copy(alpha = 0.92f) else Color.Transparent,
                    // 两段等宽：否则「拍照」两个字加上内边距和「录像」不一样宽，
                    // 选中态一换，整个控件的中心就左右跳一下
                    modifier = Modifier.width(44.dp),
                ) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (m == CaptureMode.PHOTO) "拍照" else "录像",
                            color = if (on) Color.Black else Color.White.copy(alpha = 0.7f),
                            fontSize = 9.sp,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

private fun formatDuration(sec: Int): String {
    val m = sec / 60
    val s = sec % 60
    return "%02d:%02d".format(m, s)
}

/**
 * 画幅标签：`4:3` / `16:9` / `1:1`。
 *
 * 取景流的比例就是相机当前的画幅 —— 拍照档是 4:3，录像档是 16:9。
 * 切档之后这一行会跟着变，比盯着画面猜「到底切过去没有」靠谱。
 */
private fun ratioLabel(aspect: Float): String {
    if (aspect <= 0.1f) return ""
    val known = listOf(4f / 3f to "4:3", 16f / 9f to "16:9", 1f to "1:1", 3f / 2f to "3:2")
    for ((v, label) in known) if (kotlin.math.abs(aspect - v) < 0.08f) return label
    return "%.2f:1".format(aspect)
}

/**
 * 把 TextureView 的 Surface 交给 [LivePlayer]。
 *
 * 生命周期必须严格对应：`surfaceDestroyed` 里立刻置空，否则解码器会往一块
 * 已经销毁的纹理上写，表现是 `IllegalStateException` 且画面永久黑掉。
 */
@Composable
private fun LiveTexture(modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        texture: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        LivePlayer.setSurface(Surface(texture))
                    }

                    override fun onSurfaceTextureSizeChanged(
                        texture: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) = Unit

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        LivePlayer.setSurface(null)
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
    )
}

@Composable
private fun CircleIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val haptics = rememberHaptics()
    Surface(
        onClick = {
            haptics.tick()
            onClick()
        },
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.38f),
        modifier = modifier.size(34.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

/**
 * 「相机正在忙」的胶囊：一个小转圈 + 一句人话。
 *
 * 转圈不是装饰 —— 相机的这三步（切档、起录、停录）各要 1–6 秒，
 * 期间画面不动是正常的。没有这个，用户只会觉得按钮坏了。
 */
@Composable
private fun BusyPill(text: String, modifier: Modifier = Modifier) {
    val spin = rememberInfiniteTransition(label = "busy")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(animation = tween(900, easing = LinearEasing)),
        label = "angle",
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color.Black.copy(alpha = 0.55f),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Canvas(Modifier.size(11.dp).graphicsLayer { rotationZ = angle }) {
                drawArc(
                    color = Color.White.copy(alpha = 0.9f),
                    startAngle = -90f,
                    sweepAngle = 250f,
                    useCenter = false,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 1.6.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    ),
                )
            }
            Text(
                text = text,
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 10.sp,
                maxLines = 1,
            )
        }
    }
}

/**
 * 变焦滑块（1.0–8.0）。
 *
 * 竖向、贴右缘、半透明 —— 取景画面中间不能被一大块面板挡住。
 * 交互三层：拖动连续变焦、点刻度直接跳到 1×/2×/4×/8×、表冠随时可用。
 *
 * `real = false` 时底部写「画面」而不是「相机」，明确告诉用户这只是放大画面。
 */
@Composable
private fun ZoomSlider(
    zoom: Float,
    detents: List<Float>,
    real: Boolean,
    onChange: (Float) -> Unit,
) {
    Box(
        Modifier
            .padding(end = 8.dp)
            .width(42.dp)
            .height(230.dp)
            .clip(RoundedCornerShape(21.dp))
            .background(Color.Black.copy(alpha = 0.45f))
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { off ->
                        val frac = 1f - (off.y / size.height.toFloat()).coerceIn(0f, 1f)
                        onChange(1f + frac * 7f)
                    },
                )
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, _ ->
                    change.consume()
                    val frac = 1f - (change.position.y / size.height.toFloat()).coerceIn(0f, 1f)
                    onChange(1f + frac * 7f)
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val top = 18.dp.toPx()
            val bottom = size.height - 18.dp.toPx()
            val frac = ((zoom - 1f) / 7f).coerceIn(0f, 1f)
            val ty = bottom - (bottom - top) * frac
            drawLine(
                Color.White.copy(alpha = 0.18f),
                Offset(cx, top), Offset(cx, bottom),
                strokeWidth = 3.dp.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
            drawLine(
                Color.White,
                Offset(cx, ty), Offset(cx, bottom),
                strokeWidth = 3.dp.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
            for (d in detents) {
                val y = bottom - (bottom - top) * ((d - 1f) / 7f)
                drawLine(
                    Color.White.copy(alpha = if (kotlin.math.abs(zoom - d) < 0.01f) 0.95f else 0.4f),
                    Offset(cx - 7.dp.toPx(), y), Offset(cx + 7.dp.toPx(), y),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }
            drawCircle(Color.White, radius = 7.dp.toPx(), center = Offset(cx, ty))
        }

        Text(
            text = "${(zoom * 10).roundToInt() / 10f}×",
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 10.sp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 2.dp),
        )

        Text(
            text = if (real) "相机" else "画面",
            color = Color.White.copy(alpha = if (real) 0.55f else 0.42f),
            fontSize = 8.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 3.dp),
        )
    }
}

/**
 * 快门。
 *
 * 照片档：外圈白环 + 内部实心圆，按下时内圆缩到 0.86。
 * 视频档：内圆换红色；录制中变成圆角方块（停止），这是全平台一致的录像语义。
 */
@Composable
private fun ShutterButton(
    recording: Boolean,
    mode: CaptureMode,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val inner by animateFloatAsState(if (pressed) 0.86f else 1f, spring(0.6f, 900f), label = "shutter")
    val corner by animateFloatAsState(if (recording) 8f else 23f, spring(0.7f, 700f), label = "corner")
    val alpha by animateFloatAsState(if (enabled) 1f else 0.42f, label = "shutterAlpha")
    val tint = if (mode == CaptureMode.VIDEO) Color(0xFFE4483C) else Color.White

    Box(
        modifier = Modifier
            .size(58.dp)
            .graphicsLayer { this.alpha = alpha }
            .clip(CircleShape)
            .pointerInput(mode, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        haptics.confirm()
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { onClick() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                Color.White.copy(alpha = 0.92f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5.dp.toPx()),
            )
        }
        Canvas(Modifier.size(if (recording) 24.dp else 46.dp).graphicsLayer { scaleX = inner; scaleY = inner }) {
            drawRoundRect(
                color = tint,
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(corner.dp.toPx()),
            )
        }
    }
}
