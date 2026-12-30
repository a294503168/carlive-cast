# 极屏投屏 Live（CarLive Cast）

[![License: MIT](https://img.shields.io/badge/License-MIT-2dd4bf.svg)](LICENSE)
![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-38bdf8.svg)
![LAN Only](https://img.shields.io/badge/Network-100%25%20Local%20LAN-10b981.svg)

一款**免费开源、100% 纯局域网运行**的车载浏览器手机投屏与座舱主页软件（原生 Android 端，车机端**无需安装任何软件**，打开车载浏览器即可自动全屏使用）。

---

## 核心特色（v2.6.0）

1. **官方 Shizuku 驱动 · 安全后台虚拟屏流转（参考开源「易控车机版」· 防冻结 + 独立触控）**
   - **一键授权、真正后台不冻结**：接入官方 **Shizuku API（UserService）**，无需 Root、无需手动输入配对端口与配对码，在手机 App 点一次 **「授权 Shizuku」** 即可创建独立 `Trusted / Always-Unlocked` 后台虚拟屏。
   - B站、高德地图、音乐等 App 直接运行在独立虚拟屏上；手机锁屏、回微信或切回桌面，车机画面仍流畅渲染不冻结，且车机触控直接注入后台虚拟屏 `displayId`，**无需无障碍权限，绝不干扰手机前台**。
   - **多重安全加固**：
     - **零 TCP 端口 / 零 5555 开放**：通过官方 Shizuku 认证 Binder 独占绑定到 `com.carlive.cast`（`daemon=false`，退出自动销毁）。
     - **内存匿名内核管道传帧**：使用 `ParcelFileDescriptor.createPipe()` 在内存中传输高帧率 JPEG 视频流，零文件系统路径、零网络监听、第三方进程无法接入。
     - **零 `/runShell` 任意命令接口**：AIDL 接口严格白名单化，仅允许虚拟屏管理、正则校验后的合法应用包名启动（`ProcessBuilder` 参数数组零 Shell 拼接）及指定虚拟屏的触控与固定导航键。
2. **局域网 6 位安全连接码 + DLNA SSRF 防护**
   - **6 位随机安全连接码（默认开启）**：手机 App 生成加密随机 6 位连接码（支持一键换码与开关），扫码可自动免输配对并立即从地址栏擦除参数；手动输入配备车载大号数字键盘与 **每 IP 连续输错 5 次锁定 30 秒** 防暴力破解限流，验证后签发 `HttpOnly; SameSite=Strict` 会话凭证。
   - **DLNA 中转 SSRF 防护**：中转代理逐跳拦截 `127.0.0.0/8`、`::1`、`0.0.0.0`、`169.254.0.0/16` 与非 HTTP(S) 协议。
3. **DLNA 视频直推一键命名收藏 + 右侧随时切换**
   - 在 B站、腾讯、爱奇艺、优酷、芒果TV 等 App 点 TV 图标投屏至 **「极屏影音 · 车载 (DLNA)」** 后，点击播放器顶部 **「★ 保存推流」** 自定义名称与标签收藏。
   - 收藏后同步出现在 **右侧悬浮「★ 推流」快速切换条** 与 **右侧片单「★ 收藏推流」标签页**，支持一键切换、重命名与删除，手机断联仍可独立直连播放。
4. **关于小米 CarWith（`com.miui.carlink`）的诚实说明与适配**
   - 经对 `com.miui.carlink` 4.x 与真机实测确认：CarWith 车机主桌面受系统签名权限（`START_CARLINKSERVICE`）与 7 通道加密握手保护，普通第三方应用无法直接渲染其车机主界面，仅可调起导出的手机设置/连接页（需开启小米「后台弹出界面」）。
   - 如需将任意手机应用独立投到车机后台播放，请直接使用本软件的 **Shizuku「后台流转(防冻结)」**。
5. **极简车载 HMI：左侧主控栏收缩左下角悬浮球 + 自动全屏 + 纯净智能壁纸**
   - 全站唯一左侧主控栏自动收缩为 **左下角 72px 悬浮球**；打开自动全屏；全局 `100% / 115% / 130%` 车规级大按键；纯净动态壁纸零播放控件，支持按时间自动护眼亮度、降亮遮罩（`0–85%`）与可调字号时钟（`50%–180%`）。

---

## 快速编译与使用

### 1. 编译 Android APK（JDK 17 + Android SDK 35）
```powershell
cd android-app
.\gradlew.bat :app:assembleDebug
```
产物位于：`android-app/app/build/outputs/apk/debug/app-debug.apk`

### 2. 使用 Shizuku 后台虚拟屏流转（3 步极简）
1. 手机安装并启动 **Shizuku**（无线调试或 Root 模式均可），打开「**极屏投屏**」。
2. 点 **「点此授权Shizuku」** → 弹窗点 **「始终允许」**。
3. 点 **「后台流转(防冻结)」**（或在车机网页「车联」面板点击任意应用），B站 / 高德地图 / 音乐即在独立后台虚拟屏全速运行，手机锁屏或切其他应用互不冻结。

---

## 开源声明与协议

- 本项目以 **[MIT License](LICENSE)** 协议完全开源，100% 本地局域网运行，零云端服务器、零隐私收集。
- 第三方开源依赖声明见 [NOTICE](NOTICE)（`Shizuku API`、`hls.js`、`ZXing Core`、`AndroidX`、`Kotlin` 等）；后台虚拟屏思路致谢开源社区 `scrcpy` 与 `eiyooooo/Easycontrol_For_Car`。
