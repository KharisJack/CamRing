package com.camring.ui.component

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * 表冠输入中枢。
 *
 * ColorOS Watch 把旋转表冠投递成 `MotionEvent.ACTION_SCROLL` + `AXIS_SCROLL`，
 * 走通用 generic motion 通道，不是 Wear OS 的 `onRotaryScrollEvent`，
 * 所以在 Activity 的 `dispatchGenericMotionEvent` 里截下来喂进这里。
 *
 * ## 这一版的模型：连续跟手，而不是「跳格」
 *
 * 前两版都是「攒够阈值 → 走一格」的离散模型。用户的手感反馈是
 * 「滚一点就滑太多」——因为一个物理格在 ColorOS 上会拆成好几个事件，
 * 阈值怎么定都只能对付一种节奏。
 *
 * 现在改成 Wear 官方（`RotaryScrollableDefaults.behavior`）那一套：
 * **把轴值当连续位移用，一格 = 一项**，由列表自己滚，
 * 停手后吸附到整项。好处是：
 *
 * - 转多少滚多少，手指和画面是连续的，不存在「跳」；
 * - 一格到底几个事件不再需要猜 —— 一格滚的距离由「总轴值 / 每格轴值」决定；
 * - 换算偏了也能被吸附吃掉（0.67 项会被吸到 1 项，1.33 项也会吸到 1 项）。
 *
 * 震动只在**跨过整格边界**时给一下（官方 `RotaryHapticsType.SnapToItem`
 * 的语义：吸附一项震一次），不是每个事件都震。
 *
 * ## 「每格轴值」从事件节奏里学
 *
 * 手转一格，事件是一串：相邻事件毫秒级；换到下一格，中间有一段静默。
 * 用 20ms 静默把事件流切成 burst，**一个 burst 就是一格**，
 * 它的总轴值是这台机器「一格」的真实大小。
 *
 * 20ms 而不是更宽的 50ms：人手最快 40 格/秒（25ms 一格），
 * 20ms 内接连到达的事件一定属于同一格；放宽就会把「快转时的两格」
 * 并成一格，学出来的值翻倍 —— 那正是「转半天不动」的味道。
 *
 * 学习窗取 25 分位而不是最小值：最小值容易被「半格」污染，
 * 25 分位在样本里既排除了毛刺，又不会因为两格合并而变大。
 */
object RotaryHub {

    /** 一串事件之间的静默间隔：超过它就是换了一格。 */
    private const val GAP_MS = 20L

    /** 一串事件最长多久：再长就是连续快转，不是一格。 */
    private const val MAX_BURST_MS = 90L

    /** 一格至少这么多轴值，低于它的 burst 是「没转到位的半格」，不参与学习。 */
    private const val MIN_DETENT = 0.8f

    /** 一格最多这么多轴值，超过它多半是把几格合并了。 */
    private const val MAX_DETENT = 32f

    /** 学习窗口：最近 8 串。 */
    private const val SAMPLE_COUNT = 8

    /**
     * 「一格多少轴值」的初值。
     *
     * 故意取偏大的一侧：初值偏大 → 第一格只滚半行，吸附会补齐；
     * 偏小 → 第一格冲出两三行，那才是用户投诉的那种感觉。
     * 真机上转一两格就会学到准确值。
     */
    private const val DEFAULT_DETENT = 3f

    /** 已学到的「一格轴值」，见 [DEFAULT_DETENT]。 */
    internal var unitsPerDetent: Float = DEFAULT_DETENT
        private set

    /** 用户侧灵敏度倍数，见 [gainForSpeed]。 */
    internal var gain: Float = 1f

    /** 最近几串的轴值总量。 */
    private val samples = ArrayDeque<Float>()

    private var burst = 0f
    private var burstEvents = 0
    private var burstStart = 0L
    /** -1 = 还没收到过事件。用 0 当哨兵会和「第一毫秒」撞车。 */
    private var lastEventAt = -1L

    private var unitsState by mutableFloatStateOf(0f)

    /**
     * 连续累积的轴值。
     *
     * 消费方一律**按差值**取用，再除以 [stepUnits] 换成「格数」——
     * 别把它当格数直接用，也别在重启后指望它从 0 开始。
     */
    val units: Float get() = unitsState

    /** 上一次震动落在第几格（有符号）。 */
    private var struck = 0f

    /** 把设置页的三档换算成倍数。 */
    fun gainForSpeed(speed: Int): Float = when (speed) {
        0 -> 2f      // 慢：要转更多才走一格
        2 -> 0.6f    // 快：轻轻一转就走
        else -> 1f
    }

    /** 当前真正生效的「一格轴值」（学习值 × 灵敏度），下限 0.6 防止除零。 */
    internal fun stepUnits(): Float = (unitsPerDetent * gain).coerceAtLeast(0.6f)

    /** 把两次数值之差换算成「格数」，消费方统一走这里。 */
    fun notches(fromUnits: Float, toUnits: Float): Float {
        val d = toUnits - fromUnits
        if (d == 0f) return 0f
        return d / stepUnits()
    }

    /**
     * 喂入一次轴事件。
     *
     * @return 是否跨过了一整格的边界 —— 震动由调用方在这一刻触发，
     *         和官方「进度真的变了才震」对齐，而不是每个事件都震。
     */
    fun feed(raw: Float): Boolean = feed(raw, android.os.SystemClock.uptimeMillis())

    internal fun feed(raw: Float, now: Long): Boolean {
        if (raw == 0f || raw.isNaN() || raw.isInfinite()) return false

        trackBurst(abs(raw), now)

        unitsState += raw
        // 长时间累计会丢精度；消费方都按差值算，归零无副作用
        if (abs(unitsState) > 1_000_000f) {
            unitsState = 0f
            struck = 0f
        }

        val step = stepUnits()
        val notch = unitsState / step
        val whole = if (notch >= 0f) floor(notch) else ceil(notch)
        return if (whole != struck) {
            struck = whole
            true
        } else {
            false
        }
    }

    /** 切页/切路由时清一次，避免把上一页残留的位移带进新页面。 */
    fun reset() {
        unitsState = 0f
        struck = 0f
        burst = 0f
        burstEvents = 0
        burstStart = 0L
        lastEventAt = -1L
    }

    /** 事件节奏：静默超过 [GAP_MS] 就把上一串结算成一格。 */
    private fun trackBurst(units: Float, now: Long) {
        if (lastEventAt >= 0L && now - lastEventAt > GAP_MS) {
            settle()
            burst = 0f
            burstEvents = 0
            burstStart = now
        }
        if (burstStart == 0L) burstStart = now
        burst += units
        burstEvents++
        lastEventAt = now
    }

    private fun settle() {
        if (burst < MIN_DETENT || burst > MAX_DETENT) return
        if (lastEventAt - burstStart > MAX_BURST_MS) return
        samples.addLast(burst)
        while (samples.size > SAMPLE_COUNT) samples.removeFirst()

        val sorted = samples.sorted()
        val idx = (sorted.size * 0.25f).toInt().coerceIn(0, sorted.lastIndex)
        unitsPerDetent = sorted[idx].coerceIn(MIN_DETENT, MAX_DETENT)
    }

    /** 仅供测试：恢复出厂手感。 */
    internal fun resetLearningForTest() {
        samples.clear()
        unitsPerDetent = DEFAULT_DETENT
        gain = 1f
        reset()
    }

    /** 仅供测试：把学习值钉死，免得每条用例都得先「转几圈教会它」。 */
    internal fun forceUnitsForTest(v: Float) {
        samples.clear()
        unitsPerDetent = v.coerceIn(MIN_DETENT, MAX_DETENT)
        reset()
    }

    /** 仅供测试：直接看当前震动落点。 */
    internal fun struckForTest(): Float = struck
}

/**
 * 表冠驱动 Pager（横向翻页）。
 *
 * 一格 0.34 页，约三格翻一张；停手 160ms 吸附到最近的整页（唯一的动画）。
 */
@Composable
fun RotaryPagerEffect(
    state: PagerState,
    enabled: Boolean = true,
    pagesPerTick: Float = 0.34f,
) {
    if (!enabled || !LocalLayerIsTop.current) return

    LaunchedEffect(state, enabled) {
        var last = RotaryHub.units
        var idle: Job? = null

        snapshotFlow { RotaryHub.units }.collect { v ->
            val notches = RotaryHub.notches(last, v)
            last = v
            if (notches == 0f) return@collect

            val w = state.layoutInfo.pageSize.toFloat().coerceAtLeast(1f)
            state.scrollBy(notches * w * pagesPerTick)

            idle?.cancel()
            idle = launch {
                delay(160)
                val off = state.currentPageOffsetFraction
                if (abs(off) > 0.02f && !state.isScrollInProgress) {
                    // 吸附用短 tween：spring 在「只差 0.2 页」时回弹感过强，像被拽回去
                    state.animateScrollToPage(
                        state.settledPage,
                        animationSpec = tween(260, easing = FastOutSlowInEasing),
                    )
                }
            }
        }
    }
}

/**
 * 表冠驱动任意 lazy 列表（相册、设置、参数、相机相册）。
 *
 * ## 方向和步长
 *
 * `scrollBy(+x)` 让内容上移，即「看到后面的项」。表冠往自己这边转应该是
 * 「内容往回走」，所以统一取负；改方向只改 [direction]。
 *
 * 步长**从列表自己身上量**（相邻两项 offset 之差），一格就是一项。
 * 写死 dp 的话，46dp 和任何一行的实际高度都对不上，转一格永远停在两行之间。
 *
 * ## 连续跟手 + 停手吸附
 *
 * 轴值直接换成位移（见 [RotaryHub]），所以转动过程中画面是连续的。
 * 停手 140ms 后按「过半前进、不过半回正」吸附 —— 换算是偏了 0.67 项
 * 还是 1.33 项，最后都落在整项上，这正是官方 rotary behavior 的做法。
 */
@Composable
fun RotaryListEffect(
    state: LazyListState,
    enabled: Boolean = true,
    itemsPerTick: Float = 1f,
    direction: Float = -1f,
    onTick: (() -> Unit)? = null,
) {
    // 背景层也会被组合出来（侧滑时给手指看），但它不该吃表冠 ——
    // 否则拖动那一下，下层列表会跟着一起滚。
    if (!enabled || !LocalLayerIsTop.current) return
    val fallback = with(LocalDensity.current) { 56.dp.toPx() }
    RotaryItemsEffect(
        pitch = {
            val vis = state.layoutInfo.visibleItemsInfo
            RotaryMath.pitchPx(vis.map { it.offset }, vis.map { it.size })
        },
        fallbackPitch = fallback,
        firstIndex = { state.firstVisibleItemIndex },
        firstOffset = { state.firstVisibleItemScrollOffset },
        scrolling = { state.isScrollInProgress },
        scrollByPx = { px -> state.scrollBy(px) },
        snapTo = { i -> state.animateScrollToItem(i) },
        snapForward = { it + 1 },
        itemsPerTick = itemsPerTick,
        direction = direction,
        onTick = onTick,
    )
}

/**
 * 网格版：一格 = 一行（三列一起走）。
 *
 * `LazyGridState.firstVisibleItemIndex` 是「格」不是「行」，所以吸附必须
 * 对齐到行首。`columns` 由调用方给 —— 从 layoutInfo 反推列数在只有
 * 一行可见时会算成 1，那是错的。
 */
@Composable
fun RotaryListEffect(
    state: LazyGridState,
    enabled: Boolean = true,
    itemsPerTick: Float = 1f,
    direction: Float = -1f,
    columns: Int = 3,
    onTick: (() -> Unit)? = null,
) {
    // 背景层也会被组合出来（侧滑时给手指看），但它不该吃表冠 ——
    // 否则拖动那一下，下层列表会跟着一起滚。
    if (!enabled || !LocalLayerIsTop.current) return
    val fallback = with(LocalDensity.current) { 72.dp.toPx() }
    val cols = columns.coerceAtLeast(1)
    RotaryItemsEffect(
        pitch = {
            val vis = state.layoutInfo.visibleItemsInfo
            RotaryMath.pitchPx(vis.map { it.offset.y }, vis.map { it.size.height })
        },
        fallbackPitch = fallback,
        firstIndex = { state.firstVisibleItemIndex },
        firstOffset = { state.firstVisibleItemScrollOffset },
        scrolling = { state.isScrollInProgress },
        scrollByPx = { px -> state.scrollBy(px) },
        snapTo = { i -> state.animateScrollToItem(i) },
        snapForward = { i -> (i / cols + 1) * cols },
        itemsPerTick = itemsPerTick,
        direction = direction,
        onTick = onTick,
    )
}

/**
 * 表冠驱动 `ScalingLazyColumn`（Wear 的列表容器）。
 *
 * 手感规则和 LazyList 版一致，差别只在读数位置：`ScalingLazyColumn` 的
 * 「当前项」是**视口中心那一项**（`centerItemIndex`），锚点在中间，列表绕中心转。
 */
@Composable
fun RotaryListEffect(
    state: ScalingLazyListState,
    enabled: Boolean = true,
    itemsPerTick: Float = 1f,
    direction: Float = -1f,
    onTick: (() -> Unit)? = null,
) {
    // 背景层也会被组合出来（侧滑时给手指看），但它不该吃表冠 ——
    // 否则拖动那一下，下层列表会跟着一起滚。
    if (!enabled || !LocalLayerIsTop.current) return
    val fallback = with(LocalDensity.current) { 52.dp.toPx() }
    RotaryItemsEffect(
        pitch = {
            val vis = state.layoutInfo.visibleItemsInfo
            RotaryMath.pitchPx(vis.map { it.offset }, vis.map { it.size })
        },
        fallbackPitch = fallback,
        firstIndex = { state.centerItemIndex },
        firstOffset = { state.centerItemScrollOffset },
        scrolling = { state.isScrollInProgress },
        scrollByPx = { px -> state.scrollBy(px) },
        snapTo = { i -> state.animateScrollToItem(i) },
        snapForward = { it + 1 },
        itemsPerTick = itemsPerTick,
        direction = direction,
        onTick = onTick,
    )
}

/** 兜底版：拿不到项尺寸的容器（非 lazy），按固定 dp 走，不吸附。 */
@Composable
fun RotaryListEffect(
    state: ScrollableState,
    enabled: Boolean = true,
    dpPerTick: Float = 46f,
    direction: Float = -1f,
    onTick: (() -> Unit)? = null,
) {
    // 背景层也会被组合出来（侧滑时给手指看），但它不该吃表冠 ——
    // 否则拖动那一下，下层列表会跟着一起滚。
    if (!enabled || !LocalLayerIsTop.current) return

    val step = with(LocalDensity.current) { dpPerTick.dp.toPx() }

    LaunchedEffect(state, enabled, onTick) {
        var last = RotaryHub.units
        snapshotFlow { RotaryHub.units }.collect { v ->
            val notches = RotaryHub.notches(last, v)
            last = v
            if (notches == 0f) return@collect
            state.scrollBy(notches * step * direction)
            onTick?.invoke()
        }
    }
}

/**
 * 表冠的换算规则（纯函数，单独拎出来是为了能被测试钉死）。
 *
 * [pitchPx]：一格走多远，由列表自己量出来的行距决定，不用魔法数。
 */
internal object RotaryMath {

    /** 相邻两项的 offset 差 = 一行的实际高度（含间距）。拿不到就返回 0。 */
    fun pitchPx(offsets: List<Int>, sizes: List<Int>): Float {
        val ys = offsets.distinct().sorted()
        if (ys.size >= 2) {
            val d = (ys[1] - ys[0]).toFloat()
            if (d > 1f) return d
        }
        return sizes.firstOrNull()?.toFloat() ?: 0f
    }
}

@Composable
private fun RotaryItemsEffect(
    pitch: () -> Float,
    fallbackPitch: Float,
    firstIndex: () -> Int,
    firstOffset: () -> Int,
    scrolling: () -> Boolean,
    scrollByPx: suspend (Float) -> Unit,
    snapTo: suspend (Int) -> Unit,
    /** 当前项「前进一项」之后应该停在哪：列表是 +1，网格是下一行行首。 */
    snapForward: (Int) -> Int,
    itemsPerTick: Float,
    direction: Float,
    onTick: (() -> Unit)?,
) {
    LaunchedEffect(Unit) {
        var last = RotaryHub.units
        var idle: Job? = null

        snapshotFlow { RotaryHub.units }.collect { v ->
            val notches = RotaryHub.notches(last, v)
            last = v
            if (notches == 0f) return@collect

            val step = pitch().takeIf { it > 1f } ?: fallbackPitch

            // 官方规则：**真的动了才震**。列表已经到头时继续转，
            // 位置没变，就不该再震 —— 那是「还有内容」的错误暗示。
            val beforeIndex = firstIndex()
            val beforeOffset = firstOffset()
            scrollByPx(notches * step * direction * itemsPerTick)
            if (onTick != null && (firstIndex() != beforeIndex || firstOffset() != beforeOffset)) {
                onTick()
            }

            idle?.cancel()
            idle = launch {
                delay(140)
                if (scrolling()) return@launch
                val off = firstOffset()
                val unit = pitch().takeIf { it > 1f } ?: fallbackPitch
                if (unit <= 1f) return@launch
                // 过半就前进一项，不到 10% 就算了 —— 其余情况回正。
                // 「过半前进」是这一版的关键：换算偏小时，转一格也能走完一项。
                when {
                    off > unit * 0.5f -> snapTo(snapForward(firstIndex()))
                    off > unit * 0.10f -> snapTo(firstIndex())
                }
            }
        }
    }
}
