package com.camring.net.rtsp

import android.net.Network

/**
 * 找这台相机的取景路径。
 *
 * RTSP 的坑在于：端口通不代表有流，`DESCRIBE rtsp://ip:554/` 回 404 也不代表没流 ——
 * 路径名完全由固件决定，各家写法毫无规律（`/live`、`/11`、`/av0_0`、
 * `/cam/realmonitor?...` 都见过）。唯一可靠的办法是把常见路径挨个 DESCRIBE 一遍，
 * 谁回 200 且 SDP 里有 `m=video` 就是它。
 *
 * 每次尝试都很轻（同一条 TCP 连接上换 URI 而已），一次扫十几个不到两秒。
 */
internal object RtspProbe {

    const val PORT = 554

    /**
     * 候选路径，按命中概率排序。
     *
     * `xxx.mov` 排第一不是猜的：固件 0x7fc7?? 处写着
     *
     * ```
     * <MovieLiveViewLink>rtsp://%s/xxx.mov</MovieLiveViewLink>
     * <PhotoLiveViewLink>rtsp://%s/xxx.mov</PhotoLiveViewLink>
     * ```
     *
     * 这两行是 hfs 回给 App 的「取景地址」，即相机自己承认的流名。
     * 它是 LIVE555 的虚拟文件名（`DynamicRTSPServer`，`NvtStreamFramer`），
     * 不是磁盘上的文件，所以 `rtsp://ip/` 和 `/live` 都会 404。
     *
     * 后面的十几条仍然留着：换固件/换型号时这些名字最常见，试一遍不到两秒。
     */
    val PATHS = listOf(
        "xxx.mov",
        "live.mov",
        "",
        "live",
        "h264",
        "11",
        "12",
        "stream1",
        "av0_0",
        "mjpeg",
        "live/ch0",
        "ch0",
        "video1",
        "profile1",
        "onvif1",
        "cam/realmonitor?channel=1&subtype=0",
        "stream2",
        "av0_1",
    )

    fun urlOf(host: String, path: String, port: Int = PORT): String {
        val p = path.trimStart('/')
        return if (p.isEmpty()) "rtsp://$host:$port/" else "rtsp://$host:$port/$p"
    }

    data class Hit(val url: String, val tracks: List<RtpTrack>)

    /**
     * 探测结果 + 一句人话。
     *
     * 只有 `null` 是不够的：404 和「一条都没回」在界面上都是黑屏，
     * 但前者说明 554 在听、只是没注册流名，后者说明压根没这服务 ——
     * 用户看到的那行字必须能区分，我才知道下一轮该改什么。
     */
    data class Outcome(val hit: Hit?, val detail: String)

    /**
     * 在已有连接上依次 DESCRIBE，返回第一个有视频轨的路径。
     *
     * @param preferred 上次成功过的路径，优先试，省掉十几条无用请求。
     */
    fun describe(
        client: RtspClient,
        host: String,
        preferred: String = "",
        log: (String) -> Unit = {},
    ): Hit? = describeDetailed(client, host, preferred, log).hit

    fun describeDetailed(
        client: RtspClient,
        host: String,
        preferred: String = "",
        log: (String) -> Unit = {},
    ): Outcome {
        val order = ArrayList<String>()
        if (preferred.isNotBlank()) order += preferred
        order += PATHS.filter { it != preferred }

        var authRequired = false
        var notFound = 0
        var answered = 0
        var lastCode = 0
        for (path in order) {
            val url = urlOf(host, path)
            val r = client.ask(url, "DESCRIBE", listOf("Accept" to "application/sdp")) ?: continue
            answered++
            lastCode = r.status
            if (r.status == 401 || r.status == 403) {
                authRequired = true
                continue
            }
            if (r.status == 404) notFound++
            if (!r.ok || r.body.isBlank()) continue
            val tracks = Sdp.parse(r.body, r.header("content-base") ?: url).filter { it.payloadType > 0 }
            if (tracks.isEmpty()) {
                log("$url SDP 里没有视频轨")
                continue
            }
            val base = r.header("content-base") ?: url
            log("命中 $url → " + tracks.joinToString(" | ") { t -> t.describe() })
            val hit = Hit(url, tracks.map { t -> if (t.url.isBlank()) t.copy(url = base) else t })
            return Outcome(hit, "命中 $url")
        }
        val detail = when {
            authRequired -> "RTSP 要求认证（401/403）"
            answered == 0 -> "554 无响应"
            notFound == answered -> "554 在听，但所有流名都 404（取景流没启动）"
            else -> "没有可用视频轨（最后状态 $lastCode）"
        }
        log("探测失败：$detail（回了 $answered 条，404 共 $notFound）")
        return Outcome(null, detail)
    }


    /**
     * 诊断用：把整条探测过程写成文字。
     *
     * 取景失败时用户能一键导出，我下次就能直接看到「哪条路径回了几码、
     * SDP 里是什么编码」，而不是又一轮猜测。
     */
    fun report(net: Network?, host: String, preferred: String = ""): String {
        val sb = StringBuilder()
        val lines = ArrayList<String>()
        val client = RtspClient(net, host)
        client.log = { lines += it }
        try {
            client.connect()
            val opt = client.ask(urlOf(host, ""), "OPTIONS")
            sb.append("OPTIONS → ").append(opt?.status ?: -1)
                .append(' ').append(opt?.header("server") ?: "").append('\n')
            sb.append("Public: ").append(opt?.header("public") ?: "（未给）").append('\n')
            val out = describeDetailed(client, host, preferred) { lines += it }
            if (out.hit == null) {
                sb.append("结论: ").append(out.detail).append('\n')
            } else {
                sb.append("命中: ").append(out.hit.url).append('\n')
                out.hit.tracks.forEach { sb.append("  轨: ").append(it.describe())
                    .append("  sps=").append(if (it.sps != null) "${it.sps.size}B" else "无")
                    .append(" pps=").append(if (it.pps != null) "${it.pps.size}B" else "无")
                    .append('\n') }
            }
        } catch (t: Throwable) {
            sb.append("连接 554 失败: ").append(t.javaClass.simpleName).append(' ')
                .append(t.message).append('\n')
        } finally {
            client.close()
        }
        sb.append("── 请求明细 ──\n")
        lines.forEach { sb.append(it).append('\n') }
        return sb.toString()
    }
}
