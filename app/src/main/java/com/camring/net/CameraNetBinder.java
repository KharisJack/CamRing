package com.camring.net;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;

/**
 * 相机热点的网络句柄管理：**先探测、再绑定**。
 *
 * <h3>为什么这一版推倒重写</h3>
 *
 * 真机上 `wifi=192.168.1.254 · bind=fail · sdkNet=1 · sync=10700` 这组数字说明：
 * 网络找到了、SDK 也拿到了 Network 句柄，唯独 `bindProcessToNetwork` 返回 false，
 * 随后 native 侧连不上相机（10700 = LINK_ERR_NOT_CONNECT）。
 *
 * 上一版的问题在于**它只有一个动作**：从 `getAllNetworks()` 里取第一个 Wi-Fi 就去绑，
 * 绑失败也照样往下走，而且失败原因（false / 抛异常 / 绑错了网络）全都糊成一句 "fail"。
 * 现在的顺序是：
 *
 * ```
 * 1. 枚举全部 Wi-Fi 网络
 * 2. 逐个用「单 socket 绑定」去打相机端口（8192 / 80）——这一步不动进程状态，纯探测
 * 3. 挑那个真的能通的网络，再 bindProcessToNetwork
 * 4. 绑完读回 NetworkUtils.getBoundNetworkForProcess() 校验，而不是只信返回值
 * ```
 *
 * 第 2 步是关键：`Network.bindSocket()` 和 `bindProcessToNetwork()` 走的是不同的内核路径，
 * 前者只改一个 fd 的 fwmark，后者改进程级的 netid。相机端口能用前者打通、后者却返回 false，
 * 说明系统只是禁了「进程级改默认出口」，而 native SDK 自己的 socket 是逐个绑的
 * （{@code Link.postSocketFdFromNative}），照样能通。
 *
 * <h3>为什么不用 VpnService</h3>
 *
 * 国产手表多无 VPN 授权弹窗，{@code VpnService.prepare()} 直接返回 null，一走就必挂。
 */
public final class CameraNetBinder {

    private static final String TAG = "CameraNetBinder";

    /** 相机 HTTP 服务常见端口。杰理方案两个都用过：8192 是文件服务，8080 是老固件。 */
    private static final int[] CAM_PORTS = {8192, 80, 8080};

    private final Context mAppContext;
    private final ConnectivityManager mCm;
    private final WifiManager mWm;

    private Network mCameraNetwork;
    private volatile boolean mBound;

    private WifiManager.MulticastLock mMulticast;
    private WifiManager.WifiLock mWifiLock;

    public CameraNetBinder(Context context) {
        mAppContext = context.getApplicationContext();
        mCm = (ConnectivityManager) mAppContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        mWm = (WifiManager) mAppContext.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
    }

    // ------------------------------------------------------------------
    // 网络枚举
    // ------------------------------------------------------------------

    /** 当前所有 Wi-Fi 网络。空的 Wi-Fi 列表 = 没连热点。 */
    public List<Network> wifiNetworks() {
        List<Network> out = new ArrayList<>();
        if (mCm == null) {
            return out;
        }
        try {
            Network[] all = mCm.getAllNetworks();
            if (all == null) {
                return out;
            }
            for (Network n : all) {
                NetworkCapabilities caps = mCm.getNetworkCapabilities(n);
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    out.add(n);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "枚举网络失败: " + t);
        }
        return out;
    }

    public Network cameraNetwork() {
        return mCameraNetwork;
    }

    public void setCameraNetwork(Network n) {
        mCameraNetwork = n;
    }

    /** `Network.netId`（私有字段）。拿不到返回 -1，仅用于诊断与校验。 */
    public int netId(Network n) {
        if (n == null) {
            return -1;
        }
        try {
            Field f = Network.class.getDeclaredField("netId");
            f.setAccessible(true);
            return f.getInt(n);
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 本进程当前真正绑在哪个 netId 上（`NetworkUtils.getBoundNetworkForProcess()`）。
     *
     * <p>这是**验证**而不是设置：`bindProcessToNetwork` 的返回值在部分 ROM 上不可信
     * （返回 false 但其实已经绑上，或反之），读回内核态才是准的。
     */
    public int boundNetId() {
        try {
            Method m = Class.forName("android.net.NetworkUtils").getMethod("getBoundNetworkForProcess");
            Object v = m.invoke(null);
            return v instanceof Integer ? (Integer) v : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    // ------------------------------------------------------------------
    // 绑定
    // ------------------------------------------------------------------

    /**
     * 把进程默认出口钉到指定网络。
     *
     * @return 诊断串：`ok` / `false` / `ok!`（返回 false 但内核已绑）/ `E:异常类名`
     */
    public String bindTo(Network n) {
        if (mCm == null || n == null) {
            return "null";
        }
        int want = netId(n);
        try {
            boolean ok = mCm.bindProcessToNetwork(n);
            int got = boundNetId();
            boolean really = got == want;
            mBound = ok || really;
            if (mBound) {
                mCameraNetwork = n;
            }
            String s = ok ? "ok" : (really ? "ok!" : "false");
            Log.i(TAG, "bind " + n + " -> " + s + " (want=" + want + ", got=" + got + ")");
            return s;
        } catch (Throwable t) {
            Log.w(TAG, "bindProcessToNetwork 抛异常: " + t);
            return "E:" + t.getClass().getSimpleName();
        }
    }

    public boolean isBound() {
        return mBound;
    }

    /** 解除进程级绑定（退出相机会话时用，否则整个 App 的联网都走这个无外网热点）。 */
    public void unbindProcess() {
        if (mCm == null) {
            return;
        }
        try {
            mCm.bindProcessToNetwork(null);
        } catch (Throwable t) {
            Log.w(TAG, "解除绑定失败: " + t.getMessage());
        }
        mBound = false;
    }

    // ------------------------------------------------------------------
    // 探测
    // ------------------------------------------------------------------

    /**
     * 用「单 socket 绑定」的方式试一次 TCP 连接，**不改进程默认网络**。
     *
     * @return `ok` / `to`（超时）/ `ref`（拒绝）/ `den`（被系统拒绝联网）/ `er`
     */
    public String probeTcp(Network n, String host, int port, int timeoutMs) {
        Socket s = new Socket();
        try {
            if (n != null) {
                n.bindSocket(s);
            }
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return "ok";
        } catch (SocketTimeoutException e) {
            return "to";
        } catch (ConnectException e) {
            // ECONNREFUSED：端口没开，但主机是活的 —— 这已经是好消息
            return "ref";
        } catch (SecurityException e) {
            return "den";
        } catch (Throwable t) {
            return token(t);
        } finally {
            closeQuietly(s);
        }
    }

    /** 逐个端口打一遍，返回第一个非超时的结果（端口不通也算信息）。 */
    public String[] probeCamera(Network n, String host) {
        String[] out = new String[CAM_PORTS.length];
        for (int i = 0; i < CAM_PORTS.length; i++) {
            out[i] = probeTcp(n, host, CAM_PORTS[i], 450);
            if ("ok".equals(out[i])) {
                // 通了就不必再试后面的端口，把剩下的标成 "-"
                for (int j = i + 1; j < out.length; j++) {
                    out[j] = "-";
                }
                break;
            }
        }
        return out;
    }

    /**
     * 直接发一条 HTTP/1.0 GET，取回状态码。
     *
     * <p>这一步是「相机到底活没活」的最终判据：能返回 200/302，说明网络路径、
     * 相机 HTTP 服务、绑定三件事全对，剩下的问题一定在 SDK 握手层。
     *
     * @return 三位状态码，或 `to` / `ref` / `den` / `er`
     */
    public String httpCode(Network n, String host, int port, String path) {
        Socket s = new Socket();
        try {
            if (n != null) {
                n.bindSocket(s);
            }
            s.connect(new InetSocketAddress(host, port), 900);
            s.setSoTimeout(1200);
            OutputStream os = s.getOutputStream();
            String req = "GET " + path + " HTTP/1.0\r\nHost: " + host
                    + "\r\nUser-Agent: CamRing\r\nConnection: close\r\n\r\n";
            os.write(req.getBytes("US-ASCII"));
            os.flush();
            InputStream in = s.getInputStream();
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\n') {
                    break;
                }
                if (sb.length() < 64) {
                    sb.append((char) c);
                }
            }
            // "HTTP/1.0 200 OK"
            String line = sb.toString().trim();
            int sp = line.indexOf(' ');
            if (sp > 0 && line.length() >= sp + 4) {
                return line.substring(sp + 1, sp + 4).trim();
            }
            return line.isEmpty() ? "empty" : "?";
        } catch (SocketTimeoutException e) {
            return "to";
        } catch (ConnectException e) {
            return "ref";
        } catch (Throwable t) {
            return token(t);
        } finally {
            closeQuietly(s);
        }
    }

    private static String token(Throwable t) {
        String m = t.getMessage() == null ? "" : t.getMessage().toLowerCase();
        if (m.contains("eperm") || m.contains("eacces") || m.contains("permission denied")) {
            return "den";
        }
        if (t instanceof SecurityException) {
            return "den";
        }
        return "er";
    }

    private static void closeQuietly(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {
                // ignore
            }
        }
    }

    // ------------------------------------------------------------------
    // 地址信息（诊断用）
    // ------------------------------------------------------------------

    private DhcpInfo dhcp() {
        try {
            return mWm == null ? null : mWm.getDhcpInfo();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String ip(int v) {
        if (v == 0) {
            return null;
        }
        return (v & 0xff) + "." + ((v >> 8) & 0xff) + "." + ((v >> 16) & 0xff) + "." + ((v >> 24) & 0xff);
    }

    /** 网关（相机热点的 DHCP 网关）。 */
    public String gatewayText() {
        DhcpInfo d = dhcp();
        return d == null ? null : ip(d.gateway);
    }

    /**
     * DHCP 服务器地址 —— **这才是相机自己的 IP**。
     *
     * <p>native 侧就是通过 {@code Link.getDHCPServerIP()} 取这个值去连的
     * （so 里能找到该字符串），所以诊断和 HTTP 兜底都必须用它，
     * 不能写死 192.168.1.1。
     */
    public String serverText() {
        DhcpInfo d = dhcp();
        return d == null ? null : ip(d.serverAddress);
    }

    /** 本机在 Wi-Fi 上的 IP。 */
    public String localIpText() {
        DhcpInfo d = dhcp();
        return d == null ? null : ip(d.ipAddress);
    }

    /** SSID。无定位权限时系统会返回 `<unknown ssid>`，此时返回 null。 */
    public String ssidText() {
        try {
            if (mWm == null) {
                return null;
            }
            String s = mWm.getConnectionInfo().getSSID();
            if (s == null || s.isEmpty() || s.startsWith("<")) {
                return null;
            }
            if (s.length() > 1 && s.startsWith("\"") && s.endsWith("\"")) {
                s = s.substring(1, s.length() - 1);
            }
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 保活
    // ------------------------------------------------------------------

    /**
     * 传输期间抓住 Wi-Fi 与组播锁。
     *
     * <p>组播锁不是可有可无的：相机是靠 UDP 广播应答来「发现自己」的，而 Wi-Fi 驱动
     * 默认会丢弃收到的广播/组播帧，不持锁时 native 的发现包可能永远收不到回应。
     */
    public void acquireLocks() {
        try {
            if (mMulticast == null && mWm != null) {
                mMulticast = mWm.createMulticastLock("camring-mcast");
                mMulticast.setReferenceCounted(false);
            }
            if (mMulticast != null && !mMulticast.isHeld()) {
                mMulticast.acquire();
            }
        } catch (Throwable t) {
            Log.w(TAG, "MulticastLock 获取失败: " + t.getMessage());
        }
        try {
            if (mWifiLock == null && mWm != null) {
                mWifiLock = mWm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "camring-wifi");
                mWifiLock.setReferenceCounted(false);
            }
            if (mWifiLock != null && !mWifiLock.isHeld()) {
                mWifiLock.acquire();
            }
        } catch (Throwable t) {
            Log.w(TAG, "WifiLock 获取失败: " + t.getMessage());
        }
    }

    private void releaseLocks() {
        try {
            if (mMulticast != null && mMulticast.isHeld()) {
                mMulticast.release();
            }
        } catch (Throwable ignored) {
            // ignore
        }
        try {
            if (mWifiLock != null && mWifiLock.isHeld()) {
                mWifiLock.release();
            }
        } catch (Throwable ignored) {
            // ignore
        }
    }

    /** 释放绑定与锁。 */
    public void release() {
        unbindProcess();
        releaseLocks();
        mCameraNetwork = null;
    }

    /** 把探测结果翻成一个人能看的中文单词。 */
    public static String human(String token) {
        if (token == null) {
            return "?";
        }
        switch (token) {
            case "ok":
                return "通";
            case "to":
                return "超时";
            case "ref":
                return "拒绝";
            case "den":
                return "被禁";
            case "empty":
                return "空响应";
            case "-":
                return "跳过";
            default:
                return "错";
        }
    }
}
