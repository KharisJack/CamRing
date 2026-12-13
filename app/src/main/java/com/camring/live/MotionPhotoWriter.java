package com.camring.live;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;

/**
 * Motion Photo（安卓实况照片）流式合成器。
 *
 * <p>算法完全对齐原 App 的 MDC_LivePhotoUtils：
 * <ol>
 *   <li>主图 JPG 与视频 MP4 是相机侧的两个独立文件，靠 livePhoto 标记关联；</li>
 *   <li>把 MP4 字节原样追加到主图 JPEG 的 EOI 之后；</li>
 *   <li>在主图的 APP1 段写入 XMP，同时带 Google v1（GCamera）与 v2（Camera/Container）两套字段；</li>
 *   <li>{@code MicroVideoOffset} 必须等于「含 XMP 的主图总长度 + padding」，
 *       而 XMP 里这个数字的位数变化又会影响 APP1 长度，所以要迭代收敛；</li>
 *   <li>{@code PresentationTimestampUs} 默认取视频时长的一半。</li>
 * </ol>
 *
 * <p>手表适配要点：全程流式读写，缓冲区固定 64KB，内存占用与文件大小无关；
 * 4K 视频也不会 OOM。合成只是字节搬运，不解码不重编码，CPU 开销极低。
 */
public final class MotionPhotoWriter {

    private static final String TAG = "MotionPhotoWriter";

    /** XMP 扩展头，必须紧跟在 APP1 长度字段之后。 */
    private static final String XAP_HEADER = "http://ns.adobe.com/xap/1.0/\0";

    /** 主图与视频之间的填充，给部分图床/相册留出解析余量。 */
    private static final int PADDING = 0;

    /** 迭代收敛最大次数，实际 2~3 次即可稳定。 */
    private static final int MAX_ITER = 8;

    /**
     * 合成结果。
     */
    public static final class Result {
        public final boolean ok;
        public final String message;
        /** 生成文件的总字节数。 */
        public final long size;
        /** 写入 XMP 的 MicroVideoOffset。 */
        public final long offset;
        /** PresentationTimestampUs。 */
        public final long ptsUs;

        Result(boolean ok, String message, long size, long offset, long ptsUs) {
            this.ok = ok;
            this.message = message;
            this.size = size;
            this.offset = offset;
            this.ptsUs = ptsUs;
        }
    }

    /**
     * 把主图与视频合成为一张 Motion Photo。
     *
     * @param jpeg  主图 JPEG
     * @param mp4   视频 MP4（相机 Live 的视频轨）
     * @param out   输出文件
     * @param padding 主图与视频之间的填充字节数，传 0 用默认值
     * @return 合成结果
     */
    public static Result compose(File jpeg, File mp4, File out, int padding) {
        if (jpeg == null || mp4 == null || out == null) {
            return new Result(false, "参数为空", 0, 0, 0);
        }
        if (!jpeg.exists() || !mp4.exists()) {
            return new Result(false, "源文件不存在", 0, 0, 0);
        }
        long videoLen = mp4.length();
        if (videoLen <= 0) {
            return new Result(false, "视频为空", 0, 0, 0);
        }

        // 视频时长：读 MP4 的 mvhd box，失败就退化成 0（仍可合成，只是关键帧时间点不准）
        long durationUs = Mp4DurationReader.readDurationUs(mp4);
        long ptsUs = durationUs > 0 ? durationUs / 2 : 0;

        FileOutputStream os = null;
        try {
            // 迭代求出稳定的 offset：XMP 中数字的位数会影响 APP1 长度，进而影响 offset
            long offset = 0;
            byte[] app1 = null;
            long headLen = 0;
            for (int i = 0; i < MAX_ITER; i++) {
                String xmp = buildXmp(ptsUs, offset, videoLen);
                app1 = buildApp1(xmp);
                headLen = jpegOutputLength(jpeg, app1) + padding;
                long next = headLen;
                if (next == offset) {
                    break;
                }
                offset = next;
            }

            String finalXmp = buildXmp(ptsUs, offset, videoLen);
            byte[] finalApp1 = buildApp1(finalXmp);
            if (finalApp1.length != app1.length) {
                // 极端情况：位数变化导致长度又变了，用最后一次的值再算一遍
                offset = jpegOutputLength(jpeg, finalApp1) + padding;
                finalXmp = buildXmp(ptsUs, offset, videoLen);
                finalApp1 = buildApp1(finalXmp);
            }

            File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
            os = new FileOutputStream(tmp, false);
            long written = writeJpegWithXmp(jpeg, finalApp1, os);

            // 填充
            for (int i = 0; i < padding; i++) {
                os.write(0);
                written++;
            }

            // 追加视频
            written += copyFile(mp4, os);
            os.flush();
            try {
                os.getFD().sync();
            } catch (Exception ignored) {
                // 部分设备不支持 sync，忽略
            }
            os.close();
            os = null;

            if (!tmp.renameTo(out)) {
                // rename 失败（跨分区等）就手动搬一次
                copyFileToFile(tmp, out);
                tmp.delete();
            }

            Log.i(TAG, "合成完成: offset=" + offset + " pts=" + ptsUs + " size=" + written);
            return new Result(true, "OK", written, offset, ptsUs);

        } catch (IOException e) {
            Log.e(TAG, "合成失败", e);
            return new Result(false, "IO 失败: " + e.getMessage(), 0, 0, 0);
        } catch (Throwable t) {
            Log.e(TAG, "合成失败", t);
            return new Result(false, String.valueOf(t.getMessage()), 0, 0, 0);
        } finally {
            closeQuietly(os);
        }
    }

    /** 默认 padding 的便捷重载。 */
    public static Result compose(File jpeg, File mp4, File out) {
        return compose(jpeg, mp4, out, PADDING);
    }

    /**
     * 构造 XMP 载荷。同时写 v1 与 v2 两套字段，覆盖安卓各厂商相册。
     */
    private static String buildXmp(long ptsUs, long offset, long videoLen) {
        // 注意：GCamera:MicroVideoOffset 是 v1 字段，小米/华为/OPPO 等多数相册依赖它；
        // Camera:MotionPhoto + Container:Directory 是 v2 字段，Google 相册依赖它。
        return "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Adobe XMP Core 5.1.2\">\n"
                + " <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n"
                + "  <rdf:Description rdf:about=\"\"\n"
                + "    xmlns:GCamera=\"http://ns.google.com/photos/1.0/camera/\"\n"
                + "    xmlns:Camera=\"http://ns.google.com/photos/1.0/camera/\"\n"
                + "    xmlns:Container=\"http://ns.google.com/photos/1.0/container/\"\n"
                + "    xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\"\n"
                + "    GCamera:MicroVideo=\"1\"\n"
                + "    GCamera:MicroVideoVersion=\"1\"\n"
                + "    GCamera:MicroVideoOffset=\"" + offset + "\"\n"
                + "    GCamera:MicroVideoPresentationTimestampUs=\"" + ptsUs + "\"\n"
                + "    Camera:MotionPhoto=\"1\"\n"
                + "    Camera:MotionPhotoVersion=\"1\"\n"
                + "    Camera:MotionPhotoPresentationTimestampUs=\"" + ptsUs + "\">\n"
                + "   <Container:Directory>\n"
                + "    <rdf:Seq>\n"
                + "     <rdf:ListItem rdf:parseType=\"Resource\">\n"
                + "      <Container:Item Item:Mime=\"image/jpeg\" Item:Semantic=\"Primary\"/>\n"
                + "     </rdf:ListItem>\n"
                + "     <rdf:ListItem rdf:parseType=\"Resource\">\n"
                + "      <Container:Item Item:Mime=\"video/mp4\" Item:Semantic=\"MotionPhoto\""
                + " Item:Length=\"" + videoLen + "\"/>\n"
                + "     </rdf:ListItem>\n"
                + "    </rdf:Seq>\n"
                + "   </Container:Directory>\n"
                + "  </rdf:Description>\n"
                + " </rdf:RDF>\n"
                + "</x:xmpmeta>";
    }

    /** 把 XMP 包成 JPEG 的 APP1 段。 */
    private static byte[] buildApp1(String xmp) {
        byte[] payload = xmp.getBytes(Charset.forName("UTF-8"));
        byte[] header = XAP_HEADER.getBytes(Charset.forName("US-ASCII"));
        int bodyLen = header.length + payload.length;
        int segLen = bodyLen + 2; // APP1 长度字段含自身 2 字节
        if (segLen > 0xFFFF) {
            throw new IllegalStateException("XMP 过大: " + segLen);
        }
        byte[] out = new byte[4 + bodyLen];
        out[0] = (byte) 0xFF;
        out[1] = (byte) 0xE1;
        out[2] = (byte) ((segLen >> 8) & 0xFF);
        out[3] = (byte) (segLen & 0xFF);
        System.arraycopy(header, 0, out, 4, header.length);
        System.arraycopy(payload, 0, out, 4 + header.length, payload.length);
        return out;
    }

    /**
     * 计算「写入新 APP1 后」的 JPEG 输出长度（不含 padding）。
     * 已经存在的 XMP APP1 段会被替换掉，所以不能直接拿原文件大小。
     */
    private static long jpegOutputLength(File jpeg, byte[] newApp1) throws IOException {
        InputStream in = null;
        try {
            in = new BufferedInputStream(new FileInputStream(jpeg), 8192);
            long total = 0;
            int oldXmpBytes = 0;
            boolean first = true;

            while (true) {
                int b0 = in.read();
                if (b0 < 0) {
                    break;
                }
                if (b0 != 0xFF) {
                    total++;
                    continue;
                }
                int marker = in.read();
                if (marker < 0) {
                    total++;
                    break;
                }
                if (marker == 0xD8) {           // SOI
                    total += 2;
                    first = false;
                    continue;
                }
                if (marker == 0xD9) {           // EOI
                    total += 2;
                    break;
                }
                if (marker == 0xDA) {           // SOS：后面全是熵编码数据，直接算剩余
                    total += 2;
                    long rest = skipAll(in);
                    total += rest;
                    break;
                }
                if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                    total += 2;                 // 无长度字段的标记
                    continue;
                }
                int hi = in.read();
                int lo = in.read();
                if (hi < 0 || lo < 0) {
                    total += 2;
                    break;
                }
                int segLen = ((hi & 0xFF) << 8) | (lo & 0xFF);
                int bodyLen = segLen - 2;
                // 一个段的完整长度 = marker(2) + length 字段(2) + bodyLen。
                // 这里必须把 length 字段的 2 字节算进去，否则算出的 offset 会偏小，
                // 导致 MicroVideoOffset 与实际视频起始位置对不上。
                total += 4;

                boolean isXmp = false;
                if (marker == 0xE1 && bodyLen >= XAP_HEADER.length()) {
                    byte[] head = new byte[XAP_HEADER.length()];
                    int read = 0;
                    while (read < head.length) {
                        int n = in.read(head, read, head.length - read);
                        if (n < 0) {
                            break;
                        }
                        read += n;
                    }
                    isXmp = XAP_HEADER.equals(new String(head, Charset.forName("US-ASCII")));
                    // 已读入的 head 计入剩余待跳过的字节
                    bodyLen -= read;
                    if (isXmp) {
                        oldXmpBytes = 2 + segLen;
                    }
                }
                total += bodyLen;
                long skipped = skip(in, bodyLen);
                if (skipped < bodyLen) {
                    break;
                }
            }
            // 新 APP1 插在 SOI 之后：原文件 - 旧 XMP 段 + 新 APP1 段
            long result = total - oldXmpBytes + newApp1.length;
            return result;
        } finally {
            closeQuietly(in);
        }
    }

    /**
     * 流式写出 JPEG：SOI + 新 APP1 + 其余段（跳过旧 XMP）+ 尾部数据。
     *
     * @return 写出的字节数
     */
    private static long writeJpegWithXmp(File jpeg, byte[] newApp1, OutputStream out)
            throws IOException {
        InputStream in = null;
        long written = 0;
        try {
            in = new BufferedInputStream(new FileInputStream(jpeg), 8192);

            int b0 = in.read();
            int b1 = in.read();
            if (b0 != 0xFF || b1 != 0xD8) {
                throw new IOException("不是合法 JPEG（缺少 SOI）");
            }
            out.write(0xFF);
            out.write(0xD8);
            written += 2;

            out.write(newApp1);
            written += newApp1.length;

            while (true) {
                int m0 = in.read();
                if (m0 < 0) {
                    break;
                }
                if (m0 != 0xFF) {
                    out.write(m0);
                    written++;
                    continue;
                }
                int marker = in.read();
                if (marker < 0) {
                    out.write(m0);
                    written++;
                    break;
                }
                if (marker == 0xD8) {
                    out.write(0xFF);
                    out.write(marker);
                    written += 2;
                    continue;
                }
                if (marker == 0xD9) {          // EOI
                    out.write(0xFF);
                    out.write(marker);
                    written += 2;
                    break;
                }
                if (marker == 0xDA) {          // SOS：其后原样搬运到 EOI
                    out.write(0xFF);
                    out.write(marker);
                    written += 2;
                    written += copyRest(in, out);
                    break;
                }
                if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                    out.write(0xFF);
                    out.write(marker);
                    written += 2;
                    continue;
                }
                int hi = in.read();
                int lo = in.read();
                if (hi < 0 || lo < 0) {
                    break;
                }
                int segLen = ((hi & 0xFF) << 8) | (lo & 0xFF);
                int bodyLen = segLen - 2;

                boolean isXmp = false;
                byte[] head = null;
                if (marker == 0xE1 && bodyLen >= XAP_HEADER.length()) {
                    head = new byte[XAP_HEADER.length()];
                    int read = 0;
                    while (read < head.length) {
                        int n = in.read(head, read, head.length - read);
                        if (n < 0) {
                            break;
                        }
                        read += n;
                    }
                    isXmp = XAP_HEADER.equals(new String(head, Charset.forName("US-ASCII")));
                    if (isXmp) {
                        // 丢弃旧 XMP 段剩余部分
                        skip(in, bodyLen - read);
                        continue;
                    }
                }
                out.write(0xFF);
                out.write(marker);
                out.write(hi);
                out.write(lo);
                written += 4;
                if (head != null) {
                    out.write(head, 0, head.length);
                    written += head.length;
                    bodyLen -= head.length;
                }
                written += copy(in, out, bodyLen);
            }
            return written;
        } finally {
            closeQuietly(in);
        }
    }

    // ------------------------------------------------------------------
    // 流工具
    // ------------------------------------------------------------------

    private static long copy(InputStream in, OutputStream out, int len) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        int remain = len;
        while (remain > 0) {
            int n = in.read(buf, 0, Math.min(remain, buf.length));
            if (n <= 0) {
                break;
            }
            out.write(buf, 0, n);
            total += n;
            remain -= n;
        }
        return total;
    }

    private static long copyRest(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        while (true) {
            int n = in.read(buf);
            if (n <= 0) {
                break;
            }
            out.write(buf, 0, n);
            total += n;
        }
        return total;
    }

    private static long skip(InputStream in, long len) throws IOException {
        long total = 0;
        while (total < len) {
            long n = in.skip(len - total);
            if (n <= 0) {
                int b = in.read();
                if (b < 0) {
                    break;
                }
                total += 1;
            } else {
                total += n;
            }
        }
        return total;
    }

    private static long skipAll(InputStream in) throws IOException {
        long total = 0;
        byte[] buf = new byte[8192];
        while (true) {
            int n = in.read(buf);
            if (n <= 0) {
                break;
            }
            total += n;
        }
        return total;
    }

    private static long copyFile(File src, OutputStream out) throws IOException {
        InputStream in = null;
        try {
            in = new BufferedInputStream(new FileInputStream(src), 64 * 1024);
            return copyRest(in, out);
        } finally {
            closeQuietly(in);
        }
    }

    private static void copyFileToFile(File src, File dst) throws IOException {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new BufferedInputStream(new FileInputStream(src), 64 * 1024);
            out = new FileOutputStream(dst, false);
            copyRest(in, out);
            out.flush();
        } finally {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) {
            return;
        }
        try {
            c.close();
        } catch (Throwable ignored) {
            // ignore
        }
    }
}
