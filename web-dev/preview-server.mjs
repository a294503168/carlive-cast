import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const WEB_ROOT = path.resolve(__dirname, '../android-app/app/src/main/assets/web');
const PORT = parseInt(process.env.PORT || '8080', 10);

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.json': 'application/json; charset=utf-8',
};

let config = { maxSide: 720, fps: 30, quality: 85 };
let simStreaming = true;
let activeSimApp = '百度 CarLife+ · 导航首页';
let lastTouch = null;

let streams = [
  {
    id: 'demo_hls_1',
    title: '演示测试流 · Big Buck Bunny (HLS)',
    url: 'https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8',
    isLive: true,
  },
];

const mockCarLinkApps = [
  { id: 'carlife', name: '百度 CarLife+', subtitle: '全品牌车载互联', category: 'carlink', accentHex: '#3B82F6', iconText: 'CL', packageName: 'com.baidu.carlife', installed: true },
  { id: 'carwith', name: '小米 CarWith', subtitle: '澎湃智联 / MIUI 车联', category: 'carlink', accentHex: '#F97316', iconText: 'CW', packageName: 'com.miui.carlink', installed: true },
  { id: 'hicar', name: '华为 HiCar / 荣耀车联', subtitle: '鸿蒙智慧车载', category: 'carlink', accentHex: '#EF4444', iconText: 'HC', packageName: 'com.huawei.hicar', installed: true },
  { id: 'oppo_car', name: 'OPPO Car+ 车联', subtitle: 'OPPO / 一加 / 真我', category: 'carlink', accentHex: '#10B981', iconText: 'C+', packageName: 'com.heytap.carlink', installed: true },
  { id: 'vivo_jovi', name: 'vivo Jovi InCar', subtitle: 'vivo / iQOO 智能车载', category: 'carlink', accentHex: '#6366F1', iconText: 'JV', packageName: 'com.vivo.car.networking', installed: false },
  { id: 'amap', name: '高德地图', subtitle: '车载 / 手机导航', category: 'nav', accentHex: '#38BDF8', iconText: '高', packageName: 'com.autonavi.minimap', installed: true },
  { id: 'baidumap', name: '百度地图', subtitle: '实景车道导航', category: 'nav', accentHex: '#2563EB', iconText: '百', packageName: 'com.baidu.BaiduMap', installed: true },
  { id: 'qqmusic', name: 'QQ 音乐', subtitle: '高品质车载曲库', category: 'media', accentHex: '#22C55E', iconText: 'Q', packageName: 'com.tencent.qqmusic', installed: true },
  { id: 'netease', name: '网易云音乐', subtitle: '歌单与播客', category: 'media', accentHex: '#DC2626', iconText: '云', packageName: 'com.netease.cloudmusic', installed: true },
];

// ==================== Minimal Pure-Node PNG Encoder (Simulated Phone Screen) ====================
const CRC_TABLE = (() => {
  const tbl = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
    tbl[n] = c >>> 0;
  }
  return tbl;
})();

function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function pngChunk(type, data) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length, 0);
  const typeBuf = Buffer.from(type, 'ascii');
  const crcBuf = Buffer.alloc(4);
  crcBuf.writeUInt32BE(crc32(Buffer.concat([typeBuf, data])), 0);
  return Buffer.concat([len, typeBuf, data, crcBuf]);
}

function encodePngRgba(width, height, rgba) {
  const stride = width * 4;
  const raw = Buffer.alloc((stride + 1) * height);
  for (let y = 0; y < height; y++) {
    const rowOff = y * (stride + 1);
    raw[rowOff] = 0;
    rgba.copy(raw, rowOff + 1, y * stride, (y + 1) * stride);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // RGBA
  const sig = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  return Buffer.concat([
    sig,
    pngChunk('IHDR', ihdr),
    pngChunk('IDAT', zlib.deflateSync(raw, { level: 1 })),
    pngChunk('IEND', Buffer.alloc(0)),
  ]);
}

function renderSimulatedPhoneFrame(tick) {
  const w = 270;
  const h = 585;
  const rgba = Buffer.alloc(w * h * 4);

  const fillRect = (x0, y0, rw, rh, r, g, b, a = 255) => {
    const sx = Math.max(0, Math.floor(x0));
    const sy = Math.max(0, Math.floor(y0));
    const ex = Math.min(w, Math.floor(x0 + rw));
    const ey = Math.min(h, Math.floor(y0 + rh));
    for (let y = sy; y < ey; y++) {
      for (let x = sx; x < ex; x++) {
        const i = (y * w + x) * 4;
        rgba[i] = r; rgba[i + 1] = g; rgba[i + 2] = b; rgba[i + 3] = a;
      }
    }
  };

  // Deep cockpit phone gradient backdrop
  for (let y = 0; y < h; y++) {
    const t = y / h;
    const r = Math.round(10 + 14 * Math.sin(t * Math.PI));
    const g = Math.round(18 + 26 * (1 - t));
    const b = Math.round(30 + 30 * (1 - t * 0.5));
    for (let x = 0; x < w; x++) {
      const i = (y * w + x) * 4;
      rgba[i] = r; rgba[i + 1] = g; rgba[i + 2] = b; rgba[i + 3] = 255;
    }
  }

  // Status bar + dynamic island
  fillRect(92, 14, 86, 18, 6, 10, 14);

  // Navigation map area with animated highway route
  fillRect(16, 48, w - 32, 270, 14, 26, 39);
  for (let gx = 32; gx < w - 24; gx += 28) fillRect(gx, 48, 1, 270, 26, 44, 62);
  for (let gy = 68; gy < 312; gy += 28) fillRect(16, gy, w - 32, 1, 26, 44, 62);

  // Glowing navigation route line
  fillRect(128, 72, 14, 224, 56, 189, 248);
  const carY = 255 - ((tick * 4) % 150);
  fillRect(121, carY, 28, 28, 125, 226, 209);
  fillRect(128, carY + 7, 14, 14, 8, 24, 34);

  // Turn-by-turn nav card
  fillRect(24, 58, w - 48, 52, 16, 42, 54);
  fillRect(36, 70, 28, 28, 125, 226, 209);
  fillRect(76, 72, 110, 10, 232, 244, 250);
  fillRect(76, 88, 74, 7, 148, 163, 184);

  // CarLink app quick widgets row
  fillRect(16, 332, 112, 92, 22, 31, 44);
  fillRect(28, 344, 36, 36, 59, 130, 246);
  fillRect(28, 390, 82, 9, 226, 232, 240);

  fillRect(142, 332, 112, 92, 22, 31, 44);
  fillRect(154, 344, 36, 36, 183, 149, 255);
  fillRect(154, 390, 82, 9, 226, 232, 240);

  // Music player widget with live animated progress bar
  fillRect(16, 438, w - 32, 82, 20, 29, 41);
  fillRect(28, 452, 52, 52, 34, 197, 94);
  fillRect(92, 460, 126, 10, 241, 245, 249);
  fillRect(92, 478, 86, 7, 148, 163, 184);
  const progW = 24 + ((tick * 5) % 130);
  fillRect(92, 496, 148, 5, 48, 62, 78);
  fillRect(92, 496, progW, 5, 125, 226, 209);

  // Bottom dock icons
  fillRect(16, 534, w - 32, 38, 13, 20, 29);
  const dockColors = [[59, 130, 246], [249, 115, 22], [16, 185, 129], [183, 149, 255]];
  dockColors.forEach((c, idx) => fillRect(34 + idx * 54, 542, 32, 22, c[0], c[1], c[2]));

  // Touch confirmation dot if recently touched
  if (lastTouch && Date.now() - lastTouch.ts < 2500) {
    const tx = Math.round(lastTouch.x * w);
    const ty = Math.round(lastTouch.y * h);
    fillRect(tx - 10, ty - 10, 20, 20, 248, 113, 113);
  }

  return encodePngRgba(w, h, rgba);
}

// ==================== Minimal RFC 6455 WebSocket Hub ====================
const wsClients = new Set();

function wsSend(socket, opcode, payloadBuf) {
  if (socket.destroyed) return;
  const len = payloadBuf.length;
  let header;
  if (len < 126) {
    header = Buffer.from([0x80 | opcode, len]);
  } else if (len <= 65535) {
    header = Buffer.alloc(4);
    header[0] = 0x80 | opcode;
    header[1] = 126;
    header.writeUInt16BE(len, 2);
  } else {
    header = Buffer.alloc(10);
    header[0] = 0x80 | opcode;
    header[1] = 127;
    header.writeBigUInt64BE(BigInt(len), 2);
  }
  try {
    socket.write(Buffer.concat([header, payloadBuf]));
  } catch (_) {}
}

function wsSendJson(socket, obj) {
  wsSend(socket, 0x01, Buffer.from(JSON.stringify(obj), 'utf8'));
}

function broadcastJson(obj) {
  const buf = Buffer.from(JSON.stringify(obj), 'utf8');
  for (const s of wsClients) wsSend(s, 0x01, buf);
}

const server = http.createServer((req, res) => {
  const urlObj = new URL(req.url, `http://127.0.0.1:${PORT}`);
  const pathname = urlObj.pathname;

  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Range');
  if (req.method === 'OPTIONS') {
    res.writeHead(204);
    res.end();
    return;
  }

  if (pathname === '/api/status') {
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({
      phoneName: '预览模拟手机 (Xiaomi 15 · CarWith)',
      port: PORT,
      mirrorActive: true,
      touchControlEnabled: true,
      width: 270,
      height: 585,
      fps: 12,
      clientCount: wsClients.size,
      config,
      addresses: [
        { ip: '192.168.43.1', iface: 'ap0', label: '手机热点（车机连手机推荐）', isHotspot: true },
        { ip: '192.168.1.108', iface: 'wlan0', label: 'Wi-Fi 局域网（手机连车机推荐）', isHotspot: false },
      ],
    }));
    return;
  }

  if (pathname === '/api/carlink/apps') {
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify(mockCarLinkApps));
    return;
  }

  if (pathname === '/api/carlink/launch' && req.method === 'POST') {
    let body = '';
    req.on('data', (c) => (body += c));
    req.on('end', () => {
      try {
        const { packageName } = JSON.parse(body || '{}');
        const found = mockCarLinkApps.find((a) => a.packageName === packageName);
        activeSimApp = found ? found.name : packageName;
        res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
        res.end(JSON.stringify({ ok: true, message: `已模拟启动「${activeSimApp}」` }));
      } catch (_) {
        res.writeHead(400);
        res.end('{}');
      }
    });
    return;
  }

  if (pathname === '/api/config' && req.method === 'POST') {
    let body = '';
    req.on('data', (c) => (body += c));
    req.on('end', () => {
      try {
        config = { ...config, ...JSON.parse(body || '{}') };
      } catch (_) {}
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ ok: true, config }));
    });
    return;
  }

  if (pathname === '/api/media/list') {
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify([]));
    return;
  }

  if (pathname === '/api/wallpapers') {
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify([]));
    return;
  }

  if (pathname === '/api/sim/stop') {
    simStreaming = false;
    broadcastJson({ type: 'meta', mirrorActive: false });
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end('{"ok":true}');
    return;
  }

  if (pathname === '/api/sim/start') {
    simStreaming = true;
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end('{"ok":true}');
    return;
  }

  if (pathname === '/api/playlist' && req.method === 'GET') {
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify(streams));
    return;
  }

  if (pathname === '/api/sim/dlna' && req.method === 'POST') {
    let body = '';
    req.on('data', (c) => (body += c));
    req.on('end', () => {
      let data = {};
      try { data = JSON.parse(body || '{}'); } catch (_) {}
      const payload = {
        type: 'dlna_play',
        sessionId: Date.now(),
        title: data.title || 'B站模拟 DLNA 视频 (Big Buck Bunny)',
        directUrl: data.directUrl || 'https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8',
        relayUrl: '/api/dlna/media?sid=1',
        url: data.directUrl || 'https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8',
        isHls: data.isHls !== false,
      };
      for (const s of wsClients) wsSendJson(s, payload);
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ ok: true, clients: wsClients.size }));
    });
    return;
  }

  if (pathname === '/api/sim/disconnect' && req.method === 'POST') {
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end('{"ok":true}');
    setTimeout(() => {
      for (const s of wsClients) {
        try { s.destroy(); } catch (_) {}
      }
      wsClients.clear();
      server.close();
      process.exit(0);
    }, 80);
    return;
  }

  if (pathname === '/api/playlist' && req.method === 'POST') {
    let body = '';
    req.on('data', (c) => (body += c));
    req.on('end', () => {
      try {
        streams = JSON.parse(body || '[]');
      } catch (_) {}
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end('{"ok":true}');
    });
    return;
  }

  // Static files from Android assets/web
  const rel = pathname === '/' ? 'index.html' : pathname.replace(/^\/+/, '');
  const fullPath = path.resolve(WEB_ROOT, rel);
  if (!fullPath.startsWith(WEB_ROOT) || !fs.existsSync(fullPath)) {
    res.writeHead(404);
    res.end('Not found');
    return;
  }
  const ext = path.extname(fullPath);
  res.writeHead(200, { 'Content-Type': MIME[ext] || 'application/octet-stream' });
  fs.createReadStream(fullPath).pipe(res);
});

server.on('upgrade', (req, socket) => {
  if (req.url !== '/ws/screen') {
    socket.destroy();
    return;
  }
  const key = req.headers['sec-websocket-key'];
  const accept = crypto
    .createHash('sha1')
    .update(key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11')
    .digest('base64');

  socket.write(
    'HTTP/1.1 101 Switching Protocols\r\n' +
      'Upgrade: websocket\r\n' +
      'Connection: Upgrade\r\n' +
      `Sec-WebSocket-Accept: ${accept}\r\n\r\n`
  );
  wsClients.add(socket);

  wsSendJson(socket, {
    type: 'meta',
    phoneName: '预览模拟手机 (Xiaomi 15 · CarWith)',
    mirrorActive: true,
    touchControlEnabled: true,
    width: 270,
    height: 585,
    config,
  });

  let buf = Buffer.alloc(0);
  socket.on('data', (chunk) => {
    buf = Buffer.concat([buf, chunk]);
    while (buf.length >= 2) {
      const opcode = buf[0] & 0x0f;
      const masked = (buf[1] & 0x80) !== 0;
      let len = buf[1] & 0x7f;
      let off = 2;
      if (len === 126) {
        if (buf.length < 4) return;
        len = buf.readUInt16BE(2);
        off = 4;
      } else if (len === 127) {
        if (buf.length < 10) return;
        len = Number(buf.readBigUInt64BE(2));
        off = 10;
      }
      const total = off + (masked ? 4 : 0) + len;
      if (buf.length < total) return;
      const mask = masked ? buf.subarray(off, off + 4) : null;
      const payload = Buffer.from(buf.subarray(off + (masked ? 4 : 0), total));
      if (mask) {
        for (let i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
      }
      buf = buf.subarray(total);

      if (opcode === 0x08) {
        socket.end();
        return;
      }
      if (opcode === 0x01) {
        try {
          const msg = JSON.parse(payload.toString('utf8'));
          if (msg.type === 'ping') {
            wsSendJson(socket, { type: 'pong', ts: msg.ts });
          } else if (msg.type === 'touch_tap') {
            lastTouch = { x: msg.x, y: msg.y, ts: Date.now() };
          } else if (msg.type === 'launch_app') {
            const found = mockCarLinkApps.find((a) => a.packageName === msg.packageName);
            activeSimApp = found ? found.name : msg.packageName;
            wsSendJson(socket, { type: 'launch_result', ok: true, message: `已模拟在手机端启动「${activeSimApp}」` });
          } else if (msg.type === 'nav_key') {
            wsSendJson(socket, { type: 'launch_result', ok: true, message: `已执行手机导航键：${msg.key}` });
          }
        } catch (_) {}
      }
    }
  });

  socket.on('close', () => wsClients.delete(socket));
  socket.on('error', () => wsClients.delete(socket));
});

let tick = 0;
setInterval(() => {
  if (wsClients.size === 0 || !simStreaming) return;
  const frame = renderSimulatedPhoneFrame(tick++);
  for (const s of wsClients) wsSend(s, 0x02, frame);
}, 100);

server.listen(PORT, '127.0.0.1', () => {
  console.log(`CarLive Cast Preview Server running at http://127.0.0.1:${PORT}`);
});
