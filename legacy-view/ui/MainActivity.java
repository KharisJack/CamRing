package com.camring.ui;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.camring.R;
import com.camring.bridge.LinkBridge;
import com.camring.live.MotionPhotoWriter;
import com.camring.net.CameraNetBinder;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 圆形手表主界面。
 *
 * <p>纯 View 体系（AppCompat + RecyclerView），不依赖 Wear OS 的 androidx.wear 组件，
 * 因此能直接跑在国产魔改安卓手表上（Android 5.1+ / 32 位 armeabi-v7a）。
 *
 * <p>流程：授权 → 绑定相机 Wi-Fi → 初始化 Link SDK → connect → 拉文件列表 →
 * 选一张导入（实况照会走 Motion Photo 合成）。
 */
public class MainActivity extends AppCompatActivity implements FileAdapter.OnItemClickListener {

    private static final String TAG = "MainActivity";
    private static final int REQ_PERM = 1001;

    /** 一次最多拉多少个文件。手表内存小、屏幕小，别贪。 */
    private static final int PAGE_SIZE = 20;

    /** 单文件导入上限：超过这个体积先在手表上提示，避免导到一半 OOM 或超时。 */
    private static final long MAX_IMPORT_BYTES = 60L * 1024 * 1024;

    private TextView mStatusText;
    private TextView mSubText;
    private RecyclerView mList;
    private FileAdapter mAdapter;
    private RoundLayoutManager mLayoutManager;

    private CameraNetBinder mNetBinder;
    private final LinkBridge mLink = new LinkBridge();

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mWorker = Executors.newSingleThreadExecutor();

    private final List<LinkBridge.CamFile> mFiles = new ArrayList<>();
    /** 本次会话已下载的本地路径与对应相机文件名，供查看器翻页。 */
    private final List<String> mDownloadedPaths = new ArrayList<>();
    private final List<String> mDownloadedNames = new ArrayList<>();
    private volatile boolean mBusy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        mStatusText = findViewById(R.id.status_text);
        mSubText = findViewById(R.id.sub_text);
        mList = findViewById(R.id.file_list);

        mLayoutManager = new RoundLayoutManager();
        // 手表屏小，把可用弦宽再收一点，文字不容易顶到圆边
        mLayoutManager.setWidthRatio(0.86f);
        mList.setLayoutManager(mLayoutManager);
        mAdapter = new FileAdapter(mFiles, this);
        mList.setAdapter(mAdapter);

        mNetBinder = new CameraNetBinder(this);
        mNetBinder.setListener(new CameraNetBinder.Listener() {
            @Override
            public void onNetworkReady(android.net.Network network) {
                postStatus("网络已绑定", "正在连接相机…");
                doInitAndConnect();
            }

            @Override
            public void onNetworkLost() {
                postStatus("未连接", "点击连接相机热点");
            }
        });

        findViewById(R.id.root).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onPrimaryAction();
            }
        });

        postStatus("未连接", "点击连接相机热点");
    }

    // ------------------------------------------------------------------
    // 交互
    // ------------------------------------------------------------------

    /** 主区域点击：未连接就发起连接，已连接就刷新列表。 */
    private void onPrimaryAction() {
        if (mBusy) {
            return;
        }
        if (mLink.isReady() && !mFiles.isEmpty()) {
            refreshList();
            return;
        }
        postStatus("连接中", "正在绑定相机 Wi-Fi…");
        mNetBinder.requestAndBind();
        // 部分手表 requestNetwork 回调很慢，兜底直接再绑一次现有 Wi-Fi
        mMain.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!mLink.isReady() && !mBusy) {
                    doInitAndConnect();
                }
            }
        }, 1500);
    }

    /** 初始化 SDK 并建立连接，都在工作线程。 */
    private void doInitAndConnect() {
        if (mBusy) {
            return;
        }
        mBusy = true;
        mWorker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean ok = mLink.init(getApplicationContext());
                    if (!ok) {
                        postStatus("SDK 未就位", "检查 libadselink.so 是否已打包");
                        return;
                    }
                    int code = mLink.connect();
                    Log.i(TAG, "connect code=" + code);
                    if (code != 0) {
                        postStatus("连接失败", "code=" + code + "，确认已连相机热点");
                        return;
                    }
                    int battery = mLink.getBatteryState();
                    postStatus("已连接", battery >= 0 ? ("相机电量 " + battery + "%") : "相机已就绪");
                    refreshList();
                } finally {
                    mBusy = false;
                }
            }
        });
    }

    private void refreshList() {
        if (mBusy) {
            return;
        }
        mBusy = true;
        mWorker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final List<LinkBridge.CamFile> list =
                            mLink.getFileList(0, LinkBridge.TYPE_PHOTO, 0, PAGE_SIZE);
                    mMain.post(new Runnable() {
                        @Override
                        public void run() {
                            mFiles.clear();
                            mFiles.addAll(list);
                            mAdapter.notifyDataSetChanged();
                            if (mFiles.isEmpty()) {
                                postSub("相机内暂无照片");
                            } else {
                                postSub("共 " + mFiles.size() + " 项，点击导入");
                            }
                        }
                    });
                } catch (Throwable t) {
                    Log.e(TAG, "拉列表失败", t);
                    postSub("读取失败: " + t.getMessage());
                } finally {
                    mBusy = false;
                }
            }
        });
    }

    @Override
    public void onItemClick(final LinkBridge.CamFile file) {
        if (mBusy || file == null) {
            return;
        }
        // 已经下过的，直接打开看，不重复走网络
        int cached = mDownloadedNames.indexOf(file.name);
        if (cached >= 0) {
            openViewer(cached);
            return;
        }
        if (file.size > MAX_IMPORT_BYTES) {
            toast("文件过大（" + file.sizeText() + "），建议先只导单张照片");
            return;
        }
        mBusy = true;
        postSub("下载中…");
        mWorker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final String path = doImport(file);
                    if (path != null) {
                        mMain.post(new Runnable() {
                            @Override
                            public void run() {
                                mDownloadedPaths.add(path);
                                mDownloadedNames.add(file.name);
                                openViewer(mDownloadedPaths.size() - 1);
                            }
                        });
                    }
                } finally {
                    mBusy = false;
                }
            }
        });
    }

    /**
     * 下载单个文件到本地，返回本地路径；失败返回 null。
     *
     * <p>Live：先下主图 JPG，再下视频 MP4，合成 Motion Photo。
     * 普通图：直接下载。
     *
     * <p>文件统一落在应用私有目录，不放 DCIM —— 手表没有系统相册，
     * 放公共目录只会变成一堆谁都看不到的孤儿文件。
     */
    private String doImport(LinkBridge.CamFile file) {
        File dir = getAlbumDir();
        if (dir == null) {
            postSub("存储不可用");
            return null;
        }

        String base = baseName(file.name);

        if (file.type == LinkBridge.TYPE_LIVE) {
            File jpg = new File(dir, base + ".jpg");
            File mp4 = new File(dir, base + ".mp4.tmp");
            File out = new File(dir, base + "_live.jpg");

            if (!download(file.downloadUrl, jpg)) {
                postSub("主图下载失败");
                return null;
            }
            postSub("下载视频…");
            if (!download(file.liveVideoUrl, mp4)) {
                // 视频没下到也别浪费主图，退化成静态图直接给人看
                postSub("视频下载失败，已存为静态图");
                return jpg.getAbsolutePath();
            }
            MotionPhotoWriter.Result r = MotionPhotoWriter.compose(jpg, mp4, out);
            mp4.delete();
            jpg.delete();
            if (r.ok) {
                postSub("实况已合成 " + (r.size / 1024) + "KB");
                return out.getAbsolutePath();
            }
            postSub("合成失败: " + r.message);
            return null;
        }

        String url = file.downloadUrl != null ? file.downloadUrl : file.showUrl;
        if (url == null || url.isEmpty()) {
            postSub("该文件没有下载地址");
            return null;
        }
        File dst = new File(dir, file.name);
        if (download(url, dst)) {
            postSub("已下载 " + file.sizeText());
            return dst.getAbsolutePath();
        }
        postSub("下载失败");
        return null;
    }

    /** 打开内置查看器，定位到第 index 张。 */
    private void openViewer(int index) {
        if (mDownloadedPaths.isEmpty()) {
            return;
        }
        android.content.Intent it = new android.content.Intent(this, ImageViewerActivity.class);
        it.putExtra(ImageViewerActivity.EXTRA_PATHS,
                mDownloadedPaths.toArray(new String[0]));
        it.putExtra(ImageViewerActivity.EXTRA_NAMES,
                mDownloadedNames.toArray(new String[0]));
        it.putExtra(ImageViewerActivity.EXTRA_INDEX, index);
        startActivity(it);
    }

    /**
     * 下载相机文件。
     *
     * <p>注意：这里用 HttpURLConnection 即可，因为进程已被 bindProcessToNetwork 锁到相机网络，
     * 系统不会再把它切走。如果目标固件上仍被切走，改用 {@code network.openConnection(url)}。
     */
    private boolean download(String url, File dst) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        java.io.InputStream in = null;
        java.io.OutputStream out = null;
        java.net.HttpURLConnection conn = null;
        try {
            java.net.URL u = new java.net.URL(url);
            android.net.Network net = mNetBinder.getCameraNetwork();
            if (net != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                conn = (java.net.HttpURLConnection) net.openConnection(u);
            } else {
                conn = (java.net.HttpURLConnection) u.openConnection();
            }
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                Log.w(TAG, "HTTP " + code + " for " + url);
                return false;
            }
            in = conn.getInputStream();
            File tmp = new File(dst.getParentFile(), dst.getName() + ".part");
            out = new java.io.FileOutputStream(tmp, false);
            byte[] buf = new byte[64 * 1024];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total % (1024 * 1024) < buf.length) {
                    postSub("下载中 " + (total / 1024) + "KB");
                }
            }
            out.flush();
            out.close();
            out = null;
            in.close();
            in = null;
            tmp.renameTo(dst);
            return dst.exists() && dst.length() > 0;
        } catch (Throwable t) {
            Log.e(TAG, "下载失败 " + url, t);
            return false;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    // ignore
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                    // ignore
                }
            }
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    /**
     * 图片存放目录。
     *
     * <p>优先用应用私有外部目录，而不是公共 DCIM：ColorOS Watch 没有系统相册，
     * 写进 DCIM 之后没有 App 能把它展示出来，只会变成一堆孤儿文件。
     * 私有目录也不需要存储权限，在手表上少一道授权门槛。
     */
    private File getAlbumDir() {
        File base = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
        if (base == null) {
            base = new File(getFilesDir(), "pictures");
        }
        File dir = new File(base, "cam");
        if (dir.exists() || dir.mkdirs()) {
            return dir;
        }
        return null;
    }

    private static String baseName(String name) {
        if (name == null) {
            return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /**
     * 手表端不申请任何运行时权限。
     *
     * <p>图片写在应用私有目录，不需要 READ/WRITE_EXTERNAL_STORAGE；
     * 网络相关权限（ACCESS_NETWORK_STATE 等）是 normal 级，安装即授予。
     * 这样做是为了避开国产手表上「没有权限弹窗 / 弹窗被系统拦截」导致流程卡死的问题。
     */
    private boolean hasRequiredPermissions() {
        return true;
    }

    private void requestPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.ACCESS_WIFI_STATE,
                    Manifest.permission.ACCESS_NETWORK_STATE,
            }, REQ_PERM);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM) {
            postStatus("未连接", "点击连接相机热点");
        }
    }

    private void postStatus(final String main, final String sub) {
        mMain.post(new Runnable() {
            @Override
            public void run() {
                mStatusText.setText(main);
                mSubText.setText(sub);
            }
        });
    }

    private void postSub(final String sub) {
        mMain.post(new Runnable() {
            @Override
            public void run() {
                mSubText.setText(sub);
            }
        });
    }

    private void toast(final String msg) {
        mMain.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mNetBinder.release();
        mWorker.shutdownNow();
    }
}
