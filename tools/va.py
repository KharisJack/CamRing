#!/usr/bin/env python3
"""DX Ultra 协议自检（全程只读）。Termux / Linux / macOS 通用。

    python3 va.py                # 默认 192.168.1.254
    python3 va.py 192.168.1.254  # 指定地址
    python3 va.py --full         # 额外把 3031 完整响应体打出来（排查标签名用）

只发 3014 / 3031 / 3020 / 9999 四条只读查询，读一个文件的前 64 KB，
看一眼 8192 的响应头。没有任何写、删、格式化命令。
"""
import re
import socket
import sys
import time

ARGS = [a for a in sys.argv[1:] if not a.startswith("--")]
FULL = "--full" in sys.argv
HOST = ARGS[0] if ARGS else "192.168.1.254"
UA = "AOF LiveView"
P80, P82 = 80, 8192


def req(port, path, timeout=2.0, limit=None):
    """一次请求一条 TCP，读完整个响应再关闭（相机不支持 keep-alive）。"""
    s = socket.create_connection((HOST, port), timeout=timeout)
    s.settimeout(timeout)
    s.sendall(("GET %s HTTP/1.1\r\nHost: %s\r\nUser-Agent: %s\r\n"
               "Connection: close\r\n\r\n" % (path, HOST, UA)).encode())
    buf = b""
    while True:
        try:
            d = s.recv(65536)
        except socket.timeout:
            break
        if not d:
            break
        buf += d
        if limit and len(buf) >= limit:
            break
    s.close()
    return buf


def show(tag, path, port=P80, head_only=0):
    t0 = time.time()
    try:
        r = req(port, path)
    except OSError as e:
        print("[FAIL] %-9s %s" % (tag, e))
        return b""
    head, _, body = r.partition(b"\r\n\r\n")
    first = head.split(b"\r\n")[0].decode("latin-1", "replace")
    ms = int((time.time() - t0) * 1000)
    ok = b" 200 " in head
    print("[%s] %-9s %-26s %5dms  %d 字节" % ("OK " if ok else "ERR", tag, first, ms, len(body)))
    snippet = body if not head_only else body[:head_only]
    print("        " + snippet[:400].decode("latin-1", "replace").replace("\r\n", " | "))
    return body


print("== 0. 本机地址（应和相机同网段，192.168.1.33-52）==")
try:
    sk = socket.socket()
    sk.connect((HOST, P80))
    print("    local:", sk.getsockname()[0])
    sk.close()
except OSError as e:
    print("    连不上 80 —— 先确认连的是相机热点:", e)

print("== 1. 握手：3014 ==")
body14 = show("3014", "/?custom=1&cmd=3014")

print("== 2. 目录列表：3031 ==")
lst = show("3031", "/?custom=1&cmd=3031&str=0&offset=0&count=10&order=0")
if FULL:
    print("---- 3031 完整响应体 ----")
    print(lst.decode("latin-1", "replace"))
    print("---- 结束 ----")

print("== 2b. order 方向对照（各取 1 条比 NAME）==")
for o in (0, 1):
    show("3031/order%d" % o,
         "/?custom=1&cmd=3031&str=0&offset=0&count=1&order=%d" % o, head_only=200)

print("== 3. 录像状态：3020 ==")
show("3020", "/?custom=1&cmd=3020")

print("== 4. 未知命令对照：9999（应回 Cmd=9999）==")
show("9999", "/?custom=1&cmd=9999")

print("== 5. 缺 custom=1 的对照（应回目录 HTML）==")
show("no-custom", "/?cmd=3014", head_only=120)

print("== 6. 下载第一个文件的前 64KB ==")
m = re.search(rb"<FPATH>(.*?)</FPATH>", lst, re.S)
if not m:
    print("    列表里没有文件，跳过")
else:
    fpath = m.group(1).decode("latin-1").strip()
    url = "/" + fpath.replace("\\", "/").lstrip("/")
    if url[:3].lower() == "/a:":
        url = url[3:]
    print("    FPATH =", fpath)
    print("    GET   =", url)
    r = req(P80, url, timeout=6.0, limit=65536 + 4096)
    head, _, body = r.partition(b"\r\n\r\n")
    for ln in head.split(b"\r\n"):
        low = ln.lower()
        if low.startswith((b"http/", b"content-type", b"content-length",
                           b"content-range", b"accept-ranges")):
            print("    " + ln.decode("latin-1", "replace"))
    print("    前 8 字节:", body[:8].hex(" "))
    print("    是 JPEG 吗:", body[:2] == b"\xff\xd8")

print("== 7. 预览端口 8192 响应头 ==")
try:
    r = req(P82, "/", timeout=2.0, limit=8192)
    print(r[:600].decode("latin-1", "replace"))
except OSError as e:
    print("    8192 连不上:", e)

print("== 8. 结论速判 ==")
print("    握手成功 :", b"<Function>" in body14 or b"<Function>" in lst)
print("    有文件列表:", b"<File>" in lst or b"<ALLFile>" in lst)
print("    可下载   : 见第 6 项是否 206 + ff d8")
