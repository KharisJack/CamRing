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

    public static boolean mpaig(Context context, int i) {
        ConnectivityManager connectivityManager = (ConnectivityManager) context.getApplicationContext().getSystemService("connectivity");
        if (i == 0) {
            boolean bindProcessToNetwork = Build.VERSION.SDK_INT >= 23 ? connectivityManager.bindProcessToNetwork(null) : ConnectivityManager.setProcessDefaultNetwork(null);
            Log.i(C0929c90.mpaia, "net channel config clear: " + bindProcessToNetwork);
            return bindProcessToNetwork;
        }
        if (i == 1 || i == 2) {
            for (Network network : connectivityManager.getAllNetworks()) {
                NetworkInfo networkInfo = connectivityManager.getNetworkInfo(network);
                if (networkInfo != null && networkInfo.getType() == 1 && i == 1) {
                    boolean bindProcessToNetwork2 = Build.VERSION.SDK_INT >= 23 ? connectivityManager.bindProcessToNetwork(network) : ConnectivityManager.setProcessDefaultNetwork(network);
                    Log.i(C0929c90.mpaia, "config to wifi channel: " + bindProcessToNetwork2);
                    return bindProcessToNetwork2;
                }
                if (networkInfo != null && networkInfo.getType() == 0 && i == 2) {
                    boolean bindProcessToNetwork3 = Build.VERSION.SDK_INT >= 23 ? connectivityManager.bindProcessToNetwork(network) : ConnectivityManager.setProcessDefaultNetwork(network);
                    Log.i(C0929c90.mpaia, "config to mobile channel: " + bindProcessToNetwork3);
                    return bindProcessToNetwork3;
                }
            }
        } else {
            Log.w(C0929c90.mpaia, "undefined bind type: " + i);
        }
        return false;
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
