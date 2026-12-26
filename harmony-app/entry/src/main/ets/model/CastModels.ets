/**
 * Core strictly-typed ArkTS data models shared across HarmonyOS NEXT UI, Server, and DLNA modules.
 */

export class CastConfig {
  maxSide: number = 0; // 0 = auto match car browser viewport; otherwise 480/540/720/1080
  fps: number = 30;
  quality: number = 85;

  constructor(maxSide: number = 0, fps: number = 30, quality: number = 85) {
    this.maxSide = maxSide <= 0 ? 0 : Math.max(360, Math.min(1440, maxSide));
    this.fps = Math.max(10, Math.min(60, fps));
    this.quality = Math.max(45, Math.min(96, quality));
  }

  toJsonObject(): Record<string, Object> {
    const out: Record<string, Object> = {};
    out['maxSide'] = this.maxSide;
    out['fps'] = this.fps;
    out['quality'] = this.quality;
    return out;
  }
}

export class LanAddress {
  ip: string;
  iface: string;
  label: string;
  priority: number;
  isHotspot: boolean;

  constructor(ip: string, iface: string, label: string, priority: number, isHotspot: boolean) {
    this.ip = ip;
    this.iface = iface;
    this.label = label;
    this.priority = priority;
    this.isHotspot = isHotspot;
  }

  toJsonObject(): Record<string, Object> {
    const out: Record<string, Object> = {};
    out['ip'] = this.ip;
    out['iface'] = this.iface;
    out['label'] = this.label;
    out['isHotspot'] = this.isHotspot;
    return out;
  }
}

export class LocalMediaItem {
  id: string;
  title: string;
  uri: string;
  mimeType: string;
  size: number;
  duration: number;

  constructor(id: string, title: string, uri: string, mimeType: string, size: number = 0, duration: number = 0) {
    this.id = id;
    this.title = title;
    this.uri = uri;
    this.mimeType = mimeType;
    this.size = size;
    this.duration = duration;
  }

  toJsonObject(): Record<string, Object> {
    const out: Record<string, Object> = {};
    out['id'] = this.id;
    out['title'] = this.title;
    out['mimeType'] = this.mimeType;
    out['size'] = this.size;
    out['duration'] = this.duration;
    out['streamUrl'] = `/api/media/stream/${encodeURIComponent(this.id)}`;
    out['thumbUrl'] = '';
    return out;
  }
}

export class StreamPlaylistItem {
  id: string;
  title: string;
  url: string;
  isLive: boolean;

  constructor(id: string, title: string, url: string, isLive: boolean) {
    this.id = id;
    this.title = title;
    this.url = url;
    this.isLive = isLive;
  }
}

export class DlnaStatusSnapshot {
  running: boolean;
  deviceName: string;
  transportState: string;
  currentTitle: string;
  currentUri: string;
  positionSec: number;
  durationSec: number;
  volume: number;
  muted: boolean;
  sessionId: number;

  constructor(
    running: boolean = false,
    deviceName: string = '极屏影音 · 车载 (DLNA)',
    transportState: string = 'NO_MEDIA_PRESENT',
    currentTitle: string = '',
    currentUri: string = '',
    positionSec: number = 0,
    durationSec: number = 0,
    volume: number = 85,
    muted: boolean = false,
    sessionId: number = 0
  ) {
    this.running = running;
    this.deviceName = deviceName;
    this.transportState = transportState;
    this.currentTitle = currentTitle;
    this.currentUri = currentUri;
    this.positionSec = positionSec;
    this.durationSec = durationSec;
    this.volume = volume;
    this.muted = muted;
    this.sessionId = sessionId;
  }

  toJsonObject(): Record<string, Object> {
    const out: Record<string, Object> = {};
    out['running'] = this.running;
    out['deviceName'] = this.deviceName;
    out['transportState'] = this.transportState;
    out['currentTitle'] = this.currentTitle;
    out['currentUri'] = this.currentUri;
    out['positionSec'] = this.positionSec;
    out['durationSec'] = this.durationSec;
    out['volume'] = this.volume;
    out['muted'] = this.muted;
    out['sessionId'] = this.sessionId;
    return out;
  }
}

export class CarLinkAppItem {
  id: string;
  name: string;
  subtitle: string;
  category: string; // 'carlink' | 'nav' | 'media'
  accentHex: string;
  iconText: string;
  bundleName: string;
  abilityName: string;
  uriScheme: string;
  installed: boolean;

  constructor(
    id: string,
    name: string,
    subtitle: string,
    category: string,
    accentHex: string,
    iconText: string,
    bundleName: string,
    abilityName: string,
    uriScheme: string,
    installed: boolean
  ) {
    this.id = id;
    this.name = name;
    this.subtitle = subtitle;
    this.category = category;
    this.accentHex = accentHex;
    this.iconText = iconText;
    this.bundleName = bundleName;
    this.abilityName = abilityName;
    this.uriScheme = uriScheme;
    this.installed = installed;
  }

  toJsonObject(): Record<string, Object> {
    const out: Record<string, Object> = {};
    out['id'] = this.id;
    out['name'] = this.name;
    out['subtitle'] = this.subtitle;
    out['category'] = this.category;
    out['accentHex'] = this.accentHex;
    out['iconText'] = this.iconText;
    out['packageName'] = this.bundleName;
    out['installed'] = this.installed;
    return out;
  }
}

export class RuntimeSnapshot {
  serverRunning: boolean = false;
  port: number = 8080;
  mirrorActive: boolean = false;
  keepAliveActive: boolean = false;
  clientCount: number = 0;
  captureWidth: number = 720;
  captureHeight: number = 1600;
  currentFps: number = 0;
  config: CastConfig = new CastConfig();
  dlna: DlnaStatusSnapshot = new DlnaStatusSnapshot();
}
