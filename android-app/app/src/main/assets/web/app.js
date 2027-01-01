/* =========================================================================
   极屏投屏 Live · Automotive HMI Cockpit Controller (v2.4.0)
   - Auto-Fullscreen on open (immediate attempt + seamless first-touch capture)
   - Sole Unified Master Control: Left Vertical Rail <-> Bottom-Left Floating Orb
   - Oversized Car Touch Targets + Configurable UI Scale (100% / 115% / 130%)
   - Pure Wallpaper Mode (Zero Playback Controls; Click Screen -> Right Panel)
   - Time-based Auto Brightness + Dark Dimming Mask + Adjustable Clock Size
   - Auto-Hiding Mirror HUD + Secondary Menu + Single-App Background Visibility Notice
   ========================================================================= */

(() => {
  'use strict';

  const STORAGE_KEYS = {
    theme: 'carlive_theme',
    uiScale: 'carlive_ui_scale',
    autoFullscreen: 'carlive_auto_fullscreen',
    mirrorWidth: 'carlive_mirror_width',
    widthMode: 'carlive_width_mode',
    transport: 'carlive_transport',
    streams: 'carlive_streams_v1',
    wallpaper: 'carlive_wallpaper',
    wallpaperMediaId: 'carlive_wallpaper_media_id',
    clock: 'carlive_clock',
    clockDate: 'carlive_clock_date',
    clockScale: 'carlive_clock_scale',
    wpBrightnessMode: 'carlive_wp_brightness_mode',
    wpBrightness: 'carlive_wp_brightness',
    wpMaskOpacity: 'carlive_wp_mask_opacity',
    wpAutoTheme: 'carlive_wp_auto_theme',
    mirrorHudTimeout: 'carlive_mirror_hud_timeout',
    volume: 'carlive_volume',
    autoWallpaperOnStop: 'carlive_auto_wp_on_stop',
    disconnectMode: 'carlive_disconnect_mode_v2',
    dlnaKeepOnStop: 'carlive_dlna_keep_on_stop',
    lastDlnaVideo: 'carlive_last_dlna_video_v1',
    dlnaSaved: 'carlive_dlna_saved_v1',
    knownPhones: 'carlive_known_phones_v1',
    carLinkMode: 'carlive_carlink_launch_mode',
    homePlayerHidden: 'carlive_home_player_hidden',
    homeModulesHidden: 'carlive_home_modules_hidden',
    homeThreeSlots: 'carlive_home_three_slots',
    homePlayerPct: 'carlive_home_player_pct',
    slot1Pct: 'carlive_slot1_pct',
    slotModes: 'carlive_slot_modes_v1',
    slotWidgets: 'carlive_slot_widgets_v1',
    slotOrientations: 'carlive_slot_orientations_v1',
  };

  // ==================== IndexedDB Offline Wallpaper Vault ====================
  const OfflineWallpaperDB = (() => {
    const DB_NAME = 'carlive_offline_db';
    const STORE = 'wallpapers';
    let dbPromise = null;

    function open() {
      if (dbPromise) return dbPromise;
      dbPromise = new Promise((resolve, reject) => {
        if (!window.indexedDB) { reject(new Error('IndexedDB unavailable')); return; }
        const req = indexedDB.open(DB_NAME, 1);
        req.onupgradeneeded = () => {
          const db = req.result;
          if (!db.objectStoreNames.contains(STORE)) db.createObjectStore(STORE, { keyPath: 'id' });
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
          const req = db.transaction(STORE, 'readonly').objectStore(STORE).getAll();
          req.onsuccess = () => resolve(req.result || []);
          req.onerror = () => resolve([]);
        });
      } catch (_) { return []; }
    }

    async function get(id) {
      try {
        const db = await open();
        return await new Promise((resolve) => {
          const req = db.transaction(STORE, 'readonly').objectStore(STORE).get(id);
          req.onsuccess = () => resolve(req.result || null);
          req.onerror = () => resolve(null);
        });
      } catch (_) { return null; }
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
      } catch (_) { return false; }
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
      } catch (_) { return false; }
    }

    return { getAll, get, put, remove };
  })();

  // ==================== DOM References ====================
  const $ = (id) => document.getElementById(id);

  const el = {
    autoFsHint: $('autoFsHint'),

    // Sole Master Control: Left Rail <-> Bottom-Left Orb
    cockpitOrb: $('cockpitOrb'),
    orbStatusDot: $('orbStatusDot'),
    cockpitRail: $('cockpitRail'),
    railClock: $('railClock'),
    railStatusDot: $('railStatusDot'),
    railStatusLabel: $('railStatusLabel'),
    btnRailCarLink: $('btnRailCarLink'),
    btnRailTheme: $('btnRailTheme'),
    railThemeIcon: $('railThemeIcon'),
    btnRailSettings: $('btnRailSettings'),
    btnRailFullscreen: $('btnRailFullscreen'),
    railFsIcon: $('railFsIcon'),
    btnRailShrink: $('btnRailShrink'),

    cockpitStage: $('cockpitStage'),

    // Mirror Module
    mirrorPanel: $('mirrorPanel'),
    mirrorRevealTop: $('mirrorRevealTop'),
    mirrorRevealBottom: $('mirrorRevealBottom'),
    mirrorBgPausedBanner: $('mirrorBgPausedBanner'),
    mirrorDragBar: $('mirrorDragBar'),
    mirrorStatusDot: $('mirrorStatusDot'),
    mirrorStatusText: $('mirrorStatusText'),
    mirrorMetrics: $('mirrorMetrics'),
    btnMirrorPickApp: $('btnMirrorPickApp'),
    btnMirrorFloatTop: $('btnMirrorFloatTop'),
    btnMirrorMore: $('btnMirrorMore'),
    btnMirrorFullscreenTop: $('btnMirrorFullscreenTop'),
    mirrorMoreMenu: $('mirrorMoreMenu'),
    btnCloseMirrorMore: $('btnCloseMirrorMore'),
    btnMoreFitContain: $('btnMoreFitContain'),
    btnMoreFitCover: $('btnMoreFitCover'),
    btnMoreAutoWidth: $('btnMoreAutoWidth'),
    btnMoreEdgeSplit: $('btnMoreEdgeSplit'),
    btnMoreFloat: $('btnMoreFloat'),
    mirrorFloatLabel: $('mirrorFloatLabel'),
    btnMoreRotate: $('btnMoreRotate'),
    mirrorRotateLabel: $('mirrorRotateLabel'),
    btnMoreFreeze: $('btnMoreFreeze'),
    mirrorFreezeLabel: $('mirrorFreezeLabel'),
    btnMoreOpenSettings: $('btnMoreOpenSettings'),
    mirrorCornerResizer: $('mirrorCornerResizer'),

    mirrorViewport: $('mirrorViewport'),
    mirrorCanvas: $('mirrorCanvas'),
    mirrorMjpeg: $('mirrorMjpeg'),
    touchRippleLayer: $('touchRippleLayer'),
    btnNavBack: $('btnNavBack'),
    btnNavHome: $('btnNavHome'),
    btnNavRecents: $('btnNavRecents'),
    btnCarLinkApps: $('btnCarLinkApps'),
    btnToggleTouch: $('btnToggleTouch'),
    touchBtnLabel: $('touchBtnLabel'),
    mirrorStandby: $('mirrorStandby'),
    standbyStateLabel: $('standbyStateLabel'),
    standbyDeviceName: $('standbyDeviceName'),
    standbyProtocol: $('standbyProtocol'),
    btnStandbyPickBgApp: $('btnStandbyPickBgApp'),
    btnReconnectMirror: $('btnReconnectMirror'),
    btnPureWallpaperMode: $('btnPureWallpaperMode'),
    btnHideStandby: $('btnHideStandby'),

    splitResizer: $('splitResizer'),

    // Modular Homepage Controls & Multi-App Dock
    homeTopBar: $('homeTopBar'),
    homeSlotStatusPill: $('homeSlotStatusPill'),
    btnHomeScreenOff: $('btnHomeScreenOff'),
    homeScreenOffLabel: $('homeScreenOffLabel'),
    btnToggleHomePlayer: $('btnToggleHomePlayer'),
    homePlayerToggleLabel: $('homePlayerToggleLabel'),
    btnToggleHomeModules: $('btnToggleHomeModules'),
    homeModulesToggleLabel: $('homeModulesToggleLabel'),
    btnToggleThirdSlot: $('btnToggleThirdSlot'),
    homeThirdSlotLabel: $('homeThirdSlotLabel'),
    btnHomeAddApps: $('btnHomeAddApps'),
    btnHomeOpenVideo: $('btnHomeOpenVideo'),
    btnPlayerCornerHide: $('btnPlayerCornerHide'),
    btnPlayerCornerRestoreModules: $('btnPlayerCornerRestoreModules'),
    homeVerticalResizer: $('homeVerticalResizer'),
    homeModulesResizer: $('homeModulesResizer'),
    homeModulesDock: $('homeModulesDock'),

    // Stage: Pure Wallpaper vs Dedicated Video
    playerPanel: $('playerPanel'),
    playerViewport: $('playerViewport'),
    wallpaperCanvas: $('wallpaperCanvas'),
    wallpaperVideo: $('wallpaperVideo'),
    wallpaperImage: $('wallpaperImage'),
    wallpaperEdgeFade: $('wallpaperEdgeFade'),
    wallpaperDimMask: $('wallpaperDimMask'),
    cockpitClockHud: $('cockpitClockHud'),
    hudClockTime: $('hudClockTime'),
    hudClockMeta: $('hudClockMeta'),
    hudClockDate: $('hudClockDate'),

    mediaVideo: $('mediaVideo'),
    videoEmptyState: $('videoEmptyState'),
    btnEmptyOpenSavedDlna: $('btnEmptyOpenSavedDlna'),
    btnEmptyOpenPhone: $('btnEmptyOpenPhone'),
    btnEmptyOpenStreams: $('btnEmptyOpenStreams'),
    localFileInputEmpty: $('localFileInputEmpty'),
    playerLoader: $('playerLoader'),
    playerErrorOverlay: $('playerErrorOverlay'),
    playerErrorTitle: $('playerErrorTitle'),
    playerErrorMsg: $('playerErrorMsg'),
    btnRetryPlay: $('btnRetryPlay'),
    btnErrorCloseVideo: $('btnErrorCloseVideo'),

    // Video-Only HUD, Right-Side DLNA Switcher & Drawer
    videoHudTop: $('videoHudTop'),
    videoHudBottom: $('videoHudBottom'),
    nowPlayingPill: $('nowPlayingPill'),
    playerSourceBadge: $('playerSourceBadge'),
    playerTitle: $('playerTitle'),
    btnSaveDlnaStream: $('btnSaveDlnaStream'),
    btnToggleDrawer: $('btnToggleDrawer'),
    btnStopVideo: $('btnStopVideo'),
    dlnaRightSwitcher: $('dlnaRightSwitcher'),
    btnToggleDlnaQuick: $('btnToggleDlnaQuick'),
    dlnaQuickCount: $('dlnaQuickCount'),
    dlnaQuickPanel: $('dlnaQuickPanel'),
    btnQuickSaveDlna: $('btnQuickSaveDlna'),
    dlnaQuickList: $('dlnaQuickList'),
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
    btnPlayerFullscreen: $('btnPlayerFullscreen'),
    playerFsLabel: $('playerFsLabel'),

    playlistDrawer: $('playlistDrawer'),
    btnCloseDrawer: $('btnCloseDrawer'),
    btnRefreshPhoneMedia: $('btnRefreshPhoneMedia'),
    localFileInput: $('localFileInput'),
    phoneMediaList: $('phoneMediaList'),
    btnSaveCurrentInDrawer: $('btnSaveCurrentInDrawer'),
    dlnaSavedList: $('dlnaSavedList'),
    addUrlForm: $('addUrlForm'),
    inputStreamTitle: $('inputStreamTitle'),
    inputStreamUrl: $('inputStreamUrl'),
    btnOpenM3uImport: $('btnOpenM3uImport'),
    streamList: $('streamList'),

    // Right-Side Wallpaper Control Panel (Zero Playback Controls!)
    wallpaperRightPanel: $('wallpaperRightPanel'),
    btnCloseWpPanel: $('btnCloseWpPanel'),
    btnWpModeAuto: $('btnWpModeAuto'),
    btnWpModeManual: $('btnWpModeManual'),
    wpBrightnessSummary: $('wpBrightnessSummary'),
    wpBrightnessSlider: $('wpBrightnessSlider'),
    wpBrightnessVal: $('wpBrightnessVal'),
    wpMaskSlider: $('wpMaskSlider'),
    wpMaskVal: $('wpMaskVal'),
    btnWpThemeToggle: $('btnWpThemeToggle'),
    btnWpAutoTheme: $('btnWpAutoTheme'),
    btnWpToggleClock: $('btnWpToggleClock'),
    btnWpToggleDate: $('btnWpToggleDate'),
    wpClockSizeSlider: $('wpClockSizeSlider'),
    wpClockSizeVal: $('wpClockSizeVal'),
    btnRefreshWallpapers: $('btnRefreshWallpapers'),
    wallpaperFileInput: $('wallpaperFileInput'),
    btnPickPhoneVideoAsWp: $('btnPickPhoneVideoAsWp'),
    phoneVideoWpPicker: $('phoneVideoWpPicker'),
    phoneVideoWpList: $('phoneVideoWpList'),
    customWallpaperList: $('customWallpaperList'),
    wallpaperGrid: $('wallpaperGrid'),

    // CarLink, Background VirtualDisplay & Phone Music Modal
    carLinkModal: $('carLinkModal'),
    carLinkTouchBadge: $('carLinkTouchBadge'),
    bgVdStatusChip: $('bgVdStatusChip'),
    btnCarLinkModeBg: $('btnCarLinkModeBg'),
    btnCarLinkModeFg: $('btnCarLinkModeFg'),
    btnStopBgVd: $('btnStopBgVd'),
    btnCarLinkTabCurated: $('btnCarLinkTabCurated'),
    btnCarLinkTabAll: $('btnCarLinkTabAll'),
    inputAppSearch: $('inputAppSearch'),
    carLinkAppGrid: $('carLinkAppGrid'),
    btnRefreshCarLink: $('btnRefreshCarLink'),
    btnCloseCarLink: $('btnCloseCarLink'),
    btnPhoneMusicPrev: $('btnPhoneMusicPrev'),
    btnPhoneMusicPlay: $('btnPhoneMusicPlay'),
    btnPhoneMusicNext: $('btnPhoneMusicNext'),
    btnPhoneMusicMute: $('btnPhoneMusicMute'),

    // Save & Name DLNA Modal
    saveDlnaModal: $('saveDlnaModal'),
    saveDlnaTitle: $('saveDlnaTitle'),
    btnCloseSaveDlna: $('btnCloseSaveDlna'),
    saveDlnaForm: $('saveDlnaForm'),
    inputSaveDlnaName: $('inputSaveDlnaName'),
    saveDlnaUrlPreview: $('saveDlnaUrlPreview'),
    btnCancelSaveDlna: $('btnCancelSaveDlna'),
    btnConfirmSaveDlna: $('btnConfirmSaveDlna'),

    // Security PIN Lock Modal
    pinLockModal: $('pinLockModal'),
    pinLockSub: $('pinLockSub'),
    pinDotsRow: $('pinDotsRow'),
    pinErrorText: $('pinErrorText'),
    pinNumpad: $('pinNumpad'),
    btnPinClear: $('btnPinClear'),
    btnPinBackspace: $('btnPinBackspace'),

    // Settings, M3U & Manual Phone Switch Modals
    settingsModal: $('settingsModal'),
    btnCloseSettings: $('btnCloseSettings'),
    btnOpenPhoneSwitchFromSettings: $('btnOpenPhoneSwitchFromSettings'),
    lanAddressesBox: $('lanAddressesBox'),
    selAutoFullscreen: $('selAutoFullscreen'),
    selUiScale: $('selUiScale'),
    selResolution: $('selResolution'),
    selFps: $('selFps'),
    selQuality: $('selQuality'),
    selCustomDpi: $('selCustomDpi'),
    rangeHomePlayerPct: $('rangeHomePlayerPct'),
    valHomePlayerPct: $('valHomePlayerPct'),
    rangeSlotSplitPct: $('rangeSlotSplitPct'),
    valSlotSplitPct: $('valSlotSplitPct'),
    selTransport: $('selTransport'),
    selMirrorHudTimeout: $('selMirrorHudTimeout'),
    selWpBrightnessMode: $('selWpBrightnessMode'),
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

    miniDisconnectPill: $('miniDisconnectPill'),
    miniDisconnectDot: $('miniDisconnectDot'),
    miniDisconnectText: $('miniDisconnectText'),
    btnMiniRestoreSplit: $('btnMiniRestoreSplit'),
    btnMiniReconnect: $('btnMiniReconnect'),
    btnMiniDismiss: $('btnMiniDismiss'),

    toast: $('toast'),
  };

  // ==================== App State ====================
  const clamp = (v, min, max) => Math.max(min, Math.min(max, v));

  const state = {
    theme: localStorage.getItem(STORAGE_KEYS.theme) || 'dark',
    uiScale: (() => {
      const saved = parseFloat(localStorage.getItem(STORAGE_KEYS.uiScale) || '1');
      return [1, 1.15, 1.3].includes(saved) ? saved : 1;
    })(),
    autoFullscreen: localStorage.getItem(STORAGE_KEYS.autoFullscreen) !== '0',
    userExitedFullscreen: false,
    autoFsHintTimer: null,

    // 5 Clean Views controlled SOLELY by Left Rail <-> Bottom-Left Orb
    layoutMode: 'home', // 'home' | 'split' | 'mirror-only' | 'video-only' | 'wallpaper-only'
    prevLayoutBeforeFull: 'home',
    prevLayoutBeforeStop: 'home',
    homePlayerHidden: localStorage.getItem(STORAGE_KEYS.homePlayerHidden) === '1',
    homeModulesHidden: localStorage.getItem(STORAGE_KEYS.homeModulesHidden) === '1',
    homeThreeSlots: localStorage.getItem(STORAGE_KEYS.homeThreeSlots) === '1',
    homePlayerPct: clamp(parseInt(localStorage.getItem(STORAGE_KEYS.homePlayerPct) || '45', 10) || 45, 20, 72),
    slot1Pct: clamp(parseInt(localStorage.getItem(STORAGE_KEYS.slot1Pct) || '50', 10) || 50, 25, 75),
    slotModes: (() => {
      try { return { 1: 'apps', 2: 'apps', 3: 'apps', ...JSON.parse(localStorage.getItem(STORAGE_KEYS.slotModes) || '{}') }; }
      catch (_) { return { 1: 'apps', 2: 'apps', 3: 'apps' }; }
    })(),
    slotWidgets: (() => {
      try { return { 1: 'music', 2: 'controls', 3: 'clock', ...JSON.parse(localStorage.getItem(STORAGE_KEYS.slotWidgets) || '{}') }; }
      catch (_) { return { 1: 'music', 2: 'controls', 3: 'clock' }; }
    })(),
    // Default portrait for Modules 2/3/4 so 2-column homepage cards NEVER auto-rotate apps into landscape!
    slotOrientations: (() => {
      try { return { 1: 'portrait', 2: 'portrait', 3: 'portrait', ...JSON.parse(localStorage.getItem(STORAGE_KEYS.slotOrientations) || '{}') }; }
      catch (_) { return { 1: 'portrait', 2: 'portrait', 3: 'portrait' }; }
    })(),
    zoomedSlotId: -1, // 1..3 when a secondary homepage module is zoomed fullscreen
    selectedTargetSlot: 0, // target slot when picking an app in modal
    carLinkTab: 'curated', // 'curated' | 'all'
    appSearchQuery: '',
    installedApps: [],
    installedAppsLoaded: false,
    slotStreams: {
      1: { active: false, width: 0, height: 0, decoding: false, pendingBlob: null, lastVpW: 0, lastVpH: 0, vpTimer: null },
      2: { active: false, width: 0, height: 0, decoding: false, pendingBlob: null, lastVpW: 0, lastVpH: 0, vpTimer: null },
      3: { active: false, width: 0, height: 0, decoding: false, pendingBlob: null, lastVpW: 0, lastVpH: 0, vpTimer: null },
    },
    widthMode: localStorage.getItem(STORAGE_KEYS.widthMode) || 'auto',
    customWidthPx: parseInt(localStorage.getItem(STORAGE_KEYS.mirrorWidth) || '390', 10),

    // Master Rail <-> Bottom-Left Orb State
    railExpanded: true,
    railAutoShrinkTimer: null,
    orbIdleTimer: null,

    // Active Phone Host (Manual Switch Only)
    activeHost: location.host,
    knownPhones: (() => {
      try {
        const parsed = JSON.parse(localStorage.getItem(STORAGE_KEYS.knownPhones) || '[]');
        return Array.isArray(parsed) ? parsed : [];
      } catch (_) { return []; }
    })(),
    lanScanRunning: false,

    // Mirror & Background VirtualDisplay State
    authToken: sessionStorage.getItem('carlive_auth_token') || '',
    authRequired: false,
    pinBuffer: '',
    pinSubmitting: false,

    transport: localStorage.getItem(STORAGE_KEYS.transport) || 'ws',
    ws: null,
    wsReconnectTimer: null,
    mirrorConnected: false,
    mirrorActive: false,
    mirrorMode: 'screen_mirror', // 'screen_mirror' | 'bg_virtual'
    bgVirtualDisplay: { active: false, activeCount: 0, displayId: -1, activePackage: '', activeAppName: '', slots: [] },
    carLinkLaunchMode: localStorage.getItem(STORAGE_KEYS.carLinkMode) || 'bg',
    capturedContentVisible: true,
    mirrorFrozen: false,
    mirrorFloating: false,
    floatRect: { x: 140, y: 26, w: 420, h: 720 },
    mirrorHudVisible: true,
    mirrorHudTimer: null,
    mirrorHudTimeout: (() => {
      const saved = parseInt(localStorage.getItem(STORAGE_KEYS.mirrorHudTimeout) || '4000', 10);
      return Number.isFinite(saved) && saved >= 0 ? saved : 4000;
    })(),
    mirrorDragging: false,

    touchServiceEnabled: false,
    touchInteractive: true,
    carLinkApps: [],
    mirrorFit: 'contain',
    mirrorRotation: 0,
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
    config: { maxSide: 0, fps: 30, quality: 85, customDpi: 0 },
    viewportReportTimer: null,
    lastReportedVpW: 0,
    lastReportedVpH: 0,

    // Video vs Wallpaper Stage State
    playerMode: 'wallpaper', // 'wallpaper' | 'video'
    currentTrack: null,
    currentListType: 'phone',
    currentIndex: -1,
    phoneMedia: [],
    localMedia: [],
    streams: [],
    hls: null,
    loopMode: 'list',
    fitMode: 'contain',
    speedIdx: 1,
    speeds: [0.75, 1.0, 1.25, 1.5, 2.0],
    isSeeking: false,
    videoHudVisible: true,
    videoHudTimer: null,

    // DLNA Direct-First Continuity & Saved Named Streams State
    dlnaSaved: (() => {
      try {
        const parsed = JSON.parse(localStorage.getItem(STORAGE_KEYS.dlnaSaved) || '[]');
        return Array.isArray(parsed) ? parsed : [];
      } catch (_) { return []; }
    })(),
    editingDlnaId: null,
    pendingSaveDlnaUrl: '',
    pendingSaveDlnaIsHls: false,
    pendingSaveDlnaTag: 'DLNA 收藏',
    dlnaActive: false,
    dlnaSessionId: 0,
    dlnaAutoMuted: false,
    dlnaLastSyncAt: 0,
    dlnaPlaybackSource: 'direct',
    dlnaNativeHlsTried: false,
    dlnaHlsFallbackTried: false,
    dlnaRelayTried: false,
    dlnaDirectMidRetryTried: false,
    dlnaSavedTime: 0,
    dlnaKeepOnStop: localStorage.getItem(STORAGE_KEYS.dlnaKeepOnStop) !== '0',

    // Wallpaper, Brightness, Dimming Mask & Clock Size State (Zero Playback Controls!)
    wallpaperId: localStorage.getItem(STORAGE_KEYS.wallpaper) || 'aurora',
    wallpaperMediaId: localStorage.getItem(STORAGE_KEYS.wallpaperMediaId) || '',
    wallpaperMediaKind: '', // '' | 'image' | 'video'
    activeWallpaperBlobUrl: null,
    phoneWallpapers: [],
    offlineWallpapers: [],
    wpPanelOpen: false,
    wpPanelTimer: null,

    showClock: localStorage.getItem(STORAGE_KEYS.clock) !== '0',
    showClockDate: localStorage.getItem(STORAGE_KEYS.clockDate) !== '0',
    clockScale: clamp(parseInt(localStorage.getItem(STORAGE_KEYS.clockScale) || '100', 10) || 100, 50, 180),
    wpBrightnessMode: localStorage.getItem(STORAGE_KEYS.wpBrightnessMode) || 'auto',
    wpBrightness: clamp(parseInt(localStorage.getItem(STORAGE_KEYS.wpBrightness) || '100', 10) || 100, 30, 120),
    wpMaskOpacity: clamp(parseInt(localStorage.getItem(STORAGE_KEYS.wpMaskOpacity) || '0', 10) || 0, 0, 85),
    wpAutoTheme: localStorage.getItem(STORAGE_KEYS.wpAutoTheme) === '1',
    ambientLux: null,

    // Offline & Disconnect Prompt State
    autoWallpaperOnStop: localStorage.getItem(STORAGE_KEYS.autoWallpaperOnStop) !== '0',
    disconnectMode: localStorage.getItem(STORAGE_KEYS.disconnectMode) || 'auto',
    disconnectDismissed: false,
    disconnectAutoHideTimer: null,
    autoCollapsedByStop: false,
    hadLiveFrame: false,
    lastDisconnectReason: '等待连接手机…',
    lastDisconnectOffline: false,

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

  // ==================== Global Automotive UI Scale ====================
  function applyUiScale(scale) {
    const val = [1, 1.15, 1.3].includes(Number(scale)) ? Number(scale) : 1;
    state.uiScale = val;
    localStorage.setItem(STORAGE_KEYS.uiScale, String(val));
    document.documentElement.style.setProperty('--ui-scale', String(val));
    setSelectValue(el.selUiScale, String(val));
    requestAnimationFrame(() => {
      layoutMirrorCanvas();
      resizeWallpaperCanvas();
    });
  }

  // ==================== Auto-Fullscreen Engine (Immediate + Seamless First-Touch) ====================
  function isNativeFullscreen() {
    return !!(
      document.fullscreenElement ||
      document.webkitFullscreenElement ||
      document.msFullscreenElement
    );
  }

  function hideAutoFsHint() {
    clearTimeout(state.autoFsHintTimer);
    if (el.autoFsHint) el.autoFsHint.classList.add('hidden');
  }

  function showAutoFsHint() {
    if (!el.autoFsHint || isNativeFullscreen() || !state.autoFullscreen || state.userExitedFullscreen) return;
    el.autoFsHint.classList.remove('hidden');
    clearTimeout(state.autoFsHintTimer);
    state.autoFsHintTimer = setTimeout(() => el.autoFsHint.classList.add('hidden'), 5500);
  }

  async function requestNativeFullscreen(silent = false) {
    const target = document.documentElement;
    try {
      if (target.requestFullscreen) {
        await target.requestFullscreen();
      } else if (target.webkitRequestFullscreen) {
        target.webkitRequestFullscreen();
      } else if (!silent) {
        showToast('已切换沉浸视图（当前车机浏览器不支持系统全屏 API）');
      }
      hideAutoFsHint();
      syncFullscreenButtons();
      return isNativeFullscreen();
    } catch (_) {
      if (!silent) showToast('请轻点屏幕任意处进入全屏');
      syncFullscreenButtons();
      return false;
    }
  }

  async function exitNativeFullscreen() {
    state.userExitedFullscreen = true;
    hideAutoFsHint();
    try {
      if (document.exitFullscreen) await document.exitFullscreen();
      else if (document.webkitExitFullscreen) document.webkitExitFullscreen();
    } catch (_) {}
    syncFullscreenButtons();
  }

  async function togglePageFullscreen() {
    if (isNativeFullscreen()) {
      await exitNativeFullscreen();
    } else {
      state.userExitedFullscreen = false;
      await requestNativeFullscreen(false);
    }
  }

  function armFirstTouchAutoFullscreen() {
    if (!state.autoFullscreen || state.userExitedFullscreen || isNativeFullscreen()) return;
    const onFirstGesture = () => {
      if (!state.autoFullscreen || state.userExitedFullscreen || isNativeFullscreen()) {
        cleanup();
        return;
      }
      requestNativeFullscreen(true).finally(() => {
        if (isNativeFullscreen()) cleanup();
      });
    };
    const cleanup = () => {
      window.removeEventListener('pointerdown', onFirstGesture, true);
      window.removeEventListener('touchstart', onFirstGesture, true);
      window.removeEventListener('click', onFirstGesture, true);
      window.removeEventListener('keydown', onFirstGesture, true);
      hideAutoFsHint();
    };
    window.addEventListener('pointerdown', onFirstGesture, true);
    window.addEventListener('touchstart', onFirstGesture, true);
    window.addEventListener('click', onFirstGesture, true);
    window.addEventListener('keydown', onFirstGesture, true);
    showAutoFsHint();
  }

  async function initAutoFullscreen() {
    if (!state.autoFullscreen || isNativeFullscreen()) return;
    const entered = await requestNativeFullscreen(true);
    if (!entered) {
      armFirstTouchAutoFullscreen();
    }
  }

  function syncFullscreenButtons() {
    const fs = isNativeFullscreen();
    if (fs) hideAutoFsHint();
    if (el.railFsIcon) el.railFsIcon.textContent = fs ? '⤢' : '⛶';
    if (el.btnRailFullscreen) el.btnRailFullscreen.title = fs ? '退出整页全屏' : '进入整页全屏';
    if (el.playerFsLabel) {
      el.playerFsLabel.textContent = state.layoutMode === 'video-only' ? '退出全屏' : '视频全屏';
    }
    if (el.btnMirrorFullscreenTop) {
      el.btnMirrorFullscreenTop.classList.toggle('active', state.layoutMode === 'mirror-only');
    }
  }

  // ==================== SOLE MASTER CONTROL: Left Vertical Rail <-> Bottom-Left Floating Orb ====================
  function wakeOrbIdle() {
    el.cockpitOrb.classList.remove('orb-idle');
    clearTimeout(state.orbIdleTimer);
    state.orbIdleTimer = setTimeout(() => {
      if (!state.railExpanded) {
        el.cockpitOrb.classList.add('orb-idle');
      }
    }, 3200);
  }

  function expandMasterRail(autoShrink = true) {
    state.railExpanded = true;
    clearTimeout(state.orbIdleTimer);
    el.cockpitRail.classList.add('open');
    el.cockpitOrb.classList.add('hidden-by-rail');
    el.cockpitOrb.classList.remove('orb-idle');
    if (autoShrink) {
      resetRailShrinkTimer();
    } else {
      clearTimeout(state.railAutoShrinkTimer);
    }
  }

  function shrinkMasterRailToOrb() {
    state.railExpanded = false;
    clearTimeout(state.railAutoShrinkTimer);
    el.cockpitRail.classList.remove('open');
    el.cockpitOrb.classList.remove('hidden-by-rail');
    wakeOrbIdle();
  }

  function resetRailShrinkTimer() {
    clearTimeout(state.railAutoShrinkTimer);
    if (!state.railExpanded) return;
    state.railAutoShrinkTimer = setTimeout(() => {
      if (state.railExpanded) shrinkMasterRailToOrb();
    }, 5200);
  }

  // ==================== Manual Phone Host Helpers ====================
  function normalizePhoneHost(raw) {
    let s = String(raw || '').trim().replace(/^https?:\/\//i, '').replace(/\/.*$/, '').trim();
    if (!s) return '';
    if (!s.includes(':')) s = `${s}:${location.port || '8080'}`;
    return s;
  }

  function apiUrl(path) {
    if (!path) return '';
    if (/^https?:\/\//i.test(path) || path.startsWith('blob:')) return path;
    const clean = path.startsWith('/') ? path : `/${path}`;
    if (!state.activeHost || state.activeHost === location.host) return clean;
    return `http://${state.activeHost}${clean}`;
  }

  function buildWsUrl() {
    const proto = state.activeHost === location.host && location.protocol === 'https:' ? 'wss:' : 'ws:';
    const tokenQ = state.authToken ? `?token=${encodeURIComponent(state.authToken)}` : '';
    return `${proto}//${state.activeHost || location.host}/ws/screen${tokenQ}`;
  }

  async function authFetch(url, options = {}) {
    const headers = new Headers(options.headers || {});
    if (state.authToken) headers.set('X-Cast-Token', state.authToken);
    const resp = await fetch(url, { ...options, headers, credentials: 'same-origin' });
    if (resp.status === 401) {
      showPinLockModal('会话已过期或需要验证，请输入手机端 6 位连接码');
    }
    return resp;
  }

  // ==================== Security PIN Pairing Controller ====================
  function renderPinBoxes() {
    if (!el.pinDotsRow) return;
    const boxes = el.pinDotsRow.querySelectorAll('.pin-box');
    boxes.forEach((box, idx) => {
      const ch = state.pinBuffer[idx] || '';
      box.textContent = ch ? '●' : '';
      box.classList.toggle('filled', !!ch);
    });
  }

  function showPinLockModal(subText = null) {
    state.authRequired = true;
    state.pinBuffer = '';
    renderPinBoxes();
    if (subText && el.pinLockSub) el.pinLockSub.textContent = subText;
    el.pinLockModal.classList.remove('hidden');
  }

  function hidePinLockModal() {
    state.authRequired = false;
    state.pinBuffer = '';
    renderPinBoxes();
    el.pinErrorText.classList.add('hidden');
    el.pinLockModal.classList.add('hidden');
  }

  async function submitPinPairing(pinCode, silentError = false) {
    if (state.pinSubmitting) return false;
    const clean = String(pinCode || '').trim();
    if (clean.length !== 6) return false;
    state.pinSubmitting = true;
    el.pinErrorText.classList.add('hidden');
    try {
      const resp = await fetch(apiUrl('/api/auth/pair'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ pin: clean }),
        credentials: 'same-origin',
      });
      const data = await resp.json().catch(() => ({}));
      if (resp.ok && data.ok && data.token) {
        state.authToken = data.token;
        try { sessionStorage.setItem('carlive_auth_token', data.token); } catch (_) {}
        hidePinLockModal();
        showToast('安全连接码验证成功');
        onAuthenticatedReady();
        return true;
      }
      if (!silentError) {
        el.pinErrorText.textContent = data.message || '连接码验证失败，请核对手机端 6 位数字';
        el.pinErrorText.classList.remove('hidden');
      }
      state.pinBuffer = '';
      renderPinBoxes();
      return false;
    } catch (_) {
      if (!silentError) {
        el.pinErrorText.textContent = '无法连接手机验证服务，请确认局域网畅通';
        el.pinErrorText.classList.remove('hidden');
      }
      return false;
    } finally {
      state.pinSubmitting = false;
    }
  }

  async function ensureAuthenticated() {
    // 1. Auto-pair if opened from phone QR code (?pin=XXXXXX), then immediately scrub PIN from URL bar!
    try {
      const params = new URLSearchParams(location.search);
      const urlPin = (params.get('pin') || '').trim();
      if (/^\d{6}$/.test(urlPin)) {
        params.delete('pin');
        const cleanUrl = location.pathname + (params.toString() ? `?${params.toString()}` : '') + location.hash;
        history.replaceState(null, '', cleanUrl);
        const paired = await submitPinPairing(urlPin, true);
        if (paired) return true;
      }
    } catch (_) {}

    // 2. Check auth state from phone server
    try {
      const headers = new Headers();
      if (state.authToken) headers.set('X-Cast-Token', state.authToken);
      const resp = await fetch(apiUrl('/api/auth/state'), { headers, credentials: 'same-origin', cache: 'no-store' });
      if (!resp.ok) return true; // Offline wallpaper mode
      const info = await resp.json();
      if (info.phoneName) {
        state.phoneName = info.phoneName;
        if (el.standbyDeviceName) el.standbyDeviceName.textContent = info.phoneName;
      }
      if (info.pinRequired && !info.authenticated) {
        showPinLockModal(`请输入「${info.phoneName || '手机'}」上显示的 6 位安全连接码`);
        return false;
      }
      hidePinLockModal();
      return true;
    } catch (_) {
      return true; // Offline mode: keep pure wallpaper working!
    }
  }

  function onAuthenticatedReady() {
    fetchStatus();
    loadPhoneMedia();
    loadPhoneWallpapers();
    loadStreamsFromServer();
    loadSavedDlnaStreams();
    loadCarLinkApps();
    startMirrorStream();
  }

  function rememberPhoneHost(host, name) {
    const norm = normalizePhoneHost(host);
    if (!norm) return;
    const cleanName = (name || '').trim() || norm;
    const idx = state.knownPhones.findIndex((p) => p.host === norm);
    if (idx >= 0) state.knownPhones.splice(idx, 1);
    state.knownPhones.unshift({ host: norm, name: cleanName, lastSeen: Date.now() });
    state.knownPhones = state.knownPhones.slice(0, 8);
    try { localStorage.setItem(STORAGE_KEYS.knownPhones, JSON.stringify(state.knownPhones)); } catch (_) {}
    renderKnownPhonesList();
  }

  async function probePhoneHost(host, timeoutMs = 1400) {
    const norm = normalizePhoneHost(host);
    if (!norm) return null;
    const ctrl = typeof AbortController === 'function' ? new AbortController() : null;
    const timer = ctrl ? setTimeout(() => ctrl.abort(), timeoutMs) : null;
    try {
      const resp = await fetch(`http://${norm}/api/status`, { signal: ctrl ? ctrl.signal : undefined, cache: 'no-store' });
      if (!resp.ok) return null;
      const data = await resp.json();
      return data && (data.phoneName || data.port) ? { host: norm, name: data.phoneName || norm, data } : null;
    } catch (_) { return null; }
    finally { if (timer) clearTimeout(timer); }
  }

  function switchPhoneHost(rawHost, displayName = '') {
    const norm = normalizePhoneHost(rawHost);
    if (!norm) { showToast('请输入有效的手机局域网 IP'); return; }
    const prevHost = state.activeHost;
    state.activeHost = norm;
    state.mirrorActive = false;
    state.mirrorConnected = false;
    rememberPhoneHost(norm, displayName || norm);
    startMirrorStream();
    fetchStatus();
    loadPhoneMedia();
    loadPhoneWallpapers();
    loadCarLinkApps();
    el.phoneSwitchModal.classList.add('hidden');
    showToast(prevHost !== norm
      ? `已切换连接手机：${displayName || norm}（播放中的视频不受影响）`
      : `正在重连手机：${displayName || norm}`, 3000);
  }

  function renderKnownPhonesList() {
    if (!el.knownPhonesList) return;
    const list = state.knownPhones.length
      ? state.knownPhones
      : [{ host: state.activeHost || location.host, name: state.phoneName || '当前手机', lastSeen: Date.now() }];
    el.knownPhonesList.innerHTML = list.map((p) => {
      const isActive = p.host === state.activeHost;
      return `
      <div class="addr-item ${isActive ? 'active-phone' : ''}">
        <div>
          <div class="addr-url">${escapeHtml(p.name || p.host)}${isActive ? '（当前）' : ''}</div>
          <div class="addr-label">http://${escapeHtml(p.host)}</div>
        </div>
        <button class="mini-pill-btn connect-phone-btn" data-host="${escapeHtml(p.host)}" data-name="${escapeHtml(p.name || p.host)}">${isActive ? '重连' : '连接'}</button>
      </div>`;
    }).join('');
    el.knownPhonesList.querySelectorAll('.connect-phone-btn').forEach((btn) => {
      btn.addEventListener('click', () => switchPhoneHost(btn.dataset.host, btn.dataset.name));
    });
  }

  async function scanLanPhones() {
    if (state.lanScanRunning) return;
    const hostOnly = (state.activeHost || location.host || '').split(':')[0];
    const port = (state.activeHost || location.host || '').split(':')[1] || '8080';
    const match = hostOnly.match(/^(\d{1,3}\.\d{1,3}\.\d{1,3})\.(\d{1,3})$/);
    if (!match) { showToast('当前非标准局域网 IPv4，请直接输入目标手机 IP'); return; }
    const prefix = match[1];
    state.lanScanRunning = true;
    el.lanScanStatus.classList.remove('hidden');
    el.lanScanStatus.textContent = `正在扫描 ${prefix}.1 ~ 254:${port}…`;
    const foundList = [];
    try {
      const ips = [];
      for (let i = 1; i <= 254; i++) ips.push(`${prefix}.${i}:${port}`);
      for (let start = 0; start < ips.length; start += 32) {
        const results = await Promise.all(ips.slice(start, start + 32).map((h) => probePhoneHost(h, 650)));
        results.forEach((r) => { if (r) { foundList.push(r); rememberPhoneHost(r.host, r.name); } });
        const pct = Math.min(100, Math.round(((start + 32) / ips.length) * 100));
        el.lanScanStatus.textContent = `扫描进度 ${pct}% · 已发现 ${foundList.length} 台手机`;
      }
      el.lanScanStatus.textContent = foundList.length
        ? `扫描完成：共发现 ${foundList.length} 台在线手机`
        : '扫描完成：未发现同网段其他手机';
    } finally { state.lanScanRunning = false; }
  }

  function openPhoneSwitchModal() {
    renderKnownPhonesList();
    if (el.inputPhoneHost && !el.inputPhoneHost.value.trim()) {
      const hostOnly = (state.activeHost || location.host || '').split(':')[0];
      const m = hostOnly.match(/^(\d{1,3}\.\d{1,3}\.\d{1,3})\./);
      if (m) el.inputPhoneHost.value = `${m[1]}.`;
    }
    el.phoneSwitchModal.classList.remove('hidden');
  }

  // ==================== Wallpaper Brightness, Time Auto-Dim & Mask Engine ====================
  function lerp(a, b, t) { return a + (b - a) * clamp(t, 0, 1); }

  function computeTimeBrightnessProfile(now = new Date()) {
    const mins = now.getHours() * 60 + now.getMinutes();
    if (mins < 330) return { brightness: 0.58, mask: 0.42, clockOpacity: 0.78, label: '深夜护眼' };
    if (mins < 510) {
      const t = (mins - 330) / 180;
      return { brightness: lerp(0.58, 1.0, t), mask: lerp(0.42, 0.0, t), clockOpacity: lerp(0.78, 1.0, t), label: '清晨柔和' };
    }
    if (mins < 990) return { brightness: 1.0, mask: 0.0, clockOpacity: 1.0, label: '日间通透' };
    if (mins < 1170) {
      const t = (mins - 990) / 180;
      return { brightness: lerp(1.0, 0.74, t), mask: lerp(0.0, 0.24, t), clockOpacity: lerp(1.0, 0.88, t), label: '傍晚柔光' };
    }
    if (mins < 1350) {
      const t = (mins - 1170) / 180;
      return { brightness: lerp(0.74, 0.62, t), mask: lerp(0.24, 0.36, t), clockOpacity: lerp(0.88, 0.82, t), label: '夜间护眼' };
    }
    const t = (mins - 1350) / 90;
    return { brightness: lerp(0.62, 0.58, t), mask: lerp(0.36, 0.42, t), clockOpacity: lerp(0.82, 0.78, t), label: '深夜护眼' };
  }

  function applyWallpaperBrightness() {
    const now = new Date();
    const profile = computeTimeBrightnessProfile(now);
    let luxFactor = 1.0, luxExtraMask = 0, luxTag = '';
    if (state.wpBrightnessMode === 'auto' && typeof state.ambientLux === 'number') {
      if (state.ambientLux < 15) { luxFactor = 0.82; luxExtraMask = 0.12; luxTag = ` · 暗光 ${Math.round(state.ambientLux)}lx`; }
      else if (state.ambientLux > 450) { luxFactor = 1.08; luxTag = ` · 强光 ${Math.round(state.ambientLux)}lx`; }
    }

    let effBrightness, effMask, clockOpacity, summaryText;
    if (state.wpBrightnessMode === 'auto') {
      effBrightness = clamp(profile.brightness * (state.wpBrightness / 100) * luxFactor, 0.25, 1.3);
      const userMask = state.wpMaskOpacity / 100;
      const baseAutoMask = clamp(profile.mask + luxExtraMask, 0, 0.72);
      effMask = clamp(baseAutoMask + userMask * (1 - baseAutoMask), 0, 0.88);
      clockOpacity = clamp(profile.clockOpacity * (1 - userMask * 0.25), 0.52, 1);
      summaryText = `智能 · ${profile.label}${luxTag} · 实际亮度 ${Math.round(effBrightness * 100)}% · 遮罩 ${Math.round(effMask * 100)}%`;

      if (state.wpAutoTheme) {
        const mins = now.getHours() * 60 + now.getMinutes();
        const targetTheme = (mins >= 420 && mins < 1110) ? 'light' : 'dark';
        if (state.theme !== targetTheme) applyTheme(targetTheme, true);
      }
    } else {
      effBrightness = clamp(state.wpBrightness / 100, 0.25, 1.3);
      effMask = clamp(state.wpMaskOpacity / 100, 0, 0.88);
      clockOpacity = clamp(1 - effMask * 0.28, 0.52, 1);
      summaryText = `手动 · 实际亮度 ${Math.round(effBrightness * 100)}% · 遮罩 ${Math.round(effMask * 100)}%`;
    }

    document.documentElement.style.setProperty('--wp-brightness', effBrightness.toFixed(3));
    document.documentElement.style.setProperty('--wp-mask-opacity', effMask.toFixed(3));
    document.documentElement.style.setProperty('--wp-clock-opacity', clockOpacity.toFixed(3));

    if (el.wpBrightnessSummary) el.wpBrightnessSummary.textContent = summaryText;
    if (el.wpBrightnessSlider) el.wpBrightnessSlider.value = String(state.wpBrightness);
    if (el.wpBrightnessVal) el.wpBrightnessVal.textContent = `${state.wpBrightness}%`;
    if (el.wpMaskSlider) el.wpMaskSlider.value = String(state.wpMaskOpacity);
    if (el.wpMaskVal) el.wpMaskVal.textContent = `${state.wpMaskOpacity}%`;
    if (el.btnWpModeAuto) el.btnWpModeAuto.classList.toggle('active', state.wpBrightnessMode === 'auto');
    if (el.btnWpModeManual) el.btnWpModeManual.classList.toggle('active', state.wpBrightnessMode === 'manual');
    if (el.btnWpAutoTheme) {
      el.btnWpAutoTheme.classList.toggle('active', state.wpAutoTheme);
      el.btnWpAutoTheme.textContent = state.wpAutoTheme ? '按时间换日夜:开' : '按时间换日夜:关';
    }
    setSelectValue(el.selWpBrightnessMode, state.wpBrightnessMode);
  }

  function initAmbientLightSensor() {
    try {
      if (typeof window.AmbientLightSensor === 'function') {
        const sensor = new window.AmbientLightSensor({ frequency: 0.5 });
        sensor.addEventListener('reading', () => {
          if (typeof sensor.illuminance === 'number' && Number.isFinite(sensor.illuminance)) {
            state.ambientLux = sensor.illuminance;
            if (state.wpBrightnessMode === 'auto') applyWallpaperBrightness();
          }
        });
        sensor.addEventListener('error', () => { state.ambientLux = null; });
        sensor.start();
      }
    } catch (_) {}
  }

  // ==================== Adjustable Wallpaper Clock Size Engine ====================
  function applyClockSettings() {
    const scaleNum = clamp(state.clockScale, 50, 180) / 100;
    document.documentElement.style.setProperty('--clock-scale', scaleNum.toFixed(2));
    if (el.wpClockSizeSlider) el.wpClockSizeSlider.value = String(state.clockScale);
    if (el.wpClockSizeVal) el.wpClockSizeVal.textContent = `${state.clockScale}%`;
    if (el.btnWpToggleClock) {
      el.btnWpToggleClock.classList.toggle('active', state.showClock);
      el.btnWpToggleClock.textContent = state.showClock ? '时间:开' : '时间:关';
    }
    if (el.btnWpToggleDate) {
      el.btnWpToggleDate.classList.toggle('active', state.showClockDate);
      el.btnWpToggleDate.textContent = state.showClockDate ? '日期:开' : '日期:关';
    }
    if (el.hudClockMeta) el.hudClockMeta.classList.toggle('hidden', !state.showClockDate);
    document.querySelectorAll('.wp-size-preset').forEach((btn) => {
      btn.classList.toggle('active', Math.abs(parseInt(btn.dataset.scale, 10) - state.clockScale) <= 5);
    });
    syncStageVisibility();
  }

  // ==================== Right-Side Wallpaper Control Panel ====================
  function openWallpaperRightPanel() {
    closePlaylistDrawer(true);
    closeMirrorMoreMenu();
    el.carLinkModal.classList.add('hidden');
    shrinkMasterRailToOrb();

    state.wpPanelOpen = true;
    el.wallpaperRightPanel.classList.add('open');
    wakeOrbIdle();
    renderWallpaperGrid();
    renderCustomWallpaperList();
    applyWallpaperBrightness();
    applyClockSettings();
    resetWpPanelAutoHide();
  }

  function closeWallpaperRightPanel() {
    state.wpPanelOpen = false;
    clearTimeout(state.wpPanelTimer);
    el.wallpaperRightPanel.classList.remove('open');
    el.phoneVideoWpPicker.classList.add('hidden');
  }

  function toggleWallpaperRightPanel() {
    if (state.wpPanelOpen) closeWallpaperRightPanel();
    else openWallpaperRightPanel();
  }

  function resetWpPanelAutoHide() {
    clearTimeout(state.wpPanelTimer);
    if (!state.wpPanelOpen) return;
    state.wpPanelTimer = setTimeout(() => {
      if (state.wpPanelOpen && state.layoutMode === 'wallpaper-only') {
        closeWallpaperRightPanel();
      }
    }, 15000);
  }

  // ==================== Separated Stage Visibility Controller ====================
  function isShowingWallpaper() {
    if (state.layoutMode === 'wallpaper-only') return true;
    if (state.layoutMode === 'video-only') return false;
    return state.playerMode !== 'video';
  }

  function syncStageVisibility() {
    const inWallpaperOnly = state.layoutMode === 'wallpaper-only';
    const inVideoOnly = state.layoutMode === 'video-only';
    const showWallpaper = inWallpaperOnly || (!inVideoOnly && state.playerMode !== 'video');
    const showActiveVideo = !inWallpaperOnly && state.playerMode === 'video';
    const showVideoEmpty = inVideoOnly && state.playerMode !== 'video';

    document.body.classList.toggle('stage-wallpaper', !showActiveVideo);
    document.body.classList.toggle('stage-video', showActiveVideo);

    const isCustomImg = !!state.wallpaperMediaId && state.wallpaperMediaKind === 'image';
    const isCustomVid = !!state.wallpaperMediaId && state.wallpaperMediaKind === 'video';
    const hasCustomMedia = isCustomImg || isCustomVid;

    el.wallpaperCanvas.classList.toggle('hidden', !showWallpaper || hasCustomMedia);
    el.wallpaperEdgeFade.classList.toggle('hidden', !showWallpaper);
    el.wallpaperDimMask.classList.toggle('hidden', !showWallpaper);
    el.cockpitClockHud.classList.toggle('hidden', !showWallpaper || !state.showClock);

    el.wallpaperImage.classList.toggle('hidden', !showWallpaper || !isCustomImg);
    el.wallpaperVideo.classList.toggle('hidden', !showWallpaper || !isCustomVid);
    if (isCustomVid) {
      el.wallpaperVideo.muted = true; // Pure silent ambient wallpaper (zero playback controls!)
      if (showWallpaper) el.wallpaperVideo.play().catch(() => {});
      else el.wallpaperVideo.pause();
    }

    el.mediaVideo.classList.toggle('hidden', !showActiveVideo);
    el.videoEmptyState.classList.toggle('hidden', !showVideoEmpty);
    if (!showActiveVideo) {
      el.playerLoader.classList.add('hidden');
      el.playerErrorOverlay.classList.add('hidden');
    }
    updateDlnaSaveAndQuickUi();
  }

  // ==================== Theme & Layout ====================
  function applyTheme(theme, silent = false) {
    state.theme = theme;
    document.documentElement.setAttribute('data-theme', theme);
    localStorage.setItem(STORAGE_KEYS.theme, theme);
    if (el.railThemeIcon) el.railThemeIcon.textContent = theme === 'dark' ? '☾' : '☀';
    if (el.btnWpThemeToggle) el.btnWpThemeToggle.textContent = theme === 'dark' ? '☾ 当前夜间' : '☀ 当前日间';
    renderWallpaperGrid();
    if (!silent) applyWallpaperBrightness();
  }

  function closePlaylistDrawer(silent = false) {
    el.playlistDrawer.classList.remove('open');
    el.playerPanel.classList.remove('drawer-open');
    if (!silent) wakeVideoHud();
  }

  function openPlaylistDrawer(tabName = null) {
    closeWallpaperRightPanel();
    shrinkMasterRailToOrb();
    el.playlistDrawer.classList.add('open');
    el.playerPanel.classList.add('drawer-open');
    if (tabName) {
      document.querySelectorAll('.drawer-tab').forEach((t) => t.classList.toggle('active', t.dataset.tab === tabName));
      document.querySelectorAll('.drawer-pane').forEach((p) => p.classList.remove('active'));
      const paneId = tabName === 'streams' ? 'tabStreams' : (tabName === 'dlna' ? 'tabDlnaSaved' : 'tabPhone');
      const pane = $(paneId);
      if (pane) pane.classList.add('active');
    }
    wakeVideoHud(false);
  }

  function setLayoutMode(mode, keepRailOpen = false) {
    const valid = ['home', 'split', 'mirror-only', 'video-only', 'wallpaper-only'];
    if (!valid.includes(mode)) mode = 'home';

    if (state.zoomedSlotId > 0) {
      setZoomedSlot(-1, true);
    }

    if (mode === 'home' || mode === 'split') state.prevLayoutBeforeFull = mode;
    if (mode === 'mirror-only' || mode === 'video-only' || mode === 'wallpaper-only') {
      setMirrorFloating(false, true);
    }

    closeMirrorMoreMenu();
    el.carLinkModal.classList.add('hidden');
    if (mode === 'wallpaper-only') {
      closeWallpaperRightPanel();
      closePlaylistDrawer(true);
      if (state.playerMode === 'video' && !el.mediaVideo.paused) el.mediaVideo.pause();
    } else if (mode === 'mirror-only') {
      closeWallpaperRightPanel();
      closePlaylistDrawer(true);
    } else if (mode === 'video-only') {
      closeWallpaperRightPanel();
    }

    state.layoutMode = mode;
    document.body.classList.remove('layout-home', 'layout-split', 'layout-mirror-only', 'layout-video-only', 'layout-wallpaper-only');
    document.body.classList.add(`layout-${mode}`);

    document.querySelectorAll('.rail-btn[data-layout]').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.layout === mode);
    });

    if (!keepRailOpen || mode === 'wallpaper-only') {
      shrinkMasterRailToOrb();
    }

    syncStageVisibility();
    syncFullscreenButtons();
    applyHomeWorkspacePrefs();

    if (mode === 'home' || mode === 'split') updateMirrorWidth();
    if (state.mirrorActive && (mode === 'home' || mode === 'split' || mode === 'mirror-only')) resetMirrorHudTimer();

    requestAnimationFrame(() => {
      layoutMirrorCanvas();
      layoutAllSecondarySlots();
      resizeWallpaperCanvas();
      scheduleViewportHint(true);
      scheduleAllActiveSlotHints(true);
    });
  }

  function applyHomeWorkspacePrefs() {
    document.body.classList.toggle('home-player-hidden', !!state.homePlayerHidden && !state.homeModulesHidden);
    document.body.classList.toggle('home-modules-hidden', !!state.homeModulesHidden);
    const slot3Active = !!(getBgSlotMeta(3) && getBgSlotMeta(3).active);
    const showThird = !!state.homeThreeSlots || slot3Active;
    document.body.classList.toggle('home-three-slots', showThird);
    const slot3Card = document.querySelector('.slot-module-card[data-slot="3"]');
    if (slot3Card) slot3Card.classList.toggle('hidden', !showThird);

    document.documentElement.style.setProperty('--home-player-pct', String(state.homePlayerPct));
    document.documentElement.style.setProperty('--slot1-pct', String(state.slot1Pct));

    if (el.homePlayerToggleLabel) {
      el.homePlayerToggleLabel.textContent = state.homePlayerHidden ? '显示播放空间' : '隐藏播放空间';
    }
    if (el.btnToggleHomePlayer) {
      el.btnToggleHomePlayer.classList.toggle('active', state.homePlayerHidden);
    }
    if (el.homeModulesToggleLabel) {
      el.homeModulesToggleLabel.textContent = state.homeModulesHidden ? '展开模块2/3' : '收起模块2/3';
    }
    if (el.btnToggleHomeModules) {
      el.btnToggleHomeModules.classList.toggle('active', state.homeModulesHidden);
    }
    if (el.btnPlayerCornerRestoreModules) {
      el.btnPlayerCornerRestoreModules.classList.toggle('hidden', !state.homeModulesHidden);
    }
    if (el.homeThirdSlotLabel) {
      el.homeThirdSlotLabel.textContent = showThird ? '收起第4模块' : '+ 第4模块';
    }
    if (el.btnToggleThirdSlot) {
      el.btnToggleThirdSlot.classList.toggle('active', showThird);
    }
    if (el.rangeHomePlayerPct) el.rangeHomePlayerPct.value = String(state.homePlayerPct);
    if (el.valHomePlayerPct) el.valHomePlayerPct.textContent = `${state.homePlayerPct}%`;
    if (el.rangeSlotSplitPct) el.rangeSlotSplitPct.value = String(state.slot1Pct);
    if (el.valSlotSplitPct) el.valSlotSplitPct.textContent = `${state.slot1Pct}% : ${100 - state.slot1Pct}%`;

    const isOff = !!(state.bgVirtualDisplay && state.bgVirtualDisplay.physicalScreenOff);
    if (el.homeScreenOffLabel) el.homeScreenOffLabel.textContent = isOff ? '☀ 点亮手机' : '🌙 手机息屏';
    if (el.btnHomeScreenOff) el.btnHomeScreenOff.classList.toggle('active', isOff);
  }

  function toggleHomePlayerSpace(forceHidden = null) {
    state.homePlayerHidden = forceHidden !== null ? !!forceHidden : !state.homePlayerHidden;
    if (state.homePlayerHidden && state.homeModulesHidden) {
      state.homeModulesHidden = false;
      localStorage.setItem(STORAGE_KEYS.homeModulesHidden, '0');
    }
    localStorage.setItem(STORAGE_KEYS.homePlayerHidden, state.homePlayerHidden ? '1' : '0');
    applyHomeWorkspacePrefs();
    requestAnimationFrame(() => {
      layoutAllSecondarySlots();
      resizeWallpaperCanvas();
      scheduleAllActiveSlotHints(true);
    });
    showToast(state.homePlayerHidden ? '已隐藏首页播放空间，多应用模块已自动放大' : '已恢复显示首页播放空间');
  }

  function toggleHomeModulesCollapsed(forceHidden = null) {
    state.homeModulesHidden = forceHidden !== null ? !!forceHidden : !state.homeModulesHidden;
    if (state.homeModulesHidden && state.homePlayerHidden) {
      state.homePlayerHidden = false;
      localStorage.setItem(STORAGE_KEYS.homePlayerHidden, '0');
    }
    localStorage.setItem(STORAGE_KEYS.homeModulesHidden, state.homeModulesHidden ? '1' : '0');
    applyHomeWorkspacePrefs();
    requestAnimationFrame(() => {
      layoutAllSecondarySlots();
      resizeWallpaperCanvas();
      scheduleAllActiveSlotHints(true);
    });
    showToast(state.homeModulesHidden ? '已收起模块 2/3，仅显示壁纸/播放空间' : '已展开模块 2/3');
  }

  function setHomePlayerPct(pct) {
    state.homePlayerPct = clamp(Math.round(pct), 20, 72);
    localStorage.setItem(STORAGE_KEYS.homePlayerPct, String(state.homePlayerPct));
    applyHomeWorkspacePrefs();
    layoutAllSecondarySlots();
    resizeWallpaperCanvas();
  }

  function setSlot1SplitPct(pct) {
    state.slot1Pct = clamp(Math.round(pct), 25, 75);
    localStorage.setItem(STORAGE_KEYS.slot1Pct, String(state.slot1Pct));
    applyHomeWorkspacePrefs();
    layoutAllSecondarySlots();
  }

  async function togglePhoneScreenOff() {
    const curOff = !!(state.bgVirtualDisplay && state.bgVirtualDisplay.physicalScreenOff);
    try {
      const resp = await authFetch(apiUrl('/api/vdisplay/screen_off'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ screenOff: !curOff }),
      });
      const data = await resp.json().catch(() => ({}));
      if (data.bgVirtualDisplay) {
        state.bgVirtualDisplay = data.bgVirtualDisplay;
        updateBgVirtualDisplayUi();
      }
      if (data.message) showToast(data.message, 3400);
      renderAllSlotWidgets();
    } catch (_) {
      showToast('息屏指令发送失败，请检查与手机的局域网连接');
    }
  }

  function toggleHomeThirdSlot() {
    state.homeThreeSlots = !state.homeThreeSlots;
    localStorage.setItem(STORAGE_KEYS.homeThreeSlots, state.homeThreeSlots ? '1' : '0');
    applyHomeWorkspacePrefs();
    requestAnimationFrame(() => {
      layoutAllSecondarySlots();
      scheduleAllActiveSlotHints(true);
    });
  }

  function applyFloatRect() {
    const vw = window.innerWidth, vh = window.innerHeight;
    const w = clamp(Math.round(state.floatRect.w), 300, vw - 24);
    const h = clamp(Math.round(state.floatRect.h), 360, vh - 24);
    const x = clamp(Math.round(state.floatRect.x), 8, vw - w - 8);
    const y = clamp(Math.round(state.floatRect.y), 8, vh - h - 8);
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
    if (el.mirrorFloatLabel) el.mirrorFloatLabel.textContent = floating ? '恢复停靠' : '自由浮窗';
    if (el.btnMirrorFloatTop) el.btnMirrorFloatTop.classList.toggle('active', floating);
    if (el.btnMoreFloat) el.btnMoreFloat.classList.toggle('active', floating);

    if (floating) {
      if (state.layoutMode !== 'split') {
        state.layoutMode = 'split';
        document.body.classList.remove('layout-mirror-only', 'layout-video-only', 'layout-wallpaper-only');
        document.body.classList.add('layout-split');
        document.querySelectorAll('.rail-btn[data-layout]').forEach((b) => b.classList.toggle('active', b.dataset.layout === 'split'));
        syncStageVisibility();
      }
      applyFloatRect();
      showMirrorHud(true);
      if (!silent) showToast('自由浮窗已开启：拖顶部栏移动，拖右下角调整长宽');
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

  function toggleMirrorFullscreen() {
    if (state.layoutMode === 'mirror-only') setLayoutMode(state.prevLayoutBeforeFull || 'home');
    else { setLayoutMode('mirror-only'); showToast('已进入高清全屏模式（自动提升虚拟屏分辨率）'); }
  }

  function toggleVideoFullscreen() {
    if (state.layoutMode === 'video-only') setLayoutMode(state.prevLayoutBeforeFull || 'home');
    else { setLayoutMode('video-only'); showToast('已进入视频全屏'); }
  }

  // ==================== Mirror & Video Auto-Hide HUD Controllers ====================
  function closeMirrorMoreMenu() {
    el.mirrorMoreMenu.classList.add('hidden');
    if (el.btnMirrorMore) el.btnMirrorMore.classList.remove('active');
  }

  function showMirrorHud(scheduleHide = true) {
    state.mirrorHudVisible = true;
    el.mirrorPanel.classList.remove('mirror-hud-hidden');
    clearTimeout(state.mirrorHudTimer);
    if (scheduleHide) resetMirrorHudTimer();
  }

  function hideMirrorHud() {
    if (!el.mirrorMoreMenu.classList.contains('hidden')) return;
    if (state.mirrorDragging) return;
    state.mirrorHudVisible = false;
    clearTimeout(state.mirrorHudTimer);
    el.mirrorPanel.classList.add('mirror-hud-hidden');
  }

  function resetMirrorHudTimer() {
    clearTimeout(state.mirrorHudTimer);
    if (state.mirrorHudTimeout <= 0) return;
    if (!state.mirrorActive && !el.mirrorStandby.classList.contains('hidden')) return;
    if (!el.mirrorMoreMenu.classList.contains('hidden') || state.mirrorDragging) return;
    state.mirrorHudTimer = setTimeout(() => hideMirrorHud(), state.mirrorHudTimeout);
  }

  function wakeVideoHud(scheduleHide = true) {
    if (state.playerMode !== 'video') return;
    state.videoHudVisible = true;
    el.playerPanel.classList.remove('video-hud-hidden');
    clearTimeout(state.videoHudTimer);
    if (!scheduleHide || el.playlistDrawer.classList.contains('open')) return;
    state.videoHudTimer = setTimeout(() => {
      if (state.playerMode === 'video' && !el.playlistDrawer.classList.contains('open') && !el.mediaVideo.paused) {
        state.videoHudVisible = false;
        el.playerPanel.classList.add('video-hud-hidden');
      }
    }, 4500);
  }

  function toggleVideoHud() {
    if (state.playerMode !== 'video') return;
    if (state.videoHudVisible) {
      clearTimeout(state.videoHudTimer);
      state.videoHudVisible = false;
      el.playerPanel.classList.add('video-hud-hidden');
    } else {
      wakeVideoHud(true);
    }
  }

  // ==================== Auto-Fit & Resizable Left Mirror Width ====================
  function computeAutoMirrorWidth() {
    const stageW = el.cockpitStage ? el.cockpitStage.clientWidth : window.innerWidth;
    const vw = stageW > 200 ? stageW : window.innerWidth;
    const vh = el.cockpitStage ? el.cockpitStage.clientHeight : window.innerHeight;
    const rotated = state.mirrorRotation % 180 !== 0;
    const srcW = rotated ? state.phoneHeight : state.phoneWidth;
    const srcH = rotated ? state.phoneWidth : state.phoneHeight;
    const ratio = srcW > 0 && srcH > 0 ? srcW / srcH : 9 / 19.5;
    const ideal = Math.round(vh * ratio);
    const minW = Math.min(340, Math.round(vw * 0.3));
    const maxW = Math.round(vw * 0.54);
    return clamp(ideal, minW, Math.max(minW, maxW));
  }

  function updateMirrorWidth() {
    if (state.mirrorFloating || (state.layoutMode !== 'split' && state.layoutMode !== 'home')) return;
    const stageW = el.cockpitStage ? el.cockpitStage.clientWidth : window.innerWidth;
    const vw = stageW > 200 ? stageW : window.innerWidth;
    let px;
    if (state.widthMode === 'auto') px = computeAutoMirrorWidth();
    else if (state.widthMode === 'custom') px = clamp(state.customWidthPx, 280, Math.round(vw * 0.68));
    else px = clamp(Math.round((vw * (parseFloat(state.widthMode) || 35)) / 100), 280, Math.round(vw * 0.66));
    document.documentElement.style.setProperty('--mirror-width', `${px}px`);
    layoutMirrorCanvas();
    layoutAllSecondarySlots();
    resizeWallpaperCanvas();
  }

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
      const scale = state.mirrorFit === 'cover' ? Math.max(vw / boxW, vh / boxH) : Math.min(vw / boxW, vh / boxH);
      el.mirrorMjpeg.style.width = `${Math.round(natW * scale)}px`;
      el.mirrorMjpeg.style.height = `${Math.round(natH * scale)}px`;
      el.mirrorMjpeg.style.transform = `rotate(${state.mirrorRotation}deg)`;
      return;
    }

    const cw = el.mirrorCanvas.width || state.phoneWidth || 720;
    const ch = el.mirrorCanvas.height || state.phoneHeight || 1600;
    const scale = state.mirrorFit === 'cover' ? Math.max(vw / cw, vh / ch) : Math.min(vw / cw, vh / ch);
    el.mirrorCanvas.style.width = `${Math.max(1, Math.round(cw * scale))}px`;
    el.mirrorCanvas.style.height = `${Math.max(1, Math.round(ch * scale))}px`;
    el.mirrorCanvas.style.transform = 'none';
  }

  function setupSplitResizer() {
    let dragging = false, pointerId = null;

    el.splitResizer.addEventListener('pointerdown', (e) => {
      if (state.mirrorFloating || (state.layoutMode !== 'split' && state.layoutMode !== 'home')) return;
      dragging = true;
      pointerId = e.pointerId;
      document.body.classList.add('resizing');
      try { el.splitResizer.setPointerCapture(e.pointerId); } catch (_) {}
      e.preventDefault();
    });

    el.splitResizer.addEventListener('pointermove', (e) => {
      if (!dragging || e.pointerId !== pointerId) return;
      const stageRect = el.cockpitStage.getBoundingClientRect();
      const clamped = clamp(Math.round(e.clientX - stageRect.left), 280, Math.round(stageRect.width * 0.7));
      state.widthMode = 'custom';
      state.customWidthPx = clamped;
      localStorage.setItem(STORAGE_KEYS.widthMode, 'custom');
      localStorage.setItem(STORAGE_KEYS.mirrorWidth, String(clamped));
      document.documentElement.style.setProperty('--mirror-width', `${clamped}px`);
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
      showToast('已按手机画面比例贴合左侧宽度');
    });

    // Free-Float Window Drag & Corner Resize
    if (el.mirrorDragBar) {
      let moving = false, movePid = null, startX = 0, startY = 0, originX = 0, originY = 0;
      el.mirrorDragBar.addEventListener('pointerdown', (e) => {
        if (!state.mirrorFloating || e.target.closest('button')) return;
        moving = true; state.mirrorDragging = true; movePid = e.pointerId;
        startX = e.clientX; startY = e.clientY; originX = state.floatRect.x; originY = state.floatRect.y;
        showMirrorHud(false);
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
        moving = false; state.mirrorDragging = false; movePid = null; resetMirrorHudTimer();
      };
      el.mirrorDragBar.addEventListener('pointerup', stopMove);
      el.mirrorDragBar.addEventListener('pointercancel', stopMove);
    }

    if (el.mirrorCornerResizer) {
      let resizing = false, resPid = null, startX = 0, startY = 0, originW = 0, originH = 0;
      el.mirrorCornerResizer.addEventListener('pointerdown', (e) => {
        if (!state.mirrorFloating) return;
        resizing = true; state.mirrorDragging = true; resPid = e.pointerId;
        startX = e.clientX; startY = e.clientY; originW = state.floatRect.w; originH = state.floatRect.h;
        showMirrorHud(false);
        try { el.mirrorCornerResizer.setPointerCapture(e.pointerId); } catch (_) {}
        e.preventDefault(); e.stopPropagation();
      });
      el.mirrorCornerResizer.addEventListener('pointermove', (e) => {
        if (!resizing || e.pointerId !== resPid) return;
        state.floatRect.w = originW + (e.clientX - startX);
        state.floatRect.h = originH + (e.clientY - startY);
        applyFloatRect(); layoutMirrorCanvas();
      });
      const stopResize = (e) => {
        if (!resizing || e.pointerId !== resPid) return;
        resizing = false; state.mirrorDragging = false; resPid = null;
        scheduleViewportHint(true); resetMirrorHudTimer();
      };
      el.mirrorCornerResizer.addEventListener('pointerup', stopResize);
      el.mirrorCornerResizer.addEventListener('pointercancel', stopResize);
    }

    // Home Vertical Resizer (Player Space Height vs Modules 2/3 Height)
    if (el.homeVerticalResizer) {
      let vDrag = false, vPid = null;
      el.homeVerticalResizer.addEventListener('pointerdown', (e) => {
        if (state.layoutMode !== 'home' || state.homePlayerHidden || state.homeModulesHidden) return;
        vDrag = true; vPid = e.pointerId;
        document.body.classList.add('resizing');
        try { el.homeVerticalResizer.setPointerCapture(e.pointerId); } catch (_) {}
        e.preventDefault();
      });
      el.homeVerticalResizer.addEventListener('pointermove', (e) => {
        if (!vDrag || e.pointerId !== vPid) return;
        const ws = el.playerPanel.parentElement;
        if (!ws) return;
        const wsRect = ws.getBoundingClientRect();
        const topOffset = el.homeTopBar ? el.homeTopBar.getBoundingClientRect().height + 12 : 0;
        const availH = Math.max(240, wsRect.height - topOffset);
        const relY = e.clientY - (wsRect.top + topOffset);
        setHomePlayerPct((relY / availH) * 100);
      });
      const stopVDrag = (e) => {
        if (!vDrag || (vPid !== null && e.pointerId !== vPid)) return;
        vDrag = false; vPid = null;
        document.body.classList.remove('resizing');
        scheduleAllActiveSlotHints(true);
      };
      el.homeVerticalResizer.addEventListener('pointerup', stopVDrag);
      el.homeVerticalResizer.addEventListener('pointercancel', stopVDrag);
      el.homeVerticalResizer.addEventListener('dblclick', () => {
        setHomePlayerPct(45);
        scheduleAllActiveSlotHints(true);
        showToast('已恢复播放空间与模块 2/3 默认高度比例 (45%)');
      });
    }

    // Home Horizontal Resizer (Module 2 Width vs Module 3 Width)
    if (el.homeModulesResizer) {
      let hDrag = false, hPid = null;
      el.homeModulesResizer.addEventListener('pointerdown', (e) => {
        if (state.layoutMode !== 'home' || state.homeThreeSlots) return;
        hDrag = true; hPid = e.pointerId;
        document.body.classList.add('resizing');
        try { el.homeModulesResizer.setPointerCapture(e.pointerId); } catch (_) {}
        e.preventDefault();
      });
      el.homeModulesResizer.addEventListener('pointermove', (e) => {
        if (!hDrag || e.pointerId !== hPid || !el.homeModulesDock) return;
        const dockRect = el.homeModulesDock.getBoundingClientRect();
        if (dockRect.width < 200) return;
        const pct = ((e.clientX - dockRect.left) / dockRect.width) * 100;
        setSlot1SplitPct(pct);
      });
      const stopHDrag = (e) => {
        if (!hDrag || (hPid !== null && e.pointerId !== hPid)) return;
        hDrag = false; hPid = null;
        document.body.classList.remove('resizing');
        scheduleAllActiveSlotHints(true);
      };
      el.homeModulesResizer.addEventListener('pointerup', stopHDrag);
      el.homeModulesResizer.addEventListener('pointercancel', stopHDrag);
      el.homeModulesResizer.addEventListener('dblclick', () => {
        setSlot1SplitPct(50);
        scheduleAllActiveSlotHints(true);
        showToast('已恢复模块 2 与模块 3 等宽比例 (50% : 50%)');
      });
    }
  }

  // ==================== Mirror Streaming Engine ====================
  const mirrorCtx = el.mirrorCanvas.getContext('2d', { alpha: false });

  function updateMirrorStatus(status, text) {
    el.mirrorStatusDot.className = `status-dot ${status}`;
    el.mirrorStatusText.textContent = text;
    if (el.railStatusDot) el.railStatusDot.className = `status-dot ${status}`;
    if (el.orbStatusDot) el.orbStatusDot.className = `orb-status-dot ${status}`;
    if (el.railStatusLabel) {
      el.railStatusLabel.textContent = status === 'connected' ? '在线' : (status === 'offline' ? '离线' : '待连');
    }
  }

  function applyMirrorCanvasTransform() {
    el.mirrorViewport.classList.remove('fit-contain', 'fit-cover');
    el.mirrorViewport.classList.add(`fit-${state.mirrorFit}`);
    if (el.btnMoreFitContain) el.btnMoreFitContain.classList.toggle('active', state.mirrorFit === 'contain');
    if (el.btnMoreFitCover) el.btnMoreFitCover.classList.toggle('active', state.mirrorFit === 'cover');
    if (el.mirrorRotateLabel) el.mirrorRotateLabel.textContent = state.mirrorRotation === 0 ? '旋转 90°' : `已旋转 ${state.mirrorRotation}°`;
    layoutMirrorCanvas();
  }

  function drawBitmapToMirror(bitmap) {
    if (state.mirrorFrozen) { if (bitmap.close) bitmap.close(); return; }

    const rot = state.mirrorRotation;
    const rotated = rot % 180 !== 0;
    const bw = bitmap.width, bh = bitmap.height;

    let sizeChanged = false;
    if (bw !== state.phoneWidth || bh !== state.phoneHeight) {
      state.phoneWidth = bw; state.phoneHeight = bh; sizeChanged = true;
      if (state.widthMode === 'auto') updateMirrorWidth();
    }

    const targetW = rotated ? bh : bw;
    const targetH = rotated ? bw : bh;
    if (el.mirrorCanvas.width !== targetW || el.mirrorCanvas.height !== targetH) {
      el.mirrorCanvas.width = targetW; el.mirrorCanvas.height = targetH; sizeChanged = true;
    }

    mirrorCtx.save();
    mirrorCtx.imageSmoothingEnabled = true;
    mirrorCtx.imageSmoothingQuality = 'high';
    mirrorCtx.clearRect(0, 0, targetW, targetH);
    mirrorCtx.translate(targetW / 2, targetH / 2);
    if (rot !== 0) mirrorCtx.rotate((rot * Math.PI) / 180);
    mirrorCtx.drawImage(bitmap, -bw / 2, -bh / 2, bw, bh);
    mirrorCtx.restore();

    if (sizeChanged) layoutMirrorCanvas();
    if (bitmap.close) bitmap.close();

    if (!state.mirrorActive) {
      state.mirrorActive = true;
      state.hadLiveFrame = true;
      state.disconnectDismissed = false;
      el.mirrorStandby.classList.add('hidden');
      el.miniDisconnectPill.classList.add('hidden');
      updateMirrorStatus('connected', '镜像中');
      resetMirrorHudTimer();

      if (state.autoCollapsedByStop && (state.layoutMode === 'wallpaper-only' || state.layoutMode === 'video-only')) {
        state.autoCollapsedByStop = false;
        setLayoutMode(state.prevLayoutBeforeStop || 'split');
        showToast('手机已恢复屏幕镜像，已自动切回投屏视图');
      }
    }

    state.frameCounter++;
    const now = performance.now();
    if (now - state.lastFpsCheck >= 1000) {
      state.currentFps = Math.round((state.frameCounter * 1000) / (now - state.lastFpsCheck));
      state.frameCounter = 0;
      state.lastFpsCheck = now;
      const rttPart = state.rttMs > 0 ? ` · ${state.rttMs}ms` : '';
      el.mirrorMetrics.textContent = `${state.currentFps}fps${rttPart}`;
    }
  }

  function decodeAndRenderBlob(blob) {
    state.lastRawBlob = blob;
    if (state.decodingFrame) { state.pendingBlob = blob; return; }
    state.decodingFrame = true;
    const finish = () => {
      state.decodingFrame = false;
      if (state.pendingBlob) { const next = state.pendingBlob; state.pendingBlob = null; decodeAndRenderBlob(next); }
    };
    if (typeof createImageBitmap === 'function') {
      createImageBitmap(blob).then((bmp) => { drawBitmapToMirror(bmp); finish(); }).catch(finish);
    } else {
      const url = URL.createObjectURL(blob);
      const img = new Image();
      img.onload = () => { drawBitmapToMirror(img); URL.revokeObjectURL(url); finish(); };
      img.onerror = () => { URL.revokeObjectURL(url); finish(); };
      img.src = url;
    }
  }

  function stopMirrorStream() {
    clearTimeout(state.wsReconnectTimer);
    if (state.ws) { try { state.ws.close(); } catch (_) {} state.ws = null; }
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
        updateMirrorStatus('connected', 'MJPEG 镜像中');
        resetMirrorHudTimer();
      };
      el.mirrorMjpeg.onerror = () => {
        state.mirrorActive = false;
        el.mirrorStandby.classList.remove('hidden');
        updateMirrorStatus('offline', '等待投屏');
      };
      el.mirrorMjpeg.src = apiUrl(`/stream.mjpeg?t=${Date.now()}${state.authToken ? `&token=${encodeURIComponent(state.authToken)}` : ''}`);
      return;
    }

    el.standbyProtocol.textContent = 'WebSocket 低延迟';
    updateMirrorStatus('connecting', '连接手机中…');
    let ws;
    try { ws = new WebSocket(buildWsUrl()); }
    catch (_) { scheduleReconnect(); return; }
    ws.binaryType = 'blob';
    state.ws = ws;
    let pingInterval = null;

    ws.onopen = () => {
      state.mirrorConnected = true;
      updateMirrorStatus('connected', state.mirrorActive ? '镜像中' : '已连·待镜像');
      el.standbyStateLabel.textContent = '已连接手机，等待开始屏幕镜像';
      scheduleViewportHint(true);
      pingInterval = setInterval(() => {
        if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ type: 'ping', ts: Date.now() }));
      }, 3000);
    };

    ws.onmessage = (evt) => {
      if (typeof evt.data === 'string') handleServerMessage(evt.data);
      else if (evt.data instanceof Blob) {
        routeIncomingFrameBlob(evt.data);
        if (ws.readyState === WebSocket.OPEN) ws.send('{"type":"ack"}');
      }
    };

    ws.onclose = () => {
      clearInterval(pingInterval);
      state.mirrorConnected = false;
      state.mirrorActive = false;
      el.mirrorMetrics.textContent = '';
      el.mirrorBgPausedBanner.classList.add('hidden');
      updateMirrorStatus('offline', '已断联');
      const keepReason = state.playerMode === 'video'
        ? '手机已断联 · 浏览器独立续播当前视频'
        : '手机连接已断开 · 离线壁纸中';
      handleMirrorStoppedOrOffline(keepReason, true);
      scheduleReconnect();
    };

    ws.onerror = () => { try { ws.close(); } catch (_) {} };
  }

  function scheduleReconnect() {
    clearTimeout(state.wsReconnectTimer);
    state.wsReconnectTimer = setTimeout(() => { if (state.transport === 'ws') startMirrorStream(); }, 2000);
  }

  function handleServerMessage(raw) {
    let msg;
    try { msg = JSON.parse(raw); } catch (_) { return; }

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
        state.phoneWidth = msg.width; state.phoneHeight = msg.height;
        if (state.widthMode === 'auto') updateMirrorWidth();
      }
      if (msg.mirrorMode) {
        state.mirrorMode = msg.mirrorMode;
      }
      if (msg.bgVirtualDisplay) {
        state.bgVirtualDisplay = msg.bgVirtualDisplay;
        updateBgVirtualDisplayUi();
      }
      if (typeof msg.capturedContentVisible === 'boolean') {
        state.capturedContentVisible = msg.capturedContentVisible;
        const showBgBanner = msg.mirrorActive !== false && state.mirrorMode !== 'bg_virtual' && !msg.capturedContentVisible;
        el.mirrorBgPausedBanner.classList.toggle('hidden', !showBgBanner);
      }
      if (msg.mirrorActive === false) {
        state.mirrorActive = false;
        el.mirrorMetrics.textContent = '';
        el.mirrorBgPausedBanner.classList.add('hidden');
        updateMirrorStatus('connecting', '待屏幕镜像');
        const reason = state.playerMode === 'video' ? '屏幕镜像已停 · 视频继续播' : '屏幕镜像已停止 · 保持壁纸';
        handleMirrorStoppedOrOffline(reason, false);
      } else if (msg.mirrorMode === 'bg_virtual') {
        const appName = (msg.bgVirtualDisplay && msg.bgVirtualDisplay.activeAppName) || '独立后台屏';
        updateMirrorStatus('connected', `后台流转·${appName}`);
      }
      if (typeof msg.touchControlEnabled === 'boolean') {
        state.touchServiceEnabled = msg.touchControlEnabled;
        updateTouchControlUi();
      }
      if (msg.config) { state.config = { ...state.config, ...msg.config }; syncConfigPills(); }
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

      if (directUrl) {
        try { localStorage.setItem(STORAGE_KEYS.lastDlnaVideo, JSON.stringify({ title: msg.title || '视频直推', directUrl, isHls, savedAt: Date.now() })); } catch (_) {}
      }

      if (state.layoutMode === 'mirror-only' || state.layoutMode === 'wallpaper-only') {
        setLayoutMode(state.mirrorActive ? 'split' : 'video-only');
      }
      showToast(`收到 DLNA 视频直推：${msg.title || '视频'}（独立直连·断联继续播）`);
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

    if (msg.type === 'dlna_command') { handleDlnaCommand(msg); return; }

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

    if (msg.type === 'touch_notice' && msg.message) { showToast(msg.message, 3400); return; }
    if (msg.type === 'launch_result' && msg.message) { showToast(msg.message, 3200); return; }

    if (msg.type === 'play_media' && msg.url) {
      if (state.layoutMode === 'wallpaper-only' || state.layoutMode === 'mirror-only') {
        setLayoutMode(state.mirrorActive ? 'split' : 'video-only');
      }
      showToast(`手机推送播放：${msg.title || '视频流'}`);
      playTrack({
        id: `push_${Date.now()}`,
        title: msg.title || '手机推送视频',
        url: msg.url,
        sourceLabel: msg.isLive ? '手机推送直播' : '手机推送',
        isLive: !!msg.isLive,
      });
      if (msg.saveToPlaylist) loadStreamsFromServer();
      return;
    }

    if (msg.type === 'dlna_saved_updated') {
      loadSavedDlnaStreams();
      return;
    }

    if (msg.type === 'apps_updated') {
      loadCarLinkApps();
      if (state.installedAppsLoaded) loadAllInstalledApps();
      return;
    }

    if (msg.type === 'playlist_updated') {
      loadStreamsFromServer(); loadPhoneMedia(); loadPhoneWallpapers(); loadSavedDlnaStreams();
    }
  }

  // ==================== Multi-Slot Binary Frame Demuxer & Canvas Engine (Slots 1..3) ====================
  function routeIncomingFrameBlob(blob) {
    if (!blob || blob.size < 16) return;
    blob.slice(0, 8).arrayBuffer().then((buf) => {
      const hdr = new Uint8Array(buf);
      // Secondary slot packet starts with 4-byte ASCII magic "CLVD" (0x43 0x4C 0x56 0x44) + slotId byte
      if (hdr.length >= 8 && hdr[0] === 0x43 && hdr[1] === 0x4C && hdr[2] === 0x56 && hdr[3] === 0x44) {
        const slotId = hdr[4];
        if (slotId >= 1 && slotId <= 3) {
          decodeAndRenderSlotBlob(slotId, blob.slice(8));
          return;
        }
      }
      decodeAndRenderBlob(blob);
    }).catch(() => decodeAndRenderBlob(blob));
  }

  function decodeAndRenderSlotBlob(slotId, jpegBlob) {
    const slot = state.slotStreams[slotId];
    if (!slot) return;
    if (slot.decoding) { slot.pendingBlob = jpegBlob; return; }
    slot.decoding = true;
    const finish = () => {
      slot.decoding = false;
      if (slot.pendingBlob) {
        const next = slot.pendingBlob;
        slot.pendingBlob = null;
        decodeAndRenderSlotBlob(slotId, next);
      }
    };
    const draw = (bmp) => {
      const canvas = document.querySelector(`.slot-canvas[data-slot-canvas="${slotId}"]`);
      if (!canvas) { if (bmp.close) bmp.close(); return; }
      const bw = bmp.width, bh = bmp.height;
      let resized = false;
      if (canvas.width !== bw || canvas.height !== bh) {
        canvas.width = bw;
        canvas.height = bh;
        slot.width = bw;
        slot.height = bh;
        resized = true;
      }
      const ctx = canvas.getContext('2d', { alpha: false });
      if (ctx) {
        ctx.imageSmoothingEnabled = true;
        ctx.imageSmoothingQuality = 'high';
        ctx.drawImage(bmp, 0, 0, bw, bh);
      }
      if (bmp.close) bmp.close();
      if (resized) {
        layoutSecondarySlotCanvas(slotId);
        const resEl = document.querySelector(`.slot-live-res[data-slot-res="${slotId}"]`);
        if (resEl) resEl.textContent = `${bw}×${bh}`;
      }
      if (!slot.active) {
        slot.active = true;
        syncSecondarySlotCardUi(slotId);
      }
    };
    if (typeof createImageBitmap === 'function') {
      createImageBitmap(jpegBlob).then((bmp) => { draw(bmp); finish(); }).catch(finish);
    } else {
      const url = URL.createObjectURL(jpegBlob);
      const img = new Image();
      img.onload = () => { draw(img); URL.revokeObjectURL(url); finish(); };
      img.onerror = () => { URL.revokeObjectURL(url); finish(); };
      img.src = url;
    }
  }

  function layoutSecondarySlotCanvas(slotId) {
    const vp = document.querySelector(`.slot-live-viewport[data-slot-viewport="${slotId}"]`);
    const canvas = document.querySelector(`.slot-canvas[data-slot-canvas="${slotId}"]`);
    if (!vp || !canvas) return;
    const vw = vp.clientWidth, vh = vp.clientHeight;
    const cw = canvas.width, ch = canvas.height;
    if (vw <= 0 || vh <= 0 || cw <= 0 || ch <= 0) return;
    const scale = Math.min(vw / cw, vh / ch);
    canvas.style.width = `${Math.max(1, Math.round(cw * scale))}px`;
    canvas.style.height = `${Math.max(1, Math.round(ch * scale))}px`;
  }

  function layoutAllSecondarySlots() {
    [1, 2, 3].forEach((sid) => layoutSecondarySlotCanvas(sid));
  }

  function getBgSlotMeta(slotId) {
    const vd = state.bgVirtualDisplay || {};
    const list = Array.isArray(vd.slots) ? vd.slots : [];
    return list.find((s) => Number(s.slotId) === Number(slotId)) || null;
  }

  function syncSecondarySlotCardUi(slotId) {
    const card = document.querySelector(`.slot-module-card[data-slot="${slotId}"]`);
    if (!card) return;
    const meta = getBgSlotMeta(slotId);
    const isLive = !!(meta && meta.active);
    const slotState = state.slotStreams[slotId];
    if (slotState) slotState.active = isLive;

    card.classList.toggle('is-live', isLive);
    const idleView = card.querySelector('.slot-idle-view');
    const liveView = card.querySelector('.slot-live-view');
    if (idleView) idleView.classList.toggle('hidden', isLive);
    if (liveView) liveView.classList.toggle('hidden', !isLive);

    const nameEl = card.querySelector(`.slot-live-name[data-slot-name="${slotId}"]`);
    const resEl = card.querySelector(`.slot-live-res[data-slot-res="${slotId}"]`);
    if (nameEl) nameEl.textContent = (meta && meta.activeAppName) || `流转模块 ${slotId + 1}`;
    if (resEl && meta && meta.width > 0 && meta.height > 0) {
      resEl.textContent = `${meta.width}×${meta.height}`;
    }

    if (!isLive && state.zoomedSlotId === slotId) {
      setZoomedSlot(-1, true);
    }
    if (isLive) {
      requestAnimationFrame(() => {
        layoutSecondarySlotCanvas(slotId);
        scheduleSlotViewportHint(slotId, false);
      });
    }
  }

  function setZoomedSlot(slotId, silent = false) {
    const prev = state.zoomedSlotId;
    state.zoomedSlotId = slotId;
    [1, 2, 3].forEach((sid) => {
      const card = document.querySelector(`.slot-module-card[data-slot="${sid}"]`);
      if (!card) return;
      const zoomed = sid === slotId;
      card.classList.toggle('is-zoomed', zoomed);
      const btn = card.querySelector('.slot-zoom-btn');
      if (btn) {
        btn.textContent = zoomed ? '⤢' : '⛶';
        btn.title = zoomed ? '退出全屏返回首页模块' : '全屏放大此应用（自动切高清分辨率）';
      }
    });
    document.body.classList.toggle('slot-zoomed', slotId > 0);
    requestAnimationFrame(() => {
      layoutAllSecondarySlots();
      if (slotId > 0) {
        scheduleSlotViewportHint(slotId, true);
        if (!silent) showToast(`已全屏放大模块 ${slotId + 1}（高清分辨率同步中）`);
      } else if (prev > 0) {
        scheduleSlotViewportHint(prev, true);
      }
    });
  }

  function toggleZoomSlot(slotId) {
    if (state.zoomedSlotId === slotId) setZoomedSlot(-1);
    else setZoomedSlot(slotId);
  }

  function computeSlotTargetPhysSize(vw, vh, isFullscreen, slotId = 0) {
    const dpr = clamp(window.devicePixelRatio || 1, 1, 2);
    let physW = Math.round(vw * dpr);
    let physH = Math.round(vh * dpr);

    // Fix Module 2/3 auto-landscape bug:
    // When secondary modules (slots 1..3) are docked in homepage, respect their orientation mode (default: portrait)
    // so 2-column wide cards NEVER force phone apps into broken landscape until module 4 is opened!
    if (slotId >= 1 && !isFullscreen) {
      const orient = state.slotOrientations[slotId] || 'portrait';
      if (orient === 'portrait') {
        const targetH = clamp(Math.max(physH, 1080), 960, 1440);
        const targetW = clamp(Math.round(targetH * (9 / 16)), 540, 820);
        return { physW: targetW & ~1, physH: targetH & ~1 };
      }
      if (orient === 'landscape') {
        const targetW = clamp(Math.max(physW, 1280), 960, 1440);
        const targetH = clamp(Math.round(targetW * (9 / 16)), 540, 820);
        return { physW: targetW & ~1, physH: targetH & ~1 };
      }
    }

    // Boost fullscreen Auto resolution to >= 1920px long side so 1080p/2K car screens with DPR=1 stay razor-sharp!
    if (isFullscreen && state.config.maxSide === 0) {
      const longSide = Math.max(physW, physH);
      if (longSide > 0 && longSide < 1920) {
        const boost = 1920 / longSide;
        physW = Math.round(physW * boost);
        physH = Math.round(physH * boost);
      }
    }
    return { physW: physW & ~1, physH: physH & ~1 };
  }

  function syncSlotOrientationBtn(slotId) {
    const btn = document.querySelector(`.slot-orient-btn[data-slot="${slotId}"]`);
    if (!btn) return;
    const mode = state.slotOrientations[slotId] || 'portrait';
    btn.textContent = mode === 'portrait' ? '竖屏' : (mode === 'landscape' ? '横屏' : '自适应');
  }

  function cycleSlotOrientation(slotId) {
    const order = ['portrait', 'landscape', 'auto'];
    const cur = state.slotOrientations[slotId] || 'portrait';
    const next = order[(order.indexOf(cur) + 1) % order.length];
    state.slotOrientations[slotId] = next;
    try { localStorage.setItem(STORAGE_KEYS.slotOrientations, JSON.stringify(state.slotOrientations)); } catch (_) {}
    syncSlotOrientationBtn(slotId);
    scheduleSlotViewportHint(slotId, true);
    const label = next === 'portrait' ? '竖屏锁定（防止自动横屏）' : (next === 'landscape' ? '横屏模式' : '跟随模块宽高自适应');
    showToast(`模块 ${slotId + 1} 已切换：${label}`);
  }

  function setSlotCardMode(slotId, mode) {
    const m = mode === 'widget' ? 'widget' : 'apps';
    state.slotModes[slotId] = m;
    try { localStorage.setItem(STORAGE_KEYS.slotModes, JSON.stringify(state.slotModes)); } catch (_) {}
    const card = document.querySelector(`.slot-module-card[data-slot="${slotId}"]`);
    if (!card) return;
    card.querySelectorAll('.slot-mode-tab').forEach((t) => t.classList.toggle('active', t.dataset.mode === m));
    const grid = card.querySelector(`.slot-quick-grid[data-slot-grid="${slotId}"]`);
    const wp = card.querySelector(`.slot-widget-pane[data-slot-widget="${slotId}"]`);
    if (grid) grid.classList.toggle('hidden', m !== 'apps');
    if (wp) wp.classList.toggle('hidden', m !== 'widget');
    if (m === 'widget') renderSlotWidget(slotId);
  }

  function setSlotWidgetType(slotId, type) {
    state.slotWidgets[slotId] = type;
    try { localStorage.setItem(STORAGE_KEYS.slotWidgets, JSON.stringify(state.slotWidgets)); } catch (_) {}
    renderSlotWidget(slotId);
  }

  function renderAllSlotWidgets() {
    [1, 2, 3].forEach((sid) => {
      if (state.slotModes[sid] === 'widget') renderSlotWidget(sid);
    });
  }

  function renderSlotWidget(slotId) {
    const pane = document.querySelector(`.slot-widget-pane[data-slot-widget="${slotId}"]`);
    if (!pane) return;
    const wType = state.slotWidgets[slotId] || 'music';
    const isOff = !!(state.bgVirtualDisplay && state.bgVirtualDisplay.physicalScreenOff);
    const activeCount = Number((state.bgVirtualDisplay && state.bgVirtualDisplay.activeCount) || 0);
    const now = new Date();
    const timeStr = `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`;
    const week = ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六'][now.getDay()];
    const dateStr = `${now.getMonth() + 1}月${now.getDate()}日 ${week}`;

    const typeChips = [
      { id: 'music', label: '🎵 音乐控制' },
      { id: 'controls', label: '⚡ 车机中控' },
      { id: 'clock', label: '🕒 仪表时钟' },
      { id: 'shortcuts', label: '🧭 快捷导航' },
    ].map((c) => `<button class="widget-type-chip ${wType === c.id ? 'active' : ''}" data-wslot="${slotId}" data-wtype="${c.id}">${c.label}</button>`).join('');

    let bodyHtml = '';
    if (wType === 'music') {
      bodyHtml = `
        <div class="widget-music-row">
          <button class="widget-big-btn" data-wact="music_prev"><span>⏮</span><small>上一曲</small></button>
          <button class="widget-big-btn primary" data-wact="music_play"><span>⏯</span><small>播/停</small></button>
          <button class="widget-big-btn" data-wact="music_next"><span>⏭</span><small>下一曲</small></button>
          <button class="widget-big-btn" data-wact="music_mute"><span>🔇</span><small>静音</small></button>
        </div>
        <div class="widget-grid-3">
          <button class="widget-big-btn" data-wlaunch="com.tencent.qqmusic" data-wname="QQ音乐">QQ音乐</button>
          <button class="widget-big-btn" data-wlaunch="com.netease.cloudmusic" data-wname="网易云">网易云</button>
          <button class="widget-big-btn" data-wlaunch="com.luna.music" data-wname="汽水音乐">汽水音乐</button>
        </div>`;
    } else if (wType === 'clock') {
      bodyHtml = `
        <div class="widget-clock-face">
          <div class="widget-clock-time" data-widget-clock="${slotId}">${timeStr}</div>
          <div class="widget-clock-sub" data-widget-date="${slotId}">${dateStr}</div>
        </div>
        <div class="widget-stats-row">
          <div class="widget-stat-chip"><strong>${state.mirrorConnected ? '在线' : '离线'}</strong>手机状态</div>
          <div class="widget-stat-chip"><strong>${activeCount}/4</strong>并发屏</div>
          <div class="widget-stat-chip"><strong>${state.rttMs > 0 ? state.rttMs + 'ms' : '--'}</strong>延迟</div>
        </div>`;
    } else if (wType === 'shortcuts') {
      const topApps = state.carLinkApps.filter((a) => a.installed && a.id !== 'carwith').slice(0, 6);
      bodyHtml = topApps.length
        ? `<div class="widget-grid-3">${topApps.map((a) => `<button class="widget-big-btn" data-wlaunch="${escapeHtml(a.packageName)}" data-wname="${escapeHtml(a.name)}">${escapeHtml(a.name.slice(0, 6))}</button>`).join('')}</div>`
        : `<div class="empty-hint compact-hint">点顶部「+ 添加App」加入导航与常用应用</div>`;
    } else {
      bodyHtml = `
        <div class="widget-grid-2">
          <button class="widget-big-btn ${isOff ? 'active' : ''}" data-wact="screen_off">${isOff ? '☀ 点亮手机' : '🌙 手机息屏'}</button>
          <button class="widget-big-btn" data-wact="theme">${state.theme === 'dark' ? '☀ 切日间' : '☾ 切夜间'}</button>
          <button class="widget-big-btn" data-wact="toggle_player">${state.homePlayerHidden ? '显示播放空间' : '隐藏播放空间'}</button>
          <button class="widget-big-btn" data-wact="collapse_modules">🖼 只看壁纸</button>
          <button class="widget-big-btn" data-wact="fullscreen">⛶ 整页全屏</button>
          <button class="widget-big-btn" data-wact="settings">⚙ 尺寸/PPI</button>
        </div>`;
    }

    pane.innerHTML = `<div class="widget-type-bar">${typeChips}</div><div class="widget-body">${bodyHtml}</div>`;

    pane.querySelectorAll('.widget-type-chip').forEach((btn) => {
      btn.addEventListener('click', () => setSlotWidgetType(slotId, btn.dataset.wtype));
    });
    pane.querySelectorAll('[data-wact]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const act = btn.dataset.wact;
        if (act === 'music_prev') { sendPhoneMediaAction('prev'); showToast('手机音乐：上一曲'); }
        else if (act === 'music_play') { sendPhoneMediaAction('play_pause'); showToast('手机音乐：播放/暂停'); }
        else if (act === 'music_next') { sendPhoneMediaAction('next'); showToast('手机音乐：下一曲'); }
        else if (act === 'music_mute') { sendPhoneMediaAction('mute'); showToast('手机音乐：静音切换'); }
        else if (act === 'screen_off') togglePhoneScreenOff();
        else if (act === 'theme') { applyTheme(state.theme === 'dark' ? 'light' : 'dark'); renderAllSlotWidgets(); }
        else if (act === 'toggle_player') { toggleHomePlayerSpace(); renderAllSlotWidgets(); }
        else if (act === 'collapse_modules') toggleHomeModulesCollapsed(true);
        else if (act === 'fullscreen') togglePageFullscreen();
        else if (act === 'settings') el.btnRailSettings.click();
      });
    });
    pane.querySelectorAll('[data-wlaunch]').forEach((btn) => {
      btn.addEventListener('click', () => {
        launchPhoneApp(btn.dataset.wlaunch, btn.dataset.wname, slotId, true);
      });
    });
  }

  function scheduleSlotViewportHint(slotId, immediate = false) {
    const meta = getBgSlotMeta(slotId);
    const slot = state.slotStreams[slotId];
    if (!meta || !meta.active || !slot) return;
    clearTimeout(slot.vpTimer);
    const sendNow = () => {
      if (!state.ws || state.ws.readyState !== WebSocket.OPEN) return;
      const vp = document.querySelector(`.slot-live-viewport[data-slot-viewport="${slotId}"]`);
      if (!vp) return;
      const vw = vp.clientWidth, vh = vp.clientHeight;
      if (vw < 120 || vh < 120) return;
      const isFs = state.zoomedSlotId === slotId;
      const { physW, physH } = computeSlotTargetPhysSize(vw, vh, isFs, slotId);
      if (!immediate && Math.abs(physW - slot.lastVpW) < 28 && Math.abs(physH - slot.lastVpH) < 28) return;
      slot.lastVpW = physW;
      slot.lastVpH = physH;
      sendWsCommand({ type: 'viewport_size', slotId, width: physW, height: physH, fullscreen: isFs });
    };
    if (immediate) sendNow();
    else slot.vpTimer = setTimeout(sendNow, 340);
  }

  function scheduleAllActiveSlotHints(immediate = false) {
    [1, 2, 3].forEach((sid) => scheduleSlotViewportHint(sid, immediate));
  }

  function setupSecondarySlotsInteraction() {
    [1, 2, 3].forEach((slotId) => {
      const vp = document.querySelector(`.slot-live-viewport[data-slot-viewport="${slotId}"]`);
      const canvas = document.querySelector(`.slot-canvas[data-slot-canvas="${slotId}"]`);
      const rippleLayer = document.querySelector(`.slot-ripple-layer[data-slot-ripple="${slotId}"]`);
      if (!vp || !canvas) return;

      let activePid = null, downTime = 0, startX = 0, startY = 0, points = [];

      const mapPoint = (cx, cy) => {
        const rect = canvas.getBoundingClientRect();
        if (rect.width <= 0 || rect.height <= 0) return null;
        const u = (cx - rect.left) / rect.width;
        const v = (cy - rect.top) / rect.height;
        if (u < 0 || u > 1 || v < 0 || v > 1) return null;
        return { x: clamp(u, 0, 1), y: clamp(v, 0, 1) };
      };

      const spawnRipple = (cx, cy) => {
        if (!rippleLayer) return;
        const rect = vp.getBoundingClientRect();
        const dot = document.createElement('div');
        dot.className = 'touch-ripple';
        dot.style.left = `${cx - rect.left}px`;
        dot.style.top = `${cy - rect.top}px`;
        rippleLayer.appendChild(dot);
        setTimeout(() => dot.remove(), 420);
      };

      vp.addEventListener('pointerdown', (e) => {
        if (e.button !== undefined && e.button !== 0) return;
        const norm = mapPoint(e.clientX, e.clientY);
        if (!norm) return;
        activePid = e.pointerId;
        downTime = performance.now();
        startX = e.clientX;
        startY = e.clientY;
        points = [norm];
        spawnRipple(e.clientX, e.clientY);
        try { vp.setPointerCapture(e.pointerId); } catch (_) {}
      });

      vp.addEventListener('pointermove', (e) => {
        if (activePid === null || e.pointerId !== activePid) return;
        const norm = mapPoint(e.clientX, e.clientY);
        if (!norm) return;
        const last = points[points.length - 1];
        if (!last || Math.hypot(norm.x - last.x, norm.y - last.y) >= 0.012) {
          if (points.length < 36) points.push(norm);
        }
      });

      const onUp = (e) => {
        if (activePid === null || e.pointerId !== activePid) return;
        activePid = null;
        const endNorm = mapPoint(e.clientX, e.clientY);
        if (endNorm) points.push(endNorm);
        const elapsed = Math.max(40, Math.round(performance.now() - downTime));
        const dist = Math.hypot(e.clientX - startX, e.clientY - startY);
        if (dist < 10 || points.length < 2) {
          const pt = points[0];
          sendWsCommand({
            type: 'touch_tap',
            slotId,
            x: Number(pt.x.toFixed(4)),
            y: Number(pt.y.toFixed(4)),
            duration: elapsed >= 380 ? Math.min(1200, elapsed) : 55,
          });
        } else {
          sendWsCommand({
            type: 'touch_swipe',
            slotId,
            points: points.map((p) => ({ x: Number(p.x.toFixed(4)), y: Number(p.y.toFixed(4)) })),
            duration: clamp(elapsed, 80, 1200),
          });
          spawnRipple(e.clientX, e.clientY);
        }
        points = [];
      };

      vp.addEventListener('pointerup', onUp);
      vp.addEventListener('pointercancel', onUp);
    });

    // Slot Card Action Buttons
    document.querySelectorAll('.slot-open-picker-btn, .slot-switch-btn').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const sid = parseInt(btn.dataset.slot, 10) || 1;
        openCarLinkModal(sid, btn.classList.contains('slot-open-picker-btn') ? 'curated' : 'curated');
      });
    });

    document.querySelectorAll('.slot-orient-btn').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const sid = parseInt(btn.dataset.slot, 10) || 1;
        cycleSlotOrientation(sid);
      });
    });

    document.querySelectorAll('.slot-mode-tab').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const sid = parseInt(btn.dataset.slot, 10) || 1;
        setSlotCardMode(sid, btn.dataset.mode);
      });
    });

    [1, 2, 3].forEach((sid) => {
      syncSlotOrientationBtn(sid);
      setSlotCardMode(sid, state.slotModes[sid] || 'apps');
    });

    document.querySelectorAll('.slot-back-btn').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const sid = parseInt(btn.dataset.slot, 10) || 1;
        sendWsCommand({ type: 'nav_key', slotId: sid, key: 'back' });
      });
    });

    document.querySelectorAll('.slot-zoom-btn').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const sid = parseInt(btn.dataset.slot, 10) || 1;
        toggleZoomSlot(sid);
      });
    });

    document.querySelectorAll('.slot-stop-btn').forEach((btn) => {
      btn.addEventListener('click', async (e) => {
        e.stopPropagation();
        const sid = parseInt(btn.dataset.slot, 10) || 1;
        try {
          const resp = await authFetch(apiUrl('/api/vdisplay/stop'), {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ slotId: sid }),
          });
          const data = await resp.json().catch(() => ({}));
          if (data.bgVirtualDisplay) {
            state.bgVirtualDisplay = data.bgVirtualDisplay;
            updateBgVirtualDisplayUi();
          }
          showToast(`已停止流转模块 ${sid + 1}`);
        } catch (_) {}
      });
    });
  }

  // ==================== Auto Viewport Resolution Sync (Slot 0 High-Res Fix!) ====================
  function scheduleViewportHint(immediate = false) {
    if (state.layoutMode === 'video-only' || state.layoutMode === 'wallpaper-only') return;
    clearTimeout(state.viewportReportTimer);
    const sendNow = () => {
      if (!state.ws || state.ws.readyState !== WebSocket.OPEN) return;
      const vw = el.mirrorViewport.clientWidth, vh = el.mirrorViewport.clientHeight;
      if (vw < 120 || vh < 120) return;
      const rotated = state.mirrorRotation % 180 !== 0;
      const rawW = rotated ? vh : vw;
      const rawH = rotated ? vw : vh;
      const isFs = state.layoutMode === 'mirror-only';
      const { physW, physH } = computeSlotTargetPhysSize(rawW, rawH, isFs, 0);
      if (!immediate && Math.abs(physW - state.lastReportedVpW) < 20 && Math.abs(physH - state.lastReportedVpH) < 20) return;
      state.lastReportedVpW = physW; state.lastReportedVpH = physH;
      sendWsCommand({ type: 'viewport_size', slotId: 0, width: physW, height: physH, fullscreen: isFs });
    };
    if (immediate) sendNow();
    else state.viewportReportTimer = setTimeout(sendNow, 320);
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

    const isPureFull = state.layoutMode === 'wallpaper-only' || state.layoutMode === 'video-only';
    el.btnMiniRestoreSplit.classList.toggle('hidden', !isPureFull);

    if (state.disconnectDismissed || state.disconnectMode === 'hidden') {
      el.mirrorStandby.classList.add('hidden');
      el.miniDisconnectPill.classList.add('hidden');
      resetMirrorHudTimer();
      return;
    }

    if (state.disconnectMode === 'auto') {
      el.mirrorStandby.classList.add('hidden');
      el.miniDisconnectPill.classList.remove('hidden');
      resetMirrorHudTimer();
      state.disconnectAutoHideTimer = setTimeout(() => {
        if (!state.mirrorActive && state.disconnectMode === 'auto') {
          el.miniDisconnectPill.classList.add('hidden');
          state.disconnectDismissed = true;
        }
      }, 4000);
      return;
    }

    if (state.disconnectMode === 'mini' || isPureFull) {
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
    if (reasonChanged) state.disconnectDismissed = false;

    // Never auto-collapse the restored modular homepage away from the user!
    if (state.autoWallpaperOnStop && state.hadLiveFrame && state.layoutMode === 'split') {
      state.prevLayoutBeforeStop = state.layoutMode;
      state.autoCollapsedByStop = true;
      setLayoutMode(state.playerMode === 'video' ? 'video-only' : 'wallpaper-only');
    }
    applyDisconnectPromptUi();
  }

  // ==================== Reverse Touch Control & CarLink / Phone Music Modal ====================
  function updateTouchControlUi() {
    const active = state.touchServiceEnabled && state.touchInteractive;
    el.mirrorViewport.classList.toggle('touch-ready', active);
    el.btnToggleTouch.classList.toggle('touch-on', active);

    if (!state.touchServiceEnabled) {
      el.touchBtnLabel.textContent = '待授权';
      el.carLinkTouchBadge.textContent = '提示：手机开启「无障碍」可反向点滑；小米开启「后台弹出」可远程拉起 CarWith';
    } else if (state.touchInteractive) {
      el.touchBtnLabel.textContent = '触控开';
      el.carLinkTouchBadge.textContent = '反向触控已就绪 · 点击下方直接启动手机车联或导航';
    } else {
      el.touchBtnLabel.textContent = '触控关';
      el.carLinkTouchBadge.textContent = '反向触控已临时暂停（点投屏底部「触控」恢复）';
    }
  }

  function sendWsCommand(payload) {
    if (state.ws && state.ws.readyState === WebSocket.OPEN) {
      state.ws.send(JSON.stringify(payload));
      return true;
    }
    return false;
  }

  function sendPhoneMediaAction(action) {
    if (!sendWsCommand({ type: 'phone_media', action })) {
      fetch(apiUrl('/api/phone/media'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ action }),
      }).catch(() => {});
    }
  }

  function spawnTouchRipple(clientX, clientY) {
    const rect = el.mirrorViewport.getBoundingClientRect();
    const dot = document.createElement('div');
    dot.className = 'touch-ripple';
    dot.style.left = `${clientX - rect.left}px`;
    dot.style.top = `${clientY - rect.top}px`;
    el.touchRippleLayer.appendChild(dot);
    setTimeout(() => dot.remove(), 440);
  }

  function mapClientPointToPhoneNormalized(clientX, clientY) {
    const target = state.transport === 'mjpeg' ? el.mirrorMjpeg : el.mirrorCanvas;
    const rect = target.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return null;
    const u = (clientX - rect.left) / rect.width;
    const v = (clientY - rect.top) / rect.height;
    if (u < 0 || u > 1 || v < 0 || v > 1) return null;
    const rot = state.mirrorRotation % 360;
    let nx = u, ny = v;
    if (rot === 90) { nx = v; ny = 1 - u; }
    else if (rot === 180) { nx = 1 - u; ny = 1 - v; }
    else if (rot === 270) { nx = 1 - v; ny = u; }
    return { x: clamp(nx, 0, 1), y: clamp(ny, 0, 1) };
  }

  function setupMirrorReverseTouch() {
    let activePointerId = null, downTime = 0, startClientX = 0, startClientY = 0, points = [];

    const onDown = (e) => {
      if (!el.mirrorMoreMenu.classList.contains('hidden')) {
        closeMirrorMoreMenu(); resetMirrorHudTimer(); return;
      }
      if (e.target.closest('.panel-hud') || e.target.closest('.mirror-edge-reveal') || e.target.closest('.mirror-standby')) return;
      if (e.button !== undefined && e.button !== 0) return;

      if (!state.mirrorActive || !state.touchInteractive || !state.touchServiceEnabled) {
        if (state.mirrorHudVisible) hideMirrorHud();
        else showMirrorHud(true);
        return;
      }

      const norm = mapClientPointToPhoneNormalized(e.clientX, e.clientY);
      if (!norm) {
        if (state.mirrorHudVisible) hideMirrorHud();
        else showMirrorHud(true);
        return;
      }

      activePointerId = e.pointerId; downTime = performance.now();
      startClientX = e.clientX; startClientY = e.clientY; points = [norm];
      spawnTouchRipple(e.clientX, e.clientY);
      if (el.mirrorViewport.setPointerCapture) { try { el.mirrorViewport.setPointerCapture(e.pointerId); } catch (_) {} }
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
        sendWsCommand({ type: 'touch_tap', x: Number(pt.x.toFixed(4)), y: Number(pt.y.toFixed(4)), duration: elapsed >= 380 ? Math.min(1200, elapsed) : 55 });
      } else {
        sendWsCommand({ type: 'touch_swipe', points: points.map((p) => ({ x: Number(p.x.toFixed(4)), y: Number(p.y.toFixed(4)) })), duration: clamp(elapsed, 80, 1200) });
        spawnTouchRipple(e.clientX, e.clientY);
      }
      points = [];
    };

    el.mirrorViewport.addEventListener('pointerdown', onDown);
    el.mirrorViewport.addEventListener('pointermove', onMove);
    el.mirrorViewport.addEventListener('pointerup', onUpOrCancel);
    el.mirrorViewport.addEventListener('pointercancel', onUpOrCancel);
  }

  function updateBgVirtualDisplayUi() {
    const vd = state.bgVirtualDisplay || {};
    const active = !!vd.active;
    const activeCount = Number(vd.activeCount || (Array.isArray(vd.slots) ? vd.slots.filter((s) => s.active).length : (active ? 1 : 0)));
    const maxSlots = Number(vd.maxSlots || 4);

    if (el.homeSlotStatusPill) {
      el.homeSlotStatusPill.textContent = activeCount > 0
        ? `并发流转中 · ${activeCount}/${maxSlots} 屏`
        : (vd.shizukuGranted ? `Shizuku 已就绪 · 0/${maxSlots} 屏` : '并发流转 · 待授权 Shizuku');
    }

    if (el.bgVdStatusChip) {
      el.bgVdStatusChip.classList.toggle('active', active || !!vd.shizukuGranted);
      if (activeCount > 0) {
        el.bgVdStatusChip.textContent = `并发运行 ${activeCount}/${maxSlots} 屏 · 主屏 ${vd.activeAppName || '独立运行'}`;
      } else if (vd.shizukuGranted) {
        el.bgVdStatusChip.textContent = 'Shizuku 已就绪 · 可同时流转最多 4 个应用到首页模块';
      } else if (vd.shizukuRunning) {
        el.bgVdStatusChip.textContent = '请在手机 App 点「点此授权Shizuku」';
      } else {
        el.bgVdStatusChip.textContent = '需先在手机端启动并授权 Shizuku';
      }
    }
    if (el.btnStopBgVd) el.btnStopBgVd.classList.toggle('hidden', !active);
    if (el.btnCarLinkModeBg) el.btnCarLinkModeBg.classList.toggle('primary', state.carLinkLaunchMode === 'bg');
    if (el.btnCarLinkModeFg) el.btnCarLinkModeFg.classList.toggle('primary', state.carLinkLaunchMode === 'fg');

    document.querySelectorAll('.slot-target-btn').forEach((btn) => {
      const sid = parseInt(btn.dataset.targetSlot, 10);
      const slotMeta = getBgSlotMeta(sid);
      btn.classList.toggle('primary', state.selectedTargetSlot === sid);
      const baseLabel = sid === 0 ? '模块1(左)' : `模块${sid + 1}`;
      btn.textContent = slotMeta && slotMeta.active && slotMeta.activeAppName
        ? `${baseLabel}·${slotMeta.activeAppName.slice(0, 4)}`
        : baseLabel;
    });

    [1, 2, 3].forEach((sid) => syncSecondarySlotCardUi(sid));
    applyHomeWorkspacePrefs();
  }

  function openCarLinkModal(targetSlot = null, initialTab = 'curated') {
    if (typeof targetSlot === 'number' && targetSlot >= 0 && targetSlot <= 3) {
      state.selectedTargetSlot = targetSlot;
    }
    state.carLinkTab = initialTab === 'all' ? 'all' : 'curated';
    shrinkMasterRailToOrb();
    closeWallpaperRightPanel();
    closeMirrorMoreMenu();
    syncCarLinkTabUi();
    updateBgVirtualDisplayUi();
    el.carLinkModal.classList.remove('hidden');
    loadCarLinkApps();
    if (state.carLinkTab === 'all') {
      loadAllInstalledApps();
    }
  }

  function syncCarLinkTabUi() {
    if (el.btnCarLinkTabCurated) el.btnCarLinkTabCurated.classList.toggle('active', state.carLinkTab === 'curated');
    if (el.btnCarLinkTabAll) el.btnCarLinkTabAll.classList.toggle('active', state.carLinkTab === 'all');
  }

  async function loadCarLinkApps() {
    try {
      const resp = await authFetch(apiUrl('/api/carlink/apps'));
      if (!resp.ok) throw new Error('HTTP ' + resp.status);
      const list = await resp.json();
      state.carLinkApps = Array.isArray(list) ? list : [];
    } catch (_) { state.carLinkApps = []; }
    renderCarLinkApps();
    renderHomepageSlotQuickGrids();
  }

  async function loadAllInstalledApps() {
    if (el.carLinkAppGrid && state.carLinkTab === 'all' && !state.installedAppsLoaded) {
      el.carLinkAppGrid.innerHTML = '<div class="empty-hint">正在读取手机全部已装应用…</div>';
    }
    try {
      const resp = await authFetch(apiUrl('/api/apps/installed'));
      if (!resp.ok) throw new Error('HTTP ' + resp.status);
      const list = await resp.json();
      state.installedApps = Array.isArray(list) ? list : [];
      state.installedAppsLoaded = true;
    } catch (_) {
      state.installedApps = [];
    }
    renderCarLinkApps();
  }

  async function togglePinCustomApp(packageName, currentlyPinned, appName) {
    try {
      const resp = await authFetch(apiUrl('/api/apps/custom'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ action: currentlyPinned ? 'remove' : 'add', packageName }),
      });
      const data = await resp.json().catch(() => ({}));
      if (data.ok) {
        if (Array.isArray(data.apps)) state.carLinkApps = data.apps;
        state.installedApps.forEach((a) => {
          if (a.packageName === packageName) a.pinned = !currentlyPinned;
        });
        renderCarLinkApps();
        renderHomepageSlotQuickGrids();
        showToast(currentlyPinned ? `已移除流转应用「${appName}」` : `已添加「${appName}」到首页可流转列表`);
      }
    } catch (_) {
      showToast('更新应用列表失败，请检查局域网连接');
    }
  }

  function renderAppIconHtml(app, imgClass = '') {
    const fallback = escapeHtml(app.iconText || '应');
    if (app.installed && app.iconUrl) {
      const src = apiUrl(app.iconUrl + (state.authToken ? `&token=${encodeURIComponent(state.authToken)}` : ''));
      return `<img class="${imgClass}" src="${escapeHtml(src)}" alt="" loading="lazy" onerror="this.remove()" /><span>${fallback}</span>`;
    }
    return `<span>${fallback}</span>`;
  }

  function renderHomepageSlotQuickGrids() {
    const installed = state.carLinkApps.filter((a) => a.installed && a.id !== 'carwith');
    [1, 2, 3].forEach((sid) => {
      const grid = document.querySelector(`.slot-quick-grid[data-slot-grid="${sid}"]`);
      if (!grid) return;
      if (!installed.length) {
        grid.innerHTML = '<div class="empty-hint compact-hint">点右上角「+ 选全部App」或顶部「+ 添加App」添加手机应用</div>';
        return;
      }
      grid.innerHTML = installed.slice(0, 18).map((app) => {
        const iconUrl = app.iconUrl ? apiUrl(app.iconUrl + (state.authToken ? `&token=${encodeURIComponent(state.authToken)}` : '')) : '';
        return `
        <button class="slot-app-chip" data-slot="${sid}" data-pkg="${escapeHtml(app.packageName)}" data-name="${escapeHtml(app.name)}" title="在模块 ${sid + 1} 后台流转 ${escapeHtml(app.name)}">
          <span class="slot-app-icon-wrap" style="background:${escapeHtml(app.accentHex || '#3b82f6')}">
            ${iconUrl ? `<img class="slot-app-icon-img" src="${escapeHtml(iconUrl)}" alt="" loading="lazy" onerror="this.style.display='none'" />` : escapeHtml(app.iconText || '应')}
          </span>
          <span class="slot-app-label">${app.pinned ? '★ ' : ''}${escapeHtml(app.name)}</span>
        </button>`;
      }).join('');

      grid.querySelectorAll('.slot-app-chip').forEach((btn) => {
        btn.addEventListener('click', () => {
          launchPhoneApp(btn.dataset.pkg, btn.dataset.name, sid, true);
        });
      });
    });
    renderAllSlotWidgets();
  }

  function renderCarLinkApps() {
    const source = state.carLinkTab === 'all' ? state.installedApps : state.carLinkApps;
    const q = (state.appSearchQuery || '').trim().toLowerCase();
    const filtered = q
      ? source.filter((a) => (a.name || '').toLowerCase().includes(q) || (a.packageName || '').toLowerCase().includes(q))
      : source;

    if (!filtered.length) {
      el.carLinkAppGrid.innerHTML = state.carLinkTab === 'all'
        ? '<div class="empty-hint">未匹配到手机应用，可清空搜索词或点右上角「刷新应用」。</div>'
        : '<div class="empty-hint">未读取到可流转应用，请点上方「+ 手机全部应用」添加任意手机 App。</div>';
      return;
    }

    el.carLinkAppGrid.innerHTML = filtered.map((app) => {
      const tag = app.pinned ? '★ 已添加流转' : (app.installed ? (app.subtitle || '已安装') : '未安装');
      const iconUrl = app.installed && app.iconUrl
        ? apiUrl(app.iconUrl + (state.authToken ? `&token=${encodeURIComponent(state.authToken)}` : ''))
        : '';
      const pinBtn = app.installed && app.id !== 'carwith'
        ? `<button type="button" class="carlink-pin-btn ${app.pinned ? 'pinned' : ''}" data-pkg="${escapeHtml(app.packageName)}" data-pinned="${app.pinned ? '1' : '0'}" data-name="${escapeHtml(app.name)}" title="${app.pinned ? '从流转列表移除' : '添加到首页流转列表'}">${app.pinned ? '★' : '+添'}</button>`
        : '';
      return `
      <div class="carlink-app-tile ${app.installed ? '' : 'not-installed'}"
           data-pkg="${escapeHtml(app.packageName)}" data-name="${escapeHtml(app.name)}" data-installed="${app.installed ? '1' : '0'}">
        ${pinBtn}
        <div class="carlink-icon" style="background:${escapeHtml(app.accentHex || '#3b82f6')}">
          ${iconUrl ? `<img src="${escapeHtml(iconUrl)}" alt="" loading="lazy" onerror="this.style.display='none'" />` : escapeHtml(app.iconText || '车')}
        </div>
        <div class="carlink-app-name">${escapeHtml(app.name)}</div>
        <div class="carlink-app-tag">${escapeHtml(tag)}</div>
      </div>`;
    }).join('');

    el.carLinkAppGrid.querySelectorAll('.carlink-pin-btn').forEach((btn) => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        togglePinCustomApp(btn.dataset.pkg, btn.dataset.pinned === '1', btn.dataset.name);
      });
    });

    el.carLinkAppGrid.querySelectorAll('.carlink-app-tile').forEach((tile) => {
      tile.addEventListener('click', () => {
        if (tile.dataset.installed !== '1') { showToast(`手机尚未安装「${tile.dataset.name}」`); return; }
        launchPhoneApp(tile.dataset.pkg, tile.dataset.name, state.selectedTargetSlot, null);
      });
    });
  }

  async function launchPhoneApp(packageName, name, targetSlot = 0, forceBg = null) {
    el.carLinkModal.classList.add('hidden');
    const slotId = clamp(Number(targetSlot) || 0, 0, 3);
    const useBg = forceBg !== null
      ? !!forceBg
      : (state.carLinkLaunchMode === 'bg' && packageName !== 'com.miui.carlink');

    if (useBg) {
      // Compute crisp target dimensions of the destination module right before launch!
      let prefW = 0, prefH = 0, isFs = false;
      if (slotId === 0) {
        const vw = el.mirrorViewport ? el.mirrorViewport.clientWidth : 0;
        const vh = el.mirrorViewport ? el.mirrorViewport.clientHeight : 0;
        isFs = state.layoutMode === 'mirror-only';
        if (vw >= 120 && vh >= 120) {
          const sz = computeSlotTargetPhysSize(vw, vh, isFs);
          prefW = sz.physW; prefH = sz.physH;
        }
      } else {
        if (slotId === 3 && !state.homeThreeSlots) {
          state.homeThreeSlots = true;
          localStorage.setItem(STORAGE_KEYS.homeThreeSlots, '1');
          applyHomeWorkspacePrefs();
        }
        const card = document.querySelector(`.slot-module-card[data-slot="${slotId}"]`);
        if (card) {
          const rect = card.getBoundingClientRect();
          if (rect.width >= 120 && rect.height >= 120) {
            const sz = computeSlotTargetPhysSize(rect.width, rect.height, state.zoomedSlotId === slotId, slotId);
            prefW = sz.physW; prefH = sz.physH;
          }
        }
      }

      showToast(`正在模块 ${slotId + 1} 后台流转「${name}」（高清独立虚拟屏）…`);
      try {
        const resp = await authFetch(apiUrl('/api/vdisplay/launch'), {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ packageName, name, slotId, width: prefW, height: prefH, fullscreen: isFs }),
        });
        const data = await resp.json();
        if (data.bgVirtualDisplay) {
          state.bgVirtualDisplay = data.bgVirtualDisplay;
          updateBgVirtualDisplayUi();
        }
        if (data.message) showToast(data.message, 3400);
        if (slotId === 0) {
          scheduleViewportHint(true);
        } else {
          if (state.layoutMode !== 'home') setLayoutMode('home', false);
          requestAnimationFrame(() => scheduleSlotViewportHint(slotId, true));
        }
        return;
      } catch (_) {
        showToast('后台虚拟屏指令发送失败，请检查局域网连接');
        return;
      }
    }

    showToast(`正在手机端启动「${name}」…`);
    if (sendWsCommand({ type: 'launch_app', slotId: 0, packageName, name, inBackground: false })) return;
    try {
      const resp = await authFetch(apiUrl('/api/carlink/launch'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ packageName }),
      });
      const data = await resp.json();
      if (data.message) showToast(data.message, 3800);
    } catch (_) { showToast('启动指令发送失败，请检查与手机的局域网连接'); }
  }

  // ==================== Server REST API ====================
  async function fetchStatus() {
    try {
      const resp = await authFetch(apiUrl('/api/status'));
      if (!resp.ok) return;
      const data = await resp.json();
      if (data.phoneName) {
        state.phoneName = data.phoneName;
        el.standbyDeviceName.textContent = data.phoneName;
        rememberPhoneHost(state.activeHost, data.phoneName);
      }
      if (data.mirrorMode) state.mirrorMode = data.mirrorMode;
      if (data.bgVirtualDisplay) {
        state.bgVirtualDisplay = data.bgVirtualDisplay;
        updateBgVirtualDisplayUi();
      }
      if (typeof data.touchControlEnabled === 'boolean') {
        state.touchServiceEnabled = data.touchControlEnabled;
        updateTouchControlUi();
      }
      if (data.config) { state.config = { ...state.config, ...data.config }; syncConfigPills(); }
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
    el.lanAddressesBox.innerHTML = addresses.map((item) => `
      <div class="addr-item">
        <div>
          <div class="addr-url">http://${escapeHtml(item.ip)}:${escapeHtml(port)}</div>
          <div class="addr-label">${escapeHtml(item.label || item.iface || '局域网')}</div>
        </div>
        <button class="mini-pill-btn copy-addr-btn" data-url="http://${escapeHtml(item.ip)}:${escapeHtml(port)}">复制</button>
      </div>`).join('');
    el.lanAddressesBox.querySelectorAll('.copy-addr-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        if (navigator.clipboard) navigator.clipboard.writeText(btn.dataset.url).catch(() => {});
        showToast(`已复制：${btn.dataset.url}`);
      });
    });
  }

  async function pushConfigToPhone(partial) {
    state.config = { ...state.config, ...partial };
    syncConfigPills();
    try {
      await authFetch(apiUrl('/api/config'), { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(state.config) });
      const resLabel = state.config.maxSide === 0 ? '自动适配界面' : `${state.config.maxSide}p`;
      showToast(`已应用投屏参数：${resLabel} · ${state.config.fps}Hz · 画质 ${state.config.quality}%`);
      if (state.config.maxSide === 0) scheduleViewportHint(true);
    } catch (_) { showToast('参数已记录（等待手机服务响应）'); }
  }

  // ==================== Pure Live Wallpaper Engine (ZERO Playback Controls!) ====================
  function destroyHls() { if (state.hls) { state.hls.destroy(); state.hls = null; } }

  function stopWallpaperMediaElements() {
    el.wallpaperVideo.pause();
    el.wallpaperVideo.removeAttribute('src');
    el.wallpaperVideo.load();
    el.wallpaperVideo.classList.add('hidden');
    el.wallpaperImage.removeAttribute('src');
    el.wallpaperImage.classList.add('hidden');
    if (state.activeWallpaperBlobUrl) { URL.revokeObjectURL(state.activeWallpaperBlobUrl); state.activeWallpaperBlobUrl = null; }
  }

  function stopVideoPlayback() {
    destroyHls();
    el.mediaVideo.pause();
    el.mediaVideo.removeAttribute('src');
    el.mediaVideo.load();
    if (state.dlnaActive) { state.dlnaActive = false; syncDlnaStateToPhone('STOPPED', true); }
    state.currentTrack = null;
    state.playerMode = 'wallpaper';
    el.btnPlayPause.textContent = '▶';
    syncStageVisibility();
    highlightPlayingItems();
  }

  function enterWallpaperMode(wpId) {
    stopWallpaperMediaElements();
    if (state.playerMode === 'video' && state.layoutMode !== 'wallpaper-only') stopVideoPlayback();
    state.wallpaperMediaId = '';
    state.wallpaperMediaKind = '';
    localStorage.setItem(STORAGE_KEYS.wallpaperMediaId, '');
    if (wpId) { state.wallpaperId = wpId; localStorage.setItem(STORAGE_KEYS.wallpaper, wpId); }
    syncStageVisibility();
    renderWallpaperGrid();
    renderCustomWallpaperList();
  }

  async function applyMediaWallpaper(item, options = {}) {
    if (!item) return;
    stopWallpaperMediaElements();
    if (state.playerMode === 'video' && state.layoutMode !== 'wallpaper-only') stopVideoPlayback();

    state.wallpaperMediaId = String(item.id);
    localStorage.setItem(STORAGE_KEYS.wallpaperMediaId, state.wallpaperMediaId);

    let playUrl = item.url || '';
    let mimeType = item.mimeType || 'video/mp4';
    const cached = await OfflineWallpaperDB.get(state.wallpaperMediaId);
    if (cached && cached.blob) {
      state.activeWallpaperBlobUrl = URL.createObjectURL(cached.blob);
      playUrl = state.activeWallpaperBlobUrl;
      mimeType = cached.mimeType || mimeType;
    }
    if (!playUrl) { enterWallpaperMode(state.wallpaperId); return; }

    const isImage = /^image\//i.test(mimeType) || /\.(png|jpe?g|gif|webp)(\?.*)?$/i.test(item.title || '');
    if (isImage) {
      state.wallpaperMediaKind = 'image';
      el.wallpaperImage.src = playUrl;
      el.wallpaperImage.classList.remove('hidden');
    } else {
      state.wallpaperMediaKind = 'video';
      el.wallpaperVideo.src = playUrl;
      el.wallpaperVideo.loop = true;
      el.wallpaperVideo.muted = true; // Pure silent ambient wallpaper!
      el.wallpaperVideo.classList.remove('hidden');
      el.wallpaperVideo.onerror = () => {
        if (state.wallpaperMediaId === String(item.id)) {
          enterWallpaperMode(state.wallpaperId);
          showToast('原视频离线不可达，已平滑切回内置动态壁纸');
        }
      };
      el.wallpaperVideo.play().catch(() => {});
    }

    syncStageVisibility();
    renderWallpaperGrid();
    renderCustomWallpaperList();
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
      if (blob.size > 120 * 1024 * 1024) { if (!silent) showToast('文件超过 120MB，跳过离线缓存'); return; }
      const ok = await OfflineWallpaperDB.put({
        id: String(item.id), title: item.title || '动态壁纸',
        mimeType: blob.type || item.mimeType || 'video/mp4', size: blob.size, blob, savedAt: Date.now(),
      });
      if (ok) {
        await refreshOfflineWallpapers();
        renderCustomWallpaperList();
        if (!silent) showToast(`已离线缓存「${item.title}」，断开手机也可继续显示`);
      }
    } catch (_) { if (!silent) showToast('离线缓存失败，请确认与手机连接正常'); }
  }

  async function refreshOfflineWallpapers() {
    const records = await OfflineWallpaperDB.getAll();
    state.offlineWallpapers = records.map((r) => ({
      id: String(r.id), title: r.title || '离线壁纸', mimeType: r.mimeType || 'video/mp4', size: r.size || 0, cachedOffline: true,
    }));
  }

  async function loadPhoneWallpapers() {
    await refreshOfflineWallpapers();
    try {
      const resp = await authFetch(apiUrl('/api/wallpapers'));
      if (resp.ok) {
        const list = await resp.json();
        state.phoneWallpapers = (Array.isArray(list) ? list : []).map((w) => ({
          id: String(w.id), title: w.title || '手机动态壁纸',
          url: apiUrl(w.streamUrl || `/api/media/stream/${encodeURIComponent(w.id)}`),
          thumbUrl: apiUrl(w.thumbUrl || `/api/media/thumb/${encodeURIComponent(w.id)}`),
          mimeType: w.mimeType || 'video/mp4', size: w.size || 0,
        }));
      }
    } catch (_) {}
    renderCustomWallpaperList();
  }

  function getMergedCustomWallpapers() {
    const map = new Map();
    state.offlineWallpapers.forEach((o) => map.set(o.id, { ...o, cachedOffline: true }));
    state.phoneWallpapers.forEach((p) => {
      const existing = map.get(p.id);
      map.set(p.id, { ...p, cachedOffline: !!(existing && existing.cachedOffline) });
    });
    return Array.from(map.values());
  }

  function renderCustomWallpaperList() {
    const list = getMergedCustomWallpapers();
    if (!list.length) {
      el.customWallpaperList.innerHTML = '<div class="empty-hint compact-hint">暂无自定义壁纸，可点上方「+ 本地视频/动图」或「手机视频壁纸」。</div>';
      return;
    }
    el.customWallpaperList.innerHTML = list.map((item) => {
      const active = state.wallpaperMediaId === item.id;
      const isImg = /^image\//i.test(item.mimeType || '');
      const sizeTxt = item.size ? formatSize(item.size) : '';
      const offlineBadge = item.cachedOffline ? '<span class="offline-tag">✓ 离线</span>' : '';
      return `
      <div class="media-item ${active ? 'playing' : ''}" data-wpid="${escapeHtml(item.id)}">
        ${item.thumbUrl && !item.cachedOffline
          ? `<img class="media-thumb" src="${escapeHtml(item.thumbUrl)}" alt="" loading="lazy" onerror="this.style.display='none'" />`
          : `<div class="media-thumb">${isImg ? '🖼' : '🎞'}</div>`}
        <div class="media-meta">
          <div class="media-title">${escapeHtml(item.title)}${offlineBadge}</div>
          <div class="media-sub">${escapeHtml([isImg ? '图片/动图' : '动态视频壁纸', sizeTxt].filter(Boolean).join(' · '))}</div>
        </div>
        ${!item.cachedOffline && item.url
          ? `<button class="media-action-btn cache-wp-btn" data-wpid="${escapeHtml(item.id)}">缓存</button>`
          : `<button class="media-del-btn del-wp-btn" data-wpid="${escapeHtml(item.id)}" title="移除缓存">✕</button>`}
      </div>`;
    }).join('');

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
        if (state.wallpaperMediaId === id) enterWallpaperMode(state.wallpaperId);
        else renderCustomWallpaperList();
        showToast('已清除该离线壁纸缓存');
      });
    });
  }

  function renderPhoneVideoWpPicker() {
    if (!state.phoneMedia.length) {
      el.phoneVideoWpList.innerHTML = '<div class="empty-hint compact-hint">暂无手机视频，请在手机 App 授权访问相册视频。</div>';
      return;
    }
    el.phoneVideoWpList.innerHTML = state.phoneMedia.map((item, idx) => `
      <div class="media-item" data-pidx="${idx}">
        <div class="media-thumb">🎞</div>
        <div class="media-meta">
          <div class="media-title">${escapeHtml(item.title)}</div>
          <div class="media-sub">${escapeHtml([item.duration ? formatTime(item.duration) : '', item.size ? formatSize(item.size) : ''].filter(Boolean).join(' · ') || '手机视频')}</div>
        </div>
        <button class="media-action-btn pick-phone-wp-btn" data-pidx="${idx}">设为壁纸</button>
      </div>`).join('');
    el.phoneVideoWpList.querySelectorAll('.pick-phone-wp-btn, .media-item').forEach((node) => {
      node.addEventListener('click', (e) => {
        e.stopPropagation();
        const target = state.phoneMedia[parseInt(node.dataset.pidx, 10)];
        if (!target) return;
        applyMediaWallpaper({ id: target.id, title: target.title, url: target.url, thumbUrl: target.thumbUrl || '', mimeType: 'video/mp4', size: target.size || 0 }, { autoCache: true });
        el.phoneVideoWpPicker.classList.add('hidden');
        showToast(`已将「${target.title}」设为静音循环壁纸`);
      });
    });
  }

  // ==================== Dedicated Video Player & DLNA Direct-First Continuity ====================
  function syncDlnaStateToPhone(overrideState = null, force = false) {
    if (!state.dlnaActive && overrideState !== 'STOPPED') return;
    const now = Date.now();
    if (!force && now - state.dlnaLastSyncAt < 950) return;
    state.dlnaLastSyncAt = now;
    const v = el.mediaVideo;
    sendWsCommand({
      type: 'dlna_state',
      state: overrideState || (v.paused ? 'PAUSED_PLAYBACK' : 'PLAYING'),
      positionSec: Number.isFinite(v.currentTime) ? Math.max(0, Math.floor(v.currentTime)) : 0,
      durationSec: Number.isFinite(v.duration) && v.duration !== Infinity ? Math.max(0, Math.floor(v.duration)) : 0,
      volume: Math.round((Number.isFinite(v.volume) ? v.volume : 0.85) * 100),
      muted: !!v.muted,
    });
  }

  function safeStartVideoPlay(isDlna) {
    const v = el.mediaVideo;
    const p = v.play();
    if (p && typeof p.catch === 'function') {
      p.catch((err) => {
        if (err && err.name === 'NotAllowedError' && !v.muted) {
          v.muted = true; state.dlnaAutoMuted = true; el.btnMute.textContent = '🔇';
          v.play().catch(() => {});
          showToast(isDlna ? '视频直推已起播（点击画面恢复声音）' : '视频已静音起播（点击画面恢复声音）', 3400);
        }
      });
    }
  }

  function handleDlnaCommand(msg) {
    const v = el.mediaVideo;
    switch (msg.action) {
      case 'play': if (state.playerMode === 'video') { safeStartVideoPlay(true); syncDlnaStateToPhone('PLAYING', true); } break;
      case 'pause': if (state.playerMode === 'video') { v.pause(); syncDlnaStateToPhone('PAUSED_PLAYBACK', true); } break;
      case 'stop':
        if (state.dlnaKeepOnStop && state.playerMode === 'video' && !v.ended) {
          showToast('手机端已退出直推 · 车机继续独立播放');
          syncDlnaStateToPhone('STOPPED', true);
          state.dlnaActive = false;
          return;
        }
        state.dlnaActive = false;
        stopVideoPlayback();
        syncDlnaStateToPhone('STOPPED', true);
        showToast('手机端已停止视频直推');
        break;
      case 'seek':
        if (state.playerMode === 'video' && typeof msg.positionSec === 'number') {
          v.currentTime = Math.max(0, msg.positionSec); syncDlnaStateToPhone(null, true);
        }
        break;
      case 'volume':
        if (typeof msg.volume === 'number') {
          const val = clamp(msg.volume / 100, 0, 1);
          v.volume = val; v.muted = val === 0; el.volumeSlider.value = String(val);
          el.btnMute.textContent = v.muted ? '🔇' : '🔊';
          localStorage.setItem(STORAGE_KEYS.volume, String(val)); syncDlnaStateToPhone(null, true);
        }
        break;
      case 'mute':
        v.muted = !!msg.muted; el.btnMute.textContent = v.muted ? '🔇' : '🔊'; syncDlnaStateToPhone(null, true);
        break;
    }
  }

  function tryDlnaFallbackOrRecover(track) {
    if (!track || !track.isDlna) return false;
    const savedPos = state.dlnaSavedTime > 1.5 ? state.dlnaSavedTime : 0;
    const canNativeHls = !!(el.mediaVideo.canPlayType && el.mediaVideo.canPlayType('application/vnd.apple.mpegurl'));

    if (state.dlnaPlaybackSource === 'direct' && track.preferNativeHls && !state.dlnaHlsFallbackTried && window.Hls && window.Hls.isSupported()) {
      state.dlnaHlsFallbackTried = true;
      playTrack({ ...track, isHls: true, preferNativeHls: false, sourceLabel: '视频直推 · 独立直连', resumeAt: savedPos });
      return true;
    }
    if (state.dlnaPlaybackSource === 'direct' && track.isHls && !track.preferNativeHls && !state.dlnaNativeHlsTried && canNativeHls) {
      state.dlnaNativeHlsTried = true;
      playTrack({ ...track, preferNativeHls: true, sourceLabel: '视频直推 · 独立直连', resumeAt: savedPos });
      return true;
    }
    if (state.dlnaPlaybackSource === 'direct' && !track.isHls && !state.dlnaHlsFallbackTried && window.Hls && window.Hls.isSupported()) {
      state.dlnaHlsFallbackTried = true;
      playTrack({ ...track, isHls: true, preferNativeHls: false, sourceLabel: '视频直推 · 独立直连', resumeAt: savedPos });
      return true;
    }
    if (state.dlnaPlaybackSource === 'direct' && track.relayUrl && !state.dlnaRelayTried && state.mirrorConnected) {
      state.dlnaRelayTried = true; state.dlnaPlaybackSource = 'relay'; state.dlnaHlsFallbackTried = false;
      playTrack({ ...track, url: track.relayUrl, sourceLabel: '视频直推 · 手机中转', isHls: /\.m3u8(\?.*)?$/i.test(track.directUrl || ''), preferNativeHls: false, resumeAt: savedPos });
      return true;
    }
    if (state.dlnaPlaybackSource === 'relay' && !track.isHls && !state.dlnaHlsFallbackTried && window.Hls && window.Hls.isSupported() && state.mirrorConnected) {
      state.dlnaHlsFallbackTried = true;
      playTrack({ ...track, isHls: true, preferNativeHls: false, resumeAt: savedPos });
      return true;
    }
    if (state.dlnaPlaybackSource === 'relay' && track.directUrl && !state.dlnaDirectMidRetryTried && savedPos > 1) {
      state.dlnaDirectMidRetryTried = true; state.dlnaPlaybackSource = 'direct';
      showToast('手机已断联，正在切换独立直连继续播放…');
      playTrack({ ...track, url: track.directUrl, sourceLabel: '视频直推 · 独立直连', isHls: /\.m3u8(\?.*)?$/i.test(track.directUrl), preferNativeHls: canNativeHls && /\.m3u8(\?.*)?$/i.test(track.directUrl), resumeAt: savedPos });
      return true;
    }
    return false;
  }

  function playTrack(track, listType = null, index = -1) {
    if (!track || !track.url) return;
    closeWallpaperRightPanel();
    state.playerMode = 'video';
    state.dlnaActive = !!track.isDlna;
    state.currentTrack = track;
    if (listType) state.currentListType = listType;
    if (index >= 0) state.currentIndex = index;

    if (state.layoutMode === 'wallpaper-only') setLayoutMode('video-only');

    syncStageVisibility();
    el.playerErrorOverlay.classList.add('hidden');
    el.playerLoader.classList.remove('hidden');
    el.playerSourceBadge.textContent = track.sourceLabel || (track.isLive ? 'M3U8 直播' : '视频');
    el.playerTitle.textContent = track.title || '未命名视频';

    destroyHls();
    const url = track.url;
    const isHls = /\.m3u8(\?.*)?$/i.test(url) || !!track.isHls;
    const useHlsJs = isHls && !track.preferNativeHls && window.Hls && window.Hls.isSupported();
    const resumeAt = typeof track.resumeAt === 'number' && track.resumeAt > 1 ? track.resumeAt : 0;

    if (useHlsJs) {
      const hls = new window.Hls({ enableWorker: true, lowLatencyMode: false, maxBufferLength: 60, maxMaxBufferLength: 120, backBufferLength: 30 });
      state.hls = hls;
      hls.loadSource(url);
      hls.attachMedia(el.mediaVideo);
      hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
        if (resumeAt > 0) { try { el.mediaVideo.currentTime = resumeAt; } catch (_) {} }
        safeStartVideoPlay(!!track.isDlna);
      });
      hls.on(window.Hls.Events.ERROR, (_, data) => {
        if (data.fatal) {
          if (tryDlnaFallbackOrRecover(track)) return;
          el.playerLoader.classList.add('hidden');
          showPlayerError('直播流加载失败', `无法播放该 M3U8 流（${data.details || '网络或跨域限制'}）。`);
        }
      });
    } else {
      el.mediaVideo.src = url;
      el.mediaVideo.load();
      if (resumeAt > 0) {
        const onMeta = () => { el.mediaVideo.removeEventListener('loadedmetadata', onMeta); try { el.mediaVideo.currentTime = resumeAt; } catch (_) {} };
        el.mediaVideo.addEventListener('loadedmetadata', onMeta);
      }
      safeStartVideoPlay(!!track.isDlna);
    }

    el.mediaVideo.playbackRate = state.speeds[state.speedIdx];
    wakeVideoHud(true);
    highlightPlayingItems();
  }

  function showPlayerError(title, msg) {
    el.playerErrorTitle.textContent = title;
    el.playerErrorMsg.textContent = msg;
    el.playerErrorOverlay.classList.remove('hidden');
  }

  function getActiveList() {
    if (state.currentListType === 'dlna') return state.dlnaSaved;
    if (state.currentListType === 'streams') return state.streams;
    if (state.currentListType === 'local') return state.localMedia;
    return state.phoneMedia;
  }

  // ==================== DLNA Saved Named Streams & Right-Side Switcher ====================
  function getCurrentSaveableDlnaInfo() {
    const tr = state.currentTrack;
    if (!tr) return null;
    const url = (tr.directUrl || tr.url || '').trim();
    if (!/^https?:\/\//i.test(url)) return null;
    return {
      title: tr.title || '收藏推流',
      url,
      isHls: !!tr.isHls || /\.m3u8(\?.*)?$/i.test(url),
    };
  }

  function updateDlnaSaveAndQuickUi() {
    const saveable = state.playerMode === 'video' ? getCurrentSaveableDlnaInfo() : null;
    if (el.btnSaveDlnaStream) {
      el.btnSaveDlnaStream.classList.toggle('hidden', !saveable);
      if (saveable) {
        const alreadySaved = state.dlnaSaved.some((s) => s.url === saveable.url);
        el.btnSaveDlnaStream.innerHTML = alreadySaved ? '<span>★ 已收藏/重命名</span>' : '<span>★ 保存推流</span>';
      }
    }
    const showQuick = state.dlnaSaved.length > 0 && !isShowingWallpaper() && state.layoutMode !== 'mirror-only';
    if (el.dlnaRightSwitcher) {
      el.dlnaRightSwitcher.classList.toggle('hidden', !showQuick);
      if (!showQuick) el.dlnaRightSwitcher.classList.remove('expanded');
    }
    if (el.dlnaQuickCount) {
      el.dlnaQuickCount.textContent = `推流(${state.dlnaSaved.length})`;
    }
    if (el.btnQuickSaveDlna) {
      el.btnQuickSaveDlna.classList.toggle('hidden', !saveable);
    }
  }

  function openSaveDlnaModal(existingItem = null) {
    if (existingItem) {
      state.editingDlnaId = existingItem.id;
      state.pendingSaveDlnaUrl = existingItem.url;
      state.pendingSaveDlnaIsHls = !!existingItem.isHls;
      state.pendingSaveDlnaTag = existingItem.tag || 'DLNA 收藏';
      el.saveDlnaTitle.textContent = '重命名收藏推流';
      el.inputSaveDlnaName.value = existingItem.title || '';
      el.btnConfirmSaveDlna.textContent = '保存新名称';
    } else {
      const cur = getCurrentSaveableDlnaInfo();
      if (!cur) {
        showToast('当前没有可保存的网络/DLNA 推流（本地文件无需保存）');
        return;
      }
      const existing = state.dlnaSaved.find((x) => x.url === cur.url);
      state.editingDlnaId = existing ? existing.id : null;
      state.pendingSaveDlnaUrl = cur.url;
      state.pendingSaveDlnaIsHls = cur.isHls;
      state.pendingSaveDlnaTag = existing ? (existing.tag || 'DLNA 收藏') : 'DLNA 收藏';
      el.saveDlnaTitle.textContent = existing ? '更新已收藏的推流名称' : '保存并命名当前 DLNA 推流';
      el.inputSaveDlnaName.value = existing ? existing.title : cur.title;
      el.btnConfirmSaveDlna.textContent = '★ 保存到右侧列表';
    }
    el.saveDlnaUrlPreview.textContent = state.pendingSaveDlnaUrl;
    document.querySelectorAll('.save-tag-btn').forEach((b) => {
      b.classList.toggle('active', b.dataset.tag === state.pendingSaveDlnaTag);
    });
    el.saveDlnaModal.classList.remove('hidden');
    setTimeout(() => { el.inputSaveDlnaName.focus(); el.inputSaveDlnaName.select(); }, 60);
  }

  async function loadSavedDlnaStreams() {
    let loaded = null;
    try {
      const resp = await authFetch(apiUrl('/api/dlna/saved'));
      if (resp.ok) loaded = await resp.json();
    } catch (_) {}
    if (Array.isArray(loaded)) {
      // Merge server + offline-local saved items by URL so nothing saved offline is lost
      const map = new Map();
      loaded.forEach((item) => {
        if (item && item.url) map.set(item.url, normalizeSavedDlnaItem(item));
      });
      state.dlnaSaved.forEach((localItem) => {
        if (localItem && localItem.url && !map.has(localItem.url)) {
          map.set(localItem.url, normalizeSavedDlnaItem(localItem));
        }
      });
      state.dlnaSaved = Array.from(map.values()).sort((a, b) => (b.savedAt || 0) - (a.savedAt || 0));
      try { localStorage.setItem(STORAGE_KEYS.dlnaSaved, JSON.stringify(state.dlnaSaved)); } catch (_) {}
    } else {
      try {
        const local = JSON.parse(localStorage.getItem(STORAGE_KEYS.dlnaSaved) || '[]');
        state.dlnaSaved = Array.isArray(local) ? local.map(normalizeSavedDlnaItem) : [];
      } catch (_) { state.dlnaSaved = []; }
    }
    renderSavedDlnaLists();
  }

  function normalizeSavedDlnaItem(item) {
    const url = String(item.url || '').trim();
    const isHls = !!item.isHls || /\.m3u8(\?.*)?$/i.test(url);
    return {
      id: String(item.id || `dlna_saved_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`),
      title: String(item.title || '收藏推流').trim().slice(0, 60),
      url,
      directUrl: url,
      isHls,
      isDlna: true,
      tag: String(item.tag || 'DLNA 收藏').trim().slice(0, 20),
      savedAt: Number(item.savedAt || Date.now()),
      sourceLabel: `${item.tag || 'DLNA 收藏'} · 独立直连`,
    };
  }

  async function persistSavedDlnaStreams() {
    try { localStorage.setItem(STORAGE_KEYS.dlnaSaved, JSON.stringify(state.dlnaSaved)); } catch (_) {}
    renderSavedDlnaLists();
    try {
      await authFetch(apiUrl('/api/dlna/saved'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(state.dlnaSaved),
      });
    } catch (_) {}
  }

  function playSavedDlnaItem(item, idx) {
    if (!item || !item.url) return;
    const canNativeHls = !!(el.mediaVideo.canPlayType && el.mediaVideo.canPlayType('application/vnd.apple.mpegurl'));
    state.dlnaPlaybackSource = 'direct';
    state.dlnaNativeHlsTried = item.isHls && canNativeHls;
    state.dlnaHlsFallbackTried = false;
    state.dlnaRelayTried = true; // Saved items play direct independent URL
    state.dlnaDirectMidRetryTried = false;
    state.dlnaSavedTime = 0;

    if (state.layoutMode === 'mirror-only' || state.layoutMode === 'wallpaper-only') {
      setLayoutMode(state.mirrorActive ? 'split' : 'video-only');
    }
    playTrack({
      ...item,
      preferNativeHls: item.isHls && canNativeHls,
      sourceLabel: `${item.tag || 'DLNA 收藏'} · 独立直连`,
    }, 'dlna', idx);
    showToast(`已切换推流：${item.title}`);
  }

  function renderSavedDlnaLists() {
    updateDlnaSaveAndQuickUi();

    // 1. Right Drawer "★ 收藏推流" Tab
    if (el.dlnaSavedList) {
      if (!state.dlnaSaved.length) {
        el.dlnaSavedList.innerHTML = '<div class="empty-hint">暂无收藏推流。在 DLNA 视频直推播放时点顶部「★ 保存推流」命名收藏，即可在此或右侧悬浮栏一键切换（断联也能独立播）。</div>';
      } else {
        el.dlnaSavedList.innerHTML = state.dlnaSaved.map((item, idx) => {
          const isPlaying = state.currentTrack && (state.currentTrack.id === item.id || state.currentTrack.directUrl === item.url || state.currentTrack.url === item.url);
          const timeStr = new Date(item.savedAt || Date.now()).toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' });
          return `
          <div class="media-item ${isPlaying ? 'playing' : ''}" data-didx="${idx}">
            <div class="media-thumb">★</div>
            <div class="media-meta">
              <div class="media-title">${escapeHtml(item.title)}</div>
              <div class="media-sub">${escapeHtml([item.tag || 'DLNA 收藏', item.isHls ? 'HLS' : 'MP4', timeStr].join(' · '))}</div>
            </div>
            <div class="media-item-actions">
              <button class="media-action-btn rename-dlna-btn" data-didx="${idx}" title="重命名">✎</button>
              <button class="media-del-btn del-dlna-btn" data-didx="${idx}" title="删除">✕</button>
            </div>
          </div>`;
        }).join('');

        el.dlnaSavedList.querySelectorAll('.media-item').forEach((node) => {
          node.addEventListener('click', (e) => {
            if (e.target.closest('button')) return;
            const idx = parseInt(node.dataset.didx, 10);
            playSavedDlnaItem(state.dlnaSaved[idx], idx);
            closePlaylistDrawer(true);
          });
        });
        el.dlnaSavedList.querySelectorAll('.rename-dlna-btn').forEach((btn) => {
          btn.addEventListener('click', (e) => {
            e.stopPropagation();
            const item = state.dlnaSaved[parseInt(btn.dataset.didx, 10)];
            if (item) openSaveDlnaModal(item);
          });
        });
        el.dlnaSavedList.querySelectorAll('.del-dlna-btn').forEach((btn) => {
          btn.addEventListener('click', async (e) => {
            e.stopPropagation();
            const idx = parseInt(btn.dataset.didx, 10);
            const removed = state.dlnaSaved.splice(idx, 1)[0];
            await persistSavedDlnaStreams();
            showToast(`已移除收藏推流：${removed ? removed.title : ''}`);
          });
        });
      }
    }

    // 2. Floating Right-Side Quick-Switcher List
    if (el.dlnaQuickList) {
      el.dlnaQuickList.innerHTML = state.dlnaSaved.map((item, idx) => {
        const isPlaying = state.currentTrack && (state.currentTrack.id === item.id || state.currentTrack.directUrl === item.url || state.currentTrack.url === item.url);
        return `
        <button type="button" class="dlna-quick-item ${isPlaying ? 'playing' : ''}" data-qidx="${idx}">
          <span>${isPlaying ? '▶' : '★'}</span>
          <div class="dlna-quick-item-info">
            <div class="dlna-quick-item-title">${escapeHtml(item.title)}</div>
            <div class="dlna-quick-item-meta">${escapeHtml(item.tag || 'DLNA 收藏')} · ${item.isHls ? 'HLS' : '直连视频'}</div>
          </div>
        </button>`;
      }).join('');
      el.dlnaQuickList.querySelectorAll('.dlna-quick-item').forEach((btn) => {
        btn.addEventListener('click', () => {
          const idx = parseInt(btn.dataset.qidx, 10);
          playSavedDlnaItem(state.dlnaSaved[idx], idx);
          el.dlnaRightSwitcher.classList.remove('expanded');
        });
      });
    }
  }

  function playStep(delta) {
    const list = getActiveList();
    if (!list.length) { openPlaylistDrawer('phone'); showToast('请先选择要播放的视频或直播流'); return; }
    const nextIdx = (state.currentIndex + delta + list.length) % list.length;
    playTrack(list[nextIdx], state.currentListType, nextIdx);
  }

  function setupVideoEvents() {
    const v = el.mediaVideo;
    const savedVol = parseFloat(localStorage.getItem(STORAGE_KEYS.volume));
    if (Number.isFinite(savedVol)) { v.volume = clamp(savedVol, 0, 1); el.volumeSlider.value = String(v.volume); }

    v.addEventListener('playing', () => {
      el.playerLoader.classList.add('hidden'); el.playerErrorOverlay.classList.add('hidden');
      el.btnPlayPause.textContent = '❚❚'; wakeVideoHud(true); syncDlnaStateToPhone('PLAYING', true);
    });
    v.addEventListener('waiting', () => { if (state.playerMode === 'video') el.playerLoader.classList.remove('hidden'); });
    v.addEventListener('pause', () => { el.btnPlayPause.textContent = '▶'; wakeVideoHud(false); syncDlnaStateToPhone('PAUSED_PLAYBACK', true); });
    v.addEventListener('loadedmetadata', () => {
      const isLive = !Number.isFinite(v.duration) || v.duration === Infinity;
      el.liveBadge.classList.toggle('hidden', !isLive);
      el.timeTotal.classList.toggle('hidden', isLive);
      if (!isLive) el.timeTotal.textContent = formatTime(v.duration);
      syncDlnaStateToPhone(null, true);
    });
    v.addEventListener('timeupdate', () => {
      if (state.isSeeking) return;
      if (state.currentTrack && state.currentTrack.isDlna && Number.isFinite(v.currentTime) && v.currentTime > 0) state.dlnaSavedTime = v.currentTime;
      el.timeCurrent.textContent = formatTime(v.currentTime);
      if (Number.isFinite(v.duration) && v.duration > 0) el.seekSlider.value = String(Math.round((v.currentTime / v.duration) * 1000));
      syncDlnaStateToPhone(null, false);
    });
    v.addEventListener('seeked', () => syncDlnaStateToPhone(null, true));
    v.addEventListener('volumechange', () => syncDlnaStateToPhone(null, true));
    v.addEventListener('ended', () => {
      if (state.dlnaActive) { syncDlnaStateToPhone('STOPPED', true); return; }
      if (state.loopMode === 'single') { v.currentTime = 0; v.play().catch(() => {}); }
      else playStep(1);
    });
    v.addEventListener('error', () => {
      if (state.playerMode !== 'video') return;
      if (state.currentTrack && state.currentTrack.isDlna && tryDlnaFallbackOrRecover(state.currentTrack)) return;
      el.playerLoader.classList.add('hidden');
      showPlayerError('无法播放当前视频', '请确认视频编码（推荐 H.264/AAC MP4 或 M3U8）及网络连接正常。');
    });

    el.playerViewport.addEventListener('click', (e) => {
      if (e.target.closest('.video-empty-card') || e.target.closest('.error-card')) return;
      if (isShowingWallpaper()) {
        toggleWallpaperRightPanel();
        return;
      }
      if (state.playerMode === 'video') {
        if (state.dlnaAutoMuted && v.muted) {
          v.muted = false; state.dlnaAutoMuted = false; el.btnMute.textContent = '🔊';
          showToast('已恢复声音'); syncDlnaStateToPhone(null, true);
        }
        toggleVideoHud();
      }
    });

    el.seekSlider.addEventListener('input', () => {
      state.isSeeking = true;
      if (Number.isFinite(v.duration) && v.duration > 0) el.timeCurrent.textContent = formatTime((Number(el.seekSlider.value) / 1000) * v.duration);
      wakeVideoHud(false);
    });
    el.seekSlider.addEventListener('change', () => {
      if (Number.isFinite(v.duration) && v.duration > 0) v.currentTime = (Number(el.seekSlider.value) / 1000) * v.duration;
      state.isSeeking = false; wakeVideoHud(true);
    });
    el.volumeSlider.addEventListener('input', () => {
      const val = parseFloat(el.volumeSlider.value);
      v.volume = val; v.muted = val === 0;
      localStorage.setItem(STORAGE_KEYS.volume, String(val));
      el.btnMute.textContent = v.muted ? '🔇' : '🔊';
      wakeVideoHud(true);
    });
  }

  // ==================== Video-Only Media & Streams Lists ====================
  async function loadPhoneMedia() {
    try {
      const resp = await authFetch(apiUrl('/api/media/list'));
      if (!resp.ok) throw new Error('HTTP ' + resp.status);
      const list = await resp.json();
      state.phoneMedia = (Array.isArray(list) ? list : []).map((m) => ({
        id: String(m.id), title: m.title || '手机视频',
        url: apiUrl(m.streamUrl || `/api/media/stream/${encodeURIComponent(m.id)}`),
        thumbUrl: apiUrl(m.thumbUrl || `/api/media/thumb/${encodeURIComponent(m.id)}`),
        duration: m.duration || 0, size: m.size || 0, sourceLabel: '手机视频',
      }));
    } catch (_) { state.phoneMedia = []; }
    renderPhoneMediaList();
    renderPhoneVideoWpPicker();
  }

  function renderPhoneMediaList() {
    const combined = [
      ...state.localMedia.map((m, i) => ({ ...m, _type: 'local', _idx: i })),
      ...state.phoneMedia.map((m, i) => ({ ...m, _type: 'phone', _idx: i })),
    ];
    if (!combined.length) {
      el.phoneMediaList.innerHTML = '<div class="empty-hint">暂未读取到手机视频。<br/>请在手机 App 点「扫描相册视频」或「选视频共享」，也可点上方「+ 本地选片」。</div>';
      return;
    }
    el.phoneMediaList.innerHTML = combined.map((item) => {
      const isPlaying = state.currentTrack && state.currentTrack.id === item.id;
      const meta = [];
      if (item.duration) meta.push(formatTime(item.duration));
      if (item.size) meta.push(formatSize(item.size));
      meta.push(item._type === 'local' ? '车机本地' : '手机共享');
      return `
      <div class="media-item ${isPlaying ? 'playing' : ''}" data-list="${item._type}" data-idx="${item._idx}">
        ${item.thumbUrl ? `<img class="media-thumb" src="${escapeHtml(item.thumbUrl)}" alt="" loading="lazy" onerror="this.style.display='none'" />` : '<div class="media-thumb">▶</div>'}
        <div class="media-meta">
          <div class="media-title">${escapeHtml(item.title)}</div>
          <div class="media-sub">${escapeHtml(meta.join(' · '))}</div>
        </div>
      </div>`;
    }).join('');
    el.phoneMediaList.querySelectorAll('.media-item').forEach((node) => {
      node.addEventListener('click', () => {
        const listType = node.dataset.list;
        const idx = parseInt(node.dataset.idx, 10);
        playTrack(listType === 'local' ? state.localMedia[idx] : state.phoneMedia[idx], listType, idx);
        closePlaylistDrawer(true);
      });
    });
  }

  async function loadStreamsFromServer() {
    let loaded = null;
    try { const resp = await authFetch(apiUrl('/api/playlist')); if (resp.ok) loaded = await resp.json(); } catch (_) {}
    if (Array.isArray(loaded)) {
      state.streams = loaded.map((item) => ({
        id: String(item.id || Date.now() + Math.random()), title: item.title || '自定义流媒体',
        url: item.url, isLive: !!item.isLive || /\.m3u8/i.test(item.url || ''),
        sourceLabel: /\.m3u8/i.test(item.url || '') ? 'M3U8 直播' : '网络视频',
      }));
      localStorage.setItem(STORAGE_KEYS.streams, JSON.stringify(state.streams));
    } else {
      try { state.streams = JSON.parse(localStorage.getItem(STORAGE_KEYS.streams) || '[]'); } catch (_) { state.streams = []; }
    }
    renderStreamList();
  }

  async function saveStreamsToServer() {
    localStorage.setItem(STORAGE_KEYS.streams, JSON.stringify(state.streams));
    try { await authFetch(apiUrl('/api/playlist'), { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(state.streams) }); } catch (_) {}
  }

  function renderStreamList() {
    if (!state.streams.length) {
      el.streamList.innerHTML = '<div class="empty-hint">暂无直播源或视频链接，可在上方添加 MP4 / M3U8 地址。</div>';
      return;
    }
    el.streamList.innerHTML = state.streams.map((item, idx) => {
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
    }).join('');
    el.streamList.querySelectorAll('.media-item').forEach((node) => {
      node.addEventListener('click', (e) => {
        if (e.target.closest('.media-del-btn')) return;
        const idx = parseInt(node.dataset.idx, 10);
        playTrack(state.streams[idx], 'streams', idx);
        closePlaylistDrawer(true);
      });
    });
    el.streamList.querySelectorAll('.media-del-btn').forEach((btn) => {
      btn.addEventListener('click', async (e) => {
        e.stopPropagation();
        state.streams.splice(parseInt(btn.dataset.del, 10), 1);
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
      if (line.startsWith('#EXTINF')) { const c = line.lastIndexOf(','); pendingTitle = c >= 0 ? line.slice(c + 1).trim() : ''; }
      else if (line.startsWith('#')) continue;
      else if (/^https?:\/\//i.test(line)) {
        items.push({ id: `m3u_${Date.now()}_${items.length}`, title: pendingTitle || `直播频道 ${items.length + 1}`, url: line, isLive: /\.m3u8/i.test(line), sourceLabel: /\.m3u8/i.test(line) ? 'M3U8 直播' : '网络视频' });
        pendingTitle = '';
      } else if (line.includes(',http')) {
        const idx = line.indexOf(',http');
        const url = line.slice(idx + 1).trim();
        items.push({ id: `txt_${Date.now()}_${items.length}`, title: line.slice(0, idx).trim() || `频道 ${items.length + 1}`, url, isLive: /\.m3u8/i.test(url), sourceLabel: /\.m3u8/i.test(url) ? 'M3U8 直播' : '网络视频' });
      }
    }
    return items;
  }

  function highlightPlayingItems() { renderPhoneMediaList(); renderStreamList(); renderSavedDlnaLists(); }

  function handleLocalFilesSelected(files) {
    if (!files.length) return;
    const startIdx = state.localMedia.length;
    files.forEach((f, idx) => state.localMedia.push({ id: `local_${Date.now()}_${idx}`, title: f.name, url: URL.createObjectURL(f), size: f.size, sourceLabel: '车机本地' }));
    renderPhoneMediaList();
    playTrack(state.localMedia[startIdx], 'local', startIdx);
    closePlaylistDrawer(true);
    showToast(`已导入 ${files.length} 个本地视频文件`);
  }

  // ==================== Built-in 60fps Automotive Live Wallpapers ====================
  const WALLPAPERS = [
    { id: 'aurora', name: '极光座舱', desc: '流光渐变氛围', previewDark: 'linear-gradient(135deg,#060b12,#113a46 52%,#2c1e52)', previewLight: 'linear-gradient(135deg,#fff,#e4effc 52%,#dce4fa)' },
    { id: 'hyperdrive', name: '星际跃迁', desc: '深空/晨光粒子', previewDark: 'linear-gradient(135deg,#03060c,#0d182d 55%,#172b47)', previewLight: 'linear-gradient(135deg,#fff,#edf3fb 55%,#d9e5f5)' },
    { id: 'cyberwave', name: '赛博声波', desc: '律动流光波纹', previewDark: 'linear-gradient(135deg,#080712,#1d1438 50%,#0b333b)', previewLight: 'linear-gradient(135deg,#fff,#eaf0fb 50%,#dceaf2)' },
    { id: 'liquidglass', name: '流体熔岩', desc: '呼吸玻璃光晕', previewDark: 'linear-gradient(135deg,#050a14,#16324f 48%,#3c1f57)', previewLight: 'linear-gradient(135deg,#fff,#e0f2fe 52%,#ede9fe)' },
    { id: 'stardust', name: '星尘脉冲', desc: '柔和护眼粒子', previewDark: 'linear-gradient(135deg,#04070d,#101f2d 55%,#1c1934)', previewLight: 'linear-gradient(135deg,#fff,#f0f9ff 55%,#eef2ff)' },
    { id: 'minimal', name: '极简时钟', desc: '黑白极简渐变', previewDark: 'linear-gradient(135deg,#04070b,#101822 60%,#1a2430)', previewLight: 'linear-gradient(135deg,#fff,#f1f5fb 60%,#dfe7f2)' },
  ];

  function renderWallpaperGrid() {
    const isLight = state.theme === 'light';
    el.wallpaperGrid.innerHTML = WALLPAPERS.map((w) => `
      <div class="wp-card ${isLight ? 'light-card' : ''} ${!state.wallpaperMediaId && state.wallpaperId === w.id ? 'active' : ''}"
           data-wp="${w.id}" style="background:${isLight ? w.previewLight : w.previewDark}">
        <div class="wp-card-name">${w.name}</div>
        <div class="wp-card-desc">${w.desc}</div>
      </div>`).join('');
    el.wallpaperGrid.querySelectorAll('.wp-card').forEach((card) => {
      card.addEventListener('click', () => enterWallpaperMode(card.dataset.wp));
    });
  }

  const wpCtx = el.wallpaperCanvas.getContext('2d');
  const stars = Array.from({ length: 140 }, () => ({ x: (Math.random() - 0.5) * 2, y: (Math.random() - 0.5) * 2, z: Math.random() }));
  const dust = Array.from({ length: 42 }, () => ({
    x: Math.random(), y: Math.random(), r: 16 + Math.random() * 44,
    vx: (Math.random() - 0.5) * 0.0005, vy: -0.0003 - Math.random() * 0.0005, phase: Math.random() * Math.PI * 2,
  }));

  function resizeWallpaperCanvas() {
    const rect = el.playerViewport.getBoundingClientRect();
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
    const w = Math.max(1, Math.round(rect.width * dpr));
    const h = Math.max(1, Math.round(rect.height * dpr));
    if (el.wallpaperCanvas.width !== w || el.wallpaperCanvas.height !== h) {
      el.wallpaperCanvas.width = w; el.wallpaperCanvas.height = h;
    }
  }

  function drawWallpaperLoop(ts) {
    requestAnimationFrame(drawWallpaperLoop);
    if (!isShowingWallpaper() || state.wallpaperMediaId || state.layoutMode === 'mirror-only') return;
    const w = el.wallpaperCanvas.width, h = el.wallpaperCanvas.height;
    if (w < 4 || h < 4) return;
    const t = ts * 0.00055, isLight = state.theme === 'light';

    if (state.wallpaperId === 'aurora') {
      const bg = wpCtx.createLinearGradient(0, 0, w, h);
      if (isLight) { bg.addColorStop(0, '#ffffff'); bg.addColorStop(0.55, '#f1f6fc'); bg.addColorStop(1, '#dde8f6'); }
      else { bg.addColorStop(0, '#03060b'); bg.addColorStop(0.55, '#09121e'); bg.addColorStop(1, '#0c0f1c'); }
      wpCtx.fillStyle = bg; wpCtx.fillRect(0, 0, w, h);
      const blobs = isLight
        ? [{ cx: 0.3 + Math.sin(t * 0.9) * 0.18, cy: 0.34 + Math.cos(t * 0.7) * 0.14, r: 0.54, color: 'rgba(35,116,225,0.14)' }, { cx: 0.72 + Math.cos(t * 0.6) * 0.16, cy: 0.42 + Math.sin(t * 0.8) * 0.16, r: 0.5, color: 'rgba(124,58,237,0.10)' }, { cx: 0.5 + Math.sin(t * 0.5) * 0.2, cy: 0.78 + Math.cos(t * 0.65) * 0.1, r: 0.46, color: 'rgba(20,184,166,0.12)' }]
        : [{ cx: 0.3 + Math.sin(t * 0.9) * 0.18, cy: 0.35 + Math.cos(t * 0.7) * 0.14, r: 0.52, color: 'rgba(62,207,190,0.23)' }, { cx: 0.72 + Math.cos(t * 0.6) * 0.16, cy: 0.42 + Math.sin(t * 0.8) * 0.16, r: 0.5, color: 'rgba(162,118,255,0.20)' }, { cx: 0.5 + Math.sin(t * 0.5) * 0.2, cy: 0.78 + Math.cos(t * 0.65) * 0.1, r: 0.44, color: 'rgba(35,138,225,0.18)' }];
      for (const b of blobs) {
        const g = wpCtx.createRadialGradient(b.cx * w, b.cy * h, 0, b.cx * w, b.cy * h, b.r * Math.max(w, h));
        g.addColorStop(0, b.color); g.addColorStop(1, 'transparent');
        wpCtx.fillStyle = g; wpCtx.fillRect(0, 0, w, h);
      }
    } else if (state.wallpaperId === 'hyperdrive') {
      if (isLight) { const bg = wpCtx.createLinearGradient(0, 0, w, h); bg.addColorStop(0, '#ffffff'); bg.addColorStop(0.6, '#eff4fb'); bg.addColorStop(1, '#dce6f4'); wpCtx.fillStyle = bg; }
      else wpCtx.fillStyle = 'rgba(4,7,14,0.38)';
      wpCtx.fillRect(0, 0, w, h);
      const cx = w / 2, cy = h / 2;
      for (const s of stars) {
        s.z -= 0.0065;
        if (s.z <= 0.02) { s.x = (Math.random() - 0.5) * 2; s.y = (Math.random() - 0.5) * 2; s.z = 1; }
        wpCtx.fillStyle = isLight ? `rgba(35,116,225,${(1 - s.z) * 0.38})` : `rgba(180,240,255,${(1 - s.z) * 0.9})`;
        wpCtx.beginPath(); wpCtx.arc(cx + (s.x / s.z) * (w * 0.45), cy + (s.y / s.z) * (h * 0.45), (1 - s.z) * 3.4, 0, Math.PI * 2); wpCtx.fill();
      }
    } else if (state.wallpaperId === 'cyberwave') {
      const bg = wpCtx.createLinearGradient(0, 0, 0, h);
      if (isLight) { bg.addColorStop(0, '#ffffff'); bg.addColorStop(1, '#e1eaf6'); }
      else { bg.addColorStop(0, '#05070e'); bg.addColorStop(1, '#091620'); }
      wpCtx.fillStyle = bg; wpCtx.fillRect(0, 0, w, h);
      for (let layer = 0; layer < 4; layer++) {
        wpCtx.beginPath(); const baseY = h * (0.48 + layer * 0.11); wpCtx.moveTo(0, h);
        for (let x = 0; x <= w; x += Math.max(12, Math.floor(w / 60))) {
          const nx = x / w;
          wpCtx.lineTo(x, baseY + Math.sin(nx * 6 + t * (1.4 + layer * 0.35) + layer) * (24 + layer * 10) + Math.cos(nx * 11 - t * 1.1) * 14);
        }
        wpCtx.lineTo(w, h); wpCtx.closePath();
        wpCtx.fillStyle = isLight ? (layer % 2 === 0 ? 'rgba(35,116,225,0.08)' : 'rgba(124,58,237,0.07)') : (layer % 2 === 0 ? 'rgba(125,226,209,0.11)' : 'rgba(183,149,255,0.11)');
        wpCtx.fill();
      }
    } else if (state.wallpaperId === 'liquidglass') {
      const bg = wpCtx.createLinearGradient(0, 0, w, h);
      if (isLight) { bg.addColorStop(0, '#ffffff'); bg.addColorStop(0.5, '#f0f7ff'); bg.addColorStop(1, '#e4eaf8'); }
      else { bg.addColorStop(0, '#04070e'); bg.addColorStop(0.5, '#09111d'); bg.addColorStop(1, '#0d0919'); }
      wpCtx.fillStyle = bg; wpCtx.fillRect(0, 0, w, h);
      const pal = isLight ? ['rgba(56,189,248,0.16)', 'rgba(139,92,246,0.12)', 'rgba(45,212,191,0.14)'] : ['rgba(125,226,209,0.22)', 'rgba(183,149,255,0.20)', 'rgba(56,189,248,0.18)'];
      for (let i = 0; i < 5; i++) {
        const ang = t * (0.45 + i * 0.12) + i * 1.3;
        const cx = (0.5 + Math.cos(ang) * 0.34) * w, cy = (0.5 + Math.sin(ang * 1.25) * 0.28) * h;
        const rad = (0.28 + 0.08 * Math.sin(t + i)) * Math.max(w, h);
        const g = wpCtx.createRadialGradient(cx, cy, 0, cx, cy, rad);
        g.addColorStop(0, pal[i % pal.length]); g.addColorStop(1, 'transparent');
        wpCtx.fillStyle = g; wpCtx.fillRect(0, 0, w, h);
      }
    } else if (state.wallpaperId === 'stardust') {
      const bg = wpCtx.createLinearGradient(0, 0, 0, h);
      if (isLight) { bg.addColorStop(0, '#ffffff'); bg.addColorStop(1, '#e3ecf7'); }
      else { bg.addColorStop(0, '#04070c'); bg.addColorStop(1, '#0c1320'); }
      wpCtx.fillStyle = bg; wpCtx.fillRect(0, 0, w, h);
      for (const p of dust) {
        p.x = (p.x + p.vx + 1) % 1; p.y = (p.y + p.vy + 1) % 1;
        const pulse = 0.55 + 0.45 * Math.sin(t * 2.2 + p.phase);
        const px = p.x * w, py = p.y * h;
        const g = wpCtx.createRadialGradient(px, py, 0, px, py, p.r * pulse);
        g.addColorStop(0, isLight ? `rgba(35,116,225,${0.14 * pulse})` : `rgba(125,226,209,${0.24 * pulse})`);
        g.addColorStop(1, 'transparent');
        wpCtx.fillStyle = g; wpCtx.beginPath(); wpCtx.arc(px, py, p.r * pulse, 0, Math.PI * 2); wpCtx.fill();
      }
    } else {
      const g = wpCtx.createRadialGradient(w * 0.5, h * 0.35, 0, w * 0.5, h * 0.5, Math.max(w, h) * 0.8);
      if (isLight) { g.addColorStop(0, '#ffffff'); g.addColorStop(0.6, '#f1f5fb'); g.addColorStop(1, '#dce5f1'); }
      else { g.addColorStop(0, '#14202e'); g.addColorStop(0.58, '#080e16'); g.addColorStop(1, '#020407'); }
      wpCtx.fillStyle = g; wpCtx.fillRect(0, 0, w, h);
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
    document.querySelectorAll('[data-widget-clock]').forEach((node) => { node.textContent = `${hh}:${mm}`; });
    document.querySelectorAll('[data-widget-date]').forEach((node) => { node.textContent = `${now.getMonth() + 1}月${now.getDate()}日 ${week}`; });
  }

  // ==================== Settings Dropdown Sync ====================
  function setSelectValue(selectEl, val) {
    if (!selectEl) return;
    const strVal = String(val);
    if (Array.from(selectEl.options).some((o) => o.value === strVal)) selectEl.value = strVal;
  }

  function syncConfigPills() {
    setSelectValue(el.selAutoFullscreen, state.autoFullscreen ? '1' : '0');
    setSelectValue(el.selUiScale, String(state.uiScale));
    setSelectValue(el.selTransport, state.transport);
    setSelectValue(el.selResolution, state.config.maxSide);
    setSelectValue(el.selFps, state.config.fps);
    const qNorm = state.config.quality <= 76 ? 70 : (state.config.quality >= 89 ? 92 : 85);
    setSelectValue(el.selQuality, qNorm);
    setSelectValue(el.selCustomDpi, state.config.customDpi || 0);
    if (el.rangeHomePlayerPct) el.rangeHomePlayerPct.value = String(state.homePlayerPct);
    if (el.valHomePlayerPct) el.valHomePlayerPct.textContent = `${state.homePlayerPct}%`;
    if (el.rangeSlotSplitPct) el.rangeSlotSplitPct.value = String(state.slot1Pct);
    if (el.valSlotSplitPct) el.valSlotSplitPct.textContent = `${state.slot1Pct}% : ${100 - state.slot1Pct}%`;
    setSelectValue(el.selMirrorHudTimeout, state.mirrorHudTimeout);
    setSelectValue(el.selWpBrightnessMode, state.wpBrightnessMode);
    setSelectValue(el.selWidthPreset, state.widthMode);
    setSelectValue(el.selAutoWallpaper, state.autoWallpaperOnStop ? '1' : '0');
    setSelectValue(el.selDlnaKeepOnStop, state.dlnaKeepOnStop ? '1' : '0');
    setSelectValue(el.selDisconnectMode, state.disconnectMode);
  }

  // ==================== Event Wiring ====================
  function bindEvents() {
    // Sole Master Control: Bottom-Left Floating Orb <-> Left Vertical Rail
    el.cockpitOrb.addEventListener('click', (e) => {
      e.stopPropagation();
      expandMasterRail(true);
    });
    el.btnRailShrink.addEventListener('click', (e) => {
      e.stopPropagation();
      shrinkMasterRailToOrb();
    });
    el.cockpitRail.addEventListener('pointerdown', (e) => {
      e.stopPropagation();
      resetRailShrinkTimer();
    });

    document.querySelectorAll('.rail-btn[data-layout]').forEach((btn) => {
      btn.addEventListener('click', () => setLayoutMode(btn.dataset.layout, false));
    });

    el.btnRailCarLink.addEventListener('click', () => openCarLinkModal(0, 'curated'));
    if (el.btnMirrorPickApp) el.btnMirrorPickApp.addEventListener('click', () => openCarLinkModal(0, 'curated'));
    if (el.btnStandbyPickBgApp) el.btnStandbyPickBgApp.addEventListener('click', () => openCarLinkModal(0, 'curated'));
    if (el.btnHomeScreenOff) el.btnHomeScreenOff.addEventListener('click', togglePhoneScreenOff);
    if (el.btnToggleHomePlayer) el.btnToggleHomePlayer.addEventListener('click', () => toggleHomePlayerSpace());
    if (el.btnToggleHomeModules) el.btnToggleHomeModules.addEventListener('click', () => toggleHomeModulesCollapsed());
    if (el.btnPlayerCornerHide) el.btnPlayerCornerHide.addEventListener('click', (e) => { e.stopPropagation(); toggleHomePlayerSpace(true); });
    if (el.btnPlayerCornerRestoreModules) el.btnPlayerCornerRestoreModules.addEventListener('click', (e) => { e.stopPropagation(); toggleHomeModulesCollapsed(false); });
    if (el.btnToggleThirdSlot) el.btnToggleThirdSlot.addEventListener('click', toggleHomeThirdSlot);
    if (el.btnHomeAddApps) el.btnHomeAddApps.addEventListener('click', () => openCarLinkModal(state.selectedTargetSlot, 'all'));
    if (el.btnHomeOpenVideo) {
      el.btnHomeOpenVideo.addEventListener('click', () => {
        if (state.homePlayerHidden) toggleHomePlayerSpace(false);
        openPlaylistDrawer('dlna');
      });
    }
    const toggleTheme = () => { applyTheme(state.theme === 'dark' ? 'light' : 'dark'); resetRailShrinkTimer(); };
    el.btnRailTheme.addEventListener('click', toggleTheme);
    el.btnWpThemeToggle.addEventListener('click', toggleTheme);

    el.btnRailSettings.addEventListener('click', () => {
      shrinkMasterRailToOrb();
      closeWallpaperRightPanel();
      closeMirrorMoreMenu();
      fetchStatus();
      syncConfigPills();
      el.settingsModal.classList.remove('hidden');
    });
    el.btnCloseSettings.addEventListener('click', () => el.settingsModal.classList.add('hidden'));
    el.settingsModal.addEventListener('click', (e) => { if (e.target === el.settingsModal) el.settingsModal.classList.add('hidden'); });

    el.btnRailFullscreen.addEventListener('click', () => { togglePageFullscreen(); shrinkMasterRailToOrb(); });
    document.addEventListener('fullscreenchange', syncFullscreenButtons);
    document.addEventListener('webkitfullscreenchange', syncFullscreenButtons);

    // CarLink, Background VirtualDisplay & Phone Music Modal
    el.btnCarLinkApps.addEventListener('click', () => openCarLinkModal(0, 'curated'));
    el.btnCloseCarLink.addEventListener('click', () => el.carLinkModal.classList.add('hidden'));
    el.carLinkModal.addEventListener('click', (e) => { if (e.target === el.carLinkModal) el.carLinkModal.classList.add('hidden'); });
    el.btnRefreshCarLink.addEventListener('click', () => {
      const p = state.carLinkTab === 'all' ? loadAllInstalledApps() : loadCarLinkApps();
      p.then(() => showToast('已重新扫描手机应用'));
    });
    document.querySelectorAll('.slot-target-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        state.selectedTargetSlot = parseInt(btn.dataset.targetSlot, 10) || 0;
        state.carLinkLaunchMode = 'bg';
        localStorage.setItem(STORAGE_KEYS.carLinkMode, 'bg');
        updateBgVirtualDisplayUi();
      });
    });
    if (el.btnCarLinkTabCurated) {
      el.btnCarLinkTabCurated.addEventListener('click', () => {
        state.carLinkTab = 'curated';
        syncCarLinkTabUi();
        renderCarLinkApps();
      });
    }
    if (el.btnCarLinkTabAll) {
      el.btnCarLinkTabAll.addEventListener('click', () => {
        state.carLinkTab = 'all';
        syncCarLinkTabUi();
        loadAllInstalledApps();
      });
    }
    if (el.inputAppSearch) {
      el.inputAppSearch.addEventListener('input', () => {
        state.appSearchQuery = el.inputAppSearch.value || '';
        renderCarLinkApps();
      });
    }
    el.btnCarLinkModeBg.addEventListener('click', () => {
      state.carLinkLaunchMode = 'bg';
      localStorage.setItem(STORAGE_KEYS.carLinkMode, 'bg');
      updateBgVirtualDisplayUi();
      showToast('已切换：点击应用将在独立后台虚拟屏启动（不冻结）');
    });
    el.btnCarLinkModeFg.addEventListener('click', () => {
      state.carLinkLaunchMode = 'fg';
      localStorage.setItem(STORAGE_KEYS.carLinkMode, 'fg');
      updateBgVirtualDisplayUi();
      showToast('已切换：点击应用将在手机前台打开');
    });
    el.btnStopBgVd.addEventListener('click', async () => {
      try {
        const resp = await authFetch(apiUrl('/api/vdisplay/stop'), { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
        const data = await resp.json().catch(() => ({}));
        state.bgVirtualDisplay = data.bgVirtualDisplay || { active: false, activeCount: 0, displayId: -1, activePackage: '', activeAppName: '', slots: [] };
        updateBgVirtualDisplayUi();
        showToast('已销毁全部后台虚拟屏');
      } catch (_) {}
    });
    el.btnPhoneMusicPrev.addEventListener('click', () => { sendPhoneMediaAction('prev'); showToast('手机音乐：上一曲'); });
    el.btnPhoneMusicPlay.addEventListener('click', () => { sendPhoneMediaAction('play_pause'); showToast('手机音乐：播放 / 暂停'); });
    el.btnPhoneMusicNext.addEventListener('click', () => { sendPhoneMediaAction('next'); showToast('手机音乐：下一曲'); });
    el.btnPhoneMusicMute.addEventListener('click', () => { sendPhoneMediaAction('mute'); showToast('手机音乐：静音切换'); });

    // Security PIN Lock Numpad Events
    el.pinNumpad.querySelectorAll('.pin-key[data-digit]').forEach((btn) => {
      btn.addEventListener('click', () => {
        if (state.pinBuffer.length >= 6) return;
        state.pinBuffer += btn.dataset.digit;
        renderPinBoxes();
        if (state.pinBuffer.length === 6) submitPinPairing(state.pinBuffer);
      });
    });
    el.btnPinClear.addEventListener('click', () => {
      state.pinBuffer = '';
      el.pinErrorText.classList.add('hidden');
      renderPinBoxes();
    });
    el.btnPinBackspace.addEventListener('click', () => {
      state.pinBuffer = state.pinBuffer.slice(0, -1);
      renderPinBoxes();
    });

    // Save & Name DLNA Modal + Right-Side Quick Switcher Events
    el.btnSaveDlnaStream.addEventListener('click', (e) => { e.stopPropagation(); openSaveDlnaModal(null); });
    el.btnSaveCurrentInDrawer.addEventListener('click', () => openSaveDlnaModal(null));
    el.btnQuickSaveDlna.addEventListener('click', () => openSaveDlnaModal(null));
    el.btnToggleDlnaQuick.addEventListener('click', (e) => {
      e.stopPropagation();
      el.dlnaRightSwitcher.classList.toggle('expanded');
    });
    const closeSaveDlna = () => el.saveDlnaModal.classList.add('hidden');
    el.btnCloseSaveDlna.addEventListener('click', closeSaveDlna);
    el.btnCancelSaveDlna.addEventListener('click', closeSaveDlna);
    el.saveDlnaModal.addEventListener('click', (e) => { if (e.target === el.saveDlnaModal) closeSaveDlna(); });
    document.querySelectorAll('.save-tag-btn').forEach((btn) => {
      btn.addEventListener('click', () => {
        state.pendingSaveDlnaTag = btn.dataset.tag || 'DLNA 收藏';
        document.querySelectorAll('.save-tag-btn').forEach((b) => b.classList.toggle('active', b === btn));
      });
    });
    el.saveDlnaForm.addEventListener('submit', async (e) => {
      e.preventDefault();
      const title = el.inputSaveDlnaName.value.trim();
      if (!title || !state.pendingSaveDlnaUrl) return;
      if (state.editingDlnaId) {
        const target = state.dlnaSaved.find((x) => x.id === state.editingDlnaId);
        if (target) {
          target.title = title;
          target.tag = state.pendingSaveDlnaTag || target.tag || 'DLNA 收藏';
          target.sourceLabel = `${target.tag} · 独立直连`;
        }
      } else {
        state.dlnaSaved.unshift(normalizeSavedDlnaItem({
          id: `dlna_saved_${Date.now()}`,
          title,
          url: state.pendingSaveDlnaUrl,
          isHls: state.pendingSaveDlnaIsHls,
          tag: state.pendingSaveDlnaTag || 'DLNA 收藏',
          savedAt: Date.now(),
        }));
      }
      if (state.currentTrack && (state.currentTrack.directUrl === state.pendingSaveDlnaUrl || state.currentTrack.url === state.pendingSaveDlnaUrl)) {
        state.currentTrack.title = title;
        el.playerTitle.textContent = title;
      }
      await persistSavedDlnaStreams();
      closeSaveDlna();
      showToast(`已保存推流「${title}」，可在右侧随时切换`);
    });

    // Manual Phone Switch Modal
    el.btnOpenPhoneSwitchFromSettings.addEventListener('click', () => {
      el.settingsModal.classList.add('hidden');
      openPhoneSwitchModal();
    });
    el.btnClosePhoneSwitch.addEventListener('click', () => el.phoneSwitchModal.classList.add('hidden'));
    el.phoneSwitchModal.addEventListener('click', (e) => { if (e.target === el.phoneSwitchModal) el.phoneSwitchModal.classList.add('hidden'); });
    el.phoneHostForm.addEventListener('submit', (e) => { e.preventDefault(); switchPhoneHost(el.inputPhoneHost.value); });
    el.btnScanLanPhones.addEventListener('click', scanLanPhones);

    // Mirror Auto-Hide HUD & Secondary Menu
    el.mirrorRevealTop.addEventListener('click', (e) => { e.stopPropagation(); showMirrorHud(true); });
    el.mirrorRevealBottom.addEventListener('click', (e) => { e.stopPropagation(); showMirrorHud(true); });
    el.mirrorDragBar.addEventListener('pointerdown', () => showMirrorHud(true));
    document.querySelector('.mirror-hud-bottom').addEventListener('pointerdown', () => showMirrorHud(true));
    el.mirrorMoreMenu.addEventListener('pointerdown', (e) => e.stopPropagation());

    el.btnMirrorFloatTop.addEventListener('click', () => setMirrorFloating(!state.mirrorFloating));
    el.btnMirrorFullscreenTop.addEventListener('click', toggleMirrorFullscreen);
    el.btnMirrorMore.addEventListener('click', (e) => {
      e.stopPropagation();
      const opening = el.mirrorMoreMenu.classList.contains('hidden');
      if (opening) {
        closeWallpaperRightPanel();
        el.mirrorMoreMenu.classList.remove('hidden');
        el.btnMirrorMore.classList.add('active');
        showMirrorHud(false);
      } else {
        closeMirrorMoreMenu();
        resetMirrorHudTimer();
      }
    });
    el.btnCloseMirrorMore.addEventListener('click', () => { closeMirrorMoreMenu(); resetMirrorHudTimer(); });

    el.btnMoreFitContain.addEventListener('click', () => { state.mirrorFit = 'contain'; applyMirrorCanvasTransform(); showToast('画面填充：适应完整显示'); });
    el.btnMoreFitCover.addEventListener('click', () => { state.mirrorFit = 'cover'; applyMirrorCanvasTransform(); showToast('画面填充：铺满无黑边'); });
    el.btnMoreAutoWidth.addEventListener('click', () => {
      setMirrorFloating(false, true); state.widthMode = 'auto'; localStorage.setItem(STORAGE_KEYS.widthMode, 'auto');
      syncConfigPills(); updateMirrorWidth(); closeMirrorMoreMenu(); resetMirrorHudTimer(); showToast('已贴合手机比例');
    });
    el.btnMoreEdgeSplit.addEventListener('click', () => { setMirrorFloating(false, true); setLayoutMode('split'); closeMirrorMoreMenu(); showToast('已切换左贴边双屏'); });
    el.btnMoreFloat.addEventListener('click', () => { closeMirrorMoreMenu(); setMirrorFloating(!state.mirrorFloating); });
    el.btnMoreRotate.addEventListener('click', () => {
      state.mirrorRotation = (state.mirrorRotation + 90) % 360;
      applyMirrorCanvasTransform();
      if (state.widthMode === 'auto') updateMirrorWidth();
      scheduleViewportHint(false);
      if (state.transport === 'ws' && state.lastRawBlob) decodeAndRenderBlob(state.lastRawBlob);
    });
    el.btnMoreFreeze.addEventListener('click', () => {
      state.mirrorFrozen = !state.mirrorFrozen;
      el.btnMoreFreeze.classList.toggle('active', state.mirrorFrozen);
      el.mirrorFreezeLabel.textContent = state.mirrorFrozen ? '恢复画面' : '冻结画面';
      showToast(state.mirrorFrozen ? '投屏画面已冻结' : '投屏画面已恢复');
    });
    el.btnMoreOpenSettings.addEventListener('click', () => { closeMirrorMoreMenu(); el.btnRailSettings.click(); });

    el.btnNavBack.addEventListener('click', () => { sendWsCommand({ type: 'nav_key', key: 'back' }); resetMirrorHudTimer(); });
    el.btnNavHome.addEventListener('click', () => { sendWsCommand({ type: 'nav_key', key: 'home' }); resetMirrorHudTimer(); });
    el.btnNavRecents.addEventListener('click', () => { sendWsCommand({ type: 'nav_key', key: 'recents' }); resetMirrorHudTimer(); });
    el.btnToggleTouch.addEventListener('click', () => {
      if (!state.touchServiceEnabled) { showToast('请先在手机 App 开启「车机反向触控（无障碍）」', 3200); return; }
      state.touchInteractive = !state.touchInteractive;
      updateTouchControlUi();
      showToast(state.touchInteractive ? '车机反向触控已开启' : '车机反向触控已暂停');
      resetMirrorHudTimer();
    });

    // Standby & Disconnect Pill
    el.btnReconnectMirror.addEventListener('click', startMirrorStream);
    el.btnPureWallpaperMode.addEventListener('click', () => { state.autoCollapsedByStop = false; setLayoutMode('wallpaper-only'); applyDisconnectPromptUi(); });
    el.btnHideStandby.addEventListener('click', () => { state.disconnectDismissed = true; applyDisconnectPromptUi(); showToast('已隐藏等待卡片'); });
    el.btnMiniRestoreSplit.addEventListener('click', () => { state.autoCollapsedByStop = false; state.disconnectDismissed = false; setLayoutMode('split'); applyDisconnectPromptUi(); });
    el.btnMiniReconnect.addEventListener('click', () => { startMirrorStream(); showToast('正在尝试重新连接手机…'); });
    el.btnMiniDismiss.addEventListener('click', () => { state.disconnectDismissed = true; el.miniDisconnectPill.classList.add('hidden'); });

    // Right-Side Wallpaper Control Panel & Click-Outside Dismissal
    el.btnCloseWpPanel.addEventListener('click', closeWallpaperRightPanel);
    el.wallpaperRightPanel.addEventListener('pointerdown', (e) => { e.stopPropagation(); resetWpPanelAutoHide(); });

    document.addEventListener('pointerdown', (e) => {
      if (state.railExpanded && !e.target.closest('#cockpitRail') && !e.target.closest('#cockpitOrb')) {
        shrinkMasterRailToOrb();
      }
      if (state.wpPanelOpen && !e.target.closest('#wallpaperRightPanel') && !e.target.closest('#playerViewport')) {
        closeWallpaperRightPanel();
      }
      if (!el.mirrorMoreMenu.classList.contains('hidden') && !e.target.closest('#mirrorMoreMenu') && !e.target.closest('#btnMirrorMore')) {
        closeMirrorMoreMenu(); resetMirrorHudTimer();
      }
      if (el.dlnaRightSwitcher && el.dlnaRightSwitcher.classList.contains('expanded') && !e.target.closest('#dlnaRightSwitcher')) {
        el.dlnaRightSwitcher.classList.remove('expanded');
      }
    });

    // Brightness Mode, Sliders & Clock Size
    el.btnWpModeAuto.addEventListener('click', () => { state.wpBrightnessMode = 'auto'; localStorage.setItem(STORAGE_KEYS.wpBrightnessMode, 'auto'); applyWallpaperBrightness(); resetWpPanelAutoHide(); });
    el.btnWpModeManual.addEventListener('click', () => { state.wpBrightnessMode = 'manual'; localStorage.setItem(STORAGE_KEYS.wpBrightnessMode, 'manual'); applyWallpaperBrightness(); resetWpPanelAutoHide(); });
    el.wpBrightnessSlider.addEventListener('input', () => { state.wpBrightness = parseInt(el.wpBrightnessSlider.value, 10) || 100; localStorage.setItem(STORAGE_KEYS.wpBrightness, String(state.wpBrightness)); applyWallpaperBrightness(); resetWpPanelAutoHide(); });
    el.wpMaskSlider.addEventListener('input', () => { state.wpMaskOpacity = parseInt(el.wpMaskSlider.value, 10) || 0; localStorage.setItem(STORAGE_KEYS.wpMaskOpacity, String(state.wpMaskOpacity)); applyWallpaperBrightness(); resetWpPanelAutoHide(); });
    el.btnWpAutoTheme.addEventListener('click', () => {
      state.wpAutoTheme = !state.wpAutoTheme; localStorage.setItem(STORAGE_KEYS.wpAutoTheme, state.wpAutoTheme ? '1' : '0');
      applyWallpaperBrightness(); showToast(state.wpAutoTheme ? '已开启按时间自动切换日间/夜间主题' : '已关闭按时间切换日夜');
    });

    el.btnWpToggleClock.addEventListener('click', () => { state.showClock = !state.showClock; localStorage.setItem(STORAGE_KEYS.clock, state.showClock ? '1' : '0'); applyClockSettings(); });
    el.btnWpToggleDate.addEventListener('click', () => { state.showClockDate = !state.showClockDate; localStorage.setItem(STORAGE_KEYS.clockDate, state.showClockDate ? '1' : '0'); applyClockSettings(); });
    el.wpClockSizeSlider.addEventListener('input', () => { state.clockScale = clamp(parseInt(el.wpClockSizeSlider.value, 10) || 100, 50, 180); localStorage.setItem(STORAGE_KEYS.clockScale, String(state.clockScale)); applyClockSettings(); resetWpPanelAutoHide(); });
    document.querySelectorAll('.wp-size-preset').forEach((btn) => {
      btn.addEventListener('click', () => { state.clockScale = clamp(parseInt(btn.dataset.scale, 10) || 100, 50, 180); localStorage.setItem(STORAGE_KEYS.clockScale, String(state.clockScale)); applyClockSettings(); resetWpPanelAutoHide(); });
    });

    el.btnRefreshWallpapers.addEventListener('click', () => loadPhoneWallpapers().then(() => showToast('已刷新壁纸库')));
    el.btnPickPhoneVideoAsWp.addEventListener('click', () => {
      const opening = el.phoneVideoWpPicker.classList.contains('hidden');
      el.phoneVideoWpPicker.classList.toggle('hidden', !opening);
      if (opening) { loadPhoneMedia(); renderPhoneVideoWpPicker(); }
    });
    el.wallpaperFileInput.addEventListener('change', async (e) => {
      const files = Array.from(e.target.files || []);
      if (!files.length) return;
      let firstItem = null;
      for (let i = 0; i < files.length; i++) {
        const f = files[i], id = `localwp_${Date.now()}_${i}`;
        const item = { id, title: f.name, mimeType: f.type || 'video/mp4', size: f.size, url: URL.createObjectURL(f) };
        if (f.size <= 120 * 1024 * 1024) await OfflineWallpaperDB.put({ id, title: f.name, mimeType: item.mimeType, size: f.size, blob: f, savedAt: Date.now() });
        if (!firstItem) firstItem = item;
      }
      await refreshOfflineWallpapers(); renderCustomWallpaperList();
      if (firstItem) { applyMediaWallpaper(firstItem, { autoCache: false }); showToast(`已设为离线动态壁纸：${firstItem.title}`); }
      e.target.value = '';
    });

    // Dedicated Video Controls
    el.btnToggleDrawer.addEventListener('click', () => { if (el.playlistDrawer.classList.contains('open')) closePlaylistDrawer(); else openPlaylistDrawer(); });
    el.btnCloseDrawer.addEventListener('click', () => closePlaylistDrawer());
    el.btnStopVideo.addEventListener('click', () => { stopVideoPlayback(); showToast('已关闭视频'); });

    el.btnEmptyOpenSavedDlna.addEventListener('click', () => openPlaylistDrawer('dlna'));
    el.btnEmptyOpenPhone.addEventListener('click', () => openPlaylistDrawer('phone'));
    el.btnEmptyOpenStreams.addEventListener('click', () => openPlaylistDrawer('streams'));
    el.localFileInputEmpty.addEventListener('change', (e) => { handleLocalFilesSelected(Array.from(e.target.files || [])); e.target.value = ''; });

    el.btnPlayPause.addEventListener('click', () => {
      if (state.playerMode !== 'video') { openPlaylistDrawer('phone'); return; }
      if (el.mediaVideo.paused) el.mediaVideo.play().catch(() => {});
      else el.mediaVideo.pause();
    });
    el.btnPrevTrack.addEventListener('click', () => playStep(-1));
    el.btnNextTrack.addEventListener('click', () => playStep(1));
    el.btnMute.addEventListener('click', () => { el.mediaVideo.muted = !el.mediaVideo.muted; el.btnMute.textContent = el.mediaVideo.muted ? '🔇' : '🔊'; });
    el.btnSpeed.addEventListener('click', () => {
      state.speedIdx = (state.speedIdx + 1) % state.speeds.length;
      const spd = state.speeds[state.speedIdx];
      el.mediaVideo.playbackRate = spd; el.btnSpeed.textContent = `${spd}x`;
    });
    el.btnLoop.addEventListener('click', () => { state.loopMode = state.loopMode === 'list' ? 'single' : 'list'; el.btnLoop.textContent = state.loopMode === 'list' ? '列表循环' : '单曲循环'; });
    el.btnPlayerFit.addEventListener('click', () => {
      const order = ['contain', 'cover', 'fill'], labels = { contain: '适应', cover: '铺满', fill: '拉伸' };
      const next = order[(order.indexOf(state.fitMode) + 1) % order.length];
      state.fitMode = next;
      el.playerViewport.classList.remove('fit-contain', 'fit-cover', 'fit-fill');
      el.playerViewport.classList.add(`fit-${next}`);
      el.btnPlayerFit.textContent = labels[next];
    });
    el.btnPlayerFullscreen.addEventListener('click', toggleVideoFullscreen);
    el.btnRetryPlay.addEventListener('click', () => { if (state.currentTrack) playTrack(state.currentTrack); });
    el.btnErrorCloseVideo.addEventListener('click', stopVideoPlayback);
    el.mediaVideo.addEventListener('dblclick', toggleVideoFullscreen);

    document.querySelectorAll('.drawer-tab').forEach((tab) => {
      tab.addEventListener('click', () => {
        document.querySelectorAll('.drawer-tab').forEach((t) => t.classList.remove('active'));
        document.querySelectorAll('.drawer-pane').forEach((p) => p.classList.remove('active'));
        tab.classList.add('active');
        const paneId = tab.dataset.tab === 'streams' ? 'tabStreams' : (tab.dataset.tab === 'dlna' ? 'tabDlnaSaved' : 'tabPhone');
        const pane = $(paneId);
        if (pane) pane.classList.add('active');
      });
    });

    el.btnRefreshPhoneMedia.addEventListener('click', () => loadPhoneMedia().then(() => showToast(`已刷新手机视频（共 ${state.phoneMedia.length} 个）`)));
    el.localFileInput.addEventListener('change', (e) => { handleLocalFilesSelected(Array.from(e.target.files || [])); e.target.value = ''; });
    el.addUrlForm.addEventListener('submit', async (e) => {
      e.preventDefault();
      const url = el.inputStreamUrl.value.trim();
      if (!url) return;
      const title = el.inputStreamTitle.value.trim() || url.split('/').pop().split('?')[0] || '自定义流媒体';
      const item = { id: `url_${Date.now()}`, title, url, isLive: /\.m3u8/i.test(url), sourceLabel: /\.m3u8/i.test(url) ? 'M3U8 直播' : '网络视频' };
      state.streams.unshift(item); await saveStreamsToServer(); renderStreamList();
      playTrack(item, 'streams', 0); closePlaylistDrawer(true);
      el.inputStreamTitle.value = ''; el.inputStreamUrl.value = '';
      showToast(`已添加并开始播放：${title}`);
    });

    // M3U Batch Import Modal
    el.btnOpenM3uImport.addEventListener('click', () => el.m3uModal.classList.remove('hidden'));
    const closeM3u = () => el.m3uModal.classList.add('hidden');
    el.btnCloseM3u.addEventListener('click', closeM3u);
    el.btnCancelM3u.addEventListener('click', closeM3u);
    el.m3uModal.addEventListener('click', (e) => { if (e.target === el.m3uModal) closeM3u(); });
    el.m3uFileInput.addEventListener('change', (e) => {
      const file = e.target.files && e.target.files[0]; if (!file) return;
      const reader = new FileReader(); reader.onload = () => { el.m3uTextArea.value = String(reader.result || ''); };
      reader.readAsText(file, 'utf-8'); e.target.value = '';
    });
    el.btnConfirmM3u.addEventListener('click', async () => {
      const parsed = parseM3uText(el.m3uTextArea.value);
      if (!parsed.length) { showToast('未识别到有效的 http/https 直播流链接'); return; }
      state.streams = [...parsed, ...state.streams]; await saveStreamsToServer(); renderStreamList();
      closeM3u(); el.m3uTextArea.value = ''; showToast(`成功导入 ${parsed.length} 个直播源/视频`);
    });

    // Settings Dropdowns
    el.selAutoFullscreen.addEventListener('change', () => {
      state.autoFullscreen = el.selAutoFullscreen.value === '1';
      localStorage.setItem(STORAGE_KEYS.autoFullscreen, el.selAutoFullscreen.value);
      if (state.autoFullscreen && !isNativeFullscreen()) {
        state.userExitedFullscreen = false;
        requestNativeFullscreen(true);
      }
      showToast(state.autoFullscreen ? '已开启打开后自动全屏' : '已关闭自动全屏');
    });
    el.selUiScale.addEventListener('change', () => {
      applyUiScale(parseFloat(el.selUiScale.value));
      showToast(`车机按键缩放已设为 ${Math.round(state.uiScale * 100)}%`);
    });
    el.selTransport.addEventListener('change', () => {
      state.transport = el.selTransport.value; localStorage.setItem(STORAGE_KEYS.transport, state.transport);
      startMirrorStream(); showToast(state.transport === 'ws' ? '已切换至 WebSocket 低延迟模式' : '已切换至 MJPEG 兼容模式');
    });
    el.selResolution.addEventListener('change', () => pushConfigToPhone({ maxSide: parseInt(el.selResolution.value, 10) }));
    el.selFps.addEventListener('change', () => pushConfigToPhone({ fps: parseInt(el.selFps.value, 10) }));
    el.selQuality.addEventListener('change', () => pushConfigToPhone({ quality: parseInt(el.selQuality.value, 10) }));
    if (el.selCustomDpi) {
      el.selCustomDpi.addEventListener('change', () => {
        const dpi = parseInt(el.selCustomDpi.value, 10) || 0;
        pushConfigToPhone({ customDpi: dpi });
      });
    }
    if (el.rangeHomePlayerPct) {
      el.rangeHomePlayerPct.addEventListener('input', () => setHomePlayerPct(parseInt(el.rangeHomePlayerPct.value, 10)));
      el.rangeHomePlayerPct.addEventListener('change', () => scheduleAllActiveSlotHints(true));
    }
    if (el.rangeSlotSplitPct) {
      el.rangeSlotSplitPct.addEventListener('input', () => setSlot1SplitPct(parseInt(el.rangeSlotSplitPct.value, 10)));
      el.rangeSlotSplitPct.addEventListener('change', () => scheduleAllActiveSlotHints(true));
    }
    el.selMirrorHudTimeout.addEventListener('change', () => {
      state.mirrorHudTimeout = parseInt(el.selMirrorHudTimeout.value, 10) || 0;
      localStorage.setItem(STORAGE_KEYS.mirrorHudTimeout, String(state.mirrorHudTimeout));
      if (state.mirrorHudTimeout === 0) { showMirrorHud(false); showToast('投屏按键已设为常驻显示'); }
      else { resetMirrorHudTimer(); showToast(`投屏按键将在 ${state.mirrorHudTimeout / 1000} 秒后自动隐藏`); }
    });
    el.selWpBrightnessMode.addEventListener('change', () => {
      state.wpBrightnessMode = el.selWpBrightnessMode.value; localStorage.setItem(STORAGE_KEYS.wpBrightnessMode, state.wpBrightnessMode);
      applyWallpaperBrightness();
    });
    el.selWidthPreset.addEventListener('change', () => {
      state.widthMode = el.selWidthPreset.value; localStorage.setItem(STORAGE_KEYS.widthMode, state.widthMode); updateMirrorWidth();
    });
    el.selAutoWallpaper.addEventListener('change', () => {
      state.autoWallpaperOnStop = el.selAutoWallpaper.value === '1'; localStorage.setItem(STORAGE_KEYS.autoWallpaperOnStop, el.selAutoWallpaper.value);
    });
    el.selDlnaKeepOnStop.addEventListener('change', () => {
      state.dlnaKeepOnStop = el.selDlnaKeepOnStop.value === '1'; localStorage.setItem(STORAGE_KEYS.dlnaKeepOnStop, el.selDlnaKeepOnStop.value);
    });
    el.selDisconnectMode.addEventListener('change', () => {
      state.disconnectMode = el.selDisconnectMode.value; state.disconnectDismissed = false;
      localStorage.setItem(STORAGE_KEYS.disconnectMode, state.disconnectMode); applyDisconnectPromptUi();
    });

    window.addEventListener('resize', () => {
      updateMirrorWidth(); layoutMirrorCanvas(); layoutAllSecondarySlots(); resizeWallpaperCanvas();
      scheduleViewportHint(false); scheduleAllActiveSlotHints(false);
    });
    if (typeof ResizeObserver === 'function') {
      const ro = new ResizeObserver(() => {
        layoutMirrorCanvas(); layoutAllSecondarySlots(); resizeWallpaperCanvas();
        scheduleViewportHint(false); scheduleAllActiveSlotHints(false);
      });
      ro.observe(el.mirrorViewport); ro.observe(el.playerViewport);
      document.querySelectorAll('.slot-live-viewport').forEach((vp) => ro.observe(vp));
    }

    window.addEventListener('keydown', (e) => {
      if (state.authRequired && !el.pinLockModal.classList.contains('hidden')) {
        if (/^\d$/.test(e.key) && state.pinBuffer.length < 6) {
          state.pinBuffer += e.key;
          renderPinBoxes();
          if (state.pinBuffer.length === 6) submitPinPairing(state.pinBuffer);
        } else if (e.key === 'Backspace') {
          state.pinBuffer = state.pinBuffer.slice(0, -1);
          renderPinBoxes();
        }
        return;
      }
      if (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA') return;
      if (e.key === 'f' || e.key === 'F') togglePageFullscreen();
      if (e.key === '0') setLayoutMode('home');
      if (e.key === '1') setLayoutMode('split');
      if (e.key === '2') setLayoutMode('mirror-only');
      if (e.key === '3') setLayoutMode('video-only');
      if (e.key === '4') setLayoutMode('wallpaper-only');
      if (e.key === 'Escape') {
        if (state.zoomedSlotId > 0) setZoomedSlot(-1);
        closeWallpaperRightPanel(); closeMirrorMoreMenu(); closePlaylistDrawer(true); el.carLinkModal.classList.add('hidden'); el.saveDlnaModal.classList.add('hidden');
      }
      if (e.key === ' ' && state.playerMode === 'video') { e.preventDefault(); el.mediaVideo.paused ? el.mediaVideo.play() : el.mediaVideo.pause(); }
    });
  }

  // ==================== Boot ====================
  async function init() {
    if ('serviceWorker' in navigator && (location.protocol === 'https:' || location.hostname === 'localhost' || location.hostname === '127.0.0.1')) {
      navigator.serviceWorker.register('/sw.js').catch(() => {});
    }

    applyUiScale(state.uiScale);
    applyTheme(state.theme, true);
    applyWallpaperBrightness();
    applyClockSettings();
    setLayoutMode('home', true);
    expandMasterRail(true); // Briefly show left master rail, then smoothly shrink into Bottom-Left Orb!
    applyMirrorCanvasTransform();
    setupSplitResizer();
    setupMirrorReverseTouch();
    setupSecondarySlotsInteraction();
    setupVideoEvents();
    bindEvents();
    updateTouchControlUi();
    updateBgVirtualDisplayUi();
    renderSavedDlnaLists();
    syncConfigPills();

    updateClockHud();
    setInterval(updateClockHud, 1000);
    setInterval(applyWallpaperBrightness, 30000);
    initAmbientLightSensor();
    resizeWallpaperCanvas();

    requestAnimationFrame(drawWallpaperLoop);
    updateMirrorWidth();

    await refreshOfflineWallpapers();
    if (state.wallpaperMediaId) {
      const savedWp = getMergedCustomWallpapers().find((w) => w.id === state.wallpaperMediaId);
      if (savedWp) await applyMediaWallpaper(savedWp, { autoCache: false });
      else enterWallpaperMode(state.wallpaperId);
    } else {
      enterWallpaperMode(state.wallpaperId);
    }

    const authed = await ensureAuthenticated();
    if (authed) {
      onAuthenticatedReady();
    }
    initAutoFullscreen();
  }

  document.addEventListener('DOMContentLoaded', init);
})();
