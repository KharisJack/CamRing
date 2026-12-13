package com.camring.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.camring.data.MediaItem
import com.camring.ui.component.EdgeScrollIndicator
import com.camring.ui.component.EmptyState
import com.camring.ui.component.MediaRow
import com.camring.ui.component.RotaryListEffect

/**
 * P2 手表相册。
 *
 * 语义边界很硬：**只显示已经落在这台表上的文件**。相机端有什么、还差什么，
 * 都不在这页体现 —— 那是 L0 的事。所以这页在完全离线的状态下也是完整可用的。
 *
 * ## 为什么没用 Wear 的 `ScalingLazyColumn`
 *
 * 试过，在 1.0.0-alpha37 上不稳定：当「内容高度 ≈ 视口高度 - contentPadding」时，
 * 整个列表会被排出视口，屏幕上只剩一条滚动条（设置页可以稳定复现）。
 * 这类空屏在手表上等于应用挂了，不能赌。
 *
 * 所以列表还是 `LazyColumn`，但**圆屏该有的东西一个不少**：
 * 缩放淡出走自研 `circularTransform`，右边缘用 Wear 官方的 `ScrollIndicator`，
 * 卡片是 Wear 的胶囊比例。观感和用 Wear 组件是一致的。
 *
 * ## 时钟为什么跟着滚动收起
 *
 * 全局时钟在根容器里，位置固定。相册滚动时它会一直压在图片上方 ——
 * 内容是动的、时间是静的，两层叠在一起读起来很脏。
 *
 * watchOS 的做法是：列表滚动时系统时间上移淡出，往回滚再落回来。
 * 这里用 [onClockFold] 把「收起进度」交给上层，时钟自己不知道列表的存在。
 */
@Composable
fun AlbumScreen(
    items: List<MediaItem>,
    onOpen: (Int) -> Unit,
    onClockFold: (Float) -> Unit = {},
    rotaryEnabled: Boolean = true,
) {
    val listState = rememberLazyListState()
    // 只有这一页真的在屏幕上时才吃表冠 —— 否则在第 1 页转表冠，
    // 预组合出来的相册也会跟着滚，翻过去时位置已经乱了
    RotaryListEffect(listState, enabled = rotaryEnabled)

    // 方向判定：往回滚（内容下移 / 接近顶部）→ 时间为 0（展开），
    // 往前滚（内容上移 / 离开顶部）→ 收起。
    LaunchedEffect(listState) {
        var prevIndex = listState.firstVisibleItemIndex
        var prevOffset = listState.firstVisibleItemScrollOffset

        snapshotFlow {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }.collect { (index, offset) ->
            val atTop = index == 0 && offset <= 2
            val forward = index > prevIndex || (index == prevIndex && offset > prevOffset)
            prevIndex = index
            prevOffset = offset

            when {
                atTop -> onClockFold(0f)
                forward -> onClockFold(1f)
                else -> onClockFold(0f)
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 30.dp, end = 30.dp, top = 56.dp),
            ) {
                EmptyState(
                    title = "相册是空的",
                    hint = "回到首页，从「相机」进入相机端相册导入",
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(),
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(top = 44.dp, bottom = 48.dp),
            ) {
                itemsIndexed(items, key = { _, it -> it.file.absolutePath }) { index, item ->
                    MediaRow(
                        item = item,
                        listState = listState,
                        index = index,
                        onClick = { onOpen(index) },
                    )
                }
            }

            // 位置指示器：贴着圆边的那道弧（自绘，见 EdgeScrollIndicator）。
            // 不用 Wear 的 ScrollIndicator —— 它是矩形竖条，圆屏上只有中段贴边。
            EdgeScrollIndicator(
                state = listState,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
