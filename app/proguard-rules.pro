# 保留 Link SDK 的全部结构：native 通过 RegisterNatives 按类名+方法名+签名绑定，
# 任何字段名/类名被混淆或裁剪都会导致 JNI 崩溃。
-keep class com.adse.open.link.** { *; }
-keep class com.adse.open.android.client.** { *; }
-keep class com.adse.open.android.netbridge.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
