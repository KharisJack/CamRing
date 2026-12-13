package com.camring.net.rtsp

/** 一个 RTP 包（只解出取景需要的那几个字段）。 */
internal data class RtpPacket(
    val marker: Boolean,
    val payloadType: Int,
    val seq: Int,
    val timestamp: Long,
    val payload: ByteArray,
) {
    /** 数据里第一个 NAL 的类型（仅 H.264 有意义）。 */
    val nalType: Int get() = if (payload.isEmpty()) -1 else payload[0].toInt() and 0x1F
}

internal object Rtp {

    /**
     * 解析 RTP 头。
     *
     * 别省掉 CSRC 与扩展头：海思/君正的编码器经常在头里塞一个 4 字节扩展，
     * 少算 4 个字节的偏移，整条流就是一堆解不出来的碎片 —— 而且现象很像
     * 「相机推的是坏数据」，很容易往错的方向查。
     */
    fun parse(buf: ByteArray, len: Int): RtpPacket? {
        if (len < 12) return null
        val b0 = buf[0].toInt() and 0xFF
        val b1 = buf[1].toInt() and 0xFF
        val version = b0 ushr 6
        if (version != 2) return null
        val padding = (b0 and 0x20) != 0
        val extension = (b0 and 0x10) != 0
        val csrcCount = b0 and 0x0F
        val marker = (b1 and 0x80) != 0
        val pt = b1 and 0x7F
        val seq = ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
        val ts = ((buf[4].toLong() and 0xFF) shl 24) or
            ((buf[5].toLong() and 0xFF) shl 16) or
            ((buf[6].toLong() and 0xFF) shl 8) or
            (buf[7].toLong() and 0xFF)

        var off = 12 + csrcCount * 4
        if (extension) {
            if (off + 4 > len) return null
            val words = ((buf[off + 2].toInt() and 0xFF) shl 8) or (buf[off + 3].toInt() and 0xFF)
            off += 4 + words * 4
        }
        var end = len
        if (padding && end > off) {
            val pad = buf[end - 1].toInt() and 0xFF
            if (pad in 1..(end - off)) end -= pad
        }
        if (off >= end) return null
        return RtpPacket(marker, pt, seq, ts, buf.copyOfRange(off, end))
    }
}

/**
 * RTP 负载 → 完整 H.264 访问单元（Annex-B，带 `00 00 00 01` 起始码）。
 *
 * 三种打包方式都要接：
 *
 * - **单个 NAL**（1–23）：最常见，一包一个 NAL。
 * - **STAP-A**（24）：SPS/PPS 常这样捆在一起发，一包多个 NAL。
 * - **FU-A**（28）：一个 NAL 太大被切开，首包带起始标志、尾包带结束标志。
 *
 * 帧边界只看 RTP 的 marker 位，不看 NAL 类型 —— 有些固件把 I 帧拆成
 * 多个 NAL 再配一个 marker，靠 NAL 判断会多切帧，解码器一多切就花屏。
 */
internal class H264Assembler {

    private val au = java.io.ByteArrayOutputStream(64 * 1024)
    private val fu = java.io.ByteArrayOutputStream(64 * 1024)
    private var fuOpen = false

    /** 丢弃的包数（FU-B / MTAP 这类不支持的打包），诊断用。 */
    var dropped: Int = 0
        private set

    fun reset() {
        au.reset()
        fu.reset()
        fuOpen = false
    }

    /**
     * 喂一个 RTP 负载。
     *
     * @return 该包凑满一个访问单元时返回整帧（Annex-B），否则 null。
     */
    fun feed(payload: ByteArray): ByteArray? {
        if (payload.isEmpty()) return null
        val type = payload[0].toInt() and 0x1F
        when {
            type in 1..23 -> appendNal(payload, 0, payload.size)

            type == 24 -> {
                // STAP-A: [hdr][len16][nal]...
                var i = 1
                while (i + 2 <= payload.size) {
                    val size = ((payload[i].toInt() and 0xFF) shl 8) or
                        (payload[i + 1].toInt() and 0xFF)
                    i += 2
                    if (size <= 0 || i + size > payload.size) break
                    appendNal(payload, i, size)
                    i += size
                }
            }

            type == 28 -> {
                // FU-A: [indicator][fu hdr][data]
                if (payload.size < 3) return null
                val fuh = payload[1].toInt() and 0xFF
                val start = (fuh and 0x80) != 0
                val end = (fuh and 0x40) != 0
                if (start) {
                    fu.reset()
                    fuOpen = true
                    fu.write((payload[0].toInt() and 0xE0) or (fuh and 0x1F))
                }
                if (fuOpen) {
                    fu.write(payload, 2, payload.size - 2)
                    if (end) {
                        val nal = fu.toByteArray()
                        appendNal(nal, 0, nal.size)
                        fu.reset()
                        fuOpen = false
                    }
                }
            }

            else -> dropped++ // 25/26/27 (STAP-B/MTAP) 、29 (FU-B)：这台相机不该出现
        }
        // marker 位在 Rtp 层，调用方决定何时收帧 —— 见 RtspClient
        return null
    }

    /** 有 marker 时收帧。 */
    fun finish(): ByteArray? {
        if (au.size() == 0) return null
        val out = au.toByteArray()
        au.reset()
        return out
    }

    /** 当前是否正在拼一个 FU-A（中断时说明丢包）。 */
    val inFragment: Boolean get() = fuOpen

    private fun appendNal(src: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        au.write(0x00)
        au.write(0x00)
        au.write(0x00)
        au.write(0x01)
        au.write(src, off, len)
    }

    companion object {
        /**
         * 这一帧里有没有 IDR（NAL 5）。
         *
         * 只扫起始码后那个字节，不解包、不建表 —— 每帧都要问一次，
         * 不能为它分配对象。丢帧策略靠它：队列满时关键帧要等，别的直接扔。
         */
        fun hasIdr(annexb: ByteArray): Boolean {
            var i = 0
            val n = annexb.size
            while (i + 4 < n) {
                if (annexb[i] == 0.toByte() && annexb[i + 1] == 0.toByte() &&
                    annexb[i + 2] == 0.toByte() && annexb[i + 3] == 1.toByte()
                ) {
                    if ((annexb[i + 4].toInt() and 0x1F) == 5) return true
                    i += 5
                } else {
                    i++
                }
            }
            return false
        }

        /** Annex-B 里所有 NAL 的类型，用来找 SPS(7)/PPS(8)/IDR(5)。 */
        fun nalTypes(annexb: ByteArray): List<Int> {
            val out = ArrayList<Int>(8)
            var i = 0
            while (i + 3 < annexb.size) {
                if (annexb[i] == 0.toByte() && annexb[i + 1] == 0.toByte() &&
                    annexb[i + 2] == 0.toByte() && annexb[i + 3] == 1.toByte()
                ) {
                    if (i + 4 < annexb.size) out += annexb[i + 4].toInt() and 0x1F
                    i += 4
                } else {
                    i++
                }
            }
            return out
        }

        /** 从 Annex-B 里取出指定类型的 NAL（不含起始码）。 */
        fun extractNal(annexb: ByteArray, type: Int): ByteArray? {
            var i = 0
            while (i + 4 < annexb.size) {
                if (annexb[i] == 0.toByte() && annexb[i + 1] == 0.toByte() &&
                    annexb[i + 2] == 0.toByte() && annexb[i + 3] == 1.toByte()
                ) {
                    val start = i + 4
                    var j = start
                    while (j + 3 < annexb.size) {
                        if (annexb[j] == 0.toByte() && annexb[j + 1] == 0.toByte() &&
                            annexb[j + 2] == 0.toByte() && annexb[j + 3] == 1.toByte()
                        ) break
                        j++
                    }
                    val end = if (j + 3 < annexb.size) j else annexb.size
                    if (start < end && (annexb[start].toInt() and 0x1F) == type) {
                        return annexb.copyOfRange(start, end)
                    }
                    i = j
                } else {
                    i++
                }
            }
            return null
        }
    }
}
