package com.camring.ui.screen

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import com.camring.ui.component.EdgeScrollIndicator
import com.camring.ui.component.Surface
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.camring.data.ParamMeta
import com.camring.net.CameraSession
import com.camring.ui.component.RotaryListEffect
import com.camring.ui.component.rememberHaptics
import kotlinx.coroutines.launch

/**
 * 拍摄参数页。
 *
 * ## 参数项目录来自相机，不是手写的
 *
 * `cmd=3031` 交出菜单树（哪些参数、每个有哪些取值、每个取值的 Index），
 * `cmd=3014` 交出当前值表（每个参数现在落在哪个 Index）。两者用 `<Cmd>` 做
 * join，就是这一页的完整数据源。换一台 Novatek 相机，这一页会自动长出
 * 那台的参数。
 *
 * ## 这一版（5.3）改的两件事
 *
 * 1. **参数跟着档位变**。相机把拍照和录像两套参数一起交出来
 *    （`5996–6000` 是 `9985–9990` 的录像版），以前被当成「别名」剔掉了，
 *    于是录像档下看到的还是那一页照片参数。现在按 `ParamScope` 过滤：
 *    录像档只显示录像版 + 通用项，页头也写明「这些只影响录像」。
 * 2. **排版按 Wear 的规范重做**：Chip 行（44dp 高、全圆角、左侧色点标分组）、
 *    右侧滚动位置指示器、圆屏上下留白、边缘按曲率缩放，表冠每格都有一记轻震。
 */
@Composable
fun ParamScreen(
    onBack: () -> Unit,
    /** 截图测试用：不碰真相机，直接喂一份假表看排版 */
    preview: List<CameraSession.CameraParam>? = null,
    /** 截图测试用：强制显示录像档 */
    previewMode: Int? = null,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val live by CameraSession.params.collectAsState()
    val params = preview ?: live
    val busy by CameraSession.paramBusy.collectAsState()
    val modeState by CameraSession.captureMode.collectAsState()
    val mode = previewMode ?: modeState
    val videoMode = mode == 1

    /** 非空时进入二级：该项的可选值列表。 */
    var open: CameraSession.CameraParam? by remember { mutableStateOf(null) }

    LaunchedEffect(Unit) {
        if (preview == null && params.isEmpty()) CameraSession.loadParams()
    }

    if (params.isEmpty()) {
        Column(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 顶部给表盘时钟留足 96dp —— 圆屏上沿被裁的教训吃过一次
            Spacer(Modifier.height(104.dp))
            Text(
                text = "还没有拿到参数",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "连接相机后自动读取\n参数清单与当前值",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                lineHeight = 17.sp,
            )
            Spacer(Modifier.height(20.dp))
            Surface(
                onClick = {
                    haptics.tick()
                    scope.launch { CameraSession.loadParams() }
                },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = if (busy) "读取中…" else "重新读取",
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }
        return
    }

    val sel = open
    if (sel != null) {
        OptionList(
            param = sel,
            busy = busy,
            onBack = { open = null },
            onPick = { index ->
                scope.launch {
                    val applied = CameraSession.setParam(sel.cmd, index)
                    // 用回读后的值刷新整表，而不是本地乐观更新 ——
                    // 相机没吃下去的话，乐观更新会让 UI 显示一个假的成功。
                    CameraSession.loadParams()
                    open = CameraSession.params.value.firstOrNull { it.cmd == sel.cmd }
                    if (applied < 0) haptics.confirm() else haptics.notch()
                }
            },
        )
        return
    }

    // ── 按档位过滤 ───────────────────────────────────────────────
    // 录像档：只留 VIDEO + BOTH；拍照档：只留 PHOTO + BOTH。
    // 两套同名参数（白平衡 / 滤镜 / 锐度 / ISO / 曝光）在各自档位下只出现一次。
    val shown = CameraSession.visibleParams(params, videoMode)

    val listState = rememberLazyListState()
    RotaryListEffect(listState)

    // 分组表头：组名 + 该组项数
    val grouped = ParamMeta.Group.entries.mapNotNull { g ->
        val list = shown.filter { it.group == g }
        if (list.isEmpty()) null else g to list
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.height(28.dp))

            // ── 页头 ──
            //
            // 没有返回钮：Wear 的导航是「右滑退出」，滑动时背后浮出圆形遮罩。
            // 在圆屏上，左上角那个小箭头既占地方又和弧线打架 —— 规范里
            // 二级页的退出点就是手势本身，不是按钮。
            //
            // 档位徽标放在标题行右侧而不是单独一行：233dp 高的圆屏上，
            // 每省一行就多看得见一个参数。
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 22.dp),
                // 顶部对齐而不是居中：右边是一列（标题 + 副标题），
                // 居中的话徽标会落在两行中间 —— 看上去既不贴标题也不贴副标题。
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "拍摄参数",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "${shown.size} 项 · 取自相机",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // ── 档位徽标：一眼看清「现在这一页管的是哪一档」──
                ModeBadge(videoMode = videoMode)
            }

            Spacer(Modifier.height(6.dp))

            Box(Modifier.fillMaxWidth().weight(1f)) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 22.dp, end = 26.dp, bottom = 78.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    grouped.forEach { (group, list) ->
                        item(key = "h-${group.name}") {
                            Row(
                                Modifier.padding(start = 4.dp, top = 7.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = group.title,
                                    fontSize = 9.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "${list.size}",
                                    fontSize = 9.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                )
                            }
                        }
                        itemsIndexed(list, key = { _, it -> "p-${it.cmd}" }) { _, p ->
                            ParamChip(
                                param = p,
                                busy = busy,
                                onOpen = {
                                    haptics.tick()
                                    open = p
                                },
                                onToggle = {
                                    haptics.notch()
                                    scope.launch {
                                        val applied = CameraSession.setParam(p.cmd, p.nextIndex())
                                        CameraSession.loadParams()
                                        if (applied < 0) haptics.confirm()
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        // 贴着圆边的那道弧。
        // 必须挂在**整屏**的 Box 上：Canvas 的圆心 = 自己尺寸的中心，
        // 塞进下半屏那个 Box 里，圆心跟着下移，弧就会横着切过卡片。
        EdgeScrollIndicator(state = listState, modifier = Modifier.fillMaxSize())
    }
}

/** 「拍照档 / 录像档」徽标。两档参数不同，这个标不能省。 */
@Composable
private fun ModeBadge(videoMode: Boolean) {
    val tint = if (videoMode) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Row(
        Modifier
            .background(tint.copy(alpha = 0.16f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(5.dp).background(tint, CircleShape))
        Spacer(Modifier.width(4.dp))
        Text(
            text = if (videoMode) "录像" else "拍照",
            fontSize = 9.sp,
            color = tint,
        )
    }
}

/**
 * 一行参数（Wear 的 Chip 形态）。
 *
 * 左边缘那道 2dp 的竖条是分组色：画质/色彩/拍摄/机身各一色，
 * 一屏七八行时比读小标题快得多。右侧是当前值或开关胶囊。
 */
@Composable
private fun ParamChip(
    param: CameraSession.CameraParam,
    busy: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
) {
    val dead = param.unsupported
    val accent = groupColor(param.group)
    Surface(
        onClick = { if (!dead && !busy) if (param.toggle) onToggle() else onOpen() },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        enabled = !dead,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 13.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .width(2.dp)
                    .height(15.dp)
                    .background(
                        if (dead) MaterialTheme.colorScheme.outline.copy(alpha = 0.4f) else accent,
                        CircleShape,
                    ),
            )
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = param.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (dead) {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (dead) {
                    Text(
                        text = "相机不接受此项",
                        fontSize = 8.sp,
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.8f),
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            if (param.toggle) {
                TogglePill(on = param.current > 0)
            } else {
                Text(
                    text = if (busy) "…" else param.currentText,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (param.hasValue) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 分组色：和列表左侧竖条、当前值文字同色，一页里形成四段视觉节奏。 */
@Composable
private fun groupColor(group: ParamMeta.Group): Color = when (group) {
    ParamMeta.Group.IMAGE -> Color(0xFF8AB4F8)
    ParamMeta.Group.COLOR -> Color(0xFFF2A6C2)
    ParamMeta.Group.SHOOT -> Color(0xFF9CE0B0)
    ParamMeta.Group.BODY -> Color(0xFFC8B8F0)
}

@Composable
private fun TogglePill(on: Boolean) {
    Surface(
        shape = CircleShape,
        color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Box(
            Modifier
                .width(34.dp)
                .height(18.dp)
                .padding(2.dp),
        ) {
            Box(
                Modifier
                    .align(if (on) Alignment.CenterEnd else Alignment.CenterStart)
                    .size(14.dp)
                    .background(
                        if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        CircleShape,
                    ),
            )
        }
    }
}

/**
 * 某一项的全部取值。
 *
 * 30 项的滤镜在这种列表里比转轮好用：一屏能看五个，手指直接点；
 * 表冠在这里是翻列表，不是改变值 —— 避免「翻着翻着就改了参数」。
 */
@Composable
private fun OptionList(
    param: CameraSession.CameraParam,
    busy: Boolean,
    onBack: () -> Unit,
    onPick: (Int) -> Unit,
) {
    val listState = rememberLazyListState()
    val haptics = rememberHaptics()
    RotaryListEffect(listState)

    LaunchedEffect(param.cmd) {
        // 进来就把当前值滚到视野里。滤镜有 30 项，当前值排在第 17 位时
        // 不滚的话用户得翻很久才知道现在选的是什么。
        val at = param.options.indexOfFirst { it.index == param.current }
        if (at > 2) listState.scrollToItem(at)
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Spacer(Modifier.height(30.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 22.dp, end = 26.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = {
                    haptics.tick()
                    onBack()
                },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.size(30.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = param.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        busy -> "写入中…"
                        param.hint.isNotBlank() -> param.hint
                        else -> "${param.options.size} 个可选值"
                    },
                    fontSize = 8.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    lineHeight = 11.sp,
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        Box(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 22.dp, end = 26.dp, bottom = 78.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                itemsIndexed(param.options, key = { _, o -> o.index }) { _, o ->
                    val on = o.index == param.current
                    Surface(
                        onClick = {
                            if (on || busy) {
                                haptics.tick()
                            } else {
                                onPick(o.index)
                            }
                        },
                        shape = CircleShape,
                        color = if (on) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = o.text,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (on) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            // Index 一并显示：它跟行号不是一回事（WB 就没有 1），
                            // 真要对照日志和相机屏幕时这个数字才是准的。
                            Text(
                                text = "#${o.index}",
                                fontSize = 8.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                            )
                            if (on) {
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    Icons.Filled.Check,
                                    contentDescription = "当前值",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }
                    }
                }
            }

        }
    }

        // 同上：挂在整屏那一层
        EdgeScrollIndicator(state = listState, modifier = Modifier.fillMaxSize())
    }
}
