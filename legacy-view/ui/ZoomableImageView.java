package com.camring.ui;

import android.content.Context;
import android.graphics.Matrix;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;

import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatImageView;

/**
 * 支持双指缩放、拖动、双击放大的 ImageView。
 *
 * <p>为什么自己写：手表上不适合引入 PhotoView 这类库（体积、依赖、Compose 支持等都麻烦），
 * 而 466×466 的圆形屏只需要最基础的三个手势。
 *
 * <p>手势冲突处理：缩放未复位时，左右滑动用于平移图片；恢复 1x 后才把横向滑动
 * 交还给 {@link ImageViewerActivity} 做切图，避免"一滑就翻页、没法看细节"。
 */
public class ZoomableImageView extends AppCompatImageView {

    private static final float MIN_SCALE = 1.0f;
    private static final float MAX_SCALE = 4.0f;

    private final Matrix mMatrix = new Matrix();
    private final float[] mValues = new float[9];

    private ScaleGestureDetector mScaleDetector;
    private GestureDetector mGestureDetector;

    private float mBaseScale = 1f;
    private float mUserScale = 1f;
    private float mTransX = 0f;
    private float mTransY = 0f;

    private OnSwipeListener mSwipeListener;

    public interface OnSwipeListener {
        /** 在未缩放状态下左右滑动：-1 上一张，+1 下一张。 */
        void onSwipe(int direction);
    }

    public ZoomableImageView(Context context) {
        this(context, null);
    }

    public ZoomableImageView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.MATRIX);
        init(context);
    }

    private void init(Context context) {
        mScaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        float target = mUserScale * detector.getScaleFactor();
                        target = Math.max(MIN_SCALE, Math.min(MAX_SCALE, target));
                        mUserScale = target;
                        applyMatrix();
                        return true;
                    }
                });

        mGestureDetector = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDoubleTap(MotionEvent e) {
                        if (mUserScale > 1.05f) {
                            resetZoom();
                        } else {
                            mUserScale = 2.2f;
                            // 以双击点为中心放大
                            mTransX = (getWidth() / 2f - e.getX()) * (mUserScale - 1);
                            mTransY = (getHeight() / 2f - e.getY()) * (mUserScale - 1);
                            applyMatrix();
                        }
                        return true;
                    }

                    @Override
                    public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                        if (e1 == null || e2 == null) {
                            return false;
                        }
                        if (mUserScale > 1.05f) {
                            return false;   // 缩放态交给拖动
                        }
                        float dx = e2.getX() - e1.getX();
                        float dy = e2.getY() - e1.getY();
                        if (Math.abs(dx) > Math.abs(dy) && Math.abs(dx) > 60
                                && Math.abs(vx) > 200) {
                            if (mSwipeListener != null) {
                                mSwipeListener.onSwipe(dx < 0 ? 1 : -1);
                            }
                            return true;
                        }
                        return false;
                    }
                });
    }

    public void setOnSwipeListener(OnSwipeListener l) {
        mSwipeListener = l;
    }

    public void resetZoom() {
        mUserScale = 1f;
        mTransX = 0f;
        mTransY = 0f;
        applyMatrix();
    }

    @Override
    public void setImageDrawable(@Nullable Drawable drawable) {
        super.setImageDrawable(drawable);
        resetZoom();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        computeBaseScale(w, h);
    }

    /** 计算让图片完整放进圆内的基础缩放（fit-center）。 */
    private void computeBaseScale(int viewW, int viewH) {
        Drawable d = getDrawable();
        if (d == null || viewW == 0 || viewH == 0) {
            return;
        }
        int dw = d.getIntrinsicWidth();
        int dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) {
            return;
        }
        // 圆形屏：用内切正方形（边长 ≈ 0.72 × 直径）来 fit，避免四角被裁
        float usable = Math.min(viewW, viewH) * 0.72f;
        mBaseScale = Math.min(usable / dw, usable / dh);
        applyMatrix();
    }

    private void applyMatrix() {
        Drawable d = getDrawable();
        if (d == null) {
            return;
        }
        int dw = d.getIntrinsicWidth();
        int dh = d.getIntrinsicHeight();
        float scale = mBaseScale * mUserScale;

        mMatrix.reset();
        mMatrix.postScale(scale, scale);
        // 居中 + 用户平移
        float dx = (getWidth() - dw * scale) / 2f + mTransX;
        float dy = (getHeight() - dh * scale) / 2f + mTransY;
        mMatrix.postTranslate(dx, dy);

        // 限制平移范围，别把图拖出屏幕
        mMatrix.getValues(mValues);
        float left = mValues[Matrix.MTRANS_X];
        float top = mValues[Matrix.MTRANS_Y];
        float right = left + dw * scale;
        float bottom = top + dh * scale;

        float fixX = 0f;
        float fixY = 0f;
        if (left > 0) {
            fixX = -left;
        } else if (right < getWidth()) {
            fixX = getWidth() - right;
        }
        if (top > 0) {
            fixY = -top;
        } else if (bottom < getHeight()) {
            fixY = getHeight() - bottom;
        }
        if (fixX != 0 || fixY != 0) {
            mTransX += fixX;
            mTransY += fixY;
            mMatrix.postTranslate(fixX, fixY);
        }

        setImageMatrix(mMatrix);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        mScaleDetector.onTouchEvent(event);
        mGestureDetector.onTouchEvent(event);

        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && mUserScale > 1.05f) {
            // 单指拖动（缩放态）
            if (event.getPointerCount() == 1) {
                float dx = event.getX() - mLastX;
                float dy = event.getY() - mLastY;
                mTransX += dx;
                mTransY += dy;
                applyMatrix();
            }
        }
        mLastX = event.getX();
        mLastY = event.getY();
        return true;
    }

    private float mLastX;
    private float mLastY;
}
