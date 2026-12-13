package com.camring.net.rtsp

import java.io.InputStream
import java.io.PushbackInputStream

/**
 * 最小可用的 RTSP/1.0 编解码。
 *
 * 只做这件事需要的部分：拼请求、读响应头、读 `Content-Length` 指明的 SDP 正文。
 * 不实现 Digest 认证、不实现 `RTP/AVP/UDP` —— 这台相机是 Novatek 方案，
 * 554 上跑的是 `RTP/AVP/TCP` 交织流，没有认证。
 *
 * 行结束一律 `\r\n`，但读的时候按 `\n` 切、再去掉尾部 `\r`：
 * 有些 RTOS 上的 RTSP 服务端会漏一个 `\r`，按严格 `\r\n` 切会卡死。
 */
internal object Rtsp {

    const val VERSION = "RTSP/1.0"

    data class Response(
        val status: Int,
        val reason: String,
        val headers: Map<String, String>,
        val body: String,
    ) {
        fun header(name: String): String? = headers[name.lowercase()]

        val ok: Boolean get() = status in 200..299
    }

    /**
     * 拼一条请求。
     *
     * `CSeq` 必须递增且非零；`User-Agent` 照抄官方 App 的 `AOF LiveView`，
     * 有些固件会根据 UA 决定给 H.264 还是给 MJPEG。
     */
    fun request(
        url: String,
        method: String,
        cseq: Int,
        extra: List<Pair<String, String>> = emptyList(),
        body: String? = null,
    ): ByteArray {
        val sb = StringBuilder()
        sb.append(method).append(' ').append(url).append(' ').append(VERSION).append("\r\n")
        sb.append("CSeq: ").append(cseq).append("\r\n")
        sb.append("User-Agent: AOF LiveView\r\n")
        for ((k, v) in extra) sb.append(k).append(": ").append(v).append("\r\n")
        if (body != null) {
            sb.append("Content-Length: ").append(body.toByteArray(Charsets.UTF_8).size).append("\r\n")
        }
        sb.append("\r\n")
        if (body != null) sb.append(body)
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    /** 读一行（不含换行）。EOF 返回 null。 */
    fun readLine(input: InputStream, max: Int = 8192): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length >= max) return sb.toString()
            sb.append(b.toChar())
        }
    }

    /**
     * 读一条响应。遇到交织数据（`$`）时返回 null —— 调用方应当先处理数据帧。
     */
    fun readResponse(input: PushbackInputStream): Response? {
        // 先只看一个字节再决定怎么读。直接 readLine 是致命的：
        // 交织帧的负载是二进制 H.264，里面到处是 0x0A（'\n'），
        // 一旦把 `$` 当状态行读进 readLine，就会顺带吞掉到第一个 0x0A 为止的
        // 整段视频数据 —— 流从此错位，后面全是垃圾（真机日志里那一串
        // 「RTSP 异步 -1 …乱码」就是这么来的）。
        val first = input.read()
        if (first < 0) return null
        if (first == '$'.code) {
            // 不是响应，是交织包。整字节塞回去，一个不多读，让上层按 `$` 帧读。
            input.unread(first)
            return null
        }
        input.unread(first)
        val status = readLine(input) ?: return null
        if (status.isEmpty()) return null
        val parts = status.split(' ', limit = 3)
        val code = parts.getOrNull(1)?.toIntOrNull() ?: -1
        val reason = parts.getOrNull(2).orEmpty()

        val headers = HashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }

        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (len in 1..(2 shl 20)) {
            val buf = ByteArray(len)
            var read = 0
            while (read < len) {
                val n = input.read(buf, read, len - read)
                if (n < 0) break
                read += n
            }
            String(buf, 0, read, Charsets.UTF_8)
        } else {
            ""
        }
        return Response(code, reason, headers, body)
    }
}
