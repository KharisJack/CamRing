package com.camring.bridge;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 对原厂 Link SDK 的反射封装。
 *
 * <h3>为什么用反射</h3>
 * 原 SDK（{@code com.adse.open.link}）的 native 方法由 {@code libadselink.so} 通过
 * RegisterNatives 按「类名 + 方法名 + 签名」绑定，所以 SDK 的包名、类名、字段名
 * 一个字都不能改。为了做到
 * <ul>
 *   <li>本工程在没有 SDK 源码时也能编译通过；</li>
 *   <li>SDK 升级/替换时不用改业务代码；</li>
 *   <li>不在本仓库内直接再分发对方源码；</li>
 * </ul>
 * 这里全部走反射调用：编译期零依赖，运行期按需解析。
 *
 * <h3>接入方式</h3>
 * 把原 APK 反编译得到的 {@code com/adse/open/link/*.java}（共 11 个类、约 1700 行）
 * 原样放进本工程，并把 {@code libadselink.so} / {@code libjl_rtpush.so} 的
 * armeabi-v7a 版本放进 {@code jniLibs}，即可直接工作。
 *
 * <h3>关于授权校验</h3>
 * SDK 的初始化路径只有 {@code ADSEClient.initialize(context)}（对应 {@code n_init}），
 * 主链路（连接/列目录/下载/拍照）不经过 {@code n_verify}。{@code n_verify} 仅被
 * 蓝牙辅助配网模块 AssistLink 使用，手表端不需要，因此无需任何凭据即可运行。
 */
public final class LinkBridge {

    private static final String TAG = "LinkBridge";

    private static final String CLS_LINK = "com.adse.open.link.Link";
    private static final String CLS_LINK_FILE = "com.adse.open.link.LinkFile";
    private static final String CLS_LINK_RESULT = "com.adse.open.link.LinkResult";
    private static final String CLS_ADSE_CLIENT = "com.adse.open.android.client.ADSEClient";

    /** 文件类型：普通照片。 */
    public static final int TYPE_PHOTO = 0;
    /** 文件类型：视频。 */
    public static final int TYPE_VIDEO = 1;
    /** 文件类型：实况照片（主图 + 独立视频轨）。 */
    public static final int TYPE_LIVE = 2;

    private Object mLink;
    private boolean mAvailable;
    /** 最近一次失败的真实原因（异常类名 + message 首行），给 UI 做诊断用。 */
    private String mLastError;

    private Method mInit;
    private Method mConnect;
    private Method mDisconnect;
    private Method mGetFileList;
    private Method mGetConnectionState;
    private Method mGetStreamUrl;
    private Method mTakePhoto;
    private Method mSetVideoRecState;
    private Method mGetBatteryState;
    private Method mGetStorageSpace;
    private Method mTimeSync;
    private Method mResultGetCode;
    private Method mResultGetData;

    /** LinkCode.ConnectionState.LINK_CONNECTION_STATE_CONNECTED，不是 1（1 是 CONNECTING）。 */
    public static final int STATE_CONNECTED = 2;

    /** 检测 SDK 是否真的可用（so 能加载 + 类存在 + so 未报错）。 */
    public static boolean isSdkPresent() {
        try {
            Class.forName(CLS_LINK);
            System.loadLibrary("adselink");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "SDK 不可用: " + t.getMessage());
            return false;
        }
    }

    /**
     * 初始化 SDK。必须在连上相机热点之后调用。
     *
     * @return true 表示 SDK 就位并已 init
     */
    public synchronized boolean init(Context context) {
        if (mAvailable) {
            return true;
        }
        mLastError = null;

        // 第一关单独做：把「.so 没进包 / ABI 不匹配 / 依赖缺失」和
        // 「Java 层初始化失败」区分开。合并在一起时，两者都只表现为
        // init 返回 false，真机上根本分不清是哪一类。
        try {
            System.loadLibrary("adselink");
        } catch (Throwable t) {
            mLastError = "加载 libadselink.so 失败：" + brief(t);
            Log.e(TAG, mLastError, t);
            return false;
        }

        try {
            Class<?> linkCls = Class.forName(CLS_LINK);
            Class<?> resultCls = Class.forName(CLS_LINK_RESULT);

            Method getInstance = linkCls.getMethod("getInstance");
            mLink = getInstance.invoke(null);

            mInit = linkCls.getMethod("init", Context.class);
            mConnect = linkCls.getMethod("connect");
            mDisconnect = linkCls.getMethod("disconnect");
            mGetFileList = linkCls.getMethod("getFileList", int.class, int.class, int.class);
            mGetConnectionState = linkCls.getMethod("getConnectionState");
            mGetStreamUrl = linkCls.getMethod("getStreamUrl");
            mGetBatteryState = linkCls.getMethod("getBatteryState");
            mGetStorageSpace = linkCls.getMethod("getStorageSpace", int.class);
            // 握手 + 校时。原厂 App 在 connect 之前必调，成功（code==0）才继续。
            mTimeSync = linkCls.getMethod("timeSync");

            // 以下方法不是所有固件都有，缺失时静默降级
            // SDK 里没有 takePhoto：拍照是 snapshot()，返回 LinkResult<Integer>
            mTakePhoto = tryMethod(linkCls, "snapshot");
            mSetVideoRecState = tryMethod(linkCls, "setVideoRecState", int.class);

            mResultGetCode = resultCls.getMethod("getCode");
            mResultGetData = resultCls.getMethod("getData");

            // ADSEClient 是可选件：有就跑（它内部会 loadLibrary("adseclient")），
            // 没有也继续 —— Link.init() 自己还会再调一次。
            try {
                Class<?> clientCls = Class.forName(CLS_ADSE_CLIENT);
                Method initClient = clientCls.getMethod("initialize", Context.class);
                initClient.invoke(null, context.getApplicationContext());
            } catch (Throwable t) {
                Log.w(TAG, "ADSEClient 初始化跳过: " + brief(t));
            }

            mInit.invoke(mLink, context.getApplicationContext());
            mAvailable = true;
            Log.i(TAG, "Link SDK 初始化完成");
            return true;
        } catch (Throwable t) {
            mLastError = "Link.init 失败：" + brief(t);
            Log.e(TAG, mLastError, t);
            mAvailable = false;
            return false;
        }
    }

    /**
     * 把异常压成一行。反射调用会把真实原因包进 InvocationTargetException，
     * 直接打 message 只会看到 "null"，必须剥一层。
     */
    private static String brief(Throwable t) {
        Throwable root = t;
        if (root instanceof java.lang.reflect.InvocationTargetException && root.getCause() != null) {
            root = root.getCause();
        }
        if (root instanceof ExceptionInInitializerError && root.getCause() != null) {
            root = root.getCause();
        }
        String msg = root.getMessage();
        if (msg == null || msg.isEmpty()) {
            return root.getClass().getSimpleName();
        }
        int nl = msg.indexOf('\n');
        return root.getClass().getSimpleName() + ": " + (nl > 0 ? msg.substring(0, nl) : msg);
    }

    /** 最近一次失败原因；成功时为 null。 */
    public String getLastError() {
        return mLastError;
    }

    private static Method tryMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            return cls.getMethod(name, params);
        } catch (Throwable t) {
            Log.d(TAG, "可选方法缺失: " + name);
            return null;
        }
    }

    public boolean isReady() {
        return mAvailable;
    }

    /**
     * 一次连接尝试的完整结果。
     *
     * <p>原厂 App 判定成功的条件是 <b>{@code code == 0 且 data == 2}</b>，只看 code
     * 会把「指令已下发、状态还在 CONNECTING」当成成功，接着就去拉列表，必然拿到空数组。
     */
    public static final class ConnResult {
        /** LinkResult.getCode()，0 = 调用本身成功。 */
        public int code = -1;
        /** LinkResult.getData()，2 = 已连接。没有 data 时为 -1。 */
        public int state = -1;
        public String error;

        public boolean ok() {
            return code == 0 && state == STATE_CONNECTED;
        }

        @Override
        public String toString() {
            return "code=" + code + ",state=" + state;
        }
    }

    /**
     * 握手 + 校时。
     *
     * <p>反编译的 {@code ConnectionPresenter.mpaiT()} 里，这一步失败就直接判连接失败，
     * 根本不会走到 {@code connect()}。它实际上是把相机端的 TCP 服务唤醒的第一条指令，
     * 跳过它直接 connect，native 侧拿不到会话，返回 {@code code = -1}。
     *
     * @return LinkResult 的 code，0 表示成功
     */
    public int timeSync() {
        if (!mAvailable) {
            mLastError = "SDK 尚未初始化";
            return -1;
        }
        if (mTimeSync == null) {
            return -2;
        }
        try {
            Object r = mTimeSync.invoke(mLink);
            return code(r);
        } catch (Throwable t) {
            mLastError = "timeSync 抛异常：" + brief(t);
            Log.e(TAG, mLastError, t);
            return -1;
        }
    }

    /** 与相机建立连接。返回 LinkResult 的 code，0 表示调用成功（不代表已连上）。 */
    public int connect() {
        return connectEx().code;
    }

    /** 与相机建立连接，同时取回状态码。 */
    public ConnResult connectEx() {
        ConnResult r = new ConnResult();
        if (!mAvailable) {
            r.error = "SDK 尚未初始化";
            mLastError = r.error;
            return r;
        }
        try {
            Object res = mConnect.invoke(mLink);
            r.code = code(res);
            Object d = data(res);
            r.state = d instanceof Integer ? (Integer) d : -1;
            if (r.code != 0) {
                r.error = "connect code=" + r.code;
                mLastError = r.error;
                Log.w(TAG, mLastError);
            } else if (r.state != STATE_CONNECTED) {
                // 常见于「指令收下了但还在 CONNECTING」，上层应轮询 getConnectionState()
                r.error = "connect state=" + r.state;
            } else {
                mLastError = null;
            }
        } catch (Throwable t) {
            r.code = -1;
            r.error = "connect 抛异常：" + brief(t);
            mLastError = r.error;
            Log.e(TAG, r.error, t);
        }
        return r;
    }

    /**
     * SDK 内部有没有拿到 Wi-Fi 的 {@link android.net.Network} 句柄。
     *
     * <p>{@code Link.lksg} 只在 {@code requestNetwork} 的 {@code onAvailable} 里被赋值。
     * 它为 null 时，native 的 {@code postSocketFdFromNative} 会打
     * "can not bind because wifi net is null" 然后返回失败 —— 这是 {@code connect}
     * 返回 -1 最典型的原因之一。
     */
    public boolean sdkHasNetwork() {
        try {
            java.lang.reflect.Field f = mLink.getClass().getField("lksg");
            return f.get(mLink) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 原生 SDK 的版本串（`n_sdk_version()`）。
     *
     * <p>这是「so 到底活没活」的唯一可靠判据：能返回非空字符串，说明
     * `JNI_OnLoad` → `RegisterNatives` → `n_setup` 这一串都走通了，
     * 后续 `sync=10700` 就只可能是网络/会话问题，而不是 native 没起来。
     */
    public String sdkVersion() {
        if (!mAvailable) {
            return null;
        }
        try {
            Method m = mLink.getClass().getMethod("sdkVersion");
            Object v = m.invoke(mLink);
            return v instanceof String ? (String) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 强行把 SDK 内部缓存的 Wi-Fi 句柄（`Link.lksg`）改成我们选中的网络。
     *
     * <p>`lksg` 是 native `postSocketFdFromNative` 唯一的绑定依据：它为 null 时
     * native 打 "can not bind because wifi net is null" 并放弃绑定 socket；
     * 它指向一个**已经失效**的 Network 时更糟 —— 绑定「成功」了但出口是死的，
     * 表现为所有 native 连接超时、`timeSync` 直接回 10700。
     *
     * <p>SDK 自己的赋值时机是 `requestNetwork` 的 `onAvailable`，而 `requestNetwork`
     * 是在 App 启动时发的。如果那一刻手表还连在别的 Wi-Fi 上（家里路由器），
     * `lksg` 就会一直指着那个网络 —— 这正是我们在真机上看到的现象。
     */
    public boolean forceNetwork(Object network) {
        if (!mAvailable || network == null) {
            return false;
        }
        try {
            java.lang.reflect.Field f = mLink.getClass().getField("lksg");
            Object old = f.get(mLink);
            f.set(mLink, network);
            Log.i(TAG, "lksg 强制改写: " + old + " -> " + network);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "forceNetwork 失败: " + brief(t));
            return false;
        }
    }

    /**
     * 重新发起 SDK 内部那个「去掉 INTERNET 能力」的 Wi-Fi NetworkRequest（{@code Link.lksb()}）。
     *
     * <p>App 启动时调 {@code init()}，如果那时 Wi-Fi 还没连上，回调可能一直没来；
     * 连上相机后再补发一次。重复调用是安全的（内部会先注销旧回调）。
     */
    public void refreshNetwork() {
        if (!mAvailable) {
            return;
        }
        try {
            Method m = mLink.getClass().getMethod("lksb");
            m.invoke(mLink);
            Log.i(TAG, "已重新发起 SDK 的 Wi-Fi 请求");
        } catch (Throwable t) {
            Log.w(TAG, "refreshNetwork 失败：" + brief(t));
        }
    }

    public void disconnect() {
        if (!mAvailable) {
            return;
        }
        try {
            mDisconnect.invoke(mLink);
        } catch (Throwable t) {
            Log.w(TAG, "disconnect 失败: " + t.getMessage());
        }
    }

    /**
     * 拉取相机文件列表。
     *
     * <p>参数顺序照抄原厂调用：反编译的 {@code FileManagerPresenter} 里是
     * {@code getFileList(dir, start, count)}，<b>没有 storage 参数</b>
     * （存储类型只用于 {@code getStorageSpace}）。之前按「storage, dir, start, count」
     * 传，第一个参数 1 会被当成「视频目录」，照片目录永远拿到空列表。
     *
     * @param dir   0=照片 1=视频 2=事件（LINK_DIR_*）
     * @param start 起始下标
     * @param count 数量，手表上一次 20~30 条足够
     */
    public List<CamFile> getFileList(int dir, int start, int count) {
        List<CamFile> out = new ArrayList<>();
        if (!mAvailable) {
            return out;
        }
        try {
            Object result = mGetFileList.invoke(mLink, dir, start, count);
            int c = code(result);
            if (c != 0) {
                Log.w(TAG, "getFileList 返回 code=" + c);
                return out;
            }
            Object data = data(result);
            if (!(data instanceof List)) {
                return out;
            }
            for (Object o : (List<?>) data) {
                CamFile f = fromLinkFile(o);
                if (f != null) {
                    out.add(f);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "getFileList 失败", t);
        }
        return out;
    }

    /** 连接状态：0 未连接，1 已连接，其余见 LinkCode。 */
    public int getConnectionState() {
        if (!mAvailable) {
            return 0;
        }
        try {
            Object r = mGetConnectionState.invoke(mLink);
            Object d = data(r);
            return d instanceof Integer ? (Integer) d : code(r);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 取实时流地址（RTSP），手表上只建议用来做低码率预览或干脆不用。 */
    public List<String> getStreamUrl() {
        List<String> out = new ArrayList<>();
        if (!mAvailable) {
            return out;
        }
        try {
            Object r = mGetStreamUrl.invoke(mLink);
            if (code(r) != 0) {
                return out;
            }
            Object d = data(r);
            if (d instanceof List) {
                for (Object o : (List<?>) d) {
                    if (o == null) {
                        continue;
                    }
                    // LinkStreamUrl 的字段名不同固件可能叫 url / streamUrl，两个都试
                    String u = firstString(o, "getUrl", "getStreamUrl", "getRtmpUrl");
                    if (u != null && !u.isEmpty()) {
                        out.add(u);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "getStreamUrl 失败: " + t.getMessage());
        }
        return out;
    }

    /** 获取相机剩余电量百分比，失败返回 -1。 */
    public int getBatteryState() {
        if (!mAvailable) {
            return -1;
        }
        try {
            Object r = mGetBatteryState.invoke(mLink);
            Object d = data(r);
            return d instanceof Integer ? (Integer) d : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 触发拍照。部分固件不支持，返回 -2 表示未实现。 */
    public int takePhoto() {
        if (!mAvailable) {
            return -1;
        }
        if (mTakePhoto == null) {
            return -2;
        }
        try {
            return code(mTakePhoto.invoke(mLink));
        } catch (Throwable t) {
            Log.w(TAG, "takePhoto 失败: " + t.getMessage());
            return -1;
        }
    }

    /** 开始/停止录像。@param start true 开始，false 停止 */
    public int setVideoRec(boolean start) {
        if (!mAvailable) {
            return -1;
        }
        if (mSetVideoRecState == null) {
            return -2;
        }
        try {
            return code(mSetVideoRecState.invoke(mLink, start ? 1 : 0));
        } catch (Throwable t) {
            return -1;
        }
    }

    // ------------------------------------------------------------------
    // 反射辅助
    // ------------------------------------------------------------------

    private int code(Object linkResult) {
        if (linkResult == null) {
            return -1;
        }
        try {
            Object c = mResultGetCode.invoke(linkResult);
            return c instanceof Integer ? (Integer) c : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    private Object data(Object linkResult) {
        if (linkResult == null) {
            return null;
        }
        try {
            return mResultGetData.invoke(linkResult);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 把 LinkFile 转成我们自己的 CamFile，字段名全部走 getter 反射。 */
    private CamFile fromLinkFile(Object lf) throws Exception {
        if (lf == null) {
            return null;
        }
        CamFile f = new CamFile();
        f.name = str(lf, "getName");
        f.downloadUrl = str(lf, "getDownloadUrl");
        f.thumbUrl = str(lf, "getThumbUrl");
        f.showUrl = str(lf, "getShowUrl");
        f.liveVideoUrl = str(lf, "getLiveVideoUrl");
        f.size = lng(lf, "getSize");
        f.timestamp = lng(lf, "getTimestamp");
        f.liveVideoLength = lng(lf, "getLiveVideoLength");
        f.livePhoto = bool(lf, "isLivePhoto");
        f.locked = bool(lf, "isLocked");

        // 判定类型：SDK 的 livePhoto 标记优先，其次按扩展名兜底
        if (f.livePhoto && f.liveVideoUrl != null && !f.liveVideoUrl.isEmpty()) {
            f.type = TYPE_LIVE;
        } else {
            String n = f.name == null ? "" : f.name.toLowerCase();
            if (n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".avi")) {
                f.type = TYPE_VIDEO;
            } else {
                f.type = TYPE_PHOTO;
            }
        }
        return f;
    }

    private static String str(Object o, String getter) {
        try {
            Method m = o.getClass().getMethod(getter);
            Object v = m.invoke(o);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private static long lng(Object o, String getter) {
        try {
            Method m = o.getClass().getMethod(getter);
            Object v = m.invoke(o);
            return v instanceof Number ? ((Number) v).longValue() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static boolean bool(Object o, String getter) {
        try {
            Method m = o.getClass().getMethod(getter);
            Object v = m.invoke(o);
            return v instanceof Boolean && (Boolean) v;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 依次尝试若干 getter，返回第一个非空字符串。 */
    private static String firstString(Object o, String... getters) {
        for (String g : getters) {
            String v = str(o, g);
            if (v != null && !v.isEmpty()) {
                return v;
            }
        }
        return null;
    }

    /**
     * 与 SDK 解耦的相机文件描述。
     */
    public static class CamFile {
        public String name;
        public String downloadUrl;
        public String thumbUrl;
        /** 缩略图候选地址（cmd=4003 的几种写法 + 原图兜底）。逐个试，谁通用谁。 */
        public java.util.List<String> thumbUrls = new java.util.ArrayList<>();
        public String showUrl;
        public String liveVideoUrl;
        public long size;
        public long timestamp;
        public long liveVideoLength;
        public boolean livePhoto;
        public boolean locked;
        public int type = TYPE_PHOTO;
        /** 本地是否已导入。 */
        public boolean imported;

        /** 人类可读的大小，手表屏小，用紧凑格式。 */
        public String sizeText() {
            if (size <= 0) {
                return "--";
            }
            if (size < 1024) {
                return size + "B";
            }
            if (size < 1024 * 1024) {
                return (size / 1024) + "K";
            }
            return String.format("%.1fM", size / (1024.0 * 1024.0));
        }

        public String typeText() {
            switch (type) {
                case TYPE_LIVE:
                    return "实况";
                case TYPE_VIDEO:
                    return "视频";
                default:
                    return "照片";
            }
        }
    }
}
