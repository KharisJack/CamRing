package com.camring.net.rtsp

import android.net.Network
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

/**
 * RTP over UDP 的收包端（取景的「快」全在这儿）。
 *
 * ## 为什么要换成 UDP
 *
 * v5.1 之前走 `RTP/AVP/TCP` 交织。它能通，但在相机热点上有一个致命缺点：
 * **TCP 的队头阻塞**。相机是单线程的小固件，推流、应答 HTTP、写卡全排一条队，
 * 一个 RTP 包丢了就得等重传，后面的帧只能干等；相机的 TCP 窗口又小，
 * 一拥塞就整条流慢下来 —— 表现就是「画面能动，但帧率极低、还有延迟」。
 *
 * D9 Ultra 的原包给的是直接答案：`XLiveVideoView.createPlayer()` 里
 * ```
 * ijkMediaPlayer.setOption(1, "rtsp_transport", "udp");
 * ijkMediaPlayer.setOption(4, "infbuf", 1);
 * ijkMediaPlayer.setOption(4, "fflags", "nobuffer");
 * ijkMediaPlayer.setOption(4, "framedrop", 1);
 * ```
 * 它走 UDP、不缓冲、追不上就丢帧。我们照这个思路：UDP 收 RTP，
 * 控制信令仍然走 554 那条 TCP（PLAY / TEARDOWN / keepalive）。
 *
 * ## 端口怎么谈
 *
 * SETUP 里带上 `client_port=20000-20001`，相机回 `server_port=x-y`；
 * 之后 RTP 从 `x` 发到我们 20000，RTCP 从 `y` 发到 20001。
 * 本地端口取偶数（RTP 约定），拿不到就退一个。
 */
internal class UdpRtp private constructor(
    private val rtp: DatagramSocket,
    private val rtcp: DatagramSocket?,
    val localPort: Int,
) {

    private val buf = ByteArray(2048)

    /** 相机回的 `server_port` 起点（SETUP 解析出来后回填），日志用。 */
    var serverPort: Int = 0

    /** 连续超时次数：UDP 超时 ≠ 流断了，只有一直不来才算死。 */
    @Volatile
    var timeouts: Int = 0
        private set

    /** 读一个 RTP 包（阻塞，受 `soTimeout` 限制）。超时/关闭返回 null。 */
    fun read(): RtspClient.Frame? {
        val p = DatagramPacket(buf, buf.size)
        return try {
            rtp.receive(p)
            timeouts = 0
            if (p.length < 12) null else RtspClient.Frame(0, p.data.copyOfRange(0, p.length))
        } catch (_: java.net.SocketTimeoutException) {
            timeouts++
            null
        } catch (_: Throwable) {
            timeouts = Int.MAX_VALUE
            null
        }
    }

    fun close() {
        runCatching { rtp.close() }
        runCatching { rtcp?.close() }
    }

    /**
     * 发一个最小的 RTCP RR（8 字节，空报告）。
     *
     * LIVE555 那套服务端会给每个 UDP 客户端记「最后收到 RTCP 的时间」，
     * 长时间收不到就回收会话。取景一开几分钟，不发会被当成死客户端踢掉。
     */
    fun sendRtcpReport(host: String) {
        val s = rtcp ?: return
        if (serverPort <= 0) return
        val pkt = byteArrayOf(0x80.toByte(), 201.toByte(), 0, 1, 0, 0, 0, 0)
        runCatching {
            s.send(DatagramPacket(pkt, pkt.size, InetSocketAddress(host, serverPort + 1)))
        }
    }

    companion object {

        /**
         * 开一对本地端口。
         *
         * @return 失败返回 null（端口被占 / 相机网络不可用），调用方退回 TCP。
         */
        fun open(net: Network?, soTimeoutMs: Int): UdpRtp? {
            for (tryIndex in 0 until 4) {
                var a: DatagramSocket? = null
                var b: DatagramSocket? = null
                try {
                    a = DatagramSocket(null).apply {
                        reuseAddress = true
                        bind(InetSocketAddress(0))
                    }
                    val port = a.localPort
                    // RTP 约定偶数端口；奇数就换一个（最多试 4 次，不纠缠）
                    if (port % 2 != 0) {
                        runCatching { a.close() }
                        continue
                    }
                    @Suppress("DEPRECATION")
                    net?.bindSocket(a)
                    runCatching { a.soTimeout = soTimeoutMs }
                    runCatching { a.receiveBufferSize = 512 * 1024 }
                    b = runCatching {
                        DatagramSocket(null).apply {
                            reuseAddress = true
                            bind(InetSocketAddress(port + 1))
                            @Suppress("DEPRECATION")
                            net?.bindSocket(this)
                        }
                    }.getOrNull()
                    return UdpRtp(a, b, port)
                } catch (_: Throwable) {
                    runCatching { a?.close() }
                    runCatching { b?.close() }
                    if (tryIndex == 3) return null
                }
            }
            return null
        }

        /** 从 SETUP 回包的 `Transport` 头里取 `server_port=5000-5001` 的起始端口。 */
        fun serverPortOf(transport: String?): Int {
            if (transport.isNullOrBlank()) return 0
            val m = Regex("server_port=(\\d+)").find(transport) ?: return 0
            return m.groupValues[1].toIntOrNull() ?: 0
        }
    }
}
