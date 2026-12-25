# 极屏投屏 Live（CarLive Cast）

[![License: MIT](https://img.shields.io/badge/License-MIT-2dd4bf.svg)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-38bdf8.svg)
![LAN Only](https://img.shields.io/badge/Network-100%25%20Local%20LAN-10b981.svg)

一款**免费开源、100% 纯局域网运行**的车载浏览器手机投屏与模块化座舱主页软件。手机安装原生 Android App，车机端**无需安装任何软件**，打开车载浏览器即可使用。

---

## 核心特色

1. **原创模块化车机主页 + 一键切换经典双屏 / 全屏**
   - **模块化车机主页**：左侧竖向座舱导航条 + 主页内嵌实时手机投屏模块 + 动态壁纸/座舱时钟模块 + 车载影音播放控制卡 + 手机车联快捷启动矩阵。
   - **经典最左贴边双屏**：一键将手机投屏紧贴浏览器最左侧，右侧展开全能影音播放器或动态壁纸，支持拖拽分隔条与 3 种全屏（整页全屏 / 投屏全屏 / 壁纸与播放器全屏）。
   - **全程不断流**：所有视图共用同一套画面画布与播放器内核，在主页 / 双屏 / 投屏 / 壁纸间切换时投屏与视频均不会中断重连。
2. **类似小米互联的「后台独立虚拟屏投屏」（Shizuku 免 Root）+ 后台常驻不中断**：
   - **独立后台副屏（Shizuku）**：授权 Shizuku 后，可在后台创建独立虚拟显示屏（`displayId > 0`），直接把高德地图、QQ音乐、网易云、B站、CarLife+ 等应用拉起到后台虚拟屏独立运行，车机端触控与导航键精准注入该副屏、**完全不干扰手机前台使用**；车机自由拖动缩放窗口长宽时，后台虚拟屏分辨率即时跟随重塑。
   - **常驻 `DATA_SYNC` 后台保活 + 手机后台音乐控制**：App 启动即开启常驻前台服务（停投也绝不关服），切后台车机视频播放与投屏均不断流；车机主页播放控件支持一键切换「控车机 / 控手机后台音乐」。
   - **自由拖动与缩放窗口**：主页与双屏均支持拖拽调整投屏宽度，并支持一键切为**自由浮窗**（拖顶部自由移动位置、拖右下角自由调整长宽并实时同步分辨率）。
   - **单手重心下移 3 分页手机 App**：顶部留白展示状态，底部三页分级（`投屏 / 车联媒体 / 设置`），操作全部集中在拇指舒适区。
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
├── android-app/                                 # 原生 Android (Kotlin, API 26-35) 工程
│   └── app/src/main/
│       ├── assets/web/                          # 内置车机浏览器端离线网页（HTML/CSS/JS/SW/hls.min.js）
│       └── java/com/carlive/cast/
│           ├── MainActivity.kt                  # 一屏直览手机端主界面（下拉参数/动态壁纸/防冻结/开源声明）
│           ├── CastForegroundService.kt         # mediaProjection|dataSync 双前台保活服务
│           ├── ScreenCaptureEngine.kt           # 抗冻结高帧率截屏与编码端自适应视口分辨率引擎
│           ├── LocalCastServer.kt               # 零外部依赖 HTTP/1.1 + RFC6455 WebSocket + MJPEG + Range 服务器
│           ├── CarTouchAccessibilityService.kt  # 车机反向触控无障碍服务
│           ├── CarLinkLauncher.kt               # 各手机平台车联与导航应用检测启动器
│           ├── MediaRepository.kt               # 手机视频与动态壁纸索引及缩略图缓存
│           └── NetworkUtils.kt                  # 热点 / Wi-Fi / USB 双向局域网地址识别
└── web-dev/
    └── preview-server.mjs                       # 电脑端预览调试服务（Node.js 零依赖仿真）
```

---

## 快速编译与使用

### 1. 编译 Android APK（需要 JDK 17 + Android SDK 35）
```powershell
cd android-app
.\gradlew.bat :app:assembleDebug
```
产物位于：`android-app/app/build/outputs/apk/debug/app-debug.apk`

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
