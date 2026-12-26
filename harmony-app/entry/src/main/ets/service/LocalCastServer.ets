import { http, socket } from '@kit.NetworkKit';
import { cryptoFramework } from '@kit.CryptoArchitectureKit';
import { fileIo as fs } from '@kit.CoreFileKit';
import { common } from '@kit.AbilityKit';
import { deviceInfo } from '@kit.BasicServicesKit';
import { util } from '@kit.ArkTS';
import nativeCapture from 'libcarlive_capture.so';
import { CastPreferences } from './CastPreferences';
import { MediaRepository } from './MediaRepository';
import { DlnaCastReceiver } from './DlnaCastReceiver';
import { NetworkUtils } from './NetworkUtils';
import { HarmonyCarLinkLauncher } from './HarmonyCarLinkLauncher';
import { CastConfig } from '../model/CastModels';

const WS_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';

class WsConnection {
  conn: socket.TCPSocketConnection;
  open: boolean = true;
  buffer: Uint8Array = new Uint8Array(0);
  lastSentFrameId: number = -1;

  constructor(conn: socket.TCPSocketConnection) {
    this.conn = conn;
  }
}

class PendingHttpBuffer {
  data: Uint8Array = new Uint8Array(0);
  upgradedToWs: boolean = false;
  handled: boolean = false;
  remoteIp: string = '';
}

function concatBytes(a: Uint8Array, b: Uint8Array): Uint8Array {
  const out = new Uint8Array(a.length + b.length);
  out.set(a, 0);
  out.set(b, a.length);
  return out;
}

function findHeaderEnd(buf: Uint8Array): number {
  for (let i = 0; i + 3 < buf.length; i++) {
    if (buf[i] === 13 && buf[i + 1] === 10 && buf[i + 2] === 13 && buf[i + 3] === 10) {
      return i;
    }
  }
  return -1;
}

function buildWsFrame(opcode: number, payload: Uint8Array): ArrayBuffer {
  const len = payload.length;
  let headerLen = 2;
  if (len >= 126 && len <= 65535) headerLen = 4;
  else if (len > 65535) headerLen = 10;

  const out = new Uint8Array(headerLen + len);
  out[0] = 0x80 | (opcode & 0x0f);
  if (len < 126) {
    out[1] = len;
  } else if (len <= 65535) {
    out[1] = 126;
    out[2] = (len >>> 8) & 0xff;
    out[3] = len & 0xff;
  } else {
    out[1] = 127;
    out[2] = 0;
    out[3] = 0;
    out[4] = 0;
    out[5] = 0;
    out[6] = (len >>> 24) & 0xff;
    out[7] = (len >>> 16) & 0xff;
    out[8] = (len >>> 8) & 0xff;
    out[9] = len & 0xff;
  }
  out.set(payload, headerLen);
  return out.buffer;
}

/**
 * Pure-ArkTS HTTP/1.1 + RFC 6455 WebSocket + MJPEG + HTTP 206 Range + UPnP/DLNA Server for HarmonyOS NEXT.
 * Serves the exact same Car Browser Web UI (resources/rawfile/web/) as the Android version.
 */
export class LocalCastServer {
  private context: common.UIAbilityContext | null = null;
  private prefs: CastPreferences;
  private mediaRepo: MediaRepository;
  private dlna: DlnaCastReceiver;
  private onClientCountChanged: (count: number) => void;
  private onConfigChangedFromWeb: (cfg: CastConfig) => void;
  private onDlnaToggleFromWeb: (enabled: boolean) => void;

  private tcpServer: socket.TCPSocketServer | null = null;
  private running: boolean = false;
  private boundPort: number = 8080;
  private wsClients: Array<WsConnection> = [];
  private mjpegClients: Array<socket.TCPSocketConnection> = [];
  private framePumpTimer: number = -1;
  private lastPumpedFrameId: number = -1;
  private lastKeepaliveMs: number = 0;

  private encoder: util.TextEncoder = new util.TextEncoder();
  private decoder: util.TextDecoder = util.TextDecoder.create('utf-8');
  private base64: util.Base64Helper = new util.Base64Helper();

  constructor(
    prefs: CastPreferences,
    mediaRepo: MediaRepository,
    dlna: DlnaCastReceiver,
    onClientCountChanged: (count: number) => void,
    onConfigChangedFromWeb: (cfg: CastConfig) => void,
    onDlnaToggleFromWeb: (enabled: boolean) => void
  ) {
    this.prefs = prefs;
    this.mediaRepo = mediaRepo;
    this.dlna = dlna;
    this.onClientCountChanged = onClientCountChanged;
    this.onConfigChangedFromWeb = onConfigChangedFromWeb;
    this.onDlnaToggleFromWeb = onDlnaToggleFromWeb;
  }

  attachContext(ctx: common.UIAbilityContext): void {
    this.context = ctx;
  }

  isRunning(): boolean {
    return this.running;
  }

  getBoundPort(): number {
    return this.boundPort;
  }

  getConnectedClientCount(): number {
    return this.wsClients.length;
  }

  async start(port: number): Promise<boolean> {
    if (this.running) {
      if (this.boundPort === port) return true;
      this.stop();
    }
    try {
      const server = socket.constructTCPSocketServerInstance();
      this.tcpServer = server;
      await server.listen({ address: '0.0.0.0', port: port, family: 1 });
      this.boundPort = port;
      this.running = true;

      server.on('connect', (conn: socket.TCPSocketConnection) => {
        this.attachClient(conn);
      });

      this.startFramePump();
      return true;
    } catch (_err) {
      this.stop();
      return false;
    }
  }

  stop(): void {
    this.running = false;
    if (this.framePumpTimer !== -1) {
      clearInterval(this.framePumpTimer);
      this.framePumpTimer = -1;
    }
    for (let i = 0; i < this.wsClients.length; i++) {
      this.wsClients[i].open = false;
      try { this.wsClients[i].conn.close(); } catch (_e) {}
    }
    this.wsClients = [];
    for (let i = 0; i < this.mjpegClients.length; i++) {
      try { this.mjpegClients[i].close(); } catch (_e) {}
    }
    this.mjpegClients = [];
    this.onClientCountChanged(0);
    try {
      this.tcpServer?.off('connect');
    } catch (_e) {}
    this.tcpServer = null;
  }

  broadcastJson(payloadObj: Record<string, Object>): void {
    const text = JSON.stringify(payloadObj);
    const frameBuf = buildWsFrame(0x01, this.encoder.encodeInto(text));
    for (let i = 0; i < this.wsClients.length; i++) {
      const c = this.wsClients[i];
      if (!c.open) continue;
      c.conn.send({ data: frameBuf }).catch(() => {
        this.removeWsClient(c);
      });
    }
  }

  broadcastMeta(): void {
    const stats = nativeCapture.getCaptureStats();
    const meta: Record<string, Object> = {};
    meta['type'] = 'meta';
    meta['phoneName'] = this.getDeviceDisplayName();
    meta['mirrorActive'] = stats.active;
    meta['touchControlEnabled'] = false;
    meta['width'] = stats.width;
    meta['height'] = stats.height;
    meta['clients'] = this.wsClients.length;
    meta['config'] = this.prefs.getConfig().toJsonObject();
    meta['dlna'] = this.dlna.getStatusSnapshot().toJsonObject();
    this.broadcastJson(meta);
  }

  private getDeviceDisplayName(): string {
    const market = deviceInfo.marketName || deviceInfo.productModel || 'HarmonyOS';
    return `${market} (鸿蒙版)`;
  }

  private startFramePump(): void {
    if (this.framePumpTimer !== -1) clearInterval(this.framePumpTimer);
    this.framePumpTimer = setInterval(() => {
      if (!this.running) return;
      if (this.wsClients.length === 0 && this.mjpegClients.length === 0) return;
      if (!nativeCapture.isCapturing()) return;

      const now = Date.now();
      const packet = nativeCapture.getLatestFrame(this.lastPumpedFrameId);
      if (packet === null) {
        // Keepalive tick if static screen for > 1.2s
        if (now - this.lastKeepaliveMs >= 1200) {
          const repeat = nativeCapture.getLatestFrame(-1);
          if (repeat !== null && repeat.data.byteLength > 0) {
            this.lastKeepaliveMs = now;
            this.pushJpegFrameToClients(new Uint8Array(repeat.data));
          }
        }
        return;
      }

      this.lastPumpedFrameId = packet.frameId;
      this.lastKeepaliveMs = now;
      this.pushJpegFrameToClients(new Uint8Array(packet.data));
    }, 16);
  }

  private pushJpegFrameToClients(jpeg: Uint8Array): void {
    if (this.wsClients.length > 0) {
      const wsBuf = buildWsFrame(0x02, jpeg);
      for (let i = 0; i < this.wsClients.length; i++) {
        const c = this.wsClients[i];
        if (!c.open) continue;
        c.conn.send({ data: wsBuf }).catch(() => {
          this.removeWsClient(c);
        });
      }
    }
    if (this.mjpegClients.length > 0) {
      const partHead = this.encoder.encodeInto(
        `--carliveframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.length}\r\n\r\n`
      );
      const tail = this.encoder.encodeInto('\r\n');
      const full = new Uint8Array(partHead.length + jpeg.length + tail.length);
      full.set(partHead, 0);
      full.set(jpeg, partHead.length);
      full.set(tail, partHead.length + jpeg.length);
      for (let i = this.mjpegClients.length - 1; i >= 0; i--) {
        const mc = this.mjpegClients[i];
        mc.send({ data: full.buffer }).catch(() => {
          this.mjpegClients.splice(i, 1);
          try { mc.close(); } catch (_e) {}
        });
      }
    }
  }

  private attachClient(conn: socket.TCPSocketConnection): void {
    const state = new PendingHttpBuffer();
    conn.getRemoteAddress().then((addr: socket.NetAddress) => {
      state.remoteIp = addr.address || '';
    }).catch(() => {});

    let activeWs: WsConnection | null = null;

    conn.on('message', (info: socket.SocketMessageInfo) => {
      const chunk = new Uint8Array(info.message);
      if (state.upgradedToWs && activeWs !== null) {
        this.consumeWsBytes(activeWs, chunk);
        return;
      }
      if (state.handled) return;

      state.data = concatBytes(state.data, chunk);
      const headerEnd = findHeaderEnd(state.data);
      if (headerEnd < 0) return;

      const headerStr = this.decoder.decodeToString(state.data.subarray(0, headerEnd));
      const lines = headerStr.split('\r\n');
      if (lines.length === 0) return;

      const reqParts = lines[0].split(' ');
      if (reqParts.length < 2) return;
      const method = reqParts[0].toUpperCase();
      const rawTarget = reqParts[1];

      const headers = new Map<string, string>();
      for (let i = 1; i < lines.length; i++) {
        const col = lines[i].indexOf(':');
        if (col > 0) {
          headers.set(lines[i].substring(0, col).trim().toLowerCase(), lines[i].substring(col + 1).trim());
        }
      }

      const bodyOffset = headerEnd + 4;
      const te = headers.get('transfer-encoding') ?? '';
      let bodyBytes = state.data.subarray(bodyOffset);

      if (te.toLowerCase().includes('chunked')) {
        const decoded = this.tryDecodeChunkedBody(bodyBytes);
        if (decoded === null) return; // Wait for remaining chunks
        bodyBytes = decoded;
      } else {
        const contentLen = parseInt(headers.get('content-length') ?? '0', 10) || 0;
        if (contentLen > 0 && bodyBytes.length < contentLen) {
          if ((headers.get('expect') ?? '').toLowerCase() === '100-continue') {
            conn.send({ data: 'HTTP/1.1 100 Continue\r\n\r\n' }).catch(() => {});
          }
          return; // Wait for remaining body bytes
        }
        if (contentLen > 0) {
          bodyBytes = bodyBytes.subarray(0, contentLen);
        }
      }

      state.handled = true;
      const qIdx = rawTarget.indexOf('?');
      const path = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;
      const query = qIdx >= 0 ? rawTarget.substring(qIdx + 1) : '';

      if (path === '/ws/screen' && (headers.get('upgrade') ?? '').toLowerCase() === 'websocket') {
        const wsKey = headers.get('sec-websocket-key') ?? '';
        if (wsKey.length > 0) {
          state.upgradedToWs = true;
          activeWs = new WsConnection(conn);
          this.completeWsHandshake(activeWs, wsKey);
          return;
        }
      }

      const bodyStr = bodyBytes.length > 0 ? this.decoder.decodeToString(bodyBytes) : '';
      this.routeHttpRequest(conn, method, path, query, headers, bodyStr, state.remoteIp);
    });

    conn.on('close', () => {
      if (activeWs !== null) {
        this.removeWsClient(activeWs);
      }
      const mIdx = this.mjpegClients.indexOf(conn);
      if (mIdx >= 0) this.mjpegClients.splice(mIdx, 1);
    });

    conn.on('error', () => {
      if (activeWs !== null) {
        this.removeWsClient(activeWs);
      }
    });
  }

  private tryDecodeChunkedBody(raw: Uint8Array): Uint8Array | null {
    const str = this.decoder.decodeToString(raw);
    let pos = 0;
    let out = '';
    while (pos < str.length) {
      const crlf = str.indexOf('\r\n', pos);
      if (crlf < 0) return null;
      const sizeHex = str.substring(pos, crlf).split(';')[0].trim();
      const chunkLen = parseInt(sizeHex, 16);
      if (isNaN(chunkLen)) return null;
      pos = crlf + 2;
      if (chunkLen === 0) {
        return this.encoder.encodeInto(out);
      }
      if (pos + chunkLen + 2 > str.length) return null;
      out += str.substring(pos, pos + chunkLen);
      pos += chunkLen + 2;
    }
    return null;
  }

  private async completeWsHandshake(client: WsConnection, wsKey: string): Promise<void> {
    try {
      const md = cryptoFramework.createMd('SHA1');
      await md.update({ data: this.encoder.encodeInto(wsKey + WS_GUID) });
      const digest = await md.digest();
      const accept = this.base64.encodeToStringSync(digest.data);

      const handshake =
        'HTTP/1.1 101 Switching Protocols\r\n' +
        'Upgrade: websocket\r\n' +
        'Connection: Upgrade\r\n' +
        `Sec-WebSocket-Accept: ${accept}\r\n\r\n`;
      await client.conn.send({ data: handshake });
      this.wsClients.push(client);
      this.onClientCountChanged(this.wsClients.length);
      this.broadcastMeta();
    } catch (_err) {
      this.removeWsClient(client);
    }
  }

  private removeWsClient(client: WsConnection): void {
    if (!client.open) return;
    client.open = false;
    const idx = this.wsClients.indexOf(client);
    if (idx >= 0) this.wsClients.splice(idx, 1);
    try { client.conn.close(); } catch (_e) {}
    this.onClientCountChanged(this.wsClients.length);
  }

  private consumeWsBytes(client: WsConnection, incoming: Uint8Array): void {
    client.buffer = concatBytes(client.buffer, incoming);
    while (client.buffer.length >= 2) {
      const b0 = client.buffer[0];
      const b1 = client.buffer[1];
      const opcode = b0 & 0x0f;
      const masked = (b1 & 0x80) !== 0;
      let len = b1 & 0x7f;
      let off = 2;
      if (len === 126) {
        if (client.buffer.length < 4) return;
        len = (client.buffer[2] << 8) | client.buffer[3];
        off = 4;
      } else if (len === 127) {
        if (client.buffer.length < 10) return;
        len = ((client.buffer[6] << 24) | (client.buffer[7] << 16) | (client.buffer[8] << 8) | client.buffer[9]) >>> 0;
        off = 10;
      }
      const total = off + (masked ? 4 : 0) + len;
      if (client.buffer.length < total) return;

      const maskStart = off;
      const dataStart = off + (masked ? 4 : 0);
      const payload = new Uint8Array(len);
      for (let i = 0; i < len; i++) {
        payload[i] = masked ? (client.buffer[dataStart + i] ^ client.buffer[maskStart + (i % 4)]) : client.buffer[dataStart + i];
      }
      client.buffer = client.buffer.subarray(total);

      if (opcode === 0x08) {
        this.removeWsClient(client);
        return;
      } else if (opcode === 0x09) {
        client.conn.send({ data: buildWsFrame(0x0a, payload) }).catch(() => {});
      } else if (opcode === 0x01) {
        this.handleWsText(client, this.decoder.decodeToString(payload));
      }
    }
  }

  private handleWsText(client: WsConnection, raw: string): void {
    try {
      const obj = JSON.parse(raw) as Record<string, Object>;
      const type = String(obj['type'] ?? '');
      if (type === 'ping') {
        const pong: Record<string, Object> = {};
        pong['type'] = 'pong';
        pong['ts'] = Number(obj['ts'] ?? 0);
        client.conn.send({ data: buildWsFrame(0x01, this.encoder.encodeInto(JSON.stringify(pong))) }).catch(() => {});
      } else if (type === 'viewport_size') {
        const vw = Number(obj['width'] ?? 0);
        const vh = Number(obj['height'] ?? 0);
        if (vw >= 200 && vh >= 200) {
          nativeCapture.updateViewportHint(Math.floor(vw), Math.floor(vh));
        }
      } else if (type === 'dlna_state') {
        this.dlna.updatePlaybackFromBrowser(
          String(obj['state'] ?? ''),
          obj['positionSec'] !== undefined ? Number(obj['positionSec']) : -1,
          obj['durationSec'] !== undefined ? Number(obj['durationSec']) : -1,
          obj['volume'] !== undefined ? Number(obj['volume']) : -1,
          Boolean(obj['muted'])
        );
      } else if (type === 'launch_app') {
        const pkg = String(obj['packageName'] ?? '').trim();
        if (pkg.length > 0) {
          HarmonyCarLinkLauncher.launchApp(this.context, pkg).then((res) => {
            const resp: Record<string, Object> = {};
            resp['type'] = 'launch_result';
            resp['ok'] = res.ok;
            resp['message'] = res.message;
            client.conn.send({ data: buildWsFrame(0x01, this.encoder.encodeInto(JSON.stringify(resp))) }).catch(() => {});
          });
        }
      } else if (type === 'touch_tap' || type === 'touch_swipe' || type === 'nav_key') {
        const notice: Record<string, Object> = {};
        notice['type'] = 'touch_notice';
        notice['message'] = '鸿蒙 NEXT 安全策略暂不支持第三方 App 全局注入反向触控，请使用手机端操作或 DLNA 视频直推';
        client.conn.send({ data: buildWsFrame(0x01, this.encoder.encodeInto(JSON.stringify(notice))) }).catch(() => {});
      }
    } catch (_err) {}
  }

  private async routeHttpRequest(
    conn: socket.TCPSocketConnection,
    method: string,
    path: string,
    query: string,
    headers: Map<string, string>,
    body: string,
    remoteIp: string
  ): Promise<void> {
    if (method === 'OPTIONS') {
      await this.sendResponse(conn, 204, 'No Content', 'text/plain', new Uint8Array(0));
      return;
    }

    if (path.startsWith('/dlna/event/') && (method === 'SUBSCRIBE' || method === 'UNSUBSCRIBE')) {
      const sid = headers.get('sid') ?? `uuid:${util.generateRandomUUID(true)}`;
      const head =
        'HTTP/1.1 200 OK\r\n' +
        (method === 'SUBSCRIBE' ? `SID: ${sid}\r\nTIMEOUT: Second-1800\r\n` : '') +
        'SERVER: HarmonyOS/5.0 UPnP/1.0 CarLiveCast/2.2\r\n' +
        'Content-Length: 0\r\nConnection: close\r\n\r\n';
      await conn.send({ data: head }).catch(() => {});
      try { conn.close(); } catch (_e) {}
      return;
    }

    if (path === '/dlna/description.xml' && method === 'GET') {
      await this.sendResponse(conn, 200, 'OK', 'text/xml; charset=utf-8', this.encoder.encodeInto(this.dlna.buildDeviceDescriptionXml()));
      return;
    }
    if (path === '/dlna/scpd/avtransport.xml' && method === 'GET') {
      await this.sendResponse(conn, 200, 'OK', 'text/xml; charset=utf-8', this.encoder.encodeInto(this.dlna.buildAvTransportScpdXml()));
      return;
    }
    if (path === '/dlna/scpd/renderingcontrol.xml' && method === 'GET') {
      await this.sendResponse(conn, 200, 'OK', 'text/xml; charset=utf-8', this.encoder.encodeInto(this.dlna.buildRenderingControlScpdXml()));
      return;
    }
    if (path === '/dlna/scpd/connectionmanager.xml' && method === 'GET') {
      await this.sendResponse(conn, 200, 'OK', 'text/xml; charset=utf-8', this.encoder.encodeInto(this.dlna.buildConnectionManagerScpdXml()));
      return;
    }
    if (path.startsWith('/dlna/control/') && method === 'POST') {
      const service = path.substring('/dlna/control/'.length);
      const soapXml = this.dlna.handleSoapAction(service, headers.get('soapaction') ?? '', body, remoteIp);
      const bytes = this.encoder.encodeInto(soapXml);
      const head =
        'HTTP/1.1 200 OK\r\n' +
        'Content-Type: text/xml; charset="utf-8"\r\n' +
        `Content-Length: ${bytes.length}\r\n` +
        'EXT:\r\nSERVER: HarmonyOS/5.0 UPnP/1.0 CarLiveCast/2.2\r\nConnection: close\r\n\r\n';
      const headBytes = this.encoder.encodeInto(head);
      await conn.send({ data: concatBytes(headBytes, bytes).buffer }).catch(() => {});
      try { conn.close(); } catch (_e) {}
      return;
    }

    if (path === '/stream.mjpeg') {
      const mjpegHead =
        'HTTP/1.1 200 OK\r\n' +
        'Content-Type: multipart/x-mixed-replace; boundary=carliveframe\r\n' +
        'Cache-Control: no-store\r\n' +
        'Access-Control-Allow-Origin: *\r\n' +
        'Access-Control-Allow-Private-Network: true\r\n\r\n';
      await conn.send({ data: mjpegHead }).catch(() => {});
      this.mjpegClients.push(conn);
      return;
    }

    if (path === '/api/status' && method === 'GET') {
      const stats = nativeCapture.getCaptureStats();
      const out: Record<string, Object> = {};
      out['phoneName'] = this.getDeviceDisplayName();
      out['port'] = this.boundPort;
      out['mirrorActive'] = stats.active;
      out['touchControlEnabled'] = false;
      out['width'] = stats.width;
      out['height'] = stats.height;
      out['fps'] = stats.fps;
      out['clientCount'] = this.wsClients.length;
      out['config'] = this.prefs.getConfig().toJsonObject();
      out['dlna'] = this.dlna.getStatusSnapshot().toJsonObject();
      out['addresses'] = NetworkUtils.toJsonList(NetworkUtils.discoverLanAddresses());
      await this.sendJson(conn, 200, JSON.stringify(out));
      return;
    }

    if (path === '/api/dlna/status' && method === 'GET') {
      await this.sendJson(conn, 200, JSON.stringify(this.dlna.getStatusSnapshot().toJsonObject()));
      return;
    }

    if (path === '/api/dlna/toggle' && method === 'POST') {
      let enabled = !this.dlna.isRunning();
      try {
        const obj = JSON.parse(body || '{}') as Record<string, Object>;
        if (obj['enabled'] !== undefined) enabled = Boolean(obj['enabled']);
      } catch (_e) {}
      this.onDlnaToggleFromWeb(enabled);
      await this.sendJson(conn, 200, JSON.stringify(this.dlna.getStatusSnapshot().toJsonObject()));
      return;
    }

    if (path === '/api/dlna/media' && (method === 'GET' || method === 'HEAD')) {
      await this.handleDlnaMediaRelay(conn, query, headers.get('range') ?? '', method === 'HEAD');
      return;
    }

    if (path === '/api/config' && method === 'POST') {
      const cur = this.prefs.getConfig();
      let updated = cur;
      try {
        const obj = JSON.parse(body || '{}') as Record<string, Object>;
        updated = new CastConfig(
          obj['maxSide'] !== undefined ? Number(obj['maxSide']) : cur.maxSide,
          obj['fps'] !== undefined ? Number(obj['fps']) : cur.fps,
          obj['quality'] !== undefined ? Number(obj['quality']) : cur.quality
        );
      } catch (_e) {}
      this.prefs.setConfig(updated);
      nativeCapture.updateConfig(updated.maxSide, updated.fps, updated.quality);
      this.onConfigChangedFromWeb(updated);
      this.broadcastMeta();
      const resp: Record<string, Object> = {};
      resp['ok'] = true;
      resp['config'] = updated.toJsonObject();
      await this.sendJson(conn, 200, JSON.stringify(resp));
      return;
    }

    if (path === '/api/carlink/apps' && method === 'GET') {
      await this.sendJson(conn, 200, JSON.stringify(HarmonyCarLinkLauncher.scanAppsJson()));
      return;
    }

    if (path === '/api/carlink/launch' && method === 'POST') {
      let pkg = '';
      try {
        const obj = JSON.parse(body || '{}') as Record<string, Object>;
        pkg = String(obj['packageName'] ?? '').trim();
      } catch (_e) {}
      const res = await HarmonyCarLinkLauncher.launchApp(this.context, pkg);
      const out: Record<string, Object> = {};
      out['ok'] = res.ok;
      out['message'] = res.message;
      await this.sendJson(conn, 200, JSON.stringify(out));
      return;
    }

    if (path === '/api/media/list' && method === 'GET') {
      await this.sendJson(conn, 200, JSON.stringify(this.mediaRepo.listVideosJson()));
      return;
    }

    if (path === '/api/wallpapers' && method === 'GET') {
      await this.sendJson(conn, 200, JSON.stringify(this.mediaRepo.listWallpapersJson()));
      return;
    }

    if (path.startsWith('/api/media/stream/') && (method === 'GET' || method === 'HEAD')) {
      const id = decodeURIComponent(path.substring('/api/media/stream/'.length));
      await this.handleLocalMediaStream(conn, id, headers.get('range') ?? '', method === 'HEAD');
      return;
    }

    if (path === '/api/playlist' && method === 'GET') {
      await this.sendJson(conn, 200, this.prefs.getPlaylistJson());
      return;
    }

    if (path === '/api/playlist' && method === 'POST') {
      this.prefs.savePlaylistJson(body);
      const note: Record<string, Object> = {};
      note['type'] = 'playlist_updated';
      this.broadcastJson(note);
      await this.sendJson(conn, 200, '{"ok":true}');
      return;
    }

    if (method === 'GET') {
      await this.serveWebAsset(conn, path);
      return;
    }

    await this.sendResponse(conn, 404, 'Not Found', 'text/plain', this.encoder.encodeInto('Not Found'));
  }

  private async serveWebAsset(conn: socket.TCPSocketConnection, rawPath: string): Promise<void> {
    const clean = (rawPath === '/' || rawPath.length === 0) ? 'index.html' : rawPath.replace(/^\/+/, '');
    if (clean.includes('..') || !this.context) {
      await this.sendResponse(conn, 404, 'Not Found', 'text/plain', new Uint8Array(0));
      return;
    }
    try {
      const data: Uint8Array = this.context.resourceManager.getRawFileContentSync(`web/${clean}`);
      let mime = 'application/octet-stream';
      if (clean.endsWith('.html')) mime = 'text/html; charset=utf-8';
      else if (clean.endsWith('.css')) mime = 'text/css; charset=utf-8';
      else if (clean.endsWith('.js')) mime = 'application/javascript; charset=utf-8';
      else if (clean.endsWith('.svg')) mime = 'image/svg+xml';
      else if (clean.endsWith('.png')) mime = 'image/png';
      else if (clean.endsWith('.json')) mime = 'application/json; charset=utf-8';
      await this.sendResponse(conn, 200, 'OK', mime, data, clean.startsWith('vendor/') ? 86400 : 0);
    } catch (_err) {
      await this.sendResponse(conn, 404, 'Not Found', 'text/plain', this.encoder.encodeInto('404 Not Found'));
    }
  }

  private async handleLocalMediaStream(
    conn: socket.TCPSocketConnection,
    id: string,
    rangeHeader: string,
    headOnly: boolean
  ): Promise<void> {
    const item = this.mediaRepo.findById(id);
    if (!item) {
      await this.sendResponse(conn, 404, 'Not Found', 'text/plain', new Uint8Array(0));
      return;
    }

    let file: fs.File | null = null;
    try {
      file = fs.openSync(item.uri, fs.OpenMode.READ_ONLY);
      const stat = fs.statSync(file.fd);
      const total = stat.size;
      if (total <= 0) {
        await this.sendResponse(conn, 404, 'Not Found', 'text/plain', new Uint8Array(0));
        return;
      }

      let start = 0;
      let end = total - 1;
      let isPartial = false;
      if (rangeHeader.startsWith('bytes=')) {
        isPartial = true;
        const spec = rangeHeader.substring(6).split(',')[0].trim();
        const dash = spec.indexOf('-');
        if (dash >= 0) {
          const sPart = spec.substring(0, dash).trim();
          const ePart = spec.substring(dash + 1).trim();
          if (sPart.length > 0) start = Math.max(0, parseInt(sPart, 10) || 0);
          if (ePart.length > 0) end = Math.min(total - 1, parseInt(ePart, 10) || (total - 1));
        }
      }
      if (start > end || start >= total) {
        await this.sendResponse(conn, 416, 'Range Not Satisfiable', 'text/plain', new Uint8Array(0));
        return;
      }

      const contentLen = end - start + 1;
      const head =
        `HTTP/1.1 ${isPartial ? '206 Partial Content' : '200 OK'}\r\n` +
        `Content-Type: ${item.mimeType}\r\n` +
        'Accept-Ranges: bytes\r\n' +
        `Content-Length: ${contentLen}\r\n` +
        (isPartial ? `Content-Range: bytes ${start}-${end}/${total}\r\n` : '') +
        'Access-Control-Allow-Origin: *\r\nAccess-Control-Allow-Private-Network: true\r\nConnection: close\r\n\r\n';
      await conn.send({ data: head });

      if (!headOnly) {
        const chunkBuf = new ArrayBuffer(65536);
        let offset = start;
        let remaining = contentLen;
        while (remaining > 0 && this.running) {
          const toRead = Math.min(65536, remaining);
          const n = fs.readSync(file.fd, chunkBuf, { offset: offset, length: toRead });
          if (n <= 0) break;
          const slice = n === 65536 ? chunkBuf : chunkBuf.slice(0, n);
          await conn.send({ data: slice });
          offset += n;
          remaining -= n;
        }
      }
    } catch (_err) {
      // Client closed or unreadable URI
    } finally {
      if (file !== null) {
        try { fs.closeSync(file); } catch (_e) {}
      }
      try { conn.close(); } catch (_e) {}
    }
  }

  private async handleDlnaMediaRelay(
    conn: socket.TCPSocketConnection,
    query: string,
    rangeHeader: string,
    headOnly: boolean
  ): Promise<void> {
    const params = this.parseQuery(query);
    let targetUrl = '';
    if (params.has('sid')) {
      const sid = parseInt(params.get('sid') ?? '-1', 10);
      targetUrl = this.dlna.getActiveSessionUri(sid);
    } else if (params.has('seg')) {
      targetUrl = this.dlna.resolveAllowedSegment(params.get('seg') ?? '');
    }

    if (targetUrl.length === 0) {
      await this.sendResponse(conn, 404, 'Not Found', 'text/plain', new Uint8Array(0));
      return;
    }

    const req = http.createHttp();
    try {
      const reqHeaders: Record<string, string> = {};
      reqHeaders['Accept'] = '*/*';
      if (rangeHeader.length > 0) reqHeaders['Range'] = rangeHeader;

      const resp = await req.request(targetUrl, {
        method: headOnly ? http.RequestMethod.HEAD : http.RequestMethod.GET,
        header: reqHeaders,
        expectDataType: http.HttpDataType.ARRAY_BUFFER,
        connectTimeout: 10000,
        readTimeout: 20000
      });

      const code = resp.responseCode;
      const respHeaderMap = resp.header as Record<string, string>;
      const ct = respHeaderMap['content-type'] ?? respHeaderMap['Content-Type'] ?? 'application/octet-stream';
      const bodyBytes = resp.result instanceof ArrayBuffer ? new Uint8Array(resp.result) : new Uint8Array(0);
      const head =
        `HTTP/1.1 ${code} OK\r\n` +
        `Content-Type: ${ct}\r\n` +
        `Content-Length: ${bodyBytes.length}\r\n` +
        'Accept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Private-Network: true\r\nConnection: close\r\n\r\n';
      const headBytes = this.encoder.encodeInto(head);
      await conn.send({ data: headOnly ? headBytes.buffer : concatBytes(headBytes, bodyBytes).buffer });
    } catch (_err) {
      await this.sendResponse(conn, 502, 'Bad Gateway', 'text/plain', new Uint8Array(0));
    } finally {
      req.destroy();
      try { conn.close(); } catch (_e) {}
    }
  }

  private parseQuery(query: string): Map<string, string> {
    const map = new Map<string, string>();
    if (query.length === 0) return map;
    const pairs = query.split('&');
    for (let i = 0; i < pairs.length; i++) {
      const idx = pairs[i].indexOf('=');
      if (idx > 0) {
        map.set(decodeURIComponent(pairs[i].substring(0, idx)), decodeURIComponent(pairs[i].substring(idx + 1)));
      }
    }
    return map;
  }

  private async sendJson(conn: socket.TCPSocketConnection, code: number, json: string): Promise<void> {
    await this.sendResponse(conn, code, code === 200 ? 'OK' : 'Error', 'application/json; charset=utf-8', this.encoder.encodeInto(json));
  }

  private async sendResponse(
    conn: socket.TCPSocketConnection,
    code: number,
    reason: string,
    contentType: string,
    body: Uint8Array,
    cacheSeconds: number = 0
  ): Promise<void> {
    const cache = cacheSeconds > 0 ? `public, max-age=${cacheSeconds}` : 'no-store';
    const head =
      `HTTP/1.1 ${code} ${reason}\r\n` +
      `Content-Type: ${contentType}\r\n` +
      `Content-Length: ${body.length}\r\n` +
      `Cache-Control: ${cache}\r\n` +
      'Access-Control-Allow-Origin: *\r\n' +
      'Access-Control-Allow-Private-Network: true\r\n' +
      'Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n' +
      'Access-Control-Allow-Headers: Content-Type, Range\r\n' +
      'Connection: close\r\n\r\n';
    const headBytes = this.encoder.encodeInto(head);
    const combined = body.length > 0 ? concatBytes(headBytes, body) : headBytes;
    await conn.send({ data: combined.buffer }).catch(() => {});
    try { conn.close(); } catch (_e) {}
  }
}
