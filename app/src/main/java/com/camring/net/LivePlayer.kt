package com.camring.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import com.camring.data.CamLog
import com.camring.net.rtsp.H264Assembler
import com.camring.net.rtsp.Rtp
import com.camring.net.rtsp.Rtsp
import com.camring.net.rtsp.RtspClient
import com.camring.net.rtsp.RtspProbe
import com.camring.net.rtsp.RtpTrack
import com.camring.net.rtsp.UdpRtp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

/**
 * 取景播放器（RTSP / 554）。
 *
 * ## 为什么是 RTSP，不是 8192
 *
 * 真机端口扫描的结论很干脆：`80 开 / 554 开 / 8192 连不上`。
 * 8192 的 MJPEG 是另一批固件的做法（`lviewd` 常驻进程），
 * 这台 D9 Ultra 的固件只在 554 上出流。所以取景整条链路改成：
 *
 * ```
 * OPTIONS → DESCRIBE(找路径) → SETUP(RTP/AVP/TCP) → PLAY
 *   → 交织包 → RTP → H.264 拆包 → MediaCodec → Surface
 * ```
 *
 * ## 每一步都留痕
 *
 * 这个类里每一句 `status.value = ...` 都会同步写进 [CamLog]。
 * 取景黑屏时用户不用猜、我也不用猜：日志里能直接看到 554 是拒绝、
 * 是 DESCRIBE 404、还是 SETUP 461。
 *
 * ## 线程模型
 *
 * 单协程、单 socket、阻塞读。取景流本来就是独占的（相机同一时间只推一路），
 * 用协程池反而会互相踢。Surface 由 UI 线程给，用序号判断是否换过。
 */
object LivePlayer {

    private const val TAG = "LIVE"

    /** 连续 10 秒没有一个交织包 = 流死了。相机推流不会静默这么久。 */
    private const val READ_TIMEOUT_MS = 10_000

    /** UDP 的读超时：短一点，好尽快判断「这台相机根本不往这个端口发」。 */
    private const val UDP_TIMEOUT_MS = 2_500

    private const val MAX_FAILS = 4

    val status = MutableStateFlow("")
    val stats = MutableStateFlow("")
    val streaming = MutableStateFlow(false)

    /** 只有 RTP/JPEG 流会用到；H.264 直接进 Surface，不产生位图。 */
    val jpeg = MutableStateFlow<Bitmap?>(null)

    /**
     * 解码器实际输出的尺寸（宽 × 高）。`0 to 0` = 还没解出第一帧。
     *
     * 取景页靠它做等比显示。之前用 `fillMaxSize()` 直接铺满 466×466 的圆屏，
     * 16:9 的画面被横向塞进正方形，人一进去就被拉宽了 40% —— 能看见，但
     * 看构图、看文字全废。有真实尺寸才能算信箱（letterbox）。
     */
    val videoSize = MutableStateFlow(0 to 0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var job: Job? = null

    private var host: String = ""

    /** 上次成功的路径，来自设置；命中后写回去，下次直接跳过探测。 */
    var preferredPath: String = ""

    @Volatile
    private var surface: Surface? = null

    @Volatile
    private var surfaceSeq: Int = 0

    /**
     * 当前会话的 socket。
     *
     * `stop()` 必须能立刻掐断阻塞中的 `read()` —— 协程取消对阻塞的 socket
     * 读是无效的，只能关 socket。不关的话退出取景页后相机会继续推流 10 秒，
     * 再进来时「上一个会话还在」，新 SETUP 直接被拒。
     */
    @Volatile
    private var activeClient: com.camring.net.rtsp.RtspClient? = null

    /**
     * 当前 UDP 收包端口。
     *
     * `stop()` 必须把它也关掉：UDP 模式下流数据不走那条 TCP 连接，
     * 只关 client 的话 `UdpRtp.read()` 还在 2.5 秒超时里打转，
     * 上一轮迟迟不结束，新会话就迟迟开不了 —— 真机上表现为
     * 「切了档，画面黑 5 秒」，然后用户以为没生效就退出重进了。
     */
    @Volatile
    private var activeUdp: UdpRtp? = null

    /**
     * 这台相机到底吃不吃 UDP。
     *
     * `null` = 还没试过；`true` = 通了（之后一直用 UDP）；`false` = SETUP 收了
     * 但一个包都不来，或者 SETUP 直接拒 —— 之后一律走 TCP 交织，不再白等。
     * 相机热点是同一台设备，试错成本应该在第一次，不能每次进页面都重来一遍。
     */
    @Volatile
    private var udpSupported: Boolean? = null

    val running: Boolean get() = job?.isActive == true

    fun setSurface(s: Surface?) {
        surface = s
        surfaceSeq++
        CamLog.d(TAG, if (s == null) "Surface 释放" else "Surface 就绪")
    }

    /**
     * 开一轮会话。
     *
     * [force] 是给「同一个地址要重开」用的（切档、重试）。不传的时候保持幂等：
     * 已经连到这个地址就什么都不做 —— 否则每次重组/回到页面都会把流畅的流
     * 掐掉重来。
     */
    fun start(cameraHost: String, force: Boolean = false) {
        if (!force && running && host == cameraHost) return
        // 先把上一轮抓住：它可能还卡在阻塞读里，手里还攥着 MediaCodec。
        val prev = job
        val prevClient = activeClient
        host = cameraHost
        streaming.value = false
        stats.value = ""
        videoSize.value = 0 to 0
        jpeg.value = null
        CamLog.section("取景 RTSP → $cameraHost:${RtspProbe.PORT}")
        job = scope.launch {
            // ── 会话必须串行，而且必须等上一轮「真的收尾」 ──────────────
            //
            // 5.2 的写法是 `stop()` 后立刻 `loop()`。`stop()` 只 cancel 协程，
            // 但协程正卡在 socket 读上，cancel 不生效；而 `finally` 里的
            // `decoder.release()` 要等读超时才会跑到。于是新会话的
            // `MediaCodec.configure(surface)` 撞上「这个 Surface 已经连着
            // 另一个解码器」，抛 IllegalArgumentException。
            //
            // 真机日志 12:21:05 那一串（连挂 7 次、每次间隔 800ms）就是它：
            // 而且失败的那个 MediaCodec 实例没被 release，越试越堵，
            // 最后只能退出重进 —— 用户说的「要退出再打开才可以」。
            //
            // 现在：掐 socket（让读立刻返回）→ join 等 finally 跑完 → 再开新会话。
            prev?.cancel()
            runCatching { prevClient?.close() }
            if (prev != null) {
                kotlinx.coroutines.withTimeoutOrNull(3_000) { prev.join() }
            }
            // Surface 可能刚被重新 attach，给系统一拍时间
            delay(180)
            if (!currentCoroutineContext().isActive) return@launch
            loop()
        }
    }

    /**
     * 重开一轮：切档、点「再试一次」都走这里。
     *
     * **必须带 force**。上一版这里直接 `start(h)`，而 `start` 开头有
     * `if (running && host == cameraHost) return` —— 地址没变、job 还在跑，
     * 于是这一句什么也没做。表现就是「提示切成功、画面还是旧画幅，
     * 退出再进才好」：退出时 `LaunchedEffect(route)` 会先 `stop()`，
     * 下一轮 start 才不是幂等早退。
     */
    fun restart() {
        val h = host
        if (h.isNotBlank()) start(h, force = true)
    }

    fun stop() {
        // **不把 job 置空**：下一次 start() 要 join 它，确认 finally 里的
        // decoder.release() 真的跑完了才开新会话。cancel 之后 isActive 立即
        // 变 false，`running` 不会误报。
        job?.cancel()
        runCatching { activeClient?.close() }
        runCatching { activeUdp?.close() }
        activeClient = null
        activeUdp = null
        streaming.value = false
        stats.value = ""
        videoSize.value = 0 to 0
        jpeg.value = null
    }

    // ────────────────────────────── 主循环 ──────────────────────────────

    private suspend fun loop() {
        var fails = 0
        // cmd=2015（开流）只发一次：发多了会在相机侧反复切模式，
        // 比「不推流」更难收拾。
        var askedLiveview = false
        while (currentCoroutineContext().isActive) {
            val frames: Int
            val reason: String
            try {
                val r = session()
                frames = r.first
                reason = r.second
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                if (!currentCoroutineContext().isActive) return
                val why = human(t)
                CamLog.d(TAG, "会话异常 ${t.javaClass.simpleName}: ${t.message}")
                status.value = why
                delay(900)
                fails++
                if (fails >= MAX_FAILS) {
                    status.value = "$why（已试 $fails 次）"
                    return
                }
                continue
            }

            if (!currentCoroutineContext().isActive) return
            streaming.value = false
            // 相机在写卡的时候（录像中）别把它当故障机反复敲门：
            // 真机 11:06:10 那一串 ConnectException / EPERM 就是重连太急，
            // 相机还在重建管线，我们已经第三次 SETUP 了。
            val recNow = CameraSession.recording.value
            if (frames > 0) {
                // 出过画面，说明整条链路是通的，断了立刻重连
                CamLog.d(TAG, "流出帧 $frames 帧后中断：$reason")
                status.value = if (recNow) "录像中，画面稍后恢复…" else "流中断，重连…"
                delay(if (recNow) 3_000 else 600)
                fails = 0
                askedLiveview = false
            } else {
                fails++
                status.value = reason
                CamLog.d(TAG, "未出帧（$fails/$MAX_FAILS）：$reason")

                // 一次机会：PLAY / SETUP 被拒，很可能不是地址问题，而是**取景管线还没开**。
                // 固件里 cmd=2015 就是 WiFiCmd_OnExeMovieLiveviewStart ——
                // 官方 App 点进「实时预览」时发的正是它。发了再重来一轮。
                if (!askedLiveview && (reason.contains("PLAY") || reason.contains("SETUP"))) {
                    askedLiveview = true
                    status.value = "让相机开始推流…"
                    val ok = runCatching { CameraSession.startLiveview() }.getOrDefault(false)
                    CamLog.d(TAG, "cmd=2015 开流 → $ok")
                    if (ok) {
                        fails = 0
                        delay(500)
                        continue
                    }
                }

                // 「554 在听，但流名全 404」这种，重连一百次也是同一个结果 ——
                // 流要么没启动，要么名字不对，都不是等两秒能变的。
                // 每重试一次就是十六条 DESCRIBE 砸在单线程的相机上，直接收手。
                if (reason.contains("404") || reason.contains("认证") || reason.contains("无响应")) {
                    return
                }
                if (fails >= MAX_FAILS) {
                    status.value = reason
                    return
                }
                delay(if (recNow) 3_000 else 1200L * fails)
            }
        }
    }

    /**
     * 一次完整会话。
     *
     * @return 帧数 to 结束原因。帧数 > 0 说明链路曾经通过。
     */
    private suspend fun session(): Pair<Int, String> {
        val net = CameraSession.cameraNetwork()
        val client = RtspClient(net, host)
        activeClient = client
        client.log = { CamLog.d("RTSP", it) }
        var decoder: SurfaceDecoder? = null
        var frames = 0
        val asm = H264Assembler()
        // 这两个要在 try 外面声明：finally 里得能把 UDP 端口和保活协程收干净
        var udp: UdpRtp? = null
        var keepAlive: Job? = null

        try {
            status.value = "连接 $host:${RtspProbe.PORT}…"
            client.connect(readTimeoutMs = READ_TIMEOUT_MS)

            client.ask(RtspProbe.urlOf(host, ""), "OPTIONS")

            status.value = "探测取景地址…"
            val probe = RtspProbe.describeDetailed(client, host, preferredPath) { CamLog.d("RTSP", it) }
            val hit = probe.hit ?: return 0 to probe.detail

            val track = hit.tracks.firstOrNull { it.isH264 }
                ?: hit.tracks.firstOrNull { it.isJpeg }
                ?: return 0 to "流编码不支持：${hit.tracks.first().codec}"

            if (preferredPath != trackPath(hit.url)) {
                preferredPath = trackPath(hit.url)
                CameraSession.saveLivePath(preferredPath)
            }

            status.value = "找到 ${track.describe()}"

            // ── 传输方式：先试 UDP，失败退回 TCP 交织 ───────────────────
            //
            // D9 Ultra 的 ijkplayer 配置里写死了 `rtsp_transport=udp`。TCP 交织
            // 在这颗相机上会被「单线程固件 + 小 TCP 窗口」拖成幻灯片：
            // 一个包丢了，后面所有帧都堵在重传上。UDP 丢就丢了，
            // 解码器大不了等下一个 I 帧。
            var setup: Rtsp.Response? = null
            val candidate = if (udpSupported == false) null else UdpRtp.open(net, UDP_TIMEOUT_MS)
            if (candidate != null) {
                setup = client.ask(
                    track.url, "SETUP",
                    listOf(
                        "Transport" to "RTP/AVP;unicast;client_port=" +
                            "${candidate.localPort}-${candidate.localPort + 1}"
                    ),
                )
                if (setup?.ok == true) {
                    candidate.serverPort = UdpRtp.serverPortOf(setup.header("transport"))
                    udp = candidate
                    CamLog.d(
                        TAG,
                        "SETUP(UDP) 本地 ${candidate.localPort} → 相机 ${candidate.serverPort}" +
                            " ${setup.header("transport")?.take(90)}"
                    )
                } else {
                    CamLog.d(TAG, "SETUP(UDP) 被拒（${setup?.status ?: -1}），退回 TCP 交织")
                    candidate.close()
                }
            }
            if (udp == null) {
                setup = client.ask(
                    track.url, "SETUP",
                    listOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"),
                )
                if (setup != null && setup.status == 461) {
                    // 少数固件要求显式声明模式
                    setup = client.ask(
                        track.url, "SETUP",
                        listOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1;mode=\"play\""),
                    )
                }
                CamLog.d(TAG, "SETUP(TCP) → ${setup?.status ?: -1}")
            }
            if (setup?.ok != true) {
                udp?.close()
                val code = setup?.status ?: -1
                return 0 to "SETUP 失败（$code）"
            }
            client.sessionId = RtspClient.sessionIdOf(setup)

            // PLAY 必须打在**会话根**上，这是这台相机最容易踩的一脚。
            //
            // 21:31:57 的真机日志：
            //   DESCRIBE rtsp://ip:554/xxx.mov        → 200 OK   （有 SDP）
            //   SETUP    rtsp://ip/00000013/track1    → 200 OK   （会话建立）
            //   PLAY     rtsp://ip:554/xxx.mov        → 404 Stream Not Found
            //   PLAY     rtsp://ip/00000013/track1    → 无响应
            //
            // 原因：LIVE555 在 SETUP 之后按 **URL** 查会话，而不是按 Session 头。
            // DESCRIBE 时那个「文件名」URL 已经不是可播对象了 —— 它会当成另一个流
            // 去服务端媒体表里找，当然找不到，于是 404。track1 更不行，它是轨道不是会话。
            // 正确的地址是 SETUP 回包里的 Content-Base（`rtsp://ip/00000013/`），
            // 也就是这台相机会话的根目录。
            val playUrl = setup.header("content-base")?.trim()?.takeIf { it.isNotEmpty() }
                ?: sessionBaseOf(track.url)
            val headers = ArrayList<Pair<String, String>>()
            client.sessionId?.let { headers += "Session" to it }
            // PLAY 探索顺序（真机日志只有一句「PLAY 失败(-1) rtsp://ip/00000013/」）：
            //   ① 带 Range 发。标准做法，多数固件收。
            //   ② 不带 Range 再发。直播流没有「从 0 秒开始播」的概念，
            //      Novatek 这套 LIVE555 有固件版本会因此直接断连。
            // 两次都允许「交织数据先于应答」：那不是失败，是流已经开了。
            var play = client.ask(playUrl, "PLAY", headers + ("Range" to "npt=0.000-"), acceptDataFirst = true)
            if (play?.ok != true) {
                CamLog.d(TAG, "PLAY 带 Range 未确认（${play?.status ?: -1}），去掉 Range 重试")
                play = client.ask(playUrl, "PLAY", headers, acceptDataFirst = true)
            }
            if (play?.ok != true) {
                return 0 to "PLAY 失败（${play?.status ?: -1}）$playUrl"
            }
            CamLog.d(TAG, "PLAY $playUrl 已受理，等首帧 ${track.describe()}")

            status.value = "等待首帧…"
            var baseTs = -1L
            var baseUs = 0L
            var lastPts = 0L
            var winStart = System.currentTimeMillis()
            var winFrames = 0
            var winBytes = 0L
            var winDropped = 0
            var loggedAt = 0L
            var totalDropped = 0
            val pending = ArrayList<ByteArray>()
            var mySurfaceSeq = surfaceSeq
            // JPEG 走 RTP 时负载本身就是整段 JPEG，不能过 H.264 拆包器
            val jpegBuf = java.io.ByteArrayOutputStream(256 * 1024)

            // UDP 模式下控制通道闲着，正好用来保活：LIVE555 收不到 RTCP 会回收会话
            val udpStream = udp
            activeUdp = udpStream
            keepAlive = if (udpStream != null) scope.launch {
                var tick = 0
                while (isActive) {
                    delay(5_000)
                    tick++
                    runCatching { udpStream.sendRtcpReport(host) }
                    if (tick % 4 == 0) runCatching { client.keepAlive(playUrl) }
                }
            } else null
            CamLog.d(TAG, if (udpStream != null) "取景传输 = UDP/RTP" else "取景传输 = TCP 交织")

            while (true) {
                if (job?.isActive == false) return frames to "已停止"

                val f = if (udpStream != null) {
                    val got = udpStream.read()
                    if (got == null) {
                        // UDP 超时不是断流；但连着 4 次（约 10 秒）一个包都没有，
                        // 说明这台相机不往我们开的端口发 —— 记下来，下一轮走 TCP。
                        if (udpStream.timeouts >= 4) {
                            udpSupported = false
                            return frames to "UDP 收不到包（${udpStream.timeouts} 次超时）"
                        }
                        continue
                    }
                    got
                } else {
                    client.readFrame() ?: return frames to "连接被关闭"
                }
                if (f.channel != 0) continue // 通道 1 是 RTCP，取景不需要

                val pkt = Rtp.parse(f.data, f.data.size) ?: continue
                if (pkt.payloadType != track.payloadType) continue
                if (track.isJpeg) jpegBuf.write(pkt.payload) else asm.feed(pkt.payload)
                if (!pkt.marker) continue

                val au = if (track.isJpeg) {
                    if (jpegBuf.size() == 0) continue
                    jpegBuf.toByteArray().also { jpegBuf.reset() }
                } else {
                    asm.finish() ?: continue
                }
                frames++
                winFrames++
                winBytes += au.size
                if (udpStream != null && udpSupported != true) {
                    // 真的收到包了，这才算 UDP 可用
                    udpSupported = true
                }

                if (track.isJpeg) {
                    decodeJpeg(au)
                } else {
                    // 时间戳用 RTP 的 90kHz，转微秒；取不到就按顺序推 30ms
                    if (baseTs < 0) {
                        baseTs = pkt.timestamp
                        baseUs = System.nanoTime() / 1000
                    }
                    val tick = (pkt.timestamp - baseTs) and 0xFFFFFFFFL
                    var pts = baseUs + tick * 1_000_000L / 90000L
                    if (pts <= lastPts) pts = lastPts + 1_000
                    lastPts = pts

                    if (surfaceSeq != mySurfaceSeq) {
                        mySurfaceSeq = surfaceSeq
                        decoder?.release()
                        decoder = null
                        streaming.value = false
                    }
                    if (decoder == null) {
                        val s = surface
                        val sps = track.sps ?: H264Assembler.extractNal(au, 7)
                        val pps = track.pps ?: H264Assembler.extractNal(au, 8)
                        if (s == null) {
                            status.value = "有流，等待画面…"
                        } else if (sps != null && pps != null) {
                            decoder = SurfaceDecoder(s, track.width, track.height, sps, pps) { w, h ->
                                videoSize.value = w to h
                            }
                            if (decoder?.ready() == true) {
                                // 缓冲里那些帧按 30ms 一帧回填，时间戳必须递增
                                val step = 33_000L
                                pending.forEachIndexed { i, buf ->
                                    val p = pts - (pending.size - i) * step
                                    decoder?.feed(buf, if (p > 0) p else i * step, false)
                                }
                                pending.clear()
                            } else {
                                decoder = null
                                status.value = "硬件解码器不可用"
                                return frames to "MediaCodec 初始化失败"
                            }
                        } else {
                            pending += au
                            if (pending.size > 60) pending.removeAt(0)
                            status.value = "收到视频，等 SPS/PPS…"
                        }
                    }
                    val d = decoder
                    if (d != null) {
                        // 追不上就丢：队列满时非关键帧直接扔掉，画面会比「又卡又慢」
                        // 好得多。丢到下一个 I 帧自然恢复，D9 Ultra 的 framedrop 同理。
                        val key = H264Assembler.hasIdr(au)
                        val r = d.feed(au, pts, key)
                        if (r.dropped) {
                            winDropped++
                            totalDropped++
                        }
                        if (r.produced && !streaming.value) {
                            streaming.value = true
                            status.value = "已出画面"
                            CamLog.d(TAG, "首帧解码成功 ${track.describe()}")
                        }
                    }
                }

                val now = System.currentTimeMillis()
                val span = now - winStart
                if (span >= 1000) {
                    val kbps = (winBytes * 8 / span).toInt()
                    stats.value = "${track.sizeText} · ${winFrames}fps · $kbps kbps" +
                        if (winDropped > 0) " · 丢$winDropped" else ""
                    // 每 5 秒往日志里画一笔：用户说「帧率低」，日志要能给出数字，
                    // 不能又来一轮「我猜」。
                    if (now - loggedAt >= 5_000) {
                        loggedAt = now
                        CamLog.d(
                            TAG,
                            "码流 ${track.sizeText} · ${winFrames}fps · ${kbps}kbps · " +
                                "累计丢帧 $totalDropped · ${if (udpStream != null) "UDP" else "TCP"}"
                        )
                    }
                    winStart = now
                    winFrames = 0
                    winBytes = 0
                    winDropped = 0
                }
            }
        } finally {
            runCatching { keepAlive?.cancel() }
            runCatching { udp?.close() }
            if (activeUdp === udp) activeUdp = null
            decoder?.release()
            client.close()
            if (activeClient === client) activeClient = null
        }
    }

    private fun trackPath(url: String): String {
        val path = url.substringAfter("://").substringAfter('/', "")
        return path.trimEnd('/')
    }

    /**
     * 从轨道 URL 退到会话根：`rtsp://ip/00000013/track1` → `rtsp://ip/00000013/`。
     *
     * 只在 SETUP 没回 `Content-Base` 时兜底（这台回了，但别的固件不一定）。
     */
    private fun sessionBaseOf(url: String): String {
        val i = url.lastIndexOf('/')
        return if (i > url.indexOf("://") + 3) url.substring(0, i + 1) else url
    }

    private fun decodeJpeg(au: ByteArray) {
        val bmp = runCatching { BitmapFactory.decodeByteArray(au, 0, au.size) }.getOrNull() ?: return
        jpeg.value = bmp
        if (!streaming.value) {
            streaming.value = true
            status.value = "已出画面"
        }
    }

    private fun human(t: Throwable): String = when (t) {
        is ConnectException -> "554 拒绝连接（相机没开 RTSP）"
        is SocketTimeoutException -> "554 连接超时"
        is java.net.NoRouteToHostException -> "554 不可达（不在相机热点上）"
        else -> "取景失败：${t.javaClass.simpleName}"
    }

    /**
     * H.264 硬件解码，输出直接进 Surface（零拷贝，手表 SoC 扛得住 720p）。
     *
     * PTS 必须严格递增：MediaCodec 收到回退的时间戳会直接丢帧或报错，
     * 相机重启后 RTP 时间戳归零正好会触发这种情况，所以这里兜了一层 [lastPts]。
     */
    private data class Fed(val produced: Boolean, val dropped: Boolean)

    private class SurfaceDecoder(
        private val surface: Surface,
        private val width: Int,
        private val height: Int,
        private val sps: ByteArray?,
        private val pps: ByteArray?,
        private val onSize: (Int, Int) -> Unit = { _, _ -> },
    ) {
        private var codec: MediaCodec? = null

        fun ready(): Boolean {
            if (codec != null) return true
            val w = if (width > 0) width else 1280
            val h = if (height > 0) height else 720
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
            sps?.let { fmt.setByteBuffer("csd-0", ByteBuffer.wrap(it)) }
            pps?.let { fmt.setByteBuffer("csd-1", ByteBuffer.wrap(it)) }
            // 最多试两次：切档（拍照 4:3 ↔ 录像 16:9）刚发生时，Surface 可能
            // 还挂在上一轮解码器上，configure 会抛 IllegalArgumentException。
            // 关键点是**失败的那个实例一定要 release** —— 不 release 就等于
            // 每失败一次多占一个硬件解码器，重试越多越不可能成功。
            repeat(2) { attempt ->
                var c: MediaCodec? = null
                val ok = runCatching {
                    val made = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    c = made
                    made.configure(fmt, surface, null, 0)
                    made.start()
                    codec = made
                    CamLog.d(TAG, "解码器就绪 ${w}×${h} csd=${sps?.size}/${pps?.size}")
                    true
                }.getOrElse {
                    CamLog.d(
                        TAG,
                        "解码器创建失败${if (attempt > 0) "（重试）" else ""} " +
                            "${it.javaClass.simpleName}: ${it.message}"
                    )
                    runCatching { c?.stop() }
                    runCatching { c?.release() }
                    c = null
                    false
                }
                if (ok) return true
                if (attempt == 0) runCatching { Thread.sleep(160) }
            }
            return false
        }

        /**
         * 喂一帧。
         *
         * @param keyframe 是不是 I 帧。队列满的时候非关键帧直接丢 —— 这就是
         *   D9 Ultra 那边 ijkplayer 的 `framedrop=1` 干的事。不丢的后果是
         *   帧在解码器前面越堆越多：画面能出，但一直在追昨天的帧，看起来
         *   「帧率极低」其实是「延迟越滚越大」。
         * @return produced = 这一下吐出了画面；dropped = 队列满被丢了。
         */
        fun feed(au: ByteArray, ptsUs: Long, keyframe: Boolean): Fed {
            val c = codec ?: return Fed(false, false)
            var produced = false
            var queued = false
            runCatching {
                val idx = c.dequeueInputBuffer(if (keyframe) 60_000 else 0)
                if (idx >= 0) {
                    val buf = c.getInputBuffer(idx)
                    if (buf != null && buf.capacity() >= au.size) {
                        buf.clear()
                        buf.put(au)
                        c.queueInputBuffer(idx, 0, au.size, ptsUs, 0)
                        queued = true
                    } else if (buf != null) {
                        // 输入缓冲比这一帧还小：固件给的 csd 和实际码流不匹配
                        c.queueInputBuffer(idx, 0, 0, ptsUs, 0)
                        CamLog.d(TAG, "输入缓冲太小 ${buf.capacity()} < ${au.size}")
                    }
                }
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val out = c.dequeueOutputBuffer(info, 0)
                    if (out >= 0) {
                        c.releaseOutputBuffer(out, true)
                        produced = true
                    } else if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        // 真正的输出尺寸在这里才可靠：SDP 没给 fmtp，配置时用的是
                        // 1280×720 的猜测值。UI 靠这个值做等比显示，不能拿猜的。
                        runCatching {
                            val f = c.outputFormat
                            val w = f.getInteger(MediaFormat.KEY_WIDTH)
                            val h = f.getInteger(MediaFormat.KEY_HEIGHT)
                            if (w > 0 && h > 0) onSize(w, h)
                            CamLog.d(TAG, "输出尺寸 ${w}×${h}")
                        }
                    } else {
                        break
                    }
                }
            }.onFailure {
                CamLog.d(TAG, "解码异常 ${it.javaClass.simpleName}: ${it.message}")
            }
            return Fed(produced, !queued)
        }

        fun release() {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            codec = null
        }
    }
}
