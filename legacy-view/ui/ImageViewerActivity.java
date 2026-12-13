package com.camring.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 内置图片查看器。
 *
 * <p>为什么必须有这个：ColorOS Watch 没有独立的相册 App，
 * 图片下载到 /sdcard/DCIM 之后用户根本打不开。所以看图能力必须自己带。
 *
 * <p>交互（466×466 圆形屏）：
 * <ul>
 *   <li>左右滑动 → 上一张 / 下一张</li>
 *   <li>双指缩放、双击放大、放大后单指拖动</li>
 *   <li>单击屏幕 → 退出</li>
 * </ul>
 */
public class ImageViewerActivity extends Activity {

    public static final String EXTRA_PATHS = "paths";
    public static final String EXTRA_NAMES = "names";
    public static final String EXTRA_INDEX = "index";

    private ZoomableImageView mImage;
    private TextView mCounter;

    private String[] mPaths = new String[0];
    private String[] mNames = new String[0];
    private int mIndex;

    private final Handler mMain = new Handler(Looper.getMainLooper());
    private final ExecutorService mWorker = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_viewer);

        mImage = findViewById(R.id.viewer_image);
        mCounter = findViewById(R.id.viewer_counter);

        Intent it = getIntent();
        if (it != null) {
            String[] p = it.getStringArrayExtra(EXTRA_PATHS);
            String[] n = it.getStringArrayExtra(EXTRA_NAMES);
            if (p != null) {
                mPaths = p;
            }
            if (n != null) {
                mNames = n;
            }
            mIndex = it.getIntExtra(EXTRA_INDEX, 0);
        }
        if (mPaths.length == 0) {
            finish();
            return;
        }
        mIndex = Math.max(0, Math.min(mIndex, mPaths.length - 1));

        mImage.setOnSwipeListener(new ZoomableImageView.OnSwipeListener() {
            @Override
            public void onSwipe(int direction) {
                int next = mIndex + direction;
                if (next < 0 || next >= mPaths.length) {
                    return;
                }
                mIndex = next;
                load();
            }
        });

        findViewById(R.id.viewer_root).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        load();
    }

    private void load() {
        final String path = mPaths[mIndex];
        mCounter.setText((mIndex + 1) + " / " + mPaths.length);
        mImage.resetZoom();

        mWorker.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = decodeSampled(path);
                mMain.post(new Runnable() {
                    @Override
                    public void run() {
                        if (bmp == null) {
                            Toast.makeText(ImageViewerActivity.this,
                                    "图片读取失败", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        mImage.setImageBitmap(bmp);
                    }
                });
            }
        });
    }

    /**
     * 按屏幕尺寸做采样解码，避免 4000×3000 的原图直接 OOM（手表只有 2GB 内存）。
     */
    private Bitmap decodeSampled(String path) {
        try {
            File f = new File(path);
            if (!f.exists()) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, opts);
            int w = opts.outWidth;
            int h = opts.outHeight;
            if (w <= 0 || h <= 0) {
                return null;
            }
            int target = 900;   // 466 屏幕按 2x 备料足够
            int sample = 1;
            while (w / (sample * 2) >= target && h / (sample * 2) >= target) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;   // 省一半内存
            return BitmapFactory.decodeFile(path, opts);
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mWorker.shutdownNow();
    }
}
