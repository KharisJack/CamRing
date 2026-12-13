package com.camring.net.rtsp

/**
 * SDP 里一条视频轨。
 *
 * 相机的 DESCRIBE 回包是整个取景链路里信息量最大的一坨：编解码、分辨率、
 * 轨道地址、SPS/PPS 全在里面。之前完全没看它，只知道 8192 通不通；
 * 现在 554 是唯一入口，必须先把这坨读明白。
 */
internal data class RtpTrack(
    /** 完整的 SETUP 地址，已经按 Content-Base 解析过。 */
    val url: String,
    val payloadType: Int,
    /** `H264` / `H265` / `JPEG` / ...，已转大写。 */
    val codec: String,
    val clockRate: Int,
    val width: Int,
    val height: Int,
    val sps: ByteArray?,
    val pps: ByteArray?,
) {
    val isH264: Boolean get() = codec == "H264" || codec == "AVC"

    val isJpeg: Boolean get() = codec.startsWith("JPEG") || codec.startsWith("MJPEG")

    val sizeText: String
        get() = if (width > 0 && height > 0) "${width}×${height}" else "未知尺寸"

    fun describe(): String = "$codec $sizeText pt=$payloadType ${clockRate}Hz"
}

internal object Sdp {

    /**
     * 解析 SDP，返回全部视频轨。
     *
     * 只认 `m=video`，音频轨直接跳过 —— 手表上没有扬声器可用，
     * 而且相机也不一定推音频。
     *
     * @param base DESCRIBE 用的 URL，`a=control` 的相对路径按它解析。
     */
    fun parse(sdp: String, base: String): List<RtpTrack> {
        val out = ArrayList<RtpTrack>()
        var inVideo = false
        var payload = -1
        var codec = ""
        var clock = 90000
        var control: String? = null
        var width = 0
        var height = 0
        var sps: ByteArray? = null
        var pps: ByteArray? = null

        fun flush() {
            if (inVideo && payload > 0) {
                out += RtpTrack(
                    url = resolve(base, control ?: ""),
                    payloadType = payload,
                    codec = codec.uppercase(),
                    clockRate = clock,
                    width = width,
                    height = height,
                    sps = sps,
                    pps = pps,
                )
            }
        }

        for (raw in sdp.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("m=") -> {
                    flush()
                    val f = line.removePrefix("m=").split(' ')
                    inVideo = f.firstOrNull()?.equals("video", true) == true
                    payload = f.getOrNull(3)?.toIntOrNull() ?: -1
                    codec = ""
                    clock = 90000
                    control = null
                    width = 0
                    height = 0
                    sps = null
                    pps = null
                }

                !inVideo -> Unit

                line.startsWith("a=rtpmap:") -> {
                    // a=rtpmap:96 H264/90000
                    val v = line.removePrefix("a=rtpmap:")
                    val pt = v.substringBefore(' ').toIntOrNull() ?: -1
                    if (pt == payload) {
                        val enc = v.substringAfter(' ', "")
                        codec = enc.substringBefore('/')
                        clock = enc.substringAfter('/', "90000").toIntOrNull() ?: 90000
                    }
                }

                line.startsWith("a=fmtp:") || line.startsWith("a=fmtp ") -> {
                    // a=fmtp:96 packetization-mode=1;sprop-parameter-sets=<sps>,<pps>
                    val v = line.substringAfter(':').ifBlank { line.substringAfter(' ') }
                    val pt = v.substringBefore(' ').toIntOrNull() ?: -1
                    if (pt == payload) {
                        for (kv in v.substringAfter(' ', "").split(';')) {
                            val k = kv.substringBefore('=').trim()
                            val value = kv.substringAfter('=', "").trim()
                            if (k.equals("sprop-parameter-sets", true) && value.isNotBlank()) {
                                val parts = value.split(',')
                                sps = b64(parts.getOrNull(0))
                                pps = b64(parts.getOrNull(1))
                            }
                        }
                    }
                }

                line.startsWith("a=framesize:") -> {
                    // a=framesize:96 1280-720
                    val v = line.removePrefix("a=framesize:")
                    val pt = v.substringBefore(' ').toIntOrNull() ?: -1
                    if (pt == payload) {
                        val wh = v.substringAfter(' ', "").split('-', 'x')
                        width = wh.getOrNull(0)?.toIntOrNull() ?: 0
                        height = wh.getOrNull(1)?.toIntOrNull() ?: 0
                    }
                }

                line.startsWith("a=control:") -> control = line.removePrefix("a=control:").trim()
            }
        }
        flush()
        return out
    }

    private fun b64(s: String?): ByteArray? {
        if (s.isNullOrBlank()) return null
        return runCatching { java.util.Base64.getDecoder().decode(s.trim()) }.getOrNull()
    }

    /** `a=control` 可能是绝对地址、`*`、`/path` 或相对名，四种都要能拼。 */
    fun resolve(base: String, control: String): String {
        if (control.startsWith("rtsp://", true)) return control
        if (control.isBlank() || control == "*") return base
        if (control.startsWith("/")) {
            val authority = base.substringAfter("://").substringBefore('/')
            return "rtsp://$authority$control"
        }
        return base.trimEnd('/') + "/" + control
    }
}
