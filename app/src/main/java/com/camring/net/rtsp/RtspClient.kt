package com.camring.net.rtsp

import android.net.Network
import java.io.BufferedInputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 一条 RTSP 会话（TCP 交织传输）。
 *
 * ## 为什么不用 MediaPlayer
 *
 * `MediaPlayer.setDataSource("rtsp://...")` 在这台表上确实可能出画面，但它是黑盒：
 * 连不上时只给一个 `MEDIA_ERROR_UNKNOWN (-1004)`，既看不到 DESCRIBE 回了什么，
 * 也不知道 554 上到底是哪条路径、用什么编码。前面几轮就是被这种「只有一个错误码」
 * 的接口坑到现在的 —— 所以这次自己发请求，每一步都留原文。
 *
 * ## 交织模式
 *
 * `RTP/AVP/TCP` 下，媒体数据直接混在 RTSP 的 TCP 连接里，格式是
 * `$ <channel> <len:2> <payload>`。这样只需要一个 socket，不用再开 UDP 端口，
 * 在相机热点这种 NAT/防火墙说不清的环境里是最稳的。
 */
internal class RtspClient(
    private val net: Network?,
    private val host: String,
    private val port: Int = 554,
) {

    private var socket: Socket? = null
    private var input: PushbackInputStream? = null
    private var output: OutputStream? = null
    private var cseq = 0

    var sessionId: String? = null

    /** 每条请求/响应都往这里写一行，供自动日志留档。 */
    var log: (String) -> Unit = {}

    fun connect(connectTimeoutMs: Int = 4000, readTimeoutMs: Int = 8000) {
        val s = Socket()
        @Suppress("DEPRECATION")
        net?.bindSocket(s)
        s.tcpNoDelay = true
        // 取景流每秒上千个 RTP 包，如果不缓冲，`read()` 一次一个字节就是一次
        // 系统调用；64KB 缓冲把这些调用压成几百次，握手那几步也随之变快。
        runCatching { s.receiveBufferSize = 256 * 1024 }
        s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        s.soTimeout = readTimeoutMs
        socket = s
        input = PushbackInputStream(BufferedInputStream(s.getInputStream(), 64 * 1024), 64)
        output = s.getOutputStream()
    }

    /** 发一条请求并读回响应；失败返回 null（已记日志）。
     *
     * @param acceptDataFirst 交织帧先到时的处理：PLAY 一发出去，
     * 有些服务端（包括这台相机的 Novatek/LIVE555）会**先把第一包交织数据压上
     * TCP、再回 PLAY 应答**。默认的解析器看到 `$` 就放弃并报「无响应」，
     * 于是明明流已经开了，UI 却显示「PLAY 失败(-1)」—— 真机日志正是这个样子
     * （`PLAY rtsp://ip/00000013/ → -1`）。传 true 时遇到数据先行按 200 处理，
     * 上层照常进入读帧循环。 */
    fun ask(
        url: String,
        method: String,
        extra: List<Pair<String, String>> = emptyList(),
        body: String? = null,
        acceptDataFirst: Boolean = false,
    ): Rtsp.Response? {
        val out = output ?: return null
        val inp = input ?: return null
        cseq += 1
        val bytes = Rtsp.request(url, method, cseq, extra, body)
        runCatching {
            out.write(bytes)
            out.flush()
        }.onFailure {
            log("$method 发送失败 ${it.javaClass.simpleName} ${it.message}")
            return null
        }
        // 只在「首字节」上做判断，绝不把二进制读过 '\n'：
        // readResponse 只在确认不是 `$` 之后才去读状态行，流不会错位。
        val first = runCatching { inp.read() }.getOrDefault(-1)
        if (first < 0) {
            log("$method $url → 无响应（连接被对端关闭）")
            return null
        }
        runCatching { inp.unread(first) }
        if (first == '$'.code) {
            // 相机先压了交织数据再回应答 —— 这是流已开，不是失败。
            log("$method $url → 交织数据先于应答到达（流已开）")
            return if (acceptDataFirst) Rtsp.Response(200, "数据先行", emptyMap(), "") else null
        }

        val r = Rtsp.readResponse(inp)
        if (r == null) {
            log("$method $url → 应答解析失败（首字节 0x${first.toString(16)}）")
            return null
        } else {
            val extraHead = listOfNotNull(
                r.header("server")?.let { "server=$it" },
                r.header("public")?.let { "public=$it" },
                r.header("session")?.let { "session=$it" },
                r.header("transport")?.let { "transport=$it" },
                // Content-Base 是 PLAY 该打的地址。不带这一行，
                // 「PLAY 404」就得靠猜 —— 上一版正是这么栽的。
                r.header("content-base")?.let { "base=$it" },
            ).joinToString(" ")
            log("$method $url → ${r.status} ${r.reason} $extraHead".trim())
        }
        return r
    }

    /** 交织包：通道 + 原始负载。 */
    data class Frame(val channel: Int, val data: ByteArray)

    /**
     * 读下一个交织包。
     *
     * 中间可能夹杂 RTSP 异步消息（keepalive 回复、服务端通知），遇到就跳过继续读。
     */
    /** 连续读到的「非协议数据」次数。超过阈值就认错位，让上层重连。 */
    private var garbage = 0

    fun readFrame(): Frame? {
        val inp = input ?: return null
        while (true) {
            val first = inp.read()
            if (first < 0) {
                log("TCP 流结束")
                return null
            }
            if (first == '$'.code) {
                val ch = inp.read()
                val b1 = inp.read()
                val b2 = inp.read()
                if (ch < 0 || b1 < 0 || b2 < 0) return null
                val len = (b1 shl 8) or b2
                if (len <= 0 || len > 512 * 1024) {
                    log("交织包长度异常 $len")
                    return null
                }
                val buf = ByteArray(len)
                var read = 0
                while (read < len) {
                    val n = inp.read(buf, read, len - read)
                    if (n < 0) return null
                    read += n
                }
                return Frame(ch, buf)
            }
            inp.unread(first)
            val msg = Rtsp.readResponse(inp)
            if (msg == null) {
                // 解析不出来就是错位了。错一次还能靠下一帧自愈（RTP 包有边界），
                // 连着错六次说明整条流都偏了 —— 硬读只会往日志里灌乱码，
                // 交给上层重开一轮会话。
                garbage++
                if (garbage >= 6) {
                    log("连续 $garbage 次非协议数据，判定流错位，重连")
                    return null
                }
                continue
            }
            garbage = 0
            // reason 里可能有二进制，截一段，别把日志撑爆
            log("RTSP 异步 ${msg.status} ${msg.reason.take(60)}")
        }
    }

    /**
     * 控制通道保活（`GET_PARAMETER`）。
     *
     * UDP 模式下媒体不走这条 TCP，会话计时器只能靠它续命 —— LIVE555 的默认
     * `Session: timeout=60`，不续就 TEARDOWN。只在 UDP 模式调用，
     * TCP 模式这条 socket 正在被读帧循环独占。
     */
    fun keepAlive(url: String) {
        val sid = sessionId ?: return
        runCatching { ask(url, "GET_PARAMETER", listOf("Session" to sid)) }
    }

    fun teardown(url: String) {        runCatching {
            sessionId?.let { ask(url, "TEARDOWN", listOf("Session" to it)) }
        }
    }

    fun close() {
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }

    companion object {
        /** 从 `Session: 12345678;timeout=60` 里取出 id。 */
        fun sessionIdOf(resp: Rtsp.Response?): String? {
            val raw = resp?.header("session") ?: return null
            return raw.substringBefore(';').trim().ifBlank { null }
        }
    }
}
