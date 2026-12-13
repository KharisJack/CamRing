package com.adse.open.link;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkInfo;
import android.os.Build;
import android.util.Log;
import defpackage.C0929c90;
import java.io.FileDescriptor;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.DatagramSocket;
import java.net.Socket;

/* loaded from: classes.dex */
public class mpaia {

    /* renamed from: com.adse.open.link.mpaia$mpaia, reason: collision with other inner class name */
    public interface InterfaceC0021mpaia {
        public static final int mpaia = 0;
        public static final int mpaib = 1;
        public static final int mpaic = 2;
    }

    public static int mpaia(Network network) throws ReflectiveOperationException {
        if (network == null) {
            return -1;
        }
        Field declaredField = Class.forName("android.net.Network").getDeclaredField("netId");
        declaredField.setAccessible(true);
        return declaredField.getInt(network);
    }

    public static FileDescriptor mpaib(int i) throws ReflectiveOperationException {
        FileDescriptor fileDescriptor = new FileDescriptor();
        Field declaredField = fileDescriptor.getClass().getDeclaredField("descriptor");
        declaredField.setAccessible(true);
        declaredField.setInt(fileDescriptor, i);
        return fileDescriptor;
    }

    @SuppressLint({"DiscouragedPrivateApi"})
    public static FileDescriptor mpaic(DatagramSocket datagramSocket) throws ReflectiveOperationException {
        Method declaredMethod = Class.forName("java.net.DatagramSocket").getDeclaredMethod("getFileDescriptor$", null);
        declaredMethod.setAccessible(true);
        return (FileDescriptor) declaredMethod.invoke(datagramSocket, null);
    }

    @SuppressLint({"DiscouragedPrivateApi"})
    public static FileDescriptor mpaid(Socket socket) throws ReflectiveOperationException {
        Method declaredMethod = Class.forName("java.net.Socket").getDeclaredMethod("getFileDescriptor$", null);
        declaredMethod.setAccessible(true);
        return (FileDescriptor) declaredMethod.invoke(socket, null);
    }

    @SuppressLint({"PrivateApi", "SoonBlockedPrivateApi"})
    public static boolean mpaie(int i, int i2) throws ReflectiveOperationException {
        Class<?> cls = Class.forName("android.net.NetworkUtils");
        Class<?> cls2 = Integer.TYPE;
        Method declaredMethod = cls.getDeclaredMethod("bindSocketToNetwork", cls2, cls2);
        declaredMethod.setAccessible(true);
        return ((Integer) declaredMethod.invoke(null, Integer.valueOf(i), Integer.valueOf(i2))).intValue() == 0;
    }

    public static boolean mpaif(int i, Network network) throws ReflectiveOperationException, IOException {
        if (network == null || i < 0) {
            return false;
        }
        if (Build.VERSION.SDK_INT < 23) {
            return mpaie(i, mpaia(network));
        }
        network.bindSocket(mpaib(i));
        return true;
    }

    /**
     * 原厂实现：找到第一个 Wi-Fi 网络就 bindProcessToNetwork，绑不上就返回 false。
     *
     * <p>手表上这条路径必须改写，原因有两个：
     * <ol>
     *   <li>部分 ROM 的 {@code bindProcessToNetwork} 返回值不可信 —— 明明已经绑上
     *       却返回 false（或反过来），只看返回值会让 native 误判成「没网」；</li>
     *   <li>返回 false 时 native 会认为整个网络通道没配好，直接放弃后续的连接。</li>
     * </ol>
     *
     * <p>现在的做法：逐个 Wi-Fi 网络试绑，每绑一次读回
     * {@code NetworkUtils.getBoundNetworkForProcess()} 校验；全都不行时**仍然返回 true**，
     * 因为 native 自己的 socket 是逐个经 {@code postSocketFdFromNative} 绑到
     * {@code Link.lksg} 的，并不依赖进程级默认出口 —— 让它继续跑，
     * 比让它因为一个布尔值直接放弃要好。
     */
    public static boolean mpaig(Context context, int i) {
        ConnectivityManager connectivityManager = (ConnectivityManager) context.getApplicationContext().getSystemService("connectivity");
        if (connectivityManager == null) {
            return false;
        }
        if (i == 0) {
            boolean bindProcessToNetwork = Build.VERSION.SDK_INT >= 23 ? connectivityManager.bindProcessToNetwork(null) : ConnectivityManager.setProcessDefaultNetwork(null);
            Log.i(C0929c90.mpaia, "net channel config clear: " + bindProcessToNetwork);
            return bindProcessToNetwork;
        }
        if (i == 1) {
            Network[] all;
            try {
                all = connectivityManager.getAllNetworks();
            } catch (Throwable t) {
                all = null;
            }
            if (all != null) {
                for (Network network : all) {
                    NetworkInfo networkInfo;
                    try {
                        networkInfo = connectivityManager.getNetworkInfo(network);
                    } catch (Throwable t) {
                        networkInfo = null;
                    }
                    if (networkInfo == null || networkInfo.getType() != 1) {
                        continue;
                    }
                    boolean ok = false;
                    try {
                        ok = Build.VERSION.SDK_INT >= 23
                                ? connectivityManager.bindProcessToNetwork(network)
                                : ConnectivityManager.setProcessDefaultNetwork(network);
                    } catch (Throwable t) {
                        Log.w(C0929c90.mpaia, "bindProcessToNetwork threw: " + t);
                    }
                    int want = netIdOf(network);
                    int got = boundNetId();
                    boolean really = want >= 0 && got == want;
                    Log.i(C0929c90.mpaia, "config to wifi channel: api=" + ok
                            + " want=" + want + " bound=" + got);
                    if (ok || really) {
                        return true;
                    }
                }
            }
            Log.w(C0929c90.mpaia, "bindProcessToNetwork refused; continue with per-socket binding");
            return true;
        }
        if (i == 2) {
            try {
                for (Network network : connectivityManager.getAllNetworks()) {
                    NetworkInfo networkInfo = connectivityManager.getNetworkInfo(network);
                    if (networkInfo != null && networkInfo.getType() == 0) {
                        boolean bindProcessToNetwork3 = Build.VERSION.SDK_INT >= 23 ? connectivityManager.bindProcessToNetwork(network) : ConnectivityManager.setProcessDefaultNetwork(network);
                        Log.i(C0929c90.mpaia, "config to mobile channel: " + bindProcessToNetwork3);
                        return bindProcessToNetwork3;
                    }
                }
            } catch (Throwable t) {
                Log.w(C0929c90.mpaia, "config to mobile channel failed: " + t);
            }
            return false;
        }
        Log.w(C0929c90.mpaia, "undefined bind type: " + i);
        return false;
    }

    /** `Network.netId`（私有字段）。 */
    private static int netIdOf(Network network) {
        try {
            Field f = Network.class.getDeclaredField("netId");
            f.setAccessible(true);
            return f.getInt(network);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 本进程当前实际绑定的 netId；0 表示未绑定。 */
    private static int boundNetId() {
        try {
            Method m = Class.forName("android.net.NetworkUtils").getMethod("getBoundNetworkForProcess");
            Object v = m.invoke(null);
            return v instanceof Integer ? ((Integer) v).intValue() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    public static boolean mpaih(DatagramSocket datagramSocket, Network network) throws IOException {
        if (network != null && datagramSocket != null) {
            int i = Build.VERSION.SDK_INT;
            if (i >= 22) {
                network.bindSocket(datagramSocket);
                return true;
            }
            Log.e(C0929c90.mpaia, "Android version " + i + " do not support bind DatagramSocket to Network");
        }
        return false;
    }

    public static boolean mpaii(Socket socket, Network network) throws IOException {
        if (network == null || socket == null) {
            return false;
        }
        network.bindSocket(socket);
        return true;
    }

    @SuppressLint({"DiscouragedPrivateApi"})
    public static int mpaij(DatagramSocket datagramSocket) throws ReflectiveOperationException {
        Method declaredMethod = Class.forName("java.net.DatagramSocket").getDeclaredMethod("getFileDescriptor$", null);
        declaredMethod.setAccessible(true);
        FileDescriptor fileDescriptor = (FileDescriptor) declaredMethod.invoke(datagramSocket, null);
        Method declaredMethod2 = Class.forName("java.io.FileDescriptor").getDeclaredMethod("getInt$", null);
        declaredMethod2.setAccessible(true);
        return ((Integer) declaredMethod2.invoke(fileDescriptor, null)).intValue();
    }

    @SuppressLint({"DiscouragedPrivateApi"})
    public static int mpaik(Socket socket) throws ReflectiveOperationException {
        Method declaredMethod = Class.forName("java.net.Socket").getDeclaredMethod("getFileDescriptor$", null);
        declaredMethod.setAccessible(true);
        FileDescriptor fileDescriptor = (FileDescriptor) declaredMethod.invoke(socket, null);
        Method declaredMethod2 = Class.forName("java.io.FileDescriptor").getDeclaredMethod("getInt$", null);
        declaredMethod2.setAccessible(true);
        return ((Integer) declaredMethod2.invoke(fileDescriptor, null)).intValue();
    }
}
