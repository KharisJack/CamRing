package com.adse.open.android.client;

import android.annotation.SuppressLint;
import android.content.Context;

/* loaded from: classes.dex */
public class ADSEClient {

    @SuppressLint({"StaticFieldLeak"})
    public static volatile ADSEClient clib;
    public final String clia = "ADSEClient";
    private long mNativeContext = 0;

    static {
        System.loadLibrary("adseclient");
    }

    public ADSEClient() {
        n_setup();
    }

    public static ADSEClient clia() {
        if (clib == null) {
            synchronized (ADSEClient.class) {
                try {
                    if (clib == null) {
                        clib = new ADSEClient();
                    }
                } finally {
                }
            }
        }
        return clib;
    }

    public static void initialize(Context context) {
        clia().n_init(context);
    }

    private native void n_init(Context context);

    private native void n_release();

    private native void n_setup();

    private native int n_verify(String str, String str2);

    public static int verifyModule(String str) {
        return clia().n_verify(str, null);
    }

    public void finalize() throws Throwable {
        super.finalize();
        n_release();
    }

    public static int verifyModule(String str, String str2) {
        return clia().n_verify(str, str2);
    }

    public final void clia(Context context) {
        n_init(context);
    }

    public final int clia(String str, String str2) {
        return n_verify(str, str2);
    }
}
