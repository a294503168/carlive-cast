import { preferences } from '@kit.ArkData';
import { common } from '@kit.AbilityKit';
import { util } from '@kit.ArkTS';
import { CastConfig, StreamPlaylistItem } from '../model/CastModels';

const PREF_NAME = 'carlive_cast_harmony_prefs';
const KEY_PORT = 'server_port';
const KEY_MAX_SIDE = 'cast_max_side';
const KEY_FPS = 'cast_fps';
const KEY_QUALITY = 'cast_quality';
const KEY_DLNA_ENABLED = 'dlna_enabled';
const KEY_DLNA_NAME = 'dlna_device_name';
const KEY_DLNA_UUID = 'dlna_device_uuid';
const KEY_PLAYLIST = 'custom_playlist_json';
const KEY_VIDEO_URIS = 'manual_video_uris_json';
const KEY_WALLPAPER_URIS = 'wallpaper_media_uris_json';
const DEFAULT_DLNA_NAME = '极屏影音 · 车载 (DLNA)';

export class CastPreferences {
  private pref: preferences.Preferences | null = null;

  init(context: common.Context): void {
    if (this.pref !== null) {
      return;
    }
    try {
      this.pref = preferences.getPreferencesSync(context, { name: PREF_NAME });
    } catch (_err) {
      this.pref = null;
    }
  }

  getPort(): number {
    if (!this.pref) return 8080;
    const v = this.pref.getSync(KEY_PORT, 8080) as number;
    return Math.max(1024, Math.min(65535, Math.floor(v)));
  }

  setPort(port: number): void {
    if (!this.pref) return;
    const clamped = Math.max(1024, Math.min(65535, Math.floor(port)));
    this.pref.putSync(KEY_PORT, clamped);
    this.pref.flushSync();
  }

  getConfig(): CastConfig {
    if (!this.pref) return new CastConfig();
    const maxSide = this.pref.getSync(KEY_MAX_SIDE, 0) as number;
    const fps = this.pref.getSync(KEY_FPS, 30) as number;
    const quality = this.pref.getSync(KEY_QUALITY, 85) as number;
    return new CastConfig(maxSide, fps, quality);
  }

  setConfig(cfg: CastConfig): void {
    if (!this.pref) return;
    this.pref.putSync(KEY_MAX_SIDE, cfg.maxSide);
    this.pref.putSync(KEY_FPS, cfg.fps);
    this.pref.putSync(KEY_QUALITY, cfg.quality);
    this.pref.flushSync();
  }

  isDlnaEnabled(): boolean {
    if (!this.pref) return true;
    return this.pref.getSync(KEY_DLNA_ENABLED, true) as boolean;
  }

  setDlnaEnabled(enabled: boolean): void {
    if (!this.pref) return;
    this.pref.putSync(KEY_DLNA_ENABLED, enabled);
    this.pref.flushSync();
  }

  getDlnaDeviceName(): string {
    if (!this.pref) return DEFAULT_DLNA_NAME;
    const name = (this.pref.getSync(KEY_DLNA_NAME, DEFAULT_DLNA_NAME) as string).trim();
    return name.length > 0 ? name : DEFAULT_DLNA_NAME;
  }

  getOrCreateDlnaUuid(): string {
    if (!this.pref) return util.generateRandomUUID(true);
    const existing = (this.pref.getSync(KEY_DLNA_UUID, '') as string).trim();
    if (existing.length > 0) return existing;
    const created = util.generateRandomUUID(true);
    this.pref.putSync(KEY_DLNA_UUID, created);
    this.pref.flushSync();
    return created;
  }

  getPlaylistJson(): string {
    if (!this.pref) return '[]';
    return (this.pref.getSync(KEY_PLAYLIST, '[]') as string) || '[]';
  }

  savePlaylistJson(rawJson: string): void {
    if (!this.pref) return;
    try {
      const parsed: Object = JSON.parse(rawJson);
      if (Array.isArray(parsed)) {
        this.pref.putSync(KEY_PLAYLIST, JSON.stringify(parsed));
        this.pref.flushSync();
      }
    } catch (_err) {
      // Ignore malformed JSON
    }
  }

  prependStream(title: string, url: string, isLive: boolean): void {
    const list: Array<StreamPlaylistItem> = [];
    list.push(new StreamPlaylistItem(`hos_${Date.now()}`, title, url, isLive));
    try {
      const existing = JSON.parse(this.getPlaylistJson()) as Array<Record<string, Object>>;
      if (Array.isArray(existing)) {
        for (let i = 0; i < existing.length; i++) {
          const row = existing[i];
          const rowUrl = String(row['url'] ?? '');
          if (rowUrl.length > 0 && rowUrl !== url) {
            list.push(new StreamPlaylistItem(
              String(row['id'] ?? `item_${i}`),
              String(row['title'] ?? '流媒体'),
              rowUrl,
              Boolean(row['isLive'])
            ));
          }
        }
      }
    } catch (_err) {}
    this.savePlaylistJson(JSON.stringify(list));
  }

  getStringList(key: string): Array<string> {
    if (!this.pref) return [];
    const raw = (this.pref.getSync(key, '[]') as string) || '[]';
    try {
      const parsed = JSON.parse(raw) as Array<string>;
      if (Array.isArray(parsed)) {
        return parsed.filter((s: string) => typeof s === 'string' && s.length > 0);
      }
    } catch (_err) {}
    return [];
  }

  private saveStringList(key: string, list: Array<string>): void {
    if (!this.pref) return;
    this.pref.putSync(key, JSON.stringify(list.slice(0, 40)));
    this.pref.flushSync();
  }

  getVideoUris(): Array<string> {
    return this.getStringList(KEY_VIDEO_URIS);
  }

  addVideoUri(uri: string): void {
    const list = this.getVideoUris().filter((u: string) => u !== uri);
    list.unshift(uri);
    this.saveStringList(KEY_VIDEO_URIS, list);
  }

  getWallpaperUris(): Array<string> {
    return this.getStringList(KEY_WALLPAPER_URIS);
  }

  addWallpaperUri(uri: string): void {
    const list = this.getWallpaperUris().filter((u: string) => u !== uri);
    list.unshift(uri);
    this.saveStringList(KEY_WALLPAPER_URIS, list);
  }

  removeWallpaperUri(uri: string): void {
    const list = this.getWallpaperUris().filter((u: string) => u !== uri);
    this.saveStringList(KEY_WALLPAPER_URIS, list);
  }
}
