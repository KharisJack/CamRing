# CamRing

**在手表上管理爱国者 D9 Ultra 拍的照片。**

连相机热点、翻机内相册、下载到手表、就地预览、合成 Live 实况 —— 全部在一块 1.5 英寸的圆屏上完成，表冠就是滚轮。

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Version](https://img.shields.io/badge/version-5.11-brightgreen.svg)](../../releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20%C2%B7%C2%A0Wear%20OS-3ddc84.svg)](#支持哪些设备)

<p>
  <img src="design/shots/p1-home.png" width="170" alt="首页">
  <img src="design/shots/l4-live.png" width="170" alt="取景">
  <img src="design/shots/l1-camera-album.png" width="170" alt="相机相册">
  <img src="design/shots/l6-params.png" width="170" alt="拍摄参数">
</p>

## 支持哪些设备

**任意 Android 手表**都能装，不限于某一台机器：

| 平台 | 支持情况 |
|---|---|
| ColorOS Watch（OPPO / 一加手表） | ✅ 主力开发与验证平台 |
| Wear OS 3 / 4 / 5（Galaxy Watch、Pixel Watch、TicWatch…） | ✅ 同一份 APK 直接安装；界面只用 `androidx.wear.compose`，不依赖 Google 服务 |
| 普通 Android 手机 / 平板 | ⚠️ 能装能跑，但界面按圆屏排，方形屏上四周留白偏多 |

开发基准是 OPPO Watch X2（466×466 / 310ppi / Android 11），但布局全部按 dp 与比例计算，并额外在 **227dp（≈454×454）** 这一档做了渲染回归 —— 那是 Wear OS 上最常见的圆屏规格。

> 表冠是加分项不是必需项：没有表冠的设备用触摸滚动，功能不受影响。

## 能做什么

| 能力 | 说明 |
|---|---|
| **相机连接** | 绑定相机 Wi-Fi 后探测并连接；失败给出可读诊断（网段、端口、握手），不是一句「连接失败」 |
| **机内相册** | 列表 / 网格双排布，分页拉取，缩略图优先显示，点开才下原图 |
| **批量下载** | 长按进多选，一次下载或删除多张 |
| **实时取景** | RTSP（554），1×–8× 变焦，拍照 / 录像切档 |
| **拍摄参数** | 读取并修改相机参数（尺寸、画质、ISO、曝光…），分「画质 / 曝光 / 色彩」三档 |
| **本地相册** | 手表通常没有系统相册，这里就是唯一查看口 |
| **看图** | 双指缩放、拖拽、表冠缩放，左右滑动切换 |
| **视频播放** | Media3 硬解，表冠快进快退 |
| **Live 实况** | 「一张 JPG + 一段 MOV」合成 Motion Photo，按 Google 规范写入 |
| **传输队列** | 带进度的后台下载，可中断、可重试 |

## 兼容的相机

判断标准不是品牌，是**相机配套 App 是不是「美拍之家」** —— 那套 App 与相机固件共用同一个方案商（深圳市阿达视，SDK 包名 `com.adse.*`，正是本项目调用的那套）。同一套 App，就是同一套 HTTP 命令与 RTSP 地址。

| 机型 | 状态 |
|---|---|
| 爱国者 D9 Ultra（NT96569 / 4000 万 / 1/1.7"） | ✅ 已在真机验证 |
| 爱国者 E9 Ultra、D11 Ultra、V1 等同代机型 | 🟡 同一套 App 与固件方案，预期可用，**未逐台实测** |
| 其它品牌中同样使用「美拍之家」的相机 | 🟡 同上，欢迎提 Issue 反馈结果 |
| 爱国者 Flow7、T5、DSJ-R6 等运动相机 | ❌ 各有独立 App 与协议，未适配 |
| 其他厂商（如松典「摄想家」、影石、GoPro…） | ❌ 协议不同 |

**三步自查**：① 相机开 Wi-Fi，手机连上热点；② 装官方 App，看名字是不是「美拍之家」；③ 是 → 大概率能用，装上本应用直接试连接。

## 安装

从 [Releases](../../releases) 下载最新 APK：

```bash
adb install -r CamRing-5.11.apk
```

首次使用需要**先在系统设置里连上相机的 Wi-Fi**，App 不负责切网（ColorOS 与 Wear OS 都不允许第三方应用静默切换网络）。

权限只用到网络与前台服务；不需要存储权限（文件写在应用私有目录）。

## 从源码构建

```bash
# JDK 17 + Android SDK（compileSdk 34）
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleDebug
```

产物在 `app/build/outputs/apk/debug/`。release 需自备签名，仓库不含密钥。

| 组件 | 版本 |
|---|---|
| Kotlin / Compose Compiler | 2.0.21 |
| Android Gradle Plugin | 8.5.2 |
| Gradle | 8.9（wrapper 已入库） |
| Compose BOM | 2024.09.03 |
| Wear Compose | foundation 1.3.1 · material3 1.0.0-alpha37 |
| Media3 | 1.4.1（ExoPlayer） |
| minSdk / targetSdk / compileSdk | 26 / 30 / 34 |

> Wear Compose 的 AAR 元数据声明 `minCompileSdk=35`，属构建期约束而非运行时依赖，项目只关掉了 `AarMetadata` 校验。真正的 API 35 符号在编译期就会报错，不会漏到运行时。

## 工程结构

```
app/src/main/java/com/camring/
├── net/       连接与传输：Novatek HTTP 客户端、RTSP、Wi-Fi 绑定、诊断
├── live/      实况合成（Motion Photo 写入）
├── bridge/    反射调用原厂 SDK
├── data/      设置、本地媒体库、缩略图缓存
└── ui/        Compose 界面
    ├── screen/    首页、相册、设置、相机相册、取景、参数、传输、看图、视频
    └── component/ 表冠中枢、弧形 chrome、侧滑导航、缩放图片

sdk/          原厂 SDK 的反编译参考源码（不参与编译，仅供对照）
legacy-view/  早期纯 View 实现（仅归档）
design/       设计稿与逐页截图
docs/         设计纲要、真机实施指南、开发手记
tools/        出包与模拟器脚本
```

## 交互实现

三件事占了大部分调试时间，细节见 [开发手记](docs/开发手记.md)：

- **表冠**：不假设「一格一个事件」。轴值连续累计，除以从事件节奏里学出的步长得到浮点格数；停手后吸附到整项，跨过整格边界才震一次。
- **侧滑返回**：整个导航只有**一个** `SwipeToDismissBox` —— 前景是栈顶、背景是上一层真页面。拖动时下层一直在画，松手后原位接上，没有空帧。
- **圆屏 chrome**：弧形时钟取上半圆 `drawTextOnPath`；页码点是 3dp 圆点、5° 间隔、带亮度衰减；滚动指示器照 `ScrollIndicatorDefaults` 的 50×5dp 几何画成贴边短弧。

## 已知限制

- 只在 D9 Ultra 上验证过；同方案机型需要社区反馈。
- 取景延迟约 1–2 秒（RTSP 缓冲），不适合抓拍。
- 不做：视频地图轨迹、图片裁切、固件升级。
- 侧滑的拖动过程**没有自动化测试**：Robolectric 的合成触摸事件驱动不了 `swipeableV2`，这部分只能真机验。

## 开源与致谢

本项目以 **MIT** 发布（见 [LICENSE](LICENSE)）。站在这些项目肩上：

| 项目 | 用途 | 许可证 |
|---|---|---|
| [Kotlin](https://kotlinlang.org/) · [coroutines](https://github.com/Kotlin/kotlinx.coroutines) | 语言与并发 | Apache-2.0 |
| [Jetpack Compose](https://developer.android.com/jetpack/compose) | 全部界面 | Apache-2.0 |
| [Wear Compose](https://developer.android.com/jetpack/androidx/releases/wear-compose) | 手表设计基线（Surface、SwipeToDismissBox、ScrollIndicator 几何） | Apache-2.0 |
| [Media3 / ExoPlayer](https://github.com/androidx/media) | 视频解码 | Apache-2.0 |
| [OkHttp](https://square.github.io/okhttp/) | 相机 HTTP 接口 | Apache-2.0 |
| [Robolectric](https://robolectric.org/) | 逐页渲染回归 | MIT |
| [JUnit 4](https://junit.org/junit4/) | 单元测试 | EPL-1.0 |

**不在 MIT 覆盖范围内**的部分（原厂 SDK 的 `.so` 与反编译源码、商标）见 [NOTICE](NOTICE)。简言之：`com.camring/**` 是 MIT，原厂二进制与 `sdk/` 仅供互操作研究，商用请自行取得授权。

## 相关文档

| 文档 | 内容 |
|---|---|
| [设计纲要](docs/00-设计纲要.md) | 设备基线、功能映射、Compose 选型论证 |
| [真机实施指南](docs/OPPO-Watch-X2-实施指南.md) | 从零到装上第一版的三步走 |
| [开发手记](docs/开发手记.md) | 38 节完整开发记录：每个 bug 的现象、取证与结论 |
| [设计稿](design/ui-mockup.html) | 三页结构 + 三个二级页的可视化排版 |
