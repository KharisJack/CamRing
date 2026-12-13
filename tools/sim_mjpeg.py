"""逐行镜像 Kotlin 的 readOneJpeg / readBareJpeg，用来定位切帧错位。

Kotlin 侧跑不通时，先在 Python 里把同一份代码跑出同样的失败，再改算法，
比反复 gradle 快得多。改实现时请同步改这里。
"""
import sys

BUF = 16384


class BIS:
    """BufferedInputStream 的等价物：64KB 缓冲 + mark/reset 语义。"""

    def __init__(self, data, buf=64 * 1024):
        self.d = data
        self.p = 0
        self.buf = buf
        self.mark = -1

    def read(self, n=1):
        if self.p >= len(self.d):
            return b''
        r = self.d[self.p:self.p + n]
        self.p += len(r)
        return r

    def do_mark(self, limit):
        self.mark = self.p
        return True

    def reset(self):
        assert self.p - self.mark <= self.buf, 'Resetting to invalid mark'
        self.p = self.mark


def read_line(inp):
    sb = bytearray()
    while True:
        b = inp.read(1)
        if not b:
            return None if not sb else sb.decode('latin-1')
        if b[0] == 0x0A:
            return sb.decode('latin-1').rstrip('\r')
        if len(sb) > 512:
            return sb.decode('latin-1')
        sb.append(b[0])


def read_bare(inp, trace):
    out = bytearray()
    prev = inp.read(1)
    if not prev:
        return None
    prev = prev[0]
    while True:
        b = inp.read(1)
        if not b:
            return None
        b = b[0]
        if prev == 0xFF and b == 0xD8:
            break
        prev = b
    out += b'\xff\xd8'
    trace.append('SOI@%d' % inp.p)

    def copy(n):
        while n > 0:
            k = inp.read(min(n, BUF))
            if not k:
                return False
            out.extend(k)
            n -= len(k)
        return True

    def entropy():
        carry = -1
        while True:
            bs = inp.read(BUF)
            if not bs:
                return False
            n = len(bs)
            if carry == 0xFF and bs[0] == 0xD9:
                out.extend(b'\xff\xd9')
                return True
            cut = -1
            for i in range(n - 1):
                if bs[i] == 0xFF and bs[i + 1] == 0xD9:
                    cut = i
                    break
            if cut >= 0:
                out.extend(bs[:cut + 2])
                return True
            out.extend(bs)
            carry = bs[n - 1]

    g = 0
    while g < 4096:
        g += 1
        m = inp.read(1)
        if not m:
            return None
        m = m[0]
        if m != 0xFF:
            out.append(m)
            continue
        while m == 0xFF:
            m = inp.read(1)
            if not m:
                return None
            m = m[0]
        out += bytes([0xFF, m])
        if m == 0xD9:
            trace.append('EOI(noSOS)@%d' % inp.p)
            return bytes(out)
        if m == 0xD8 or m == 0x01 or 0xD0 <= m <= 0xD7:
            pass
        else:
            h = inp.read(1)
            l = inp.read(1)
            if not h or not l:
                return None
            seg = (h[0] << 8) | l[0]
            if seg < 2:
                return None
            out += h + l
            if not copy(seg - 2):
                return None
            if m == 0xDA:
                if not entropy():
                    return None
                trace.append('EOI(sos)@%d' % inp.p)
                return bytes(out)
        if len(out) > 8 * 1024 * 1024:
            return None
    trace.append('GUARD')
    return None


def read_one(inp, trace):
    ln = -1
    lines = 0
    while lines < 64:
        lines += 1
        try:
            inp.do_mark(512)
        except Exception:
            return read_bare(inp, trace)
        a = inp.read(1)
        if not a:
            return None
        if a[0] == 0xFF:
            b = inp.read(1)
            if b and b[0] == 0xD8:
                inp.reset()
                trace.append('fast->bare')
                return read_bare(inp, trace)
        inp.reset()
        line = read_line(inp)
        if line is None:
            return None
        if not line.endswith('\r\n'):
            # KOTLIN: 非 header 行 -> 退回裸流
            trace.append('junk line %r' % line[:12])
            return read_bare(inp, trace)
        if line.lower().startswith('content-length:'):
            try:
                ln = int(line.split(':', 1)[1].strip())
            except ValueError:
                ln = -1
            hl = 0
            while hl < 32:
                hl += 1
                h = read_line(inp)
                if h is None:
                    return None
                if h == '':
                    break
            break
    if 1 <= ln <= 8 * 1024 * 1024:
        data = inp.read(ln)
        return data if len(data) == ln else None
    return read_bare(inp, trace)


def run(data, count, label):
    inp = BIS(data)
    for i in range(count):
        tr = []
        r = read_one(inp, tr)
        print('%-28s %d -> %s  pos=%d  %s' % (
            label, i, 'None' if r is None else len(r), inp.p, ' '.join(tr)))


if __name__ == '__main__':
    jpg = open(sys.argv[1], 'rb').read()
    head = ('\r\n--arflebarfle\r\nContent-Type: image/jpeg\r\n'
            'Content-Length: %d\r\n\r\n' % len(jpg)).encode()
    run(jpg * 3, 4, 'bare x3')
    run(head + jpg + head + jpg, 3, 'multipart x2')
    run(jpg + b'\r\n' + jpg, 3, 'crlf gap')
