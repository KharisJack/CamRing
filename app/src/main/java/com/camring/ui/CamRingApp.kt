package com.camring.ui

import android.view.View
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.foundation.rememberSwipeToDismissBoxState
import androidx.wear.compose.foundation.SwipeToDismissValue
import androidx.wear.compose.material3.SwipeToDismissBox
import androidx.wear.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlin.reflect.KProperty
import com.camring.bridge.LinkBridge
import com.camring.data.CameraFile
import com.camring.data.FileFilter
import com.camring.data.LocalMedia
import com.camring.data.MediaExport
import com.camring.data.MediaItem
import com.camring.data.PlaceholderImage
import com.camring.data.Settings
import com.camring.net.CameraSession
import com.camring.ui.component.LocalLayerIsTop
import com.camring.ui.component.LocalSwipeBackEnabled
import com.camring.ui.component.ArcClock
import com.camring.ui.component.ArcPageIndicator
import com.camring.ui.component.ConfirmOverlay
import com.camring.ui.component.RotaryHub
import com.camring.ui.screen.AlbumScreen
import com.camring.ui.screen.AlbumLayout
import com.camring.ui.screen.ParamScreen
import com.camring.net.NovatekClient
import com.camring.ui.screen.CameraAlbumScreen
import com.camring.ui.screen.ProtocolScreen
import com.camring.ui.screen.CameraLiveScreen
import com.camring.ui.screen.CameraPreviewScreen
import com.camring.ui.screen.CaptureMode
import com.camring.ui.screen.ConnectionScreen
import com.camring.ui.screen.HomeScreen
import com.camring.ui.screen.HostPickerScreen
import com.camring.ui.screen.SettingsScreen
import com.camring.ui.screen.TransferScreen
import com.camring.ui.screen.ViewerScreen
import com.camring.ui.screen.VideoScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * 路由。
 *
 * 刻意不用 Navigation-Compose：全 App 只有 7 个目的地、没有深链接、没有参数序列化需求，
 * 一个 sealed interface + if/when 就够，还能省掉一整套依赖和它的初始化开销。
 */
internal sealed interface Route {
    data object Pager : Route
    data object Connection : Route
    data object CameraAlbum : Route
    data object Protocol : Route
    data object CameraLive : Route
    data object Params : Route
    data object HostPicker : Route
    data class Viewer(val startIndex: Int) : Route
    /** 本地视频播放（P2 点视频 / 相机视频下载完之后）。 */
    data class Video(val path: String) : Route
    /** 相机里点开一个文件先看一眼（照片不下载也能看，视频下完直接播）。 */
    data class CameraPreview(val file: CameraFile) : Route
    data class Transfer(val queue: List<CameraFile>) : Route
}

/**
 * 页面的「层数」。只用来判断这次跳转是「往里进」还是「往外退」，
 * 好选对方向 —— 和路由表本身没有耦合。
 */
internal fun depth(r: Route): Int = when (r) {
    Route.Pager -> 0
    Route.Connection -> 1
    Route.HostPicker -> 1
    is Route.Viewer -> 1
    Route.Protocol -> 2
    Route.CameraAlbum -> 2
    Route.CameraLive -> 2
    is Route.Video -> 2
    Route.Params -> 3
    is Route.CameraPreview -> 3
    is Route.Transfer -> 3
}

/**
 * 导航宿主：一个 `route` 属性，外加一摞「上一页当时长什么样」的快照。
 *
 * ## 为什么拦在 setter 里，而不是加一个 `go()` 方法
 *
 * 全项目二十多处 `route = Route.X`（按钮、回调、BackHandler、自动跳转）。
 * 全部改成 `go(...)` 只会多出二十个手误机会，而且以后新加的入口很容易漏。
 * 拦在 setter 里，调用点一行不动，**任何**改路由的路径都会自动留下背景。
 *
 * ## 栈的维护规则
 *
 * 只按 [depth] 的增减判断，不认具体路由：
 * 变深 = 前进，把当前屏存一张；变浅 = 返回，弹掉对应张数；
 * 同层（`Viewer(0)` → `Viewer(3)`、`Protocol` 换端口）不抓也不弹 ——
 * 那只是同一层的另一份内容，不该在栈里留痕。
 */
internal class NavHost(start: Route) {

    private val stack = mutableStateListOf(start)

    /** 现在打开的层，从下往上。渲染只取最后两层。 */
    val entries: List<Route> get() = stack

    /** 栈顶下面那一层；null 表示已经在根上，不能侧滑。 */
    val below: Route? get() = stack.getOrNull(stack.lastIndex - 1)

    /**
     * 每压进一层就 +1。前景拿它当「该播进入动画」的信号 ——
     * 返回时它不变，所以退回不播动画（那一刻手势已经把上层送走了）。
     */
    var enterToken by mutableIntStateOf(0)
        private set

    var route: Route
        get() = stack.last()
        set(value) {
            val from = stack.last()
            if (value == from) return
            val dFrom = depth(from)
            val dTo = depth(value)
            when {
                dTo > dFrom -> {
                    stack.add(value)
                    enterToken++
                }
                dTo < dFrom ->
                    repeat((dFrom - dTo).coerceAtMost(stack.size - 1)) {
                        stack.removeAt(stack.lastIndex)
                    }
                // 同层换内容（Viewer(0) → Viewer(3)）：原地替换，不留层、不播动画
                else -> stack[stack.lastIndex] = value
            }
        }

    fun pop() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    /** 仅供测试：栈里有几层。 */
    internal val stackSizeForTest: Int get() = stack.size

    operator fun getValue(thisRef: Any?, property: KProperty<*>): Route = route

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: Route) {
        route = value
    }
}

/**
 * 前进转场，来自 ColorOS 17 的 anim XML（INTERACTION-GUIDE §5）。
 *
 * | 资源 | 动作 | 时长 | 插值器 |
 * |---|---|---|---|
 * | `fragment_in` | translateX `33% → 0` | 200ms | cubic(0, 0, 0.4, 1) |
 *
 * 只做「进」：返回是把手势那一层移走，露出已经画在下面的上一页 ——
 * 任何位移/淡入都会在那上面再叠一层动画，看起来就是闪。
 */
private const val NAV_MS = 200
private val NavInEasing = CubicBezierEasing(0f, 0f, 0.4f, 1f)


@Composable
fun CamRingApp(
    startPage: Int = 0,
    startRoute: String? = null,
    autoConnect: Boolean = false,
    startDetail: String? = null,
) {
    val context = LocalContext.current
    val settings = remember { Settings(context) }

    // 表冠灵敏度：设置页那三档要立刻作用到输入中枢上。
    // 阈值本身是自动量的（RotaryHub 从事件节奏里学「一格」），这里只是乘一个倍数。
    LaunchedEffect(settings.crownSpeed) {
        RotaryHub.gain = RotaryHub.gainForSpeed(settings.crownSpeed)
    }
    val scope = rememberCoroutineScope()
    // 触觉：档位切换、起录停录这些「状态真的变了」的时刻一定要有一下，
    // 手表上不看屏幕也能知道成没成。全页只有这一个实例，走同一个开关。
    val haptics = com.camring.ui.component.rememberHaptics()

    var items by remember { mutableStateOf(LocalMedia.list(context)) }
    var cameraFiles by remember {
        mutableStateOf(if (autoConnect) demoCameraFiles() else emptyList<CameraFile>())
    }
    var connected by remember { mutableStateOf(autoConnect) }
    var filter by remember { mutableStateOf(FileFilter.ALL) }
    /** 相机相册的排布（列表 / 网格），记忆在设置里，下次打开还是上次那种。 */
    var albumLayout by remember {
        mutableStateOf(
            if (startRoute == "camera-grid") {
                // 截图测试要能直接落到网格版（真机上也可以 `am start --es route camera-grid`）
                AlbumLayout.GRID
            } else {
                runCatching { AlbumLayout.valueOf(settings.albumLayout) }
                    .getOrDefault(AlbumLayout.LIST)
            }
        )
    }
    var connecting by remember { mutableStateOf(false) }
    /** 快门在跑（等相机落盘要几秒），期间禁止重复按。 */
    var capturing by remember { mutableStateOf(false) }
    /** 后台补列表的任务；重新连接时要先掐掉，否则两拨翻页会互相打断。 */
    var moreJob by remember { mutableStateOf<Job?>(null) }
    var connError by remember { mutableStateOf<String?>(null) }
    var connDetail by remember { mutableStateOf(startDetail) }

    /** 相册多选状态（状态在 App 层：进传输页/切筛选时要整体退出）。 */
    var selecting by remember { mutableStateOf(false) }
    val selectedNames = remember { mutableStateOf(setOf<String>()) }
    /** 相机端删除的二次确认。删的是存储卡上的原文件，必须有这一道。 */
    var confirmDelete by remember { mutableStateOf(false) }

    val nav = remember {
        NavHost(
            start = when (startRoute) {
                "connection" -> Route.Connection
                "camera" -> Route.CameraAlbum
                "camera-grid" -> Route.CameraAlbum
                "live" -> Route.CameraLive
                "params" -> Route.Params
                "protocol" -> Route.Protocol
                "host" -> Route.HostPicker
                "viewer" -> Route.Viewer(0)
                "preview" -> Route.CameraPreview(demoCameraFiles().first())
                else -> Route.Pager
            },
        )
    }
    var route by nav
    var page by remember { mutableIntStateOf(startPage) }

    // 设置是普通对象，改属性不会触发重组，用一个版本号手动戳一下
    var settingsRev by remember { mutableIntStateOf(0) }

    /** 日志体积同理：CamLog 不是 State，清完手动戳一次。 */
    var logRev by remember { mutableIntStateOf(0) }
    val logBytesText = remember(logRev) { com.camring.data.CamLog.sizeText() }
    fun touchSettings() { settingsRev++ }

    /**
     * 顶部时钟的收起进度：0 = 完整显示，1 = 完全收起。
     *
     * 相册页滚动时把它推到 1（时间上移淡出，把画面让给内容），
     * 往回滚时拉回 0。这是 watchOS 列表页的通用做法：
     * 系统时间不属于内容，但也不该永远压在内容上。
     */
    var clockFold by remember { mutableFloatStateOf(0f) }
    val clockFoldAnim by animateFloatAsState(
        targetValue = clockFold,
        animationSpec = spring(0.9f, 380f),
        label = "clockFold",
    )

    // 离开 Pager 时把时钟放回来，避免在二级页一直是收起的
    LaunchedEffect(route) {
        if (route != Route.Pager) clockFold = 0f
    }

    // 取景状态全部来自 LivePlayer（554/RTSP）。这里只做订阅，不做协议。
    val liveStatus by com.camring.net.LivePlayer.status.collectAsState()
    val liveStats by com.camring.net.LivePlayer.stats.collectAsState()
    val liveStreaming by com.camring.net.LivePlayer.streaming.collectAsState()
    val liveJpeg by com.camring.net.LivePlayer.jpeg.collectAsState()
    // 解码器吐出的真实尺寸，给取景页做等比信箱（0 表示还没解出第一帧）
    val liveSize by com.camring.net.LivePlayer.videoSize.collectAsState()
    val recording by CameraSession.recording.collectAsState()

    /** 视频是从相机相册点进来的（看完回相册而不是回表盘）。 */
    var videoFromCamera by remember { mutableStateOf(false) }

    /** 拍摄档位。录像要起一个计时器，所以状态提到这里。 */
    var captureMode by remember { mutableStateOf(CaptureMode.PHOTO) }
    var recSeconds by remember { mutableIntStateOf(0) }

    // 起录 / 停录 / 切档的进行态，全部来自 CameraSession（它才知道相机回了什么）
    val recBusy by CameraSession.recBusy.collectAsState()
    val modeBusy by CameraSession.modeBusy.collectAsState()

    /**
     * 录像计时。
     *
     * **以相机的 `2016` 为准**，本地只管在两次回读之间把秒数滚起来 ——
     * 全本地数的话，起录确认晚 2 秒、断流重连一次，表上的时间就和相机对不上了；
     * 全远程的话每秒一条 HTTP，又会去抢取景的带宽。折中：本地每秒 +1，
     * 每 5 秒和相机对一次表。
     */
    LaunchedEffect(recording) {
        if (!recording) {
            recSeconds = 0
            return@LaunchedEffect
        }
        recSeconds = CameraSession.recSeconds.value
        var ticks = 0
        while (true) {
            delay(1000)
            recSeconds += 1
            ticks++
            if (ticks % 5 == 0) {
                val real = CameraSession.refreshRecState()
                if (real > 0) recSeconds = real
            }
        }
    }

    /** 取景页那条「正在…」提示：一次只可能有一件事在等。 */
    val liveBusy = when {
        modeBusy -> "正在切到${if (captureMode == CaptureMode.VIDEO) "录像" else "拍照"}模式…"
        recBusy && recording -> "正在停止录像…"
        recBusy -> "正在开始录像…"
        else -> ""
    }

    /**
     * 取景只在这一页开着。554 的 RTSP 会话是独占的，而且相机的编码器
     * 一直推流很烫 —— 走开必须 TEARDOWN，不然回到这一页反而连不上。
     */
    LaunchedEffect(route) {
        // 取景页开着的时候，后台的翻页/缩略图一律让路：相机是单线程 HTTP，
        // 一页列表要 1 秒多，几条翻页下去画面就成幻灯片了（真机日志有据）。
        CameraSession.quiet = route == Route.CameraLive
        if (route == Route.CameraLive && CameraSession.isDirect()) {
            com.camring.net.LivePlayer.preferredPath = settings.livePath
            com.camring.net.LivePlayer.start(CameraSession.liveHost())
            // 相机可能在我们进来之前就已在录（上次没停干净），先读一次状态
            scope.launch {
                delay(1500)
                if (CameraSession.isDirect()) CameraSession.refreshRecState()
            }
        } else {
            com.camring.net.LivePlayer.stop()
        }
    }

    DisposableEffect(Unit) {
        onDispose { com.camring.net.LivePlayer.stop() }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        items = LocalMedia.list(context)
    }

    BackHandler(enabled = route != Route.Pager) { route = Route.Pager }

    val localBytesText = LocalMedia.humanBytes(items.sumOf { it.sizeBytes })

    /**
     * 连相机。走真实链路：SDK init → connect → 拉列表。
     */
    fun connect() {
        if (connecting) return
        // 手指先有一下：按钮按下去到出结果之间隔 2–8 秒，
        // 没有任何即时反馈的话，用户会以为这一下没点上，于是一路连点。
        haptics.tick()
        scope.launch {
            connecting = true
            connError = null
            connDetail = null
            val r = CameraSession.connect(context, settings.cameraHost)
            connecting = false
            if (r.ok) {
                // 已连接状态下点「重新检测」，界面本来就不会有任何变化
                //（地址没变、数量没变）—— 之前这里什么都不说，
                // 用户以为是空按钮。现在至少有一句「确实跑到相机那边了」。
                haptics.confirm()
                Toast.makeText(context, "检测完成 · 相机在线", Toast.LENGTH_SHORT).show()
                connected = true
                cameraFiles = r.files.map { it.toUi() }
                moreJob?.cancel()
                moreJob = scope.launch {
                    CameraSession.restFlow(r.files).collect { list ->
                        cameraFiles = list.map { it.toUi() }
                    }
                    // 列表补齐后顺手把参数表取回来（只读）：
                    // 相机自己会给出「参数名 → cmd → 可选值」和「当前值」两张表，
                    // 参数页是完全照它们渲染的，没有任何硬编码项。
                    CameraSession.loadParams()
                    CameraSession.probeParams()
                }
            } else {
                haptics.reject()
                connected = false
                connError = r.message
                connDetail = r.detail
                Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 重拉相机列表。连上之后发现相册是空的，就靠它再试一次。 */
    fun reload() {
        if (connecting) return
        scope.launch {
            connecting = true
            val r = CameraSession.connect(context, settings.cameraHost)
            connecting = false
            if (r.ok) {
                cameraFiles = r.files.map { it.toUi() }
                connected = true
                moreJob?.cancel()
                moreJob = scope.launch {
                    CameraSession.restFlow(r.files).collect { list ->
                        cameraFiles = list.map { it.toUi() }
                    }
                    // 列表补齐后顺手把参数表取回来（只读）：
                    // 相机自己会给出「参数名 → cmd → 可选值」和「当前值」两张表，
                    // 参数页是完全照它们渲染的，没有任何硬编码项。
                    CameraSession.loadParams()
                    CameraSession.probeParams()
                }
            } else {
                connError = r.message
                connDetail = r.detail
            }
        }
    }

    /**
     * 只补第一屏（60 条）。
     *
     * 拍照/录像刚结束时用：新文件一定在列表最前面，没必要为了它把 900 多张
     * 重新翻一遍（那是半分钟）。已加载的旧条目原样保留在后面。
     */
    fun refreshHead() {
        scope.launch {
            val head = runCatching { CameraSession.list(60) }.getOrDefault(emptyList())
                .map { it.toUi() }
            if (head.isEmpty()) return@launch
            val names = head.map { it.name }.toHashSet()
            cameraFiles = head + cameraFiles.filter { it.name !in names }
        }
    }

    /**
     * 快门。
     *
     * 直连模式下**先发真的快门命令**：`cmd=2017`（snapshot，拿当前传感器帧），
     * 失败再试 `cmd=1001`（take photo，完整流程）。两个编号都是从
     * `libadselink.so`(arm64) 的日志串 `linksdk cmd: snapshot` / `take photo`
     * 与立即数配对里读出来的，不是猜的。
     *
     * 两条都失败（相机忙、卡满）才退到「存当前取景帧」—— 预览分辨率，
     * 但至少是用户看到的那一帧，不是程序画的图。
     *
     * 发完命令立刻回列表等新文件；等到了就把相机的缩略图拉下来当相册封面，
     * 拉不到再用本地帧，这样相册里点开还是原图。
     */
    fun capture() {
        if (capturing) return
        scope.launch {
            capturing = true
            val remote = if (CameraSession.isDirect()) {
                runCatching { CameraSession.shoot() }.getOrDefault(false)
            } else {
                false
            }
            if (remote) {
                // 相机受理了，等它落盘。8 秒内没出来就不等了，UI 别卡着
                val shot = runCatching { CameraSession.awaitNewShot(8_000) }.getOrNull()
                if (shot != null) {
                    cameraFiles = (listOf(shot.toUi()) + cameraFiles.filter { it.name != shot.name })
                    Toast.makeText(context, "已拍摄", Toast.LENGTH_SHORT).show()
                    capturing = false
                    return@launch
                }
                Toast.makeText(context, "相机受理了，但没等到文件", Toast.LENGTH_SHORT).show()
            } else {
                // 快门命令没被受理就直说。以前这里会存一张程序画的图冒充照片，
                // 用户以为拍到了，导出来才发现是假图 —— 比失败恶劣得多。
                Toast.makeText(context, "快门失败：相机没响应", Toast.LENGTH_SHORT).show()
            }
            capturing = false
        }
    }

    // 看图、取景、相机文件预览这几页要沉浸，不显示系统时间
    val showClock = route !is Route.Viewer &&
        route != Route.CameraLive &&
        route !is Route.CameraPreview

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {

        /**
         * 页面转场（照官方 anim XML，见 [NAV_MS]）。
         *
         * 前进：新页从右侧 1/3 处推入并压在旧页上，旧页整页右移让开 ——
         * 两段同向，是 shared-axis-X 的「往前翻」。
         *
         * 返回：**不做横向位移**。侧滑返回的过程中，子页已经被
         * `SwipeToDismissBox` 送到屏幕外了；这时再来一段 translateX，
         * 会把已经出屏的页面「拽回中间再飞出去」闪一下。所以退回只做淡出。
         *
         * `SizeTransform(clip = false)` 是必须的：默认会裁剪到容器尺寸，
         * 圆屏上滑入过程中内容会被切出一个直角。
         */
        // 整个导航只有一个 SwipeToDismissBox：前景是栈顶，背景是上一层。
        // 这就是 Wear 官方的导航模型（腕音用的也是它）—— 背景是**真页面**，
        // 拖动时露出来的就是它，松手后它原地变成前景，中间没有任何一帧是空的。
        val dismissState = rememberSwipeToDismissBoxState(
            confirmStateChange = { it == SwipeToDismissValue.Dismissed },
        )

        // 进入动画：只有压新层时才播。返回时 token 不变，所以退回不播 ——
        // 那一刻手势已经把上层送走了，再补一段位移会把人拽回来。
        val enter = remember { Animatable(1f) }
        LaunchedEffect(nav.enterToken) {
            if (nav.enterToken == 0) {
                enter.snapTo(1f)
                return@LaunchedEffect
            }
            enter.snapTo(0f)
            enter.animateTo(1f, tween(NAV_MS, easing = NavInEasing))
        }

        val below = nav.below
        val top = nav.route
        // 当前页能不能被划走。看图页自己会把它设成 false（它左右滑是翻图）
        val swipeEnabled = remember { mutableStateOf(true) }

        SwipeToDismissBox(
            onDismissed = {
                // 相册多选时，第一次右滑只退出多选，不离开页面
                if (top == Route.CameraAlbum && selecting) {
                    selecting = false
                    selectedNames.value = emptySet()
                } else {
                    nav.pop()
                }
            },
            state = dismissState,
            backgroundKey = below ?: "root",
            contentKey = top,
            userSwipeEnabled = below != null && swipeEnabled.value,
            modifier = Modifier.fillMaxSize(),
        ) { isBg ->
            if (isBg && below == null) {
                // 根上没有下一层：画主题底色，别让手指拖出一块透明
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
            } else {
                CompositionLocalProvider(
                    LocalLayerIsTop provides !isBg,
                    LocalSwipeBackEnabled provides swipeEnabled,
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                // 背景不参与进入动画；前景从右侧 1/3 推入
                                translationX =
                                    if (isBg) 0f else (1f - enter.value) * size.width / 3f
                            },
                    ) {
                        when (val r = if (isBg) below!! else top) {
                    Route.Pager -> PagerHost(
                        initialPage = page,
                        onPageChanged = { page = it },
                        onClockFold = { clockFold = it },
                        connected = connected,
                        serviceName = "CAM_5G",
                        cameraCount = cameraFiles.size,
                        localCount = items.size,
                        localBytesText = localBytesText,
                        items = items,
                        settings = settings,
                        settingsRev = settingsRev,
                        onOpenConnection = { route = Route.Connection },
                        onOpenViewer = { index ->
                            // 视频不走看图页 —— ViewerScreen 只认位图，点视频会是一片黑。
                            val it = items.getOrNull(index)
                            route = if (it != null && it.isVideo) {
                                videoFromCamera = false
                                Route.Video(it.file.absolutePath)
                            } else {
                                Route.Viewer(index)
                            }
                        },
                        onEditHost = { route = Route.HostPicker },
                        onToggleMotion = { settings.autoMotionPhoto = it; touchSettings() },
                        onToggleKeepVideo = { settings.keepOriginalVideo = it; touchSettings() },
                        onToggleHaptics = {
                            settings.haptics = it
                            touchSettings()
                            // 打开时立刻震一下，让人知道「就是这个手感」
                            if (it) haptics.confirm()
                        },
                        logBytesText = logBytesText,
                        onExportLog = {
                            scope.launch {
                                // 只导日志文件，不再现场跑诊断 —— 探测要几十秒，
                                // 而「连上之后抓不到过程」这个痛点，日志本身已经解决了。
                                val text = withContext(Dispatchers.IO) {
                                    buildString {
                                        append("CamRing 运行日志\n")
                                        append("导出时间: ")
                                        append(
                                            java.text.SimpleDateFormat(
                                                "yyyy-MM-dd HH:mm:ss", Locale.US
                                            ).format(java.util.Date())
                                        )
                                        append('\n')
                                        append("相机: ").append(settings.cameraHost)
                                        append("  直连=").append(CameraSession.isDirect())
                                        append("  取景路径=").append(settings.livePath.ifBlank { "（未定）" })
                                        append('\n')
                                        append("日志文件: ").append(com.camring.data.CamLog.dirPath())
                                        append("  共 ").append(com.camring.data.CamLog.sizeText())
                                        append("\n\n")
                                        append(com.camring.data.CamLog.readTail(400_000))
                                    }
                                }
                                val name = "CamRing-log-" +
                                    java.text.SimpleDateFormat("MMdd-HHmm", Locale.US)
                                        .format(java.util.Date()) + ".txt"
                                val uri = MediaExport.exportText(context, name, text)
                                if (uri == null) {
                                    Toast.makeText(context, "导出失败", Toast.LENGTH_SHORT).show()
                                } else {
                                    MediaExport.share(context, uri, "text/plain")
                                }
                            }
                        },
                        onClearCache = {
                            scope.launch {
                                val freed = withContext(Dispatchers.IO) {
                                    var n = com.camring.data.CamLog.clear()
                                    // 传输中断留下的 .part 也一起清掉，照片本体不动
                                    val dir = LocalMedia.dir(context)
                                    dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach {
                                        n += it.length()
                                        it.delete()
                                    }
                                    // 缩略图缓存是纯内存的，顺手放掉
                                    CameraSession.clearThumbs()
                                    n
                                }
                                logRev++
                                Toast.makeText(
                                    context,
                                    "已清理 " + LocalMedia.humanBytes(freed),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    )

                    Route.Connection -> SwipeBack(onBack = { route = Route.Pager }) {
                        ConnectionScreen(
                            connected = connected,
                            serviceName = "CAM_5G",
                            host = settings.cameraHost,
                            cameraCount = cameraFiles.size,
                            cameraBytesText = LocalMedia.humanBytes(cameraFiles.sumOf { it.sizeBytes }),
                            onBrowse = {
                                if (!connected) connect() else route = Route.CameraAlbum
                            },
                            onLiveView = { route = Route.CameraLive },
                            onRecheck = { connect() },
                            onBack = { route = Route.Pager },
                            onProtocol = { route = Route.Protocol },
                            busy = connecting,
                            error = connError,
                            detail = connDetail,
                        )
                    }

                    Route.Protocol -> SwipeBack(onBack = { route = Route.Connection }) {
                        var exportHint by remember { mutableStateOf("") }
                        ProtocolScreen(
                            lines = NovatekClient.traceText(),
                            onBack = { route = Route.Connection },
                            exportHint = exportHint,
                            onExport = {
                                scope.launch {
                                    exportHint = "正在生成…"
                                    val text = runCatching { CameraSession.diagnose(context) }
                                        .getOrElse { "生成失败：${it.message}" }
                                    val name = "CamRing-diag-" +
                                        java.text.SimpleDateFormat("MMdd-HHmm", java.util.Locale.US)
                                            .format(java.util.Date()) + ".txt"
                                    val uri = com.camring.data.MediaExport.exportText(context, name, text)
                                    exportHint = if (uri != null) {
                                        // 直接弹分享，省得用户再去下载目录里翻
                                        val ok = com.camring.data.MediaExport.share(context, uri, "text/plain")
                                        if (ok) "已生成 $name，选择发送目标即可" else "已存到 下载/CamRing/$name"
                                    } else {
                                        "导出失败，只能截图了"
                                    }
                                }
                            },
                        )
                    }

                    Route.CameraAlbum -> SwipeBack(onBack = {
                        if (selecting) {
                            selecting = false
                            selectedNames.value = emptySet()
                        } else {
                            route = Route.Connection
                        }
                    }) {
                        CameraAlbumScreen(
                            files = cameraFiles,
                            loading = connecting,
                            filter = filter,
                            onFilter = {
                                filter = it
                                // 换筛选后勾上的文件可能不在当前列表里，多选整体退出
                                if (selecting) {
                                    selecting = false
                                    selectedNames.value = emptySet()
                                }
                            },
                            layout = albumLayout,
                            onLayoutChange = {
                                albumLayout = it
                                settings.albumLayout = it.name
                            },
                            onReload = { reload() },
                            selectionMode = selecting,
                            selected = selectedNames.value,
                            onToggleSelect = { file ->
                                val cur = selectedNames.value
                                selectedNames.value =
                                    if (file.name in cur) cur - file.name else cur + file.name
                            },
                            onEnterSelection = { file ->
                                selecting = true
                                selectedNames.value = setOf(file.name)
                            },
                            onExitSelection = {
                                selecting = false
                                selectedNames.value = emptySet()
                            },
                            onDownloadSelected = {
                                if (selectedNames.value.isNotEmpty()) {
                                    val queue = cameraFiles.filter { it.name in selectedNames.value }
                                    selecting = false
                                    selectedNames.value = emptySet()
                                    route = Route.Transfer(queue)
                                }
                            },
                            onDeleteSelected = { confirmDelete = true },
                            onPick = { file ->
                                // 点 = 看，长按多选才是「下载」—— 900 多张里翻，
                                // 谁也不想为了看一眼先存一份到手表
                                route = Route.CameraPreview(file)
                            },
                        )

                        // 删除确认：叠在相册上，不换路由 —— 取消之后还是原来那个滚动位置
                        ConfirmOverlay(
                            visible = confirmDelete,
                            title = "从相机删除 ${selectedNames.value.size} 个文件？",
                            message = "删的是相机存储卡上的原文件，手表这边不会留副本，也无法恢复",
                            confirmLabel = "删除",
                            onConfirm = {
                                confirmDelete = false
                                val targets = cameraFiles.filter { it.name in selectedNames.value }
                                selecting = false
                                selectedNames.value = emptySet()
                                scope.launch {
                                    // ?del=1 一次只能删一个，没有批量参数
                                    val gone = mutableSetOf<String>()
                                    for (f in targets) {
                                        if (CameraSession.deleteRemote(f.downloadUrl)) gone += f.name
                                    }
                                    haptics.confirm()
                                    // 先从列表里拿掉：相机那边已经没了，留着这一行
                                    // 用户会以为没删成功，再点一次就是失败
                                    cameraFiles = cameraFiles.filter { it.name !in gone }
                                    val failed = targets.size - gone.size
                                    Toast.makeText(
                                        context,
                                        when {
                                            failed == 0 -> "已从相机删除 ${gone.size} 个文件"
                                            gone.isEmpty() ->
                                                "相机不接受删除（固件可能禁止了，或当前是 SDK 模式）"
                                            else -> "删除 ${gone.size} 个，$failed 个失败"
                                        },
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            },
                            onDismiss = { confirmDelete = false },
                        )
                    }

                    is Route.CameraPreview -> SwipeBack(onBack = { route = Route.CameraAlbum }) {
                        CameraPreviewScreen(
                            file = r.file,
                            onBack = { route = Route.CameraAlbum },
                            onPlayVideo = { path ->
                                // 记住从哪来：看完要回相机相册，不是回表盘
                                videoFromCamera = true
                                route = Route.Video(path)
                            },
                            onSaved = { name ->
                                Toast.makeText(context, "已保存 $name", Toast.LENGTH_SHORT).show()
                            },
                        )
                    }

                    Route.CameraLive -> SwipeBack(onBack = { route = Route.Connection }) {
                        CameraLiveScreen(
                            onClose = { route = Route.Connection },
                            onOpenGallery = {
                                if (items.isNotEmpty()) route = Route.Viewer(0)
                            },
                            onCapture = { capture() },
                            status = liveStatus,
                            stats = liveStats,
                            streaming = liveStreaming,
                            jpegFrame = liveJpeg?.asImageBitmap(),
                            // 尺寸没出来之前按 16:9 占位，不会先铺满再跳
                            aspect = if (liveSize.first > 0 && liveSize.second > 0) {
                                liveSize.first.toFloat() / liveSize.second
                            } else {
                                16f / 9f
                            },
                            // 这台相机没有 WiFi 变焦命令（官方目录/菜单树/App 三处都查过），
                            // 所以倍率只管取景页的画面裁切，不去动相机。
                            zoomIsReal = false,
                            onRetry = { com.camring.net.LivePlayer.restart() },
                            onOpenParams = { route = Route.Params },
                            mode = captureMode,
                            onModeChange = { want ->
                                captureMode = want
                                // 录像是相机上另一个工作模式：切档必须真的发 3001，
                                // 否则快门那条 2001 会被回 -22（真机就是这样）。
                                // 相机重建管线要 4–6 秒，期间 UI 显示「正在切换」，
                                // 取景流由 setCaptureMode 在相机恢复应答之后重开。
                                scope.launch {
                                    val ok = CameraSession.setCaptureMode(
                                        if (want == CaptureMode.PHOTO) 0 else 1
                                    )
                                    if (!ok) {
                                        // 切失败就把开关拨回去，别让 UI 停在假状态上
                                        captureMode =
                                            if (want == CaptureMode.VIDEO) CaptureMode.PHOTO
                                            else CaptureMode.VIDEO
                                        haptics.reject()
                                        Toast.makeText(
                                            context,
                                            "相机不接受切换到${if (want == CaptureMode.PHOTO) "拍照" else "录像"}模式",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    } else {
                                        // 切成功：一下重的。用户按完开关常常不看屏幕，
                                        // 这一下就是「已经切过去了」的确认。
                                        haptics.confirm()
                                    }
                                }
                            },
                            recording = recording,
                            recSeconds = recSeconds,
                            busy = liveBusy,
                            onToggleRecord = {
                                scope.launch {
                                    if (recording) {
                                        val stopped = CameraSession.stopRecord()
                                        haptics.confirm()
                                        // 停录后相机要收尾写文件（关 mp4 的 moov），给它点时间
                                        delay(1200)
                                        refreshHead()
                                        if (!stopped) {
                                            Toast.makeText(context, "相机没有停下，再按一次试试", Toast.LENGTH_SHORT).show()
                                        }
                                    } else {
                                        val r = CameraSession.startRecord()
                                        // 成功不再弹 Toast：快门变红 + 计时出现 + 这一下震动
                                        // 就是最好的反馈。失败才说话。
                                        if (r.ok) haptics.confirm() else haptics.reject()
                                        if (!r.ok) {
                                            Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            },
                        )
                    }

                    Route.Params -> SwipeBack(onBack = { route = Route.CameraLive }) {
                        ParamScreen(onBack = { route = Route.CameraLive })
                    }

                    Route.HostPicker -> SwipeBack(onBack = { route = Route.Pager }) {
                        HostPickerScreen(
                            current = settings.cameraHost,
                            onPick = {
                                settings.cameraHost = it
                                touchSettings()
                                route = Route.Pager
                            },
                            onBack = { route = Route.Pager },
                        )
                    }

                    is Route.Video -> VideoScreen(
                        path = r.path,
                        onClose = {
                            route = if (videoFromCamera) Route.CameraAlbum else Route.Pager
                            videoFromCamera = false
                        },
                    )

                    is Route.Viewer -> ViewerScreen(
                        items = items,
                        startIndex = r.startIndex,
                        onBack = { route = Route.Pager },
                        onDelete = { item ->
                            item.file.delete()
                            items = LocalMedia.list(context)
                            if (items.isEmpty()) route = Route.Pager
                        },
                        onShare = { item ->
                            scope.launch {
                                val r2 = withContext(Dispatchers.IO) {
                                    MediaExport.export(context, item.file)
                                }
                                if (r2 == null) {
                                    Toast.makeText(context, "导出失败", Toast.LENGTH_SHORT).show()
                                } else {
                                    MediaExport.share(context, r2)
                                }
                            }
                        },
                    )

                    is Route.Transfer -> SwipeBack(onBack = { route = Route.Pager }) {
                        // 进度与速度用 StateFlow，因为 `CameraSession.download`
                        // 的回调在 IO 线程；直接写 mutableStateOf 会跨线程动快照。
                        val prog = remember { MutableStateFlow(0f) }
                        val progress by prog.collectAsState()
                        val spd = remember { MutableStateFlow("准备中") }
                        val speedText by spd.collectAsState()
                        var index by remember { mutableIntStateOf(1) }
                        var failure by remember { mutableStateOf<String?>(null) }
                        var name by remember { mutableStateOf(r.queue.firstOrNull()?.name ?: "") }

                        LaunchedEffect(r) {
                            val dir = LocalMedia.dir(context)
                            var saved = 0
                            var lastErr: String? = null
                            for ((i, f) in r.queue.withIndex()) {
                                index = i + 1
                                name = f.name
                                prog.value = 0f
                                if (f.downloadUrl.isBlank()) {
                                    lastErr = "没有下载地址"
                                    continue
                                }
                                val dest = File(dir, f.name)
                                var lastP = 0f
                                var lastT = System.currentTimeMillis()
                                val ok = withContext(Dispatchers.IO) {
                                    CameraSession.download(f.downloadUrl, dest) { p ->
                                        prog.value = p
                                        val now = System.currentTimeMillis()
                                        if (now - lastT >= 400) {
                                            val dt = (now - lastT) / 1000.0
                                            val db = ((p - lastP) * f.sizeBytes).toLong()
                                            if (dt > 0 && db > 0) {
                                                spd.value = LocalMedia.humanBytes((db / dt).toLong()) + "/s"
                                            }
                                            lastP = p
                                            lastT = now
                                        }
                                    }
                                }
                                val good = ok && dest.length() > 0
                                if (good) {
                                    saved++
                                    // 落到系统相册（Pictures/CamRing）。手表上没有文件管理器，
                                    // 只写私有目录的话用户永远找不到 —— 这是「照片不见了」的一半原因。
                                    withContext(Dispatchers.IO) {
                                        runCatching { MediaExport.export(context, dest) }
                                    }
                                } else {
                                    runCatching { dest.delete() }
                                    lastErr = "「${f.name}」传输失败"
                                }
                            }
                            items = LocalMedia.list(context)
                            prog.value = 1f
                            if (saved > 0) {
                                spd.value = "已完成"
                                delay(500)
                                Toast.makeText(
                                    context,
                                    "已保存 $saved 张到「相册 / CamRing」",
                                    Toast.LENGTH_LONG,
                                ).show()
                                // 传的是视频就直接放 —— 「相机相册里看不了视频」这个痛点
                                // 就在这一步闭掉：下完立刻能看，不用再回相册里找。
                                val vid = r.queue.firstOrNull { it.isVideo }
                                val vf = vid?.let { File(dir, it.name) }
                                page = 1
                                route = if (vf != null && vf.exists() && vf.length() > 0) {
                                    videoFromCamera = true
                                    Route.Video(vf.absolutePath)
                                } else {
                                    Route.Pager
                                }
                            } else {
                                failure = lastErr ?: "没有可传输的文件"
                                spd.value = "失败"
                            }
                        }

                        TransferScreen(
                            fileName = name,
                            currentIndex = index,
                            totalCount = r.queue.size,
                            progress = progress,
                            speedText = speedText,
                            error = failure,
                            onCancel = { route = Route.Pager },
                        )
                    }
                        }
                    }
                }
            }
        }

        // 全局时钟：三页共用一个实例。
        // 弧形时钟的坐标系以「屏幕宽为边长的正方形」为基准，弧顶贴着屏幕上沿，
        // 所以必须是全屏 Canvas —— 给一个「合适高度」的盒子反而会把弧画歪。
        if (showClock) {
            ArcClock(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationY = -clockFoldAnim * 30.dp.toPx()
                        alpha = 1f - clockFoldAnim
                    },
            )
        }
    }
}

/** 二级页统一外壳：从左边缘右滑返回（整页平移，不缩放）。 */
@Composable
private fun SwipeBack(onBack: () -> Unit, content: @Composable () -> Unit) {
    com.camring.ui.component.SwipeBackContainer(onBack = onBack) { content() }
}

/** 三页横向翻页 + 常驻指示器。 */
@Composable
private fun PagerHost(
    initialPage: Int,
    onPageChanged: (Int) -> Unit,
    onClockFold: (Float) -> Unit,
    connected: Boolean,
    serviceName: String,
    cameraCount: Int,
    localCount: Int,
    localBytesText: String,
    items: List<MediaItem>,
    settings: Settings,
    settingsRev: Int,
    onOpenConnection: () -> Unit,
    onOpenViewer: (Int) -> Unit,
    onEditHost: () -> Unit,
    onToggleMotion: (Boolean) -> Unit,
    onToggleKeepVideo: (Boolean) -> Unit,
    onToggleHaptics: (Boolean) -> Unit,
    logBytesText: String,
    onExportLog: () -> Unit,
    onClearCache: () -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { 3 })
    val scope = rememberCoroutineScope()

    LaunchedEffect(pagerState.currentPage) {
        onPageChanged(pagerState.currentPage)
        // 切页时把表冠的累积值清掉。一级页不吃表冠，
        // 不清的话在 P2 转两下切到 P3，残留的位移会让设置页一进去就跳。
        RotaryHub.reset()
    }

    Box(Modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { index ->
            when (index) {
                0 -> HomeScreen(
                    connected = connected,
                    serviceName = serviceName,
                    cameraCount = cameraCount,
                    localCount = localCount,
                    localBytesText = localBytesText,
                    onOpenConnection = onOpenConnection,
                    onOpenAlbum = {
                        scope.launch { pagerState.animateScrollToPage(1) }
                    },
                )

                1 -> AlbumScreen(
                    items = items,
                    onOpen = onOpenViewer,
                    onClockFold = onClockFold,
                    rotaryEnabled = pagerState.currentPage == 1,
                )

                else -> {
                    @Suppress("UNUSED_EXPRESSION")
                    settingsRev // 仅用于强制刷新设置页
                    SettingsScreen(
                        settings = settings,
                        usedBytesText = LocalMedia.humanBytes(
                            LocalMedia.totalBytes(androidx.compose.ui.platform.LocalContext.current)
                        ),
                        onEditHost = onEditHost,
                        logBytesText = logBytesText,
                        onExportLog = onExportLog,
                        onClearCache = onClearCache,
                        onToggleMotion = onToggleMotion,
                        onToggleKeepVideo = onToggleKeepVideo,
                        onToggleHaptics = onToggleHaptics,
                        rotaryEnabled = pagerState.currentPage == 2,
                    )
                }
            }
        }

        // 底部渐隐：圆屏最后一行一定会被弧线切到，垫一层到背景色的过渡，
        // 让"内容还在下面"看起来是设计，而不是被裁掉
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(50.dp)
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(
                            androidx.compose.ui.graphics.Color.Transparent,
                            MaterialTheme.colorScheme.background,
                        )
                    )
                )
        )

        // 指示点：挂在屏幕正下方的圆弧上（官方 `RoundCanvasTransformer` 的排布），
        // 半径 3dp、间隔 5°、离当前页越远越小 —— 常量全部来自 `hey_wear_page_indicator_*`。
        // 它自己是一块全屏 Canvas，位置由圆弧算出来，不需要 align/padding。
        ArcPageIndicator(
            count = 3,
            position = pagerState.currentPage + pagerState.currentPageOffsetFraction,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** 把 SDK 的 CamFile 映射成 UI 层的 CameraFile；URL 在这里补成完整地址。 */
private fun LinkBridge.CamFile.toUi(): CameraFile = CameraFile(
    name = name ?: "未命名",
    sizeBytes = size,
    isVideo = type == LinkBridge.TYPE_VIDEO,
    isLive = type == LinkBridge.TYPE_LIVE,
    downloadUrl = CameraSession.resolveUrl(downloadUrl).orEmpty(),
    thumbUrls = thumbUrls.mapNotNull { CameraSession.resolveUrl(it) },
    liveVideoUrl = CameraSession.resolveUrl(liveVideoUrl),
)

private fun demoCameraFiles(): List<CameraFile> = listOf(
    CameraFile("IMG_2841.JPG", 4_509_696L, isVideo = false, isLive = true, downloadUrl = ""),
    CameraFile("VID_2840.MP4", 19_503_104L, isVideo = true, isLive = false, downloadUrl = ""),
    CameraFile("IMG_2839.JPG", 3_984_588L, isVideo = false, isLive = false, downloadUrl = ""),
    CameraFile("IMG_2838.JPG", 4_299_000L, isVideo = false, isLive = false, downloadUrl = ""),
    CameraFile("VID_2837.MP4", 12_708_864L, isVideo = true, isLive = false, downloadUrl = ""),
)
