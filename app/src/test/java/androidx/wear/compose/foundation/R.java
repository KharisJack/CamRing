package androidx.wear.compose.foundation;

/**
 * Robolectric 下 `androidx.wear.compose.foundation.R` 的补位类。
 *
 * 为什么需要：AGP 8 开了 nonTransitiveRClass，AAR 内部不产出 `R.class`，
 * 依赖库的 R 只在**打包进 APK 之后**由资源合并生成。真机没问题，
 * 但 JVM 单测没有 dex 也没有资源合并，`R$id` 就是 NoClassDefFoundError。
 *
 * 目前只被引用了一个字段：`CompositionLocalsKt` 用 `View.setTag(R.id.reduce_motion_tag, …)`
 * 缓存 reduce-motion 状态。tag key 只要是个稳定的 int 就行，值本身无意义。
 *
 * 以后如果别的 Wear 组件也报缺 R 类，按同样方式往这里加字段。
 */
public final class R {
    private R() {
    }

    public static final class id {
        private id() {
        }

        public static final int reduce_motion_tag = 0x7f0f0001;
    }
}
