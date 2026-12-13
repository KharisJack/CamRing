package com.camring

import com.camring.net.rtsp.H264Assembler
import com.camring.net.rtsp.Rtsp
import com.camring.net.rtsp.RtspProbe
import com.camring.net.rtsp.Rtp
import com.camring.net.rtsp.Sdp
import com.camring.net.rtsp.UdpRtp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RTSP 这条新链路的三个纯逻辑部件：SDP、RTP 头、H.264 拆包。
 *
 * 这三块任何一个错了，现象都是「黑屏」—— 而且没有任何报错。所以必须在这里
 * 用真实抓包形态的数据把边界钉死，而不是等真机上再来猜。
 */
class RtspTest {

    // ───────────────────────────── SDP ─────────────────────────────

    private val novatekSdp = """
        v=0
        o=- 0 0 IN IP4 192.168.1.254
        s=Novatek RTSP Server
        c=IN IP4 0.0.0.0
        t=0 0
        a=control:*
        m=video 0 RTP/AVP 96
        a=rtpmap:96 H264/90000
        a=framesize:96 1280-720
        a=fmtp:96 packetization-mode=1;profile-level-id=42C01E;sprop-parameter-sets=Z0LAHtoCgPaEAAAAwAQAAAMDoPGQ,aM48gA==
        a=control:track1
    """.trimIndent()

    @Test
    fun parsesH264Track() {
        val tracks = Sdp.parse(novatekSdp, "rtsp://192.168.1.254:554/live")
        assertEquals(1, tracks.size)
        val t = tracks[0]
        assertEquals(96, t.payloadType)
        assertEquals("H264", t.codec)
        assertEquals(1280, t.width)
        assertEquals(720, t.height)
        assertEquals(90000, t.clockRate)
        // 相对 control 要拼到 DESCRIBE 的地址后面
        assertEquals("rtsp://192.168.1.254:554/live/track1", t.url)
        assertNotNull(t.sps)
        assertNotNull(t.pps)
        // SPS 第一个字节必须是 NAL 头（type=7），否则 base64 解错了
        assertEquals(7, t.sps!![0].toInt() and 0x1F)
        assertEquals(8, t.pps!![0].toInt() and 0x1F)
    }

    @Test
    fun controlStarMeansBaseUrl() {
        val sdp = """
            m=video 0 RTP/AVP 26
            a=rtpmap:26 JPEG/90000
            a=control:*
        """.trimIndent()
        val t = Sdp.parse(sdp, "rtsp://1.2.3.4:554/")[0]
        assertEquals("rtsp://1.2.3.4:554/", t.url)
        assertTrue(t.isJpeg)
    }

    @Test
    fun absoluteControlKept() {
        val sdp = """
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=control:rtsp://10.0.0.9:8554/ch1
        """.trimIndent()
        assertEquals("rtsp://10.0.0.9:8554/ch1", Sdp.parse(sdp, "rtsp://x/")[0].url)
    }

    // ───────────────────────────── RTP ─────────────────────────────

    @Test
    fun parsesRtpHeaderWithExtension() {
        // V=2, P=0, X=1, CC=0 → 0x90; M=1, PT=96 → 0xE0
        val pkt = byteArrayOf(
            0x90.toByte(), 0xE0.toByte(), 0x00, 0x2A,
            0x00, 0x00, 0x0F, 0xA0.toByte(),
            0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(),
            // 扩展头：profile=0xBEDE, length=1 word
            0xBE.toByte(), 0xDE.toByte(), 0x00, 0x01,
            0x10, 0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(),
            // 负载
            0x65, 0x11, 0x22,
        )
        val p = Rtp.parse(pkt, pkt.size)!!
        assertTrue(p.marker)
        assertEquals(96, p.payloadType)
        assertEquals(42, p.seq)
        assertEquals(4000L, p.timestamp)
        // 负载必须跳过 CSRC 与扩展
        assertArrayEquals(byteArrayOf(0x65, 0x11, 0x22), p.payload)
    }

    @Test
    fun rejectsNonRtp() {
        assertNull(Rtp.parse(ByteArray(8), 8))
        // 版本号不是 2
        val bad = ByteArray(12)
        assertNull(Rtp.parse(bad, 12))
    }

    // ───────────────────────── H.264 拆包 ─────────────────────────

    @Test
    fun singleNalUnitThenMarker() {
        val asm = H264Assembler()
        // 0x41 = NRI=2, type=1（非 IDR 片）
        assertNull(asm.feed(byteArrayOf(0x41, 0x01, 0x02)))
        val au = asm.finish()!!
        assertEquals(4 + 3, au.size)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x41, 0x01, 0x02), au)
    }

    @Test
    fun stapATwoNals() {
        val asm = H264Assembler()
        val payload = byteArrayOf(
            0x78, // STAP-A
            0x00, 0x02, 0x67, 0x42, // SPS，2 字节
            0x00, 0x01, 0x68, // PPS，1 字节
        )
        asm.feed(payload)
        val au = asm.finish()!!
        assertEquals(listOf(7, 8), H264Assembler.nalTypes(au))
        assertNotNull(H264Assembler.extractNal(au, 7))
    }

    @Test
    fun fuAReassembles() {
        val asm = H264Assembler()
        // 一个 5 字节 NAL 被切成 3 片：hdr=0x65(NRI=3,type=5)
        // 首片：indicator 0x7C(FU-A,NRI=3), fuh 0x85(S=1,type=5), data AAAA
        asm.feed(byteArrayOf(0x7C, 0x85.toByte(), 0xAA.toByte(), 0xAA.toByte()))
        // 中间：fuh 0x05(type=5), data BBBB
        asm.feed(byteArrayOf(0x7C, 0x05, 0xBB.toByte(), 0xBB.toByte()))
        // 尾片：fuh 0x45(E=1,type=5), data CC
        asm.feed(byteArrayOf(0x7C, 0x45, 0xCC.toByte()))
        val au = asm.finish()!!
        assertArrayEquals(
            byteArrayOf(
                0, 0, 0, 1,
                0x65, 0xAA.toByte(), 0xAA.toByte(), 0xBB.toByte(), 0xBB.toByte(), 0xCC.toByte(),
            ),
            au,
        )
        assertEquals(5, H264Assembler.nalTypes(au)[0])
    }

    @Test
    fun fuALostStartDoesNotEmitGarbage() {
        val asm = H264Assembler()
        // 没收到起始片，直接来中间片 → 不该产出任何东西
        asm.feed(byteArrayOf(0x7C, 0x05, 0x11))
        assertNull(asm.finish())
    }

    // ── 路径表 ──

    @Test
    fun streamNameFromFirmwareComesFirst() {
        // 固件里 <MovieLiveViewLink>rtsp://%s/xxx.mov 是相机自报的取景地址，
        // 它必须是第一个被 DESCRIBE 的路径 —— 否则每次都要先白跑十几条 404。
        assertEquals("xxx.mov", RtspProbe.PATHS.first())
        assertEquals("rtsp://192.168.1.254:554/xxx.mov", RtspProbe.urlOf("192.168.1.254", "xxx.mov"))
    }

    @Test
    fun emptyPathStillBuildsRootUrl() {
        assertEquals("rtsp://10.0.0.1:554/", RtspProbe.urlOf("10.0.0.1", ""))
        assertEquals("rtsp://10.0.0.1:554/a", RtspProbe.urlOf("10.0.0.1", "/a"))
    }

    @Test
    fun extractNalStopsAtNextStartCode() {
        val asm = H264Assembler()
        asm.feed(byteArrayOf(0x67, 0x42, 0x00, 0x1E)) // SPS
        asm.feed(byteArrayOf(0x68, 0xCE.toByte(), 0x38)) // PPS
        val au = asm.finish()!!
        val sps = H264Assembler.extractNal(au, 7)!!
        assertArrayEquals(byteArrayOf(0x67, 0x42, 0x00, 0x1E), sps)
    }

    /**
     * 交织帧先到时，`readResponse` 只能看得见首字节。
     *
     * 真机踩过：旧实现直接 `readLine` 读状态行，H.264 负载里到处是 0x0A，
     * 于是第一个 `$` 之后到换行符为止的整段视频数据被吞掉 —— 流从此错位，
     * 日志里表现为一连串「RTSP 异步 -1 + 乱码」，画面永远黑。
     */
    @Test
    fun responseNeverEatsInterleavedPayload() {
        val frame = byteArrayOf(
            '$'.code.toByte(), 0x00, 0x00, 0x04,
            0x01, 0x02, 0x0A, 0x04,          // 负载里故意放 0x0A（'\n'）
        )
        val inp = java.io.PushbackInputStream(java.io.ByteArrayInputStream(frame), 64)
        assertNull(Rtsp.readResponse(inp))
        // 一个字节都不能少：接下来应当还能完整读出这一帧
        assertEquals('$'.code, inp.read())
        assertEquals(0x00, inp.read())
        assertEquals(0x00, inp.read())
        assertEquals(0x04, inp.read())
        assertEquals(0x01, inp.read())
        assertEquals(0x02, inp.read())
        assertEquals(0x0A, inp.read())
        assertEquals(0x04, inp.read())
    }

    @Test
    fun parsesResponseAfterPeekedFirstByte() {
        val body = "RTSP/1.0 200 OK\r\nCSeq: 3\r\nSession: 21D75782\r\n\r\n"
        val inp = java.io.PushbackInputStream(
            java.io.ByteArrayInputStream(body.toByteArray(Charsets.US_ASCII)), 64
        )
        val r = Rtsp.readResponse(inp)!!
        assertEquals(200, r.status)
        assertEquals("21D75782", r.header("session"))
    }

    // ───────────────────────────── UDP 传输 ─────────────────────────────

    /**
     * SETUP 回包里的 `server_port` 必须能取出来。
     *
     * 这是 UDP 那条路的唯一凭据：取不到就不知道往哪个端口发 RTCP，
     * LIVE555 收不到 RTCP 会在超时后回收会话 —— 表现是「看两分钟自己断了」。
     */
    @Test
    fun readsServerPortFromSetupResponse() {
        val real = "RTP/AVP;unicast;client_port=20000-20001;" +
            "server_port=5000-5001;ssrc=1A2B3C4D"
        assertEquals(5000, UdpRtp.serverPortOf(real))
        // 没有 server_port 的固件（少数只回 client_port）不能当成 5000
        assertEquals(0, UdpRtp.serverPortOf("RTP/AVP;unicast;client_port=20000-20001"))
        assertEquals(0, UdpRtp.serverPortOf(null))
    }

    /**
     * IDR 识别：丢帧策略靠它决定「这一帧能不能扔」。
     *
     * 只扫起始码后的类型字节，不能靠 `nalTypes()` 建表 —— 那是每帧一次分配，
     * 15fps 下就是每秒 15 个临时 List。
     */
    @Test
    fun detectsIdrWithoutAllocating() {
        val idr = byteArrayOf(0, 0, 0, 1, 0x65.toByte(), 0x11, 0x22, 0, 0, 0, 1, 0x41, 0x33)
        val pFrame = byteArrayOf(0, 0, 0, 1, 0x41, 0x11, 0x22, 0x33, 0x44)
        assertTrue(H264Assembler.hasIdr(idr))
        assertTrue(!H264Assembler.hasIdr(pFrame))
        assertTrue(!H264Assembler.hasIdr(ByteArray(0)))
    }
}
