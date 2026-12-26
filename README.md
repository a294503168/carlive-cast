# 极屏投屏 Live（CarLive Cast）

[![License: MIT](https://img.shields.io/badge/License-MIT-2dd4bf.svg)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-38bdf8.svg)
![LAN Only](https://img.shields.io/badge/Network-100%25%20Local%20LAN-10b981.svg)

一款**免费开源、100% 纯局域网运行**的车载浏览器手机投屏与模块化座舱主页软件（原生 Android 端，车机端**无需安装任何软件**，打开车载浏览器即可使用）。

---

## 核心特色

1. **五大清晰独立视图 + 原创模块化车机主页**
   - **主页**：左侧精简竖向座舱导航条 + 主页内嵌实时手机镜像模块 + 独立壁纸/视频视窗 + 自适应影音控制卡与手机车联快捷矩阵（彻底杜绝小屏挤压变形）。
   - **双屏**：手机屏幕镜像紧贴浏览器最左侧，右侧展开视频或壁纸，支持拖拽分隔条调整宽度。
   - **镜像**：全屏实时手机屏幕镜像，**上下按键自动隐藏**（轻点边缘指示条呼出），适应/铺满、贴合比例、贴边双屏、旋转、冻结等收纳至**二级菜单**。
   - **视频**：独立全屏视频播放器（手机本地视频、M3U8/MP4 直播、车机本地选片与 DLNA 视频直推），与壁纸功能彻底分离。
   - **壁纸**：纯净全屏动态壁纸模式，**默认零控件显示**，点击屏幕任意处才在**右侧滑出壁纸与亮度调节面板**。
2. **智能按时间壁纸亮度 + 降亮遮罩 + 时间大小可调**
   - 内置 24 小时行车护眼亮度曲线（日间通透 / 清晨傍晚柔光 / 夜间护眼 / 深夜护眼），同时支持手动**壁纸亮度**与**纯黑降亮遮罩（0%–85%）**调节，夜间行车不刺眼。
   - 支持实时调节壁纸界面**时钟显示开关、日期开关与时间字号大小（50%–180% 滑块 + 快捷档位）**。
   - 手机 App 可挑选本地**视频或图片/GIF**一键设为车机动态壁纸并自动离线缓存至 `IndexedDB`（`≤60MB`），内置 6 套 60fps 离线动态壁纸，边缘随日夜间切换纯黑（`#000000`）/ 纯白（`#FFFFFF`）无缝过渡。
3. **清晰区分「屏幕镜像」与「视频直推 (DLNA)」+ 断联独立续播**
   - **屏幕镜像**：保留系统原生选择（含小米 HyperOS 单应用镜像与整屏镜像），支持 60Hz、编码端自适应分辨率、自由拖动缩放浮窗与车机反向触控。
   - **视频直推（标准 DLNA / UPnP MediaRenderer，免 Root、无需 Shizuku）**：手机在 B站、腾讯视频、爱奇艺、优酷、芒果TV、抖音等 App 点右上角 TV 图标选择 **「极屏影音 · 车载 (DLNA)」** 即可直推视频到车机浏览器。
   - **手机断联独立续播**：车机端优先**独立直连在线片源**并增大 HLS 缓冲，手机切后台、锁屏或彻底断开后浏览器仍独立继续播放当前视频，不会自动跳转其他手机。
4. **常驻后台保活 + 手机车联快捷拉起 + 反向触控**
   - 启动即常驻 `DATA_SYNC` 前台保活，车机主页支持一键切换「控车机 / 控手机后台音乐」。
   - 自动检测并拉起手机已装的**百度 CarLife+、小米 CarWith（动态入口兼容 HyperOS）、华为 HiCar / 荣耀车联、OPPO Car+、vivo Jovi InCar、Flyme Link、亿连、高德/百度/腾讯地图与音乐应用**。
   - 开启手机无障碍服务后，支持车机屏幕直接点击、长按、滑动及返回/主页/多任务按键反向操作手机。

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
2. 点击 **防冻结** 将应用加入电池优化白名单（推荐）；如需车机屏幕点滑控手机，点击 **触控** 开启无障碍服务。
3. 点击 **开始屏幕镜像** 并允许录屏授权（或直接在视频 App 点 TV 图标选择「极屏影音 · 车载 (DLNA)」进行视频直推）。
4. 让车机连接手机热点（或手机连车机 Wi-Fi），在车机浏览器打开 App 显示的局域网地址（例如 `http://192.168.43.1:8080`）。

### 3. 电脑端预览调试车机界面
```powershell
node web-dev/preview-server.mjs
```
浏览器访问 `http://127.0.0.1:8080` 即可体验模拟投屏与全新座舱界面。

---

## 开源声明与协议

- 本项目以 **[MIT License](LICENSE)** 协议完全开源，欢迎自由使用、修改与分发。
- 本项目所有界面与核心代码均为独立编写，完全在本地局域网运行，不连接任何第三方云端服务器，不收集任何用户隐私或屏幕内容。
- 第三方开源依赖声明见 [NOTICE](NOTICE)（包括 `hls.js`、`ZXing Core`、`AndroidX`、`Kotlin` 等，均遵循各自开源协议）。
