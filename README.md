# 极屏投屏 Live（CarLive Cast）

[![License: MIT](https://img.shields.io/badge/License-MIT-2dd4bf.svg)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-38bdf8.svg)
![HarmonyOS NEXT](https://img.shields.io/badge/HarmonyOS%20NEXT-5.0%2B%20(API%2012%2B)-0ea5e9.svg)
![LAN Only](https://img.shields.io/badge/Network-100%25%20Local%20LAN-10b981.svg)

一款**免费开源、100% 纯局域网运行**的车载浏览器手机投屏与模块化座舱主页软件，同时提供 **Android 原生版（含 HarmonyOS 3/4 兼容）** 与 **HarmonyOS NEXT（纯血鸿蒙 5.0+ API 12+ ArkTS + C++ NAPI）原生版**。车机端**无需安装任何软件**，打开车载浏览器即可使用。

---

## 核心特色

1. **原创模块化车机主页 + 一键切换经典双屏 / 全屏**
   - **模块化车机主页**：左侧竖向座舱导航条 + 主页内嵌实时手机投屏模块 + 动态壁纸/座舱时钟模块 + 车载影音播放控制卡 + 手机车联快捷启动矩阵。
   - **经典最左贴边双屏**：一键将手机投屏紧贴浏览器最左侧，右侧展开全能影音播放器或动态壁纸，支持拖拽分隔条与 3 种全屏（整页全屏 / 投屏全屏 / 壁纸与播放器全屏）。
   - **全程不断流**：所有视图共用同一套画面画布与播放器内核，在主页 / 双屏 / 投屏 / 壁纸间切换时投屏与视频均不会中断重连。
2. **清晰区分「屏幕镜像」与「视频直推 (DLNA)」+ 多手机接力与断联续播**：
   - **屏幕镜像**：保留系统原生选择（含小米 HyperOS 单应用镜像与整屏镜像），支持 60Hz、自适应分辨率、自由拖动缩放浮窗与车机反向触控。
   - **视频直推（标准 DLNA / UPnP MediaRenderer，免 Root、无需 Shizuku）**：本机或同局域网/热点的**任意其他手机（安卓/iPhone 均免装 App）**在 B站、腾讯视频、爱奇艺、优酷、芒果TV、抖音等 App 点右上角 TV 图标选择 **「极屏影音 · 车载 (DLNA)」** 即可直推视频到车机浏览器。
   - **手机断联视频照常播放 + 多手机无缝切机**：车机端优先**直连在线片源**（不经手机中转，仅在跨域/无直连网络时自动回退手机局域网桥接）；手机切后台、锁屏甚至完全断联时，视频仍持续播放不中断，且车机端支持**不刷新页面、不中断视频**一键切换/自动接力连接车内其他手机（支持局域网自动扫描）。
   - **常驻 `DATA_SYNC` 后台保活 + 手机后台音乐控制**：App 启动即开启常驻前台服务，车机主页播放控件支持一键切换「控车机 / 控手机后台音乐」。
   - **一屏紧凑手机 App 界面**：4 张紧凑卡片一屏直览（二维码+地址、清晰度/60Hz/画质下拉、视频直推状态+动态壁纸/片单、车联快捷拉起）。
3. **离线动态壁纸与纯黑/纯白边缘过渡**
   - 手机 App 可直接挑选手机本地**视频或图片/GIF**一键设为车机动态壁纸，自动离线缓存至车机 `IndexedDB`（`≤60MB`），停止投屏或断连时自动保留纯壁纸界面且断联提示 4 秒后自动隐藏。
   - 内置 6 套 60fps 离线座舱壁纸（极光座舱、星际跃迁、赛博声波、流体熔岩、星尘脉冲、极简时钟），随夜间/日间模式切换**最边缘纯黑（`#000000`）/ 纯白（`#FFFFFF`）无缝过渡**，壁纸画面纯净不显示文件名。
4. **手机车联拉起 + 车机反向触控**
   - 自动检测并一键拉起手机已装的**百度 CarLife+、小米 CarWith、华为 HiCar / 荣耀车联、OPPO Car+、vivo Jovi InCar、Flyme Link、亿连、Android Auto、高德/百度/腾讯地图与主流音乐应用**。
   - 手机开启无障碍服务后，可在车机浏览器中直接点击、长按、滑动及使用返回/主页/多任务键反向操控手机。
5. **双向局域网连接 & 手机本地视频免流量直推**
   - 同时支持**车机连手机热点**与**手机连车机 Wi-Fi**，手机端一屏单页紧凑排版 + 下拉菜单即调。
   - 内置 HTTP 206 断点续传媒体服务与离线 `hls.min.js`，支持播放手机本地视频、MP4/M3U8 直播源、M3U 批量导入及手机一键推链。

---

## 目录结构

```text
carlive-cast/
├── LICENSE                                      # MIT 开源协议
├── NOTICE                                       # 第三方开源组件声明
├── android-app/                                 # 原生 Android (Kotlin, API 26-35，亦兼容 HarmonyOS 3/4) 工程
│   └── app/src/main/
│       ├── assets/web/                          # 内置车机浏览器端离线网页（HTML/CSS/JS/SW/hls.min.js）
│       └── java/com/carlive/cast/
│           ├── MainActivity.kt                  # 一屏直览手机端主界面（下拉参数/视频直推/动态壁纸/防冻结/开源声明）
│           ├── DlnaCastReceiver.kt              # 零依赖标准 UPnP/DLNA MediaRenderer 接收端（支持视频App直推）
│           ├── CastForegroundService.kt         # mediaProjection|dataSync 双前台常驻保活服务
│           ├── PhoneMediaController.kt          # 手机后台音乐媒体键控制桥接
│           ├── ScreenCaptureEngine.kt           # 抗冻结高帧率截屏与编码端自适应视口分辨率引擎
│           ├── LocalCastServer.kt               # 零外部依赖 HTTP/1.1 + RFC6455 WebSocket + DLNA SOAP + Range 服务器
│           ├── CarTouchAccessibilityService.kt  # 车机反向触控无障碍服务
│           ├── CarLinkLauncher.kt               # 各手机平台车联（含小米 CarWith 动态入口）与导航应用启动器
│           ├── MediaRepository.kt               # 手机视频与动态壁纸索引及缩略图缓存
│           └── NetworkUtils.kt                  # 热点 / Wi-Fi / USB 双向局域网地址识别
├── harmony-app/                                 # 原生 HarmonyOS NEXT (5.0+ API 12+, Stage 模型, ArkTS + C++ NAPI) 工程
│   └── entry/src/main/
│       ├── cpp/screen_capture_napi.cpp          # OH_AVScreenCapture + OH_PixelmapNative + OH_ImagePackerNative 硬件编码
│       ├── ets/
│       │   ├── service/LocalCastServer.ets      # 纯 ArkTS HTTP/1.1 + WebSocket + MJPEG + HTTP 206 + DLNA SOAP
│       │   ├── service/DlnaCastReceiver.ets     # 纯 ArkTS UPnP/DLNA 接收端（优先直连，手机断联续播）
│       │   ├── service/BackgroundKeepAlive.ets  # DATA_TRANSFER 后台长时任务保活
│       │   └── pages/Index.ets                  # 4 卡片紧凑 ArkUI 原生界面（内置 QRCode、60Hz、HiCar/花瓣地图拉起）
│       └── resources/rawfile/web/               # 与 Android 共用的车机端完整网页
├── scripts/
│   └── sync-web-assets.ps1                      # 车机网页端资产同步脚本（Android -> HarmonyOS）
└── web-dev/
    └── preview-server.mjs                       # 电脑端预览调试服务（Node.js 零依赖仿真）
```

---

## 快速编译与使用

### 1. 编译 Android APK（需要 JDK 17 + Android SDK 35，亦兼容 HarmonyOS 3/4）
```powershell
cd android-app
.\gradlew.bat :app:assembleDebug
```
产物位于：`android-app/app/build/outputs/apk/debug/app-debug.apk`

### 2. 编译 HarmonyOS NEXT HAP（纯血鸿蒙 5.0+，需要 DevEco Studio 5.0+ / API 12+ SDK）
1. 用 **DevEco Studio 5.0+** 打开 `harmony-app/` 目录；
2. 在 `File -> Project Structure -> Signing Configs` 勾选自动签名并连接鸿蒙手机；
3. 点击运行（Run `entry`）或 `Build -> Build Hap(s)`，详见 [harmony-app/README.md](harmony-app/README.md)。

### 2. 手机与车机连接步骤
1. 安装 APK 并打开「**极屏投屏**」。
2. 点击 **防冻结** 将应用加入电池优化白名单（推荐，避免小米/华为/OPPO/vivo 后台冻结）；如需车机屏幕点滑控手机，点击 **触控** 开启无障碍服务。
3. 点击 **开始手机投屏** 并允许录屏授权。
4. 让车机连接手机热点（或手机连车机 Wi-Fi），在车机浏览器打开 App 显示的局域网地址（例如 `http://192.168.43.1:8080`）。

### 3. 电脑端预览调试车机界面
```powershell
node web-dev/preview-server.mjs
```
浏览器访问 `http://127.0.0.1:8080` 即可体验模拟投屏与模块化车机主页。

---

## 开源声明与协议

- 本项目以 **[MIT License](LICENSE)** 协议完全开源，欢迎自由使用、修改与分发。
- 本项目所有界面与核心代码均为独立编写，完全在本地局域网运行，不连接任何第三方云端服务器，不收集任何用户隐私或屏幕内容。
- 第三方开源依赖声明见 [NOTICE](NOTICE)（包括 `hls.js`、`ZXing Core`、`AndroidX`、`Kotlin` 等，均遵循各自开源协议）。
