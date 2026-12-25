/* =========================================================================
   极屏投屏 Live · Car Browser Cockpit Controller
   Features:
   - Low-latency Binary WebSocket JPEG phone screen mirroring + MJPEG fallback
   - Far-left anchored resizable mirror panel with auto aspect-fit & rotation
   - Right-side all-in-one media player (Phone videos, HLS M3U8, MP4, Live Wallpapers)
   - Three fullscreen modes: Whole Page / Mirror-Only / Player-Only
   ========================================================================= */

(() => {
  'use strict';

  const STORAGE_KEYS = {
    theme: 'carlive_theme',
    mirrorWidth: 'carlive_mirror_width',
    widthMode: 'carlive_width_mode',
    transport: 'carlive_transport',
    streams: 'carlive_streams_v1',
    wallpaper: 'carlive_wallpaper',
    wallpaperMediaId: 'carlive_wallpaper_media_id',
    wallpaperMuted: 'carlive_wallpaper_muted',
    clock: 'carlive_clock',
    volume: 'carlive_volume',
    autoWallpaperOnStop: 'carlive_auto_wp_on_stop',
    disconnectMode: 'carlive_disconnect_mode_v2',
    dlnaKeepOnStop: 'carlive_dlna_keep_on_stop',
    lastDlnaVideo: 'carlive_last_dlna_video_v1',
    knownPhones: 'carlive_known_phones_v1',
  };

  // ==================== IndexedDB Offline Wallpaper Vault ====================
  const OfflineWallpaperDB = (() => {
    const DB_NAME = 'carlive_offline_db';
    const STORE = 'wallpapers';
    let dbPromise = null;

    function open() {
      if (dbPromise) return dbPromise;
      dbPromise = new Promise((resolve, reject) => {
        if (!window.indexedDB) {
          reject(new Error('IndexedDB unavailable'));
          return;
        }
        const req = indexedDB.open(DB_NAME, 1);
        req.onupgradeneeded = () => {
          const db = req.result;
          if (!db.objectStoreNames.contains(STORE)) {
            db.createObjectStore(STORE, { keyPath: 'id' });
          }
        };
        req.onsuccess = () => resolve(req.result);
        req.onerror = () => reject(req.error);
      });
      return dbPromise;
    }

    async function getAll() {
      try {
        const db = await open();
        return await new Promise((resolve) => {
          const tx = db.transaction(STORE, 'readonly');
          const req = tx.objectStore(STORE).getAll();
          req.onsuccess = () => resolve(req.result || []);
          req.onerror = () => resolve([]);
        });
      } catch (_) {
        return [];
      }
    }

    async function get(id) {
      try {
        const db = await open();
        return await new Promise((resolve) => {
          const tx = db.transaction(STORE, 'readonly');
          const req = tx.objectStore(STORE).get(id);
          req.onsuccess = () => resolve(req.result || null);
          req.onerror = () => resolve(null);
        });
      } catch (_) {
        return null;
      }
    }

    async function put(record) {
      try {
        const db = await open();
        return await new Promise((resolve) => {
          const tx = db.transaction(STORE, 'readwrite');
          tx.objectStore(STORE).put(record);
          tx.oncomplete = () => resolve(true);
          tx.onerror = () => resolve(false);
        });
      } catch (_) {
        return false;
      }
    }

    async function remove(id) {
      try {
        const db = await open();
        return await new Promise((resolve) => {
          const tx = db.transaction(STORE, 'readwrite');
          tx.objectStore(STORE).delete(id);
          tx.oncomplete = () => resolve(true);
          tx.onerror = () => resolve(false);
        });
      } catch (_) {
        return false;
      }
    }

    return { getAll, get, put, remove };
  })();

  // ==================== DOM References ====================
  const $ = (id) => document.getElementById(id);

  const el = {
    topDock: $('topDock'),
    dockRevealHandle: $('dockRevealHandle'),
    btnSwitchPhone: $('btnSwitchPhone'),
    btnTheme: $('btnTheme'),
    themeIcon: $('themeIcon'),
    themeLabel: $('themeLabel'),
    btnSettings: $('btnSettings'),
    btnPageFullscreen: $('btnPageFullscreen'),
    pageFsLabel: $('pageFsLabel'),

    cockpitRail: $('cockpitRail'),
    cockpitStage: $('cockpitStage'),
    railClock: $('railClock'),
    railStatusDot: $('railStatusDot'),
    railStatusLabel: $('railStatusLabel'),
    btnRailPhone: $('btnRailPhone'),
    btnRailTheme: $('btnRailTheme'),
    railThemeIcon: $('railThemeIcon'),
    btnRailSettings: $('btnRailSettings'),
    btnRailFullscreen: $('btnRailFullscreen'),

    homeMediaSubtitle: $('homeMediaSubtitle'),
    btnHomeMediaTarget: $('btnHomeMediaTarget'),
    btnHomeOpenMedia: $('btnHomeOpenMedia'),
    btnHomeOpenWallpaperFull: $('btnHomeOpenWallpaperFull'),
    btnHomePrev: $('btnHomePrev'),
    btnHomePlayPause: $('btnHomePlayPause'),
    btnHomeNext: $('btnHomeNext'),
    btnHomeMute: $('btnHomeMute'),
    btnHomeSwitchWp: $('btnHomeSwitchWp'),
    btnHomeToSplit: $('btnHomeToSplit'),
    btnHomeRefreshCarLink: $('btnHomeRefreshCarLink'),
    homeCarLinkGrid: $('homeCarLinkGrid'),
    btnMirrorToSplit: $('btnMirrorToSplit'),
    mirrorDragBar: $('mirrorDragBar'),
    btnMirrorFloatTop: $('btnMirrorFloatTop'),
    btnMirrorFloat: $('btnMirrorFloat'),
    mirrorFloatLabel: $('mirrorFloatLabel'),
    mirrorCornerResizer: $('mirrorCornerResizer'),

    mirrorPanel: $('mirrorPanel'),
    mirrorViewport: $('mirrorViewport'),
    mirrorCanvas: $('mirrorCanvas'),
    mirrorMjpeg: $('mirrorMjpeg'),
    touchRippleLayer: $('touchRippleLayer'),
    carLinkSheet: $('carLinkSheet'),
    carLinkTouchBadge: $('carLinkTouchBadge'),
    carLinkAppGrid: $('carLinkAppGrid'),
    btnRefreshCarLink: $('btnRefreshCarLink'),
    btnCloseCarLink: $('btnCloseCarLink'),
    btnNavBack: $('btnNavBack'),
    btnNavHome: $('btnNavHome'),
    btnNavRecents: $('btnNavRecents'),
    btnCarLinkApps: $('btnCarLinkApps'),
    btnToggleTouch: $('btnToggleTouch'),
    touchBtnLabel: $('touchBtnLabel'),
    mirrorStandby: $('mirrorStandby'),
    standbyStateLabel: $('standbyStateLabel'),
    standbyDesc: $('standbyDesc'),
    standbyDeviceName: $('standbyDeviceName'),
    standbyProtocol: $('standbyProtocol'),
    mirrorStatusDot: $('mirrorStatusDot'),
    mirrorStatusText: $('mirrorStatusText'),
    mirrorMetrics: $('mirrorMetrics'),
    btnReconnectMirror: $('btnReconnectMirror'),
    btnStandbySwitchPhone: $('btnStandbySwitchPhone'),
    btnPureWallpaperMode: $('btnPureWallpaperMode'),
    btnMinimizeStandby: $('btnMinimizeStandby'),
    btnHideStandby: $('btnHideStandby'),
    btnOpenConnHelp: $('btnOpenConnHelp'),
    miniDisconnectPill: $('miniDisconnectPill'),
    miniDisconnectDot: $('miniDisconnectDot'),
    miniDisconnectText: $('miniDisconnectText'),
    btnMiniRestoreSplit: $('btnMiniRestoreSplit'),
    btnMiniSwitchPhone: $('btnMiniSwitchPhone'),
    btnMiniReconnect: $('btnMiniReconnect'),
    btnMiniDismiss: $('btnMiniDismiss'),
    btnMirrorFit: $('btnMirrorFit'),
    mirrorFitLabel: $('mirrorFitLabel'),
    btnMirrorAutoWidth: $('btnMirrorAutoWidth'),
    btnMirrorRotate: $('btnMirrorRotate'),
    btnMirrorFreeze: $('btnMirrorFreeze'),
    mirrorFreezeLabel: $('mirrorFreezeLabel'),
    btnMirrorFullscreen: $('btnMirrorFullscreen'),
    btnMirrorFullscreenTop: $('btnMirrorFullscreenTop'),
    mirrorFsLabel: $('mirrorFsLabel'),

    splitResizer: $('splitResizer'),

    playerPanel: $('playerPanel'),
    playerViewport: $('playerViewport'),
    wallpaperCanvas: $('wallpaperCanvas'),
    wallpaperVideo: $('wallpaperVideo'),
    wallpaperImage: $('wallpaperImage'),
    wallpaperEdgeFade: $('wallpaperEdgeFade'),
    cockpitClockHud: $('cockpitClockHud'),
    hudClockTime: $('hudClockTime'),
    hudClockDate: $('hudClockDate'),
    mediaVideo: $('mediaVideo'),
    playerLoader: $('playerLoader'),
    playerErrorOverlay: $('playerErrorOverlay'),
    playerErrorTitle: $('playerErrorTitle'),
    playerErrorMsg: $('playerErrorMsg'),
    btnRetryPlay: $('btnRetryPlay'),
    btnBackToWallpaper: $('btnBackToWallpaper'),

    nowPlayingPill: $('nowPlayingPill'),
    playerSourceBadge: $('playerSourceBadge'),
    playerTitle: $('playerTitle'),
    btnToggleDrawer: $('btnToggleDrawer'),
    btnPlayerFullscreen: $('btnPlayerFullscreen'),
    btnPlayerFullscreenTop: $('btnPlayerFullscreenTop'),
    playerFsLabel: $('playerFsLabel'),

    seekRow: $('seekRow'),
    seekSlider: $('seekSlider'),
    timeCurrent: $('timeCurrent'),
    timeTotal: $('timeTotal'),
    liveBadge: $('liveBadge'),
    btnPrevTrack: $('btnPrevTrack'),
    btnPlayPause: $('btnPlayPause'),
    btnNextTrack: $('btnNextTrack'),
    btnMute: $('btnMute'),
    volumeSlider: $('volumeSlider'),
    btnSpeed: $('btnSpeed'),
    btnLoop: $('btnLoop'),
    btnPlayerFit: $('btnPlayerFit'),
    btnWallpaperMute: $('btnWallpaperMute'),
    btnWallpaperClock: $('btnWallpaperClock'),

    playlistDrawer: $('playlistDrawer'),
    btnCloseDrawer: $('btnCloseDrawer'),
    btnRefreshPhoneMedia: $('btnRefreshPhoneMedia'),
    localFileInput: $('localFileInput'),
    phoneMediaList: $('phoneMediaList'),
    addUrlForm: $('addUrlForm'),
    inputStreamTitle: $('inputStreamTitle'),
    inputStreamUrl: $('inputStreamUrl'),
    btnOpenM3uImport: $('btnOpenM3uImport'),
    streamList: $('streamList'),
    btnRefreshWallpapers: $('btnRefreshWallpapers'),
    wallpaperFileInput: $('wallpaperFileInput'),
    customWallpaperList: $('customWallpaperList'),
    wallpaperGrid: $('wallpaperGrid'),

    settingsModal: $('settingsModal'),
    btnCloseSettings: $('btnCloseSettings'),
    btnOpenPhoneSwitchFromSettings: $('btnOpenPhoneSwitchFromSettings'),
    lanAddressesBox: $('lanAddressesBox'),
    selResolution: $('selResolution'),
    selFps: $('selFps'),
    selQuality: $('selQuality'),
    selTransport: $('selTransport'),
    selWidthPreset: $('selWidthPreset'),
    selAutoWallpaper: $('selAutoWallpaper'),
    selDlnaKeepOnStop: $('selDlnaKeepOnStop'),
    selDisconnectMode: $('selDisconnectMode'),

    phoneSwitchModal: $('phoneSwitchModal'),
    btnClosePhoneSwitch: $('btnClosePhoneSwitch'),
    phoneHostForm: $('phoneHostForm'),
    inputPhoneHost: $('inputPhoneHost'),
    btnScanLanPhones: $('btnScanLanPhones'),
    lanScanStatus: $('lanScanStatus'),
    knownPhonesList: $('knownPhonesList'),

    m3uModal: $('m3uModal'),
    btnCloseM3u: $('btnCloseM3u'),
    btnCancelM3u: $('btnCancelM3u'),
    btnConfirmM3u: $('btnConfirmM3u'),
    m3uFileInput: $('m3uFileInput'),
    m3uTextArea: $('m3uTextArea'),

    toast: $('toast'),
  };

  // ==================== App State ====================
  const state = {
    theme: localStorage.getItem(STORAGE_KEYS.theme) || 'dark',
    layoutMode: 'home', // 'home' | 'split' | 'mirror-only' | 'player-only'
    widthMode: localStorage.getItem(STORAGE_KEYS.widthMode) || 'auto',
    customWidthPx: parseInt(localStorage.getItem(STORAGE_KEYS.mirrorWidth) || '340', 10),

    // Multi-phone active host (allows switching phones live WITHOUT reloading or stopping video!)
    activeHost: location.host,
    knownPhones: (() => {
      try {
        const parsed = JSON.parse(localStorage.getItem(STORAGE_KEYS.knownPhones) || '[]');
        return Array.isArray(parsed) ? parsed : [];
      } catch (_) {
        return [];
      }
    })(),
    reconnectFailCount: 0,
    autoFailoverInProgress: false,
    lanScanRunning: false,

    // Mirror state
    transport: localStorage.getItem(STORAGE_KEYS.transport) || 'ws',
    ws: null,
    wsReconnectTimer: null,
    mirrorConnected: false,
    mirrorActive: false,
    mirrorFrozen: false,
    mirrorFloating: false,
    floatRect: { x: 132, y: 28, w: 420, h: 720 },
    homeMediaTarget: 'car', // 'car' | 'phone'
    dlnaActive: false,
    dlnaSessionId: 0,
    dlnaAutoMuted: false,
    dlnaLastSyncAt: 0,
    dlnaPlaybackSource: 'direct', // 'direct' | 'relay'
    dlnaNativeHlsTried: false,
    dlnaHlsFallbackTried: false,
    dlnaRelayTried: false,
    dlnaDirectMidRetryTried: false,
    dlnaSavedTime: 0,
    dlnaKeepOnStop: localStorage.getItem(STORAGE_KEYS.dlnaKeepOnStop) !== '0',
    touchServiceEnabled: false,
    touchInteractive: true,
    carLinkApps: [],
    mirrorFit: 'contain', // 'contain' | 'cover'
    mirrorRotation: 0, // 0 | 90 | 180 | 270
    phoneWidth: 720,
    phoneHeight: 1600,
    phoneName: 'Android 手机',
    decodingFrame: false,
    pendingBlob: null,
    lastRawBlob: null,
    frameCounter: 0,
    lastFpsCheck: performance.now(),
    currentFps: 0,
    rttMs: 0,
    config: { maxSide: 0, fps: 30, quality: 85 },
    viewportReportTimer: null,
    lastReportedVpW: 0,
    lastReportedVpH: 0,

    // Player state
    playerMode: 'wallpaper', // 'wallpaper' | 'video'
    currentTrack: null,
    currentListType: 'phone', // 'phone' | 'streams' | 'local'
    currentIndex: -1,
    phoneMedia: [],
    localMedia: [],
    streams: [],
    hls: null,
    loopMode: 'list', // 'list' | 'single'
    fitMode: 'contain', // 'contain' | 'cover' | 'fill'
    speedIdx: 1,
    speeds: [0.75, 1.0, 1.25, 1.5, 2.0],
    isSeeking: false,
    showClock: localStorage.getItem(STORAGE_KEYS.clock) !== '0',
    wallpaperId: localStorage.getItem(STORAGE_KEYS.wallpaper) || 'aurora',
    wallpaperMediaId: localStorage.getItem(STORAGE_KEYS.wallpaperMediaId) || '',
    wallpaperMuted: localStorage.getItem(STORAGE_KEYS.wallpaperMuted) !== '0',
    activeWallpaperBlobUrl: null,
    phoneWallpapers: [],
    offlineWallpapers: [],

    // Offline & disconnect prompt state
    autoWallpaperOnStop: localStorage.getItem(STORAGE_KEYS.autoWallpaperOnStop) !== '0',
    disconnectMode: localStorage.getItem(STORAGE_KEYS.disconnectMode) || 'auto', // 'auto' | 'hidden' | 'mini' | 'card'
    disconnectDismissed: false,
    disconnectAutoHideTimer: null,
    autoCollapsedByStop: false,
    hadLiveFrame: false,
    lastDisconnectReason: '等待连接手机…',
    lastDisconnectOffline: false,

    // HUD auto-hide
    hudTimer: null,
    toastTimer: null,
  };

  // ==================== Utilities ====================
  function showToast(msg, duration = 2600) {
    el.toast.textContent = msg;
    el.toast.classList.remove('hidden');
    clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(() => el.toast.classList.add('hidden'), duration);
  }

  function formatTime(sec) {
    if (!Number.isFinite(sec) || sec < 0) return '00:00';
    const total = Math.floor(sec);
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    const mm = String(m).padStart(2, '0');
    const ss = String(s).padStart(2, '0');
    return h > 0 ? `${h}:${mm}:${ss}` : `${mm}:${ss}`;
  }

  function formatSize(bytes) {
    if (!bytes) return '';
    if (bytes >= 1024 ** 3) return `${(bytes / 1024 ** 3).toFixed(1)} GB`;
    if (bytes >= 1024 ** 2) return `${(bytes / 1024 ** 2).toFixed(0)} MB`;
    return `${Math.round(bytes / 1024)} KB`;
  }

  function escapeHtml(str) {
    return String(str || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  // ==================== Multi-Phone Host URL Helpers & Failover ====================
  function normalizePhoneHost(raw) {
    let s = String(raw || '').trim();
    s = s.replace(/^https?:\/\//i, '').replace(/\/.*$/, '').trim();
    if (!s) return '';
    if (!s.includes(':')) {
      const defaultPort = location.port || '8080';
      s = `${s}:${defaultPort}`;
    }
    return s;
  }

  function apiUrl(path) {
    if (!path) return '';
    if (/^https?:\/\//i.test(path) || path.startsWith('blob:')) return path;
    const clean = path.startsWith('/') ? path : `/${path}`;
    if (!state.activeHost || state.activeHost === location.host) {
      return clean;
    }
    return `http://${state.activeHost}${clean}`;
  }

  function buildWsUrl() {
    const proto = state.activeHost === location.host && location.protocol === 'https:' ? 'wss:' : 'ws:';
    const host = state.activeHost || location.host;
    return `${proto}//${host}/ws/screen`;
  }

  function rememberPhoneHost(host, name) {
    const norm = normalizePhoneHost(host);
    if (!norm) return;
    const cleanName = (name || '').trim() || norm;
    const existingIdx = state.knownPhones.findIndex((p) => p.host === norm);
    const entry = { host: norm, name: cleanName, lastSeen: Date.now() };
    if (existingIdx >= 0) {
      state.knownPhones.splice(existingIdx, 1);
    }
    state.knownPhones.unshift(entry);
    state.knownPhones = state.knownPhones.slice(0, 8);
    try {
      localStorage.setItem(STORAGE_KEYS.knownPhones, JSON.stringify(state.knownPhones));
    } catch (_) {}
    renderKnownPhonesList();
  }

  async function probePhoneHost(host, timeoutMs = 1500) {
    const norm = normalizePhoneHost(host);
    if (!norm) return null;
    const ctrl = typeof AbortController === 'function' ? new AbortController() : null;
    const timer = ctrl ? setTimeout(() => ctrl.abort(), timeoutMs) : null;
    try {
      const resp = await fetch(`http://${norm}/api/status`, {
        signal: ctrl ? ctrl.signal : undefined,
        cache: 'no-store',
      });
      if (!resp.ok) return null;
      const data = await resp.json();
      if (data && (data.phoneName || data.port)) {
        return { host: norm, name: data.phoneName || norm, data };
      }
      return null;
    } catch (_) {
      return null;
    } finally {
      if (timer) clearTimeout(timer);
    }
  }

  function switchPhoneHost(rawHost, displayName = '') {
    const norm = normalizePhoneHost(rawHost);
    if (!norm) {
      showToast('请输入有效的手机局域网 IP（如 192.168.1.105:8080）');
      return;
    }
    const prevHost = state.activeHost;
    state.activeHost = norm;
    state.reconnectFailCount = 0;
    state.mirrorActive = false;
    state.mirrorConnected = false;
    rememberPhoneHost(norm, displayName || norm);
    // Keep any currently playing direct video uninterrupted while switching phone WS/API host!
    startMirrorStream();
    fetchStatus();
    loadPhoneMedia();
    loadPhoneWallpapers();
    loadCarLinkApps();
    if (el.phoneSwitchModal) el.phoneSwitchModal.classList.add('hidden');
    if (prevHost !== norm) {
      showToast(`已切换连接手机：${displayName || norm}（播放中的视频不受影响）`, 3200);
    } else {
      showToast(`正在重连手机：${displayName || norm}`);
    }
  }

  async function tryAutoFailoverToOtherPhone() {
    if (state.autoFailoverInProgress || state.mirrorConnected) return;
    const candidates = state.knownPhones.filter((p) => p.host && p.host !== state.activeHost);
    if (!candidates.length) return;
    state.autoFailoverInProgress = true;
    try {
      for (const cand of candidates) {
        if (state.mirrorConnected) break;
        const found = await probePhoneHost(cand.host, 1600);
        if (found) {
          switchPhoneHost(found.host, found.name);
          showToast(`原手机已断联，已自动接入「${found.name}」继续接收镜像与视频直推`, 3600);
          return;
        }
      }
    } finally {
      state.autoFailoverInProgress = false;
    }
  }

  function renderKnownPhonesList() {
    if (!el.knownPhonesList) return;
    const list = state.knownPhones.length
      ? state.knownPhones
      : [{ host: state.activeHost || location.host, name: state.phoneName || '当前手机', lastSeen: Date.now() }];

    el.knownPhonesList.innerHTML = list
      .map((p) => {
        const isActive = p.host === state.activeHost;
        return `
        <div class="addr-item ${isActive ? 'active-phone' : ''}">
          <div>
            <div class="addr-url">${escapeHtml(p.name || p.host)}${isActive ? '（当前）' : ''}</div>
            <div class="addr-label">http://${escapeHtml(p.host)}</div>
          </div>
          <button class="mini-pill-btn connect-phone-btn" data-host="${escapeHtml(p.host)}" data-name="${escapeHtml(p.name || p.host)}">${isActive ? '重连' : '连接'}</button>
        </div>`;
      })
      .join('');

    el.knownPhonesList.querySelectorAll('.connect-phone-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        switchPhoneHost(btn.dataset.host, btn.dataset.name);
      });
    });
  }

  async function scanLanPhones() {
    if (state.lanScanRunning) return;
    const hostOnly = (state.activeHost || location.host || '').split(':')[0];
    const port = (state.activeHost || location.host || '').split(':')[1] || '8080';
    const match = hostOnly.match(/^(\d{1,3}\.\d{1,3}\.\d{1,3})\.(\d{1,3})$/);
    if (!match) {
      showToast('当前非标准局域网 IPv4，请直接输入目标手机 IP');
      return;
    }
    const prefix = match[1];
    state.lanScanRunning = true;
    if (el.lanScanStatus) {
      el.lanScanStatus.classList.remove('hidden');
      el.lanScanStatus.textContent = `正在扫描 ${prefix}.1 ~ 254:${port} 上运行极屏投屏的手机…`;
    }

    const foundList = [];
    try {
      const ips = [];
      for (let i = 1; i <= 254; i++) ips.push(`${prefix}.${i}:${port}`);
      const batchSize = 32;
      for (let start = 0; start < ips.length; start += batchSize) {
        const batch = ips.slice(start, start + batchSize);
        const results = await Promise.all(batch.map((h) => probePhoneHost(h, 650)));
        results.forEach((r) => {
          if (r) {
            foundList.push(r);
            rememberPhoneHost(r.host, r.name);
          }
        });
        if (el.lanScanStatus) {
          const pct = Math.min(100, Math.round(((start + batch.length) / ips.length) * 100));
          el.lanScanStatus.textContent = `扫描进度 ${pct}% · 已发现 ${foundList.length} 台手机`;
        }
      }
      if (el.lanScanStatus) {
        el.lanScanStatus.textContent = foundList.length
          ? `扫描完成：共发现 ${foundList.length} 台在线手机，点击下方即可无缝切换`
          : `扫描完成：未发现同网段其他手机（请确认对方已打开极屏投屏 App 且在同 Wi-Fi/热点）`;
      }
    } finally {
      state.lanScanRunning = false;
    }
  }

  function openPhoneSwitchModal() {
    renderKnownPhonesList();
    if (el.inputPhoneHost && !el.inputPhoneHost.value.trim()) {
      const hostOnly = (state.activeHost || location.host || '').split(':')[0];
      const m = hostOnly.match(/^(\d{1,3}\.\d{1,3}\.\d{1,3})\./);
      if (m) el.inputPhoneHost.value = `${m[1]}.`;
    }
    if (el.phoneSwitchModal) el.phoneSwitchModal.classList.remove('hidden');
  }

  // ==================== Theme & Layout & Fullscreen ====================
  function applyTheme(theme) {
    state.theme = theme;
    document.documentElement.setAttribute('data-theme', theme);
    localStorage.setItem(STORAGE_KEYS.theme, theme);
    el.themeLabel.textContent = theme === 'dark' ? '夜间' : '日间';
    el.themeIcon.textContent = theme === 'dark' ? '☾' : '☀';
    if (el.railThemeIcon) el.railThemeIcon.textContent = theme === 'dark' ? '☾' : '☀';
    renderWallpaperGrid();
  }

  function isNativeFullscreen() {
    return !!(
      document.fullscreenElement ||
      document.webkitFullscreenElement ||
      document.msFullscreenElement
    );
  }

  async function requestNativeFullscreen() {
    const target = document.documentElement;
    try {
      if (target.requestFullscreen) {
        await target.requestFullscreen();
      } else if (target.webkitRequestFullscreen) {
        target.webkitRequestFullscreen();
      } else {
        showToast('已切换沉浸铺满视图（当前浏览器不支持系统全屏 API）');
      }
    } catch (err) {
      showToast('已切换沉浸铺满视图');
    }
    syncFullscreenButtons();
  }

  async function exitNativeFullscreen() {
    try {
      if (document.exitFullscreen) {
        await document.exitFullscreen();
      } else if (document.webkitExitFullscreen) {
        document.webkitExitFullscreen();
      }
    } catch (_) {
      // ignore
    }
    syncFullscreenButtons();
  }

  function setLayoutMode(mode) {
    if (mode === 'mirror-only' || mode === 'player-only') {
      setMirrorFloating(false, true);
    }
    state.layoutMode = mode;
    document.body.classList.remove('layout-home', 'layout-split', 'layout-mirror-only', 'layout-player-only');
    document.body.classList.add(`layout-${mode}`);

    document.querySelectorAll('.seg-btn, .rail-btn').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.layout === mode);
    });

    syncFullscreenButtons();
    if (mode === 'split' || mode === 'home') {
      updateMirrorWidth();
    } else {
      document.body.classList.toggle('compact-dock', window.innerWidth < 820);
    }
    requestAnimationFrame(() => {
      layoutMirrorCanvas();
      resizeWallpaperCanvas();
      scheduleViewportHint(true);
    });
  }

  function applyFloatRect() {
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const w = Math.max(280, Math.min(vw - 24, Math.round(state.floatRect.w)));
    const h = Math.max(320, Math.min(vh - 24, Math.round(state.floatRect.h)));
    const x = Math.max(8, Math.min(vw - w - 8, Math.round(state.floatRect.x)));
    const y = Math.max(8, Math.min(vh - h - 8, Math.round(state.floatRect.y)));
    state.floatRect = { x, y, w, h };
    el.mirrorPanel.style.left = `${x}px`;
    el.mirrorPanel.style.top = `${y}px`;
    el.mirrorPanel.style.width = `${w}px`;
    el.mirrorPanel.style.height = `${h}px`;
  }

  function setMirrorFloating(floating, silent = false) {
    state.mirrorFloating = floating;
    el.mirrorPanel.classList.toggle('is-floating', floating);
    document.body.classList.toggle('mirror-floating', floating);
    if (el.mirrorFloatLabel) el.mirrorFloatLabel.textContent = floating ? '贴边' : '浮窗';
    if (el.btnMirrorFloat) el.btnMirrorFloat.classList.toggle('active', floating);

    if (floating) {
      if (state.layoutMode === 'mirror-only' || state.layoutMode === 'player-only') {
        state.layoutMode = 'home';
        document.body.classList.remove('layout-mirror-only', 'layout-player-only', 'layout-split');
        document.body.classList.add('layout-home');
      }
      applyFloatRect();
      if (!silent) showToast('已切换自由浮窗：拖顶部移动位置，拖右下角自由调整长宽');
    } else {
      el.mirrorPanel.style.left = '';
      el.mirrorPanel.style.top = '';
      el.mirrorPanel.style.width = '';
      el.mirrorPanel.style.height = '';
      updateMirrorWidth();
      if (!silent) showToast('投屏窗口已恢复停靠');
    }
    requestAnimationFrame(() => {
      layoutMirrorCanvas();
      resizeWallpaperCanvas();
      scheduleViewportHint(true);
    });
  }

  function syncFullscreenButtons() {
    const fs = isNativeFullscreen();
    el.pageFsLabel.textContent = fs ? '退出全屏' : '整页全屏';
    el.mirrorFsLabel.textContent = state.layoutMode === 'mirror-only' ? '双屏' : '全屏';
    el.playerFsLabel.textContent = state.layoutMode === 'player-only' ? '返回双屏' : '播放器全屏';
  }

  async function togglePageFullscreen() {
    if (isNativeFullscreen()) {
      await exitNativeFullscreen();
    } else {
      await requestNativeFullscreen();
    }
  }

  async function toggleMirrorFullscreen() {
    if (state.layoutMode === 'mirror-only') {
      setLayoutMode('split');
    } else {
      setLayoutMode('mirror-only');
      if (!isNativeFullscreen()) {
        await requestNativeFullscreen();
      }
      showToast('已进入手机投屏独立全屏（点击「返回双屏」或按 ESC 恢复）');
    }
  }

  async function togglePlayerFullscreen() {
    if (state.layoutMode === 'player-only') {
      setLayoutMode('split');
    } else {
      setLayoutMode('player-only');
      if (!isNativeFullscreen()) {
        await requestNativeFullscreen();
      }
      showToast('已进入播放器独立全屏（点击「返回双屏」或按 ESC 恢复）');
    }
  }

  // ==================== Auto-Fit & Resizable Left Mirror Width ====================
  function computeAutoMirrorWidth() {
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    const rotated = state.mirrorRotation % 180 !== 0;
    const srcW = rotated ? state.phoneHeight : state.phoneWidth;
    const srcH = rotated ? state.phoneWidth : state.phoneHeight;
    const ratio = srcW > 0 && srcH > 0 ? srcW / srcH : 9 / 19.5;
    const ideal = Math.round(vh * ratio);
    const minW = Math.min(365, Math.round(vw * 0.34));
    const maxW = Math.round(vw * 0.56);
    return Math.max(minW, Math.min(maxW, ideal));
  }

  function updateMirrorWidth() {
    if (state.mirrorFloating) return;
    if (state.layoutMode !== 'split' && state.layoutMode !== 'home') return;
    const stageWidth = el.cockpitStage ? el.cockpitStage.clientWidth : window.innerWidth;
    const vw = stageWidth > 200 ? stageWidth : window.innerWidth;
    let px;
    if (state.widthMode === 'auto') {
      px = computeAutoMirrorWidth();
    } else if (state.widthMode === 'custom') {
      px = Math.max(280, Math.min(Math.round(vw * 0.68), state.customWidthPx));
    } else {
      const pct = parseFloat(state.widthMode) || 35;
      px = Math.max(280, Math.min(Math.round(vw * 0.68), Math.round((vw * pct) / 100)));
    }
    document.documentElement.style.setProperty('--mirror-width', `${px}px`);
    document.body.classList.toggle('compact-dock', window.innerWidth - px < 800);
    layoutMirrorCanvas();
    resizeWallpaperCanvas();
  }

  // Exact dead-center sizing for <canvas> & MJPEG (eliminates object-fit corner drift on landscape flip)
  function layoutMirrorCanvas() {
    const vw = el.mirrorViewport.clientWidth;
    const vh = el.mirrorViewport.clientHeight;
    if (vw <= 0 || vh <= 0) return;

    if (state.transport === 'mjpeg') {
      const natW = el.mirrorMjpeg.naturalWidth || state.phoneWidth || 720;
      const natH = el.mirrorMjpeg.naturalHeight || state.phoneHeight || 1600;
      const rotated = state.mirrorRotation % 180 !== 0;
      const boxW = rotated ? natH : natW;
      const boxH = rotated ? natW : natH;
      const scale = state.mirrorFit === 'cover'
        ? Math.max(vw / boxW, vh / boxH)
        : Math.min(vw / boxW, vh / boxH);
      el.mirrorMjpeg.style.width = `${Math.round(natW * scale)}px`;
      el.mirrorMjpeg.style.height = `${Math.round(natH * scale)}px`;
      el.mirrorMjpeg.style.transform = `rotate(${state.mirrorRotation}deg)`;
      return;
    }

    const cw = el.mirrorCanvas.width || state.phoneWidth || 720;
    const ch = el.mirrorCanvas.height || state.phoneHeight || 1600;
    const scale = state.mirrorFit === 'cover'
      ? Math.max(vw / cw, vh / ch)
      : Math.min(vw / cw, vh / ch);
    el.mirrorCanvas.style.width = `${Math.max(1, Math.round(cw * scale))}px`;
    el.mirrorCanvas.style.height = `${Math.max(1, Math.round(ch * scale))}px`;
    el.mirrorCanvas.style.transform = 'none';
  }

  function setupSplitResizer() {
    let dragging = false;
    let pointerId = null;

    el.splitResizer.addEventListener('pointerdown', (e) => {
      if (state.mirrorFloating) return;
      if (state.layoutMode !== 'split' && state.layoutMode !== 'home') return;
      dragging = true;
      pointerId = e.pointerId;
      document.body.classList.add('resizing');
      try { el.splitResizer.setPointerCapture(e.pointerId); } catch (_) {}
      e.preventDefault();
    });

    el.splitResizer.addEventListener('pointermove', (e) => {
      if (!dragging || e.pointerId !== pointerId) return;
      const stageRect = el.cockpitStage.getBoundingClientRect();
      const rawW = e.clientX - stageRect.left;
      const clamped = Math.max(280, Math.min(Math.round(stageRect.width * 0.7), Math.round(rawW)));
      state.widthMode = 'custom';
      state.customWidthPx = clamped;
      localStorage.setItem(STORAGE_KEYS.widthMode, 'custom');
      localStorage.setItem(STORAGE_KEYS.mirrorWidth, String(clamped));
      document.documentElement.style.setProperty('--mirror-width', `${clamped}px`);
      document.body.classList.toggle('compact-dock', window.innerWidth - clamped < 800);
      syncConfigPills();
      layoutMirrorCanvas();
      resizeWallpaperCanvas();
    });

    const finishSplitDrag = (e) => {
      if (!dragging || (pointerId !== null && e.pointerId !== pointerId)) return;
      dragging = false;
      pointerId = null;
      document.body.classList.remove('resizing');
      scheduleViewportHint(true);
    };

    el.splitResizer.addEventListener('pointerup', finishSplitDrag);
    el.splitResizer.addEventListener('pointercancel', finishSplitDrag);

    el.splitResizer.addEventListener('dblclick', () => {
      state.widthMode = 'auto';
      localStorage.setItem(STORAGE_KEYS.widthMode, 'auto');
      syncConfigPills();
      updateMirrorWidth();
      scheduleViewportHint(true);
      showToast('左侧投屏已自动贴合手机画面比例');
    });

    // Free-Float Window Drag (Top Bar) + Corner Resize (Bottom-Right Handle)
    if (el.mirrorDragBar) {
      let moving = false;
      let movePid = null;
      let startX = 0;
      let startY = 0;
      let originX = 0;
      let originY = 0;

      el.mirrorDragBar.addEventListener('pointerdown', (e) => {
        if (!state.mirrorFloating) return;
        if (e.target.closest('button')) return;
        moving = true;
        movePid = e.pointerId;
        startX = e.clientX;
        startY = e.clientY;
        originX = state.floatRect.x;
        originY = state.floatRect.y;
        try { el.mirrorDragBar.setPointerCapture(e.pointerId); } catch (_) {}
        e.preventDefault();
      });

      el.mirrorDragBar.addEventListener('pointermove', (e) => {
        if (!moving || e.pointerId !== movePid) return;
        state.floatRect.x = originX + (e.clientX - startX);
        state.floatRect.y = originY + (e.clientY - startY);
        applyFloatRect();
      });

      const stopMove = (e) => {
        if (!moving || e.pointerId !== movePid) return;
        moving = false;
        movePid = null;
      };
      el.mirrorDragBar.addEventListener('pointerup', stopMove);
      el.mirrorDragBar.addEventListener('pointercancel', stopMove);
    }

    if (el.mirrorCornerResizer) {
      let resizing = false;
      let resPid = null;
      let startX = 0;
      let startY = 0;
      let originW = 0;
      let originH = 0;

      el.mirrorCornerResizer.addEventListener('pointerdown', (e) => {
        if (!state.mirrorFloating) return;
        resizing = true;
        resPid = e.pointerId;
        startX = e.clientX;
        startY = e.clientY;
        originW = state.floatRect.w;
        originH = state.floatRect.h;
        try { el.mirrorCornerResizer.setPointerCapture(e.pointerId); } catch (_) {}
        e.preventDefault();
        e.stopPropagation();
      });

      el.mirrorCornerResizer.addEventListener('pointermove', (e) => {
        if (!resizing || e.pointerId !== resPid) return;
        state.floatRect.w = originW + (e.clientX - startX);
        state.floatRect.h = originH + (e.clientY - startY);
        applyFloatRect();
        layoutMirrorCanvas();
      });

      const stopResize = (e) => {
        if (!resizing || e.pointerId !== resPid) return;
        resizing = false;
        resPid = null;
        scheduleViewportHint(true);
      };
      el.mirrorCornerResizer.addEventListener('pointerup', stopResize);
      el.mirrorCornerResizer.addEventListener('pointercancel', stopResize);
    }
  }

  // ==================== Auto-Hide Cockpit HUD ====================
  function wakeHud() {
    document.body.classList.remove('hud-idle');
    clearTimeout(state.hudTimer);
    // Keep HUD visible on modular Home screen or when drawer/modal is open
    if (state.layoutMode === 'home') return;
    const drawerOpen = el.playlistDrawer.classList.contains('open');
    const carLinkOpen = !el.carLinkSheet.classList.contains('hidden');
    const modalOpen = !el.settingsModal.classList.contains('hidden') || !el.m3uModal.classList.contains('hidden');
    if (drawerOpen || carLinkOpen || modalOpen) return;

    state.hudTimer = setTimeout(() => {
      const stillOpen = state.layoutMode === 'home' ||
        el.playlistDrawer.classList.contains('open') ||
        !el.carLinkSheet.classList.contains('hidden') ||
        !el.settingsModal.classList.contains('hidden') ||
        !el.m3uModal.classList.contains('hidden');
      if (!stillOpen) {
        document.body.classList.add('hud-idle');
      }
    }, 5200);
  }

  // ==================== Mirror Streaming Engine (WebSocket + MJPEG) ====================
  const mirrorCtx = el.mirrorCanvas.getContext('2d', { alpha: false });

  function updateMirrorStatus(status, text) {
    el.mirrorStatusDot.className = `status-dot ${status}`;
    el.mirrorStatusText.textContent = text;
    if (el.railStatusDot) el.railStatusDot.className = `status-dot ${status}`;
    if (el.railStatusLabel) el.railStatusLabel.textContent = status === 'connected' ? '在线' : (status === 'offline' ? '离线' : '待连');
  }

  function applyMirrorCanvasTransform() {
    el.mirrorViewport.classList.remove('fit-contain', 'fit-cover');
    el.mirrorViewport.classList.add(`fit-${state.mirrorFit}`);
    el.mirrorFitLabel.textContent = state.mirrorFit === 'contain' ? '适应' : '铺满';
    layoutMirrorCanvas();
  }

  function drawBitmapToMirror(bitmap) {
    if (state.mirrorFrozen) {
      if (bitmap.close) bitmap.close();
      return;
    }

    const rot = state.mirrorRotation;
    const rotated = rot % 180 !== 0;
    const bw = bitmap.width;
    const bh = bitmap.height;

    let sizeChanged = false;
    if (bw !== state.phoneWidth || bh !== state.phoneHeight) {
      state.phoneWidth = bw;
      state.phoneHeight = bh;
      sizeChanged = true;
      if (state.widthMode === 'auto') {
        updateMirrorWidth();
      }
    }

    const targetW = rotated ? bh : bw;
    const targetH = rotated ? bw : bh;

    if (el.mirrorCanvas.width !== targetW || el.mirrorCanvas.height !== targetH) {
      el.mirrorCanvas.width = targetW;
      el.mirrorCanvas.height = targetH;
      sizeChanged = true;
    }

    mirrorCtx.save();
    mirrorCtx.imageSmoothingEnabled = true;
    mirrorCtx.imageSmoothingQuality = 'high';
    mirrorCtx.clearRect(0, 0, targetW, targetH);
    mirrorCtx.translate(targetW / 2, targetH / 2);
    if (rot !== 0) {
      mirrorCtx.rotate((rot * Math.PI) / 180);
    }
    mirrorCtx.drawImage(bitmap, -bw / 2, -bh / 2, bw, bh);
    mirrorCtx.restore();

    if (sizeChanged) {
      layoutMirrorCanvas();
    }

    if (bitmap.close) bitmap.close();

    // Hide standby & disconnect pill on first valid frame
    if (!state.mirrorActive) {
      state.mirrorActive = true;
      state.hadLiveFrame = true;
      state.disconnectDismissed = false;
      el.mirrorStandby.classList.add('hidden');
      el.miniDisconnectPill.classList.add('hidden');
      updateMirrorStatus('connected', '镜像中');
      if (state.autoCollapsedByStop && state.layoutMode === 'player-only') {
        state.autoCollapsedByStop = false;
        setLayoutMode(state.prevLayoutBeforeStop || 'home');
        showToast('手机已恢复投屏，已自动切回投屏视图');
      }
    }

    state.frameCounter++;
    const now = performance.now();
    if (now - state.lastFpsCheck >= 1000) {
      state.currentFps = Math.round((state.frameCounter * 1000) / (now - state.lastFpsCheck));
      state.frameCounter = 0;
      state.lastFpsCheck = now;
      const rttPart = state.rttMs > 0 ? ` · ${state.rttMs}ms` : '';
      el.mirrorMetrics.textContent = `${bw}×${bh} · ${state.currentFps}fps${rttPart}`;
    }
  }

  function decodeAndRenderBlob(blob) {
    state.lastRawBlob = blob;
    if (state.decodingFrame) {
      // Drop stale frame and keep only latest
      state.pendingBlob = blob;
      return;
    }
    state.decodingFrame = true;

    const finish = () => {
      state.decodingFrame = false;
      if (state.pendingBlob) {
        const next = state.pendingBlob;
        state.pendingBlob = null;
        decodeAndRenderBlob(next);
      }
    };

    if (typeof createImageBitmap === 'function') {
      createImageBitmap(blob)
        .then((bmp) => {
          drawBitmapToMirror(bmp);
          finish();
        })
        .catch(finish);
    } else {
      const url = URL.createObjectURL(blob);
      const img = new Image();
      img.onload = () => {
        drawBitmapToMirror(img);
        URL.revokeObjectURL(url);
        finish();
      };
      img.onerror = () => {
        URL.revokeObjectURL(url);
        finish();
      };
      img.src = url;
    }
  }

  function stopMirrorStream() {
    clearTimeout(state.wsReconnectTimer);
    if (state.ws) {
      try { state.ws.close(); } catch (_) {}
      state.ws = null;
    }
    el.mirrorMjpeg.src = '';
    el.mirrorMjpeg.classList.add('hidden');
    el.mirrorCanvas.classList.remove('hidden');
  }

  function startMirrorStream() {
    stopMirrorStream();

    if (state.transport === 'mjpeg') {
      el.standbyProtocol.textContent = 'MJPEG 兼容流';
      el.mirrorCanvas.classList.add('hidden');
      el.mirrorMjpeg.classList.remove('hidden');
      updateMirrorStatus('connecting', 'MJPEG 连接中');
      el.mirrorMjpeg.onload = () => {
        state.mirrorActive = true;
        el.mirrorStandby.classList.add('hidden');
        updateMirrorStatus('connected', 'MJPEG 投屏中');
      };
      el.mirrorMjpeg.onerror = () => {
        state.mirrorActive = false;
        el.mirrorStandby.classList.remove('hidden');
        updateMirrorStatus('offline', '等待投屏');
      };
      el.mirrorMjpeg.src = apiUrl(`/stream.mjpeg?t=${Date.now()}`);
      return;
    }

    el.standbyProtocol.textContent = 'WebSocket 低延迟';
    const wsUrl = buildWsUrl();
    updateMirrorStatus('connecting', '连接手机中…');

    let ws;
    try {
      ws = new WebSocket(wsUrl);
    } catch (e) {
      scheduleReconnect();
      return;
    }
    ws.binaryType = 'blob';
    state.ws = ws;

    let pingInterval = null;

    ws.onopen = () => {
      state.mirrorConnected = true;
      state.reconnectFailCount = 0;
      updateMirrorStatus('connected', state.mirrorActive ? '镜像中' : '已连接·待镜像');
      el.standbyStateLabel.textContent = '已连接手机，等待开始屏幕镜像';
      scheduleViewportHint(true);
      pingInterval = setInterval(() => {
        if (ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify({ type: 'ping', ts: Date.now() }));
        }
      }, 3000);
    };

    ws.onmessage = (evt) => {
      if (typeof evt.data === 'string') {
        handleServerMessage(evt.data);
      } else if (evt.data instanceof Blob) {
        decodeAndRenderBlob(evt.data);
        if (ws.readyState === WebSocket.OPEN) {
          // Lightweight flow control ack
          ws.send('{"type":"ack"}');
        }
      }
    };

    ws.onclose = () => {
      clearInterval(pingInterval);
      state.mirrorConnected = false;
      state.mirrorActive = false;
      state.reconnectFailCount++;
      el.mirrorMetrics.textContent = '';
      updateMirrorStatus('offline', '已断联');
      const keepReason = state.playerMode === 'video'
        ? '手机已断联 · 浏览器正在独立续播当前视频'
        : '手机连接已断开 · 离线壁纸中';
      handleMirrorStoppedOrOffline(keepReason, true);
      // Do NOT auto-switch to other phones; keep standalone playback undisturbed
      scheduleReconnect();
    };

    ws.onerror = () => {
      try { ws.close(); } catch (_) {}
    };
  }

  function scheduleReconnect() {
    clearTimeout(state.wsReconnectTimer);
    state.wsReconnectTimer = setTimeout(() => {
      if (state.transport === 'ws') startMirrorStream();
    }, 2000);
  }

  function handleServerMessage(raw) {
    let msg;
    try {
      msg = JSON.parse(raw);
    } catch (_) {
      return;
    }

    if (msg.type === 'pong' && msg.ts) {
      state.rttMs = Math.max(1, Math.round((Date.now() - msg.ts) / 2));
      return;
    }

    if (msg.type === 'meta') {
      if (msg.phoneName) {
        state.phoneName = msg.phoneName;
        el.standbyDeviceName.textContent = msg.phoneName;
        rememberPhoneHost(state.activeHost, msg.phoneName);
      }
      if (msg.width && msg.height) {
        state.phoneWidth = msg.width;
        state.phoneHeight = msg.height;
        if (state.widthMode === 'auto') updateMirrorWidth();
      }
      if (msg.mirrorActive === false) {
        state.mirrorActive = false;
        el.mirrorMetrics.textContent = '';
        updateMirrorStatus('connecting', '待屏幕镜像');
        const reason = state.playerMode === 'video'
          ? '屏幕镜像已停 · 视频继续播放中'
          : '手机已停止屏幕镜像 · 保持壁纸';
        handleMirrorStoppedOrOffline(reason, false);
      }
      if (typeof msg.touchControlEnabled === 'boolean') {
        state.touchServiceEnabled = msg.touchControlEnabled;
        updateTouchControlUi();
      }
      if (msg.config) {
        state.config = { ...state.config, ...msg.config };
        syncConfigPills();
      }
      return;
    }

    if (msg.type === 'dlna_play' && (msg.directUrl || msg.url)) {
      const directUrl = (msg.directUrl || msg.url || '').trim();
      const relayUrl = msg.relayUrl ? apiUrl(msg.relayUrl) : '';
      const isHls = !!msg.isHls || /\.m3u8(\?.*)?$/i.test(directUrl);
      const canNativeHls = !!(el.mediaVideo.canPlayType && el.mediaVideo.canPlayType('application/vnd.apple.mpegurl'));

      state.dlnaActive = true;
      state.dlnaSessionId = msg.sessionId || Date.now();
      state.dlnaPlaybackSource = directUrl ? 'direct' : 'relay';
      state.dlnaNativeHlsTried = isHls && canNativeHls && !!directUrl;
      state.dlnaHlsFallbackTried = false;
      state.dlnaRelayTried = !directUrl;
      state.dlnaDirectMidRetryTried = false;
      state.dlnaAutoMuted = false;
      state.dlnaSavedTime = 0;

      // Persist direct DLNA URL in browser localStorage so video survives phone disconnect cleanly
      if (directUrl) {
        try {
          localStorage.setItem(STORAGE_KEYS.lastDlnaVideo, JSON.stringify({
            title: msg.title || '视频直推',
            directUrl,
            isHls,
            savedAt: Date.now(),
          }));
        } catch (_) {}
      }

      if (state.layoutMode === 'mirror-only') {
        setLayoutMode(state.mirrorActive ? 'split' : 'player-only');
      }
      showToast(`收到 DLNA 视频直推：${msg.title || '视频'}（独立直连·手机断开也能继续播）`);
      playTrack({
        id: `dlna_${state.dlnaSessionId}`,
        title: msg.title || '视频直推',
        url: directUrl || relayUrl,
        directUrl,
        relayUrl,
        sourceLabel: directUrl ? '视频直推 · 独立直连' : '视频直推 · 手机中转',
        isHls,
        preferNativeHls: isHls && canNativeHls && !!directUrl,
        isDlna: true,
      });
      syncDlnaStateToPhone('TRANSITIONING', true);
      return;
    }

    if (msg.type === 'dlna_command') {
      handleDlnaCommand(msg);
      return;
    }

    if (msg.type === 'set_video_wallpaper' && msg.url) {
      showToast('已切换车载动态壁纸');
      applyMediaWallpaper({
        id: String(msg.id || `wp_${Date.now()}`),
        title: msg.title || '手机动态壁纸',
        url: apiUrl(msg.url),
        thumbUrl: msg.thumbUrl ? apiUrl(msg.thumbUrl) : '',
        mimeType: msg.mimeType || 'video/mp4',
        size: msg.size || 0,
      }, { autoCache: true });
      loadPhoneWallpapers();
      return;
    }

    if (msg.type === 'touch_notice' && msg.message) {
      showToast(msg.message, 3200);
      return;
    }

    if (msg.type === 'launch_result' && msg.message) {
      showToast(msg.message, 2600);
      return;
    }

    if (msg.type === 'play_media' && msg.url) {
      // Remote push from Android phone app!
      showToast(`手机推送播放：${msg.title || '视频流'}`);
      playTrack({
        id: `push_${Date.now()}`,
        title: msg.title || '手机推送视频',
        url: msg.url,
        sourceLabel: msg.isLive ? '手机推送直播' : '手机推送',
        isLive: !!msg.isLive,
      });
      if (msg.saveToPlaylist) {
        loadStreamsFromServer();
      }
      return;
    }

    if (msg.type === 'playlist_updated') {
      loadStreamsFromServer();
      loadPhoneMedia();
      loadPhoneWallpapers();
    }
  }

  // ==================== Auto Viewport Resolution Sync ====================
  function scheduleViewportHint(immediate = false) {
    if (state.layoutMode === 'player-only') return;
    clearTimeout(state.viewportReportTimer);
    const sendNow = () => {
      if (!state.ws || state.ws.readyState !== WebSocket.OPEN) return;
      const vw = el.mirrorViewport.clientWidth;
      const vh = el.mirrorViewport.clientHeight;
      if (vw < 120 || vh < 120) return;
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      const rotated = state.mirrorRotation % 180 !== 0;
      const physW = Math.round((rotated ? vh : vw) * dpr);
      const physH = Math.round((rotated ? vw : vh) * dpr);
      if (!immediate && Math.abs(physW - state.lastReportedVpW) < 20 && Math.abs(physH - state.lastReportedVpH) < 20) {
        return;
      }
      state.lastReportedVpW = physW;
      state.lastReportedVpH = physH;
      sendWsCommand({ type: 'viewport_size', width: physW, height: physH });
    };
    if (immediate) {
      sendNow();
    } else {
      state.viewportReportTimer = setTimeout(sendNow, 380);
    }
  }

  // ==================== Offline Standby & Auto-Hide Disconnect UI ====================
  function applyDisconnectPromptUi() {
    clearTimeout(state.disconnectAutoHideTimer);
    if (state.mirrorActive) {
      el.mirrorStandby.classList.add('hidden');
      el.miniDisconnectPill.classList.add('hidden');
      return;
    }

    el.standbyStateLabel.textContent = state.lastDisconnectReason;
    el.miniDisconnectText.textContent = state.lastDisconnectReason;
    el.miniDisconnectDot.className = `status-dot ${state.lastDisconnectOffline ? 'offline' : 'connecting'}`;

    const isPureWallpaper = state.layoutMode === 'player-only';
    el.btnMiniRestoreSplit.classList.toggle('hidden', !isPureWallpaper);

    if (state.disconnectDismissed || state.disconnectMode === 'hidden') {
      el.mirrorStandby.classList.add('hidden');
      el.miniDisconnectPill.classList.add('hidden');
      return;
    }

    if (state.disconnectMode === 'auto') {
      el.mirrorStandby.classList.add('hidden');
      el.miniDisconnectPill.classList.remove('hidden');
      state.disconnectAutoHideTimer = setTimeout(() => {
        if (!state.mirrorActive && state.disconnectMode === 'auto') {
          el.miniDisconnectPill.classList.add('hidden');
          state.disconnectDismissed = true;
        }
      }, 4000);
      return;
    }

    if (state.disconnectMode === 'mini' || isPureWallpaper) {
      el.mirrorStandby.classList.add('hidden');
      el.miniDisconnectPill.classList.remove('hidden');
    } else {
      el.miniDisconnectPill.classList.add('hidden');
      el.mirrorStandby.classList.remove('hidden');
    }
  }

  function handleMirrorStoppedOrOffline(reasonText, isOffline) {
    const reasonChanged = state.lastDisconnectReason !== reasonText;
    state.lastDisconnectReason = reasonText;
    state.lastDisconnectOffline = isOffline;
    if (reasonChanged) {
      state.disconnectDismissed = false;
    }

    // Keep wallpaper uninterrupted; optionally collapse into pure wallpaper view
    if (state.autoWallpaperOnStop && state.layoutMode !== 'player-only' && state.hadLiveFrame) {
      state.prevLayoutBeforeStop = state.layoutMode;
      state.autoCollapsedByStop = true;
      setLayoutMode('player-only');
    }
    applyDisconnectPromptUi();
  }

  // ==================== Reverse Touch Control & CarLink Launcher ====================
  function updateTouchControlUi() {
    const active = state.touchServiceEnabled && state.touchInteractive;
    el.mirrorViewport.classList.toggle('touch-ready', active);
    el.btnToggleTouch.classList.toggle('touch-on', active);

    if (!state.touchServiceEnabled) {
      el.touchBtnLabel.textContent = '待授权';
      el.carLinkTouchBadge.textContent = '提示：在手机 App 开启无障碍后可在车机直接点滑手机';
    } else if (state.touchInteractive) {
      el.touchBtnLabel.textContent = '触控开';
      el.carLinkTouchBadge.textContent = '反向触控已就绪 · 可直接在左侧画面点滑操作';
    } else {
      el.touchBtnLabel.textContent = '触控关';
      el.carLinkTouchBadge.textContent = '反向触控已临时暂停（点击底部触控键恢复）';
    }
  }

  function sendWsCommand(payload) {
    if (state.ws && state.ws.readyState === WebSocket.OPEN) {
      state.ws.send(JSON.stringify(payload));
      return true;
    }
    return false;
  }

  function spawnTouchRipple(clientX, clientY) {
    const rect = el.mirrorViewport.getBoundingClientRect();
    const rx = clientX - rect.left;
    const ry = clientY - rect.top;
    const dot = document.createElement('div');
    dot.className = 'touch-ripple';
    dot.style.left = `${rx}px`;
    dot.style.top = `${ry}px`;
    el.touchRippleLayer.appendChild(dot);
    setTimeout(() => dot.remove(), 460);
  }

  function mapClientPointToPhoneNormalized(clientX, clientY) {
    const target = state.transport === 'mjpeg' ? el.mirrorMjpeg : el.mirrorCanvas;
    const rect = target.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return null;

    // Because layoutMirrorCanvas sizes the canvas/mjpeg to exact aspect dimensions, rect matches painted area 1:1
    const u = (clientX - rect.left) / rect.width;
    const v = (clientY - rect.top) / rect.height;
    if (u < 0 || u > 1 || v < 0 || v > 1) return null;

    // Inverse rotate back to raw phone screen coordinates
    const rot = state.mirrorRotation % 360;
    let nx = u;
    let ny = v;
    if (rot === 90) {
      nx = v;
      ny = 1 - u;
    } else if (rot === 180) {
      nx = 1 - u;
      ny = 1 - v;
    } else if (rot === 270) {
      nx = 1 - v;
      ny = u;
    }
    return {
      x: Math.max(0, Math.min(1, nx)),
      y: Math.max(0, Math.min(1, ny)),
    };
  }

  function setupMirrorReverseTouch() {
    let activePointerId = null;
    let downTime = 0;
    let startClientX = 0;
    let startClientY = 0;
    let points = [];

    const onDown = (e) => {
      if (!state.mirrorActive) return;
      if (!el.carLinkSheet.classList.contains('hidden')) return;
      if (e.target.closest('.panel-hud')) return;
      if (e.button !== undefined && e.button !== 0) return;

      if (!state.touchInteractive) return;
      if (!state.touchServiceEnabled) {
        showToast('请先在手机 App 中开启「车机反向触控（无障碍）」');
        return;
      }

      const norm = mapClientPointToPhoneNormalized(e.clientX, e.clientY);
      if (!norm) return;

      activePointerId = e.pointerId;
      downTime = performance.now();
      startClientX = e.clientX;
      startClientY = e.clientY;
      points = [norm];
      spawnTouchRipple(e.clientX, e.clientY);
      if (el.mirrorViewport.setPointerCapture) {
        try { el.mirrorViewport.setPointerCapture(e.pointerId); } catch (_) {}
      }
    };

    const onMove = (e) => {
      if (activePointerId === null || e.pointerId !== activePointerId) return;
      const norm = mapClientPointToPhoneNormalized(e.clientX, e.clientY);
      if (!norm) return;
      const last = points[points.length - 1];
      if (!last || Math.hypot(norm.x - last.x, norm.y - last.y) >= 0.012) {
        if (points.length < 36) points.push(norm);
      }
    };

    const onUpOrCancel = (e) => {
      if (activePointerId === null || e.pointerId !== activePointerId) return;
      activePointerId = null;

      const endNorm = mapClientPointToPhoneNormalized(e.clientX, e.clientY);
      if (endNorm) points.push(endNorm);

      const elapsed = Math.max(40, Math.round(performance.now() - downTime));
      const distPx = Math.hypot(e.clientX - startClientX, e.clientY - startClientY);

      if (distPx < 10 || points.length < 2) {
        const pt = points[0];
        sendWsCommand({
          type: 'touch_tap',
          x: Number(pt.x.toFixed(4)),
          y: Number(pt.y.toFixed(4)),
          duration: elapsed >= 380 ? Math.min(1200, elapsed) : 55,
        });
      } else {
        const simplified = points.map((p) => ({
          x: Number(p.x.toFixed(4)),
          y: Number(p.y.toFixed(4)),
        }));
        sendWsCommand({
          type: 'touch_swipe',
          points: simplified,
          duration: Math.max(80, Math.min(1200, elapsed)),
        });
        spawnTouchRipple(e.clientX, e.clientY);
      }
      points = [];
    };

    el.mirrorViewport.addEventListener('pointerdown', onDown);
    el.mirrorViewport.addEventListener('pointermove', onMove);
    el.mirrorViewport.addEventListener('pointerup', onUpOrCancel);
    el.mirrorViewport.addEventListener('pointercancel', onUpOrCancel);
  }

  async function loadCarLinkApps() {
    try {
      const resp = await fetch(apiUrl('/api/carlink/apps'));
      if (!resp.ok) throw new Error('HTTP ' + resp.status);
      const list = await resp.json();
      state.carLinkApps = Array.isArray(list) ? list : [];
    } catch (_) {
      state.carLinkApps = [];
    }
    renderCarLinkApps();
  }

  function renderCarLinkApps() {
    if (!state.carLinkApps.length) {
      el.carLinkAppGrid.innerHTML = `<div class="empty-hint">未读取到手机车联应用列表，请确认手机端 App 处于运行状态。</div>`;
      return;
    }

    el.carLinkAppGrid.innerHTML = state.carLinkApps
      .map((app) => {
        const tag = app.installed ? (app.subtitle || '已安装') : '手机未安装';
        return `
        <div class="carlink-app-tile ${app.installed ? '' : 'not-installed'}"
             data-pkg="${escapeHtml(app.packageName)}"
             data-name="${escapeHtml(app.name)}"
             data-installed="${app.installed ? '1' : '0'}">
          <div class="carlink-icon" style="background:${escapeHtml(app.accentHex || '#3b82f6')}">${escapeHtml(app.iconText || '车')}</div>
          <div class="carlink-app-name">${escapeHtml(app.name)}</div>
          <div class="carlink-app-tag">${escapeHtml(tag)}</div>
        </div>`;
      })
      .join('');

    el.carLinkAppGrid.querySelectorAll('.carlink-app-tile').forEach((tile) => {
      tile.addEventListener('click', () => {
        const pkg = tile.dataset.pkg;
        const name = tile.dataset.name;
        const installed = tile.dataset.installed === '1';
        if (!installed) {
          showToast(`手机尚未安装「${name}」`);
          return;
        }
        launchPhoneApp(pkg, name);
      });
    });

    // Also populate the Modular Home CarLink quick grid
    if (el.homeCarLinkGrid) {
      const topApps = state.carLinkApps.filter((a) => a.installed).slice(0, 8);
      const displayApps = topApps.length ? topApps : state.carLinkApps.slice(0, 8);
      el.homeCarLinkGrid.innerHTML = displayApps
        .map(
          (app) => `
          <div class="home-app-chip ${app.installed ? '' : 'not-installed'}"
               data-pkg="${escapeHtml(app.packageName)}"
               data-name="${escapeHtml(app.name)}"
               data-installed="${app.installed ? '1' : '0'}">
            <div class="carlink-icon" style="background:${escapeHtml(app.accentHex || '#2dd4bf')}">${escapeHtml(app.iconText || '车')}</div>
            <div class="home-app-name">${escapeHtml(app.name)}</div>
          </div>`
        )
        .join('');

      el.homeCarLinkGrid.querySelectorAll('.home-app-chip').forEach((chip) => {
        chip.addEventListener('click', () => {
          if (chip.dataset.installed !== '1') {
            showToast(`手机尚未安装「${chip.dataset.name}」`);
            return;
          }
          launchPhoneApp(chip.dataset.pkg, chip.dataset.name);
        });
      });
    }
  }

  async function launchPhoneApp(packageName, name) {
    el.carLinkSheet.classList.add('hidden');
    showToast(`正在手机端启动「${name}」…`);
    if (sendWsCommand({ type: 'launch_app', packageName })) {
      return;
    }
    try {
      const resp = await fetch(apiUrl('/api/carlink/launch'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ packageName }),
      });
      const data = await resp.json();
      if (data.message) showToast(data.message);
    } catch (_) {
      showToast('启动指令发送失败，请检查与手机的局域网连接');
    }
  }

  // ==================== Server REST API ====================
  async function fetchStatus() {
    try {
      const resp = await fetch(apiUrl('/api/status'));
      if (!resp.ok) return;
      const data = await resp.json();
      if (data.phoneName) {
        state.phoneName = data.phoneName;
        el.standbyDeviceName.textContent = data.phoneName;
        rememberPhoneHost(state.activeHost, data.phoneName);
      }
      if (typeof data.touchControlEnabled === 'boolean') {
        state.touchServiceEnabled = data.touchControlEnabled;
        updateTouchControlUi();
      }
      if (data.config) {
        state.config = { ...state.config, ...data.config };
        syncConfigPills();
      }
      renderLanAddresses(data.addresses || [], data.port || location.port || 8080);
    } catch (_) {
      el.lanAddressesBox.innerHTML = `<div class="addr-item"><div><div class="addr-url">${escapeHtml(location.origin)}</div><div class="addr-label">当前访问地址</div></div></div>`;
    }
  }

  function renderLanAddresses(addresses, port) {
    if (!addresses.length) {
      el.lanAddressesBox.innerHTML = `<div class="addr-item"><div><div class="addr-url">${escapeHtml(location.origin)}</div><div class="addr-label">当前连接地址</div></div></div>`;
      return;
    }
    el.lanAddressesBox.innerHTML = addresses
      .map(
        (item) => `
      <div class="addr-item">
        <div>
          <div class="addr-url">http://${escapeHtml(item.ip)}:${escapeHtml(port)}</div>
          <div class="addr-label">${escapeHtml(item.label || item.iface || '局域网')}</div>
        </div>
        <button class="mini-pill-btn copy-addr-btn" data-url="http://${escapeHtml(item.ip)}:${escapeHtml(port)}">复制</button>
      </div>`
      )
      .join('');

    el.lanAddressesBox.querySelectorAll('.copy-addr-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        if (navigator.clipboard) {
          navigator.clipboard.writeText(btn.dataset.url).catch(() => {});
        }
        showToast(`已复制：${btn.dataset.url}`);
      });
    });
  }

  async function pushConfigToPhone(partial) {
    state.config = { ...state.config, ...partial };
    syncConfigPills();
    try {
      await fetch(apiUrl('/api/config'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(state.config),
      });
      const resLabel = state.config.maxSide === 0 ? '自动适配界面' : `${state.config.maxSide}p`;
      showToast(`已应用投屏参数：${resLabel} · ${state.config.fps}Hz · 画质 ${state.config.quality}%`);
      if (state.config.maxSide === 0) {
        scheduleViewportHint(true);
      }
    } catch (_) {
      showToast('参数已记录（等待手机服务响应）');
    }
  }

  // ==================== Right-Side Media Player Engine ====================
  function destroyHls() {
    if (state.hls) {
      state.hls.destroy();
      state.hls = null;
    }
  }

  function stopWallpaperMediaElements() {
    el.wallpaperVideo.pause();
    el.wallpaperVideo.removeAttribute('src');
    el.wallpaperVideo.load();
    el.wallpaperVideo.classList.add('hidden');
    el.wallpaperImage.removeAttribute('src');
    el.wallpaperImage.classList.add('hidden');
    el.btnWallpaperMute.classList.add('hidden');
    if (state.activeWallpaperBlobUrl) {
      URL.revokeObjectURL(state.activeWallpaperBlobUrl);
      state.activeWallpaperBlobUrl = null;
    }
  }

  function updateWallpaperMuteUi() {
    el.wallpaperVideo.muted = state.wallpaperMuted;
    el.btnWallpaperMute.textContent = state.wallpaperMuted ? '壁纸静音' : '壁纸有声';
    el.btnWallpaperMute.classList.toggle('active', !state.wallpaperMuted);
  }

  function enterWallpaperMode(wpId) {
    destroyHls();
    el.mediaVideo.pause();
    el.mediaVideo.removeAttribute('src');
    el.mediaVideo.load();
    el.mediaVideo.classList.add('hidden');
    el.playerLoader.classList.add('hidden');
    el.playerErrorOverlay.classList.add('hidden');
    stopWallpaperMediaElements();

    state.playerMode = 'wallpaper';
    if (state.dlnaActive) {
      state.dlnaActive = false;
      syncDlnaStateToPhone('STOPPED', true);
    }
    state.currentTrack = null;
    state.wallpaperMediaId = '';
    localStorage.setItem(STORAGE_KEYS.wallpaperMediaId, '');
    if (wpId) {
      state.wallpaperId = wpId;
      localStorage.setItem(STORAGE_KEYS.wallpaper, wpId);
    }

    el.wallpaperCanvas.classList.remove('hidden');
    el.wallpaperEdgeFade.classList.remove('hidden');
    el.cockpitClockHud.classList.toggle('hidden', !state.showClock);
    // Keep wallpaper screen pure: hide title/filename pill in wallpaper mode
    el.nowPlayingPill.classList.add('hidden');
    el.btnPlayPause.textContent = '❚❚';
    if (el.btnHomePlayPause) el.btnHomePlayPause.textContent = '❚❚';
    if (el.homeMediaSubtitle) el.homeMediaSubtitle.textContent = '当前处于离线动态壁纸 · 点击片单可播放手机视频或直播';
    el.seekRow.classList.add('hidden');
    renderWallpaperGrid();
    renderCustomWallpaperList();
    highlightPlayingItems();
  }

  async function applyMediaWallpaper(item, options = {}) {
    if (!item) return;
    destroyHls();
    el.mediaVideo.pause();
    el.mediaVideo.removeAttribute('src');
    el.mediaVideo.load();
    el.mediaVideo.classList.add('hidden');
    el.playerLoader.classList.add('hidden');
    el.playerErrorOverlay.classList.add('hidden');
    stopWallpaperMediaElements();

    state.playerMode = 'wallpaper';
    if (state.dlnaActive) {
      state.dlnaActive = false;
      syncDlnaStateToPhone('STOPPED', true);
    }
    state.currentTrack = null;
    state.wallpaperMediaId = String(item.id);
    localStorage.setItem(STORAGE_KEYS.wallpaperMediaId, state.wallpaperMediaId);

    // Prefer IndexedDB offline blob when available (works 100% offline!)
    let playUrl = item.url || '';
    let mimeType = item.mimeType || 'video/mp4';
    const cached = await OfflineWallpaperDB.get(state.wallpaperMediaId);
    if (cached && cached.blob) {
      state.activeWallpaperBlobUrl = URL.createObjectURL(cached.blob);
      playUrl = state.activeWallpaperBlobUrl;
      mimeType = cached.mimeType || mimeType;
    }

    if (!playUrl) {
      enterWallpaperMode(state.wallpaperId);
      return;
    }

    const isImage = /^image\//i.test(mimeType) || /\.(png|jpe?g|gif|webp)(\?.*)?$/i.test(item.title || '');
    el.wallpaperCanvas.classList.add('hidden');
    el.wallpaperEdgeFade.classList.remove('hidden');
    el.cockpitClockHud.classList.toggle('hidden', !state.showClock);
    // Do NOT display video or image filename on the wallpaper screen
    el.nowPlayingPill.classList.add('hidden');
    if (el.homeMediaSubtitle) el.homeMediaSubtitle.textContent = cached ? '当前正在运行离线动态壁纸' : '当前正在运行手机动态壁纸';
    el.seekRow.classList.add('hidden');

    if (isImage) {
      el.wallpaperImage.src = playUrl;
      el.wallpaperImage.classList.remove('hidden');
      el.btnWallpaperMute.classList.add('hidden');
      el.btnPlayPause.textContent = '❚❚';
    } else {
      el.wallpaperVideo.src = playUrl;
      el.wallpaperVideo.loop = true;
      updateWallpaperMuteUi();
      el.wallpaperVideo.classList.remove('hidden');
      el.btnWallpaperMute.classList.remove('hidden');
      el.wallpaperVideo.onerror = () => {
        // Offline graceful fallback to procedural live wallpaper (never show disruptive error modal)
        if (state.playerMode === 'wallpaper' && state.wallpaperMediaId === String(item.id)) {
          enterWallpaperMode(state.wallpaperId);
          showToast('原视频离线不可达，已自动平滑切回内置动态壁纸');
        }
      };
      el.wallpaperVideo.play().catch(() => {});
      el.btnPlayPause.textContent = '❚❚';
    }

    renderWallpaperGrid();
    renderCustomWallpaperList();
    highlightPlayingItems();

    // Auto-cache videos/images <= 60MB into IndexedDB for true offline resilience
    if (options.autoCache && !cached && item.url && !item.url.startsWith('blob:') && (!item.size || item.size <= 62 * 1024 * 1024)) {
      cacheWallpaperOffline(item, true);
    }
  }

  async function cacheWallpaperOffline(item, silent = false) {
    if (!item || !item.url) return;
    if (!silent) showToast(`正在离线缓存壁纸「${item.title}」…`);
    try {
      const resp = await fetch(item.url);
      if (!resp.ok) throw new Error('HTTP ' + resp.status);
      const blob = await resp.blob();
      if (blob.size > 120 * 1024 * 1024) {
        if (!silent) showToast('文件超过 120MB，跳过浏览器离线缓存');
        return;
      }
      const ok = await OfflineWallpaperDB.put({
        id: String(item.id),
        title: item.title || '动态壁纸',
        mimeType: blob.type || item.mimeType || 'video/mp4',
        size: blob.size,
        blob,
        savedAt: Date.now(),
      });
      if (ok) {
        await refreshOfflineWallpapers();
        renderCustomWallpaperList();
        if (state.wallpaperMediaId === String(item.id)) {
          el.playerSourceBadge.textContent = '离线动态壁纸';
        }
        if (!silent) showToast(`已离线缓存「${item.title}」，断开手机也可继续循环播放`);
      }
    } catch (_) {
      if (!silent) showToast('离线缓存失败，请确认与手机连接正常');
    }
  }

  async function refreshOfflineWallpapers() {
    const records = await OfflineWallpaperDB.getAll();
    state.offlineWallpapers = records.map((r) => ({
      id: String(r.id),
      title: r.title || '离线壁纸',
      mimeType: r.mimeType || 'video/mp4',
      size: r.size || 0,
      cachedOffline: true,
    }));
  }

  async function loadPhoneWallpapers() {
    await refreshOfflineWallpapers();
    try {
      const resp = await fetch(apiUrl('/api/wallpapers'));
      if (resp.ok) {
        const list = await resp.json();
        state.phoneWallpapers = (Array.isArray(list) ? list : []).map((w) => ({
          id: String(w.id),
          title: w.title || '手机动态壁纸',
          url: apiUrl(w.streamUrl || `/api/media/stream/${encodeURIComponent(w.id)}`),
          thumbUrl: apiUrl(w.thumbUrl || `/api/media/thumb/${encodeURIComponent(w.id)}`),
          mimeType: w.mimeType || 'video/mp4',
          size: w.size || 0,
        }));
      }
    } catch (_) {
      // Offline mode: keep existing offlineWallpapers seamlessly
    }
    renderCustomWallpaperList();
  }

  function getMergedCustomWallpapers() {
    const map = new Map();
    state.offlineWallpapers.forEach((o) => {
      map.set(o.id, { ...o, cachedOffline: true });
    });
    state.phoneWallpapers.forEach((p) => {
      const existing = map.get(p.id);
      map.set(p.id, { ...p, cachedOffline: !!(existing && existing.cachedOffline) });
    });
    return Array.from(map.values());
  }

  function renderCustomWallpaperList() {
    const list = getMergedCustomWallpapers();
    if (!list.length) {
      el.customWallpaperList.innerHTML = `
        <div class="empty-hint">
          暂无手机/离线动态壁纸。<br/>
          可在手机 App 点击「选手机视频当壁纸」，或在「手机视频」中点击「设为壁纸」。
        </div>`;
      return;
    }

    el.customWallpaperList.innerHTML = list
      .map((item) => {
        const active = state.playerMode === 'wallpaper' && state.wallpaperMediaId === item.id;
        const isImg = /^image\//i.test(item.mimeType || '');
        const sizeTxt = item.size ? formatSize(item.size) : '';
        const offlineBadge = item.cachedOffline ? `<span class="offline-tag">✓ 离线可用</span>` : '';
        return `
        <div class="media-item ${active ? 'playing' : ''}" data-wpid="${escapeHtml(item.id)}">
          ${
            item.thumbUrl && !item.cachedOffline
              ? `<img class="media-thumb" src="${escapeHtml(item.thumbUrl)}" alt="" loading="lazy" onerror="this.style.display='none'" />`
              : `<div class="media-thumb">${isImg ? '🖼' : '🎞'}</div>`
          }
          <div class="media-meta">
            <div class="media-title">${escapeHtml(item.title)}${offlineBadge}</div>
            <div class="media-sub">${escapeHtml([isImg ? '图片/动图' : '视频壁纸', sizeTxt].filter(Boolean).join(' · '))}</div>
          </div>
          ${
            !item.cachedOffline && item.url
              ? `<button class="media-action-btn cache-wp-btn" data-wpid="${escapeHtml(item.id)}" title="缓存到车机离线使用">缓存</button>`
              : `<button class="media-del-btn del-wp-btn" data-wpid="${escapeHtml(item.id)}" title="移除离线缓存">✕</button>`
          }
        </div>`;
      })
      .join('');

    el.customWallpaperList.querySelectorAll('.media-item').forEach((node) => {
      node.addEventListener('click', (e) => {
        if (e.target.closest('button')) return;
        const found = list.find((x) => x.id === node.dataset.wpid);
        if (found) applyMediaWallpaper(found, { autoCache: true });
      });
    });

    el.customWallpaperList.querySelectorAll('.cache-wp-btn').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const found = list.find((x) => x.id === btn.dataset.wpid);
        if (found) cacheWallpaperOffline(found, false);
      });
    });

    el.customWallpaperList.querySelectorAll('.del-wp-btn').forEach((btn) => {
      btn.addEventListener('click', async (e) => {
        e.stopPropagation();
        const id = btn.dataset.wpid;
        await OfflineWallpaperDB.remove(id);
        await refreshOfflineWallpapers();
        if (state.wallpaperMediaId === id) {
          enterWallpaperMode(state.wallpaperId);
        } else {
          renderCustomWallpaperList();
        }
        showToast('已清除该离线壁纸缓存');
      });
    });
  }

  function syncDlnaStateToPhone(overrideState = null, force = false) {
    if (!state.dlnaActive && overrideState !== 'STOPPED') return;
    const now = Date.now();
    if (!force && now - state.dlnaLastSyncAt < 950) return;
    state.dlnaLastSyncAt = now;
    const v = el.mediaVideo;
    const transportState = overrideState || (v.paused ? 'PAUSED_PLAYBACK' : 'PLAYING');
    const pos = Number.isFinite(v.currentTime) ? Math.max(0, Math.floor(v.currentTime)) : 0;
    const dur = Number.isFinite(v.duration) && v.duration !== Infinity ? Math.max(0, Math.floor(v.duration)) : 0;
    const vol = Math.round((Number.isFinite(v.volume) ? v.volume : 0.85) * 100);
    sendWsCommand({
      type: 'dlna_state',
      state: transportState,
      positionSec: pos,
      durationSec: dur,
      volume: vol,
      muted: !!v.muted,
    });
  }

  function safeStartVideoPlay(isDlna) {
    const v = el.mediaVideo;
    const p = v.play();
    if (p && typeof p.catch === 'function') {
      p.catch((err) => {
        if (err && err.name === 'NotAllowedError' && !v.muted) {
          v.muted = true;
          state.dlnaAutoMuted = true;
          el.btnMute.textContent = '🔇';
          v.play().catch(() => {});
          showToast(
            isDlna ? '视频直推已开始（点击画面任意处恢复声音）' : '视频已静音起播（点击画面恢复声音）',
            3600
          );
        }
      });
    }
  }

  function handleDlnaCommand(msg) {
    const v = el.mediaVideo;
    switch (msg.action) {
      case 'play':
        if (state.playerMode === 'video') {
          safeStartVideoPlay(true);
          syncDlnaStateToPhone('PLAYING', true);
        }
        break;
      case 'pause':
        if (state.playerMode === 'video') {
          v.pause();
          syncDlnaStateToPhone('PAUSED_PLAYBACK', true);
        }
        break;
      case 'stop':
        if (state.dlnaKeepOnStop && state.playerMode === 'video' && !v.ended) {
          showToast('手机端已退出直推 · 车机继续播放当前视频');
          syncDlnaStateToPhone('STOPPED', true);
          state.dlnaActive = false;
          return;
        }
        state.dlnaActive = false;
        enterWallpaperMode(state.wallpaperId);
        syncDlnaStateToPhone('STOPPED', true);
        showToast('手机端已退出视频直推，已切回动态壁纸');
        break;
      case 'seek':
        if (state.playerMode === 'video' && typeof msg.positionSec === 'number') {
          v.currentTime = Math.max(0, msg.positionSec);
          syncDlnaStateToPhone(null, true);
        }
        break;
      case 'volume':
        if (typeof msg.volume === 'number') {
          const val = Math.max(0, Math.min(1, msg.volume / 100));
          v.volume = val;
          v.muted = val === 0;
          el.volumeSlider.value = String(val);
          el.btnMute.textContent = v.muted ? '🔇' : '🔊';
          localStorage.setItem(STORAGE_KEYS.volume, String(val));
          syncDlnaStateToPhone(null, true);
        }
        break;
      case 'mute':
        v.muted = !!msg.muted;
        el.btnMute.textContent = v.muted ? '🔇' : '🔊';
        syncDlnaStateToPhone(null, true);
        break;
    }
  }

  function tryDlnaFallbackOrRecover(track, reasonLabel = '') {
    if (!track || !track.isDlna) return false;
    const savedPos = state.dlnaSavedTime > 1.5 ? state.dlnaSavedTime : 0;
    const canNativeHls = !!(el.mediaVideo.canPlayType && el.mediaVideo.canPlayType('application/vnd.apple.mpegurl'));

    // 1. Direct URL: if native HLS failed, try Hls.js on directUrl (still phone-independent!)
    if (state.dlnaPlaybackSource === 'direct' && track.preferNativeHls && !state.dlnaHlsFallbackTried && window.Hls && window.Hls.isSupported()) {
      state.dlnaHlsFallbackTried = true;
      playTrack({ ...track, isHls: true, preferNativeHls: false, sourceLabel: '视频直推 · 独立直连', resumeAt: savedPos });
      return true;
    }

    // 2. Direct URL: if Hls.js failed (e.g., CDN CORS) and browser supports native HLS, try native <video> on directUrl (NO CORS!)
    if (state.dlnaPlaybackSource === 'direct' && track.isHls && !track.preferNativeHls && !state.dlnaNativeHlsTried && canNativeHls) {
      state.dlnaNativeHlsTried = true;
      playTrack({ ...track, preferNativeHls: true, sourceLabel: '视频直推 · 独立直连', resumeAt: savedPos });
      return true;
    }

    // 3. Direct URL: if direct MP4 failed without HLS, try Hls.js on directUrl (opaque M3U8 URL, still phone-independent!)
    if (state.dlnaPlaybackSource === 'direct' && !track.isHls && !state.dlnaHlsFallbackTried && window.Hls && window.Hls.isSupported()) {
      state.dlnaHlsFallbackTried = true;
      playTrack({ ...track, isHls: true, preferNativeHls: false, sourceLabel: '视频直推 · 独立直连', resumeAt: savedPos });
      return true;
    }

    // 4. Only if ALL direct-to-CDN attempts failed (e.g. strict CORS or car has no direct internet), fall back to phone LAN bridge
    if (state.dlnaPlaybackSource === 'direct' && track.relayUrl && !state.dlnaRelayTried && state.mirrorConnected) {
      state.dlnaRelayTried = true;
      state.dlnaPlaybackSource = 'relay';
      state.dlnaHlsFallbackTried = false;
      playTrack({
        ...track,
        url: track.relayUrl,
        sourceLabel: '视频直推 · 手机中转',
        isHls: /\.m3u8(\?.*)?$/i.test(track.directUrl || ''),
        preferNativeHls: false,
        resumeAt: savedPos,
      });
      return true;
    }

    // 5. If phone LAN bridge failed without HLS, try HLS on relay
    if (state.dlnaPlaybackSource === 'relay' && !track.isHls && !state.dlnaHlsFallbackTried && window.Hls && window.Hls.isSupported() && state.mirrorConnected) {
      state.dlnaHlsFallbackTried = true;
      playTrack({ ...track, isHls: true, preferNativeHls: false, resumeAt: savedPos });
      return true;
    }

    // 6. Mid-playback recovery: if phone disconnected while relaying, try switching to directUrl at savedPos!
    if (state.dlnaPlaybackSource === 'relay' && track.directUrl && !state.dlnaDirectMidRetryTried && savedPos > 1) {
      state.dlnaDirectMidRetryTried = true;
      state.dlnaPlaybackSource = 'direct';
      showToast('手机已断联，正在切换独立直连继续播放…');
      playTrack({
        ...track,
        url: track.directUrl,
        sourceLabel: '视频直推 · 独立直连',
        isHls: /\.m3u8(\?.*)?$/i.test(track.directUrl),
        preferNativeHls: canNativeHls && /\.m3u8(\?.*)?$/i.test(track.directUrl),
        resumeAt: savedPos,
      });
      return true;
    }

    return false;
  }

  function playTrack(track, listType = null, index = -1) {
    if (!track || !track.url) return;
    stopWallpaperMediaElements();
    state.playerMode = 'video';
    state.dlnaActive = !!track.isDlna;
    state.currentTrack = track;
    if (listType) state.currentListType = listType;
    if (index >= 0) state.currentIndex = index;

    el.wallpaperCanvas.classList.add('hidden');
    el.wallpaperEdgeFade.classList.add('hidden');
    el.cockpitClockHud.classList.add('hidden');
    el.playerErrorOverlay.classList.add('hidden');
    el.mediaVideo.classList.remove('hidden');
    el.playerLoader.classList.remove('hidden');
    el.seekRow.classList.remove('hidden');
    el.nowPlayingPill.classList.remove('hidden');

    el.playerSourceBadge.textContent = track.sourceLabel || (track.isLive ? 'M3U8 直播' : '视频');
    el.playerTitle.textContent = track.title || '未命名视频';
    if (el.homeMediaSubtitle) el.homeMediaSubtitle.textContent = `正在播放：${track.title || '视频流'}`;

    destroyHls();
    const url = track.url;
    const isHls = /\.m3u8(\?.*)?$/i.test(url) || !!track.isHls;
    const useHlsJs = isHls && !track.preferNativeHls && window.Hls && window.Hls.isSupported();
    const resumeAt = typeof track.resumeAt === 'number' && track.resumeAt > 1 ? track.resumeAt : 0;

    if (useHlsJs) {
      const hls = new window.Hls({
        enableWorker: true,
        lowLatencyMode: false,
        maxBufferLength: 60,
        maxMaxBufferLength: 120,
        backBufferLength: 30,
      });
      state.hls = hls;
      hls.loadSource(url);
      hls.attachMedia(el.mediaVideo);
      hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
        if (resumeAt > 0) {
          try { el.mediaVideo.currentTime = resumeAt; } catch (_) {}
        }
        safeStartVideoPlay(!!track.isDlna);
      });
      hls.on(window.Hls.Events.ERROR, (_, data) => {
        if (data.fatal) {
          if (tryDlnaFallbackOrRecover(track, data.details)) return;
          el.playerLoader.classList.add('hidden');
          showPlayerError('直播流加载失败', `无法播放该 M3U8 流（${data.details || '网络或跨域限制'}）。`);
        }
      });
    } else {
      el.mediaVideo.src = url;
      el.mediaVideo.load();
      if (resumeAt > 0) {
        const onMeta = () => {
          el.mediaVideo.removeEventListener('loadedmetadata', onMeta);
          try { el.mediaVideo.currentTime = resumeAt; } catch (_) {}
        };
        el.mediaVideo.addEventListener('loadedmetadata', onMeta);
      }
      safeStartVideoPlay(!!track.isDlna);
    }

    el.mediaVideo.playbackRate = state.speeds[state.speedIdx];
    highlightPlayingItems();
  }

  function showPlayerError(title, msg) {
    el.playerErrorTitle.textContent = title;
    el.playerErrorMsg.textContent = msg;
    el.playerErrorOverlay.classList.remove('hidden');
  }

  function getActiveList() {
    if (state.currentListType === 'streams') return state.streams;
    if (state.currentListType === 'local') return state.localMedia;
    return state.phoneMedia;
  }

  function playStep(delta) {
    if (state.playerMode === 'wallpaper') {
      const idx = WALLPAPERS.findIndex((w) => w.id === state.wallpaperId);
      const next = WALLPAPERS[(idx + delta + WALLPAPERS.length) % WALLPAPERS.length];
      enterWallpaperMode(next.id);
      return;
    }
    const list = getActiveList();
    if (!list.length) return;
    const nextIdx = (state.currentIndex + delta + list.length) % list.length;
    playTrack(list[nextIdx], state.currentListType, nextIdx);
  }

  function setupVideoEvents() {
    const v = el.mediaVideo;
    const savedVol = parseFloat(localStorage.getItem(STORAGE_KEYS.volume));
    if (Number.isFinite(savedVol)) {
      v.volume = Math.max(0, Math.min(1, savedVol));
      el.volumeSlider.value = String(v.volume);
    }

    v.addEventListener('playing', () => {
      el.playerLoader.classList.add('hidden');
      el.playerErrorOverlay.classList.add('hidden');
      el.btnPlayPause.textContent = '❚❚';
      if (el.btnHomePlayPause) el.btnHomePlayPause.textContent = '❚❚';
      syncDlnaStateToPhone('PLAYING', true);
    });

    v.addEventListener('waiting', () => {
      if (state.playerMode === 'video') el.playerLoader.classList.remove('hidden');
    });

    v.addEventListener('pause', () => {
      el.btnPlayPause.textContent = '▶';
      if (el.btnHomePlayPause) el.btnHomePlayPause.textContent = '▶';
      syncDlnaStateToPhone('PAUSED_PLAYBACK', true);
    });

    v.addEventListener('loadedmetadata', () => {
      const isLive = !Number.isFinite(v.duration) || v.duration === Infinity;
      el.liveBadge.classList.toggle('hidden', !isLive);
      el.timeTotal.classList.toggle('hidden', isLive);
      if (!isLive) {
        el.timeTotal.textContent = formatTime(v.duration);
      }
      syncDlnaStateToPhone(null, true);
    });

    v.addEventListener('timeupdate', () => {
      if (state.isSeeking) return;
      if (state.currentTrack && state.currentTrack.isDlna && Number.isFinite(v.currentTime) && v.currentTime > 0) {
        state.dlnaSavedTime = v.currentTime;
      }
      el.timeCurrent.textContent = formatTime(v.currentTime);
      if (Number.isFinite(v.duration) && v.duration > 0) {
        el.seekSlider.value = String(Math.round((v.currentTime / v.duration) * 1000));
      }
      syncDlnaStateToPhone(null, false);
    });

    v.addEventListener('seeked', () => {
      syncDlnaStateToPhone(null, true);
    });

    v.addEventListener('volumechange', () => {
      syncDlnaStateToPhone(null, true);
    });

    v.addEventListener('ended', () => {
      if (state.dlnaActive) {
        syncDlnaStateToPhone('STOPPED', true);
        return;
      }
      if (state.loopMode === 'single') {
        v.currentTime = 0;
        v.play().catch(() => {});
      } else {
        playStep(1);
      }
    });

    v.addEventListener('error', () => {
      if (state.playerMode !== 'video') return;
      const track = state.currentTrack;
      if (track && track.isDlna && tryDlnaFallbackOrRecover(track, 'video_error')) {
        return;
      }
      el.playerLoader.classList.add('hidden');
      showPlayerError('无法播放当前视频', '请确认视频编码（推荐使用 H.264/AAC MP4 或 M3U8）及网络连接正常。');
    });

    // Click anywhere on player viewport to unmute if browser autoplay policy muted DLNA video
    el.playerViewport.addEventListener('click', () => {
      if (state.dlnaAutoMuted && state.playerMode === 'video' && v.muted) {
        v.muted = false;
        state.dlnaAutoMuted = false;
        el.btnMute.textContent = '🔊';
        showToast('已恢复声音');
        syncDlnaStateToPhone(null, true);
      }
    });

    el.seekSlider.addEventListener('input', () => {
      state.isSeeking = true;
      if (Number.isFinite(v.duration) && v.duration > 0) {
        el.timeCurrent.textContent = formatTime((Number(el.seekSlider.value) / 1000) * v.duration);
      }
    });

    el.seekSlider.addEventListener('change', () => {
      if (Number.isFinite(v.duration) && v.duration > 0) {
        v.currentTime = (Number(el.seekSlider.value) / 1000) * v.duration;
      }
      state.isSeeking = false;
    });

    el.volumeSlider.addEventListener('input', () => {
      const val = parseFloat(el.volumeSlider.value);
      v.volume = val;
      v.muted = val === 0;
      localStorage.setItem(STORAGE_KEYS.volume, String(val));
      el.btnMute.textContent = v.muted ? '🔇' : '🔊';
    });
  }

  // ==================== Phone Media & Streams Playlist ====================
  async function loadPhoneMedia() {
    try {
      const resp = await fetch(apiUrl('/api/media/list'));
      if (!resp.ok) throw new Error('HTTP ' + resp.status);
      const list = await resp.json();
      state.phoneMedia = (Array.isArray(list) ? list : []).map((m) => ({
        id: String(m.id),
        title: m.title || '手机视频',
        url: apiUrl(m.streamUrl || `/api/media/stream/${encodeURIComponent(m.id)}`),
        thumbUrl: apiUrl(m.thumbUrl || `/api/media/thumb/${encodeURIComponent(m.id)}`),
        duration: m.duration || 0,
        size: m.size || 0,
        sourceLabel: '手机视频',
      }));
    } catch (_) {
      state.phoneMedia = [];
    }
    renderPhoneMediaList();
  }

  function renderPhoneMediaList() {
    const combined = [
      ...state.localMedia.map((m, i) => ({ ...m, _type: 'local', _idx: i })),
      ...state.phoneMedia.map((m, i) => ({ ...m, _type: 'phone', _idx: i })),
    ];

    if (!combined.length) {
      el.phoneMediaList.innerHTML = `
        <div class="empty-hint">
          暂未读取到手机本地视频。<br/>
          请在手机 App 中点击「授权访问视频」或「手动添加视频」，<br/>
          也可以点击上方「车机本地选片」直接播放本地文件。
        </div>`;
      return;
    }

    el.phoneMediaList.innerHTML = combined
      .map((item) => {
        const isPlaying = state.currentTrack && state.currentTrack.id === item.id;
        const metaParts = [];
        if (item.duration) metaParts.push(formatTime(item.duration));
        if (item.size) metaParts.push(formatSize(item.size));
        metaParts.push(item._type === 'local' ? '车机本地' : '手机共享');
        return `
        <div class="media-item ${isPlaying ? 'playing' : ''}" data-list="${item._type}" data-idx="${item._idx}">
          ${
            item.thumbUrl
              ? `<img class="media-thumb" src="${escapeHtml(item.thumbUrl)}" alt="" loading="lazy" onerror="this.style.display='none'" />`
              : `<div class="media-thumb">▶</div>`
          }
          <div class="media-meta">
            <div class="media-title">${escapeHtml(item.title)}</div>
            <div class="media-sub">${escapeHtml(metaParts.join(' · '))}</div>
          </div>
          <button class="media-action-btn set-wp-btn" data-list="${item._type}" data-idx="${item._idx}" title="设为循环动态壁纸">壁纸</button>
        </div>`;
      })
      .join('');

    el.phoneMediaList.querySelectorAll('.media-item').forEach((node) => {
      node.addEventListener('click', (e) => {
        if (e.target.closest('.set-wp-btn')) return;
        const listType = node.dataset.list;
        const idx = parseInt(node.dataset.idx, 10);
        const target = listType === 'local' ? state.localMedia[idx] : state.phoneMedia[idx];
        playTrack(target, listType, idx);
      });
    });

    el.phoneMediaList.querySelectorAll('.set-wp-btn').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const listType = btn.dataset.list;
        const idx = parseInt(btn.dataset.idx, 10);
        const target = listType === 'local' ? state.localMedia[idx] : state.phoneMedia[idx];
        if (!target) return;
        applyMediaWallpaper({
          id: target.id,
          title: target.title,
          url: target.url,
          thumbUrl: target.thumbUrl || '',
          mimeType: 'video/mp4',
          size: target.size || 0,
        }, { autoCache: true });
        showToast(`已将「${target.title}」设为车载动态壁纸`);
      });
    });
  }

  async function loadStreamsFromServer() {
    let loaded = null;
    try {
      const resp = await fetch(apiUrl('/api/playlist'));
      if (resp.ok) {
        loaded = await resp.json();
      }
    } catch (_) {}

    if (Array.isArray(loaded)) {
      state.streams = loaded.map((item) => ({
        id: String(item.id || Date.now() + Math.random()),
        title: item.title || '自定义流媒体',
        url: item.url,
        isLive: !!item.isLive || /\.m3u8/i.test(item.url || ''),
        sourceLabel: /\.m3u8/i.test(item.url || '') ? 'M3U8 直播' : '网络视频',
      }));
      localStorage.setItem(STORAGE_KEYS.streams, JSON.stringify(state.streams));
    } else {
      try {
        state.streams = JSON.parse(localStorage.getItem(STORAGE_KEYS.streams) || '[]');
      } catch (_) {
        state.streams = [];
      }
    }
    renderStreamList();
  }

  async function saveStreamsToServer() {
    localStorage.setItem(STORAGE_KEYS.streams, JSON.stringify(state.streams));
    try {
      await fetch(apiUrl('/api/playlist'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(state.streams),
      });
    } catch (_) {}
  }

  function renderStreamList() {
    if (!state.streams.length) {
      el.streamList.innerHTML = `
        <div class="empty-hint">
          还没有添加直播源或网络视频链接。<br/>
          在上方输入 MP4 / M3U8 地址，或在手机 App 中直接粘贴链接推送到此处。
        </div>`;
      return;
    }

    el.streamList.innerHTML = state.streams
      .map((item, idx) => {
        const isPlaying = state.currentTrack && state.currentTrack.id === item.id;
        return `
        <div class="media-item ${isPlaying ? 'playing' : ''}" data-idx="${idx}">
          <div class="media-thumb">${item.isLive ? '📡' : '🎬'}</div>
          <div class="media-meta">
            <div class="media-title">${escapeHtml(item.title)}</div>
            <div class="media-sub">${escapeHtml(item.url)}</div>
          </div>
          <button class="media-del-btn" data-del="${idx}" title="删除">✕</button>
        </div>`;
      })
      .join('');

    el.streamList.querySelectorAll('.media-item').forEach((node) => {
      node.addEventListener('click', (e) => {
        if (e.target.closest('.media-del-btn')) return;
        const idx = parseInt(node.dataset.idx, 10);
        playTrack(state.streams[idx], 'streams', idx);
      });
    });

    el.streamList.querySelectorAll('.media-del-btn').forEach((btn) => {
      btn.addEventListener('click', async (e) => {
        e.stopPropagation();
        const idx = parseInt(btn.dataset.del, 10);
        state.streams.splice(idx, 1);
        await saveStreamsToServer();
        renderStreamList();
        showToast('已移除链接');
      });
    });
  }

  function parseM3uText(text) {
    const lines = text.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
    const items = [];
    let pendingTitle = '';
    for (const line of lines) {
      if (line.startsWith('#EXTINF')) {
        const comma = line.lastIndexOf(',');
        pendingTitle = comma >= 0 ? line.slice(comma + 1).trim() : '';
      } else if (line.startsWith('#')) {
        continue;
      } else if (/^https?:\/\//i.test(line)) {
        items.push({
          id: `m3u_${Date.now()}_${items.length}`,
          title: pendingTitle || `直播频道 ${items.length + 1}`,
          url: line,
          isLive: /\.m3u8/i.test(line),
          sourceLabel: /\.m3u8/i.test(line) ? 'M3U8 直播' : '网络视频',
        });
        pendingTitle = '';
      } else if (line.includes(',http')) {
        const idx = line.indexOf(',http');
        const title = line.slice(0, idx).trim();
        const url = line.slice(idx + 1).trim();
        items.push({
          id: `txt_${Date.now()}_${items.length}`,
          title: title || `频道 ${items.length + 1}`,
          url,
          isLive: /\.m3u8/i.test(url),
          sourceLabel: /\.m3u8/i.test(url) ? 'M3U8 直播' : '网络视频',
        });
      }
    }
    return items;
  }

  function highlightPlayingItems() {
    renderPhoneMediaList();
    renderStreamList();
  }

  // ==================== Built-in 60fps Automotive Live Wallpapers (6 Night/Day Adaptive Scenes) ====================
  const WALLPAPERS = [
    {
      id: 'aurora',
      name: '极光座舱',
      desc: '流光渐变氛围',
      previewDark: 'linear-gradient(135deg, #060b12 0%, #113a46 52%, #2c1e52 100%)',
      previewLight: 'linear-gradient(135deg, #ffffff 0%, #e4effc 52%, #dce4fa 100%)',
    },
    {
      id: 'hyperdrive',
      name: '星际跃迁',
      desc: '深空 / 晨光粒子',
      previewDark: 'linear-gradient(135deg, #03060c 0%, #0d182d 55%, #172b47 100%)',
      previewLight: 'linear-gradient(135deg, #ffffff 0%, #edf3fb 55%, #d9e5f5 100%)',
    },
    {
      id: 'cyberwave',
      name: '赛博声波',
      desc: '律动流光流体波纹',
      previewDark: 'linear-gradient(135deg, #080712 0%, #1d1438 50%, #0b333b 100%)',
      previewLight: 'linear-gradient(135deg, #ffffff 0%, #eaf0fb 50%, #dceaf2 100%)',
    },
    {
      id: 'liquidglass',
      name: '流体熔岩',
      desc: '液态玻璃呼吸光晕',
      previewDark: 'linear-gradient(135deg, #050a14 0%, #16324f 48%, #3c1f57 100%)',
      previewLight: 'linear-gradient(135deg, #ffffff 0%, #e0f2fe 52%, #ede9fe 100%)',
    },
    {
      id: 'stardust',
      name: '星尘脉冲',
      desc: '柔和浮光护眼粒子',
      previewDark: 'linear-gradient(135deg, #04070d 0%, #101f2d 55%, #1c1934 100%)',
      previewLight: 'linear-gradient(135deg, #ffffff 0%, #f0f9ff 55%, #eef2ff 100%)',
    },
    {
      id: 'minimal',
      name: '极简时钟',
      desc: '护眼黑白极简渐变',
      previewDark: 'linear-gradient(135deg, #04070b 0%, #101822 60%, #1a2430 100%)',
      previewLight: 'linear-gradient(135deg, #ffffff 0%, #f1f5f9 60%, #dfe7f2 100%)',
    },
  ];

  function renderWallpaperGrid() {
    const isLight = state.theme === 'light';
    el.wallpaperGrid.innerHTML = WALLPAPERS.map(
      (w) => `
      <div class="wp-card ${isLight ? 'light-card' : ''} ${state.playerMode === 'wallpaper' && !state.wallpaperMediaId && state.wallpaperId === w.id ? 'active' : ''}"
           data-wp="${w.id}" style="background:${isLight ? w.previewLight : w.previewDark}">
        <div class="wp-card-name">${w.name}</div>
        <div class="wp-card-desc">${w.desc}</div>
      </div>`
    ).join('');

    el.wallpaperGrid.querySelectorAll('.wp-card').forEach((card) => {
      card.addEventListener('click', () => {
        enterWallpaperMode(card.dataset.wp);
      });
    });
  }

  const wpCtx = el.wallpaperCanvas.getContext('2d');
  const stars = Array.from({ length: 140 }, () => ({
    x: (Math.random() - 0.5) * 2,
    y: (Math.random() - 0.5) * 2,
    z: Math.random(),
  }));
  const dust = Array.from({ length: 42 }, () => ({
    x: Math.random(),
    y: Math.random(),
    r: 16 + Math.random() * 44,
    vx: (Math.random() - 0.5) * 0.0005,
    vy: -0.0003 - Math.random() * 0.0005,
    phase: Math.random() * Math.PI * 2,
  }));

  function resizeWallpaperCanvas() {
    const rect = el.playerViewport.getBoundingClientRect();
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
    const w = Math.max(1, Math.round(rect.width * dpr));
    const h = Math.max(1, Math.round(rect.height * dpr));
    if (el.wallpaperCanvas.width !== w || el.wallpaperCanvas.height !== h) {
      el.wallpaperCanvas.width = w;
      el.wallpaperCanvas.height = h;
    }
  }

  function drawWallpaperLoop(ts) {
    requestAnimationFrame(drawWallpaperLoop);
    if (state.playerMode !== 'wallpaper' || state.wallpaperMediaId || state.layoutMode === 'mirror-only') return;

    const w = el.wallpaperCanvas.width;
    const h = el.wallpaperCanvas.height;
    if (w < 4 || h < 4) return;
    const t = ts * 0.00055;
    const isLight = state.theme === 'light';

    if (state.wallpaperId === 'aurora') {
      const bg = wpCtx.createLinearGradient(0, 0, w, h);
      if (isLight) {
        bg.addColorStop(0, '#ffffff');
        bg.addColorStop(0.55, '#f1f6fc');
        bg.addColorStop(1, '#dde8f6');
      } else {
        bg.addColorStop(0, '#03060b');
        bg.addColorStop(0.55, '#09121e');
        bg.addColorStop(1, '#0c0f1c');
      }
      wpCtx.fillStyle = bg;
      wpCtx.fillRect(0, 0, w, h);

      const blobs = isLight
        ? [
            { cx: 0.3 + Math.sin(t * 0.9) * 0.18, cy: 0.34 + Math.cos(t * 0.7) * 0.14, r: 0.54, color: 'rgba(35, 116, 225, 0.14)' },
            { cx: 0.72 + Math.cos(t * 0.6) * 0.16, cy: 0.42 + Math.sin(t * 0.8) * 0.16, r: 0.5, color: 'rgba(124, 58, 237, 0.10)' },
            { cx: 0.5 + Math.sin(t * 0.5) * 0.2, cy: 0.78 + Math.cos(t * 0.65) * 0.1, r: 0.46, color: 'rgba(20, 184, 166, 0.12)' },
          ]
        : [
            { cx: 0.3 + Math.sin(t * 0.9) * 0.18, cy: 0.35 + Math.cos(t * 0.7) * 0.14, r: 0.52, color: 'rgba(62, 207, 190, 0.23)' },
            { cx: 0.72 + Math.cos(t * 0.6) * 0.16, cy: 0.42 + Math.sin(t * 0.8) * 0.16, r: 0.5, color: 'rgba(162, 118, 255, 0.20)' },
            { cx: 0.5 + Math.sin(t * 0.5) * 0.2, cy: 0.78 + Math.cos(t * 0.65) * 0.1, r: 0.44, color: 'rgba(35, 138, 225, 0.18)' },
          ];
      for (const b of blobs) {
        const g = wpCtx.createRadialGradient(b.cx * w, b.cy * h, 0, b.cx * w, b.cy * h, b.r * Math.max(w, h));
        g.addColorStop(0, b.color);
        g.addColorStop(1, 'transparent');
        wpCtx.fillStyle = g;
        wpCtx.fillRect(0, 0, w, h);
      }
    } else if (state.wallpaperId === 'hyperdrive') {
      if (isLight) {
        const bg = wpCtx.createLinearGradient(0, 0, w, h);
        bg.addColorStop(0, '#ffffff');
        bg.addColorStop(0.6, '#eff4fb');
        bg.addColorStop(1, '#dce6f4');
        wpCtx.fillStyle = bg;
        wpCtx.fillRect(0, 0, w, h);
      } else {
        wpCtx.fillStyle = 'rgba(4, 7, 14, 0.38)';
        wpCtx.fillRect(0, 0, w, h);
      }
      const cx = w / 2;
      const cy = h / 2;
      for (const s of stars) {
        s.z -= 0.0065;
        if (s.z <= 0.02) {
          s.x = (Math.random() - 0.5) * 2;
          s.y = (Math.random() - 0.5) * 2;
          s.z = 1;
        }
        const px = cx + (s.x / s.z) * (w * 0.45);
        const py = cy + (s.y / s.z) * (h * 0.45);
        const size = (1 - s.z) * 3.4;
        wpCtx.fillStyle = isLight
          ? `rgba(35, 116, 225, ${(1 - s.z) * 0.38})`
          : `rgba(180, 240, 255, ${(1 - s.z) * 0.9})`;
        wpCtx.beginPath();
        wpCtx.arc(px, py, size, 0, Math.PI * 2);
        wpCtx.fill();
      }
    } else if (state.wallpaperId === 'cyberwave') {
      const bg = wpCtx.createLinearGradient(0, 0, 0, h);
      if (isLight) {
        bg.addColorStop(0, '#ffffff');
        bg.addColorStop(1, '#e1eaf6');
      } else {
        bg.addColorStop(0, '#05070e');
        bg.addColorStop(1, '#091620');
      }
      wpCtx.fillStyle = bg;
      wpCtx.fillRect(0, 0, w, h);

      for (let layer = 0; layer < 4; layer++) {
        wpCtx.beginPath();
        const baseY = h * (0.48 + layer * 0.11);
        wpCtx.moveTo(0, h);
        for (let x = 0; x <= w; x += Math.max(12, Math.floor(w / 60))) {
          const nx = x / w;
          const y = baseY + Math.sin(nx * 6 + t * (1.4 + layer * 0.35) + layer) * (24 + layer * 10)
            + Math.cos(nx * 11 - t * 1.1) * 14;
          wpCtx.lineTo(x, y);
        }
        wpCtx.lineTo(w, h);
        wpCtx.closePath();
        if (isLight) {
          wpCtx.fillStyle = layer % 2 === 0 ? 'rgba(35, 116, 225, 0.08)' : 'rgba(124, 58, 237, 0.07)';
        } else {
          wpCtx.fillStyle = layer % 2 === 0 ? 'rgba(125, 226, 209, 0.11)' : 'rgba(183, 149, 255, 0.11)';
        }
        wpCtx.fill();
      }
    } else if (state.wallpaperId === 'liquidglass') {
      const bg = wpCtx.createLinearGradient(0, 0, w, h);
      if (isLight) {
        bg.addColorStop(0, '#ffffff');
        bg.addColorStop(0.5, '#f0f7ff');
        bg.addColorStop(1, '#e4eaf8');
      } else {
        bg.addColorStop(0, '#04070e');
        bg.addColorStop(0.5, '#09111d');
        bg.addColorStop(1, '#0d0919');
      }
      wpCtx.fillStyle = bg;
      wpCtx.fillRect(0, 0, w, h);

      for (let i = 0; i < 5; i++) {
        const ang = t * (0.45 + i * 0.12) + i * 1.3;
        const cx = (0.5 + Math.cos(ang) * 0.34) * w;
        const cy = (0.5 + Math.sin(ang * 1.25) * 0.28) * h;
        const rad = (0.28 + 0.08 * Math.sin(t + i)) * Math.max(w, h);
        const g = wpCtx.createRadialGradient(cx, cy, 0, cx, cy, rad);
        if (isLight) {
          const palette = ['rgba(56,189,248,0.16)', 'rgba(139,92,246,0.12)', 'rgba(45,212,191,0.14)'];
          g.addColorStop(0, palette[i % palette.length]);
        } else {
          const palette = ['rgba(125,226,209,0.22)', 'rgba(183,149,255,0.20)', 'rgba(56,189,248,0.18)'];
          g.addColorStop(0, palette[i % palette.length]);
        }
        g.addColorStop(1, 'transparent');
        wpCtx.fillStyle = g;
        wpCtx.fillRect(0, 0, w, h);
      }
    } else if (state.wallpaperId === 'stardust') {
      const bg = wpCtx.createLinearGradient(0, 0, 0, h);
      if (isLight) {
        bg.addColorStop(0, '#ffffff');
        bg.addColorStop(1, '#e3ecf7');
      } else {
        bg.addColorStop(0, '#04070c');
        bg.addColorStop(1, '#0c1320');
      }
      wpCtx.fillStyle = bg;
      wpCtx.fillRect(0, 0, w, h);

      for (const p of dust) {
        p.x = (p.x + p.vx + 1) % 1;
        p.y = (p.y + p.vy + 1) % 1;
        const pulse = 0.55 + 0.45 * Math.sin(t * 2.2 + p.phase);
        const px = p.x * w;
        const py = p.y * h;
        const g = wpCtx.createRadialGradient(px, py, 0, px, py, p.r * pulse);
        if (isLight) {
          g.addColorStop(0, `rgba(35, 116, 225, ${0.14 * pulse})`);
        } else {
          g.addColorStop(0, `rgba(125, 226, 209, ${0.24 * pulse})`);
        }
        g.addColorStop(1, 'transparent');
        wpCtx.fillStyle = g;
        wpCtx.beginPath();
        wpCtx.arc(px, py, p.r * pulse, 0, Math.PI * 2);
        wpCtx.fill();
      }
    } else {
      // minimal: pure obsidian black gradient at night / pure ceramic white gradient in day
      const g = wpCtx.createRadialGradient(w * 0.5, h * 0.35, 0, w * 0.5, h * 0.5, Math.max(w, h) * 0.8);
      if (isLight) {
        g.addColorStop(0, '#ffffff');
        g.addColorStop(0.6, '#f1f5fb');
        g.addColorStop(1, '#dce5f1');
      } else {
        g.addColorStop(0, '#14202e');
        g.addColorStop(0.58, '#080e16');
        g.addColorStop(1, '#020407');
      }
      wpCtx.fillStyle = g;
      wpCtx.fillRect(0, 0, w, h);
    }
  }

  function updateClockHud() {
    const now = new Date();
    const hh = String(now.getHours()).padStart(2, '0');
    const mm = String(now.getMinutes()).padStart(2, '0');
    const week = ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六'][now.getDay()];
    el.hudClockTime.textContent = `${hh}:${mm}`;
    el.hudClockDate.textContent = `${now.getMonth() + 1}月${now.getDate()}日 ${week}`;
    if (el.railClock) el.railClock.textContent = `${hh}:${mm}`;
  }

  // ==================== Settings Modal Helpers (Dropdown Select Controls) ====================
  function setSelectValue(selectEl, val) {
    if (!selectEl) return;
    const strVal = String(val);
    const hasOption = Array.from(selectEl.options).some((o) => o.value === strVal);
    if (hasOption) selectEl.value = strVal;
  }

  function syncConfigPills() {
    setSelectValue(el.selTransport, state.transport);
    setSelectValue(el.selResolution, state.config.maxSide);
    setSelectValue(el.selFps, state.config.fps);
    const qNorm = state.config.quality <= 76 ? 70 : (state.config.quality >= 89 ? 92 : 85);
    setSelectValue(el.selQuality, qNorm);
    setSelectValue(el.selWidthPreset, state.widthMode);
    setSelectValue(el.selAutoWallpaper, state.autoWallpaperOnStop ? '1' : '0');
    setSelectValue(el.selDlnaKeepOnStop, state.dlnaKeepOnStop ? '1' : '0');
    setSelectValue(el.selDisconnectMode, state.disconnectMode);
  }

  // ==================== Event Wiring ====================
  function bindEvents() {
    // Wake HUD on interaction
    ['pointerdown', 'mousemove', 'keydown'].forEach((evt) => {
      window.addEventListener(evt, wakeHud, { passive: true });
    });
    el.dockRevealHandle.addEventListener('click', wakeHud);

    // Top Dock & Left Rail layout switches
    document.querySelectorAll('.seg-btn, .rail-btn').forEach((btn) => {
      btn.addEventListener('click', () => setLayoutMode(btn.dataset.layout));
    });

    el.btnTheme.addEventListener('click', () => applyTheme(state.theme === 'dark' ? 'light' : 'dark'));
    if (el.btnSwitchPhone) el.btnSwitchPhone.addEventListener('click', openPhoneSwitchModal);
    if (el.btnRailPhone) el.btnRailPhone.addEventListener('click', openPhoneSwitchModal);
    if (el.btnMiniSwitchPhone) el.btnMiniSwitchPhone.addEventListener('click', openPhoneSwitchModal);
    if (el.btnStandbySwitchPhone) el.btnStandbySwitchPhone.addEventListener('click', openPhoneSwitchModal);
    if (el.btnOpenPhoneSwitchFromSettings) {
      el.btnOpenPhoneSwitchFromSettings.addEventListener('click', () => {
        el.settingsModal.classList.add('hidden');
        openPhoneSwitchModal();
      });
    }
    if (el.btnClosePhoneSwitch) {
      el.btnClosePhoneSwitch.addEventListener('click', () => {
        el.phoneSwitchModal.classList.add('hidden');
        wakeHud();
      });
    }
    if (el.phoneSwitchModal) {
      el.phoneSwitchModal.addEventListener('click', (e) => {
        if (e.target === el.phoneSwitchModal) el.phoneSwitchModal.classList.add('hidden');
      });
    }
    if (el.phoneHostForm) {
      el.phoneHostForm.addEventListener('submit', (e) => {
        e.preventDefault();
        switchPhoneHost(el.inputPhoneHost.value);
      });
    }
    if (el.btnScanLanPhones) {
      el.btnScanLanPhones.addEventListener('click', scanLanPhones);
    }
    if (el.btnRailTheme) el.btnRailTheme.addEventListener('click', () => applyTheme(state.theme === 'dark' ? 'light' : 'dark'));
    if (el.btnRailSettings) el.btnRailSettings.addEventListener('click', () => el.btnSettings.click());
    if (el.btnRailFullscreen) el.btnRailFullscreen.addEventListener('click', togglePageFullscreen);
    if (el.btnMirrorToSplit) el.btnMirrorToSplit.addEventListener('click', () => setLayoutMode('split'));

    // Home Modular Media Widget buttons (Car Player <-> Phone Background Music switcher!)
    const sendPhoneMediaAction = (action) => {
      if (!sendWsCommand({ type: 'phone_media', action })) {
        fetch(apiUrl('/api/phone/media'), {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ action }),
        }).catch(() => {});
      }
    };

    if (el.btnHomeMediaTarget) {
      el.btnHomeMediaTarget.addEventListener('click', () => {
        state.homeMediaTarget = state.homeMediaTarget === 'car' ? 'phone' : 'car';
        el.btnHomeMediaTarget.textContent = state.homeMediaTarget === 'phone' ? '控:手机音乐' : '控:车机';
        if (el.homeMediaSubtitle) {
          el.homeMediaSubtitle.textContent = state.homeMediaTarget === 'phone'
            ? '当前：直控手机后台音乐（QQ音乐/网易云/汽水音乐等）'
            : '当前：车机播放器 · 点击「控:车机」可切换控手机后台音乐';
        }
        showToast(state.homeMediaTarget === 'phone' ? '已切换：主页按键直接控制手机后台音乐' : '已切换：主页按键控制车机播放器/壁纸');
      });
    }

    if (el.btnMirrorFloat) el.btnMirrorFloat.addEventListener('click', () => setMirrorFloating(!state.mirrorFloating));
    if (el.btnMirrorFloatTop) el.btnMirrorFloatTop.addEventListener('click', () => setMirrorFloating(!state.mirrorFloating));

    if (el.btnHomeOpenMedia) el.btnHomeOpenMedia.addEventListener('click', () => {
      el.playlistDrawer.classList.add('open');
      el.playerPanel.classList.add('drawer-open');
    });
    if (el.btnHomeOpenWallpaperFull) el.btnHomeOpenWallpaperFull.addEventListener('click', togglePlayerFullscreen);
    if (el.btnHomePrev) el.btnHomePrev.addEventListener('click', () => {
      if (state.homeMediaTarget === 'phone') { sendPhoneMediaAction('prev'); showToast('手机后台：上一曲'); }
      else playStep(-1);
    });
    if (el.btnHomeNext) el.btnHomeNext.addEventListener('click', () => {
      if (state.homeMediaTarget === 'phone') { sendPhoneMediaAction('next'); showToast('手机后台：下一曲'); }
      else playStep(1);
    });
    if (el.btnHomePlayPause) el.btnHomePlayPause.addEventListener('click', () => {
      if (state.homeMediaTarget === 'phone') { sendPhoneMediaAction('play_pause'); showToast('手机后台：播放/暂停'); }
      else el.btnPlayPause.click();
    });
    if (el.btnHomeMute) el.btnHomeMute.addEventListener('click', () => {
      if (state.homeMediaTarget === 'phone') { sendPhoneMediaAction('mute'); showToast('手机后台：静音切换'); return; }
      if (state.playerMode === 'wallpaper' && state.wallpaperMediaId) {
        el.btnWallpaperMute.click();
        el.btnHomeMute.textContent = state.wallpaperMuted ? '🔇' : '🔊';
      } else {
        el.btnMute.click();
        el.btnHomeMute.textContent = el.mediaVideo.muted ? '🔇' : '🔊';
      }
    });
    if (el.btnHomeSwitchWp) el.btnHomeSwitchWp.addEventListener('click', () => {
      const idx = WALLPAPERS.findIndex((w) => w.id === state.wallpaperId);
      const next = WALLPAPERS[(idx + 1) % WALLPAPERS.length];
      enterWallpaperMode(next.id);
    });
    if (el.btnHomeToSplit) el.btnHomeToSplit.addEventListener('click', () => setLayoutMode('split'));
    if (el.btnHomeRefreshCarLink) el.btnHomeRefreshCarLink.addEventListener('click', () => {
      loadCarLinkApps().then(() => showToast('已刷新手机车联应用'));
    });

    el.btnPageFullscreen.addEventListener('click', togglePageFullscreen);
    document.addEventListener('fullscreenchange', syncFullscreenButtons);
    document.addEventListener('webkitfullscreenchange', syncFullscreenButtons);

    // Mirror nav keys, touch toggle & CarLink launcher
    el.btnNavBack.addEventListener('click', () => sendWsCommand({ type: 'nav_key', key: 'back' }));
    el.btnNavHome.addEventListener('click', () => sendWsCommand({ type: 'nav_key', key: 'home' }));
    el.btnNavRecents.addEventListener('click', () => sendWsCommand({ type: 'nav_key', key: 'recents' }));

    el.btnToggleTouch.addEventListener('click', () => {
      if (!state.touchServiceEnabled) {
        showToast('请先在手机 App 点击「前往系统无障碍开启反向触控」', 3200);
        return;
      }
      state.touchInteractive = !state.touchInteractive;
      updateTouchControlUi();
      showToast(state.touchInteractive ? '车机反向触控已开启' : '车机反向触控已暂停（仅观看）');
    });

    el.btnCarLinkApps.addEventListener('click', () => {
      const opening = el.carLinkSheet.classList.contains('hidden');
      el.carLinkSheet.classList.toggle('hidden', !opening);
      if (opening) {
        loadCarLinkApps();
      }
      wakeHud();
    });
    el.btnCloseCarLink.addEventListener('click', () => {
      el.carLinkSheet.classList.add('hidden');
      wakeHud();
    });
    el.btnRefreshCarLink.addEventListener('click', () => {
      loadCarLinkApps().then(() => showToast('已重新扫描手机车联应用'));
    });

    // Mirror controls
    el.btnMirrorFullscreen.addEventListener('click', toggleMirrorFullscreen);
    el.btnMirrorFullscreenTop.addEventListener('click', toggleMirrorFullscreen);
    el.btnMirrorFit.addEventListener('click', () => {
      state.mirrorFit = state.mirrorFit === 'contain' ? 'cover' : 'contain';
      applyMirrorCanvasTransform();
    });
    el.btnMirrorAutoWidth.addEventListener('click', () => {
      state.widthMode = 'auto';
      localStorage.setItem(STORAGE_KEYS.widthMode, 'auto');
      syncConfigPills();
      updateMirrorWidth();
      showToast('已按手机画面比例贴合左栏宽度');
    });
    el.btnMirrorRotate.addEventListener('click', () => {
      state.mirrorRotation = (state.mirrorRotation + 90) % 360;
      applyMirrorCanvasTransform();
      if (state.widthMode === 'auto') updateMirrorWidth();
      scheduleViewportHint(false);
      if (state.transport === 'ws' && state.lastRawBlob) {
        decodeAndRenderBlob(state.lastRawBlob);
      }
    });
    el.btnMirrorFreeze.addEventListener('click', () => {
      state.mirrorFrozen = !state.mirrorFrozen;
      el.btnMirrorFreeze.classList.toggle('active', state.mirrorFrozen);
      el.mirrorFreezeLabel.textContent = state.mirrorFrozen ? '继续' : '冻结';
    });
    el.btnReconnectMirror.addEventListener('click', startMirrorStream);
    el.btnPureWallpaperMode.addEventListener('click', () => {
      state.autoCollapsedByStop = false;
      setLayoutMode('player-only');
      applyDisconnectPromptUi();
      showToast('已切换纯壁纸界面，后台将自动等待手机重连');
    });
    if (el.btnMinimizeStandby) {
      el.btnMinimizeStandby.addEventListener('click', () => {
        state.disconnectMode = 'mini';
        state.disconnectDismissed = false;
        localStorage.setItem(STORAGE_KEYS.disconnectMode, 'mini');
        syncConfigPills();
        applyDisconnectPromptUi();
        showToast('已最小化连接提示至左下角');
      });
    }
    el.btnHideStandby.addEventListener('click', () => {
      state.disconnectDismissed = true;
      applyDisconnectPromptUi();
      showToast('已隐藏连接断开提示（重新连接后自动恢复）');
    });
    el.btnMiniRestoreSplit.addEventListener('click', () => {
      state.autoCollapsedByStop = false;
      state.disconnectDismissed = false;
      setLayoutMode('home');
      applyDisconnectPromptUi();
    });
    el.btnMiniReconnect.addEventListener('click', () => {
      startMirrorStream();
      showToast('正在尝试重新连接手机…');
    });
    el.btnMiniDismiss.addEventListener('click', () => {
      state.disconnectDismissed = true;
      el.miniDisconnectPill.classList.add('hidden');
      showToast('已隐藏断开提示');
    });
    if (el.btnOpenConnHelp) {
      el.btnOpenConnHelp.addEventListener('click', () => {
        fetchStatus();
        el.settingsModal.classList.remove('hidden');
      });
    }

    // Player controls
    el.btnPlayerFullscreen.addEventListener('click', togglePlayerFullscreen);
    el.btnPlayerFullscreenTop.addEventListener('click', togglePlayerFullscreen);
    el.btnToggleDrawer.addEventListener('click', () => {
      const open = el.playlistDrawer.classList.toggle('open');
      el.playerPanel.classList.toggle('drawer-open', open);
      wakeHud();
    });
    el.btnCloseDrawer.addEventListener('click', () => {
      el.playlistDrawer.classList.remove('open');
      el.playerPanel.classList.remove('drawer-open');
      wakeHud();
    });

    el.btnPlayPause.addEventListener('click', () => {
      if (state.playerMode === 'wallpaper') {
        el.playlistDrawer.classList.add('open');
        el.playerPanel.classList.add('drawer-open');
        showToast('请选择手机视频或直播源开始播放');
        return;
      }
      if (el.mediaVideo.paused) {
        el.mediaVideo.play().catch(() => {});
      } else {
        el.mediaVideo.pause();
      }
    });

    el.btnPrevTrack.addEventListener('click', () => playStep(-1));
    el.btnNextTrack.addEventListener('click', () => playStep(1));

    el.btnMute.addEventListener('click', () => {
      el.mediaVideo.muted = !el.mediaVideo.muted;
      el.btnMute.textContent = el.mediaVideo.muted ? '🔇' : '🔊';
    });

    el.btnSpeed.addEventListener('click', () => {
      state.speedIdx = (state.speedIdx + 1) % state.speeds.length;
      const spd = state.speeds[state.speedIdx];
      el.mediaVideo.playbackRate = spd;
      el.btnSpeed.textContent = `${spd}x`;
    });

    el.btnLoop.addEventListener('click', () => {
      state.loopMode = state.loopMode === 'list' ? 'single' : 'list';
      el.btnLoop.textContent = state.loopMode === 'list' ? '列表循环' : '单曲循环';
    });

    el.btnPlayerFit.addEventListener('click', () => {
      const order = ['contain', 'cover', 'fill'];
      const labels = { contain: '适应', cover: '铺满', fill: '拉伸' };
      const next = order[(order.indexOf(state.fitMode) + 1) % order.length];
      state.fitMode = next;
      el.playerViewport.classList.remove('fit-contain', 'fit-cover', 'fit-fill');
      el.playerViewport.classList.add(`fit-${next}`);
      el.btnPlayerFit.textContent = labels[next];
    });

    el.btnWallpaperMute.addEventListener('click', () => {
      state.wallpaperMuted = !state.wallpaperMuted;
      localStorage.setItem(STORAGE_KEYS.wallpaperMuted, state.wallpaperMuted ? '1' : '0');
      updateWallpaperMuteUi();
    });

    el.btnWallpaperClock.addEventListener('click', () => {
      state.showClock = !state.showClock;
      localStorage.setItem(STORAGE_KEYS.clock, state.showClock ? '1' : '0');
      if (state.playerMode === 'wallpaper') {
        el.cockpitClockHud.classList.toggle('hidden', !state.showClock);
      }
      el.btnWallpaperClock.classList.toggle('active', state.showClock);
    });
    el.btnWallpaperClock.classList.toggle('active', state.showClock);

    el.btnRetryPlay.addEventListener('click', () => {
      if (state.currentTrack) playTrack(state.currentTrack);
    });
    el.btnBackToWallpaper.addEventListener('click', () => enterWallpaperMode(state.wallpaperId));

    // Double-click player video to toggle fullscreen
    el.mediaVideo.addEventListener('dblclick', togglePlayerFullscreen);

    // Drawer tabs
    document.querySelectorAll('.drawer-tab').forEach((tab) => {
      tab.addEventListener('click', () => {
        document.querySelectorAll('.drawer-tab').forEach((t) => t.classList.remove('active'));
        document.querySelectorAll('.drawer-pane').forEach((p) => p.classList.remove('active'));
        tab.classList.add('active');
        const map = { phone: 'tabPhone', streams: 'tabStreams', wallpapers: 'tabWallpapers' };
        $(map[tab.dataset.tab]).classList.add('active');
      });
    });

    el.btnRefreshPhoneMedia.addEventListener('click', () => {
      loadPhoneMedia().then(() => showToast(`已刷新手机视频（共 ${state.phoneMedia.length} 个）`));
    });

    el.btnRefreshWallpapers.addEventListener('click', () => {
      loadPhoneWallpapers().then(() => showToast('已刷新手机与离线动态壁纸列表'));
    });

    el.wallpaperFileInput.addEventListener('change', async (e) => {
      const files = Array.from(e.target.files || []);
      if (!files.length) return;
      let firstItem = null;
      for (let i = 0; i < files.length; i++) {
        const f = files[i];
        const id = `localwp_${Date.now()}_${i}`;
        const item = {
          id,
          title: f.name,
          mimeType: f.type || 'video/mp4',
          size: f.size,
          url: URL.createObjectURL(f),
        };
        if (f.size <= 120 * 1024 * 1024) {
          await OfflineWallpaperDB.put({
            id,
            title: f.name,
            mimeType: item.mimeType,
            size: f.size,
            blob: f,
            savedAt: Date.now(),
          });
        }
        if (!firstItem) firstItem = item;
      }
      await refreshOfflineWallpapers();
      renderCustomWallpaperList();
      if (firstItem) {
        applyMediaWallpaper(firstItem, { autoCache: false });
        showToast(`已设为离线动态壁纸：${firstItem.title}`);
      }
      e.target.value = '';
    });

    el.localFileInput.addEventListener('change', (e) => {
      const files = Array.from(e.target.files || []);
      if (!files.length) return;
      const startIdx = state.localMedia.length;
      files.forEach((f, idx) => {
        state.localMedia.push({
          id: `local_${Date.now()}_${idx}`,
          title: f.name,
          url: URL.createObjectURL(f),
          size: f.size,
          sourceLabel: '车机本地',
        });
      });
      renderPhoneMediaList();
      playTrack(state.localMedia[startIdx], 'local', startIdx);
      showToast(`已导入 ${files.length} 个本地媒体文件`);
      e.target.value = '';
    });

    // Add single URL form
    el.addUrlForm.addEventListener('submit', async (e) => {
      e.preventDefault();
      const url = el.inputStreamUrl.value.trim();
      if (!url) return;
      const title = el.inputStreamTitle.value.trim() || url.split('/').pop().split('?')[0] || '自定义流媒体';
      const item = {
        id: `url_${Date.now()}`,
        title,
        url,
        isLive: /\.m3u8/i.test(url),
        sourceLabel: /\.m3u8/i.test(url) ? 'M3U8 直播' : '网络视频',
      };
      state.streams.unshift(item);
      await saveStreamsToServer();
      renderStreamList();
      playTrack(item, 'streams', 0);
      el.inputStreamTitle.value = '';
      el.inputStreamUrl.value = '';
      showToast(`已添加并开始播放：${title}`);
    });

    // M3U Batch Import Modal
    el.btnOpenM3uImport.addEventListener('click', () => el.m3uModal.classList.remove('hidden'));
    const closeM3u = () => el.m3uModal.classList.add('hidden');
    el.btnCloseM3u.addEventListener('click', closeM3u);
    el.btnCancelM3u.addEventListener('click', closeM3u);
    el.m3uFileInput.addEventListener('change', (e) => {
      const file = e.target.files && e.target.files[0];
      if (!file) return;
      const reader = new FileReader();
      reader.onload = () => {
        el.m3uTextArea.value = String(reader.result || '');
      };
      reader.readAsText(file, 'utf-8');
      e.target.value = '';
    });
    el.btnConfirmM3u.addEventListener('click', async () => {
      const parsed = parseM3uText(el.m3uTextArea.value);
      if (!parsed.length) {
        showToast('未识别到有效的 http/https 直播流链接');
        return;
      }
      state.streams = [...parsed, ...state.streams];
      await saveStreamsToServer();
      renderStreamList();
      closeM3u();
      el.m3uTextArea.value = '';
      showToast(`成功导入 ${parsed.length} 个直播源/视频`);
    });

    // Settings Modal
    el.btnSettings.addEventListener('click', () => {
      fetchStatus();
      syncConfigPills();
      el.settingsModal.classList.remove('hidden');
    });
    el.btnCloseSettings.addEventListener('click', () => {
      el.settingsModal.classList.add('hidden');
      wakeHud();
    });
    el.settingsModal.addEventListener('click', (e) => {
      if (e.target === el.settingsModal) el.settingsModal.classList.add('hidden');
    });
    el.m3uModal.addEventListener('click', (e) => {
      if (e.target === el.m3uModal) closeM3u();
    });

    el.selTransport.addEventListener('change', () => {
      const val = el.selTransport.value;
      state.transport = val;
      localStorage.setItem(STORAGE_KEYS.transport, val);
      startMirrorStream();
      showToast(val === 'ws' ? '已切换至 WebSocket 低延迟模式' : '已切换至 MJPEG 兼容模式');
    });
    el.selResolution.addEventListener('change', () => {
      pushConfigToPhone({ maxSide: parseInt(el.selResolution.value, 10) });
    });
    el.selFps.addEventListener('change', () => {
      pushConfigToPhone({ fps: parseInt(el.selFps.value, 10) });
    });
    el.selQuality.addEventListener('change', () => {
      pushConfigToPhone({ quality: parseInt(el.selQuality.value, 10) });
    });
    el.selWidthPreset.addEventListener('change', () => {
      state.widthMode = el.selWidthPreset.value;
      localStorage.setItem(STORAGE_KEYS.widthMode, state.widthMode);
      updateMirrorWidth();
    });
    el.selAutoWallpaper.addEventListener('change', () => {
      state.autoWallpaperOnStop = el.selAutoWallpaper.value === '1';
      localStorage.setItem(STORAGE_KEYS.autoWallpaperOnStop, el.selAutoWallpaper.value);
      showToast(state.autoWallpaperOnStop ? '镜像停播/断开时将自动保留影音/壁纸界面' : '镜像停播/断开时将保持双栏界面');
    });
    if (el.selDlnaKeepOnStop) {
      el.selDlnaKeepOnStop.addEventListener('change', () => {
        state.dlnaKeepOnStop = el.selDlnaKeepOnStop.value === '1';
        localStorage.setItem(STORAGE_KEYS.dlnaKeepOnStop, el.selDlnaKeepOnStop.value);
        showToast(state.dlnaKeepOnStop ? '手机断联/退出直推时车机将继续播放当前视频' : '视频直推将跟随手机视频软件停止');
      });
    }
    el.selDisconnectMode.addEventListener('change', () => {
      const val = el.selDisconnectMode.value;
      state.disconnectMode = val;
      state.disconnectDismissed = false;
      localStorage.setItem(STORAGE_KEYS.disconnectMode, val);
      applyDisconnectPromptUi();
      const map = { auto: '自动隐藏（4秒后消失）', mini: '常驻左下角胶囊', hidden: '完全不显示', card: '左侧完整卡片' };
      showToast(`连接断开提示已设为：${map[val] || val}`);
    });

    window.addEventListener('resize', () => {
      updateMirrorWidth();
      layoutMirrorCanvas();
      resizeWallpaperCanvas();
      scheduleViewportHint(false);
    });

    if (typeof ResizeObserver === 'function') {
      const ro = new ResizeObserver(() => {
        layoutMirrorCanvas();
        resizeWallpaperCanvas();
        scheduleViewportHint(false);
      });
      ro.observe(el.mirrorViewport);
      ro.observe(el.playerViewport);
    }

    // Keyboard shortcuts (helpful for car remote / desktop preview)
    window.addEventListener('keydown', (e) => {
      if (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA') return;
      if (e.key === 'f' || e.key === 'F') togglePageFullscreen();
      if (e.key === '0') setLayoutMode('home');
      if (e.key === '1') setLayoutMode('split');
      if (e.key === '2') setLayoutMode('mirror-only');
      if (e.key === '3') setLayoutMode('player-only');
      if (e.key === ' ' && state.playerMode === 'video') {
        e.preventDefault();
        el.mediaVideo.paused ? el.mediaVideo.play() : el.mediaVideo.pause();
      }
    });
  }

  // ==================== Boot ====================
  async function init() {
    if ('serviceWorker' in navigator && (location.protocol === 'https:' || location.hostname === 'localhost' || location.hostname === '127.0.0.1')) {
      navigator.serviceWorker.register('/sw.js').catch(() => {});
    }

    applyTheme(state.theme);
    setLayoutMode('home');
    applyMirrorCanvasTransform();
    setupSplitResizer();
    setupMirrorReverseTouch();
    setupVideoEvents();
    bindEvents();
    updateTouchControlUi();
    syncConfigPills();

    updateClockHud();
    setInterval(updateClockHud, 1000);
    resizeWallpaperCanvas();

    await loadPhoneWallpapers();
    if (state.wallpaperMediaId) {
      const merged = getMergedCustomWallpapers();
      const savedWp = merged.find((w) => w.id === state.wallpaperMediaId);
      if (savedWp) {
        await applyMediaWallpaper(savedWp, { autoCache: false });
      } else {
        enterWallpaperMode(state.wallpaperId);
      }
    } else {
      enterWallpaperMode(state.wallpaperId);
    }
    requestAnimationFrame(drawWallpaperLoop);

    updateMirrorWidth();
    fetchStatus();
    loadPhoneMedia();
    loadStreamsFromServer();
    loadCarLinkApps();
    startMirrorStream();
    wakeHud();
  }

  document.addEventListener('DOMContentLoaded', init);
})();
