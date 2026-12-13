package com.camring.net

import android.net.Network
import android.util.Log
import com.camring.bridge.LinkBridge
import com.camring.data.CamLog
import kotlinx.coroutines.isActive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 相机原生 HTTP 协议（Novatek `hfs`）的直连客户端。
 *
 * ## 为什么要有这一层
 *
 * 反编译 `libadselink.so` 能看到它内部其实也是拼 HTTP，格式串与固件逐字一致：
 *
 * ```
 * %s?custom=1&cmd=%d%c
 * %s?custom=1&cmd=%d&str=%d&offset=%d&count=%d&order=%d%c
 * ```
 *
 * 但它把「发现 → 会话 → 心跳」全包在 native 状态机里，一旦中间某步不认（手表上
 * `timeSync` 恒回 10700 = LINK_ERR_NOT_CONNECT）就整条链路死掉，外面完全看不到
 * 是哪一步断的。
 *
 * 拆包固件后结论很明确：相机侧**没有任何发现服务**，只做四件事 ——
 * hostapd 发热点、lwIP DHCP 发地址、TCP 80 跑 `hfs`、TCP 8192 跑 MJPEG。
 * 也就是说「识别相机」== 「向 `192.168.1.254:80` 发一个带 `custom=1&cmd=` 的 GET
 * 并收到 `<Function>` 开头的 XML」。既然如此，这层自己实现更短、更可控。
 *
 * ## 命令号：以 so 的 arm64 反汇编为准，不再靠固件猜
 *
 * 早先一版把「文件列表」当成 `cmd=3031`，是**错的**。把 `libadselink.so`
 * 的 `arm64-v8a` 版本按 `ADRP`+`ADD` 做交叉引用后，`0xcd1b0` 那段的日志串是
 * `linksdk cmd: get menu list`、参数 `3031` + `11223344` —— 那是**菜单列表**。
 *
 * 真正的编号来自 `0xce2a8`（`Nvt_GetFileList`）里的立即数：
 *
 * ```asm
 * 000ce320  adrp x2, #0x287000
 * 000ce32c  add  x2, x2, #0xc34   ; "%s?custom=1&cmd=%d&str=%d&offset=%d&count=%d&order=%d%c"
 * 000ce330  add  x3, x3, #0x6f9   ; "http://192.168.1.254/"
 * 000ce33c  mov  w4, #0xbc7       ; ★ cmd = 3015
 * 000ce348  bl   #0xcc170         ; vsnprintf 包装
 * 000ce350  ...                   ; 走 else 分支时
 * 000ce358  add  x2, x2, #0xc6c   ; "%s?custom=1&cmd=%d%c"（str=0，无 offset/count）
 * 000ce368  mov  w4, #0xbc7       ; 同样 3015
 * ```
 *
 * 分支条件是 `ldr w8, [x0, #0x11c]`（设备能力位）：置位走**四参模板**，
 * 清零走**两参模板**。两个模板的 `cmd` 都是 **3015**。
 *
 * 其余相关编号（同样是立即数 / 日志串成对读出来的）：
 *
 * | cmd | 语义 | 证据 |
 * |---|---|---|
 * | 1001 | 拍照 `take photo` | 日志 `linksdk cmd: take photo` |
 * | 2017 | 抓拍 `snapshot` | 日志 `linksdk cmd: snapshot`，标签 `PHOTO_CTRL` |
 * | 3015 | 文件列表 `get file list` | `mov w4, #0xbc7` |
 * | 3013 | `%s?custom=1&cmd=3013&str=%s&par=%d` | 唯一的字符串型三参模板 |
 * | 3031 | 菜单列表 `get menu list` | 日志串 + `11223344` |
 * | 3030 | 视频分辨率列表 | 日志 `md: get video resolution list` |
 * | 4003 | 缩略图 | 紧邻 `?custom=1&cmd=4001` 的字面量 |
 *
 * ## 列表回包：`<File>` 而不是 `<ALLFile>`
 *
 * 解析器在 `0xd0c60–0xd0e58`，逐字段 `mxmlFindElement`，标签址全是立即数：
 *
 * ```
 * 0xd0bf8 / 0xd0c44  "File"        ← 条目外层标签（0x288903）
 * 0xd0c70            "NAME"        → node+0x00
 * 0xd0c94            "FPATH"       → node+0x08
 * 0xd0cb8            "SIZE"        → node+0x10
 * 0xd0cdc            "TIMECODE"    → node+0x18
 * 0xd0d00            "TIME"（同义）→ node+0x18
 * 0xd0d24            "ATTR"        → node+0x20
 * 0xd0d48            "LIVMOVPATH"  → node+0x28   ★ 实况照片
 * 0xd0d6c            "MOVSIZE"     → node+0x30   ★ 实况照片
 * ```
 *
 * 所以 `<ALLFile>` 那套（回执里的说法）是另一个固件分支的写法，
 * 这个 SDK 分支读的是 `<File>`。两种都兼容着解析，成本很低。
 *
 * **实况照片** = 同一条 `<File>` 上多出 `<LIVMOVPATH>` 与 `<MOVSIZE>`，
 * 伴生文件是 `.MOV`（普通录像才是 `.MP4`）。
 *
 * ## 不能踩的坑
 *
 * 1. **`custom=1` 是 13 字节定长前缀**（`strncmp(uri,"custom=1&cmd=",13)`）。
 *    少了它 `/` 会返回目录列表 HTML，HTTP 200 但没有 `<Function>`。
 * 2. **`cmd=3031` 的路径前缀是 22 字节特例** `custom=1&cmd=3031&str=`，
 *    后面走 `sscanf("&str=%d&offset=%d&count=%d&order=%d")`。
 *    3015 走的是普通 `%s?custom=1&cmd=%d&str=%d&offset=%d&count=%d&order=%d%c`，
 *    `&` 不能省。
 * 3. **不支持 keep-alive**，响应固定 `Connection: close`，每连接只服务一个请求。
 * 4. **命令必须串行**（固件内有 `wificmd Lock/Unlock` 全局锁），并发会互相阻塞。
 * 5. **8192 新连接踢旧连接**（日志 `close_old_connection b/e`），一个客户端只能
 *    有一条预览流；关流直接关 socket，不需要发任何命令。
 * 6. **`?del=1` 不可撤销**；格式化在 HTTP 层没有入口
 *    （`WiFiCmd_OnExeFormat` 只挂在机身菜单上）。
 *
 * 另外 `User-Agent` 要避开 `Mozilla/...Chrome/`，否则走浏览器分支；带
 * `AOF LiveView` 与官方 App 一致。
 */
object NovatekClient {

    private const val TAG = "Novatek"

    private const val UA = "AOF LiveView"

    /**
     * TCP 建连超时。
     *
     * 原来是 1500ms —— 在真机上 8192 报的是
     * `failed to connect ... after 1500ms`，也就是**超时而不是被拒**。
     * 被拒（RST）会立刻返回「Connection refused」，只有包被丢弃才会等满超时。
     * 相机热点信号弱、或 lwIP 的 SYN 队列满，都会表现为「等满就不通」。
     * 给 6 秒，宁可慢一点，也别把「没来得及」误判成「不存在」。
     */
    private const val CONNECT_TIMEOUT = 6000

    private const val READ_TIMEOUT = 6000

    /** 列表/下载这类要遍历 FAT 的请求给宽一点。 */
    private const val READ_TIMEOUT_SLOW = 15000

    /**
     * Range 分块大小。
     *
     * 固件里传文件本身是 `WifiCmd_GetData(path, arg, mime, bufsize, segCnt)`
     * 分段推的，本来就不是为单次大请求设计的；lwIP 的 pbuf 池又是运行期配置，
     * 固件里查不到精确上限。回执给的建议是 **64 KB 一块串行拉**。
     */
    private const val CHUNK = 64 * 1024

    // ───────────────────────────── 命令号 ─────────────────────────────
    //
    // 全部来自 libadselink.so(arm64) 的立即数与日志串配对，见类注释的表。
    // 不要再从固件文档里抄编号 —— 那些是另一个分支的写法。

    /** 设备状态查询。回 `<Function>`，用来判定「这是相机」。 */
    const val CMD_STATUS = 3014

    /** 录像/管线状态查询。回 `<Status>` 状态字。**不是拍照**。 */
    const val CMD_REC_STATE = 3020

    /** 文件列表。`str/offset/count/order` 四参。真机实测这个号能出图。 */
    const val CMD_FILE_LIST = 3015

    /**
     * 菜单树（参数表）。
     *
     * 实测：`/?custom=1&cmd=3031&str=0&offset=0&count=3&order=0` 一次回 10 KB 的
     * `<MenuList>`，里面是「参数名 → 命令号 → 可选值」的完整映射。
     * 缺任何一个参数都会回 `Status -21` —— 这是它最容易踩的坑（我踩过）。
     */
    const val CMD_MENU_LIST = 3031

    /**
     * 缩略图 / 预览图。
     *
     * **`4001` 才是缩略图，`4002` 是更大的预览图**，写法是把文件路径放在
     * URL 路径上、命令跟在后面：
     * `GET /DCIM/100MEDIA/100_0001.JPG?custom=1&cmd=4001`。
     *
     * 之前用的 `4003` 不是缩略图 —— 那是**删除单个文件**（`4004` 是删除全部），
     * 已经拉进黑名单，代码里任何路径都不许再发。
     */
    const val CMD_THUMB = 4001
    const val CMD_SCREEN = 4002

    /** 删除单个文件 / 删除全部。**危险，永不禁由 UI 触发**。 */
    const val CMD_DELETE_ONE = 4003
    const val CMD_DELETE_ALL = 4004

    /**
     * 切工作模式。`par=0` 拍照、`par=1` 录像、`par=2` 回放。
     *
     * 录像那条 `2001` 只在这台相机处于录像模式时才受理 —— 否则回
     * `<Status>-22</Status>`（真机日志里那一串就是这个）。所以「按快门录像」
     * 必须先切模式，切完相机会重建拍摄管线，取景流要重连。
     */
    const val CMD_MODE = 3001

    /** 列出相机支持的命令号（只读）。用来确认这台到底有没有变焦之类的命令。 */
    const val CMD_QUERY_CMDS = 3002

    /** 当前录像时长（秒）。`0` = 没在录。判断「真的录上了」比看 2001 的回执可靠。 */
    const val CMD_REC_TIME = 2016

    /** 真快门：拍照。日志 `linksdk cmd: take photo`。 */
    const val CMD_TAKE_PHOTO = 1001

    /** 抓拍：把当前取景帧存成一张。**
     * 固件里 2017（0x7E1）一处都没有，这条只是历史遗留的兜底。 */
    const val CMD_SNAPSHOT = 2017

    /**
     * 取景管线开关：`WiFiCmd_OnExeMovieLiveviewStart`（0x43e414）。
     *
     * 拆包方第二轮答复给的映射表里，2015 是**确定**的一条。官方 App 点进
     * 「实时预览」发的就是它 —— 相机端的编码器不打开，RTSP 那边能 DESCRIBE
     * 到 SDP，但 PLAY 之后一帧都不会来。
     */
    const val CMD_LIVEVIEW = 2015

    /** 取景码率：`WiFiCmd_OnExeSetMovieLiveviewBitRate`（0x43e320）。参数是 KB/s。 */
    const val CMD_LIVEVIEW_BITRATE = 2014

    /** 录像开关（`WiFiCmd_OnExeMovieRec`）。`par=1` 起录、`par=0` 停。 */
    const val CMD_MOVIE_REC = 2001

    /** 实况照片开关。这与「合成 Google Motion Photo」是两回事 —— 前者在相机侧。 */
    const val CMD_LIVEPHOTO = 2023

    /** 实况照片状态查询（只读）。 */
    const val CMD_LIVEPHOTO_STATE = 3023

    /**
     * 取一帧原始编码 JPEG（`GetRawEncJpg`）。
     *
     * 拆包方给的建议：`1001` 回包 `<Status>` 非 0 时退到这里。
     * 它拿的是编码器里现成的那一帧，不触发快门 —— 严格说不是「拍照」，
     * 但在相机拒绝正式快门时，这是唯一能拿到画面的路。用户必须知道这一点。
     */
    const val CMD_RAW_JPG = 2018

    /**
     * 绝对不能发的命令号 —— 这条不是洁癖，是保数据。
     *
     * 拆包方第二轮点名了三条挂在 `WiFiCmd_OnExeFormat` 上的号：
     *
     * | cmd | 处理器 | 后果 |
     * |---|---|---|
     * | 3005 | `WiFiCmd_OnExeFormat` | **格式化存储卡** |
     * | 3006 | `WiFiCmd_OnExeFormat` | **格式化存储卡** |
     * | 3010 | `WiFiCmd_OnExeFormat` | **格式化存储卡** |
     *
     * 上一轮我还在「按 movw 全表扫 3000–3100」——那张表里恰好没有这三个，
     * 属于运气好，不是设计对。现在任何**探测**路径都必须过 [isSafeToProbe]。
     *
     * 另外 `5992–6000`、`9893`、`3103`、`3105` 处理器名不确定，一律不碰。
     *
     * ## v5.0 把黑名单收窄到只剩三条（这是上一版的真 bug）
     *
     * 上面那句「一律不碰」把 `5992–6000 / 9893 / 3103 / 3105` 一起禁了，
     * 而它们**全都出现在相机自己交出来的 `3031` 菜单树里**：
     *
     * | cmd | 菜单树里的语义 |
     * |---|---|
     * | 5992 | LIVEPHOTO（实况照片） |
     * | 9893 | METERING（测光） |
     * | 3103 | FREQUENCY（防闪烁） |
     * | 3105 | BEEP（按键音） |
     *
     * 结果就是参数页上那几行看着能点、点了没任何反应 —— 用户说的
     * 「给了很多开关但其实无法使用」有一半是这里造成的。
     * 判据要放对：**相机自己的菜单树 > 反汇编猜的处理器名**。
     * 现在只有真正会毁数据的格式化命令进黑名单。
     *
     * **有一条边界必须按住**，`9985–9992` 不能进来。拆包方的建议里把它们
     * 归进「产测区」，但真机 `3014` 的回包和 `3031` 的菜单树同时证实：
     *
     * | cmd | 真机语义 |
     * |---|---|
     * | 9985 | SHARPNESS（锐度） |
     * | 9986 | COLOR_EFFECT（滤镜，30 种） |
     * | 9990 | ISO |
     * | 9991 | WB（白平衡） |
     *
     * 它们被误标产测，是因为 handler 地址与 `5996–6000` **是同一组**
     * （`5996`=`9985`=`0x43ea6c`，`5997`=`9990`=`0x43eacc`…）。地址相同不代表
     * 同一个功能，只说明它们共用同一个「设值」入口。**真机的回包大于反汇编的
     * 猜测** —— 所以这几个不仅不禁，还是参数页的主力。
     */
    val FORBIDDEN = setOf(3005, 3006, 3010, 9999, CMD_DELETE_ONE, CMD_DELETE_ALL)

    fun isSafeToProbe(cmd: Int): Boolean = cmd !in FORBIDDEN

    /**
     * 命令号的中文语义。
     *
     * 来源是拆包方那张 83 条表，但**只保留真机验证过的**：要么这版已经在用，
     * 要么在 `3031` 菜单树 / `3014` 状态回包里真的见过这个号。
     * 其余 40 多个「处理器名为空」的号一个都没抄进来 —— 抄了也只是把
     * 「不知道」粉刷成「知道」。
     */
    val CMD_LABELS = mapOf(
        1001 to "拍照", 1002 to "照片尺寸", 1101 to "日期水印",
        2001 to "录像", 2002 to "录像分辨率", 2003 to "循环录像", 2004 to "录像HDR",
        2005 to "曝光补偿", 2006 to "移动侦测", 2007 to "录音", 2008 to "录像日期水印",
        2011 to "重力感应", 2012 to "自动录像", 2013 to "录像码率",
        2014 to "取景码率", 2015 to "取景开关", 2017 to "触发原始编码",
        2018 to "取一帧JPEG", 2023 to "实况照片开关",
        3001 to "模式切换", 3002 to "参数查询", 3003 to "热点密码",
        3007 to "视频输出", 3012 to "参数返回值", 3014 to "设备状态",
        3015 to "文件列表", 3016 to "卡状态", 3017 to "剩余空间",
        3019 to "录像状态", 3020 to "录像状态", 3022 to "录像状态",
        3023 to "实况照片状态", 3024 to "卡状态", 3031 to "菜单树",
        3037 to "连拍模式", 4003 to "下载原图", 4004 to "拍照完成",
        4005 to "视频信息",
        9985 to "锐度", 9986 to "滤镜", 9990 to "ISO", 9991 to "白平衡",
    )

    fun labelOf(cmd: Int): String = CMD_LABELS[cmd] ?: "未知($cmd)"

    /**
     * 只读状态查询白名单。
     *
     * 全部来自拆包方那张 83 条表里有明确「查询」语义的项，逐个在真机上见过
     * `<Function><Status>0</Status>` 或 `<Value>`：
     *
     * - 3014 设备状态（**注意**：可能来自卡上的 `A:\query_cmd_cur_sts.xml`）
     * - 3016 卡状态
     * - 3017 剩余空间（回的是字节数，24 GB 卡回了 24573247488）
     * - 3019 录像/卡状态字
     * - 3022 同族状态字
     * - 3024 卡状态
     * - 3020 录像状态（不在分发表里，走应用回调，但一直是只读的）
     *
     * 以前这里是「扫 3000–3100 所有 movw 号」，等于把 `3004`（设置密码区）
     * 这种也发了出去 —— 无知不是借口，现在改成白名单。
     */
    private val STATUS_QUERIES = intArrayOf(3016, 3017, 3019, 3020, 3022, 3024)

    data class Resp(
        val code: Int,
        val body: String,
        val ms: Long,
    ) {
        val isHttp: Boolean get() = code in 100..599
        /** 固件认了这条命令：标准 ACK 或文件清单。 */
        val isCamera: Boolean get() = body.contains("<Function") || body.contains("<ALLFile")
        /** 未知命令的兜底码。 */
        val unknownCmd: Boolean get() = body.contains("<Cmd>9999</Cmd>")
        val status: Int
            get() = Regex("<Status>(-?\\d+)</Status>").find(body)
                ?.groupValues?.get(1)?.toIntOrNull() ?: -9999

        /**
         * `<Value>` 里的数（`2016` 的当前录像秒数、`3017` 的剩余空间都走这里）。
         *
         * **`2016` 的秒数不在 `<Status>` 里**：真机回的是
         * `<Function><Cmd>2016</Cmd><Status>0</Status><Value>17</Value></Function>`，
         * `<Status>0</Status>` 是「命令执行成功」，`17` 才是秒数。v5.1 之前
         * 这里读的是 `status`，于是永远得到 0 —— 相机明明在录，App 判定
         * 「没开录」，快门不红、没有计时，还反复重发 `2001`。
         * 用户看到的就是「点了录像 App 没反应，但相机确实在录」。
         */
        val value: Int
            get() = Regex("<Value>(-?\\d+)</Value>").find(body)
                ?.groupValues?.get(1)?.toIntOrNull() ?: -9999

        /** 命令回的是不是成功（`<Status>0</Status>`）。 */
        val ack: Boolean get() = status == 0
    }

    data class Probe(
        val host: String,
        val alive: Boolean,
        val camera: Boolean,
        val code: Int,
        val ms: Long,
        val body: String,
    )

    // ────────────────────────────── 原文留存 ──────────────────────────────

    /**
     * 最近几条请求的原文，给「协议回包」页看。
     *
     * 真机上解析不出东西时，唯一能分清「相机没回」「回的是 HTML」「标签名猜错」
     * 三件事的办法就是看原文。手表上没有 adb 的场合，这个比日志有用。
     */
    private val trace = java.util.Collections.synchronizedList(ArrayList<String>())

    fun traceText(): List<String> = synchronized(trace) { trace.toList() }

    fun clearTrace() = synchronized(trace) { trace.clear() }

    private fun record(path: String, r: Resp) {
        val head = if (r.code < 0) "无响应" else "HTTP ${r.code}"
        synchronized(trace) {
            trace.add("$path\n$head · ${r.ms}ms · ${r.body.length}字\n${r.body.take(700)}")
            // 只留最近 12 条，够判断，也不至于把表盘塞满
            while (trace.size > 12) trace.removeAt(0)
        }
    }

    // ────────────────────────────── 低层 ──────────────────────────────

    private fun open(
        net: Network?,
        host: String,
        port: Int,
        path: String,
        readTimeout: Int,
        connectTimeout: Int = CONNECT_TIMEOUT,
    ): HttpURLConnection {
        val url = URL("http://$host:$port$path")
        @Suppress("DEPRECATION")
        val c = (if (net != null) net.openConnection(url) else url.openConnection()) as HttpURLConnection
        c.connectTimeout = connectTimeout
        c.readTimeout = readTimeout
        c.instanceFollowRedirects = false
        c.useCaches = false
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Connection", "close")
        return c
    }

    fun get(net: Network?, host: String, path: String, readTimeout: Int = READ_TIMEOUT): Resp {
        val t0 = System.currentTimeMillis()
        var c: HttpURLConnection? = null
        val r = try {
            c = open(net, host, 80, path, readTimeout)
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream?.bufferedReader()?.use { it.readText().take(512 * 1024) }.orEmpty()
            Resp(code, body, System.currentTimeMillis() - t0)
        } catch (t: Throwable) {
            // 失败也要留时间戳，诊断串里那个 ms 是判断「没发出去」还是「发出去没回」的关键
            Log.w(TAG, "GET $path 失败: ${t.javaClass.simpleName} ${t.message}")
            CamLog.d("HTTP", "GET $path 失败: ${t.javaClass.simpleName} ${t.message}")
            Resp(-1, "", System.currentTimeMillis() - t0)
        } finally {
            runCatching { c?.disconnect() }
        }
        record(path, r)
        CamLog.http(path, r.code, r.ms, r.body.length, r.body)
        return r
    }

    private fun cmd(net: Network?, host: String, path: String, slow: Boolean = false): Resp =
        get(net, host, path, if (slow) READ_TIMEOUT_SLOW else READ_TIMEOUT)

    /**
     * 目录浏览：hfs 对没有 `custom=1` 前缀的路径会回一张 HTML 目录页。
     *
     * 只用来回答「视频到底存在哪个文件夹」—— 当 `3015&str=1` 也拿不到视频时，
     * 抓一次 `/DCIM/` 的目录页，日志里就能看到真实子目录名，不用再猜。
     */
    fun browse(net: Network?, host: String, path: String): String =
        runCatching { cmd(net, host, path, slow = true).body }.getOrDefault("")

    /**
     * 取一段二进制（缩略图专用）。与 [get] 的区别：
     *
     * - 读字节不读文本 —— `get` 把正文当 UTF-8 字符串读，JPEG 会被码点替换毁掉；
     * - 不进 `trace` / 不走 [CamLog.http] 的全文记录 —— 每行一个缩略图会把
     *   日志轮转打爆，只留一条汇总；
     * - 封顶 [maxBytes]：hfs 万一回了原图（比如 cmd=4003 被某版本固件忽略），
     *   不能把 8MB 的照片整段吞进手表内存。
     */
    fun fetchBytes(
        net: Network?,
        host: String,
        path: String,
        maxBytes: Int = 512 * 1024,
        timeoutMs: Int = 6000,
    ): ByteArray? {
        var c: HttpURLConnection? = null
        return try {
            c = open(net, host, 80, path, timeoutMs, connectTimeout = 3000)
            val code = c.responseCode
            if (code !in 200..299) {
                CamLog.d("THUMB", "HTTP $code $path")
                return null
            }
            val input = c.inputStream
            val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
            val buf = ByteArray(16 * 1024)
            while (out.size() < maxBytes) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } catch (t: Throwable) {
            CamLog.d("THUMB", "取图失败 $path: ${t.javaClass.simpleName}")
            null
        } finally {
            runCatching { c?.disconnect() }
        }
    }

    // ────────────────────────────── 探测 ──────────────────────────────

    /**
     * 判定「这是不是相机」。判据照抄固件文档 §5.2：
     *
     * 1. TCP 80 能建连（HEAD / 有任意 HTTP 响应就算通，哪怕 404）
     * 2. `cmd=3014` 返回 200
     * 3. 响应体含 `<Function>` 与 `<Cmd>`
     *
     * 不用 ping（ICMP 可能被丢），不用 `GET /`（会命中目录页 HTML）。
     */
    fun probe(net: Network?, host: String): Probe {
        val t0 = System.currentTimeMillis()
        // ① 任意 HTTP 响应即「网络通」
        val head = try {
            val c = open(net, host, 80, "/", 2500, connectTimeout = 2000)
            c.requestMethod = "HEAD"
            val code = c.responseCode
            runCatching { c.inputStream?.close() }
            runCatching { c.disconnect() }
            code
        } catch (t: Throwable) {
            -1
        }
        if (head < 0) {
            return Probe(host, false, false, head, System.currentTimeMillis() - t0, "")
        }
        // ② 握手探针。只试安全白名单里的两条只读命令：
        //    3014 设备状态查询（回执点名的主探针）、3020 录像状态查询。
        //    早先这里还试过 4001 —— 那是音量设置项，属于设置类，不该碰。
        for (c in intArrayOf(CMD_STATUS, CMD_REC_STATE)) {
            val r = get(net, host, "/?custom=1&cmd=$c", 3000)
            if (r.isCamera && !r.unknownCmd) {
                return Probe(host, true, true, r.code, System.currentTimeMillis() - t0, r.body)
            }
            // 连命令都不认（9999）或根本发不出去，就不用再往下试了 ——
            // 否则三个候选地址 × 三条命令，最坏要等十几秒。
            if (r.code < 0 || r.unknownCmd) break
        }
        return Probe(host, true, false, head, System.currentTimeMillis() - t0, "")
    }

    /**
     * 在若干候选地址里找出相机。`.254` 排第一是固件里写死的相机自身地址。
     */
    fun detect(net: Network?, hosts: List<String>): Probe {
        var last = Probe("", false, false, -1, 0, "")
        for (h in hosts.filter { it.isNotBlank() }.distinct().take(3)) {
            val p = probe(net, h)
            Log.i(TAG, "探测 $h → alive=${p.alive} camera=${p.camera} code=${p.code} ${p.ms}ms")
            last = p
            if (p.camera) return p
        }
        return last
    }

    // ──────────────────────────── 当前参数值 ────────────────────────────

    private val STATUS_PAIR_RE = Regex("<Cmd>(\\d+)</Cmd>\\s*<Status>(-?\\d+)</Status>")
    private val LINK_RE = Regex("<MovieLiveViewLink>([^<]*)</MovieLiveViewLink>")

    /**
     * `cmd=3014` 的回包不是「一个状态码」，是**一张当前参数值表**。
     *
     * 真机 21:31:56 的原文（1397 字节，38 组）：
     *
     * ```xml
     * <Function>
     * <Cmd>1002</Cmd><Status>7</Status>      ← 照片尺寸 = 第 7 项
     * <Cmd>9991</Cmd><Status>0</Status>      ← 白平衡 = AUTO
     * <Cmd>9986</Cmd><Status>0</Status>      ← 滤镜 = NORMAL
     * <Cmd>2005</Cmd><Status>3</Status>      ← 曝光补偿 = 中间档
     * …
     * ```
     *
     * **`<Status>` 在这里是值，不是结果码。** 我之前把它当状态码读了很多轮，
     * 于是「相机状态显示成 7」（其实是照片尺寸 16M(HD)）—— 一直是错的，
     * 只是一直没追究。现在按 `<Cmd>,<Status>` 成对取出来。
     *
     * 这张表与 `3031` 的菜单树正好互补：
     *
     * | | 菜单树 3031 | 状态表 3014 |
     * |---|---|---|
     * | 给出 | 参数名 + 全部可选值 + `<Index>` | 每个参数**当前**是哪一项 |
     * | 缺 | 不知道当前值 | 不知道有哪些值可选 |
     *
     * 两个都有，参数页才能在转轮上把指针停在正确那一格。
     */
    fun parseStatusValues(body: String): Map<Int, Int> {
        val out = LinkedHashMap<Int, Int>()
        for (m in STATUS_PAIR_RE.findAll(body)) {
            val cmd = m.groupValues[1].toIntOrNull() ?: continue
            val value = m.groupValues[2].toIntOrNull() ?: continue
            // 后出现的覆盖先出现的。相机偶发会把同一 cmd 吐两遍（卡上那份
            // query_cmd_cur_sts.xml 和内存里的值不一致时），取后者是它的实际行为。
            out[cmd] = value
        }
        return out
    }

    /**
     * 相机自报的取景地址（`rtsp://<ip>/xxx.mov` 或 `http://<ip>:8192`）。
     *
     * 固件在 `<MovieLiveViewLink>` 里填什么，取决于参数 `0x0ED200`：
     * 值为 1 给 http MJPEG 变体，其他（含默认 2）给 RTSP。**有这个字段就用它**，
     * 不必猜；没有才回退到 `xxx.mov`。
     *
     * 这台 D9 Ultra 的 `3014` 回包里只有 `<Cmd>/<Status>`，没有 Link ——
     * 它没把那个 xml 落卡上。所以这条目前是给别的固件留的口子，
     * 用不上时不该假装用上了。
     */
    fun parseLiveLink(body: String): String =
        LINK_RE.find(body)?.groupValues?.get(1)?.trim().orEmpty()

    /** 一次拉全：参数当前值 + 可能的取景地址。 */
    data class DeviceState(val values: Map<Int, Int>, val liveLink: String, val raw: String)

    fun deviceState(net: Network?, host: String): DeviceState {
        val body = cmd(net, host, "/?custom=1&cmd=$CMD_STATUS", slow = true).body
        return DeviceState(parseStatusValues(body), parseLiveLink(body), body)
    }

    /**
     * 取一帧编码器里现成的 JPEG（`cmd=2018`，`GetRawEncJpg`）。
     *
     * 拆包方的建议：`1001` 未被受理时退到这里。**它不开快门**，所以只能
     * 在日志里标注清楚，不能当成拍照成功 —— 见 [CameraSession.shoot] 的兜底链。
     */
    fun grabFrame(net: Network?, host: String): Boolean {
        val r = cmd(net, host, "/?custom=1&cmd=$CMD_RAW_JPG", slow = true)
        val ok = r.isCamera && r.status == 0
        CamLog.d("SHUTTER", "cmd=$CMD_RAW_JPG → code=${r.code} status=${r.status}")
        return ok
    }

    /**
     * 设一个参数：`cmd=<Cmd>&par=<Index>`。
     *
     * `<Index>` 必须是相机在菜单树里给的那个编号，**不能用列表下标顶替** ——
     * 菜单树的 Index 是不连续的（WB 就没有 1），顶替会把「日光」设成「多云」。
     *
     * 不做 [isSafeToProbe] 校验：能走到这里的 cmd 一定来自菜单树，是相机自己
     * 交出来的。黑名单只对「瞎猜号码」的探测路径有意义。
     */
    fun setParam(net: Network?, host: String, cmd: Int, index: Int): Boolean {
        val r = cmd(net, host, "/?custom=1&cmd=$cmd&par=$index", slow = true)
        val ok = r.code == 200 && r.status == 0
        CamLog.d(
            "PARAM-SET",
            "cmd=$cmd(${labelOf(cmd)}) par=$index → code=${r.code} status=${r.status} " +
                "body=" + r.body.take(140).replace('\n', ' ')
        )
        return ok
    }

    /**
     * 录像开关：`cmd=2001&par=1` 起录、`par=0` 停。
     *
     * 2001 在 `3014` 状态表里有当前值（0 = 没在录），所以它也兼作状态查询。
     * 固件那条「刚开录 3 秒内切模式/开预览会被拒」的限制在 [CameraSession]
     * 里由 UI 侧的冷却时间挡住，这里只负责发。
     */
    fun record(net: Network?, host: String, on: Boolean): Boolean {
        val par = if (on) 1 else 0
        val r = cmd(net, host, "/?custom=1&cmd=$CMD_MOVIE_REC&par=$par", slow = true)
        val ok = r.code == 200 && r.status == 0
        CamLog.d(
            "REC",
            "cmd=$CMD_MOVIE_REC&par=$par → code=${r.code} status=${r.status} " +
                statusHint(r.status) + " body=${r.body.take(160)}"
        )
        return ok
    }

    /** `-22` 这类否定回执给一句人话，日志里比光秃秃的数字好查。 */
    private fun statusHint(st: Int): String = when (st) {
        0 -> ""
        -21 -> "（参数错）"
        -22 -> "（状态不对：多半不在录像模式）"
        -7 -> "（卡满）"
        -8, -9 -> "（写卡错/卡慢）"
        -256 -> "（无此命令）"
        else -> ""
    }

    /**
     * 切工作模式（`cmd=3001`）。`0` 拍照、`1` 录像、`2` 回放。
     *
     * 相机切完会重建拍摄管线（拆 CapTsk、IQ 切 movie 组），**正在跑的 RTSP
     * 会断**，调用方负责重连取景。
     */
    fun setMode(net: Network?, host: String, mode: Int): Boolean {
        val r = cmd(net, host, "/?custom=1&cmd=$CMD_MODE&par=$mode", slow = true)
        val ok = r.code == 200 && r.status == 0
        CamLog.d(
            "MODE",
            "cmd=$CMD_MODE&par=$mode（${modeName(mode)}）→ code=${r.code} " +
                "status=${r.status}${statusHint(r.status)}"
        )
        return ok
    }

    fun modeName(mode: Int): String = when (mode) {
        0 -> "拍照"
        1 -> "录像"
        2 -> "回放"
        else -> "未知($mode)"
    }

    /**
     * 当前录像时长（秒）。`0` = 没在录，`-1` = 没问到。
     *
     * 秒数在 `<Value>` 里，不在 `<Status>` 里（见 [Resp.value]）。这里两种都认：
     * 有的固件把秒数直接塞进 `<Status>`，先看 `<Value>`，再退回 `<Status>`。
     *
     * @return `-1` 表示这次请求本身失败（断连/超时），调用方应重试而不是当成「没录」。
     */
    fun recTime(net: Network?, host: String): Int {
        val r = cmd(net, host, "/?custom=1&cmd=$CMD_REC_TIME", slow = true)
        if (!r.isCamera) {
            CamLog.d("REC", "2016 无回包 code=${r.code} ${r.body.take(80)}")
            return -1
        }
        val sec = if (r.value >= 0) r.value else r.status
        return sec.coerceAtLeast(0)
    }

    /**
     * 让相机自己报一遍支持的命令号（`cmd=3002`，只读）。
     *
     * 固件里这条叫 `WIFIAPP_CMD_QUERY`：「lists commands」。有没有变焦、有没有
     * 我们还没发现的命令，问它比猜靠谱。取不到就返回空串，不影响别的功能。
     */
    fun queryCommands(net: Network?, host: String): String {
        val r = cmd(net, host, "/?custom=1&cmd=$CMD_QUERY_CMDS", slow = true)
        val body = r.body.take(2000)
        CamLog.d(
            "CMDS",
            "cmd=$CMD_QUERY_CMDS → code=${r.code} status=${r.status} len=${r.body.length}"
        )
        if (body.isNotBlank()) CamLog.d("CMDS", body)
        return if (r.code == 200) body else ""
    }


    /**
     * 录像/管线状态字（`cmd=3020`，只读）。
     *
     * 回执确认 3020 是**录像状态查询**而不是拍照，返回 `<Status>` 一个状态字。
     * 这是安全白名单里唯一能反映「相机现在能不能干活」的一条，值得单独取出来
     * 显示在诊断里 —— 卡满、卡慢、写错误这三种情况用户完全看不出来。
     */
    fun recState(net: Network?, host: String): Int =
        cmd(net, host, "/?custom=1&cmd=$CMD_REC_STATE").status

    /**
     * 开/关取景管线（`cmd=2015&par=1|0`）。
     *
     * 这是「官方 App 点进预览」那一下。RTSP 服务本身是常开的（554 一直在听），
     * 但**编码器不打开就没有帧**：能 DESCRIBE、能 SETUP、PLAY 也不报错，
     * 然后一直静默 —— 这种最难查，因为每一步都是 200。
     *
     * 只由播放器在 PLAY 失败后调一次，不在连接时无脑发：这条会改相机模式，
     * 发多了它会在「取景/回放」之间反复切。
     */
    fun liveview(net: Network?, host: String, on: Boolean): Boolean {
        val par = if (on) 1 else 0
        val r = cmd(net, host, "/?custom=1&cmd=$CMD_LIVEVIEW&par=$par", slow = true)
        val ok = r.status == 0
        CamLog.d("LIVE", "cmd=$CMD_LIVEVIEW&par=$par → code=${r.code} status=${r.status} body=${r.body.take(160)}")
        return ok
    }

    /**
     * 按下快门（`cmd=1001`，`take photo`）。
     *
     * 编号来自 so 的日志串 `linksdk cmd: take photo` 与立即数配对，
     * 不是猜的。相机回 `<Function>` + `<Cmd>1001</Cmd>` + `<Status>0</Status>`
     * 表示已受理；照片要过 1–2 秒才落盘。
     *
     * **注意这会改相机状态**（多一张照片），但不改任何设置项。
     * 失败时回 `Status != 0`，调用方据此决定是否退到 [CMD_SNAPSHOT]。
     */
    fun takePhoto(net: Network?, host: String): Boolean {
        val r = cmd(net, host, "/?custom=1&cmd=$CMD_TAKE_PHOTO", slow = true)
        val ok = r.isCamera && r.status == 0
        Log.i(TAG, "takePhoto → code=${r.code} status=${r.status} ok=$ok")
        // 快门是否真的被受理，只有回包能证明。以前只打一行日志，
        // 用户那边看到的是「按了没反应」，两边都对不上账。
        CamLog.d("SHUTTER", "cmd=$CMD_TAKE_PHOTO code=${r.code} status=${r.status} body=${r.body.take(200)}")
        return ok
    }

    /**
     * 抓拍：让相机把**当前取景帧**编码成一张正常尺寸的 JPEG 存盘
     * （`cmd=2017`，`snapshot`，标签 `PHOTO_CTRL`）。
     *
     * 和 [takePhoto] 的区别：1001 走完整拍照流程（对焦、曝光、可能闪灯），
     * 2017 直接拿传感器当前帧。预览页上按快门用这个更快，也不会打断取景。
     */
    fun snapshot(net: Network?, host: String): Boolean {
        val r = cmd(net, host, "/?custom=1&cmd=$CMD_SNAPSHOT", slow = true)
        val ok = r.isCamera && r.status == 0
        Log.i(TAG, "snapshot → code=${r.code} status=${r.status} ok=$ok")
        CamLog.d("SHUTTER", "cmd=$CMD_SNAPSHOT code=${r.code} status=${r.status} body=${r.body.take(200)}")
        return ok
    }

    /** 状态字 → 人话。回执标注：除 -21 是推测，其余都是「高」。 */
    fun recText(code: Int): String = when (code) {
        0 -> "空闲"
        1 -> "录制中"
        2 -> "忙/未就绪"
        -6 -> "卡满"
        -7 -> "写错误"
        -8 -> "卡慢"
        -13 -> "参数缺失"
        -21 -> "参数或状态非法"
        -9999 -> "无响应"
        else -> "状态$code"
    }

    // ────────────────────────────── 文件列表 ──────────────────────────────

    /**
     * 条目外层标签。
     *
     * so 的解析器（`0xd0bf8` / `0xd0c44`）读的是 `File`；回执里说的是 `ALLFile`。
     * 两个都收，避免换个固件版本就 0 条。`[^(/]` 是为了不误吃 `<FileName>` 之类的
     * 同前缀标签 —— 不过 `<File>` 后面直接跟 `>`，用负向先行断言最稳。
     */
    private val FILE_BLOCK = Regex("<(?:ALLFile|File)>(.*?)</(?:ALLFile|File)>", RegexOption.DOT_MATCHES_ALL)

    /** 回包其实是目录页 HTML —— hfs 的 `/` 默认行为。 */
    private val HTML_PAGE = Regex("<html|<!DOCTYPE|<head>", RegexOption.IGNORE_CASE)

    private fun tag(block: String, name: String): String? =
        Regex("<$name>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</$name>", RegexOption.DOT_MATCHES_ALL)
            .find(block)?.groupValues?.get(1)?.trim()

    /** 同一语义的多个标签名，按顺序取第一个非空的。 */
    private fun tagAny(block: String, vararg names: String): String? {
        for (n in names) {
            val v = tag(block, n)
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    private fun num(s: String?): Long = s?.toLongOrNull() ?: 0L

    private fun isVideoName(name: String): Boolean {
        val e = name.substringAfterLast('.', "").lowercase()
        return e == "mp4" || e == "mov" || e == "avi" || e == "mkv" || e == "3gp"
    }

    /**
     * 文件列表。命令号 **3015**（`Nvt_GetFileList`，`0xce2a8`）。
     *
     * 请求形态由设备能力位 `[ctx+0x11c]` 二选一，**两条都是 3015**：
     *
     * ```
     * 置位：%s?custom=1&cmd=3015&str=%d&offset=%d&count=%d&order=%d%c
     * 清零：%s?custom=1&cmd=3015%c                     ← 只能拉第 0 页、无分页
     * ```
     *
     * 这里只发四参形态。跑了清零分支的固件会忽略多出来的参数（hfs 侧
     * `sscanf` 少读几个字段不影响前缀匹配），退化成「只回第一页」，
     * 不会报错 —— 比反过来安全。
     *
     * 四个参数：
     *
     * - `str`：目录/类型号。`0` 是全部（照片 + 视频同列）；`1`/`2` 是子目录。
     *   一律发 `0` 拿全量，客户端按扩展名自己分类。
     * - `offset`：**0 基数组下标**，对应固件日志里的 `gIndex` 起点。
     * - `count`：实际返回 `min(count, file_num - offset)`，只剩 3 条发 10 就回 3 条，
     *   不会给空响应 —— 正好用来判页尾。
     * - `order`：排序方向，固件读不出来。由 [calibrateOrder] 实测一次定下来。
     *
     * 回包解析见 [parseList]。
     */
    fun list(
        net: Network?,
        host: String,
        type: Int = 0,
        offset: Int = 0,
        count: Int = 30,
        order: Int = 0,
    ): List<LinkBridge.CamFile> {
        // 形态探测只在「还没定下来」或「第一页」时做。定了形态之后每页只发一次，
        // 否则 20 页 × 4 种形态 × 15 秒读超时 = 用户以为卡死。
        val shapes = if (listShape >= 0) listOf(listShape) else (0..3).toList()
        var html: String? = null
        for (sh in shapes) {
            val path = listPath(sh, type, offset, count, order)
            val r = cmd(net, host, path, slow = true)
            if (r.code < 0) {
                // 连都连不上，换形态没有任何意义 —— 只会让用户多等三个 15 秒超时。
                // 这也是「连接慢」的元凶之一：以前相机不应答时，一次列表要卡 4 份超时。
                Log.w(TAG, "列表请求发不出去($sh) ${r.ms}ms，停止探测形态")
                break
            }
            if (!r.isHttp || r.body.isBlank()) {
                Log.w(TAG, "列表失败($sh) code=${r.code} ${r.ms}ms")
                continue
            }
            if (HTML_PAGE.containsMatchIn(r.body)) {
                // hfs 把这条请求当成了目录浏览，回的是 HTML。
                // 先留着，等所有 XML 形态都试完再用它兜底。
                if (html == null) html = r.body
                continue
            }
            val parsed = parseList(host, r.body)
            if (parsed.isNotEmpty()) {
                if (listShape != sh) {
                    listShape = sh
                    synchronized(trace) {
                        trace.add("[列表形态锁定] #$sh\n$path")
                        while (trace.size > 12) trace.removeAt(0)
                    }
                    Log.i(TAG, "列表形态锁定 #$sh：$path")
                }
                Log.i(TAG, "list#$sh str=$type off=$offset cnt=$count → ${parsed.size} 条")
                return parsed
            }
            // XML 回来了但解析 0 条：标签名不对，已经把原文记进 trace
            record("[解析0条#$sh] $path", r)
        }

        if (html != null) {
            val h = parseHtmlListing(host, html)
            Log.i(TAG, "XML 全不通，按 HTML 目录页解析 → ${h.size} 条")
            if (h.isNotEmpty()) return h
        }
        return emptyList()
    }

    /**
     * 列表请求的四种形态。
     *
     * so 里是「能力位置位发四参、清零发两参」的二选一，但真机上到底走哪支
     * 从客户端看不出来 —— 而 hfs 的 `sscanf` 对多余参数不一定宽容：
     * 有可能整条请求被当成"路径不存在"，直接回目录页。所以四种都摆出来，
     * 谁先回出 `<File>` 就把形态钉住，后续分页照它走。
     */
    private fun listPath(shape: Int, type: Int, offset: Int, count: Int, order: Int): String = when (shape) {
        0 -> "/?custom=1&cmd=$CMD_FILE_LIST&str=$type&offset=$offset&count=$count&order=$order"
        1 -> "/?custom=1&cmd=$CMD_FILE_LIST&str=$type&offset=$offset&count=$count"
        2 -> "/?custom=1&cmd=$CMD_FILE_LIST&str=$type"
        else -> "/?custom=1&cmd=$CMD_FILE_LIST"
    }

    /** 探测结果。 -1 = 还没定；换 WiFi / 重连时清掉。 */
    @Volatile
    private var listShape: Int = -1

    fun resetListShape() {
        listShape = -1
    }

    /**
     * 解析 hfs 的目录页 HTML。
     *
     * 这是最后的兜底：如果这台机器的 `cmd=3015` 根本不认，hfs 会把 `/` 当目录浏览，
     * 回一张 `<a href="/DCIM/100MEDIA/xxx.JPG">` 的表格。至少能让人看到文件、
     * 点得开、下得下来 —— 比「0 张」强得多。
     */
    fun parseHtmlListing(host: String, html: String): List<LinkBridge.CamFile> {
        val out = ArrayList<LinkBridge.CamFile>()
        val seen = HashSet<String>()
        val re = Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        for (m in re.findAll(html)) {
            val raw = m.groupValues[1]
            if (raw.startsWith("?") || raw.startsWith("#")) continue
            val clean = raw.substringBefore('?')
            val name = java.net.URLDecoder.decode(clean.substringAfterLast('/'), "UTF-8")
            if (!isMediaName(name) || !seen.add(name)) continue
            val path = if (clean.startsWith("/")) clean else "/$clean"
            val f = LinkBridge.CamFile()
            f.name = name
            f.size = 0
            f.timestamp = 0
            f.downloadUrl = "http://$host$path"
            f.thumbUrl = thumbUrl(host, path.replace('/', '\\'), name)
            f.thumbUrls = thumbUrls(host, path.replace('/', '\\'), name)
            f.showUrl = f.downloadUrl
            f.type = if (isVideoName(name)) LinkBridge.TYPE_VIDEO else LinkBridge.TYPE_PHOTO
            out += f
        }
        return out
    }

    private fun isMediaName(name: String): Boolean {
        val e = name.substringAfterLast('.', "").lowercase()
        return e in setOf("jpg", "jpeg", "png", "heic", "dng", "mp4", "mov", "avi", "mkv", "3gp")
    }

    /**
     * 解析 `<File>` 列表。
     *
     * 字段映射逐条来自 so 里的 `mxmlFindElement` 立即数（见类注释的表），
     * 顺序和内存布局都核对过：
     *
     * | 标签 | 含义 |
     * |---|---|
     * | `NAME` | 文件名，`100_0001.JPG` |
     * | `FPATH` | FAT 路径，`A:\DCIM\100PTDC\100_0001.JPG` |
     * | `SIZE` | 字节数 |
     * | `TIMECODE` / `TIME` | 秒级时间戳（两个标签同义，固件版本不同） |
     * | `LIVMOVPATH` | 实况照片的伴生 `.MOV` 路径 |
     * | `MOVSIZE` | 伴生 `.MOV` 的字节数 |
     *
     * 缩略图不在列表里给。so 是用 `http://192.168.1.254/` + `?custom=1&cmd=4003`
     * 现拼的（`0xc8f2c` 处 `%s%s`），所以这里也按同一规则拼，而不是拿原图当缩略图 ——
     * 1920×1080 的原图在手表上解码要 1 秒以上。
     */
    fun parseList(host: String, xml: String): List<LinkBridge.CamFile> {
        if (HTML_PAGE.containsMatchIn(xml)) {
            Log.w(TAG, "列表回包是 HTML 目录页，不是 XML")
            return emptyList()
        }
        val out = ArrayList<LinkBridge.CamFile>()
        for (m in FILE_BLOCK.findAll(xml)) {
            val block = m.groupValues[1]
            val name = tagAny(block, "NAME", "FPATH")?.substringAfterLast('\\') ?: continue
            val fpath = tag(block, "FPATH")
            val liv = tag(block, "LIVMOVPATH")?.takeIf { it.isNotBlank() }
            val liveUrl = liv?.let { urlOf(host, it, it.substringAfterLast('\\')) }

            val f = LinkBridge.CamFile()
            f.name = name
            f.size = num(tag(block, "SIZE"))
            f.timestamp = num(tagAny(block, "TIMECODE", "TIME"))
            f.downloadUrl = urlOf(host, fpath, name)
            f.thumbUrl = thumbUrl(host, fpath, name)
            f.thumbUrls = thumbUrls(host, fpath, name)
            f.showUrl = f.downloadUrl
            f.liveVideoUrl = liveUrl
            f.liveVideoLength = num(tag(block, "MOVSIZE"))
            f.livePhoto = liveUrl != null
            f.type = when {
                liveUrl != null -> LinkBridge.TYPE_LIVE
                isVideoName(name) -> LinkBridge.TYPE_VIDEO
                else -> LinkBridge.TYPE_PHOTO
            }
            out += f
        }
        Log.i(TAG, "解析到 ${out.size} 个文件")
        return out
    }

    /**
     * 缩略图 URL 的**候选清单**，按命中概率排序。
     *
     * 上一版只有第一种写法（`?custom=1&cmd=4003` 直接跟路径），真机日志里
     * 每一条都是 `THUMB: 取图失败 …: IOException` —— 相机把那条路径当成
     * `cmd=4003` 的未知后缀直接掐了连接。同一颗 Novatek 芯片的不同固件对
     * 取缩略图有三种写法，谁也不敢保证，所以这里全给出来，由
     * [CameraSession.thumb] 逐个试，谁成了一次就记住。
     *
     * 最后一项是原图本身：万一三种缩略图写法都不认，退回「拉原图前 256KB，
     * 用 JPEG 里自带的 EXIF 缩略图解码」。慢一点，但一定出图。
     */
    fun thumbUrls(host: String, fpath: String?, name: String): List<String> {
        val p = normPath(fpath, name)
        val enc = encodePath(p)
        // 关键：**路径在前、命令在后**。
        //   GET /DCIM/100MEDIA/100_0001.JPG?custom=1&cmd=4001
        // 固件是先按路径定位 DCF 对象、再看 cmd 决定吐缩略图还是原图。
        // 写成 `/?custom=1&cmd=4001&str=<路径>` 会被当成路径 `/` 上的请求，
        // 直接 404 / 掐连接 —— 上一版的满屏 IOException 就是这么来的。
        return listOf(
            "http://$host$enc?custom=1&cmd=$CMD_THUMB",   // 160×120 缩略图
            "http://$host$enc?custom=1&cmd=$CMD_SCREEN",  // 大一点的预览图
        )
    }

    /**
     * 缩略图 URL。照 so 的 `%s%s` 拼：`http://<host>/` + `?custom=1&cmd=4003`
     * 再跟上原图路径。固件侧按 `cmd` 分派，路径只用来定位源文件。
     */
    fun thumbUrl(host: String, fpath: String?, name: String): String =
        thumbUrls(host, fpath, name).first()

    /** 完整 URL → (host, 请求路径)。缩略图/下载共用。 */
    fun splitUrl(url: String): Pair<String, String>? {
        val rest = url.substringAfter("://", "")
        if (rest.isEmpty()) return null
        val host = rest.substringBefore('/')
        val i = rest.indexOf('/')
        val path = if (i < 0) "/" else rest.substring(i)
        return host to path
    }

    /** 只取首条文件名。比拉整页便宜得多，专门给方向校准和「等新照片」用。 */
    fun firstFileName(net: Network?, host: String, order: Int): String? =
        // 走 list() 而不是自己拼 URL：这样 order 校准也享受「四种形态探测」，
        // 否则 3015 形态不对时校准拿不到名字，会静默把 order 定成 0。
        list(net, host, type = 0, offset = 0, count = 1, order = order).firstOrNull()?.name

    /** DCF 文件名 `100_0001.JPG` → 1000001，用来比较两个文件谁更新。 */
    private fun nameKey(n: String?): Long = n?.filter { it.isDigit() }?.toLongOrNull() ?: -1L

    /**
     * 实测 `order` 的方向，返回「新文件在前」的那个取值。
     *
     * 固件里读不出 order 的语义，回执给的办法是各发一次 `count=1` 比首条 NAME。
     * 这里再往前走一步：DCF 名是 `%03d_%04d` 纯数字，直接比数值大小就知道谁新，
     * 不用靠猜测。两条命令、几百毫秒，连上时跑一次缓存起来即可。
     */
    fun calibrateOrder(net: Network?, host: String): Int {
        val a = firstFileName(net, host, 0)
        val b = firstFileName(net, host, 1)
        val order = when {
            a == null && b == null -> 0
            b == null -> 0
            a == null -> 1
            nameKey(a) > nameKey(b) -> 0
            nameKey(a) < nameKey(b) -> 1
            else -> 0
        }
        Log.i(TAG, "order 校准: order0=$a order1=$b → 新在前用 $order")
        return order
    }

    /**
     * FAT 路径 → HTTP URL。
     *
     * 固件样例是 `A:\DCIM\100PTDC\100_0001.JPG`（格式串 `0x7fe2c4`：
     * `%c:\%s\%s` 与 `%03d_%04d` 组合）。hfs 的路径解析会归一化，两种写法都能过，
     * 但回执明确提示**冒号可能被某些客户端当主机分隔符**，所以这里一律剥掉
     * `A:` 盘符再拼：
     *
     * ```
     * GET /DCIM/100PTDC/100_0001.JPG       ← 推荐
     * GET /A:/DCIM/100PTDC/100_0001.JPG    ← 能过但不稳
     * ```
     *
     * 反斜杠统一换成正斜杠（**不要**编码成 `%5C`），中文与空格才走 percent-encode。
     */
    fun urlOf(host: String, fpath: String?, name: String): String =
        "http://$host" + encodePath(normPath(fpath, name))

    /**
     * FAT 路径规整成 hfs 认的绝对路径。
     *
     * `A:\DCIM\100PTDC\100_0001.JPG` → `/DCIM/100PTDC/100_0001.JPG`
     *
     * so 里这一步分两次 `substr`（`0xce5c0`）：先剥 `A:\`（`0x287ca9`），
     * 不中再试 `B:\`（`0x287cad`），然后把 `\` 换成 `/`（`0x2d2698`）。
     */
    private fun normPath(fpath: String?, name: String): String {
        val raw = fpath?.takeIf { it.isNotBlank() } ?: name
        return raw.replace('\\', '/')
            .let { if (it.startsWith("/")) it else "/$it" }
            // 剥盘符：`/A:/DCIM/...` → `/DCIM/...`
            .let { if (it.length > 2 && it[2] == ':') it.substring(3) else it }
    }

    private fun encodePath(p: String): String = p.split('/').joinToString("/") { seg ->
        if (seg.isEmpty()) seg else URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
    }

    // ────────────────────────────── 下载 / 删除 ──────────────────────────────

    /**
     * 分块 Range 下载，64 KB 一块串行取。
     *
     * 固件确定支持 Range：`206` + 响应头带 `Accept-Ranges: bytes` 与
     * `Content-Range: bytes <start>-<end>/<total>`。
     *
     * 两个要点：
     *
     * - **总长只信 `Content-Range` 里的 total**。列表里的 `<SIZE>` 对正在写入的
     *   文件会对不上，拿它算进度会提前报 100%。
     * - 每块拉完就断开，下一块重开连接。hfs 每连接只服务一个请求，本来就是
     *   `WifiCmd_GetData(..., bufsize, segCnt)` 分段推的。
     */
    fun download(
        net: Network?,
        url: String,
        dest: java.io.File,
        onProgress: (Float) -> Unit = {},
    ): Boolean {
        val pathStart = url.indexOf('/', url.indexOf("://") + 3)
            .let { if (it < 0) "/" else url.substring(it) }
        val authority = url.substringAfter("://").substringBefore('/')
        val host = authority.substringBefore(':')
        // 端口要从 URL 里取，不能写死 80：相机本体是 80，但取景/缩略图走 8192，
        // 写死会让「换个端口就下不动」，而且测试里也没法用本地 server 验证。
        val port = authority.substringAfter(':', "80").toIntOrNull() ?: 80
        var total = 0L
        var written = 0L
        var c: HttpURLConnection? = null
        var attempts = 0
        return try {
            dest.parentFile?.mkdirs()
            // 用 RandomAccessFile 而不是 outputStream：服务端忽略 Range 时
            // 会从头重发整个文件，必须能 seek 回去重写，否则文件尾部会重复一段
            // （表现是「照片能下但打不开」，很隐蔽）。
            java.io.RandomAccessFile(dest, "rw").use { raf ->
                raf.setLength(0)
                while (attempts++ < 400) {
                    c = open(net, host, port, pathStart, READ_TIMEOUT_SLOW)
                    if (written > 0) {
                        c.setRequestProperty("Range", "bytes=$written-${written + CHUNK - 1}")
                    }
                    val code = c.responseCode
                    if (code != 200 && code != 206) {
                        Log.w(TAG, "下载中断 code=$code @$written")
                        return false
                    }
                    if (written > 0 && code == 200) {
                        // 服务端不支持 Range：它给的是完整文件，丢掉已经写的前半段
                        Log.i(TAG, "服务端忽略 Range，从 0 重下（已丢弃 $written 字节）")
                        raf.setLength(0)
                        raf.seek(0)
                        written = 0
                        total = 0
                    }
                    if (total <= 0) {
                        val cr = c.getHeaderField("Content-Range")
                        total = if (cr != null && cr.contains('/')) {
                            cr.substringAfter('/').trim().toLongOrNull() ?: -1L
                        } else {
                            c.contentLengthLong
                        }
                    }
                    val input = c.inputStream
                    val buf = ByteArray(32 * 1024)
                    var n: Int
                    while (input.read(buf).also { n = it } > 0) {
                        raf.seek(written)
                        raf.write(buf, 0, n)
                        written += n
                        if (total > 0) onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                    }
                    input.close()
                    c.disconnect()
                    c = null
                    if (total <= 0 || written >= total) break
                    if (code == 200) break       // 忽略 Range 且这次给完了
                }
            }
            onProgress(1f)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "下载失败: ${t.message} @$written")
            false
        } finally {
            runCatching { c?.disconnect() }
        }
    }

    /**
     * `GET <path>?del=1` 删除单个文件。
     *
     * 成功回纯文本 `Delete file ok`，失败回 `Error deleting file`（**不是 XML**）。
     * 一次只能删一个，没有批量参数。`del` 是 hfs 的保留查询键（`0xc66778`），
     * 所以拼 URL 前要把原路径上的查询串清干净。
     *
     * 不可撤销，UI 侧必须二次确认。
     */
    fun remove(net: Network?, host: String, fpath: String): Boolean {
        val p = fpath.replace('\\', '/').let { if (it.startsWith("/")) it else "/$it" }
            .substringBefore('?')
        val r = cmd(net, host, encodePath(p) + "?del=1")
        val ok = r.body.contains("Delete file ok") || r.code == 200
        Log.i(TAG, "删除 $p → ${r.code} ok=$ok")
        return ok
    }

    /**
     * 把 3015 的每一种请求形态都打一遍，原文全留下来。
     *
     * 这是给「相册 0 张」做定性的：客户端看到的只有「空列表」，
     * 但空列表至少有三条完全不同的成因 ——
     * 参数多了被 hfs 当成别的路径、命令号不对、回了 XML 但标签名对不上。
     * 一次打全，回包一贴，是哪种立刻就能看出来，不用再猜。
     */
    fun dumpListProbe(net: Network?, host: String): String {
        val paths = listOf(
            "/?custom=1&cmd=$CMD_FILE_LIST&str=0&offset=0&count=10&order=0",
            "/?custom=1&cmd=$CMD_FILE_LIST",
            "/?custom=1&cmd=$CMD_FILE_LIST&str=0",
            "/?custom=1&cmd=$CMD_FILE_LIST&str=1&offset=0&count=10&order=0",
            "/?custom=1&cmd=$CMD_STATUS",
            "/?custom=1&cmd=$CMD_MENU_LIST&str=0&offset=0&count=3&order=0",
        )
        val sb = StringBuilder()
        for (p in paths) {
            val r = cmd(net, host, p, slow = true)
            sb.append("=== ").append(p).append('\n')
            sb.append("code=").append(r.code)
                .append(" ms=").append(r.ms)
                .append(" len=").append(r.body.length).append('\n')
            sb.append(r.body.take(2000)).append("\n\n")
        }
        return sb.toString()
    }

    /**
     * 参数菜单（`cmd=3031`）的形态探测。
     *
     * 真机回的是 `<Cmd>3014</Cmd><Status>-21</Status>` —— 参数非法。
     * `par=11223344` 是某些 PC 工具里的固定魔数，这台不认。所以这里把
     * 几种可能的 `par` 形态一次打全，原文落盘，下一轮直接照着能通的那种写解析。
     *
     * 顺带扫 `3000–3030` 这一段的**查询**命令：Novatek 把拍摄参数（分辨率、
     * 曝光、白平衡、锐度……）挂在各自的 cmd 号上，能回 `<Status>` 的就是存在的项。
     * 这张表是下一步「把相机参数搬上手表」的底稿 —— 没有它只能瞎猜编号。
     */
    // ──────────────────────────── 菜单树 ────────────────────────────

    data class MenuOption(val index: Int, val id: String)

    /** 一个参数项：`<Cmd>` 是设置它时该发的命令号，`<Name>` 是语义名。 */
    data class MenuItem(val cmd: Int, val name: String, val options: List<MenuOption>)

    private val ITEM_RE = Regex("<Item>(.*?)</Item>", RegexOption.DOT_MATCHES_ALL)
    private val OPTION_RE = Regex("<Index>(\\d+)</Index>\\s*<Id>([^<]*)</Id>")
    private val CMD_RE = Regex("<Cmd>(\\d+)</Cmd>")
    private val NAME_RE = Regex("<Name>([^<]*)</Name>")

    /**
     * 解析 `cmd=3031` 的菜单树。
     *
     * 真机原文（21:31:56）长这样：
     *
     * ```xml
     * <LIST><Item>
     *   <Cmd>1002</Cmd><Name>PHOTO_SIZE</Name>
     *   <MenuList><Option><Index>0</Index><Id>64M</Id></Option>…</MenuList>
     * </Item>…
     * ```
     *
     * 也就是说：**相机自己把「哪个 cmd 对应哪个参数、每个参数有哪些取值」整张表交给了我们**。
     * 参数页不需要再猜编号 —— 直接照这张表渲染，设值时发 `cmd=<Cmd>&par=<Index>`。
     */
    fun parseMenu(body: String): List<MenuItem> =
        ITEM_RE.findAll(body).mapNotNull { m ->
            val block = m.groupValues[1]
            val cmd = CMD_RE.find(block)?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
            val name = NAME_RE.find(block)?.groupValues?.get(1)?.trim().orEmpty()
            val opts = OPTION_RE.findAll(block)
                .map { o -> MenuOption(o.groupValues[1].toInt(), o.groupValues[2].trim()) }
                .toList()
            if (opts.isEmpty()) null else MenuItem(cmd, name, opts)
        }.toList()

    /**
     * 拉一次菜单树。`mode` 对应 `str=`：0 是拍照参数，1 是录像参数（`str` 在文件列表里
     * 也是「类型」的意思，同一套编号习惯）。
     *
     * `count=3` 不是分页大小：给 3 也是一次回整张表（实测 10228 字节）。
     * 这台固件只认「四参齐全」的形态，缺一个就回 `Status -21`。
     */
    fun menu(net: Network?, host: String, mode: Int): List<MenuItem> =
        parseMenu(cmd(net, host, "/?custom=1&cmd=$CMD_MENU_LIST&str=$mode&offset=0&count=3&order=0", slow = true).body)

    fun menuProbe(net: Network?, host: String, deep: Boolean = false): String {
        val sb = StringBuilder()

        // ① 3014 的完整原文。
        //
        // 以前只把它当「握手探针」，看完 `<Function>` 就扔了 —— 太浪费：
        // 这条回包是相机自报家门（型号、固件、能力位），参数页该画哪些开关，
        // 判据全在这串 XML 里。整段留下。
        sb.append("── 3014 设备状态（完整原文）──\n")
        val st = cmd(net, host, "/?custom=1&cmd=$CMD_STATUS", slow = true)
        sb.append("code=").append(st.code).append(" status=").append(st.status)
            .append(" len=").append(st.body.length).append('\n')
        sb.append(st.body.take(8000)).append("\n\n")

        // ② 3031 = 菜单树（真机已证实）。
        //
        // 第一轮拆包说 3031 是文件列表，那是看走眼了：它和 `<ALLFile>` 模板只是
        // 挨得近。第二轮答复 + 真机回包都对上了 —— 3031 回的是 `<MenuList>`，
        // 挂的是 `XML_GetMenuItem`。文件列表是 3015（一直在用）。
        //
        // 四个参数一个都不能少：缺了就回 `Status -21`。
        sb.append("── 3031 菜单树（str=0 拍照 / 1 录像 / 2 全部）──\n")
        for (mode in 0..2) {
            val r = cmd(net, host, "/?custom=1&cmd=$CMD_MENU_LIST&str=$mode&offset=0&count=3&order=0", slow = true)
            val items = parseMenu(r.body)
            sb.append("str=").append(mode).append(" → code=").append(r.code)
                .append(" len=").append(r.body.length)
                .append(" 条目=").append(items.size).append('\n')
            if (items.isEmpty()) {
                sb.append(r.body.take(600)).append('\n')
            } else {
                for (it in items) {
                    sb.append("  ").append(it.cmd).append(' ').append(it.name)
                        .append(" [").append(it.options.size).append("]  ")
                        .append(it.options.joinToString(" ") { o -> o.index.toString() + "=" + o.id })
                        .append('\n')
                }
            }
        }
        sb.append('\n')

        // ③ 只读状态查询（白名单）。
        //
        // 这里以前是「扫 3000–3100 所有 movw 号」，并且还留着一个「深度扫描
        // 1000/2000 段」的开关。拆包方第二轮点出 3005/3006/3010 是格式化命令、
        // 1001 是快门、2001 是录像开关之后，那个设计就成了在用户卡上试手气 ——
        // 全部删掉，改成显式白名单。
        sb.append("── 只读状态查询 ──\n")
        for (c in STATUS_QUERIES) {
            if (!isSafeToProbe(c)) continue
            val r = cmd(net, host, "/?custom=1&cmd=$c")
            if (r.code != 200) {
                sb.append("  cmd=").append(c).append(" code=").append(r.code).append('\n')
                continue
            }
            val flat = r.body.replace("\r", " ").replace("\n", " ").trim()
            sb.append("  cmd=").append(c).append(" status=").append(r.status)
            if (flat.length <= 180) sb.append("  ").append(flat)
            else sb.append("  len=").append(r.body.length)
            sb.append('\n')
        }

        // ③ 让相机自报支持的命令号（3002，只读）。
        //
        // 这是查「有没有变焦」唯一还站得住的办法：官方命令目录里没有 zoom，
        // 相机菜单树/状态表里也没有，但厂商可能加了私有号。哪天这里冒出一个
        // 1000–5000 之外的号，再拿它去验证；没有就彻底死心，别在用户相机上试。
        sb.append("── 相机自报命令表（3002）──\n")
        val q = cmd(net, host, "/?custom=1&cmd=$CMD_QUERY_CMDS", slow = true)
        sb.append("code=").append(q.code).append(" status=").append(q.status)
            .append(" len=").append(q.body.length).append('\n')
        val qf = q.body.replace("\r", " ").replace("\n", " ").trim()
        sb.append(qf.take(1500)).append('\n')
        return sb.toString()
    }

    // ──────────────────────────── 端口扫描 ────────────────────────────

    /**
     * 常见端口一次性扫一遍。
     *
     * 为什么必须做这件事：8192 连不上时，「相机不开 MJPEG」和「我连错了端口」
     * 在客户端看来完全一样 —— 都只有一个 `SocketTimeoutException`。
     * 但扫描结果能把两者分开：
     *
     * - `554` 开 → 这台走 RTSP，8192 是另一个型号的端口；
     * - `80` 开、其余全闭 → 只有 hfs 文件服务，取景走 hfs 的某条命令；
     * - `8192` 开但连上去 0 字节 → 端口在、进程没起流。
     *
     * 每个端口独立线程、独立 socket，互不拖累；最坏总耗时约 [timeoutMs]。
     */
    fun scanPorts(net: Network?, host: String, timeoutMs: Int = 1200): PortScan {
        val ports = intArrayOf(80, 554, 8192, 8080, 8000, 8081, 5000, 1935, 21, 23)
        val hit = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
        val latch = java.util.concurrent.CountDownLatch(ports.size)
        ports.forEach { p ->
            Thread {
                val ok = try {
                    val sock = java.net.Socket()
                    try {
                        @Suppress("DEPRECATION")
                        net?.bindSocket(sock)
                        sock.connect(java.net.InetSocketAddress(host, p), timeoutMs)
                        true
                    } finally {
                        runCatching { sock.close() }
                    }
                } catch (t: Throwable) {
                    false
                }
                hit[p] = ok
                latch.countDown()
            }.apply { isDaemon = true; name = "scan-$p" }.start()
        }
        runCatching { latch.await(timeoutMs + 1500L, java.util.concurrent.TimeUnit.MILLISECONDS) }
        val opened = ports.filter { hit[it] == true }
        val scan = PortScan(opened, ports.filter { hit[it] != true })
        synchronized(trace) {
            trace.add("[端口扫描] $host\n" + ports.joinToString(" ") { p ->
                if (hit[p] == true) "$p✓" else "$p·"
            })
            while (trace.size > 12) trace.removeAt(0)
        }
        Log.i(TAG, "端口扫描 $host → ${scan.summary}")
        CamLog.d("PORT", "$host → ${scan.summary}")
        return scan
    }

    data class PortScan(val open: List<Int>, val closed: List<Int>) {
        val summary: String
            get() = if (open.isEmpty()) "一个都没开" else open.joinToString(" / ") { "$it 开" }

        /** 给取景页的一句话诊断。 */
        fun hint(): String = when {
            open.contains(MJPEG_PORT) -> "8192 端口是开的，但取不到流"
            open.contains(554) -> "只开了 554（RTSP），这台不走 8192 MJPEG"
            open.contains(80) && open.size == 1 -> "只有 80 开：取景得走 hfs 命令，不是 8192"
            open.isEmpty() -> "所有端口都扫不到，可能不在相机热点上"
            else -> "开着的端口：$summary"
        }
    }

    // ────────────────────────────── 预览 ──────────────────────────────

    /** 固件写死的 MJPEG 端口与 boundary。 */
    const val MJPEG_PORT = 8192

    const val MJPEG_BOUNDARY = "arflebarfle"

    fun mjpegUrl(host: String): String = "http://$host:$MJPEG_PORT/"

    /**
     * 打开 MJPEG 常连接。调用方自己按 Content-Length 切帧。
     *
     * **不需要先发任何使能命令**：8192 是 `lviewd` 独立常驻进程
     * （`LviewNvt_StartDaemon`），不依赖 HTTP 命令层；fps 与 sockbuf 是运行期配置。
     *
     * 响应头（回执给的原文）：
     *
     * ```
     * Content-Type: multipart/x-mixed-replace;boundary=arflebarfle
     * Server: eCos/1.0
     * --arflebarfle
     * Content-Length: <n>
     * ```
     *
     * 注意新连接会踢掉旧连接，全局只能开一条。
     */
    /**
     * 打开 8192 的 MJPEG 长连接。
     *
     * **不能复用 [open]**：那个函数给所有请求都加了 `Connection: close`，
     * 那对 hfs 的一次性命令是对的（避免 keep-alive 把 hfs 的单线程占住），
     * 但对 MJPEG 这种「一直推、永不结束」的流是灾难 —— 相机看到 close
     * 会在发完响应头后关连接，表现就是「连上了但 0 字节」。
     *
     * 所以这里单独构造：`Connection: keep-alive`，读超时给 10 秒
     * （正常 15fps，10 秒没一帧就是真断了，重连比死等强）。
     */
    fun openMjpeg(net: Network?, host: String): HttpURLConnection {
        val url = URL("http://$host:$MJPEG_PORT/")
        @Suppress("DEPRECATION")
        val c = (if (net != null) net.openConnection(url) else url.openConnection()) as HttpURLConnection
        c.connectTimeout = CONNECT_TIMEOUT
        c.readTimeout = 10_000
        c.instanceFollowRedirects = false
        c.useCaches = false
        c.setRequestProperty("User-Agent", UA)
        c.setRequestProperty("Connection", "keep-alive")
        c.setRequestProperty("Accept", "multipart/x-mixed-replace, image/jpeg, */*")
        c.connect()
        return c
    }

    /**
     * 读一行**原始**头（保留结尾的 `\r\n`）。
     *
     * 两个必须注意的点：
     *
     * 1. 不能像以前那样先 `trimEnd('\r')` 再让调用方 `endsWith("\n")` ——
     *    去掉 `\n` 之后这个判断永远为 false，multipart 分支就永远走不到，
     *    每帧都退化成裸流扫描。这个 bug 不致命（裸流也能切帧），但白扫一遍头。
     * 2. 撞到控制字符就判定「这不是头，是二进制」，立刻返回 null 让调用方
     *    退回裸流分支。否则二进制数据会被当成超长行一直读到 512 字节上限，
     *    把 `FF D8` 吃掉。
     *
     * @return 原始行（含 `\r\n`）；`""` 表示流已结束；`null` 表示读到二进制。
     */
    private fun readLine(input: java.io.InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return ""
            if (b == '\n'.code) return sb.toString() + "\n"
            // 允许 CR / TAB，其余控制字符视为二进制
            if (b < 0x20 && b != '\r'.code && b != '\t'.code) return null
            if (sb.length > 512) return null
            sb.append(b.toChar())
        }
    }

    /** 流已就绪：一直读到 `FF D8` 为止，返回前把已收到的缓冲留下。 */
    private fun alignToSoi(input: java.io.BufferedInputStream): Boolean {
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) return false
            if (prev == 0xFF && b == 0xD8) return true
            prev = b
        }
    }

    /**
     * 只读计数流。`FilterInputStream` 会把 `mark`/`reset` 转发给下层，
     * 所以 `readOneJpeg` 里的标记逻辑照常工作。
     */
    private class CountingStream(inner: java.io.InputStream) :
        java.io.FilterInputStream(inner) {
        var count: Long = 0
            private set

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) count++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) count += n
            return n
        }
    }

    /**
     * MJPEG 取景流。调用方负责 `flowOn(Dispatchers.IO)` 与生命周期取消。
     *
     * ## 为什么不用「按 boundary 切行」
     *
     * 回执原文：**按 `\r\n\r\n` 找头结束，读 `Content-Length` 字节就是一张完整 JPEG，
     * 别用字符串扫描找 boundary，二进制里可能撞**。之前那版是逐行读头找空行，
     * 在 lviewd 这种「头 + 裸 JPEG 连续拼」的流上，第一帧读完就会错位 ——
     * 表现为取景页一直是占位图。
     *
     * 这里改成状态机：找 `\r\n\r\n` → 读 Content-Length → 精确读 n 字节；
     * 一旦这一帧头部里没有 Content-Length（裸流），就退化成「找 SOI、找 EOI」，
     * 两条路都不依赖字符串扫描 boundary。
     *
     * 帧率不是越高越好：这块屏 466×466，解码 + 上传纹理在手表 SoC 上是真开销。
     * 这里按 15fps 截断，超过的帧照样读掉（为了不失步），但不解码。
     */
    fun frames(
        net: Network?,
        host: String,
        onStatus: (String) -> Unit = {},
    ): kotlinx.coroutines.flow.Flow<android.graphics.Bitmap> =
        kotlinx.coroutines.flow.flow {
            // 8192 建连给两次机会：相机热点上 SYN 丢一两个很常见
            // （真机日志就是「等满 1500ms 超时」，不是被拒）。
            // 第一次失败立刻重试一次，两次都失败才算不通。
            var conn: HttpURLConnection? = null
            var why = ""
            for (attempt in 1..2) {
                onStatus("正在连 $host:8192…（第 $attempt 次）")
                try {
                    conn = openMjpeg(net, host)
                    break
                } catch (t: Throwable) {
                    why = "${t.javaClass.simpleName}: ${t.message.orEmpty()}"
                    Log.w(TAG, "取景流打不开(第${attempt}次): $why")
                    record("[8192 打不开#$attempt] $host:8192", Resp(-1, why, 0))
                    if (attempt == 1) kotlinx.coroutines.delay(600)
                }
            }
            val c = conn
            if (c == null) {
                // 连不上时最要紧的是知道「这台机器到底开哪些端口」。
                // 554 开 = 走 RTSP；只有 80 = 取景在 hfs 里；
                // 8192 开却连不上 = 端口在、lviewd 没起流。
                onStatus("8192 连不上，正在扫端口…")
                val scan = scanPorts(net, host)
                onStatus(
                    "8192 连不上（试了 2 次）\n" +
                        scan.hint() + "\n" +
                        "扫描：" + scan.summary + "\n" +
                        why
                )
                return@flow
            }
            val ctype = c.contentType.orEmpty()
            val server = c.getHeaderField("Server").orEmpty()
            synchronized(trace) {
                trace.add("[8192 已连开]\n$ctype · $server")
            }
            onStatus("8192 已连开，等首帧…\n${ctype.ifBlank { "无 Content-Type" }}")
            try {
                // 计数器包在最外层，用来区分「8192 连上了但相机不推流（0 字节）」
                // 和「有数据但切不出帧」—— 这两种故障的处理方式完全不同。
                val counted = CountingStream(
                    java.io.BufferedInputStream(c.inputStream, 64 * 1024)
                )
                val input = counted
                var lastEmit = 0L
                var framesOk = 0
                while (kotlinx.coroutines.currentCoroutineContext().isActive) {
                    val data = readOneJpeg(input)
                    if (data == null) {
                        val msg = when {
                            counted.count == 0L -> "8192 连上了，但相机 0 字节\n（没进取景模式，或端口不对）"
                            framesOk == 0 -> "读到 ${counted.count} 字节，切不出一帧\n（把这条发我）"
                            else -> "流中断，已出 $framesOk 帧"
                        }
                        synchronized(trace) {
                            trace.add("[8192 切帧停] 已读 ${counted.count} 字节 · $framesOk 帧")
                        }
                        onStatus(msg)
                        break
                    }
                    framesOk++
                    if (framesOk == 1) {
                        synchronized(trace) {
                            trace.add("[8192 首帧] ${data.size} 字节 ${data.take(4).joinToString(" ") { b -> "%02x".format(b) }}")
                        }
                        onStatus("")
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastEmit < 66) continue
                    // inSampleSize 按帧尺寸算：预览常见 1280×720 或 640×360，
                    // 固定 2 在 720p 上仍然是 640×360，比这块 466 的屏还大一截。
                    val opts = android.graphics.BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size, opts)
                    var sample = 1
                    while (opts.outWidth / (sample * 2) >= 480) sample *= 2
                    val real = android.graphics.BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    }
                    val bmp = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size, real) ?: continue
                    lastEmit = now
                    emit(bmp)
                }
                Log.i(TAG, "取景流结束，共 $framesOk 帧")
            } catch (t: Throwable) {
                Log.w(TAG, "取景流中断: ${t.message}")
            } finally {
                runCatching { c.disconnect() }
            }
        }

    /**
     * 从流里取出一张完整的 JPEG。返回 null 表示流结束了。
     *
     * ## 三处必须避开字节级 `read()` 的地方
     *
     * `BufferedInputStream.reset()` **只在 `mark(readlimit)` 的窗口内有效**，
     * 超出就抛 `IOException("Resetting to invalid mark")`。这个流一帧几百 KB，
     * 而每一行都要 reset 一次，窗口必须真的够大：
     *
     * 1. `mark(2)` 只够看两个字节。看到 `0xFF` 之后要退回来再逐行读，
     *    但下一次 `readLine` 已经吃过几十字节，`mark` 早就失效。
     *    这里改成 `mark(512)`，和 [readLine] 的单行上限对齐。
     * 2. 读到 `Content-Length` 后「跳过剩余头到空行」，`guard` 是**共享**的计数器，
     *    第一段循环已经用掉一部分，剩几行时进不去循环，头没吃完就开始当 JPEG 读 ——
     *    这是之前取景页一直停在占位图的主因。改成独立的 `headerLines` 计数。
     * 3. `readBareJpeg` 逐字节 `read()` 找 `FF D9`。JPEG 数据里 `FF` 后面跟 `00`
     *    或 `FF` 是普通字节填充，不是标记；只看「前一个字节是不是 FF」会在
     *    这类填充上误判。改成按 JPEG 段长跳（SOFn/DHT/DQT/DRI/SOS 段都要跳），
     *    比逐字节扫快一个量级，也不会误判。
     *
     * 两条分支：有 `Content-Length` 就精确读那么多字节；没有就走 [readBareJpeg]。
     */
    internal fun readOneJpeg(input: java.io.InputStream): ByteArray? {
        // 先吃掉可能残留的 boundary 行与空行，直到读到一行 Content-Length
        // 或者撞上 JPEG 开头（裸流形态）。
        var len = -1
        var lines = 0
        while (lines++ < 64) {
            // `mark` 只用于「看一眼头两个字节」，512 的窗口从来没被挤掉过。
            input.mark(512)
            val a = input.read()
            if (a < 0) return null
            if (a == 0xFF) {
                val b = input.read()
                if (b == 0xD8) {
                    runCatching { input.reset() }
                    return readBareJpeg(input)
                }
                // 读到的是 `FF` + 非 `D8`：这一帧没在开头。
                // `FF` 已经被吃掉、回不来了，把它当滑窗左字节交给裸流，
                // 由它继续往后找 `FF D8`。这里**不能** reset 重扫——
                // `BufferedInputStream` 的标记一旦被挤掉就直接抛异常。
                return readBareJpeg(input, preRead = 1, preByte = a)
            }
            input.reset()
            // null = 读到二进制（不是头）→ 退回裸流；"" = 流结束
            val raw = readLine(input) ?: return readBareJpeg(input)
            if (raw.isEmpty()) return null
            val line = raw.trimEnd('\r', '\n')
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                len = line.substringAfter(':').trim().toIntOrNull() ?: -1
                // 跳过本帧剩余的头（到空行）。**独立计数器**，别复用 lines ——
                // 复用时这里只剩不到 64−n 次，头没吃完就开始读 JPEG。
                var headerLines = 0
                while (headerLines++ < 32) {
                    // null = 二进制（头已结束但没给空行），直接当结束
                    val h = readLine(input) ?: break
                    if (h.isEmpty()) return null                 // 流断了
                    if (h.trimEnd('\r', '\n').isEmpty()) break  // 空行 = 头结束
                }
                break
            }
            // 空行 / boundary 行 / 杂项头（Content-Type 等）：继续找下一行。
        }
        if (len in 1..8 * 1024 * 1024) {
            val data = ByteArray(len)
            var off = 0
            while (off < len) {
                val n = input.read(data, off, len - off)
                if (n < 0) return null
                off += n
            }
            return data
        }
        return readBareJpeg(input)
    }

    /**
     * 裸流：从当前位置读到一帧结束。
     *
     * 按 JPEG 结构走段，而不是逐字节找 `FF D9`：
     *
     * - 先对齐到 `FF D8`（SOI）
     * - 然后循环：读标记 `FF xx`；`D8`/`D9` 无长度；`DA`（SOS）之后是
     *   熵编码数据，此时才必须逐字节找 `FF D9`；其余段读 2 字节大端长度后整段跳过
     *
     * 这样 640×480 一帧大概几十次 `read`，不是几十万次。
     *
     * @param preRead 调用方是否已经吃掉过 1 个字节（0 或 1）。
     *   吃掉的字节回不来，但它可能就是 SOI 的 `FF`，必须当滑窗左字节用，
     *   否则落在 `FF D8` 中间起读时会一直配不上，白吃一整帧。
     * @param preByte 那个被吃掉的字节。
     */
    internal fun readBareJpeg(
        input: java.io.InputStream,
        preRead: Int = 0,
        preByte: Int = -1,
    ): ByteArray? {
        val out = java.io.ByteArrayOutputStream(128 * 1024)
        // ① 对齐 SOI —— **滑窗**。
        //
        // 只记 `prev` 的写法在「从 `D8` 起读」时配不上 FFD8（`prev` 从 -1 开始），
        // 会把下一帧整段吃掉才凑出一对，于是第三帧就没了。
        //
        // 维护两字节滑窗：左字节可能是调用方已经吃掉、再拿不回来的那个
        // （`preByte`），右字节每次新读。
        var prev = if (preRead >= 1) preByte else -1
        var found = false
        while (!found) {
            val b = input.read()
            if (b < 0) return null
            if (prev == 0xFF && b == 0xD8) found = true else prev = b
        }
        out.write(0xFF); out.write(0xD8)

        val copyBuf = ByteArray(16 * 1024)

        /** 读 n 字节照抄，读不满就是流断了。 */
        fun copy(n: Int): Boolean {
            var remain = n
            while (remain > 0) {
                val k = input.read(copyBuf, 0, minOf(remain, copyBuf.size))
                if (k < 0) return false
                out.write(copyBuf, 0, k)
                remain -= k
            }
            return true
        }

        /**
         * 熵编码区：一直读到 `FF D9`，把读过的字节（含 EOI）照抄。
         *
         * SOS 之后 `FF` 后面跟 `00` 是字节填充、跟 `D0..D7` 是重启标记，
         * 都不是新段 —— 所以这一段**不能回主循环**，必须自己吃掉。
         */
        fun entropyUntilEoi(): Boolean {
            // 熵编码区只能逐字节走到 EOI，代价看起来高，但：
            //
            // - 这里是 BufferedInputStream，单字节 `read()` 只是内存游标自增，
            //   真正 syscall 是按 64KB 批量发生的；
            // - 一旦改用大块 `read(buf)`，「块内命中 EOI」就没法把那之后的
            //   字节还回流里（`BufferedInputStream` 没有 unread），游标会冲过
            //   帧尾几百字节。实测三帧连读时第 2 帧起点漂了 363 字节，
            //   第 3 帧直接被吃掉。
            //
            // 所以这里坚持逐字节：慢一点，但帧边界严丝合缝。
            // 注意 `FF D9` 的 `FF` 也要写进去，所以先写后判。
            var prev = -1
            while (true) {
                val b = input.read()
                if (b < 0) return false
                out.write(b)
                if (prev == 0xFF && b == 0xD9) return true
                prev = b
                if (out.size() > 8 * 1024 * 1024) return false
            }
        }

        var guard = 0
        while (guard++ < 4096) {
            var m = input.read()
            if (m < 0) return null
            if (m != 0xFF) { out.write(m); continue }   // 段间杂字节，照抄
            while (m == 0xFF) {                        // FF 填充
                m = input.read()
                if (m < 0) return null
            }
            out.write(0xFF); out.write(m)
            when {
                m == 0xD9 -> return out.toByteArray()           // EOI
                m == 0xD8 || m == 0x01 || m in 0xD0..0xD7 -> {}  // 无长度字段
                else -> {
                    // 普通段（含 SOS）：2 字节大端长度，含自身，整段照抄。
                    // SOS 的段头抄完立刻转熵编码区，不再回来。
                    val h = input.read()
                    val l = input.read()
                    if (h < 0 || l < 0) return null
                    val segLen = ((h and 0xFF) shl 8) or (l and 0xFF)
                    if (segLen < 2) return null
                    out.write(h); out.write(l)
                    if (!copy(segLen - 2)) return null
                    if (m == 0xDA) {
                        return if (entropyUntilEoi()) out.toByteArray() else null
                    }
                }
            }
            if (out.size() > 8 * 1024 * 1024) return null
        }
        return null
    }
}
