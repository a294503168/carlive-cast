import { common } from '@kit.AbilityKit';
import { pasteboard } from '@kit.BasicServicesKit';
import { photoAccessHelper } from '@kit.MediaLibraryKit';
import { picker } from '@kit.CoreFileKit';
import { promptAction } from '@kit.ArkUI';
import { CastRuntime } from '../service/CastRuntime';
import { NetworkUtils } from '../service/NetworkUtils';
import { HarmonyCarLinkLauncher } from '../service/HarmonyCarLinkLauncher';
import { CarLinkAppItem, CastConfig, LanAddress, LocalMediaItem, RuntimeSnapshot } from '../model/CastModels';

const RES_VALUES: Array<number> = [0, 480, 540, 720, 1080];
const RES_LABELS: Array<string> = ['自动适配界面', '480p 省流', '540p 流畅', '720p 高清', '1080p 超清'];
const FPS_VALUES: Array<number> = [15, 24, 30, 45, 60];
const FPS_LABELS: Array<string> = ['15Hz', '24Hz', '30Hz', '45Hz', '60Hz 丝滑'];
const QUAL_VALUES: Array<number> = [70, 85, 92];
const QUAL_LABELS: Array<string> = ['70% 流畅', '85% 高清', '92% 原画'];

@Entry
@Component
struct Index {
  @State snapshot: RuntimeSnapshot = CastRuntime.currentSnapshot();
  @State lanList: Array<LanAddress> = [];
  @State selectedLanIdx: number = 0;
  @State selectedUrl: string = 'http://192.168.43.1:8080';
  @State primaryLabel: string = '请开启手机热点或连入车机 Wi-Fi';
  @State portText: string = '8080';
  @State videoCount: number = 0;
  @State wallpapers: Array<LocalMediaItem> = [];
  @State carLinkApps: Array<CarLinkAppItem> = [];
  @State showPushSheet: boolean = false;
  @State pushTitleInput: string = '';
  @State pushUrlInput: string = '';

  private runtimeListener: (snap: RuntimeSnapshot) => void = (snap: RuntimeSnapshot) => {
    this.snapshot = snap;
  };

  aboutToAppear(): void {
    const ctx = getContext(this) as common.UIAbilityContext;
    CastRuntime.init(ctx).then(() => {
      this.portText = String(CastRuntime.prefs.getPort());
      this.refreshNetwork();
      this.refreshMedia();
      this.carLinkApps = HarmonyCarLinkLauncher.scanApps();
    }).catch(() => {});
    CastRuntime.addListener(this.runtimeListener);
  }

  aboutToDisappear(): void {
    CastRuntime.removeListener(this.runtimeListener);
  }

  private toast(msg: string): void {
    try {
      promptAction.showToast({ message: msg, duration: 2200 });
    } catch (_err) {}
  }

  private refreshNetwork(cycleIfMultiple: boolean = false): void {
    const prevLen = this.lanList.length;
    const fresh = NetworkUtils.discoverLanAddresses();
    if (cycleIfMultiple && fresh.length > 1 && fresh.length === prevLen) {
      this.selectedLanIdx = (this.selectedLanIdx + 1) % fresh.length;
    } else if (this.selectedLanIdx >= fresh.length) {
      this.selectedLanIdx = 0;
    }
    this.lanList = fresh;
    const port = CastRuntime.prefs.getPort();
    if (fresh.length === 0) {
      this.selectedUrl = `http://192.168.43.1:${port}`;
      this.primaryLabel = '未检测到热点或 Wi-Fi，请开启热点或连接车机 Wi-Fi';
    } else {
      const addr = fresh[this.selectedLanIdx];
      this.selectedUrl = `http://${addr.ip}:${port}`;
      const suffix = fresh.length > 1 ? `（${this.selectedLanIdx + 1}/${fresh.length}）` : '';
      this.primaryLabel = `${addr.label}${suffix}`;
    }
  }

  private refreshMedia(): void {
    this.videoCount = CastRuntime.mediaRepo.listVideos().length;
    this.wallpapers = CastRuntime.mediaRepo.listWallpapers();
  }

  private copyUrl(): void {
    try {
      const data = pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN, this.selectedUrl);
      pasteboard.getSystemPasteboard().setDataSync(data);
      this.toast(`已复制：${this.selectedUrl}`);
    } catch (_err) {
      this.toast(`当前地址：${this.selectedUrl}`);
    }
  }

  private async pickWallpaper(isVideo: boolean): Promise<void> {
    try {
      const photoPicker = new photoAccessHelper.PhotoViewPicker();
      const opts = new photoAccessHelper.PhotoSelectOptions();
      opts.MIMEType = isVideo
        ? photoAccessHelper.PhotoViewMIMETypes.VIDEO_TYPE
        : photoAccessHelper.PhotoViewMIMETypes.IMAGE_TYPE;
      opts.maxSelectNumber = 5;
      const result = await photoPicker.select(opts);
      if (result.photoUris.length === 0) return;
      for (let i = 0; i < result.photoUris.length; i++) {
        CastRuntime.prefs.addWallpaperUri(result.photoUris[i]);
      }
      this.refreshMedia();
      CastRuntime.notifyMediaChanged();
      if (this.wallpapers.length > 0) {
        CastRuntime.pushWallpaperToCar(this.wallpapers[0]);
        this.toast(`已设为车机动态壁纸：${this.wallpapers[0].title}`);
      }
    } catch (_err) {
      this.toast('已取消壁纸选择');
    }
  }

  private async pickLocalVideos(): Promise<void> {
    try {
      const docPicker = new picker.DocumentViewPicker();
      const opts = new picker.DocumentSelectOptions();
      opts.maxSelectNumber = 10;
      const uris = await docPicker.select(opts);
      if (uris.length === 0) return;
      for (let i = 0; i < uris.length; i++) {
        CastRuntime.prefs.addVideoUri(uris[i]);
      }
      this.refreshMedia();
      CastRuntime.notifyMediaChanged();
      this.toast(`已添加 ${uris.length} 个视频到车机片单`);
    } catch (_err) {
      this.toast('已取消视频选择');
    }
  }

  private showDlnaHelp(): void {
    AlertDialog.show({
      title: '视频直推 (DLNA) 与 屏幕镜像 区别',
      message:
        '• 屏幕镜像：把鸿蒙手机当前屏幕通过 OH_AVScreenCapture 实时镜像到车机浏览器，适合导航/微信/车联。\n' +
        '• 视频直推 (DLNA)：把视频软件的在线片源直推给车机播放器独立播放。\n\n' +
        '使用步骤：\n' +
        '1. 车机浏览器打开上方局域网地址\n' +
        '2. 在本机或同局域网其他手机打开 B站/腾讯/爱奇艺/优酷/抖音\n' +
        `3. 点右上角 TV 图标选择「${this.snapshot.dlna.deviceName}」\n` +
        '4. 车机浏览器优先独立直连片源：手机切后台、息屏甚至断开连接，车机视频依然持续播放！',
      confirm: { value: '我知道了', action: () => {} }
    });
  }

  private showOpenSourceDialog(): void {
    AlertDialog.show({
      title: '极屏投屏 Live v2.2.2 鸿蒙版 · 开源声明',
      message:
        '本软件为免费开源项目，遵循 MIT License 开源协议。\n' +
        'GitHub：https://github.com/a294503168/carlive-cast\n\n' +
        '鸿蒙版特性：\n' +
        '• 纯 HarmonyOS NEXT (API 12+) Stage 模型原生 ArkTS + C++ NAPI 实现\n' +
        '• 100% 本地局域网运行，零云端服务器、零隐私上传\n' +
        '• 内置标准 DLNA 视频直推（支持手机断联续播）与原生 ArkUI 界面\n\n' +
        '第三方开源致谢：hls.js (Apache-2.0)',
      confirm: { value: '确定', action: () => {} }
    });
  }

  private resIndex(): number {
    const idx = RES_VALUES.indexOf(this.snapshot.config.maxSide);
    return idx >= 0 ? idx : 0;
  }

  private fpsIndex(): number {
    const idx = FPS_VALUES.indexOf(this.snapshot.config.fps);
    return idx >= 0 ? idx : 2;
  }

  private qualIndex(): number {
    if (this.snapshot.config.quality <= 76) return 0;
    if (this.snapshot.config.quality >= 89) return 2;
    return 1;
  }

  build() {
    Stack() {
      Scroll() {
        Column({ space: 10 }) {
          // ==================== Header Brand Row ====================
          Row() {
            Text('极屏投屏 Live')
              .fontSize(20)
              .fontWeight(FontWeight.Bold)
              .fontColor('#F1F5F9')
              .layoutWeight(1)

            Text('开源声明')
              .fontSize(12)
              .fontColor('#94A3B8')
              .padding({ left: 8, right: 10, top: 4, bottom: 4 })
              .onClick(() => this.showOpenSourceDialog())

            Text(`${this.snapshot.serverRunning ? '鸿蒙常驻' : '未启动'} · ${this.snapshot.clientCount} 台车机`)
              .fontSize(11.5)
              .fontWeight(FontWeight.Bold)
              .fontColor('#2DD4BF')
              .backgroundColor('#102431')
              .border({ width: 1, color: '#1F4E5F' })
              .borderRadius(14)
              .padding({ left: 10, right: 10, top: 4, bottom: 4 })
          }
          .width('100%')
          .padding({ bottom: 2 })

          // ==================== Card 1: Screen Mirror + Native QRCode + LAN URL ====================
          Column({ space: 10 }) {
            Row({ space: 12 }) {
              QRCode(this.selectedUrl)
                .width(92)
                .height(92)
                .color('#0B1520')
                .backgroundColor('#FFFFFF')
                .padding(4)
                .borderRadius(10)

              Column({ space: 4 }) {
                Text(this.snapshot.mirrorActive
                  ? `屏幕镜像中 · ${this.snapshot.captureWidth}×${this.snapshot.captureHeight}`
                  : '屏幕镜像待开启')
                  .fontSize(15)
                  .fontWeight(FontWeight.Bold)
                  .fontColor('#F8FAFC')
                  .width('100%')

                Text(this.snapshot.mirrorActive
                  ? `上限 ${this.snapshot.config.fps}Hz · 画质 ${this.snapshot.config.quality}%（鸿蒙原生捕获）`
                  : `端口 ${this.snapshot.port} 已常驻（支持屏幕镜像与视频直推）`)
                  .fontSize(11.5)
                  .fontColor('#94A3B8')
                  .maxLines(1)
                  .textOverflow({ overflow: TextOverflow.Ellipsis })
                  .width('100%')

                Text(this.selectedUrl)
                  .fontSize(13.5)
                  .fontWeight(FontWeight.Bold)
                  .fontColor('#2DD4BF')
                  .maxLines(1)
                  .width('100%')
                  .onClick(() => this.copyUrl())

                Row({ space: 6 }) {
                  Button('复制')
                    .height(30)
                    .fontSize(11.5)
                    .fontColor('#F1F5F9')
                    .backgroundColor('#162436')
                    .border({ width: 1, color: '#2DD4BF' })
                    .borderRadius(15)
                    .onClick(() => this.copyUrl())

                  Button('刷新/切IP')
                    .height(30)
                    .fontSize(11.5)
                    .fontColor('#2DD4BF')
                    .backgroundColor('#162436')
                    .border({ width: 1, color: '#26384E' })
                    .borderRadius(15)
                    .onClick(() => {
                      this.refreshNetwork(true);
                      this.toast(`当前地址：${this.selectedUrl}`);
                    })
                }
                .margin({ top: 4 })
              }
              .layoutWeight(1)
            }
            .width('100%')

            Text(this.primaryLabel)
              .fontSize(11)
              .fontColor('#64748B')
              .width('100%')

            Button(this.snapshot.mirrorActive ? '停止屏幕镜像' : '开始屏幕镜像')
              .width('100%')
              .height(46)
              .fontSize(15)
              .fontWeight(FontWeight.Bold)
              .fontColor(this.snapshot.mirrorActive ? '#FFFFFF' : '#041317')
              .backgroundColor(this.snapshot.mirrorActive ? '#F43F5E' : '#2DD4BF')
              .borderRadius(23)
              .onClick(async () => {
                if (this.snapshot.mirrorActive) {
                  CastRuntime.stopScreenMirror();
                  this.toast('已停止屏幕镜像（车机保留壁纸/视频直推，不中断播放）');
                } else {
                  const ok = await CastRuntime.startScreenMirror();
                  this.toast(ok ? '已请求鸿蒙屏幕镜像，请在系统弹窗允许共享' : '屏幕镜像初始化失败');
                }
              })
          }
          .width('100%')
          .padding(14)
          .backgroundColor('#0D1724')
          .border({ width: 1, color: '#1B2D42' })
          .borderRadius(18)

          // ==================== Card 2: Mirror Quality Dropdowns (60Hz / Auto) + Port + KeepAlive ====================
          Column({ space: 10 }) {
            Text('屏幕镜像参数与后台保活')
              .fontSize(14.5)
              .fontWeight(FontWeight.Bold)
              .fontColor('#F8FAFC')
              .width('100%')

            Row({ space: 8 }) {
              Column({ space: 4 }) {
                Text('清晰度').fontSize(11).fontColor('#94A3B8').width('100%')
                Select(RES_LABELS.map((label: string): SelectOption => ({ value: label })))
                  .selected(this.resIndex())
                  .value(RES_LABELS[this.resIndex()])
                  .font({ size: 12 })
                  .fontColor('#F1F5F9')
                  .selectedOptionFontColor('#2DD4BF')
                  .backgroundColor('#132132')
                  .borderRadius(10)
                  .width('100%')
                  .onSelect((index: number) => {
                    const cur = this.snapshot.config;
                    CastRuntime.updateConfig(new CastConfig(RES_VALUES[index], cur.fps, cur.quality));
                  })
              }.layoutWeight(1)

              Column({ space: 4 }) {
                Text('帧率 (Hz)').fontSize(11).fontColor('#94A3B8').width('100%')
                Select(FPS_LABELS.map((label: string): SelectOption => ({ value: label })))
                  .selected(this.fpsIndex())
                  .value(FPS_LABELS[this.fpsIndex()])
                  .font({ size: 12 })
                  .fontColor('#F1F5F9')
                  .selectedOptionFontColor('#2DD4BF')
                  .backgroundColor('#132132')
                  .borderRadius(10)
                  .width('100%')
                  .onSelect((index: number) => {
                    const cur = this.snapshot.config;
                    CastRuntime.updateConfig(new CastConfig(cur.maxSide, FPS_VALUES[index], cur.quality));
                  })
              }.layoutWeight(1)

              Column({ space: 4 }) {
                Text('画质压缩').fontSize(11).fontColor('#94A3B8').width('100%')
                Select(QUAL_LABELS.map((label: string): SelectOption => ({ value: label })))
                  .selected(this.qualIndex())
                  .value(QUAL_LABELS[this.qualIndex()])
                  .font({ size: 12 })
                  .fontColor('#F1F5F9')
                  .selectedOptionFontColor('#2DD4BF')
                  .backgroundColor('#132132')
                  .borderRadius(10)
                  .width('100%')
                  .onSelect((index: number) => {
                    const cur = this.snapshot.config;
                    CastRuntime.updateConfig(new CastConfig(cur.maxSide, cur.fps, QUAL_VALUES[index]));
                  })
              }.layoutWeight(1)
            }
            .width('100%')

            Row({ space: 8 }) {
              Text('端口').fontSize(12).fontColor('#94A3B8')
              TextInput({ text: this.portText })
                .type(InputType.Number)
                .maxLength(5)
                .width(72)
                .height(34)
                .fontSize(13)
                .fontColor('#F1F5F9')
                .backgroundColor('#132132')
                .borderRadius(8)
                .onChange((val: string) => {
                  this.portText = val;
                })

              Button('改端口')
                .height(34)
                .fontSize(11.5)
                .fontColor('#CBD5E1')
                .backgroundColor('#162436')
                .border({ width: 1, color: '#26384E' })
                .borderRadius(17)
                .onClick(async () => {
                  const p = parseInt(this.portText.trim(), 10);
                  if (isNaN(p) || p < 1024 || p > 65535) {
                    this.toast('请输入 1024~65535 的端口');
                    return;
                  }
                  const ok = await CastRuntime.restartServer(p);
                  this.refreshNetwork(false);
                  this.toast(ok ? `服务已切换至端口 ${p}` : `端口 ${p} 启动失败`);
                })

              Blank()

              Text(this.snapshot.keepAliveActive ? '后台保活:已开' : '后台保活:待启')
                .fontSize(11.5)
                .fontColor(this.snapshot.keepAliveActive ? '#34D399' : '#FB7185')
                .padding({ left: 10, right: 10, top: 6, bottom: 6 })
                .backgroundColor('#132132')
                .borderRadius(16)
            }
            .width('100%')
          }
          .width('100%')
          .padding(14)
          .backgroundColor('#0D1724')
          .border({ width: 1, color: '#1B2D42' })
          .borderRadius(18)

          // ==================== Card 3: DLNA Video Push + Dynamic Wallpapers + Shared Videos ====================
          Column({ space: 10 }) {
            // DLNA Status Strip
            Row({ space: 8 }) {
              Column({ space: 2 }) {
                Text(this.snapshot.dlna.running
                  ? (this.snapshot.dlna.transportState === 'PLAYING' && this.snapshot.dlna.currentTitle.length > 0
                    ? `视频直推中：${this.snapshot.dlna.currentTitle}`
                    : '视频直推接收已就绪 (DLNA)')
                  : '视频直推接收已关闭')
                  .fontSize(12.5)
                  .fontWeight(FontWeight.Bold)
                  .fontColor(this.snapshot.dlna.running ? '#2DD4BF' : '#94A3B8')
                  .maxLines(1)
                  .textOverflow({ overflow: TextOverflow.Ellipsis })
                  .width('100%')

                Text(`在视频App点TV图标选「${this.snapshot.dlna.deviceName}」，断联也能继续播`)
                  .fontSize(11)
                  .fontColor('#94A3B8')
                  .maxLines(1)
                  .textOverflow({ overflow: TextOverflow.Ellipsis })
                  .width('100%')
              }
              .layoutWeight(1)

              Button(this.snapshot.dlna.running ? '视频直推:开' : '视频直推:关')
                .height(30)
                .fontSize(11)
                .fontColor(this.snapshot.dlna.running ? '#34D399' : '#FB7185')
                .backgroundColor('#132132')
                .border({ width: 1, color: '#1F4E5F' })
                .borderRadius(15)
                .onClick(() => {
                  CastRuntime.setDlnaEnabled(!this.snapshot.dlna.running);
                })

              Button('?')
                .width(30)
                .height(30)
                .fontSize(12)
                .fontColor('#94A3B8')
                .backgroundColor('#132132')
                .borderRadius(15)
                .onClick(() => this.showDlnaHelp())
            }
            .width('100%')
            .padding({ left: 10, right: 8, top: 8, bottom: 8 })
            .backgroundColor('#111D2D')
            .borderRadius(12)

            Row() {
              Text('动态壁纸与车机播放')
                .fontSize(14.5)
                .fontWeight(FontWeight.Bold)
                .fontColor('#F8FAFC')
                .layoutWeight(1)
              Text(`共享视频 ${this.videoCount} 个`)
                .fontSize(11.5)
                .fontColor('#2DD4BF')
            }
            .width('100%')

            Row({ space: 8 }) {
              Button('选视频当壁纸')
                .layoutWeight(1)
                .height(38)
                .fontSize(12.5)
                .fontWeight(FontWeight.Bold)
                .fontColor('#041317')
                .backgroundColor('#2DD4BF')
                .borderRadius(19)
                .onClick(() => this.pickWallpaper(true))

              Button('选图片/GIF壁纸')
                .layoutWeight(1)
                .height(38)
                .fontSize(12.5)
                .fontColor('#C4B5FD')
                .backgroundColor('#162436')
                .border({ width: 1, color: '#38BDF8' })
                .borderRadius(19)
                .onClick(() => this.pickWallpaper(false))
            }
            .width('100%')

            Row({ space: 8 }) {
              Button('选视频共享')
                .layoutWeight(1)
                .height(36)
                .fontSize(12)
                .fontColor('#F1F5F9')
                .backgroundColor('#162436')
                .border({ width: 1, color: '#26384E' })
                .borderRadius(18)
                .onClick(() => this.pickLocalVideos())

              Button('推视频链接')
                .layoutWeight(1)
                .height(36)
                .fontSize(12)
                .fontColor('#C4B5FD')
                .backgroundColor('#162436')
                .border({ width: 1, color: '#38BDF8' })
                .borderRadius(18)
                .onClick(() => {
                  this.showPushSheet = true;
                })
            }
            .width('100%')

            if (this.wallpapers.length > 0) {
              Scroll() {
                Row({ space: 8 }) {
                  ForEach(this.wallpapers, (wp: LocalMediaItem) => {
                    Text(`${wp.mimeType.startsWith('image/') ? '🖼 ' : '🎬 '}${wp.title}`)
                      .fontSize(12)
                      .fontColor('#F1F5F9')
                      .backgroundColor('#162436')
                      .border({ width: 1, color: '#1F4E5F' })
                      .borderRadius(16)
                      .padding({ left: 10, right: 10, top: 6, bottom: 6 })
                      .onClick(() => {
                        CastRuntime.pushWallpaperToCar(wp);
                        this.toast(`已切换车机动态壁纸：${wp.title}`);
                      })
                  }, (wp: LocalMediaItem) => wp.id)
                }
              }
              .scrollable(ScrollDirection.Horizontal)
              .scrollBar(BarState.Off)
              .width('100%')
            }
          }
          .width('100%')
          .padding(14)
          .backgroundColor('#0D1724')
          .border({ width: 1, color: '#1B2D42' })
          .borderRadius(18)

          // ==================== Card 4: HarmonyOS CarLink & Navigation Launcher ====================
          Column({ space: 8 }) {
            Text('鸿蒙车联与导航快捷拉起（左右滑动）')
              .fontSize(13.5)
              .fontWeight(FontWeight.Bold)
              .fontColor('#F8FAFC')
              .width('100%')

            Scroll() {
              Row({ space: 8 }) {
                ForEach(this.carLinkApps, (app: CarLinkAppItem) => {
                  Text(app.name)
                    .fontSize(12)
                    .fontColor('#F1F5F9')
                    .backgroundColor('#162436')
                    .border({ width: 1, color: app.category === 'carlink' ? '#2DD4BF' : '#26384E' })
                    .borderRadius(16)
                    .padding({ left: 12, right: 12, top: 7, bottom: 7 })
                    .onClick(async () => {
                      const res = await HarmonyCarLinkLauncher.launchApp(CastRuntime.getContext(), app.id);
                      this.toast(res.message);
                    })
                }, (app: CarLinkAppItem) => app.id)
              }
            }
            .scrollable(ScrollDirection.Horizontal)
            .scrollBar(BarState.Off)
            .width('100%')
          }
          .width('100%')
          .padding(14)
          .backgroundColor('#0D1724')
          .border({ width: 1, color: '#1B2D42' })
          .borderRadius(18)
        }
        .padding(12)
      }
      .width('100%')
      .height('100%')
      .backgroundColor('#060B12')

      // ==================== Push Stream URL Modal Overlay ====================
      if (this.showPushSheet) {
        Column() {
          Column({ space: 12 }) {
            Text('推送视频 / 直播链接到车机播放器')
              .fontSize(16)
              .fontWeight(FontWeight.Bold)
              .fontColor('#F8FAFC')
              .width('100%')

            TextInput({ placeholder: '名称（可选，如：CCTV-1）', text: this.pushTitleInput })
              .placeholderColor('#64748B')
              .fontColor('#F1F5F9')
              .backgroundColor('#132132')
              .borderRadius(10)
              .onChange((v: string) => {
                this.pushTitleInput = v;
              })

            TextInput({ placeholder: '粘贴 MP4 / M3U8 地址 (http://...)', text: this.pushUrlInput })
              .placeholderColor('#64748B')
              .fontColor('#F1F5F9')
              .backgroundColor('#132132')
              .borderRadius(10)
              .onChange((v: string) => {
                this.pushUrlInput = v;
              })

            Row({ space: 10 }) {
              Button('取消')
                .layoutWeight(1)
                .height(40)
                .fontColor('#CBD5E1')
                .backgroundColor('#1E293B')
                .borderRadius(20)
                .onClick(() => {
                  this.showPushSheet = false;
                })

              Button('推送并播放')
                .layoutWeight(1)
                .height(40)
                .fontColor('#041317')
                .fontWeight(FontWeight.Bold)
                .backgroundColor('#2DD4BF')
                .borderRadius(20)
                .onClick(() => {
                  const url = this.pushUrlInput.trim();
                  if (!url.startsWith('http://') && !url.startsWith('https://')) {
                    this.toast('请输入 http:// 或 https:// 开头的链接');
                    return;
                  }
                  const title = this.pushTitleInput.trim() || '手机推送视频';
                  CastRuntime.pushUrlToCar(title, url);
                  this.pushTitleInput = '';
                  this.pushUrlInput = '';
                  this.showPushSheet = false;
                  this.toast(`已推送「${title}」到车机播放器`);
                })
            }
            .width('100%')
          }
          .width('90%')
          .padding(18)
          .backgroundColor('#0D1724')
          .border({ width: 1, color: '#2DD4BF' })
          .borderRadius(18)
        }
        .width('100%')
        .height('100%')
        .justifyContent(FlexAlign.Center)
        .backgroundColor('#B3000000')
      }
    }
    .width('100%')
    .height('100%')
  }
}
