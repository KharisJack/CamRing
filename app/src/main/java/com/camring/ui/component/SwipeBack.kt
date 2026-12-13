package com.camring.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier

/**
 * 这一层现在是不是「最上面那层」。
 *
 * 导航会把两层同时放进组合树（前景 = 当前页，背景 = 上一页），
 * 但**只有前景**该吃表冠、该响应滚动 —— 背景只在下一次拖动时被组合出来给人看。
 */
val LocalLayerIsTop = compositionLocalOf { true }

/**
 * 当前页要不要响应右滑返回。
 *
 * 顶层的那一个 `SwipeToDismissBox` 统一接管手势，所以「这一页能不能划走」
 * 得由页面自己说：看图页左右滑是翻图，全屏返回必须关掉（否则翻到一半被划走）。
 * 页面通过 [SwipeBackContainer] 的 `enabled` 写进来，顶层读它。
 */
val LocalSwipeBackEnabled = compositionLocalOf { mutableStateOf(true) }

/**
 * 二级页外壳 —— 不再自己包手势，只负责两件事：
 *
 * 1. 告诉导航层「这一页能不能划走」（[LocalSwipeBackEnabled]）；
 * 2. 把内容原样画出来。
 *
 * ## 为什么手势上移到了导航层
 *
 * 之前每个二级页自己包一层 `SwipeToDismissBox`，于是"背景"只能画在
 * **那一页内部**：松手把这一页移走，背景也跟着没了。想在背景里放上一页，
 * 就只能塞一张截图，而截图既不是真页面，松手那一刻又会被真页面替换 ——
 * 看到的就是闪。
 *
 * 官方（也就是腕音）的模型是**整个导航只有一个 `SwipeToDismissBox`**：
 * 前景是栈顶，背景是栈里的上一层，`backgroundKey` / `contentKey` 让同一份内容
 * 在「背景 → 前景」之间搬动时保留 remembered state。手势和层级由它一处负责。
 */
@Composable
fun SwipeBackContainer(
    enabled: Boolean = true,
    onBack: () -> Unit = {},
    onDragActive: (Boolean) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val holder: MutableState<Boolean> = LocalSwipeBackEnabled.current
    val isTop = LocalLayerIsTop.current

    // 背景层不参与：它只是给手指看的那一层，不能把前景的设置改掉
    if (isTop) {
        DisposableEffect(enabled) {
            holder.value = enabled
            onDispose { holder.value = true }
        }
    }

    // onBack / onDragActive 已经由导航层处理，保留参数只为兼容旧调用
    @Suppress("UNUSED_EXPRESSION")
    onBack
    @Suppress("UNUSED_EXPRESSION")
    onDragActive
    Box(Modifier.fillMaxSize()) { content() }
}
