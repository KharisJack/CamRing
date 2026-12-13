package com.camring.net

import android.content.Context
import android.net.Network
import android.util.Log
import com.camring.bridge.LinkBridge
import com.camring.data.CamLog
import com.camring.data.CameraFile
import com.camring.data.Settings
import com.camring.net.rtsp.RtspProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 真实的相机会话：`LinkBridge`（原厂 so）+ `CameraNetBinder`（网络选择与绑定）。
 *
 * ## 连接顺序照抄原厂，但**网络那一层推倒重来**
 *
 * 反编译得到的协议链路（`ConnectionPresenter`）没变：
 *
 * ```
 * App 启动      Link.init()          // requestNetwork(去掉 INTERNET) 在这里发起
 * 用户点连接    bindProcessToNetwork(sticky wifi)
 *               timeSync()           // 握手，code==0 才继续
 *               connect()            // code==0 && data==2 才算连上
 * ```
 *
 * 变的是「粘哪个 wifi」这件事的算法。真机上 `bind=fail` 说明只取
 * `getAllNetworks()[0]` 去绑是不够的 —— 那个网络可能已经失效，也可能是别的 Wi-Fi。
 * 现在改成：**先把每个 Wi-Fi 网络都用单 socket 探一遍相机端口，谁能通就绑谁**，
 * 再把选中的 Network 强写进 `Link.lksg`（native 只认这个字段）。
 *
 * ## 诊断串
 *
 * `Result.detail` 固定三行、每行不超过 20 字，连不上时直接显示在连接页上：
 *
 * ```
 * 192.168.1.254 绑失败
 * 8192通 80拒绝 HTTP200
 * 握手10700 连接-1/-1
 * ```
 */
object CameraSession {

    private const val TAG = "CameraSession"

    private const val STATE_CONNECTED = 2

    /** LINK_DIR_PHOTO */
    private const val DIR_PHOTO = 0

    /** LINK_DIR_VIDEO */
    private const val DIR_VIDEO = 1

    /** LINK_DIR_EVENT（实况/事件目录，部分固件把短视频放这里） */
    private const val DIR_EVENT = 2

    /**
     * 一次请求多少条。
     *
     * 30 是固件回执建议的 `count` 起步值 —— **它不是「总共只有 30 个文件」**。
     * 之前把它当成列表上限，`out.size >= limit` 一到 30 就 return，
     * 于是 100 张的卡也只显示 30 张。现在它只决定单页大小，翻页由
     * `fetchHttp` 按「本页不足一页」自己判断。
     */
    private const val PAGE_SIZE = 60

    /** 最多翻多少页。600 / 30 = 20 页，纯保护，正常相机走不到。 */
    private const val MAX_PAGES = 20

    /**
     * 视频目录最多翻几页。
     *
     * 照片动辄几百张要 10 页，视频一般几十条就到底了；给 6 页（360 条）
     * 足够，也免得一个塞满短片子的卡把首屏拖成 10 秒。
     */
    private const val MAX_VIDEO_PAGES = 6

    /** 列表硬上限（保护性）。不是「目标数量」，只是防止相机回包异常时死循环。 */
    private const val MAX_FILES = 600

    data class Result(
        val ok: Boolean,
        val message: String,
        val files: List<LinkBridge.CamFile> = emptyList(),
        /**
         * 三行诊断，例如 `192.168.1.254 绑失败 / 8192通 80拒绝 HTTP200 / 握手10700 连接-1/-1`。
         * 真机连不上时，这三行比任何日志都直接。
         */
        val detail: String? = null,
    )

    @Volatile
    private var bridge: LinkBridge? = null

    @Volatile
    private var binder: CameraNetBinder? = null

    @Volatile
    private var baseHost: String = "192.168.1.254"

    /**
     * 上一次连接走的是哪条路。
     *
     * `true` = 直连相机 HTTP（[NovatekClient]），`false` = 原厂 so（[LinkBridge]）。
     * 相机那边只会说 HTTP，所以正常情况下都应该是 `true`；SDK 只作兜底。
     */
    @Volatile
    private var useHttp: Boolean = false

    @Volatile
    private var cameraNet: Network? = null

    /**
     * 取景流正在跑 = 相机那条单线程 HTTP 只能挤出很少的带宽。
     *
     * 真机日志里能看到代价：`GET cmd=3015&count=60` 一次要 1000–1700ms（12–16KB），
     * 而同一时间相机还在往 RTSP 里塞 640×368 的 H.264。后台再翻页 / 拉缩略图，
     * 取景就一顿一顿的 —— 用户的原话是「帧率极低」。
     *
     * 所以进取景页时把 [quiet] 打开，后台的翻页、缩略图自己让路；
     * 退出取景页再放开，列表继续补。
     */
    @Volatile
    var quiet: Boolean = false

    /**
     * `cmd=3031` 的 `order` 取值里「新文件在前」的那个。
     *
     * 固件读不出 order 的语义（回执标注「方向请实测」），所以连上时实测一次缓存。
     * 默认 0，校准跑不动也不影响功能，只是顺序可能反。
     */
    @Volatile
    private var listOrder: Int = 0

    /** 最近一次读到的相机录像/管线状态字（`cmd=3020`）。 */
    @Volatile
    private var recState: Int = -9999

    /** 人话版相机状态，给诊断行与提示用。 */
    fun stateText(): String = NovatekClient.recText(recState)

    /** 本次连接时本机的 IP。相机热点固定 `192.168.1.x`，别的网段就是连错了。 */
    /**
     * 取景流的人话状态，给取景页直接显示。
     *
     * 之前 8192 出问题时 App 一个字都不说，用户只看到程序画的占位场景，
     * 根本分不清是「没连上」「连上了但相机不推流」还是「有数据但切不出帧」。
     * 这三种的修法完全不同，所以必须让它说出来。
     */
    val liveStatus = kotlinx.coroutines.flow.MutableStateFlow("")

    @Volatile
    private var localIpText: String = ""

    /** 相机那个 Network，给 RTSP 的 socket 绑定用。 */
    fun cameraNetwork(): Network? = cameraNet

    /** 取景用的主机地址（已探测确认）。 */
    fun liveHost(): String = baseHost

    /** 记住上次打通的 RTSP 路径，下次连接直接命中，省掉十几条 DESCRIBE。 */
    fun saveLivePath(path: String) {
        val ctx = appCtx ?: return
        runCatching { Settings(ctx).livePath = path }
        CamLog.d("LIVE", "记住取景路径 " + path)
    }

    val ready: Boolean get() = useHttp || bridge?.isReady() == true

    /** 当前是否走直连。UI 用它决定「重连」按钮的文案。 */
    fun isDirect(): Boolean = useHttp

    private val baseHttp = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * 预热 SDK：只做 `init()`，不连接。
     *
     * 这一步必须在 App 启动时做，因为 `init()` 内部会发起
     * 「去掉 INTERNET 能力」的 Wi-Fi NetworkRequest，`onAvailable` 是异步的。
     * 等到用户点「连接」才 init 的话，`lksg` 还是 null 就 connect 了 —— 必失败。
     *
     * 阻塞调用，调用方自己放后台线程。
     */
    fun warmUp(context: Context) {
        val b = bridge ?: LinkBridge().also { bridge = it }
        val ok = runCatching { b.init(context.applicationContext) }.getOrDefault(false)
        Log.i(TAG, "warmUp=$ok err=${b.lastError}")
    }

    /**
     * 连相机：选网络 → 绑进程 → 改 lksg → 握手 → connect → 拉首屏列表。
     */
    suspend fun connect(
        context: Context,
        host: String,
        limit: Int = PAGE_SIZE,
    ): Result = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val ctx = context.applicationContext
        appCtx = ctx
        CamLog.section("连接相机 $host")
        val b = bridge ?: LinkBridge().also { bridge = it }
        if (!b.init(ctx)) {
            return@withContext Result(false, "SDK 初始化失败", detail = b.lastError)
        }

        val nb = binder ?: CameraNetBinder(ctx).also { binder = it }
        nb.acquireLocks()

        // 上一次尝试若停在 CONNECTING，native 里那份半死的会话会挡住新连接。
        // 断一次再重来，代价 250ms，比让用户点两遍强。
        if (b.getConnectionState() == 1) {
            b.disconnect()
            delay(250)
        }

        // ── 1. 相机 IP 以 DHCP 服务器地址为准 ────────────────────────────
        // 手表上实测是 192.168.1.254，不是默认配置里的 .1。写死 .1 会让 HTTP
        // 下载全部连不上，而 SDK 自己是通过 getDHCPServerIP() 拿这个值的。
        val srv = nb.serverText() ?: host
        baseHost = srv

        // 拿 169.254.x.x 说明 DHCP 没成功（固件里 DHCP 池只有 .33–.52 共 20 个，
        // 池满会回 "DHCPS: rejected discover, table full"）。这种情况下任何请求都
        // 必然超时，先在这里说清楚，别让用户对着「相机不响应」瞎猜。
        val localIp = nb.localIpText().orEmpty()
        localIpText = localIp
        if (localIp.startsWith("169.254")) {
            return@withContext Result(
                false,
                "没拿到 IP（相机 DHCP 池满，重启相机）",
                detail = "$srv 无IP\n$localIp\n相机池 .33–.52",
            )
        }

        val nets = nb.wifiNetworks()
        if (nets.isEmpty()) {
            return@withContext Result(
                false,
                "没有检测到 Wi-Fi",
                detail = "wifi 无 · 先在系统设置里连上相机热点",
            )
        }

        // ── 2. 逐个网络探测相机端口，谁能通就选谁 ────────────────────────
        var chosen: Network? = null
        var ports = arrayOf("er", "er", "er")
        var bestScore = -1
        for (n in nets) {
            val p = nb.probeCamera(n, srv)
            val score = score(p)
            Log.i(TAG, "网络 ${nb.netId(n)} 探测: ${p.joinToString("/")} score=$score")
            if (score > bestScore) {
                bestScore = score
                chosen = n
                ports = p
            }
            if (score >= 3) break
        }
        val net = chosen ?: nets[0]

        // ── 3. 绑进程，并读回内核态校验 ────────────────────────────────
        val bindRes = nb.bindTo(net)
        nb.setCameraNetwork(net)
        delay(120)

        // ── 4. HTTP 实测：相机到底活没活 ───────────────────────────────
        // 只用 80 判活。以前先试 8192，而 8192 在多数状态下根本不通，
        // 每次连接都白等一个 900ms 超时 —— 这是「连接慢」最直接的一笔。
        // 8192 通不通交给取景页自己去扫，别拖累连接。
        val http = nb.httpCode(net, srv, 80, "/")

        // ── 4b. 直连相机 HTTP：能直连就不碰 native ─────────────────────
        // 固件里相机只有 HTTP（hfs/80 出 XML，lviewd/8192 出 MJPEG），没有任何
        // 发现服务。只要 3014 回了 <Function>，就没必要再惊动那个在手表上恒回
        // 10700 的 native 状态机 —— 那条路的失败点在外面完全看不见。
        cameraNet = net
        // 每次重连都重新探形态：换了 WiFi / 相机重启后，之前锁定的形态可能不再适用。
        NovatekClient.resetListShape()
        val probe = NovatekClient.detect(
            net,
            listOf("192.168.1.254", srv, nb.gatewayText().orEmpty(), host),
        )
        if (probe.camera) {
            baseHost = probe.host
            useHttp = true
            // APP_STARTUP 门控的 cmd 号在固件里读不出来（表在运行期初始化），
            // 而只发查询类命令不触发门控 —— 所以这里一条启动命令都不发。
            listOrder = NovatekClient.calibrateOrder(net, probe.host)
            recState = NovatekClient.recState(net, probe.host)
            val files = fetchHttp(probe.host, limit, withVideo = false)
            Log.i(
                TAG,
                "直连成功 ${probe.host}，${files.size} 个文件（${probe.ms}ms）" +
                    " order=$listOrder 相机=${NovatekClient.recText(recState)}",
            )
            val cost = System.currentTimeMillis() - t0
            Log.i(TAG, "直连总耗时 ${cost}ms")
            CamLog.d(
                "CONN",
                "直连成功 " + probe.host + " 文件=" + files.size + " 耗时=" + cost +
                    "ms order=" + listOrder + " 相机=" + NovatekClient.recText(recState),
            )
            return@withContext Result(
                true,
                "已连接",
                files,
                detail = detail(srv, bindRes, ports, http, 0, 0, STATE_CONNECTED, b, files.size, cost),
            )
        }
        useHttp = false

        // ── 5. native 只认 Link.lksg，强写一次 ────────────────────────
        b.forceNetwork(net)
        if (!b.sdkHasNetwork()) {
            b.refreshNetwork()
            delay(300)
            b.forceNetwork(net)
        }

        // 已经连着（重复点「连接」）就不用再走一遍
        if (b.getConnectionState() == STATE_CONNECTED) {
            return@withContext okResult(b, limit, detail(srv, bindRes, ports, http, 0, 0, 2, b))
        }

        // ── 6. 握手 + connect ─────────────────────────────────────────
        var sync = -999
        var last = LinkBridge.ConnResult()

        for (i in 0 until 3) {
            sync = b.timeSync()
            Log.i(TAG, "timeSync[$i]=$sync")
            if (sync == 0) break
            delay(350)
        }

        if (sync == 0) {
            last = tryConnect(b)
            if (last.ok()) {
                return@withContext okResult(b, limit, detail(srv, bindRes, ports, http, sync, last.code, last.state, b))
            }
        } else {
            // ── 备选顺序：某些固件要求先 connect 建会话，再 timeSync ──
            // 原厂 App 是先 sync 后 connect，但那是手机固件；手表上这两种都试一遍
            // 只多花 1 秒，比让用户来回试要划算。
            Log.w(TAG, "timeSync 未通过($sync)，改试 connect → timeSync → connect")
            val pre = b.connectEx()
            delay(250)
            val sync2 = b.timeSync()
            if (sync2 == 0 || pre.code == 0) {
                sync = sync2
                last = tryConnect(b)
                if (last.ok()) {
                    return@withContext okResult(b, limit, detail(srv, bindRes, ports, http, sync, last.code, last.state, b))
                }
            } else {
                last = pre
            }
        }

        CamLog.d(
            "CONN",
            "连接失败：" + diagnose(ports, http, bindRes, sync) + " / " +
                detail(srv, bindRes, ports, http, sync, last.code, last.state, b).replace('\n', ' '),
        )
        Result(
            false,
            diagnose(ports, http, bindRes, sync),
            detail = detail(srv, bindRes, ports, http, sync, last.code, last.state, b),
        )
    }

    /** connect 最多试 3 次，期间轮询连接状态。 */
    private suspend fun tryConnect(b: LinkBridge): LinkBridge.ConnResult {
        var last = LinkBridge.ConnResult()
        for (i in 0 until 3) {
            last = b.connectEx()
            Log.i(TAG, "connect[$i]=$last")
            if (last.ok()) {
                return last
            }
            if (last.code == 0) {
                // 指令收下了，状态由 SDK 异步推进（ACTION_CONNECTION_STATE 广播）
                var waited = 0
                while (waited < 3000) {
                    delay(200)
                    waited += 200
                    if (b.getConnectionState() == STATE_CONNECTED) {
                        last.code = 0
                        last.state = STATE_CONNECTED
                        return last
                    }
                }
            }
            delay(350)
        }
        return last
    }

    /** 端口探测打分：通=3，拒绝=2（主机活着），被禁=1，超时/错误=0。 */
    private fun score(p: Array<String>): Int = when {
        p.any { it == "ok" } -> 3
        p.any { it == "ref" } -> 2
        p.any { it == "den" } -> 1
        else -> 0
    }

    private fun okResult(b: LinkBridge, limit: Int, detail: String): Result {
        val files = listInternal(b, limit)
        Log.i(TAG, "已连接，拉到 ${files.size} 个文件")
        return Result(true, "已连接", files, detail = detail)
    }

    /**
     * 三行诊断串。每行 ≤20 字，10.5sp 下刚好一行放得下。
     */
    private fun detail(
        srv: String,
        bindRes: String,
        ports: Array<String>,
        http: String,
        sync: Int,
        code: Int,
        state: Int,
        b: LinkBridge,
        direct: Int = -1,
        ms: Long = 0,
    ): String {
        val bindCh = when {
            bindRes == "ok" -> "成功"
            bindRes == "ok!" -> "已生效"
            bindRes == "false" -> "失败"
            bindRes.startsWith("E:SecurityException") -> "被拒"
            bindRes.startsWith("E:") -> "异常"
            else -> "无"
        }
        val p1 = CameraNetBinder.human(ports.getOrElse(0) { "er" })
        val p2 = CameraNetBinder.human(ports.getOrElse(1) { "er" })
        val so = if (b.sdkVersion() == null) "so离线 " else ""
        return buildString {
            append(srv).append(" 绑").append(bindCh)
            append('\n')
            append("8192").append(p1).append(" 80").append(p2).append(" HTTP").append(http)
            append('\n')
            if (direct >= 0) {
                append("直连").append(direct).append("张 ").append(NovatekClient.recText(recState))
                    .append(" ").append(ms).append("ms")
            } else {
                append(so).append("握手").append(sync).append(" 连").append(code).append('/').append(state)
            }
        }
    }

    /**
     * 把失败翻成能指导下一步的一句话。
     *
     * 判据顺序很重要：先看相机端口，再看绑定，最后才怪 SDK。
     * 反过来会把手表没连热点这种小事说成「SDK 握手失败」。
     */
    private fun diagnose(ports: Array<String>, http: String, bindRes: String, syncCode: Int): String {
        val reachable = ports.any { it == "ok" || it == "ref" } || http.length == 3
        if (!reachable) {
            if (ports.any { it == "den" } || bindRes.contains("SecurityException")) {
                return "系统禁止本应用联网"
            }
            // 相机热点固定 192.168.1.x（DHCP 池 .33–.52）。不在这一段，多半是
            // 手表连着家里路由而不是相机 —— 这时候所有请求注定超时。
            if (localIpText.isNotBlank() && !localIpText.startsWith("192.168.1.")) {
                return "连的不是相机热点（$localIpText）"
            }
            return "相机不响应（确认连的是相机热点）"
        }
        if (syncCode == 10700) {
            return "网络通，SDK 未建会话"
        }
        if (bindRes == "false") {
            return "网络通，进程绑定被拒"
        }
        return "相机拒绝连接"
    }

    /**
     * 重新拉一次列表（已连接时用）。
     *
     * 直连模式下重拉会重新校准 order — 相机可能刚插拔过卡、或用户删过文件，
     * 一次两条请求的代价不值得省。
     */
    // ──────────────────────────── 诊断导出 ────────────────────────────

    @Volatile
    private var appCtx: Context? = null

    /**
     * 生成一份可以直接发出去的诊断报告。
     *
     * 为什么需要它：手表上没有 adb、没有终端，「协议回包」页只能看不能取。
     * 于是每一轮我只能靠你截图十几行、我再猜。这份报告把
     * 端口扫描 / 六种列表请求的原始回包 / 全部 trace 一次性写进一个 .txt，
     * 落到「下载/CamRing」，你能直接分享出来。
     */
    suspend fun diagnose(context: Context): String = withContext(Dispatchers.IO) {
        appCtx = context.applicationContext
        val host = baseHost
        val net = cameraNet
        val sb = StringBuilder()
        sb.append("CamRing 诊断报告\n")
        sb.append("时间: ").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())).append('\n')
        sb.append("App: ").append(appVersion(context)).append('\n')
        sb.append("相机: ").append(host).append("  直连=").append(useHttp).append('\n')
        sb.append("手表IP: ").append(localIpText).append('\n')
        sb.append("order=").append(listOrder).append("  录像状态=")
            .append(NovatekClient.recText(recState)).append('\n')
        sb.append("设备: ").append(android.os.Build.MODEL).append(" / Android ")
            .append(android.os.Build.VERSION.RELEASE).append(" / ")
            .append(android.os.Build.SUPPORTED_ABIS.joinToString(",")).append("\n\n")

        if (!useHttp || host.isBlank()) {
            sb.append("!! 当前没有直连相机，很多项目拿不到\n\n")
        } else {
            sb.append("──── 端口扫描 ────\n")
            val scan = NovatekClient.scanPorts(net, host)
            sb.append("开: ").append(scan.open.joinToString(" ")).append('\n')
            sb.append("关: ").append(scan.closed.joinToString(" ")).append('\n')
            sb.append("判断: ").append(scan.hint()).append("\n\n")

            sb.append("──── RTSP 取景（554）────\n")
            sb.append(RtspProbe.report(net, host, appCtx?.let { Settings(it).livePath } ?: ""))
            sb.append('\n')

            sb.append("──── 参数菜单 / 命令扫描 ────\n")
            sb.append(NovatekClient.menuProbe(net, host, deep = true)).append('\n')

            sb.append("──── 列表请求原始回包 ────\n")
            sb.append(NovatekClient.dumpListProbe(net, host)).append('\n')

            sb.append("──── 实际拉到的列表 ────\n")
            val files = runCatching { fetchHttp(host, 60) }.getOrNull().orEmpty()
            sb.append("共 ").append(files.size).append(" 条\n")
            files.take(20).forEach {
                sb.append("  ").append(it.name).append("  ").append(it.sizeText())
                    .append("  ").append(it.downloadUrl).append('\n')
            }
            sb.append('\n')
        }

        sb.append("──── 协议回包（最近 12 条）────\n")
        NovatekClient.traceText().forEach { sb.append(it).append("\n\n") }
        sb.toString()
    }

    private fun appVersion(context: Context): String = runCatching {
        val pi = context.packageManager.getPackageInfo(context.packageName, 0)
        "${pi.versionName} (${if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()})"
    }.getOrDefault("?")

    suspend fun list(limit: Int = MAX_FILES): List<LinkBridge.CamFile> =
        withContext(Dispatchers.IO) {
            if (useHttp) return@withContext fetchHttp(baseHost, limit)
            val b = bridge ?: return@withContext emptyList()
            if (!b.isReady()) return@withContext emptyList()
            listInternal(b, limit)
        }

    /**
     * 直连模式翻页拉列表 —— **照片、视频两个目录都要拉**。
     *
     * ## `str` 是目录号，不是过滤器（这一条以前理解错了）
     *
     * 阿达视 SDK 里明写着 `LINK_DIR_PHOTO = 0 / LINK_DIR_VIDEO = 1 /
     * LINK_DIR_EVENT = 2`（`LinkCode.DirType`），`getFileList(dir, start, count)`
     * 的第一个参数就是它。hfs 侧对应的就是 `3015&str=<dir>`。
     *
     * 我们之前认定「`str=0` 已经是全部」，于是**从头到尾只问过照片目录**：
     * 九份日志、225 次 `3015` 请求，`str` 全是 0，一条 `.MOV/.MP4` 都没出现过。
     * 用户说「相册浏览找不到视频、持续很多轮」——根因就在这里，不是解析问题，
     * 是根本没问。5.3 起照片拉完接着拉 `str=1`，两边的结果按文件名合并。
     *
     * ## 两个坑都还在
     *
     * 1. **`count` 不足即页尾**：实际返回 `min(count, file_num - offset)`，
     *    只剩 3 条发 60 就回 3 条，不会给空响应 —— 正好用它判停。
     * 2. **相机可能不认 offset**：整页都是见过的文件就说明它每次回前 N 条，
     *    这时改成一次要大 count，别继续空转。
     *
     * 页间隔 60ms 且严格串行：hfs 每连接只服务一个请求，并发会互相踢。
     *
     * @param maxFiles 硬上限（保护用）。**不要**把它当成「想拉多少张」——
     *   真正的终止条件是「本页不足一页」。
     */
    private fun fetchHttp(
        host: String,
        maxFiles: Int,
        /**
         * 是否连视频目录一起拉。
         *
         * 连接那一下**不拉**：视频目录多一轮请求（1–4 秒），而连接页只等
         * 第一屏。视频由 [restFlow] 在后台补，进相册时再刷也能拿到。
         * 手动「刷新」时传 true，两个目录一次取全。
         */
        withVideo: Boolean = true,
    ): List<LinkBridge.CamFile> {
        val net = cameraNet
        val out = LinkedHashMap<String, LinkBridge.CamFile>()
        // 照片在前：进相册第一眼要看到照片，视频晚一两秒补上来不影响观感，
        // 而 hfs 是单线程，顺序反了会让「首屏出图」慢一拍。
        val dirs = if (withVideo) intArrayOf(DIR_PHOTO, DIR_VIDEO) else intArrayOf(DIR_PHOTO)
        for (dir in dirs) {
            val pages = if (dir == DIR_VIDEO) MAX_VIDEO_PAGES else MAX_PAGES
            var offset = 0
            var taken = 0
            var wideTried = false
            pageLoop@ for (p in 0 until pages) {
                val page = runCatching {
                    NovatekClient.list(net, host, type = dir, offset = offset, count = PAGE_SIZE, order = listOrder)
                }.getOrNull().orEmpty()
                if (page.isEmpty()) {
                    Log.i(TAG, "dir=$dir offset=$offset 回空，本目录结束")
                    break@pageLoop
                }
                // 整页都是已经见过的文件 → 相机不认 offset（每次都回前 N 条）。
                // 继续翻页只是重复请求，改成一次要大 count 再收手。
                val fresh = page.count { it.name !in out }
                if (fresh == 0 && taken > 0) {
                    Log.w(TAG, "dir=$dir offset=$offset 全是旧文件，相机不支持分页")
                    if (!wideTried && taken < PAGE_SIZE * 4) {
                        wideTried = true
                        val wide = runCatching {
                            NovatekClient.list(net, host, type = dir, offset = 0, count = 500, order = listOrder)
                        }.getOrNull().orEmpty()
                        if (wide.size > taken) {
                            Log.i(TAG, "dir=$dir 大 count=500 拿到 ${wide.size} 条")
                            wide.forEach { out[it.name] = it }
                        }
                    }
                    break@pageLoop
                }
                page.forEach { out[it.name] = it }
                taken += page.size
                offset += page.size
                Log.d(TAG, "dir=$dir 翻页 offset=$offset 累计 ${out.size}")
                if (page.size < PAGE_SIZE) break@pageLoop
                // 上限按「每个目录」算：照片 600 张不该把视频目录直接挤掉
                if (taken >= maxFiles) {
                    Log.w(TAG, "dir=$dir 触顶 $maxFiles，停止翻页")
                    break@pageLoop
                }
                // 单连接单线程，但 60ms 实测够用，还能把连接耗时砍掉一半
                runCatching { Thread.sleep(60) }
            }
            CamLog.d(
                "LIST",
                "目录 dir=$dir（${if (dir == DIR_VIDEO) "视频" else "照片"}）→ $taken 条，" +
                    "合并后 ${out.size} 条"
            )
        }
        val photoCount = out.values.count { it.type != LinkBridge.TYPE_VIDEO }
        val videoCount = out.values.count { it.type == LinkBridge.TYPE_VIDEO }
        CamLog.d("LIST", "合计 ${out.size} 条（照片 $photoCount / 视频 $videoCount）")

        // 一条视频都没有：再试一次 event 目录；还是没有就把 `/DCIM/` 的目录页
        // 抓下来，日志里直接写明「视频存在哪个文件夹」。这一步只在真的找不到
        // 视频时跑一次，正常情况零成本。
        if (withVideo && videoCount == 0) {
            val event = runCatching {
                NovatekClient.list(net, host, type = DIR_EVENT, offset = 0, count = PAGE_SIZE, order = listOrder)
            }.getOrNull().orEmpty()
            event.forEach { out[it.name] = it }
            val v2 = out.values.count { it.type == LinkBridge.TYPE_VIDEO }
            CamLog.d("LIST", "视频目录为空，event 目录($DIR_EVENT) 回 ${event.size} 条（视频 $v2）")
            if (v2 == 0) {
                val html = NovatekClient.browse(net, host, "/DCIM/")
                val links = Regex("href\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .findAll(html)
                    .map { it.groupValues[1].substringBefore('?') }
                    .filter { it.endsWith("/") && it != "../" && !it.startsWith("?") }
                    .distinct()
                    .take(12)
                    .toList()
                CamLog.d(
                    "LIST",
                    "视频仍然 0 条 —— /DCIM/ 下的目录：${if (links.isEmpty()) "（目录页不可用）" else links}"
                )
            }
        }

        // 排序交给 order；这里只按时间再兜一次底，避免 TIMECODE 缺失时乱序
        return out.values.sortedByDescending { it.timestamp }
    }

    /**
     * 采集参数命令表 / 菜单树，只写日志，不改相机。
     *
     * 固件里 `<MenuList><Option><Id>…</Id></Option><RelationItem><ParentCmd>` 这组
     * 模板是实打实存在的，说明「菜单树」这个东西有，只是不知道挂在哪个 cmd 上。
     * 所以这里按固件里**真实出现过的命令号**逐个问一遍，谁的响应里有
     * `<MenuList>` 就把它整段抄下来 —— 有了那棵树，参数页才谈得上「复刻」。
     *
     * 顺带把 3014 的完整原文留下。
     */
    suspend fun probeParams() = withContext(Dispatchers.IO) {
        if (!useHttp) return@withContext
        CamLog.section("参数命令表 / 菜单树")
        val text = runCatching { NovatekClient.menuProbe(cameraNet, baseHost) }
            .getOrElse { "扫描失败：${it.message}" }
        text.lineSequence().filter { it.isNotBlank() }.forEach { CamLog.d("PARAM", it) }
    }

    /**
     * 让相机把取景管线打开（`cmd=2015&par=1`）。
     *
     * 这条是「官方 App 点进预览」那一下。RTSP 服务常开、DESCRIBE/SETUP 全 200，
     * 但编码器没开就是一帧都不来 —— 步骤全对、画面全黑，这种最难查。
     * 只由播放器在 PLAY 失败后调一次，别在连上时无脑发（它会改相机模式）。
     */
    suspend fun startLiveview(): Boolean = withContext(Dispatchers.IO) {
        if (!useHttp) return@withContext false
        NovatekClient.liveview(cameraNet, baseHost, true)
    }

    /** 一个可选值：相机的 Index + 原始 Id + 中文文本。 */
    data class ParamOption(val index: Int, val id: String, val text: String)

    /**
     * 某个参数属于哪一档。
     *
     * 真机的 `3031` 菜单树把**拍照和录像两套参数一起交出来**（22 项里
     * `5996–6000` 是 `9985–9990` 的录像版、`2008` 是录像日期水印），
     * 而 `3014` 状态表在任何一档下都只报拍照那 16 项。
     *
     * 于是 5.0 把 `5996–6000` 当「别名」全剔了 —— 参数页在录像档下
     * 和拍照档下一模一样，用户说的「参数调节没有针对视频发生变更」就是它。
     * 现在按下面两张表分类：录像档只显示 [VIDEO_ONLY] + [ParamScope.BOTH]，
     * 拍照档只显示 [PHOTO_ONLY] + [ParamScope.BOTH]。
     */
    enum class ParamScope { PHOTO, VIDEO, BOTH }

    /** 只有录像档才生效的参数（含 `5996–6000` 那组录像版 WB/EV/ISO/滤镜/锐度）。 */
    private val VIDEO_ONLY = setOf(
        5992, 5996, 5997, 5998, 5999, 6000, 2008, 1101, 2002, 2004, 2006, 2012, 2013,
    )

    /** 只有拍照档才生效的参数（照片尺寸、测光、画质…）。 */
    private val PHOTO_ONLY = setOf(
        1002, 9991, 9986, 2005, 9985, 9990, 9893, 9987, 9992, 2023, 3037,
    )

    /**
     * 录像版参数 ↔ 拍照版参数的对应关系。
     *
     * 相机在录像档下 `3014` 仍然只报拍照那一个号，所以录像版的「当前值」
     * 只能从孪生号上读 —— 真机实测写过 `5999` 会把 `2005` 改掉，
     * 说明固件内部就是同一份数据挂了两个号。回读时对应着读即可。
     */
    private val MOVIE_TWIN = mapOf(
        5996 to 9985, // 锐度
        5997 to 9990, // ISO
        5998 to 9991, // 白平衡
        5999 to 2005, // 曝光补偿
        6000 to 9986, // 滤镜
    )

    /** 一个可调参数：中文名 + 分组 + 可选值 + 当前落在哪一项。 */
    data class CameraParam(
        val cmd: Int,
        /** 相机给的语义名（`PHOTO_SIZE`、`WB`…），用来挑合适的翻译/图标。 */
        val key: String,
        val label: String,
        val group: com.camring.data.ParamMeta.Group,
        val hint: String,
        val options: List<ParamOption>,
        /** 当前 Index；`-1` 表示状态表里没有这一项（相机没报当前值）。 */
        val current: Int,
        /** 两态开关：列表里直接切，不用进二级页。 */
        val toggle: Boolean = false,
        /** 试过写不进去（相机受理了但值没变），置 true 后行变灰。 */
        val unsupported: Boolean = false,
        /** 这参数属于哪一档；参数页按当前档位过滤。 */
        val scope: ParamScope = ParamScope.BOTH,
    ) {
        /** 当前值的显示文本。找不到就直说，不要显示成第 0 项假装知道。 */
        val currentText: String
            get() = options.firstOrNull { it.index == current }?.text ?: "未报告"

        val hasValue: Boolean get() = current >= 0

        /** 开关类的下一个值（两态切换用）。 */
        fun nextIndex(): Int {
            val i = options.indexOfFirst { it.index == current }
            return options.getOrNull((i + 1) % options.size)?.index ?: options.first().index
        }
    }

    /** 参数表（拍照 + 录像两段拼起来的 UI 状态）。占据上没有的还是空表。 */
    private val _params = MutableStateFlow<List<CameraParam>>(emptyList())
    val params: StateFlow<List<CameraParam>> get() = _params

    /** 截图测试专用：直接塞一份假表，不碰真相机。 */
    fun seedParamsForTest(list: List<CameraParam>) {
        _params.value = list
    }

    /**
     * 按档位挑出参数页该显示的那批（纯函数）。
     *
     * 抽出来是为了能被测试钉住 —— 这一条以前错过一次：所有参数不分档，
     * 录像档下看到的还是拍照那一页。
     */
    fun visibleParams(list: List<CameraParam>, videoMode: Boolean): List<CameraParam> =
        list.filter {
            when (it.scope) {
                ParamScope.BOTH -> true
                ParamScope.VIDEO -> videoMode
                ParamScope.PHOTO -> !videoMode
            }
        }

    /** 截图测试专用：只改 UI 认的档位（`0` 拍照 / `1` 录像），不碰相机。 */
    fun seedModeForTest(mode: Int) {
        _captureMode.value = mode
    }

    /** 参数刷新中 / 设置中的标记，让 UI 能显示而不是让用户以为点了没反应。 */
    private val _paramBusy = MutableStateFlow(false)
    val paramBusy: StateFlow<Boolean> get() = _paramBusy

    /** 目 标：写入后被相机回绝过的命令号。这些行会变灰并标注「这台不支持」。 */
    private val unsupported = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /**
     * 把菜单树和当前值表拼起来。
     *
     * 两张表的 `<Cmd>` 是 Join key。菜单树给「有哪些可选值」，状态表给
     * 「现在选的是哪个」，缺任何一张都不敢在 UI 上显示当前值 ——
     * 显示一个错的当前值，比不显示更糟：用户会以为改成功了。
     *
     * ## v5.0：状态表里没有的项，直接不上桌
     *
     * 真机 `3031` 给了 22 项，但 `3014` 只认其中 16 项有当前值：多出来的是
     * `5996–6000`（`9985–9990` 的录像档别名）和 `1101`（`2008` 的别名）。
     * 这些别名写进去会**穿透到正主**（日志实测：设 `5999` 却把 `2005` 改了），
     * 但**读不回来**，于是「设为 6 → 回读 3」，页面上就变成点了没用。
     * 用户说的「很多开关其实无法使用」，一半是它们。
     */
    suspend fun loadParams(): List<CameraParam> = withContext(Dispatchers.IO) {
        if (!useHttp) {
            _params.value = emptyList()
            return@withContext emptyList()
        }
        val net = cameraNet
        val host = baseHost
        val items = ArrayList<NovatekClient.MenuItem>()
        items += runCatching { NovatekClient.menu(net, host, 0) }.getOrDefault(emptyList())
        items += runCatching { NovatekClient.menu(net, host, 1) }.getOrDefault(emptyList())
        val values = runCatching { NovatekClient.deviceState(net, host).values }
            .getOrDefault(emptyMap())

        val seenKey = HashSet<String>()
        val out = LinkedHashMap<Int, CameraParam>()
        for (it in items) {
            if (it.options.isEmpty()) continue
            if (out.containsKey(it.cmd)) continue

            val movie = it.cmd in MOVIE_TWIN || it.cmd in VIDEO_ONLY
            // 状态表一问三不知 → 别名或本机不支持。**但录像版是例外**：
            // 它在 3014 里永远没有自己的号，真实值挂在拍照版孪生号上。
            var cur = values[it.cmd]
            if (cur == null) cur = MOVIE_TWIN[it.cmd]?.let { twin -> values[twin] }
            if (cur == null && values.isNotEmpty()) continue

            // 同一个功能挂两个号（2008/1101）时只留第一个，靠「名字+取值」判重。
            // 录像版参数（5996–6000）和拍照版同名同取值，不参与这条去重 ——
            // 它们不是重复，是另一档的同一件事。
            if (!movie) {
                val sig = it.name + "|" + it.options.joinToString(",") { o -> o.id }
                if (!seenKey.add(sig)) continue
            }

            val meta = com.camring.data.ParamMeta.of(it.cmd, it.name)
            out[it.cmd] = CameraParam(
                cmd = it.cmd,
                key = it.name,
                label = meta.label,
                group = meta.group,
                hint = meta.hint,
                options = it.options.map { o ->
                    ParamOption(o.index, o.id, com.camring.data.ParamMeta.translate(meta, o.id))
                },
                current = cur ?: -1,
                toggle = meta.toggle && it.options.size == 2,
                unsupported = it.cmd in unsupported,
                scope = when {
                    it.cmd in VIDEO_ONLY -> ParamScope.VIDEO
                    it.cmd in PHOTO_ONLY -> ParamScope.PHOTO
                    else -> ParamScope.BOTH
                },
            )
        }
        // 排序：先按分组（画质→色彩→拍摄→机身），组内按 ParamMeta 里的顺序，
        // 没收录的按相机给的顺序跟在组尾 —— 这样同一台相机每次打开顺序都一样。
        val groupRank = com.camring.data.ParamMeta.Group.entries.withIndex().associate { (i, g) -> g to i }
        val list = out.values.sortedWith(
            compareBy({ groupRank[it.group] ?: 9 }, { com.camring.data.ParamMeta.ORDER[it.cmd] ?: 999 }),
        )
        _params.value = list
        CamLog.d(
            "PARAM",
            "参数 ${list.size} 项（菜单 ${items.size} 项，有当前值 " +
                list.count { p -> p.hasValue } + " 项，剔除 " + (items.size - list.size) + " 项）· " +
                "拍照 ${list.count { it.scope == ParamScope.PHOTO }} / " +
                "录像 ${list.count { it.scope == ParamScope.VIDEO }} / " +
                "通用 ${list.count { it.scope == ParamScope.BOTH }}"
        )
        list
    }

    /**
     * 改一个参数。
     *
     * 写完之后**一定**要重拉一次状态表确认 —— 相机会受理（回 `<Status>0</Status>`）
     * 但实际没改的情况是存在的：比如当前模式不支持这个值。以前只在纸上盯 ACK，
     * 结果用户看到的「改好了」和相机的「没改」对不上。
     *
     * @return 真正生效后的 Index，`-1` 表示相机回绝或没生效。
     */
    suspend fun setParam(cmd: Int, index: Int): Int = withContext(Dispatchers.IO) {
        if (!useHttp) return@withContext -1
        _paramBusy.value = true
        try {
            val ack = NovatekClient.setParam(cameraNet, baseHost, cmd, index)
            if (!ack) {
                unsupported += cmd
                CamLog.d("PARAM", "cmd=$cmd 设置未被受理")
                return@withContext -1
            }
            // 相机写参数要落卡（`cur_sts.xml`），给 400ms 让它写完再读
            Thread.sleep(400)
            val now = NovatekClient.deviceState(cameraNet, baseHost).values[cmd]
            val applied = now ?: -1
            if (applied != index) {
                // 受理了但值没变 → 这台机器不吃这个取值，记下来让页面说实话
                unsupported += cmd
                CamLog.d("PARAM", "cmd=$cmd 设为 $index → 回读 $applied，标记为不支持")
            } else {
                unsupported -= cmd
                CamLog.d("PARAM", "cmd=$cmd 设为 $index → 回读 $applied")
            }
            applied
        } finally {
            _paramBusy.value = false
        }
    }

    fun markUnsupported(cmd: Int) {
        unsupported += cmd
    }

    /**
     * 连上之后再把剩下的页补进来（后台，边拉边回调）。
     *
     * 为什么不在 connect 里一次拉完：卡里 900 多张，`hfs` 的列表是逐条吐 XML 的，
     * 60 条 ≈ 1.8 秒，15 页就是半分钟。用户看到的「连接好慢」，八成耗在这里 ——
     * 而第一屏其实只需要最近 60 张。
     *
     * 所以连接只等第一页，剩下的在后台按页追加，相册会自己长出来。
     * 每页之间让 60ms，hfs 是单线程，逼太紧会互相踢。
     */
    fun restFlow(
        current: List<LinkBridge.CamFile>,
    ): kotlinx.coroutines.flow.Flow<List<LinkBridge.CamFile>> =
        kotlinx.coroutines.flow.flow {
            if (!useHttp) return@flow
            val host = baseHost
            val net = cameraNet
            val out = LinkedHashMap<String, LinkBridge.CamFile>()
            current.forEach { out[it.name] = it }
            // 首屏那次 `fetchHttp` 已经两个目录都拉过第一页，这里从各自的
            // 「已有条数」接着往后翻。视频目录多半一页就到底，成本可忽略。
            val photoHave = current.count { it.type != LinkBridge.TYPE_VIDEO }
            val videoHave = current.count { it.type == LinkBridge.TYPE_VIDEO }
            // 视频目录先补：连接时只拉了照片，用户进相册想先看到「刚录的那条」。
            // 视频一般一页就到底，成本比继续翻照片低得多。
            outer@ for (dir in intArrayOf(DIR_VIDEO, DIR_PHOTO)) {
                var offset = if (dir == DIR_VIDEO) videoHave else photoHave
                val pages = if (dir == DIR_VIDEO) MAX_VIDEO_PAGES else MAX_PAGES
                for (p in 0 until pages) {
                    // 取景页开着就先停手：一页 12KB 要占相机 1 秒多，几条翻页下去
                    // 取景就成了幻灯片。等它退出取景再接着补列表。
                    var waited = 0
                    while (quiet && waited < 120_000) {
                        delay(500)
                        waited += 500
                    }
                    if (quiet) return@flow
                    val page = runCatching {
                        NovatekClient.list(net, host, type = dir, offset = offset, count = PAGE_SIZE, order = listOrder)
                    }.getOrNull().orEmpty()
                    if (page.isEmpty()) break
                    val fresh = page.count { it.name !in out }
                    if (fresh == 0) break
                    page.forEach { out[it.name] = it }
                    offset += page.size
                    emit(out.values.sortedByDescending { it.timestamp })
                    if (page.size < PAGE_SIZE) break
                    runCatching { Thread.sleep(60) }
                }
                if (out.size >= MAX_FILES) break@outer
            }
        }.flowOn(Dispatchers.IO)

    /**
     * 按快门：先发 `cmd=2017`（snapshot），失败退 `cmd=1001`（take photo）。
     *
     * 两个编号都是从 `libadselink.so`(arm64) 的日志串 + 立即数配对里读出来的，
     * 不再是猜的（详见 [NovatekClient] 类注释）。
     *
     * 顺序是「快 → 重」：预览页按快门要即时反馈，2017 直接拿当前传感器帧，
     * 不打断取景；1001 走完整拍照流程，慢但一定是最高画质。
     *
     * 三级兜底：`1001`（正式快门）→ `2018`（取一帧编码 JPEG）→ `2017`。
     *
     * 第二级是拆包方给的建议。要分清它的性质：`2018` 是 `GetRawEncJpg`，
     * 拿的是编码器里已有的那一帧，**不触发快门**。相机拒绝正式拍照时它是唯一
     * 能拿到画面的路，但拿到的画质取决于取景流的分辨率 —— 不等于一张照片。
     * 所以它的结果会被记成 `SHUTTER-FALLBACK`，导出的日志里一眼能看到，
     * 不会「以为拍到了 48M，其实是 720p 的一帧」。
     */
    suspend fun shoot(): Boolean = withContext(Dispatchers.IO) {
        if (!useHttp) return@withContext false
        if (NovatekClient.takePhoto(cameraNet, baseHost)) return@withContext true
        if (NovatekClient.grabFrame(cameraNet, baseHost)) {
            CamLog.d("SHUTTER", "★ 走到 2018 兜底：这一帧不是快门拍的，画质取决于取景流")
            return@withContext true
        }
        NovatekClient.snapshot(cameraNet, baseHost)
    }

    /**
     * 等相机拍完新照片（只读）。
     *
     * 记下当前首条 NAME，之后每 400ms 拉一次 `count=1`，NAME 变了就说明落盘了。
     * 连发两次、间隔 300ms 再确认，避免扫到还没 close 的文件。
     */
    suspend fun awaitNewShot(timeoutMs: Long = 30_000): LinkBridge.CamFile? =
        withContext(Dispatchers.IO) {
            if (!useHttp) return@withContext null
            val host = baseHost
            val before = NovatekClient.firstFileName(cameraNet, host, listOrder)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                delay(400)
                val now = NovatekClient.firstFileName(cameraNet, host, listOrder)
                if (now == null || now == before) continue
                delay(300)
                val again = NovatekClient.firstFileName(cameraNet, host, listOrder)
                if (again != now) continue // 还在写，等下一轮
                val page = runCatching {
                    NovatekClient.list(cameraNet, host, type = 0, offset = 0, count = 1, order = listOrder)
                }.getOrNull().orEmpty()
                return@withContext page.firstOrNull()
            }
            Log.i(TAG, "等新照片超时（${timeoutMs}ms）")
            null
        }

    private fun listInternal(b: LinkBridge, limit: Int): List<LinkBridge.CamFile> {
        val out = ArrayList<LinkBridge.CamFile>()
        // 照片和视频是两个目录，协议层分开取；合并成一个列表给 UI
        for (dir in intArrayOf(DIR_PHOTO, DIR_VIDEO)) {
            runCatching {
                out += b.getFileList(dir, 0, limit)
            }.onFailure {
                Log.w(TAG, "目录 $dir 拉取失败: ${it.message}")
            }
        }
        return out
    }

    /**
     * 把 LinkFile 里的相对地址补成完整 URL。
     *
     * 杰理方案的 downloadUrl 常见两种形态：
     * - 完整 `http://192.168.1.254/DCIM/...`
     * - 只有路径 `DCIM/100/IMG_0001.JPG`
     */
    fun resolveUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        val path = if (raw.startsWith("/")) raw else "/$raw"
        return "http://$baseHost$path"
    }

    /**
     * 下载用的 client。
     *
     * 相机热点没有外网，系统可能把默认网络切到别处。这里把 socket 工厂换成
     * 相机那个 [Network] 的 —— 只影响这条连接，不动进程默认网络。
     */
    private fun httpForCamera(): OkHttpClient {
        val net = binder?.cameraNetwork() ?: return baseHttp
        return runCatching {
            baseHttp.newBuilder().socketFactory(net.socketFactory).build()
        }.getOrDefault(baseHttp)
    }

    /** 下载到本地文件。进度回调在 IO 线程，UI 侧自己切主线程。 */
    suspend fun download(
        url: String,
        dest: File,
        onProgress: (Float) -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        // 直连模式走固件推荐的 Range 分块：lwIP 的堆很小，一次要完整大文件容易读爆
        if (useHttp) {
            return@withContext NovatekClient.download(cameraNet, url, dest, onProgress)
        }
        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "AOF LiveView")
                .header("Connection", "close")
                .build()
            val resp = httpForCamera().newCall(req).execute()
            resp.use {
                if (!resp.isSuccessful) {
                    Log.w(TAG, "下载失败 HTTP ${resp.code}")
                    return@use false
                }
                val total = resp.body?.contentLength() ?: -1L
                val body = resp.body ?: return@use false
                dest.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var read = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            read += n
                            if (total > 0) onProgress((read.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
                true
            }
        }.getOrDefault(false)
    }

    /** 相机端删除（直连模式可用）。 */
    suspend fun deleteRemote(downloadUrl: String): Boolean = withContext(Dispatchers.IO) {
        if (!useHttp) return@withContext false
        val path = downloadUrl.substringAfter("://").let { s ->
            val slash = s.indexOf('/')
            if (slash < 0) return@withContext false
            s.substring(slash)
        }
        NovatekClient.remove(cameraNet, baseHost, path)
    }

    /**
     * 取景流（MJPEG / 8192）。只有直连模式有；SDK 那条路拿不到裸帧。
     * 调用方用 `collectLatest` 或 `LaunchedEffect` 控制生命周期，离开页面即取消。
     */
    fun previewFrames(): kotlinx.coroutines.flow.Flow<android.graphics.Bitmap> {
        val net = cameraNet
        if (!useHttp) {
            liveStatus.value = "没有直连相机，取景不可用"
            return kotlinx.coroutines.flow.emptyFlow()
        }
        return NovatekClient.frames(net, baseHost) { msg ->
            liveStatus.value = msg
        }.flowOn(Dispatchers.IO)
    }

    // ──────────────────────────── 缩略图 ────────────────────────────

    /**
     * 缩略图内存缓存。
     *
     * cmd=4003 返回的是 ~320×240 的小图，一张几十 KB；相册里几百张,
     * 不加缓存的话每次滚动都要重新走相机热点。上限 6MB 约够 150 张，
     * LRU 自动淘汰最早的。
     */
    private val thumbCache = object : android.util.LruCache<String, android.graphics.Bitmap>(6 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    /**
     * 缩略图**按「离视口中心多远」排队**，不是按列表顺序。
     *
     * ## 为什么不能按顺序
     *
     * hfs 是单连接单线程：一张 4KB 的缩略图也要 150–300ms。LazyColumn 一屏
     * 只组合可见行，但用户从 1 划到第 200 行再停下时，排队里可能还压着
     * 第 60–200 行那批（它们是划过去的瞬间提交的）。按顺序取就意味着
     * 「我在看 197，它还在给我取 120」—— 用户说的「机械地一个个传过来」就是这个。
     *
     * 现在的做法：
     *
     * - 相册把当前视口中心的 index 交给 [thumbFocus]，每帧更新一次；
     * - 所有请求进一个待办表，**每次取「离中心最近」的那张**；
     * - 用户划到中间，之前压着的远端请求自然排在后面，不再挡路；
     * - 待办超过 [THUMB_QUEUE_MAX] 张时，淘汰**离中心最远**的那些
     *   （它们已经滚出屏幕被回收了，回到视野时会重新提交）。
     *
     * 并发仍然是 1 —— 相机只服务一条连接，这一点没变。变的是先服务谁。
     */
    private class ThumbTask(val key: String, val urls: List<String>) {
        @Volatile
        var index: Int = Int.MAX_VALUE
        val done = kotlinx.coroutines.CompletableDeferred<android.graphics.Bitmap?>()
    }

    private val thumbPending = LinkedHashMap<String, ThumbTask>()
    private val thumbLock = Any()

    /** 视口中心的 item index。相册滚动时高频写，只读 int 不需要锁。 */
    @Volatile
    private var thumbCenter: Int = 0

    @Volatile
    private var thumbWorker: kotlinx.coroutines.Job? = null

    /** 待办上限：超过就把离中心最远的淘汰掉。 */
    private val THUMB_QUEUE_MAX = 48

    /** 排队里超过这个距离的一律当「已经滚走了」，直接让位。 */
    private val THUMB_FAR_SPAN = 80

    /** 相册告诉会话「我现在看的是第几张」。滚轮每动一格都会调一次。 */
    fun thumbFocus(index: Int) {
        thumbCenter = index
    }


    /** 缩略图统计：给日志一个能算账的结论（张数 / 平均字节 / 尺寸）。 */
    private var thumbOk = 0
    private var thumbFail = 0
    private var thumbBytes = 0L

    /**
     * 拉一张缩略图（带缓存）。失败返回 null，UI 退回类型色块。
     *
     * ## 到底下的是不是缩略图
     *
     * 发的是 `/<路径>?custom=1&cmd=4001`（`4002` 是预览图、`4003` 是**删文件**），
     * 回什么由相机决定，所以这里把**字节数和解码尺寸都写进日志**：
     *
     * ```
     * THUMB: #12 4001 OK 8.4KB 160×120
     * THUMB: 已取 20 张 · 均值 9.1KB · 命中 4001 · 失败 2
     * ```
     *
     * 一张原图是 1.5–4.4 MB，缩略图是个位数 KB —— 日志里这个数字一比就知道
     * 有没有把整张照片拖回手表。单张还封了 512KB 上限，真遇到固件发疯吐原图
     * 也只留色块，不会为了一个 44dp 的格子去下 4MB。
     */
    suspend fun thumb(urls: List<String>, index: Int = Int.MAX_VALUE / 2): android.graphics.Bitmap? =
        withContext(Dispatchers.IO) {
            val key = urls.firstOrNull().orEmpty()
            if (key.isBlank()) return@withContext null
            thumbCache.get(key)?.let { return@withContext it }
            val task = synchronized(thumbLock) {
                val existed = thumbPending[key]
                if (existed != null) {
                    // 同一张被重新请求（换了行号），更新优先级即可
                    existed.index = index
                    existed
                } else {
                    val t = ThumbTask(key, urls).also { it.index = index }
                    thumbPending[key] = t
                    trimQueueLocked()
                    t
                }
            }
            ensureThumbWorker()
            try {
                task.done.await()
            } catch (_: Throwable) {
                null
            }
        }

    /**
     * 单张预览用的缩略图。
     *
     * 和相册那条走**同一套取法**（4001 → 4002 依次试、串行、封 512KB），
     * 唯一的差别是 index 传当前视口中心 —— 否则会被 `loadThumb` 里
     * 「离中心超过 200 就当已经滚走」那条优化直接判死，返回 null。
     *
     * 预览页只需要几 KB 就能看清构图；原图 1.5–4.4MB，等它二十秒不划算。
     */
    suspend fun previewThumb(file: CameraFile): android.graphics.Bitmap? =
        withContext(Dispatchers.IO) {
            if (file.thumbUrls.isEmpty()) return@withContext null
            thumb(file.thumbUrls, thumbCenter)
        }

    /** 预取：只要结果进缓存，没人等。滚到下一屏时直接是图。 */
    fun prefetchThumb(urls: List<String>, index: Int) {        val key = urls.firstOrNull().orEmpty()
        if (key.isBlank() || thumbCache.get(key) != null) return
        synchronized(thumbLock) {
            if (thumbPending.containsKey(key)) return
            thumbPending[key] = ThumbTask(key, urls).also { it.index = index }
            trimQueueLocked()
        }
        ensureThumbWorker()
    }

    /** 待办太多时淘汰离中心最远的（它们已经滚出屏幕，回来会重新提交）。 */
    private fun trimQueueLocked() {
        while (thumbPending.size > THUMB_QUEUE_MAX) {
            val far = thumbPending.values.maxByOrNull {
                kotlin.math.abs(it.index - thumbCenter)
            } ?: return
            thumbPending.remove(far.key)
            far.done.complete(null)
        }
        // 比「一屏之外很远」还远的直接让位，别占着单线程的相机
        val stale = thumbPending.values.filter {
            kotlin.math.abs(it.index - thumbCenter) > THUMB_FAR_SPAN
        }
        stale.forEach {
            thumbPending.remove(it.key)
            it.done.complete(null)
        }
    }

    private fun ensureThumbWorker() {
        synchronized(thumbLock) {
            if (thumbWorker?.isActive == true) return
            thumbWorker = scope2.launch {
                while (true) {
                    val task = synchronized(thumbLock) {
                        if (thumbPending.isEmpty()) {
                            thumbWorker = null
                            return@synchronized null
                        }
                        val best = thumbPending.values.minByOrNull {
                            kotlin.math.abs(it.index - thumbCenter)
                        } ?: return@synchronized null
                        thumbPending.remove(best.key)
                        best
                    } ?: return@launch
                    val bmp = runCatching { loadThumb(task.key, task.urls, task.index) }.getOrNull()
                    task.done.complete(bmp)
                }
            }
        }
    }

    private val scope2 = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())

    /** 已经确认能用的缩略图取法下标；-1 = 还在试。失败两次就换下一种。 */
    @Volatile
    private var thumbShape: Int = -1

    @Volatile
    private var thumbShapeFails: Int = 0

    private suspend fun loadThumb(
        key: String,
        urls: List<String>,
        index: Int,
    ): android.graphics.Bitmap? {
        thumbCache.get(key)?.let { return it }
        val order = if (thumbShape in urls.indices) {
            listOf(thumbShape) + urls.indices.filter { it != thumbShape }
        } else {
            urls.indices.toList()
        }
        // 排队期间用户可能已经滚走：真走远了就不再为它花 300ms。
        // 阈值故意比队列表的 80 宽得多 —— 这一层返回 null 会让那一格
        // 永久变灰（CamThumb 只在首次组合时请求一次），所以只在
        // 「肯定已经被回收」的距离上才放弃。
        if (kotlin.math.abs(index - thumbCenter) > 200) return null
        for (i in order) {
            val url = urls[i]
            val split = NovatekClient.splitUrl(url) ?: continue
            // 4001/4002 都只回小图（几 KB 到几十 KB）。封 512KB 是防固件发疯把
            // 原图当缩略图吐回来 —— 真那样也宁可显示色块，不要为了一张 44dp
            // 的格子去下 4MB 原图。
            val cap = 512 * 1024
            // 取景页开着的时候先不抢带宽。**排队等，不丢** —— 丢了这张就永远是
            // 灰块（CamThumb 只在第一次组合时请求一次），等用户退出取景，
            // 这一张会自己补上来。
            var waited = 0
            while (quiet && waited < 60_000) {
                delay(200)
                waited += 200
            }
            if (quiet) return null
            // 串行由 worker 保证：这里一次只可能有一条在执行
            val raw = NovatekClient.fetchBytes(cameraNet, split.first, split.second, maxBytes = cap)
            if (raw == null) {
                if (i == thumbShape) thumbShapeFails++
                continue
            }
            val bmp = decodeSmall(raw)
            if (bmp == null) {
                if (i == thumbShape) thumbShapeFails++
                continue
            }
            if (thumbShape != i) {
                thumbShape = i
                thumbShapeFails = 0
                CamLog.d("THUMB", "缩略图取法 #$i 可用：$url")
            }
            thumbOk++
            thumbBytes += raw.size
            // 前 8 张逐条记字节数：日志里这个数字直接回答「下的是不是缩略图」
            if (thumbOk <= 8) {
                CamLog.d(
                    "THUMB",
                    "#$thumbOk cmd=400${if (i == 0) 1 else 2} → ${raw.size / 1024.0}KB " +
                        "解码 ${bmp.width}×${bmp.height} · ${split.second.substringBefore('?')}"
                )
            }
            if (thumbOk % 20 == 0) {
                CamLog.d(
                    "THUMB",
                    "已取 $thumbOk 张 · 均值 ${thumbBytes / thumbOk / 1024.0}KB · " +
                        "失败 $thumbFail · 取法 #$thumbShape"
                )
            }
            thumbCache.put(key, bmp)
            return bmp
        }
        // 连续两张都没图，说明记下的那种取法已经失效（换卡/换固件），下次重新试
        if (thumbShapeFails >= 2) {
            thumbShape = -1
            thumbShapeFails = 0
        }
        thumbFail++
        return null
    }

    /** 压到 ~144px 再进内存：44dp 格子 @2x 只要 88px，留余量给 2K 屏。 */
    private fun decodeSmall(raw: ByteArray): android.graphics.Bitmap? {
        val opt = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size, opt)
        if (opt.outWidth <= 0) return null
        var sample = 1
        while (opt.outWidth / (sample * 2) >= 144 || opt.outHeight / (sample * 2) >= 144) sample *= 2
        return android.graphics.BitmapFactory.decodeByteArray(
            raw, 0, raw.size,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }

    /** 清缩略图缓存（清理缓存时一起清）。 */
    fun clearThumbs() {
        thumbCache.evictAll()
        synchronized(thumbLock) {
            thumbPending.values.forEach { it.done.complete(null) }
            thumbPending.clear()
        }
    }

    // ──────────────────────────── 变焦 ────────────────────────────
    //
    // 结论先说：**这台相机没有 WiFi 变焦命令**，所以变焦只能由取景页本地裁切。
    // 这个结论不是猜的，三条证据：
    //   1. Novatek 官方命令目录里没有任何 zoom 项（1001–5001 全表）；
    //   2. 相机自己的 `3031` 菜单树 22 项里没有变焦，`3014` 状态表 24 项里也没有；
    //   3. 反编译 D9 Ultra（com.bj.dxultra 1.1.9）：阿达视 SDK 里变焦符号只有
    //      一个 `LINK_CMD_ZOOM_INOUT`(4014)，而 App 从不调用，`Link` 类也没有
    //      setZoom，`resources.arsc` 里连「变焦」这个词都没有。
    //
    // 上一版那套「长按倍率写一个值进去再看回读」已经删掉 —— 候选号里
    // 2022 其实是码率/硬件能力一类，写进去等于拿用户的相机做实验，
    // 而它从来也没被真正触发过（真机日志里一条 ZOOM 记录都没有）。

    /**
     * 让相机报一遍支持的命令号（`cmd=3002`），只读，只写日志。
     *
     * 这是唯一还有可能翻出「厂商私有命令」的路子：如果哪天日志里出现一个
     * 1000–5000 之外、又只可能是变焦的号，我们再接。取不到就当没这回事。
     */
    suspend fun probeCommands(): String = withContext(Dispatchers.IO) {
        if (!useHttp) return@withContext ""
        runCatching { NovatekClient.queryCommands(cameraNet, baseHost) }.getOrDefault("")
    }

    // ──────────────────────────── 录像 ────────────────────────────

    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> get() = _recording

    /** 正在起录 / 停录（2001 发出去、等 `2016` 确认的这段）。UI 用来显示进度。 */
    private val _recBusy = MutableStateFlow(false)
    val recBusy: StateFlow<Boolean> get() = _recBusy

    /** 正在切拍照/录像档（`3001` + 等管线重建 + 重开取景）。 */
    private val _modeBusy = MutableStateFlow(false)
    val modeBusy: StateFlow<Boolean> get() = _modeBusy

    /** 相机当前工作模式：`0` 拍照、`1` 录像、`2` 回放。 */
    private val _captureMode = MutableStateFlow(0)
    val captureMode: StateFlow<Int> get() = _captureMode

    /** 相机报回来的真实录像秒数（`2016`），UI 拿它做计时，不用自己数。 */
    private val _recSeconds = MutableStateFlow(0)
    val recSeconds: StateFlow<Int> get() = _recSeconds

    data class RecordResult(val ok: Boolean, val message: String)

    /**
     * 切模式。**录像是另一个模式**，不是按一下快门就会录 —— 真机日志里
     * `2001&par=1` 连发五次全是 `<Status>-22</Status>`，就是这个原因。
     *
     * 切完相机会拆掉拍摄管线重建（`Destroy CapTsk` / IQ 切 movie 组）：
     * 正在跑的 RTSP 会断、HTTP 也会短暂连不上。所以这里不能「发完就重连」——
     * 真机日志 11:06:10 那一串 `ConnectException` / `socket failed: EPERM`
     * 就是相机还在重建时我们就去敲门，把整条链路敲成了 20 秒的死机。
     *
     * 现在的顺序是：**发 3001 → 等相机自己重新应答 → 再重开取景**。
     * 等待期间 UI 显示「正在切换」，快门锁住，不会让人以为点了没反应。
     */
    suspend fun setCaptureMode(mode: Int, restartStream: Boolean = true): Boolean =
        withContext(Dispatchers.IO) {
            if (!useHttp) return@withContext false
            if (_captureMode.value == mode && !restartStream) return@withContext true
            if (_modeBusy.value) return@withContext false
            _modeBusy.value = true
            try {
                var ok = false
                // 3001 会被相机内部重排管线打断，回执经常丢 —— 发三次，任一次
                // 明确 ack 就算成功；三次都丢就看相机能不能重新应答查询命令。
                for (attempt in 0 until 3) {
                    ok = runCatching { NovatekClient.setMode(cameraNet, baseHost, mode) }
                        .getOrDefault(false)
                    if (ok) break
                    Thread.sleep(400L * (attempt + 1))
                }
                if (!ok) {
                    // 回执丢了不代表没切：用一条只读命令探活，能回就是相机还在，
                    // 切模式本身多半已经生效（真机上就是这样：画幅变了，回执没有）。
                    ok = awaitCameraAlive(timeoutMs = 4000)
                    CamLog.d("MODE", "3001 无回执，探活=${if (ok) "通了" else "没通"}")
                }
                if (!ok) return@withContext false

                _captureMode.value = mode
                // 管线重建 + 落卡：真机上从 3001 到新画幅出图要 4–6 秒
                Thread.sleep(700)
                if (restartStream && com.camring.net.LivePlayer.running) {
                    CamLog.d("MODE", "重开取景（${NovatekClient.modeName(mode)}）")
                    runCatching { com.camring.net.LivePlayer.restart() }
                    // 等新画幅真的出图再放开「正在切换」——真机要 4–6 秒，
                    // 这一步不放宽的话，胶囊一闪就没，画面还是旧的那一帧。
                    val deadline = System.currentTimeMillis() + 7000
                    while (System.currentTimeMillis() < deadline &&
                        !com.camring.net.LivePlayer.streaming.value
                    ) {
                        Thread.sleep(250)
                    }
                }
                true
            } finally {
                _modeBusy.value = false
            }
        }

    /** 轮询一条最便宜的只读命令，确认相机的 HTTP 又能应答了。 */
    private fun awaitCameraAlive(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val r = runCatching { NovatekClient.recTime(cameraNet, baseHost) }.getOrDefault(-1)
            if (r >= 0) return true
            Thread.sleep(300)
        }
        return false
    }

    /** 录像状态（`2016` 当前时长 > 0 才算在录）。`-1` = 没问到，保持原状态。 */
    suspend fun refreshRecState(): Int = withContext(Dispatchers.IO) {
        if (!useHttp) return@withContext -1
        val sec = NovatekClient.recTime(cameraNet, baseHost)
        if (sec >= 0) {
            _recSeconds.value = sec
            _recording.value = sec > 0
        }
        sec
    }

    /**
     * 起录。
     *
     * ## 判据只看 `2016`，不看 `2001` 的回执
     *
     * `2001` 一旦被受理，相机会**立刻拆掉取景管线开始写卡**：RTSP 会话被掐、
     * HTTP 也可能一起断一下。这时候我们收到的是
     * `SocketException: Software caused connection abort` + `code=-1`，
     * 而相机其实已经在录了 —— 真机日志 11:06:12 就是这样，
     * 用户看到「App 没提示」，相机却在录。
     *
     * 所以这里把 `-1` 当成「不确定」，继续用 `2016` 去确认，最多等 8 秒。
     * `2016` 的秒数在 `<Value>` 里（见 [NovatekClient.Resp.value]）。
     */
    suspend fun startRecord(): RecordResult = withContext(Dispatchers.IO) {
        if (!useHttp) return@withContext RecordResult(false, "没有直连相机")
        _recBusy.value = true
        try {
            // 已经在录（上次没停干净 / 相机自己开的）就别再发 2001，那会回 -22
            val nowSec = NovatekClient.recTime(cameraNet, baseHost)
            if (nowSec > 0) {
                _recSeconds.value = nowSec
                _recording.value = true
                return@withContext RecordResult(true, "已经在录像")
            }
            if (_captureMode.value != 1) {
                if (!setCaptureMode(1)) {
                    return@withContext RecordResult(false, "相机不接受切换到录像模式")
                }
                // 等管线稳住，太急会踩固件那条「刚起录 3 秒内别再切」的门控
                Thread.sleep(900)
            }
            repeat(2) { attempt ->
                NovatekClient.record(cameraNet, baseHost, true)
                val sec = awaitRecSeconds(timeoutMs = if (attempt == 0) 8000 else 4000)
                if (sec > 0) {
                    _recSeconds.value = sec
                    _recording.value = true
                    CamLog.d("REC", "确认开录：2016=$sec 秒")
                    return@withContext RecordResult(true, "录像中")
                }
                if (attempt == 0) Thread.sleep(600)
            }
            RecordResult(false, "相机没有开录（2016 一直是 0，看日志 REC 段）")
        } finally {
            _recBusy.value = false
        }
    }

    /**
     * 等到 `2016` 报出正数。
     *
     * @return 秒数，`0` = 超时仍没在录。中间断连（`-1`）不算失败，继续等 ——
     *   起录那一下相机本来就会断一下连接。
     */
    private fun awaitRecSeconds(timeoutMs: Long): Int {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last = 0
        var probes = 0
        while (System.currentTimeMillis() < deadline) {
            val sec = NovatekClient.recTime(cameraNet, baseHost)
            probes++
            if (sec > 0) return sec
            if (sec < 0 && probes > 3) {
                // 连续问不到：可能正卡在管线切换里，歇一下再来
                Thread.sleep(500)
            }
            last = sec
            Thread.sleep(400)
        }
        CamLog.d("REC", "等 2016 超时（最后一次=$last，问了 $probes 次）")
        return 0
    }

    suspend fun stopRecord(): Boolean = withContext(Dispatchers.IO) {
        if (!useHttp) return@withContext false
        _recBusy.value = true
        try {
            NovatekClient.record(cameraNet, baseHost, false)
            // 收尾要写文件（相机会关 mp4 的 moov），给它时间；期间断连也正常
            var sec = -1
            val deadline = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(400)
                sec = NovatekClient.recTime(cameraNet, baseHost)
                if (sec == 0) break
            }
            if (sec > 0) {
                // 5 秒还没停：再补一枪
                NovatekClient.record(cameraNet, baseHost, false)
                Thread.sleep(700)
                sec = NovatekClient.recTime(cameraNet, baseHost)
            }
            _recording.value = sec > 0
            _recSeconds.value = if (sec > 0) sec else 0
            CamLog.d("REC", "停录结果：2016=$sec")
            sec <= 0
        } finally {
            _recBusy.value = false
        }
    }

    // ──────────────────────── 预览用临时文件 ────────────────────────

    /** 相机相册里点开预览时，先把文件拉到这儿（不占用户相册，退出时清）。 */
    fun previewFile(name: String): File? {
        val ctx = appCtx ?: return null
        val dir = File(ctx.cacheDir, "preview")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, name)
    }

    fun clearPreviewCache() {
        runCatching { File(appCtx?.cacheDir, "preview")?.listFiles()?.forEach { it.delete() } }
    }

    fun disconnect() {
        runCatching { bridge?.disconnect() }
        runCatching { binder?.release() }
        binder = null
        useHttp = false
        cameraNet = null
        _recording.value = false
        _recBusy.value = false
        _modeBusy.value = false
        _recSeconds.value = 0
        _captureMode.value = 0
        unsupported.clear()
    }
}
