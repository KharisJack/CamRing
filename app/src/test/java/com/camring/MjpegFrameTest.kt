package com.camring

import com.camring.net.NovatekClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream

/**
 * MJPEG 切帧回归。
 *
 * 素材是相机固件包 `assets/test/` 里那张 1920×1080 baseline JPEG ——
 * 真实相机的编码器输出，不是随手生成的图，段结构、`FF 00` 填充、
 * 重启标记都齐。
 *
 * 这个测试是为了钉住三个曾经让取景页「一直停在占位图」的坑：
 * 1. `mark(2)` 窗口太小，`reset()` 抛 `invalid mark`；
 * 2. 跳帧头时 `guard` 计数器被复用，头没吃完就开始当 JPEG 读；
 * 3. 裸流逐字节找 `FF D9`，在 `FF 00` 填充上误判。
 */
class MjpegFrameTest {

    private val jpeg: ByteArray by lazy {
        javaClass.classLoader!!.getResourceAsStream("sample.jpg")!!.use { it.readBytes() }
    }

    private fun stream(vararg parts: ByteArray) =
        BufferedInputStream(ByteArrayInputStream(parts.reduce { a, b -> a + b }), 64 * 1024)

    @Test
    fun sampleIsRealJpeg() {
        assertTrue("样例必须是 SOI 开头", jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte())
        assertEquals(0xD9.toByte(), jpeg[jpeg.size - 1])
        assertEquals(0xFF.toByte(), jpeg[jpeg.size - 2])
    }

    /** 裸流（没有 Content-Length 头）：连读三帧，每帧都要完整。 */
    @Test
    fun readsThreeBareFrames() {
        val s = stream(jpeg, jpeg, jpeg)
        repeat(3) { i ->
            val f = NovatekClient.readOneJpeg(s)
            assertNotNull("第 ${i + 1} 帧读不出来", f)
            assertEquals("第 ${i + 1} 帧长度不对", jpeg.size, f!!.size)
            assertTrue(f.contentEquals(jpeg))
            // 帧边界必须严丝合缝：`entropyUntilEoi` 多消耗一个字节，
            // 下一帧起点就会漂，三帧连读时第三帧直接消失。
            assertEquals(
                "第 ${i + 1} 帧之后流里应剩 ${jpeg.size * (2 - i)} 字节",
                jpeg.size * (2 - i), s.available(),
            )
        }
        assertNull("三帧之后应该是流末尾", NovatekClient.readOneJpeg(s))
    }

    /** 标准 multipart 形态：boundary + Content-Length 头 + 数据。 */
    @Test
    fun readsMultipartWithContentLength() {
        val head = "\r\n--arflebarfle\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n"
            .toByteArray()
        val s = stream(head, jpeg, head, jpeg)
        repeat(2) { i ->
            val f = NovatekClient.readOneJpeg(s)
            assertNotNull("第 ${i + 1} 帧读不出来", f)
            assertTrue("第 ${i + 1} 帧内容不对", f!!.contentEquals(jpeg))
        }
    }

    /**
     * 头里有多余字段（相机可能带 `X-Timestamp` 之类），
     * 且**前面已经吃掉几行**——正好压住 guard 复用那个 bug。
     */
    @Test
    fun skipsLongHeadersBeforeContentLength() {
        val sb = StringBuilder("\r\n--arflebarfle\r\n")
        // 塞 30 行杂项，把老代码那 40 次的共享 guard 耗掉大半
        repeat(30) { sb.append("X-Pad-$it: 1\r\n") }
        sb.append("Content-Length: ${jpeg.size}\r\n\r\n")
        val s = stream(sb.toString().toByteArray(), jpeg)
        val f = NovatekClient.readOneJpeg(s)
        assertNotNull("头很长时不该解不出帧", f)
        assertTrue(f!!.contentEquals(jpeg))
    }

    /** 帧之间夹着 CRLF，不能把它算进上一帧或下一帧。 */
    @Test
    fun toleratesCrLfBetweenFrames() {
        val gap = "\r\n".toByteArray()
        val s = stream(jpeg, gap, jpeg)
        assertTrue(NovatekClient.readOneJpeg(s)!!.contentEquals(jpeg))
        assertTrue(NovatekClient.readOneJpeg(s)!!.contentEquals(jpeg))
    }

    /** 流被截断（相机断电 / 新连接踢旧连接）时返回 null，不能抛异常。 */
    @Test
    fun truncatedStreamReturnsNull() {
        val half = jpeg.copyOf(jpeg.size / 2)
        assertNull(NovatekClient.readOneJpeg(stream(half)))
    }

    /** 从 `FF D8` 中间（`D8` 那一字节）起读也要能重新对上。 */
    @Test
    fun realignsWhenStartingMidSoi() {
        val shifted = jpeg.copyOfRange(1, jpeg.size) + jpeg
        val f = NovatekClient.readOneJpeg(stream(shifted))
        assertNotNull("从 D8 起读应该能重新对齐", f)
        assertTrue(f!!.contentEquals(jpeg))
    }

    /** 空流直接 null。 */
    @Test
    fun emptyStreamReturnsNull() {
        assertNull(NovatekClient.readOneJpeg(stream(ByteArray(0))))
    }
}
