# 极屏投屏 Live · HarmonyOS NEXT（鸿蒙原生版 API 12+）

本目录为 **HarmonyOS NEXT（纯血鸿蒙 5.0+ / API 12+，Stage 模型，ArkTS + C++ NAPI）** 原生工程，与 Android 版共用同一套车机浏览器端离线座舱网页（`entry/src/main/resources/rawfile/web/`）。

> **版本选择说明**：
> - **HarmonyOS 3.x / 4.x 手机**：直接安装本仓库 Release 中的 Android `.apk` 即可（已内置华为 HiCar 拉起支持）。
> - **HarmonyOS NEXT（5.0+ 纯血鸿蒙）手机**：无法安装 `.apk`，请使用本目录下的 `harmony-app` 工程在 DevEco Studio 中一键编译签名安装 `.hap`。

---

## 模块结构

```text
harmony-app/
├── build-profile.json5                                # compatibleSdkVersion: "5.0.0(12)", HarmonyOS
├── AppScope/app.json5                                 # bundleName: com.carlive.cast
└── entry/src/main/
    ├── module.json5                                   # 权限、querySchemes 与 dataTransfer 长时任务
    ├── cpp/
    │   ├── CMakeLists.txt                             # 链接 native_avscreen_capture / pixelmap / image_packer
    │   ├── screen_capture_napi.cpp                    # OH_AVScreenCapture 原始流捕获 + 视口缩放 + 硬件 JPEG 编码
    │   └── types/libcarlive_capture/index.d.ts        # ArkTS NAPI 类型声明
    ├── ets/
    │   ├── entryability/EntryAbility.ets              # Stage 模型主 Ability 与沉浸深色状态栏
    │   ├── model/CastModels.ets                       # 严格类型 ArkTS 模型定义
    │   ├── service/
    │   │   ├── LocalCastServer.ets                    # 纯 ArkTS HTTP/1.1 + RFC6455 WS + MJPEG + HTTP 206 + DLNA SOAP
    │   │   ├── DlnaCastReceiver.ets                   # 纯 ArkTS 标准 UPnP/DLNA MediaRenderer（直连优先断联续播）
    │   │   ├── BackgroundKeepAlive.ets                # BackgroundMode.DATA_TRANSFER 后台长时保活
    │   │   ├── NetworkUtils.ets                       # Wi-Fi / 热点局域网 IPv4 识别
    │   │   ├── MediaRepository.ets                    # 手机视频与动态壁纸共享管理
    │   │   ├── HarmonyCarLinkLauncher.ets             # 华为 HiCar / 花瓣地图 / 高德 / 音乐 / B站 快捷拉起
    │   │   └── CastRuntime.ets                        # 运行时协调中心
    │   └── pages/Index.ets                            # 4 卡片紧凑 ArkUI 主界面（原生 QRCode + 60Hz 下拉 + 视频直推）
    └── resources/rawfile/web/                         # 与 Android 共用的车机端完整网页（含离线 hls.min.js）
```

---

## 在 DevEco Studio 中编译安装（3 步）

1. 安装 **DevEco Studio 5.0+**（包含 HarmonyOS NEXT API 12+ SDK 及 C++ NDK 工具链）。
2. 打开 `carlive-cast/harmony-app` 目录，等待 `ohpm` 与 CMake 同步完成。
3. 使用数据线连接鸿蒙手机（开启开发者选项与 USB 调试）：
   - 点击 `File -> Project Structure -> Signing Configs` 勾选 **Automatically generate signature** 登录华为开发者账号自动签名。
   - 点击右上角 **Run (`entry`)** 即可编译生成 `.hap` 并安装到手机。

## 同步车机网页端更新

如果修改了 `android-app/app/src/main/assets/web/` 下的车机端网页，在仓库根目录运行：

```powershell
.\scripts\sync-web-assets.ps1
```

即可一键同步到 `harmony-app/entry/src/main/resources/rawfile/web/`。

## 已知平台差异说明

- 鸿蒙 NEXT 系统级安全模型不允许第三方普通应用全局注入跨应用触摸事件，因此车机端反向触控操作在鸿蒙版上会给出清晰提示；屏幕镜像（`OH_AVScreenCapture`）、60Hz/自适应分辨率、DLNA 视频直推（手机断联车机继续播）、手机本地视频与离线动态壁纸、后台 `DATA_TRANSFER` 保活及 HiCar/导航拉起均完整支持。
