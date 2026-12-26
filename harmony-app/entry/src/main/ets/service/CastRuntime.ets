import { common } from '@kit.AbilityKit';
import nativeCapture from 'libcarlive_capture.so';
import { CastPreferences } from './CastPreferences';
import { MediaRepository } from './MediaRepository';
import { DlnaCastReceiver } from './DlnaCastReceiver';
import { LocalCastServer } from './LocalCastServer';
import { BackgroundKeepAlive } from './BackgroundKeepAlive';
import { CastConfig, LocalMediaItem, RuntimeSnapshot } from '../model/CastModels';

export type SnapshotListener = (snapshot: RuntimeSnapshot) => void;

class CastRuntimeSingleton {
  private initialized: boolean = false;
  private context: common.UIAbilityContext | null = null;
  private listeners: Array<SnapshotListener> = [];

  readonly prefs: CastPreferences = new CastPreferences();
  readonly mediaRepo: MediaRepository = new MediaRepository(this.prefs);
  readonly keepAlive: BackgroundKeepAlive = new BackgroundKeepAlive();
  readonly dlna: DlnaCastReceiver;
  readonly server: LocalCastServer;

  constructor() {
    this.dlna = new DlnaCastReceiver(
      this.prefs,
      (sessionId: number, title: string, rawUri: string, isHls: boolean) => {
        if (this.server.isRunning()) {
          const payload: Record<string, Object> = {};
          payload['type'] = 'dlna_play';
          payload['sessionId'] = sessionId;
          payload['title'] = title;
          payload['directUrl'] = rawUri;
          payload['relayUrl'] = `/api/dlna/media?sid=${sessionId}`;
          payload['url'] = rawUri;
          payload['isHls'] = isHls;
          this.server.broadcastJson(payload);
        }
        this.notifyListeners();
      },
      (action: string, posSec: number, vol: number, muted: boolean) => {
        if (this.server.isRunning()) {
          const payload: Record<string, Object> = {};
          payload['type'] = 'dlna_command';
          payload['action'] = action;
          if (posSec >= 0) payload['positionSec'] = posSec;
          if (vol >= 0) payload['volume'] = vol;
          if (action === 'mute') payload['muted'] = muted;
          this.server.broadcastJson(payload);
        }
      },
      () => {
        if (this.server.isRunning()) this.server.broadcastMeta();
        this.notifyListeners();
      }
    );

    this.server = new LocalCastServer(
      this.prefs,
      this.mediaRepo,
      this.dlna,
      () => this.notifyListeners(),
      () => this.notifyListeners(),
      (enabled: boolean) => {
        this.setDlnaEnabled(enabled);
      }
    );
  }

  async init(context: common.UIAbilityContext): Promise<void> {
    this.context = context;
    this.prefs.init(context);
    this.server.attachContext(context);

    if (!this.initialized) {
      this.initialized = true;
      await this.keepAlive.start(context);
      const port = this.prefs.getPort();
      const ok = await this.server.start(port);
      if (ok && this.prefs.isDlnaEnabled()) {
        await this.dlna.start(port);
      }
    }
    this.notifyListeners();
  }

  getContext(): common.UIAbilityContext | null {
    return this.context;
  }

  async startScreenMirror(): Promise<boolean> {
    if (this.context) {
      await this.keepAlive.start(this.context);
    }
    const cfg = this.prefs.getConfig();
    const ok = nativeCapture.startCapture(cfg.maxSide, cfg.fps, cfg.quality);
    this.server.broadcastMeta();
    this.notifyListeners();
    return ok;
  }

  stopScreenMirror(): void {
    nativeCapture.stopCapture();
    this.server.broadcastMeta();
    this.notifyListeners();
  }

  updateConfig(cfg: CastConfig): void {
    this.prefs.setConfig(cfg);
    nativeCapture.updateConfig(cfg.maxSide, cfg.fps, cfg.quality);
    if (this.server.isRunning()) {
      this.server.broadcastMeta();
    }
    this.notifyListeners();
  }

  async restartServer(port: number): Promise<boolean> {
    this.prefs.setPort(port);
    const ok = await this.server.start(port);
    if (ok && this.prefs.isDlnaEnabled()) {
      if (this.dlna.isRunning()) {
        this.dlna.updatePort(port);
      } else {
        await this.dlna.start(port);
      }
    }
    this.notifyListeners();
    return ok;
  }

  async setDlnaEnabled(enabled: boolean): Promise<void> {
    this.prefs.setDlnaEnabled(enabled);
    if (enabled) {
      await this.dlna.start(this.server.getBoundPort());
    } else {
      this.dlna.stop();
    }
    if (this.server.isRunning()) {
      this.server.broadcastMeta();
    }
    this.notifyListeners();
  }

  pushUrlToCar(title: string, url: string): void {
    const isLive = url.toLowerCase().includes('.m3u8');
    this.prefs.prependStream(title, url, isLive);
    if (this.server.isRunning()) {
      const msg: Record<string, Object> = {};
      msg['type'] = 'play_media';
      msg['title'] = title;
      msg['url'] = url;
      msg['isLive'] = isLive;
      msg['saveToPlaylist'] = true;
      this.server.broadcastJson(msg);
    }
  }

  pushWallpaperToCar(item: LocalMediaItem): void {
    if (this.server.isRunning()) {
      const msg: Record<string, Object> = {};
      msg['type'] = 'set_video_wallpaper';
      msg['id'] = item.id;
      msg['title'] = item.title;
      msg['url'] = `/api/media/stream/${encodeURIComponent(item.id)}`;
      msg['thumbUrl'] = '';
      msg['mimeType'] = item.mimeType;
      msg['size'] = item.size;
      this.server.broadcastJson(msg);
    }
  }

  notifyMediaChanged(): void {
    if (this.server.isRunning()) {
      const msg: Record<string, Object> = {};
      msg['type'] = 'playlist_updated';
      this.server.broadcastJson(msg);
    }
  }

  async shutdown(): Promise<void> {
    nativeCapture.stopCapture();
    this.dlna.stop();
    this.server.stop();
    if (this.context) {
      await this.keepAlive.stop(this.context);
    }
  }

  addListener(fn: SnapshotListener): void {
    this.listeners.push(fn);
    fn(this.currentSnapshot());
  }

  removeListener(fn: SnapshotListener): void {
    const idx = this.listeners.indexOf(fn);
    if (idx >= 0) this.listeners.splice(idx, 1);
  }

  currentSnapshot(): RuntimeSnapshot {
    const stats = nativeCapture.getCaptureStats();
    const snap = new RuntimeSnapshot();
    snap.serverRunning = this.server.isRunning();
    snap.port = this.server.getBoundPort();
    snap.mirrorActive = stats.active;
    snap.keepAliveActive = this.keepAlive.isActive();
    snap.clientCount = this.server.getConnectedClientCount();
    snap.captureWidth = stats.width;
    snap.captureHeight = stats.height;
    snap.currentFps = stats.fps;
    snap.config = this.prefs.getConfig();
    snap.dlna = this.dlna.getStatusSnapshot();
    return snap;
  }

  notifyListeners(): void {
    const snap = this.currentSnapshot();
    for (let i = 0; i < this.listeners.length; i++) {
      this.listeners[i](snap);
    }
  }
}

export const CastRuntime: CastRuntimeSingleton = new CastRuntimeSingleton();
