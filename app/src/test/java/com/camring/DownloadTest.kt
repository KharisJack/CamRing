package com.camring

import com.camring.net.NovatekClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 下载回归。
 *
 * ## 为什么要专门测这个
 *
 * 3.2 之前的传输页是**假的**：
 *
 * ```kotlin
 * while (progress < 1f) { delay(180); progress += 0.035f }
 * ```
 *
 * 不管点的是 4MB 的图还是 20MB 的视频，都是固定的 5 秒走完，
 * 然后只重新扫一遍本地目录 —— 所以「传完了但找不到照片」。
 * 这不是 bug，是一段从 demo 时代留下来的占位动画，一直没人接。
 *
 * 这个测试起一个本地 HTTP 服务，真的把字节吐出去，钉住三件事：
 * 1. 文件内容必须和服务器给的完全一致（不能多不能少）；
 * 2. 进度回调必须真的随字节推进（不是定时器）；
 * 3. 服务器忽略 `Range` 时不能把文件下成两倍长。
 */
class DownloadTest {

    /** 起一个只服务一条连接的最小 HTTP 服务。 */
    private fun serve(
        body: ByteArray,
        supportRange: Boolean = true,
        chunkDelayMs: Long = 0,
    ): Pair<ServerSocket, Thread> {
        val ss = ServerSocket(0)
        val t = thread(isDaemon = true) {
            try {
                while (!ss.isClosed) {
                    val s = ss.accept()
                    thread(isDaemon = true) {
                        s.use { sock ->
                            val input = sock.getInputStream().bufferedReader()
                            var line = input.readLine()
                            var rangeStart = 0
                            var rangeEnd = -1
                            while (line != null && line.isNotEmpty()) {
                                if (line.startsWith("Range:", ignoreCase = true)) {
                                    val spec = line.substringAfter("bytes=").trim()
                                    rangeStart = spec.substringBefore('-').toIntOrNull() ?: 0
                                    rangeEnd = spec.substringAfter('-', "").toIntOrNull() ?: -1
                                }
                                line = input.readLine()
                            }
                            val out = sock.getOutputStream()
                            if (supportRange && rangeStart > 0) {
                                if (rangeEnd < 0 || rangeEnd >= body.size) rangeEnd = body.size - 1
                                val n = (rangeEnd - rangeStart + 1).coerceAtLeast(0)
                                val head = "HTTP/1.1 206 Partial\r\n" +
                                    "Content-Length: $n\r\n" +
                                    "Content-Range: bytes $rangeStart-$rangeEnd/${body.size}\r\n\r\n"
                                out.write(head.toByteArray())
                                out.write(body, rangeStart, n)
                            } else {
                                val head = "HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: ${body.size}\r\n\r\n"
                                out.write(head.toByteArray())
                                // 分几段吐，让进度回调有机会被调用多次
                                var off = 0
                                val step = (body.size / 4).coerceAtLeast(1)
                                while (off < body.size) {
                                    val n = minOf(step, body.size - off)
                                    out.write(body, off, n)
                                    out.flush()
                                    off += n
                                    if (chunkDelayMs > 0) Thread.sleep(chunkDelayMs)
                                }
                            }
                            out.flush()
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return ss to t
    }

    @Test
    fun downloadsExactBytesAndReportsRealProgress() {
        val payload = ByteArray(256 * 1024) { (it * 7 % 251).toByte() }
        val (ss, _) = serve(payload)
        val port = ss.localPort
        val dest = File.createTempFile("dlf", ".jpg").apply { delete() }

        val seen = ArrayList<Float>()
        val ok = NovatekClient.download(
            null, "http://127.0.0.1:$port/DCIM/100/100_0001.JPG", dest,
        ) { seen.add(it) }
        ss.close()

        assertTrue("下载应成功", ok)
        assertEquals("字节数必须与源文件一致", payload.size.toLong(), dest.length())
        assertTrue("内容必须完全一致", dest.readBytes().contentEquals(payload))

        // 假进度条的特征是「与文件大小无关的固定步长」。真实下载按 32KB 缓冲推进，
        // 256KB 至少产生 8 次回调；这里取一个宽松但足以区分的下界。
        assertTrue("进度回调次数太少，像是定时器而不是按字节推进：${seen.size}", seen.size >= 4)
        assertTrue("进度必须单调不减", seen.zipWithNext().all { (a, b) -> b >= a })
        assertEquals("最后必须是 100%", 1f, seen.last(), 0.0001f)
        assertTrue("中间必须出现 0 和 1 之间的值", seen.any { it > 0f && it < 1f })
        dest.delete()
    }

    /** 服务器忽略 Range、每次都给完整文件时，不能把内容拼成两倍。 */
    @Test
    fun rangeIgnoringServerDoesNotDuplicate() {
        val payload = ByteArray(200 * 1024) { (it % 199).toByte() }
        // 不支持 Range：任何带 Range 的请求也回 200 + 完整 body
        val (ss, _) = serve(payload, supportRange = false)
        val port = ss.localPort
        val dest = File.createTempFile("dl2f", ".jpg").apply { delete() }

        val ok = NovatekClient.download(
            null, "http://127.0.0.1:$port/x.JPG", dest,
        )
        ss.close()

        assertTrue(ok)
        assertEquals("忽略 Range 时文件不能变长", payload.size.toLong(), dest.length())
        assertTrue(dest.readBytes().contentEquals(payload))
        dest.delete()
    }

    @Test
    fun missingFileReturnsFalse() {
        val ss = ServerSocket(0)
        val port = ss.localPort
        thread(isDaemon = true) {
            runCatching {
                ss.accept().use { s ->
                    s.getInputStream().bufferedReader().readLine()
                    s.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }
        }
        val dest = File.createTempFile("dl3f", ".jpg").apply { delete() }
        val ok = NovatekClient.download(null, "http://127.0.0.1:$port/nope.JPG", dest)
        ss.close()
        assertFalse("404 必须返回 false", ok)
        dest.delete()
    }
}
