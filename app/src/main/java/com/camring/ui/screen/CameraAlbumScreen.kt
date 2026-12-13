package com.camring.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import com.camring.ui.component.EdgeScrollIndicator
import com.camring.ui.component.Surface
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.camring.data.CameraFile
import com.camring.data.FileFilter
import com.camring.ui.component.CamThumb
import com.camring.ui.component.EmptyState
import com.camring.ui.component.Glyphs
import com.camring.ui.component.Haptics
import com.camring.ui.component.LiveBadge
import com.camring.ui.component.RotaryListEffect
import com.camring.net.CameraSession
import com.camring.ui.component.circularTransform
import com.camring.ui.component.rememberHaptics

/** 预取几行：滚轮一格一格转，下一屏的图先排队取好。 */
private const val PREFETCH_ROWS = 6

/** 相机相册的两种看法：一行一张 / 九宫格。 */
enum class AlbumLayout(val label: String) {
    LIST("列表"),
    GRID("网格"),
}

/**
 * 相机端相册（L1）。
 *
 * ## 两种排布，同一套数据
 *
 * 一行一张适合看文件名和大小；网格适合「扫一眼找那张」。466×466 的圆屏上
 * 两列最合适：每格约 90dp，缩略图 160×120 放大到 180px 仍然清楚，
 * 三列就只剩 60dp，缩略图糊成马赛克了。列宽不写死 —— 用 [GridCells.Fixed] 之外的
 * 自适应会让 466 屏只排下一列，所以这里固定两列、留白按屏宽走。
 *
 * 圆屏上下两端会被圆弧切掉，所以两种排布都挂了「越靠边越小越淡」
 * （[circularTransform]），网格按竖直距离缩，列表按行心缩。
 *
 * ## 缩略图
 *
 * 每格是相机 `cmd=4001` 出的小图（[CamThumb]），加载失败退回类型色块。
 * 不用原图顶 —— 一张 1.5–4MB 的原图在手表上解一次一秒以上，滚起来直接卡死。
 * 请求在 [com.camring.net.CameraSession] 里串行排队，相机是单线程的。
 *
 * ## 多选
 *
 * 长按任意一格进入多选（长按震动确认），之后点按即勾选/取消（每下 tick 震动），
 * 底部浮出「下载 n 张」。两种排布共用同一份选中集合，切换排布不会丢选择。
 */
@Composable
fun CameraAlbumScreen(
    files: List<CameraFile>,
    loading: Boolean,
    filter: FileFilter,
    onFilter: (FileFilter) -> Unit,
    onPick: (CameraFile) -> Unit,
    /** 列表 / 网格。状态在 App 层，切页回来还记得。 */
    layout: AlbumLayout = AlbumLayout.LIST,
    onLayoutChange: (AlbumLayout) -> Unit = {},
    /** 多选模式是否开启。状态在 App 层：进传输页后要退出，得由外面改。 */
    selectionMode: Boolean = false,
    /** 已勾选的文件名集合。 */
    selected: Set<String> = emptySet(),
    onToggleSelect: (CameraFile) -> Unit = {},
    /** 长按一行：进入多选并勾上这一行。 */
    onEnterSelection: (CameraFile) -> Unit = {},
    onExitSelection: () -> Unit = {},
    onDownloadSelected: () -> Unit = {},
    /** 删除相机上的文件（不可逆，调用方要负责二次确认）。 */
    onDeleteSelected: () -> Unit = {},
    onReload: () -> Unit = {},
) {
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    // 两种排布各喂各的状态：合并成一个 `ScrollableState` 会丢掉「一项多高」
    // 的信息，滚起来就退回固定 dp 的老手感（转一格飞两行）。
    when (layout) {
        AlbumLayout.LIST -> RotaryListEffect(listState)
        AlbumLayout.GRID -> RotaryListEffect(gridState)
    }
    val haptics = rememberHaptics()

    val shown = files.filter { filter.match(it) }
    val selectedFiles = shown.filter { it.name in selected }

    /*
     * 把「我现在看的是第几张」持续告诉会话，缩略图才会按远近排队。
     *
     * 之前是纯列表顺序：从第 1 行划到第 200 行，队列里还压着 60–200 那批，
     * 于是明明停在 200，屏幕上还在慢吞吞地补 120 的图 —— 用户说的「机械地
     * 一个个传」就是这个。现在中心点每动一次就更新，离中心近的先取。
     *
     * 顺带预取下一屏（+6 行）：滚轮一格一格转，下一行到屏幕时图已经在缓存里。
     */
    LaunchedEffect(listState, gridState, layout, shown) {
        snapshotFlow {
            when (layout) {
                AlbumLayout.LIST -> {
                    val info = listState.layoutInfo
                    val first = info.visibleItemsInfo.firstOrNull()
                    val last = info.visibleItemsInfo.lastOrNull()
                    if (info.visibleItemsInfo.isEmpty()) -1 to -1
                    else (first?.index ?: 0) to (last?.index ?: 0)
                }
                AlbumLayout.GRID -> {
                    val info = gridState.layoutInfo
                    val first = info.visibleItemsInfo.firstOrNull()
                    val last = info.visibleItemsInfo.lastOrNull()
                    if (info.visibleItemsInfo.isEmpty()) -1 to -1
                    else (first?.index ?: 0) to (last?.index ?: 0)
                }
            }
        }.collect { (first, last) ->
            if (first >= 0) {
                val center = (first + last) / 2
                CameraSession.thumbFocus(center)
                // 下一屏预取：只交给会话排队，不阻塞任何东西
                for (i in (last + 1)..(last + PREFETCH_ROWS)) {
                    shown.getOrNull(i)?.let { CameraSession.prefetchThumb(it.thumbUrls, i) }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // 网格模式把顶部空间还给它自己：圆屏 233dp 高，上面每多留 8dp，
            // 下面就可能少一行照片。
            Spacer(Modifier.height(if (layout == AlbumLayout.GRID) 40.dp else 32.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // 网格模式这一行要装三样东西（切列表 / 筛选 / 刷新），
                    // 左右留白收到 16dp 才排得开
                    .padding(
                        // 网格模式这一行装在圆的最上缘附近，圆在那儿只剩
                        // 不到 190dp 宽 —— 留白收到 20dp 仍然要把三样东西缩小才排得开
                        horizontal = if (layout == AlbumLayout.GRID) 20.dp else 26.dp,
                        vertical = 4.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (selectionMode) {
                    Surface(
                        onClick = {
                            haptics.tick()
                            onExitSelection()
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "退出多选",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(5.dp)
                                .size(16.dp),
                        )
                    }
                    Text(
                        text = "已选 ${selectedFiles.size}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Surface(
                        onClick = {
                            haptics.tick()
                            // 已全选 → 一键清空；否则全选本筛选下的
                            val all = selectedFiles.size == shown.size && shown.isNotEmpty()
                            shown.forEach { f ->
                                if (all == (f.name in selected)) onToggleSelect(f)
                            }
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Text(
                            text = if (selectedFiles.size == shown.size && shown.isNotEmpty()) "清除" else "全选",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                } else if (layout == AlbumLayout.GRID) {
                    // 网格模式：把「切列表 / 筛选 / 刷新」压进同一行。
                    // 圆屏只有 233dp 高，标题和筛选各占一行的话，
                    // 剩下连两排照片都放不下 —— 那就不叫网格了。
                    LayoutToggle(layout) {
                        haptics.tick()
                        onLayoutChange(AlbumLayout.LIST)
                    }
                    FilterChips(
                        filter = filter,
                        compact = true,
                        onPick = {
                            haptics.tick()
                            onFilter(it)
                        },
                    )
                    RefreshButton {
                        haptics.tick()
                        onReload()
                    }
                } else {
                    Text(
                        text = "相机相册",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        // 中文没有下伸部，行盒底部是空的 —— 文字看上去会比
                        // 右边那组按钮高半格。往下推 2dp 才是光学中线。
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        // 排布切换：图标直接表示「点了会变成什么」
                        LayoutToggle(layout) {
                            haptics.tick()
                            onLayoutChange(AlbumLayout.GRID)
                        }
                        Surface(
                            onClick = {
                                haptics.tick()
                                onReload()
                            },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                        ) {
                            Text(
                                text = "${shown.size} · 刷新",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }

            if (!selectionMode && layout == AlbumLayout.LIST) {
                FilterChips(
                    filter = filter,
                    compact = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    onPick = {
                        haptics.tick()
                        onFilter(it)
                    },
                )
            }

            Spacer(Modifier.height(5.dp))

            when {
                loading -> {
                    Spacer(Modifier.height(34.dp))
                    EmptyState("正在读取相机…", "首次连接会比较慢", Modifier.fillMaxWidth())
                }

                shown.isEmpty() -> {
                    Spacer(Modifier.height(34.dp))
                    EmptyState(
                        title = when {
                            files.isEmpty() -> "相机里没有内容"
                            filter == FileFilter.VIDEO -> "相机里没有视频"
                            filter == FileFilter.PHOTO -> "相机里没有照片"
                            else -> "换个筛选条件试试"
                        },
                        hint = when {
                            files.isEmpty() -> "确认相机已开机并连上热点"
                            filter == FileFilter.VIDEO -> "录一段试试，录完点右上角刷新"
                            else -> "换个筛选条件试试"
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                layout == AlbumLayout.LIST -> LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(start = 6.dp, end = 22.dp, bottom = 52.dp),
                ) {
                    itemsIndexed(shown, key = { _, it -> it.name }) { index, file ->
                        CameraFileRow(
                            file = file,
                            listState = listState,
                            index = index,
                            selectionMode = selectionMode,
                            selected = file.name in selected,
                            haptics = haptics,
                            onClick = {
                                if (selectionMode) onToggleSelect(file) else onPick(file)
                            },
                            onLongClick = {
                                if (selectionMode) onToggleSelect(file) else onEnterSelection(file)
                            },
                        )
                    }
                }

                else -> LazyVerticalGrid(
                    state = gridState,
                    // 三列 × 59dp：一屏能看到 9 张。两列虽然每张更大，但
                    // 圆屏上头顶的时钟 + 标题 + 筛选占了 74dp，只剩不到两行，
                    // 翻起来比列表还费劲。缩略图本身是 160×120，
                    // 59dp(118px) 下依然清楚。
                    columns = GridCells.Fixed(3),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 58.dp),
                ) {
                    gridItems(shown, key = { _, it -> it.name }) { index, file ->
                        CameraGridCell(
                            file = file,
                            gridState = gridState,
                            index = index,
                            selectionMode = selectionMode,
                            selected = file.name in selected,
                            haptics = haptics,
                            onClick = {
                                if (selectionMode) onToggleSelect(file) else onPick(file)
                            },
                            onLongClick = {
                                if (selectionMode) onToggleSelect(file) else onEnterSelection(file)
                            },
                        )
                    }
                }
            }
        }

        // 位置指示器：右边缘那条弧，列表和网格共用同一套外观
        // （数据源不同，画法一致 —— 切排布时它不该换样子）。
        val indicatorMod = Modifier.fillMaxSize()
        when (layout) {
            AlbumLayout.LIST -> EdgeScrollIndicator(state = listState, modifier = indicatorMod)
            AlbumLayout.GRID -> EdgeScrollIndicator(state = gridState, modifier = indicatorMod)
        }

        // 多选底栏：浮在列表上，进/出都从底部滑入滑出。
        //
        // 两个动作竖排，不并排：233dp 宽的底部正好是圆最窄的地方，
        // 并排两条胶囊的两端会被弧线切掉，而且「删除」和「下载」挨着放，
        // 误触一次就是相机里的文件没了。竖排 + 删除在上面，手指往上够一点才碰得到。
        AnimatedVisibility(
            visible = selectionMode,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(bottom = 16.dp),
            ) {
                if (selectedFiles.isNotEmpty()) {
                    Surface(
                        onClick = {
                            haptics.tick()
                            onDeleteSelected()
                        },
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Text(
                            text = "删除 ${selectedFiles.size} 张",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 7.dp),
                        )
                    }
                }
                Surface(
                    onClick = {
                        haptics.confirm()
                        onDownloadSelected()
                    },
                    enabled = selectedFiles.isNotEmpty(),
                    shape = RoundedCornerShape(20.dp),
                    color = if (selectedFiles.isEmpty()) MaterialTheme.colorScheme.surfaceContainer
                    else MaterialTheme.colorScheme.primary,
                ) {
                    Text(
                        text = if (selectedFiles.isEmpty()) "点选文件" else "下载 ${selectedFiles.size} 张",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selectedFiles.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/**
 * 筛选胶囊：全部 / 照片 / 视频。
 *
 * 列表模式单独占一行居中；网格模式塞进标题行，所以 [compact] 会把内边距收窄，
 * 三颗加起来约 110dp，正好和两边的图标挤在一行里。
 */
@Composable
private fun FilterChips(
    filter: FileFilter,
    compact: Boolean,
    onPick: (FileFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = if (compact) Arrangement.spacedBy(3.dp) else Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FileFilter.entries.forEach { f ->
            val on = f == filter
            Surface(
                onClick = { onPick(f) },
                shape = CircleShape,
                color = if (on) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainer,
                modifier = if (compact) Modifier else Modifier.padding(horizontal = 3.dp),
            ) {
                Text(
                    text = f.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (on) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(
                        horizontal = if (compact) 7.dp else 12.dp,
                        vertical = if (compact) 4.dp else 3.dp,
                    ),
                )
            }
        }
    }
}

/**
 * 刷新按钮：26dp 圆底 + 一圈带箭头的弧。
 *
 * 网格模式下这一行已经挤了三样东西，放不下「刷新」两个字（会被折成
 * 两行、把整行顶高）。所以这里画一个通用刷新符号，形状和系统播放器一致。
 */
@Composable
private fun RefreshButton(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.size(24.dp),
    ) {
        // 和 LayoutToggle 同一个坑：Canvas 没有固有尺寸，只写 padding 会被量成
        // 0×0 —— 网格模式右上角那个「刷新」以前一直是个空圆。
        Canvas(Modifier.fillMaxSize().padding(5.dp)) {
            val c = Color(0xFF9AA0A6)
            val stroke = size.minDimension * 0.18f
            val r = (size.minDimension - stroke) / 2f
            val cx = size.width / 2f
            val cy = size.height / 2f
            drawArc(
                color = c,
                startAngle = -55f,
                sweepAngle = 275f,
                useCenter = false,
                topLeft = Offset(cx - r, cy - r),
                size = androidx.compose.ui.geometry.Size(r * 2, r * 2),
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = stroke,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                ),
            )
            // 箭头：落在弧的起点那端，沿切线方向画两根短线
            val rad = Math.toRadians(-55.0)
            val ex = cx + r * kotlin.math.cos(rad).toFloat()
            val ey = cy + r * kotlin.math.sin(rad).toFloat()
            val len = size.minDimension * 0.30f
            drawLine(c, Offset(ex, ey), Offset(ex - len, ey), strokeWidth = stroke,
                cap = androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, Offset(ex, ey), Offset(ex, ey + len), strokeWidth = stroke,
                cap = androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

/**
 * 排布切换按钮。
 *
 * 图标画的是**当前**排布（列表 = 两条横线，网格 = 四个方块），点一下换另一种。
 * 用 Canvas 画而不是引 material-icons-extended：那个库给手表 APK 多塞 1MB，
 * 为两个图标不值。
 */
@Composable
private fun LayoutToggle(layout: AlbumLayout, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.size(30.dp),
    ) {
        val tint = MaterialTheme.colorScheme.onSurfaceVariant
        // 必须 fillMaxSize：Canvas 是 Spacer + drawBehind，没有固有尺寸，
        // 只写 padding 会被量成 0×0 —— 之前「26dp 太小看不清」其实不是小，
        // 是根本没画出来，所以看起来是个空圆。
        Canvas(Modifier.fillMaxSize().padding(8.dp)) {
            val c = tint
            if (layout == AlbumLayout.LIST) {
                val w = size.width
                val h = size.height
                for (i in 0 until 3) {
                    val y = h * (0.16f + i * 0.34f)
                    drawLine(c, Offset(0f, y), Offset(w, y), strokeWidth = h * 0.13f)
                }
            } else {
                val w = size.width
                val h = size.height
                val g = w * 0.16f
                val s = (w - g) / 2f
                for (r in 0 until 2) {
                    for (col in 0 until 2) {
                        drawRoundRect(
                            color = c,
                            topLeft = Offset(col * (s + g), r * (s + g)),
                            size = androidx.compose.ui.geometry.Size(s, s),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(s * 0.22f),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CameraFileRow(
    file: CameraFile,
    listState: LazyListState,
    index: Int,
    selectionMode: Boolean,
    selected: Boolean,
    haptics: Haptics,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Surface(
        color = when {
            selected -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .circularTransform(listState, index)
            .combinedClickable(
                onClick = {
                    haptics.tick()
                    onClick()
                },
                onLongClick = {
                    // 长按是「进入多选」的宣言，用最重的一档
                    haptics.confirm()
                    onLongClick()
                },
            ),
        shape = RoundedCornerShape(22.dp),
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Box {
                CamThumb(
                    urls = file.thumbUrls,
                    isVideo = file.isVideo,
                    modifier = Modifier.size(40.dp),
                    index = index,
                )
                if (selectionMode) {
                    SelectionMark(selected, Modifier.align(Alignment.BottomEnd))
                }
            }

            Column(Modifier.weight(1f)) {
                Text(
                    text = file.name.substringBeforeLast('.'),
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
                    if (file.isLive) LiveBadge()
                    if (file.isVideo) {
                        // 视频在列表里必须有个字标：缩略图是首帧，看起来和照片一样，
                        // 点进去却是播放器 —— 这个差别得提前说。
                        Text(
                            text = "视频",
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        Text(
                            text = "·",
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Text(
                        text = file.sizeText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

/**
 * 网格里的一格。
 *
 * 正方形是刻意的：相机同时有 4:3 和 16:9 两种画幅，格子按方的话两种都只裁一点；
 * 跟着画幅变格子高度会让九宫格永远对不齐。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CameraGridCell(
    file: CameraFile,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    index: Int,
    selectionMode: Boolean,
    selected: Boolean,
    haptics: Haptics,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    // 选中时描边加粗：圆屏上这一圈比换底色更容易一眼看到
    val border by animateFloatAsState(if (selected) 3f else 0f, spring(0.7f, 900f), label = "sel")
    Box(
        Modifier
            // 4:3 而不是 1:1：相机的缩略图本身就是 160×120，
            // 方形格会左右各切掉一块；而 4:3 格高度只要 44dp，
            // 圆屏上一屏能排下 6 张（方形只能排 3 张）。
            .aspectRatio(4f / 3f)
            .circularTransform(gridState, index)
            .clip(RoundedCornerShape(18.dp))
            .combinedClickable(
                onClick = {
                    haptics.tick()
                    onClick()
                },
                onLongClick = {
                    haptics.confirm()
                    onLongClick()
                },
            ),
    ) {
        CamThumb(
            urls = file.thumbUrls,
            isVideo = file.isVideo,
            modifier = Modifier.fillMaxSize(),
            index = index,
        )
        // 视频角标：缩略图可能是首帧，没有角标分不出是图还是片子
        if (file.isVideo) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.18f)),
            )
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                Text("▶", color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (file.isLive) {
            Box(Modifier.align(Alignment.TopStart).padding(6.dp)) { LiveBadge() }
        }
        if (selectionMode) {
            SelectionMark(selected, Modifier.align(Alignment.BottomEnd))
        }
        if (border > 0.1f) {
            Canvas(Modifier.fillMaxSize()) {
                drawRoundRect(
                    color = Color(0xFFD8E2FF),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(18.dp.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = border.dp.toPx(),
                    ),
                )
            }
        }
    }
}

/** 多选勾：未选中是半透明黑底圈，选中是主色 + 白勾。 */
@Composable
private fun SelectionMark(selected: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.padding(4.dp), contentAlignment = Alignment.Center) {
        Surface(
            shape = CircleShape,
            color = if (selected) MaterialTheme.colorScheme.primary
            else Color.Black.copy(alpha = 0.45f),
            modifier = Modifier.size(18.dp),
        ) {
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "已选中",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(2.dp),
                )
            }
        }
    }
}
