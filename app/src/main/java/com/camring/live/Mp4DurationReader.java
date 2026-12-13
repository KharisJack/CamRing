package com.camring.live;

import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * 只读 MP4 的 mvhd box 取时长（微秒），不依赖 MediaMetadataRetriever。
 *
 * <p>为什么自己解析：国产手表的魔改系统经常裁剪 MediaMetadataRetriever，
 * 或者缺少对应解码器，导致它抛异常/返回 0。mvhd 是 ISO BMFF 的标准 box，
 * 直接按字节读最稳，成本也极低（只往前扫几个 box）。
 *
 * <p>读取逻辑：mvhd 的 version 决定字段宽度——
 * version 0 用 32 位 timescale + 32 位 duration，version 1 用 32 位 timescale + 64 位 duration。
 */
public final class Mp4DurationReader {

    private static final String TAG = "Mp4DurationReader";

    private Mp4DurationReader() {
    }

    /**
     * @return 时长（微秒）；解析失败返回 -1
     */
    public static long readDurationUs(File mp4) {
        if (mp4 == null || !mp4.exists()) {
            return -1;
        }
        InputStream in = null;
        try {
            in = new FileInputStream(mp4);
            return readDurationUs(in);
        } catch (IOException e) {
            Log.w(TAG, "读取 mvhd 失败: " + e.getMessage());
            return -1;
        } finally {
            closeQuietly(in);
        }
    }

    /**
     * 从流中解析。只顺序读取，不要求流可回退。
     * 扫描深度限制在前 2MB 内，避免大文件上无谓 IO。
     */
    public static long readDurationUs(InputStream in) throws IOException {
        byte[] hdr = new byte[8];
        long scanned = 0;
        final long limit = 2L * 1024 * 1024;

        while (scanned < limit) {
            int n = readFully(in, hdr, 0, 8);
            if (n < 8) {
                return -1;
            }
            long size = readU32(hdr, 0);
            String type = new String(hdr, 4, 4, "US-ASCII");
            int headerSize = 8;

            // size==1 表示后面有 64 位 largesize
            if (size == 1) {
                byte[] big = new byte[8];
                if (readFully(in, big, 0, 8) < 8) {
                    return -1;
                }
                size = readU64(big);
                headerSize = 16;
            } else if (size == 0) {
                // size==0 表示延伸到文件尾，无法安全跳过
                return -1;
            }

            if ("moov".equals(type)) {
                // moov 是容器，不能整块跳过，需要进里面找 mvhd
                return findMvhdInMoov(in, size - headerSize);
            }

            long skipBytes = size - headerSize;
            if (skipBytes < 0) {
                return -1;
            }
            long skipped = skip(in, skipBytes);
            if (skipped < skipBytes) {
                return -1;
            }
            scanned += size;
        }
        return -1;
    }

    /** 在 moov 内部按递归结构找 mvhd（mvhd 是 moov 的直接子 box）。 */
    private static long findMvhdInMoov(InputStream in, long remain) throws IOException {
        long consumed = 0;
        byte[] hdr = new byte[8];

        while (consumed < remain) {
            int n = readFully(in, hdr, 0, 8);
            if (n < 8) {
                return -1;
            }
            long size = readU32(hdr, 0);
            String type = new String(hdr, 4, 4, "US-ASCII");
            int headerSize = 8;

            if (size == 1) {
                byte[] big = new byte[8];
                if (readFully(in, big, 0, 8) < 8) {
                    return -1;
                }
                size = readU64(big);
                headerSize = 16;
            } else if (size == 0) {
                return -1;
            }

            if ("mvhd".equals(type)) {
                return parseMvhd(in, size - headerSize);
            }

            long skipBytes = size - headerSize;
            if (skipBytes < 0 || skipBytes > remain - consumed) {
                return -1;
            }
            long skipped = skip(in, skipBytes);
            if (skipped < skipBytes) {
                return -1;
            }
            consumed += size;
        }
        return -1;
    }

    /** mvhd 结构：[version(1) flags(3)] creation(4/8) modification(4/8) timescale(4) duration(4/8) */
    private static long parseMvhd(InputStream in, long bodyLen) throws IOException {
        if (bodyLen < 4) {
            return -1;
        }
        byte[] head = new byte[4];
        if (readFully(in, head, 0, 4) < 4) {
            return -1;
        }
        int version = head[0] & 0xFF;
        long consumed = 4;

        int timeFieldSize = (version == 1) ? 8 : 4;
        // 跳过 creation_time 与 modification_time
        long skipBytes = (long) timeFieldSize * 2;
        if (skip(in, skipBytes) < skipBytes) {
            return -1;
        }
        consumed += skipBytes;

        byte[] ts = new byte[4];
        if (readFully(in, ts, 0, 4) < 4) {
            return -1;
        }
        long timescale = readU32(ts, 0);
        consumed += 4;

        byte[] dur = new byte[timeFieldSize];
        if (readFully(in, dur, 0, timeFieldSize) < timeFieldSize) {
            return -1;
        }
        long duration = (version == 1) ? readU64(dur) : readU32(dur, 0);
        consumed += timeFieldSize;

        // 跳过 mvhd 剩余部分，保持流位置正确（本方法返回后流即作废，故仅尽力而为）
        long rest = bodyLen - consumed;
        if (rest > 0) {
            skip(in, rest);
        }

        if (timescale <= 0) {
            return -1;
        }
        // duration / timescale = 秒；转微秒
        return (long) ((double) duration / (double) timescale * 1_000_000.0);
    }

    // ------------------------------------------------------------------

    private static int readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(b, off + total, len - total);
            if (n < 0) {
                break;
            }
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

    private static long readU32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24)
                | ((long) (b[off + 1] & 0xFF) << 16)
                | ((long) (b[off + 2] & 0xFF) << 8)
                | (long) (b[off + 3] & 0xFF);
    }

    private static long readU64(byte[] b) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v = (v << 8) | (b[i] & 0xFFL);
        }
        return v;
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
