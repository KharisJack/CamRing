#!/usr/bin/env bash
# DX Ultra 协议自检（全程只读，没有任何写/删/格式化）
# 用法: bash va.sh [192.168.1.254]
HOST="${1:-192.168.1.254}"
UA="AOF LiveView"
C="curl -sS --max-time 2 --no-keepalive -H"

hr() { printf '%s\n' "----------------------------------------"; }

hr; echo "[0] 本机 IP（应是 192.168.1.33-52，不是就先查 DHCP）"
ip -4 addr show 2>/dev/null | grep -E "inet 192\.168\.1\." || ifconfig 2>/dev/null | grep -E "inet .*192\.168\.1\." || echo "!! 没拿到 192.168.1.x（Termux 上可能没 root，看 Wi-Fi 设置里的 IP）"

hr; echo "[1] 握手 GET /?custom=1&cmd=3014"
$C "User-Agent:$UA" -i "http://$HOST/?custom=1&cmd=3014"

hr; echo "[2] 列表 GET /?custom=1&cmd=3031&str=0&offset=0&count=10&order=0"
$C "User-Agent:$UA" -i "http://$HOST/?custom=1&cmd=3031&str=0&offset=0&count=10&order=0"

hr; echo "[3] 录像状态 GET /?custom=1&cmd=3020"
$C "User-Agent:$UA" -i "http://$HOST/?custom=1&cmd=3020"

hr; echo "[4] 未知命令对照 GET /?custom=1&cmd=9999（应回 Cmd=9999）"
$C "User-Agent:$UA" -i "http://$HOST/?custom=1&cmd=9999"

hr; echo "[5] 缺 custom=1 的对照 GET /?cmd=3014（应回目录 HTML，不是 XML）"
$C "User-Agent:$UA" -i "http://$HOST/?cmd=3014"

hr; echo "[6] 预览端口 8192（只读 2 秒看响应头，别接管道）"
$C "User-Agent:$UA" -i --max-time 2 "http://$HOST:8192/" | head -12
