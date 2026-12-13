# 原厂 SDK Java 层（仅自用）

这里的 13 个类是从 `D9 Ultra_1.1.8.apk` 反编译得到的原厂（ADSE）代码，
**不是本工程作者写的**。放在这里的唯一目的：让 `libadselink.so` 能被正常调用。

## 为什么必须原样保留

`libadselink.so` 在 `JNI_OnLoad` 里用 `RegisterNatives` 注册 native 方法，
绑定依据是「完整类名 + 方法名 + 方法签名」三元组。同时它还会反向操作 Java 对象：

- 反射构造 `com.adse.open.link.LinkFile`，往里写 `downloadUrl / liveVideoUrl /
  livePhoto / liveVideoLength / size / timestamp` 等字段；
- 回调 `com.adse.open.link.LinkProgressCallback`。

所以只要改了包名、类名或字段名，JNI 就会 `NoSuchFieldError` / 直接崩溃。
`app/proguard-rules.pro` 里的 keep 规则也是为此存在的，别删。

## 清单

```
com/adse/open/link/
  Link.java                 SDK 主入口（724 行），52 个 native 方法的 Java 包装
  LinkFile.java             文件条目：name / size / downloadUrl / liveVideoUrl / livePhoto ...
  LinkResult.java           {code, data} 通用返回
  LinkCode.java             错误码常量
  LinkMenu.java             菜单项
  LinkMenuOption.java       菜单选项
  LinkStreamUrl.java        实时流地址
  LinkSpace.java            存储空间
  LinkSoftwareVersion.java  固件版本
  LinkProgressCallback.java 进度回调
  mpaia.java                网络工具（反射拿 FileDescriptor 绑 socket）
com/adse/open/android/client/
  ADSEClient.java           授权上下文。只有 initialize(Context)，主链路不调 verify
defpackage/
  C0929c90.java             日志 TAG 常量（"ADSE_LINK_SDK"）
```

## 依赖关系

这 13 个类自成闭环，除 `android.*` / `java.*` 外只互相引用，唯一外部依赖是
`defpackage.C0929c90`（一个只有常量的类）。所以合并进任意工程都能直接编译。

## 版权

版权归原厂（深圳市阿达视高新技术有限公司）。
此处仅供**你自己设备上的互操作使用**。对外分发任何包含这些代码的 APK，
需要先取得原厂授权。
