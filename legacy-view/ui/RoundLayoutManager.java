package com.camring.ui;

import android.graphics.Rect;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;

import androidx.recyclerview.widget.RecyclerView;

/**
 * 圆形手表专用的垂直列表布局。
 *
 * <p>国产手表（非 Wear OS）没有 androidx.wear 的 ScalingLazyColumn，
 * 本类用纯 RecyclerView 自绘实现等价效果，只需 androidx.recyclerview 一个依赖，
 * 在 Android 5.1+ 的魔改系统上都能跑。
 *
 * <p>核心几何：屏幕外接圆半径 R，某个 item 中心线到圆心的垂直距离 dy，
 * 则该高度上圆内的弦半长为 sqrt(R^2 - dy^2)。把 item 宽度设为该弦长（再乘安全系数），
 * 列表就自然长成"橄榄形"，内容永远不会被表盘圆边裁掉。
 *
 * <p>附带效果：越靠近圆心的 item 越宽、越不透明，两侧边缘自动淡出，
 * 模拟 Wear OS 上 ScalingLazyColumn 的视觉缩放。
 */
public class RoundLayoutManager extends RecyclerView.LayoutManager {

    private static final String TAG = "RoundLayoutManager";

    /** 屏幕外接圆半径，由 onLayoutChildren 首次测量时确定。 */
    private int mRadius;
    /** 当前滚动偏移（像素，>= 0）。 */
    private int mScrollOffset;
    /** 单个 item 的标准高度；实际高度会随位置微调。 */
    private int mItemHeight = -1;
    /** 圆心 Y 坐标（相对 RecyclerView 顶部）。 */
    private int mCenterY;
    /** 圆心 X 坐标（相对 RecyclerView 左边）。 */
    private int mCenterX;
    /** 弦宽安全系数，1.0 表示正好贴到圆边，留 0.88 避免文字压边。 */
    private float mWidthRatio = 0.88f;

    /** 是否启用"越靠中心越大"的缩放效果。低端手表可关掉省性能。 */
    private boolean mScaleEnabled = true;

    @Override
    public RecyclerView.LayoutParams generateDefaultLayoutParams() {
        return new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public void setWidthRatio(float ratio) {
        mWidthRatio = ratio;
        requestLayout();
    }

    public void setScaleEnabled(boolean enabled) {
        mScaleEnabled = enabled;
        requestLayout();
    }

    @Override
    public boolean canScrollVertically() {
        return true;
    }

    @Override
    public boolean canScrollHorizontally() {
        return false;
    }

    @Override
    public void onLayoutChildren(RecyclerView.Recycler recycler, RecyclerView.State state) {
        if (getItemCount() == 0) {
            detachAndScrapAttachedViews(recycler);
            return;
        }

        final int width = getWidth();
        final int height = getHeight();
        mCenterX = width / 2;
        mCenterY = height / 2;
        // 列表区域本身就是正方形/圆形，取短边作为直径
        mRadius = Math.min(width, height) / 2;

        detachAndScrapAttachedViews(recycler);

        // 先量一个 item 拿到标准高度
        View probe = recycler.getViewForPosition(0);
        addView(probe);
        measureChildWithMargins(probe, 0, 0);
        mItemHeight = getDecoratedMeasuredHeight(probe);
        if (mItemHeight <= 0) {
            mItemHeight = height / 4;
        }
        detachAndScrapView(probe, recycler);

        fill(recycler, state);
    }

    /**
     * 从当前滚动位置开始，自上而下摆放可见 item，并回收滑出圆外的 item。
     */
    private void fill(RecyclerView.Recycler recycler, RecyclerView.State state) {
        final int itemCount = getItemCount();
        if (itemCount == 0) {
            return;
        }

        // 回收所有已附着 view，按 position 重新摆（数量小，手表上开销可忽略）
        detachAndScrapAttachedViews(recycler);

        final int totalHeight = itemCount * mItemHeight;
        final int maxOffset = Math.max(0, totalHeight - getHeight());
        mScrollOffset = Math.min(Math.max(mScrollOffset, 0), maxOffset);

        int firstVisible = mScrollOffset / mItemHeight;
        int top = -(mScrollOffset % mItemHeight);

        int bottomLimit = getHeight();
        int pos = firstVisible;
        int childTop = top;

        while (pos < itemCount && childTop < bottomLimit) {
            View child = recycler.getViewForPosition(pos);
            addView(child);

            // 该 item 中心相对圆心的垂直偏移
            int childCenter = childTop + mItemHeight / 2;
            int dy = childCenter - mCenterY;

            // 圆形弦半长；超出圆外则不再摆放
            double half;
            if (Math.abs(dy) >= mRadius) {
                removeAndRecycleView(child, recycler);
                pos++;
                childTop += mItemHeight;
                continue;
            }
            half = Math.sqrt((double) mRadius * mRadius - (double) dy * dy);
            int childWidth = (int) (2 * half * mWidthRatio);
            // 保底宽度，防止极端位置下 item 被压成一条线
            if (childWidth < mRadius / 3) {
                childWidth = mRadius / 3;
            }

            int left = mCenterX - childWidth / 2;
            int right = mCenterX + childWidth / 2;

            measureChildWithMargins(child,
                    View.MeasureSpec.makeMeasureSpec(childWidth, View.MeasureSpec.EXACTLY),
                    0);
            layoutDecoratedWithMargins(child, left, childTop, right, childTop + mItemHeight);

            if (mScaleEnabled) {
                // 越靠圆心越大：中心 1.0，边缘 0.82
                float distRatio = Math.abs(dy) / (float) mRadius;
                float scale = 1.0f - 0.18f * distRatio;
                float alpha = 1.0f - 0.55f * distRatio * distRatio;
                child.setScaleX(scale);
                child.setScaleY(scale);
                child.setAlpha(Math.max(0.35f, alpha));
            } else {
                child.setScaleX(1f);
                child.setScaleY(1f);
                child.setAlpha(1f);
            }

            pos++;
            childTop += mItemHeight;
        }

        // 兜底回收：把所有不在可视范围内的残留 view 清掉
        for (int i = getChildCount() - 1; i >= 0; i--) {
            View v = getChildAt(i);
            if (v == null) {
                continue;
            }
            if (getDecoratedBottom(v) < 0 || getDecoratedTop(v) > getHeight()) {
                removeAndRecycleView(v, recycler);
            }
        }
    }

    @Override
    public int scrollVerticallyBy(int dy, RecyclerView.Recycler recycler, RecyclerView.State state) {
        if (getChildCount() == 0) {
            return 0;
        }
        final int itemCount = getItemCount();
        final int totalHeight = itemCount * mItemHeight;
        final int maxOffset = Math.max(0, totalHeight - getHeight());

        int want = mScrollOffset + dy;
        int real = Math.min(Math.max(want, 0), maxOffset);
        int consumed = real - mScrollOffset;
        if (consumed == 0) {
            return 0;
        }
        mScrollOffset = real;
        fill(recycler, state);
        return consumed;
    }

    /** 把指定 position 滚动到圆心（用于"选中"语义）。 */
    public void scrollToCenter(int position) {
        mScrollOffset = Math.max(0, position * mItemHeight - getHeight() / 2 + mItemHeight / 2);
        requestLayout();
    }

    @Override
    public void scrollToPosition(int position) {
        scrollToCenter(position);
    }

    @Override
    public void smoothScrollToPosition(RecyclerView recyclerView, RecyclerView.State state,
                                       int position) {
        scrollToCenter(position);
    }

    /** 供 ItemDecoration 或外部查询：某个 position 当前的建议宽度。 */
    public int getWidthForPosition(int position) {
        if (mRadius <= 0) {
            return 0;
        }
        int childTop = position * mItemHeight - mScrollOffset;
        int dy = childTop + mItemHeight / 2 - mCenterY;
        if (Math.abs(dy) >= mRadius) {
            return 0;
        }
        double half = Math.sqrt((double) mRadius * mRadius - (double) dy * dy);
        return (int) (2 * half * mWidthRatio);
    }

    /** 测量时把外边距算进去，避免 decoration 撑破圆内可用宽度。 */
    private void measureChildWithMargins(View child, int widthSpec, int heightSpec) {
        final RecyclerView.LayoutParams lp = (RecyclerView.LayoutParams) child.getLayoutParams();
        int wSpec = RecyclerView.LayoutManager.getChildMeasureSpec(
                getWidth(), getWidthMode(), getPaddingLeft() + getPaddingRight(),
                lp.width, true);
        int hSpec = RecyclerView.LayoutManager.getChildMeasureSpec(
                getHeight(), getHeightMode(), getPaddingTop() + getPaddingBottom(),
                lp.height, false);
        child.measure(wSpec, hSpec);
    }

    @Override
    public void onMeasure(RecyclerView.Recycler recycler, RecyclerView.State state,
                          int widthSpec, int heightSpec) {
        super.onMeasure(recycler, state, widthSpec, heightSpec);
        if (getItemCount() == 0) {
            return;
        }
        // 保证至少能显示一个 item 的高度，避免空列表时布局塌缩
        try {
            View probe = recycler.getViewForPosition(0);
            measureChildWithMargins(probe, 0, 0);
            int h = getDecoratedMeasuredHeight(probe);
            if (h > 0) {
                setMeasuredDimension(View.MeasureSpec.getSize(widthSpec),
                        Math.min(View.MeasureSpec.getSize(heightSpec), Math.max(h, getHeight())));
            }
            recycler.recycleView(probe);
        } catch (Exception e) {
            Log.w(TAG, "onMeasure probe failed: " + e.getMessage());
        }
    }

    @Override
    public int computeVerticalScrollExtent(RecyclerView.State state) {
        return getHeight();
    }

    @Override
    public int computeVerticalScrollRange(RecyclerView.State state) {
        return Math.max(getHeight(), getItemCount() * Math.max(mItemHeight, 1));
    }

    @Override
    public int computeVerticalScrollOffset(RecyclerView.State state) {
        return mScrollOffset;
    }

    /** 当前滚动偏移，供外部保存/恢复。 */
    public int getScrollOffset() {
        return mScrollOffset;
    }

    /** 获取某个子 view 的可视矩形（调试用）。 */
    public Rect getChildBounds(View child) {
        return new Rect(getDecoratedLeft(child), getDecoratedTop(child),
                getDecoratedRight(child), getDecoratedBottom(child));
    }
}
