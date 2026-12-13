package com.adse.open.link;

import android.annotation.SuppressLint;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.Network;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.util.Log;
import com.adse.open.android.client.ADSEClient;
import com.adse.open.link.Link;
import defpackage.C0929c90;
import java.lang.ref.WeakReference;
import java.util.List;

/* loaded from: classes.dex */
public final class Link {
    public static final int lksi = 0;
    public static final int lksj = 1;

    @SuppressLint({"StaticFieldLeak"})
    public static volatile Link lksk;
    public mpaib lksb;
    public Context lksa = null;
    private long nativeContext = 0;
    public LinkProgressCallback lksc = null;
    public WifiManager lksd = null;
    public ConnectivityManager lkse = null;
    public ConnectivityManager.NetworkCallback lksf = null;
    public Network lksg = null;
    public final BroadcastReceiver lksh = new lksb();

    public interface Action {
        public static final String CONNECTION_STATE = "linksdk_action_connection_state";
        public static final String NOTIFY = "linksdk_action_notify";
    }

    public interface Extra {
        public static final String CONNECTION_STATE = "linksdk_extra_connection_state";
        public static final String NOTIFY_CODE = "linksdk_extra_notify_code";
        public static final String NOTIFY_DATA = "linksdk_extra_notify_data";
    }

    public class lksb extends BroadcastReceiver {
        public lksb() {
        }

        @Override // android.content.BroadcastReceiver
        public void onReceive(Context context, Intent intent) {
            NetworkInfo networkInfo;
            if ("android.net.wifi.STATE_CHANGE".equals(intent.getAction()) && (networkInfo = (NetworkInfo) intent.getParcelableExtra("networkInfo")) != null) {
                if (!networkInfo.isConnected()) {
                    if (networkInfo.getState() == NetworkInfo.State.DISCONNECTED) {
                        if (networkInfo.getType() == 1) {
                            Log.w(C0929c90.mpaia, "wifi net disconnected");
                        } else if (networkInfo.getType() == 0) {
                            Log.w(C0929c90.mpaia, "cellular net disconnected");
                        }
                        Link.this.lksg = null;
                        return;
                    }
                    if (networkInfo.getState() == NetworkInfo.State.CONNECTING) {
                        if (networkInfo.getType() == 1) {
                            Log.i(C0929c90.mpaia, "wifi net connecting");
                        } else if (networkInfo.getType() == 0) {
                            Log.i(C0929c90.mpaia, "cellular net connecting");
                        }
                        Link.this.lksg = null;
                        return;
                    }
                    return;
                }
                if (networkInfo.getType() == 1) {
                    Log.i(C0929c90.mpaia, "wifi net connected");
                } else if (networkInfo.getType() == 0) {
                    Log.i(C0929c90.mpaia, "cellular net connected");
                }
                for (Network network : Link.this.lkse.getAllNetworks()) {
                    NetworkInfo networkInfo2 = Link.this.lkse.getNetworkInfo(network);
                    if (networkInfo2 != null && networkInfo2.getType() == 1) {
                        Link.this.lksg = network;
                        return;
                    }
                }
            }
        }
    }

    public class mpaia extends ConnectivityManager.NetworkCallback {
        public mpaia() {
        }

        @Override // android.net.ConnectivityManager.NetworkCallback
        public void onAvailable(Network network) {
            super.onAvailable(network);
            Log.d(C0929c90.mpaia, "request wifi network success");
            Link.this.lksg = network;
        }

        @Override // android.net.ConnectivityManager.NetworkCallback
        public void onLost(Network network) {
            super.onLost(network);
            Log.d(C0929c90.mpaia, "wifi network lost");
            Link.this.lksg = null;
        }

        @Override // android.net.ConnectivityManager.NetworkCallback
        public void onUnavailable() {
            super.onUnavailable();
            Log.d(C0929c90.mpaia, "wifi network unavailable");
            Link.this.lksg = null;
        }
    }

    public class mpaib extends Handler {
        public mpaib(Looper looper) {
            super(looper);
        }

        @Override // android.os.Handler
        public void handleMessage(Message message) {
            super.handleMessage(message);
            int i = message.what;
            if (i == 0) {
                Intent intent = new Intent(Action.NOTIFY);
                intent.putExtra(Extra.NOTIFY_CODE, message.arg1);
                intent.putExtra(Extra.NOTIFY_DATA, (String) message.obj);
                Link.this.lksa.sendBroadcast(intent);
                return;
            }
            if (i != 1) {
                return;
            }
            if (message.arg1 == 0 && message.arg2 == 0) {
                Link.this.disconnect();
            }
            Intent intent2 = new Intent(Action.CONNECTION_STATE);
            intent2.putExtra(Extra.CONNECTION_STATE, message.arg1);
            Link.this.lksa.sendBroadcast(intent2);
        }
    }

    static {
        System.loadLibrary("adselink");
    }

    public Link() {
        this.lksb = null;
        Looper myLooper = Looper.myLooper();
        if (myLooper != null) {
            this.lksb = new mpaib(myLooper);
        } else {
            Looper mainLooper = Looper.getMainLooper();
            if (mainLooper != null) {
                this.lksb = new mpaib(mainLooper);
            } else {
                this.lksb = null;
            }
        }
        n_setup(new WeakReference(this));
    }

    private boolean bindToWiFiNet() {
        return com.adse.open.link.mpaia.mpaig(this.lksa, 1);
    }

    private boolean clearNetBind() {
        return com.adse.open.link.mpaia.mpaig(this.lksa, 0);
    }

    public static void debuggable(boolean z) {
        n_debuggable(z);
    }

    private String getDHCPServerIP() {
        WifiManager wifiManager;
        DhcpInfo dhcpInfo;
        if (this.lksa == null || (wifiManager = this.lksd) == null || (dhcpInfo = wifiManager.getDhcpInfo()) == null) {
            return null;
        }
        return lksa(dhcpInfo.serverAddress);
    }

    public static Link getInstance() {
        if (lksk == null) {
            synchronized (Link.class) {
                try {
                    if (lksk == null) {
                        lksk = new Link();
                    }
                } finally {
                }
            }
        }
        return lksk;
    }

    private String getWiFiSSIDByAndroid() {
        WifiManager wifiManager;
        if (this.lksa == null || (wifiManager = this.lksd) == null) {
            return "";
        }
        String ssid = wifiManager.getConnectionInfo().getSSID();
        return lksa(ssid) ? ssid.substring(1, ssid.length() - 1) : "";
    }

    private native LinkResult<Boolean> n_check_capability(int i);

    @Deprecated
    private native LinkResult<Boolean> n_clear_net_channel_config();

    @Deprecated
    private native LinkResult<Boolean> n_config_net_channel();

    private native LinkResult<Void> n_connect();

    private native LinkResult<Integer> n_copy_file(String str);

    private native LinkResult<Integer> n_countdown_ctrl(int i);

    private static native void n_debuggable(boolean z);

    private native LinkResult<Integer> n_delete_file(String str);

    private native void n_disconnect();

    private native LinkResult<Integer> n_get_battery_state();

    private native LinkResult<Integer> n_get_connection_state();

    private native LinkResult<Integer> n_get_external_storage_state();

    private native LinkResult<Integer> n_get_file_copy_progress();

    private native LinkResult<Integer> n_get_file_copy_state();

    private native LinkResult<List<Integer>> n_get_file_dir();

    private native LinkResult<String> n_get_file_gpsinfo(String str);

    private native LinkResult<List<LinkFile>> n_get_file_list(int i, int i2, int i3, int i4);

    private native LinkResult<List<LinkMenu>> n_get_menu(boolean z);

    private native LinkResult<String> n_get_menu_state(int i);

    private native LinkResult<Integer> n_get_ota_support_state();

    private native LinkResult<LinkSoftwareVersion> n_get_software_version(int i);

    private native LinkResult<LinkSpace> n_get_storage_space(int i);

    private native LinkResult<List<LinkStreamUrl>> n_get_stream_url();

    private native LinkResult<Integer> n_get_video_rec_state();

    private native LinkResult<Integer> n_get_video_rec_time();

    private native LinkResult<String> n_get_wifi_password();

    private native LinkResult<String> n_get_wifi_ssid();

    private native LinkResult<String> n_get_wifi_ssid_from_device();

    private native LinkResult<Integer> n_get_workmode();

    private native LinkResult<List<Integer>> n_get_workmode_list();

    private native void n_heartbeat_off();

    private native void n_heartbeat_on();

    private native void n_init();

    @Deprecated
    private native LinkResult<Integer> n_is_file_gpsinfo_supported();

    @Deprecated
    private native LinkResult<Integer> n_is_internal_storage_format_supported();

    @Deprecated
    private native LinkResult<Integer> n_is_multiple_storage_supported();

    @Deprecated
    private native LinkResult<Integer> n_is_photo_mode_supported();

    @Deprecated
    private native LinkResult<Integer> n_is_storage_select_supported();

    private native String n_sdk_version();

    private native LinkResult<Integer> n_send_upgrade_file(int i, String str);

    private native void n_set_heartbeat_interval(int i);

    private native LinkResult<Integer> n_set_menu_state(int i, String str);

    private native LinkResult<Integer> n_set_menu_state(int i, String[] strArr);

    private native LinkResult<Integer> n_set_pir_interval(int i);

    private native LinkResult<Integer> n_set_pir_monitoring_period_time(int i, String str, String str2);

    private native LinkResult<Integer> n_set_video_rec_state(int i);

    private native LinkResult<Integer> n_set_wifi_password(String str);

    private native LinkResult<Integer> n_set_wifi_ssid(String str);

    private native LinkResult<Integer> n_set_workmode(int i);

    private native void n_setup(Object obj);

    @Deprecated
    private native LinkResult<Integer> n_should_show_external_storage_space();

    @Deprecated
    private native LinkResult<Integer> n_should_show_rt_map_tracks();

    private native LinkResult<Integer> n_snapshot();

    private native LinkResult<Integer> n_software_update(int i, String str);

    private native LinkResult<Integer> n_storage_format(int i);

    private native LinkResult<Integer> n_storage_select(int i);

    private native LinkResult<Integer> n_system_reset();

    private native LinkResult<String> n_system_version(int i);

    private native LinkResult<Integer> n_take_photo();

    private native LinkResult<Integer> n_time_sync();

    private static void postConnectionStateFromNative(Object obj, int i, int i2) {
        Link link;
        mpaib mpaibVar;
        if (obj == null || (link = (Link) ((WeakReference) obj).get()) == null || (mpaibVar = link.lksb) == null) {
            return;
        }
        Message obtainMessage = mpaibVar.obtainMessage();
        obtainMessage.what = 1;
        obtainMessage.arg1 = i;
        obtainMessage.arg2 = i2;
        mpaibVar.sendMessage(obtainMessage);
    }

    private static void postNotifyMessageFromNative(Object obj, int i, String str) {
        Link link;
        mpaib mpaibVar;
        if (obj == null || (link = (Link) ((WeakReference) obj).get()) == null || (mpaibVar = link.lksb) == null) {
            return;
        }
        Message obtainMessage = mpaibVar.obtainMessage();
        obtainMessage.what = 0;
        obtainMessage.arg1 = i;
        obtainMessage.obj = str;
        mpaibVar.sendMessage(obtainMessage);
    }

    private static void postProgressMessageFromNative(Object obj, final double d, final double d2, final double d3, final double d4) {
        final Link link;
        mpaib mpaibVar;
        if (obj == null || (link = (Link) ((WeakReference) obj).get()) == null || (mpaibVar = link.lksb) == null || link.lksc == null) {
            return;
        }
        mpaibVar.post(new Runnable() { // from class: iw
            @Override // java.lang.Runnable
            public final void run() {
                // 反编译产物：原字节码捕获了外部实例，放在静态方法里是不合法的。
                // 这里 link 已经是 final 局部变量，语义等价。
                link.lksc.onProgress(d, d2, d3, d4);
            }
        });
    }

    private static int postSocketFdFromNative(Object obj, int i) {
        Link link;
        if (obj == null || (link = (Link) ((WeakReference) obj).get()) == null) {
            return -1;
        }
        // 反编译产物在这里用了「先声明后 try 赋值」的写法，network 可能未初始化；
        // 且 mpaif 声明了 throws，原生回调里不能抛。合并成一个 try。
        Network network = link.lksg;
        if (network == null) {
            Log.w(C0929c90.mpaia, "can not bind because wifi net is null");
            return 0;
        }
        try {
            return com.adse.open.link.mpaia.mpaif(i, network) ? 1 : 0;
        } catch (Throwable t) {
            Log.w(C0929c90.mpaia, "bind socket to wifi net failed: " + t.getMessage());
            return 0;
        }
    }

    public LinkResult<Boolean> checkCapability(int i) {
        return n_check_capability(i);
    }

    @Deprecated
    public LinkResult<Boolean> clearNetChannelConfig() {
        return n_clear_net_channel_config();
    }

    @Deprecated
    public LinkResult<Boolean> configNetChannel() {
        return n_config_net_channel();
    }

    public LinkResult<Void> connect() {
        return n_connect();
    }

    public LinkResult<Integer> copyFile(String str) {
        return n_copy_file(str);
    }

    public LinkResult<Integer> countdownCtrl(int i) {
        return n_countdown_ctrl(i);
    }

    public LinkResult<Integer> deleteFile(String str) {
        return n_delete_file(str);
    }

    public void disconnect() {
        n_disconnect();
        mpaib mpaibVar = this.lksb;
        if (mpaibVar != null) {
            mpaibVar.removeCallbacksAndMessages(null);
        }
    }

    public LinkResult<Integer> getBatteryState() {
        return n_get_battery_state();
    }

    public LinkResult<Integer> getConnectionState() {
        return n_get_connection_state();
    }

    public LinkResult<Integer> getExternalStorageState() {
        return n_get_external_storage_state();
    }

    public LinkResult<Integer> getFileCopyProgress() {
        return n_get_file_copy_progress();
    }

    public LinkResult<Integer> getFileCopyState() {
        return n_get_file_copy_state();
    }

    public LinkResult<List<Integer>> getFileDir() {
        return n_get_file_dir();
    }

    public LinkResult<String> getFileGPSInfo(String str) {
        return n_get_file_gpsinfo(str);
    }

    public LinkResult<List<LinkFile>> getFileList(int i, int i2, int i3) {
        return n_get_file_list(i, i2, i3, 1);
    }

    public LinkResult<List<LinkFile>> getFileListByOrder(int i, int i2, int i3, int i4) {
        return n_get_file_list(i, i2, i3, i4);
    }

    public LinkResult<List<LinkMenu>> getMenu(boolean z) {
        return n_get_menu(z);
    }

    public LinkResult<String> getMenuState(int i) {
        return n_get_menu_state(i);
    }

    public LinkResult<Integer> getOTASupportState() {
        return n_get_ota_support_state();
    }

    public LinkResult<LinkSoftwareVersion> getSoftwareVersion(int i) {
        return n_get_software_version(i);
    }

    public LinkResult<LinkSpace> getStorageSpace(int i) {
        return n_get_storage_space(i);
    }

    public LinkResult<List<LinkStreamUrl>> getStreamUrl() {
        return n_get_stream_url();
    }

    public LinkResult<Integer> getVideoRecState() {
        return n_get_video_rec_state();
    }

    public LinkResult<Integer> getVideoRecTime() {
        return n_get_video_rec_time();
    }

    public LinkResult<String> getWiFiPassword() {
        return n_get_wifi_password();
    }

    public LinkResult<String> getWiFiSSID() {
        return n_get_wifi_ssid();
    }

    public LinkResult<String> getWiFiSSIDFromDevice() {
        return n_get_wifi_ssid_from_device();
    }

    public LinkResult<Integer> getWorkMode() {
        return n_get_workmode();
    }

    public LinkResult<List<Integer>> getWorkModeList() {
        return n_get_workmode_list();
    }

    public void heartbeatOff() {
        n_heartbeat_off();
    }

    public void heartbeatOn() {
        n_heartbeat_on();
    }

    public void init(Context context) {
        if (context == null) {
            return;
        }
        this.lksa = context;
        this.lksd = (WifiManager) context.getApplicationContext().getSystemService("wifi");
        this.lkse = (ConnectivityManager) context.getSystemService("connectivity");
        if (Build.VERSION.SDK_INT >= 29) {
            lksb();
        } else {
            lksa();
        }
        ADSEClient.initialize(context);
        n_init();
    }

    @Deprecated
    public LinkResult<Integer> isFileGPSInfoSupported() {
        return n_is_file_gpsinfo_supported();
    }

    @Deprecated
    public LinkResult<Integer> isInternalStorageFormatSupported() {
        return n_is_internal_storage_format_supported();
    }

    @Deprecated
    public LinkResult<Integer> isMultipleStorageSupported() {
        return n_is_multiple_storage_supported();
    }

    @Deprecated
    public LinkResult<Integer> isPhotoModeSupported() {
        return n_is_photo_mode_supported();
    }

    @Deprecated
    public LinkResult<Integer> isStorageSelectSupported() {
        return n_is_storage_select_supported();
    }

    public final void lksc() {
        Context context = this.lksa;
        if (context == null) {
            return;
        }
        try {
            context.unregisterReceiver(this.lksh);
        } catch (Exception unused) {
        }
    }

    public final void lksd() {
        ConnectivityManager.NetworkCallback networkCallback;
        ConnectivityManager connectivityManager;
        if (this.lksa == null || (networkCallback = this.lksf) == null || (connectivityManager = this.lkse) == null) {
            return;
        }
        connectivityManager.unregisterNetworkCallback(networkCallback);
        this.lksf = null;
    }

    public String sdkVersion() {
        return n_sdk_version();
    }

    public LinkResult<Integer> sendUpgradeFile(int i, String str) {
        return n_send_upgrade_file(i, str);
    }

    public void setHeartbeatInterval(int i) {
        n_set_heartbeat_interval(i);
    }

    public LinkResult<Integer> setMenuState(int i, String str) {
        return n_set_menu_state(i, str);
    }

    public LinkResult<Integer> setPIRInterval(int i) {
        return n_set_pir_interval(i);
    }

    public LinkResult<Integer> setPIRMonitoringPeriodTime(int i, String str, String str2) {
        return n_set_pir_monitoring_period_time(i, str, str2);
    }

    public void setProgressCallback(LinkProgressCallback linkProgressCallback) {
        this.lksc = linkProgressCallback;
    }

    public LinkResult<Integer> setVideoRecState(int i) {
        return n_set_video_rec_state(i);
    }

    public LinkResult<Integer> setWiFiPassword(String str) {
        return n_set_wifi_password(str);
    }

    public LinkResult<Integer> setWiFiSSID(String str) {
        return n_set_wifi_ssid(str);
    }

    public LinkResult<Integer> setWorkMode(int i) {
        return n_set_workmode(i);
    }

    @Deprecated
    public LinkResult<Integer> shouldShowExternalStorageSpace() {
        return n_should_show_external_storage_space();
    }

    @Deprecated
    public LinkResult<Integer> shouldShowRTMapTracks() {
        return n_should_show_rt_map_tracks();
    }

    public LinkResult<Integer> snapshot() {
        return n_snapshot();
    }

    public LinkResult<Integer> softwareUpdate(int i, String str) {
        return n_software_update(i, str);
    }

    public LinkResult<Integer> storageFormat(int i) {
        return n_storage_format(i);
    }

    public LinkResult<Integer> storageSelect(int i) {
        return n_storage_select(i);
    }

    public LinkResult<Integer> systemReset() {
        return n_system_reset();
    }

    public LinkResult<String> systemVersion(int i) {
        return n_system_version(i);
    }

    public LinkResult<Integer> takePhoto() {
        return n_take_photo();
    }

    public LinkResult<Integer> timeSync() {
        return n_time_sync();
    }

    public final void lksb() {
        if (this.lksa == null) {
            return;
        }
        NetworkRequest build = new NetworkRequest.Builder().addTransportType(1).removeCapability(12).build();
        ConnectivityManager.NetworkCallback networkCallback = this.lksf;
        if (networkCallback == null) {
            this.lksf = new mpaia();
        } else {
            ConnectivityManager connectivityManager = this.lkse;
            if (connectivityManager != null) {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            }
        }
        ConnectivityManager connectivityManager2 = this.lkse;
        if (connectivityManager2 != null) {
            connectivityManager2.requestNetwork(build, this.lksf);
        }
    }

    public LinkResult<Integer> setMenuState(int i, String[] strArr) {
        return n_set_menu_state(i, strArr);
    }

    public static String lksa(int i) {
        return (i & 255) + "." + ((i >> 8) & 255) + "." + ((i >> 16) & 255) + "." + ((i >> 24) & 255);
    }

    public final boolean lksa(String str) {
        return str != null && str.length() > 2 && str.charAt(0) == '\"' && str.charAt(str.length() - 1) == '\"';
    }

    public final void lksa() {
        if (this.lksa == null) {
            return;
        }
        lksc();
        this.lksa.registerReceiver(this.lksh, new IntentFilter("android.net.wifi.STATE_CHANGE"));
    }
}
