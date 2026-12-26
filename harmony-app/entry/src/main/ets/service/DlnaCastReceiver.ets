import { socket } from '@kit.NetworkKit';
import { util } from '@kit.ArkTS';
import { CastPreferences } from './CastPreferences';
import { NetworkUtils } from './NetworkUtils';
import { DlnaStatusSnapshot } from '../model/CastModels';

const SSDP_ADDR = '239.255.255.250';
const SSDP_PORT = 1900;
const AVT_NS = 'urn:schemas-upnp-org:service:AVTransport:1';
const RC_NS = 'urn:schemas-upnp-org:service:RenderingControl:1';
const CM_NS = 'urn:schemas-upnp-org:service:ConnectionManager:1';

export type DlnaPlayCallback = (sessionId: number, title: string, rawUri: string, isHls: boolean) => void;
export type DlnaControlCallback = (action: string, positionSec: number, volume: number, muted: boolean) => void;

/**
 * Pure-ArkTS standard UPnP / DLNA MediaRenderer (DMR) receiver for HarmonyOS NEXT.
 * Allows Bilibili, Tencent Video, iQIYI, Youku, Douyin, etc. on this HarmonyOS phone or any LAN phone
 * to push video streams directly to the car browser (direct-first so playback survives phone disconnect).
 */
export class DlnaCastReceiver {
  private prefs: CastPreferences;
  private onPlayRequested: DlnaPlayCallback;
  private onControlCommand: DlnaControlCallback;
  private onStateChanged: () => void;

  private deviceUuid: string = '';
  private httpPort: number = 8080;
  private running: boolean = false;
  private sessionSeq: number = 0;

  private transportState: string = 'NO_MEDIA_PRESENT';
  private currentUri: string = '';
  private nextUri: string = '';
  private currentMetaData: string = '';
  private currentTitle: string = '';
  private positionSec: number = 0;
  private durationSec: number = 0;
  private volume: number = 85;
  private muted: boolean = false;
  private activeSessionId: number = 0;
  private activeControllerIp: string = '';
  private lastAutoPlayUri: string = '';
  private lastAutoPlayAtMs: number = 0;

  private allowedSegments: Map<string, string> = new Map<string, string>();
  private multicastSock: socket.MulticastSocket | null = null;
  private announceTimer: number = -1;
  private decoder: util.TextDecoder = util.TextDecoder.create('utf-8');

  constructor(
    prefs: CastPreferences,
    onPlayRequested: DlnaPlayCallback,
    onControlCommand: DlnaControlCallback,
    onStateChanged: () => void
  ) {
    this.prefs = prefs;
    this.onPlayRequested = onPlayRequested;
    this.onControlCommand = onControlCommand;
    this.onStateChanged = onStateChanged;
  }

  isRunning(): boolean {
    return this.running;
  }

  getStatusSnapshot(): DlnaStatusSnapshot {
    return new DlnaStatusSnapshot(
      this.running,
      this.prefs.getDlnaDeviceName(),
      this.transportState,
      this.currentTitle,
      this.currentUri,
      this.positionSec,
      this.durationSec,
      this.volume,
      this.muted,
      this.activeSessionId
    );
  }

  getActiveSessionUri(sessionId: number): string {
    if (sessionId <= 0 || sessionId !== this.activeSessionId) return '';
    return this.currentUri;
  }

  registerAllowedSegment(token: string, url: string): void {
    if (this.allowedSegments.size > 4000) {
      this.allowedSegments.clear();
    }
    this.allowedSegments.set(token, url);
  }

  resolveAllowedSegment(token: string): string {
    return this.allowedSegments.get(token) ?? '';
  }

  async start(port: number): Promise<boolean> {
    this.httpPort = port;
    if (this.deviceUuid.length === 0) {
      this.deviceUuid = this.prefs.getOrCreateDlnaUuid();
    }
    if (this.running) {
      this.sendNotifyAll('ssdp:alive');
      return true;
    }

    try {
      const sock = socket.constructMulticastSocketInstance();
      this.multicastSock = sock;
      await sock.bind({ address: '0.0.0.0', port: SSDP_PORT, family: 1 });
      await sock.addMembership({ address: SSDP_ADDR, port: SSDP_PORT, family: 1 });

      sock.on('message', (info: socket.SocketMessageInfo) => {
        try {
          const text = this.decoder.decodeToString(new Uint8Array(info.message));
          if (text.toUpperCase().startsWith('M-SEARCH')) {
            this.handleMSearch(text, info.remoteInfo.address, info.remoteInfo.port);
          }
        } catch (_err) {}
      });

      this.running = true;
      this.sendNotifyAll('ssdp:alive');
      this.announceTimer = setInterval(() => {
        if (this.running) {
          this.sendNotifyAll('ssdp:alive');
        }
      }, 7500);
      this.onStateChanged();
      return true;
    } catch (_err) {
      this.running = false;
      this.onStateChanged();
      return false;
    }
  }

  stop(): void {
    if (!this.running) return;
    this.running = false;
    if (this.announceTimer !== -1) {
      clearInterval(this.announceTimer);
      this.announceTimer = -1;
    }
    try {
      this.sendNotifyAll('ssdp:byebye');
    } catch (_err) {}
    try {
      this.multicastSock?.close();
    } catch (_err) {}
    this.multicastSock = null;
    this.onStateChanged();
  }

  updatePort(port: number): void {
    this.httpPort = port;
    if (this.running) {
      this.sendNotifyAll('ssdp:alive');
    }
  }

  updatePlaybackFromBrowser(stateStr: string, posSec: number, durSec: number, vol: number, isMuted: boolean): void {
    if (stateStr.length > 0) {
      const upper = stateStr.toUpperCase();
      if (upper === 'PLAYING' || upper === 'PAUSED_PLAYBACK' || upper === 'STOPPED' || upper === 'TRANSITIONING') {
        this.transportState = upper;
      } else if (upper === 'PAUSED') {
        this.transportState = 'PAUSED_PLAYBACK';
      }
    }
    if (posSec >= 0) this.positionSec = Math.floor(posSec);
    if (durSec >= 0) this.durationSec = Math.floor(durSec);
    if (vol >= 0) this.volume = Math.max(0, Math.min(100, Math.floor(vol)));
    this.muted = isMuted;
    this.onStateChanged();
  }

  private allTargets(): Array<string> {
    return [
      'upnp:rootdevice',
      `uuid:${this.deviceUuid}`,
      'urn:schemas-upnp-org:device:MediaRenderer:1',
      AVT_NS,
      RC_NS,
      CM_NS
    ];
  }

  private chooseBestIp(remoteIp: string): string {
    const lans = NetworkUtils.discoverLanAddresses();
    if (remoteIp.length > 0 && remoteIp !== '127.0.0.1') {
      const dotIdx = remoteIp.lastIndexOf('.');
      const prefix = dotIdx > 0 ? remoteIp.substring(0, dotIdx + 1) : '';
      if (prefix.length > 0) {
        for (let i = 0; i < lans.length; i++) {
          if (lans[i].ip.startsWith(prefix)) return lans[i].ip;
        }
      }
    }
    return lans.length > 0 ? lans[0].ip : '127.0.0.1';
  }

  private handleMSearch(raw: string, remoteAddress: string, remotePort: number): void {
    let st = '';
    const lines = raw.split(/\r?\n/);
    for (let i = 0; i < lines.length; i++) {
      const idx = lines[i].indexOf(':');
      if (idx > 0 && lines[i].substring(0, idx).trim().toUpperCase() === 'ST') {
        st = lines[i].substring(idx + 1).trim();
        break;
      }
    }
    if (st.length === 0) return;

    const all = this.allTargets();
    const matched: Array<string> = [];
    if (st.toLowerCase() === 'ssdp:all') {
      for (let i = 0; i < all.length; i++) matched.push(all[i]);
    } else {
      for (let i = 0; i < all.length; i++) {
        if (all[i].toLowerCase() === st.toLowerCase()) {
          matched.push(all[i]);
          break;
        }
      }
    }
    if (matched.length === 0) return;

    const ip = this.chooseBestIp(remoteAddress);
    const location = `http://${ip}:${this.httpPort}/dlna/description.xml`;
    try {
      const replySock = socket.constructUDPSocketInstance();
      replySock.bind({ address: '0.0.0.0', port: 0, family: 1 }).then(() => {
        for (let i = 0; i < matched.length; i++) {
          const target = matched[i];
          const usn = target === `uuid:${this.deviceUuid}` ? target : `uuid:${this.deviceUuid}::${target}`;
          const msg =
            'HTTP/1.1 200 OK\r\n' +
            'CACHE-CONTROL: max-age=1800\r\n' +
            'EXT:\r\n' +
            `LOCATION: ${location}\r\n` +
            'SERVER: HarmonyOS/5.0 UPnP/1.0 CarLiveCast/2.2\r\n' +
            `ST: ${target}\r\n` +
            `USN: ${usn}\r\n` +
            'BOOTID.UPNP.ORG: 1\r\n' +
            'CONFIGID.UPNP.ORG: 1\r\n\r\n';
          replySock.send({
            data: msg,
            address: { address: remoteAddress, port: remotePort, family: 1 }
          }).catch(() => {});
        }
        setTimeout(() => {
          try { replySock.close(); } catch (_e) {}
        }, 300);
      }).catch(() => {});
    } catch (_err) {}
  }

  private sendNotifyAll(nts: string): void {
    const sock = this.multicastSock;
    if (!sock) return;
    const ip = this.chooseBestIp('');
    const location = `http://${ip}:${this.httpPort}/dlna/description.xml`;
    const targets = this.allTargets();
    for (let i = 0; i < targets.length; i++) {
      const nt = targets[i];
      const usn = nt === `uuid:${this.deviceUuid}` ? nt : `uuid:${this.deviceUuid}::${nt}`;
      const payload =
        'NOTIFY * HTTP/1.1\r\n' +
        `HOST: ${SSDP_ADDR}:${SSDP_PORT}\r\n` +
        'CACHE-CONTROL: max-age=1800\r\n' +
        `LOCATION: ${location}\r\n` +
        `NT: ${nt}\r\n` +
        `NTS: ${nts}\r\n` +
        'SERVER: HarmonyOS/5.0 UPnP/1.0 CarLiveCast/2.2\r\n' +
        `USN: ${usn}\r\n` +
        'BOOTID.UPNP.ORG: 1\r\n' +
        'CONFIGID.UPNP.ORG: 1\r\n\r\n';
      sock.send({
        data: payload,
        address: { address: SSDP_ADDR, port: SSDP_PORT, family: 1 }
      }).catch(() => {});
    }
  }

  buildDeviceDescriptionXml(): string {
    const name = this.escapeXml(this.prefs.getDlnaDeviceName());
    return `<?xml version="1.0" encoding="UTF-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:dlna="urn:schemas-dlna-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>${name}</friendlyName>
    <manufacturer>CarLive Cast Open Source</manufacturer>
    <manufacturerURL>https://github.com/a294503168/carlive-cast</manufacturerURL>
    <modelDescription>CarLive Cast HarmonyOS NEXT LAN Car DLNA MediaRenderer</modelDescription>
    <modelName>CarLive Cast HarmonyOS</modelName>
    <modelNumber>2.2.2</modelNumber>
    <UDN>uuid:${this.deviceUuid}</UDN>
    <dlna:X_DLNADOC xmlns:dlna="urn:schemas-dlna-org:device-1-0">DMR-1.50</dlna:X_DLNADOC>
    <serviceList>
      <service>
        <serviceType>${AVT_NS}</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <SCPDURL>/dlna/scpd/avtransport.xml</SCPDURL>
        <controlURL>/dlna/control/avtransport</controlURL>
        <eventSubURL>/dlna/event/avtransport</eventSubURL>
      </service>
      <service>
        <serviceType>${RC_NS}</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <SCPDURL>/dlna/scpd/renderingcontrol.xml</SCPDURL>
        <controlURL>/dlna/control/renderingcontrol</controlURL>
        <eventSubURL>/dlna/event/renderingcontrol</eventSubURL>
      </service>
      <service>
        <serviceType>${CM_NS}</serviceType>
        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>
        <SCPDURL>/dlna/scpd/connectionmanager.xml</SCPDURL>
        <controlURL>/dlna/control/connectionmanager</controlURL>
        <eventSubURL>/dlna/event/connectionmanager</eventSubURL>
      </service>
    </serviceList>
  </device>
</root>`;
  }

  buildAvTransportScpdXml(): string {
    return `<?xml version="1.0" encoding="UTF-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>SetAVTransportURI</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentURI</name><direction>in</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
      <argument><name>CurrentURIMetaData</name><direction>in</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Play</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Speed</name><direction>in</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Pause</name><argumentList><argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument></argumentList></action>
    <action><name>Stop</name><argumentList><argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument></argumentList></action>
    <action><name>Seek</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Unit</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekMode</relatedStateVariable></argument>
      <argument><name>Target</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekTarget</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetTransportInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentTransportState</name><direction>out</direction><relatedStateVariable>TransportState</relatedStateVariable></argument>
      <argument><name>CurrentTransportStatus</name><direction>out</direction><relatedStateVariable>TransportStatus</relatedStateVariable></argument>
      <argument><name>CurrentSpeed</name><direction>out</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetPositionInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Track</name><direction>out</direction><relatedStateVariable>CurrentTrack</relatedStateVariable></argument>
      <argument><name>TrackDuration</name><direction>out</direction><relatedStateVariable>CurrentTrackDuration</relatedStateVariable></argument>
      <argument><name>TrackMetaData</name><direction>out</direction><relatedStateVariable>CurrentTrackMetaData</relatedStateVariable></argument>
      <argument><name>TrackURI</name><direction>out</direction><relatedStateVariable>CurrentTrackURI</relatedStateVariable></argument>
      <argument><name>RelTime</name><direction>out</direction><relatedStateVariable>RelativeTimePosition</relatedStateVariable></argument>
      <argument><name>AbsTime</name><direction>out</direction><relatedStateVariable>AbsoluteTimePosition</relatedStateVariable></argument>
      <argument><name>RelCount</name><direction>out</direction><relatedStateVariable>RelativeCounterPosition</relatedStateVariable></argument>
      <argument><name>AbsCount</name><direction>out</direction><relatedStateVariable>AbsoluteCounterPosition</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetMediaInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>NrTracks</name><direction>out</direction><relatedStateVariable>NumberOfTracks</relatedStateVariable></argument>
      <argument><name>MediaDuration</name><direction>out</direction><relatedStateVariable>CurrentMediaDuration</relatedStateVariable></argument>
      <argument><name>CurrentURI</name><direction>out</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
      <argument><name>CurrentURIMetaData</name><direction>out</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
      <argument><name>NextURI</name><direction>out</direction><relatedStateVariable>NextAVTransportURI</relatedStateVariable></argument>
      <argument><name>NextURIMetaData</name><direction>out</direction><relatedStateVariable>NextAVTransportURIMetaData</relatedStateVariable></argument>
      <argument><name>PlayMedium</name><direction>out</direction><relatedStateVariable>PlaybackStorageMedium</relatedStateVariable></argument>
      <argument><name>RecordMedium</name><direction>out</direction><relatedStateVariable>RecordStorageMedium</relatedStateVariable></argument>
      <argument><name>WriteStatus</name><direction>out</direction><relatedStateVariable>RecordMediumWriteStatus</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>LastChange</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportState</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportPlaySpeed</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURIMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NextAVTransportURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NextAVTransportURIMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NumberOfTracks</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrack</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackDuration</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentMediaDuration</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PlaybackStorageMedium</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RecordStorageMedium</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RecordMediumWriteStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekTarget</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>`;
  }

  buildRenderingControlScpdXml(): string {
    return `<?xml version="1.0" encoding="UTF-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetVolume</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>CurrentVolume</name><direction>out</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetVolume</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>DesiredVolume</name><direction>in</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetMute</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>CurrentMute</name><direction>out</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetMute</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>DesiredMute</name><direction>in</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>LastChange</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>Volume</name><dataType>ui2</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>Mute</name><dataType>boolean</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_Channel</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>`;
  }

  buildConnectionManagerScpdXml(): string {
    return `<?xml version="1.0" encoding="UTF-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetProtocolInfo</name><argumentList>
      <argument><name>Source</name><direction>out</direction><relatedStateVariable>SourceProtocolInfo</relatedStateVariable></argument>
      <argument><name>Sink</name><direction>out</direction><relatedStateVariable>SinkProtocolInfo</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetCurrentConnectionIDs</name><argumentList>
      <argument><name>ConnectionIDs</name><direction>out</direction><relatedStateVariable>CurrentConnectionIDs</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>SourceProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="yes"><name>SinkProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="yes"><name>CurrentConnectionIDs</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>`;
  }

  handleSoapAction(service: string, soapActionHeader: string, body: string, remoteIp: string): string {
    let action = '';
    const cleanHeader = soapActionHeader.trim().replace(/^"|"$/g, '');
    const hashIdx = cleanHeader.indexOf('#');
    if (hashIdx >= 0) {
      action = cleanHeader.substring(hashIdx + 1).trim();
    }
    if (action.length === 0) {
      const m = body.match(/<\s*(?:[a-zA-Z0-9_-]+:)?(SetAVTransportURI|SetNextAVTransportURI|Play|Pause|Stop|Seek|GetTransportInfo|GetPositionInfo|GetMediaInfo|GetCurrentTransportActions|GetDeviceCapabilities|GetTransportSettings|GetVolume|SetVolume|GetMute|SetMute|GetProtocolInfo|GetCurrentConnectionIDs|GetCurrentConnectionInfo)\b/);
      if (m && m.length > 1) action = m[1];
    }

    if (service === 'avtransport') return this.handleAvTransport(action, body, remoteIp);
    if (service === 'renderingcontrol') return this.handleRenderingControl(action, body);
    if (service === 'connectionmanager') return this.handleConnectionManager(action);
    return this.wrapSoap(AVT_NS, `${action}Response`, '');
  }

  private isOwner(remoteIp: string): boolean {
    if (this.activeControllerIp.length === 0 || remoteIp.length === 0) return true;
    return this.activeControllerIp === remoteIp;
  }

  private handleAvTransport(action: string, body: string, remoteIp: string): string {
    if (action === 'SetAVTransportURI') {
      const uri = this.unescapeXml(this.extractTag(body, 'CurrentURI'))
        .replace(/\r/g, '')
        .replace(/\n/g, '')
        .trim();
      const metaRaw = this.unescapeXml(this.extractTag(body, 'CurrentURIMetaData')).trim();
      const title = this.extractTitle(metaRaw) || this.deriveTitle(uri);
      if (uri.length > 0) {
        this.allowedSegments.clear();
        this.activeControllerIp = remoteIp;
        this.currentUri = uri;
        this.currentMetaData = metaRaw;
        this.currentTitle = title;
        this.positionSec = 0;
        this.durationSec = 0;
        this.transportState = 'TRANSITIONING';
        this.sessionSeq += 1;
        this.activeSessionId = this.sessionSeq;
        this.lastAutoPlayUri = uri;
        this.lastAutoPlayAtMs = Date.now();
        const isHls = uri.toLowerCase().includes('.m3u8') || metaRaw.toLowerCase().includes('mpegurl');
        this.onPlayRequested(this.activeSessionId, title, uri, isHls);
        this.onStateChanged();
      }
      return this.wrapSoap(AVT_NS, 'SetAVTransportURIResponse', '');
    }
    if (action === 'SetNextAVTransportURI') {
      this.nextUri = this.unescapeXml(this.extractTag(body, 'NextURI')).trim();
      return this.wrapSoap(AVT_NS, 'SetNextAVTransportURIResponse', '');
    }
    if (action === 'Play') {
      if (this.isOwner(remoteIp)) {
        this.transportState = 'PLAYING';
        const justStarted = this.currentUri === this.lastAutoPlayUri && (Date.now() - this.lastAutoPlayAtMs) < 1200;
        if (!justStarted) this.onControlCommand('play', -1, -1, false);
        this.onStateChanged();
      }
      return this.wrapSoap(AVT_NS, 'PlayResponse', '');
    }
    if (action === 'Pause') {
      if (this.isOwner(remoteIp)) {
        this.transportState = 'PAUSED_PLAYBACK';
        this.onControlCommand('pause', -1, -1, false);
        this.onStateChanged();
      }
      return this.wrapSoap(AVT_NS, 'PauseResponse', '');
    }
    if (action === 'Stop') {
      if (this.isOwner(remoteIp)) {
        this.transportState = 'STOPPED';
        this.onControlCommand('stop', -1, -1, false);
        this.onStateChanged();
      }
      return this.wrapSoap(AVT_NS, 'StopResponse', '');
    }
    if (action === 'Seek') {
      if (this.isOwner(remoteIp)) {
        const sec = this.parseHms(this.extractTag(body, 'Target').trim());
        if (sec >= 0) {
          this.positionSec = sec;
          this.onControlCommand('seek', sec, -1, false);
          this.onStateChanged();
        }
      }
      return this.wrapSoap(AVT_NS, 'SeekResponse', '');
    }
    if (action === 'GetTransportInfo') {
      return this.wrapSoap(
        AVT_NS,
        'GetTransportInfoResponse',
        `<CurrentTransportState>${this.transportState}</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>`
      );
    }
    if (action === 'GetPositionInfo') {
      const rel = this.formatHms(this.positionSec);
      const dur = this.formatHms(this.durationSec);
      return this.wrapSoap(
        AVT_NS,
        'GetPositionInfoResponse',
        `<Track>1</Track><TrackDuration>${dur}</TrackDuration><TrackMetaData>${this.escapeXml(this.currentMetaData)}</TrackMetaData><TrackURI>${this.escapeXml(this.currentUri)}</TrackURI><RelTime>${rel}</RelTime><AbsTime>${rel}</AbsTime><RelCount>2147483647</RelCount><AbsCount>2147483647</AbsCount>`
      );
    }
    if (action === 'GetMediaInfo') {
      const dur = this.formatHms(this.durationSec);
      const tracks = this.currentUri.length > 0 ? 1 : 0;
      return this.wrapSoap(
        AVT_NS,
        'GetMediaInfoResponse',
        `<NrTracks>${tracks}</NrTracks><MediaDuration>${dur}</MediaDuration><CurrentURI>${this.escapeXml(this.currentUri)}</CurrentURI><CurrentURIMetaData>${this.escapeXml(this.currentMetaData)}</CurrentURIMetaData><NextURI>${this.escapeXml(this.nextUri)}</NextURI><NextURIMetaData></NextURIMetaData><PlayMedium>NETWORK</PlayMedium><RecordMedium>NOT_IMPLEMENTED</RecordMedium><WriteStatus>NOT_IMPLEMENTED</WriteStatus>`
      );
    }
    if (action === 'GetCurrentTransportActions') {
      return this.wrapSoap(AVT_NS, 'GetCurrentTransportActionsResponse', '<Actions>Play,Pause,Stop,Seek</Actions>');
    }
    if (action === 'GetDeviceCapabilities') {
      return this.wrapSoap(AVT_NS, 'GetDeviceCapabilitiesResponse', '<PlayMedia>NETWORK</PlayMedia><RecMedia>NOT_IMPLEMENTED</RecMedia><RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>');
    }
    if (action === 'GetTransportSettings') {
      return this.wrapSoap(AVT_NS, 'GetTransportSettingsResponse', '<PlayMode>NORMAL</PlayMode><RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>');
    }
    return this.wrapSoap(AVT_NS, `${action}Response`, '');
  }

  private handleRenderingControl(action: string, body: string): string {
    if (action === 'GetVolume') {
      return this.wrapSoap(RC_NS, 'GetVolumeResponse', `<CurrentVolume>${this.volume}</CurrentVolume>`);
    }
    if (action === 'SetVolume') {
      const desired = parseInt(this.extractTag(body, 'DesiredVolume').trim(), 10);
      if (!isNaN(desired)) {
        this.volume = Math.max(0, Math.min(100, desired));
        this.onControlCommand('volume', -1, this.volume, false);
        this.onStateChanged();
      }
      return this.wrapSoap(RC_NS, 'SetVolumeResponse', '');
    }
    if (action === 'GetMute') {
      return this.wrapSoap(RC_NS, 'GetMuteResponse', `<CurrentMute>${this.muted ? 1 : 0}</CurrentMute>`);
    }
    if (action === 'SetMute') {
      const v = this.extractTag(body, 'DesiredMute').trim().toLowerCase();
      this.muted = v === '1' || v === 'true';
      this.onControlCommand('mute', -1, -1, this.muted);
      this.onStateChanged();
      return this.wrapSoap(RC_NS, 'SetMuteResponse', '');
    }
    return this.wrapSoap(RC_NS, `${action}Response`, '');
  }

  private handleConnectionManager(action: string): string {
    if (action === 'GetProtocolInfo') {
      const sink = 'http-get:*:video/mp4:*,http-get:*:video/webm:*,http-get:*:video/mp2t:*,http-get:*:video/x-flv:*,http-get:*:application/vnd.apple.mpegurl:*,http-get:*:application/x-mpegURL:*,http-get:*:audio/mpeg:*,http-get:*:*:*';
      return this.wrapSoap(CM_NS, 'GetProtocolInfoResponse', `<Source></Source><Sink>${sink}</Sink>`);
    }
    if (action === 'GetCurrentConnectionIDs') {
      return this.wrapSoap(CM_NS, 'GetCurrentConnectionIDsResponse', '<ConnectionIDs>0</ConnectionIDs>');
    }
    return this.wrapSoap(CM_NS, `${action}Response`, '');
  }

  private wrapSoap(ns: string, tag: string, inner: string): string {
    return `<?xml version="1.0" encoding="UTF-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:${tag} xmlns:u="${ns}">${inner}</u:${tag}></s:Body></s:Envelope>`;
  }

  private extractTag(xml: string, tag: string): string {
    const re = new RegExp(`<\\s*(?:[a-zA-Z0-9_-]+:)?${tag}(?:\\s[^>]*)?>([\\s\\S]*?)</\\s*(?:[a-zA-Z0-9_-]+:)?${tag}\\s*>`, 'i');
    const m = xml.match(re);
    return (m && m.length > 1) ? m[1] : '';
  }

  private extractTitle(metaXml: string): string {
    if (metaXml.length === 0) return '';
    const first = this.extractTag(metaXml, 'title').trim();
    if (first.length > 0) return this.unescapeXml(first);
    return this.unescapeXml(this.extractTag(this.unescapeXml(metaXml), 'title').trim());
  }

  private deriveTitle(uri: string): string {
    const seg = uri.split('?')[0].split('/').pop() ?? '';
    return seg.length > 0 && seg.length <= 48 ? seg : '视频直推';
  }

  private escapeXml(s: string): string {
    return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&apos;');
  }

  private unescapeXml(s: string): string {
    return s.replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'");
  }

  private formatHms(totalSec: number): string {
    const s = Math.max(0, Math.floor(totalSec));
    const hh = String(Math.floor(s / 3600)).padStart(2, '0');
    const mm = String(Math.floor((s % 3600) / 60)).padStart(2, '0');
    const ss = String(s % 60).padStart(2, '0');
    return `${hh}:${mm}:${ss}`;
  }

  private parseHms(text: string): number {
    const clean = text.split('.')[0].trim();
    const parts = clean.split(':');
    if (parts.length === 3) {
      const h = parseInt(parts[0], 10);
      const m = parseInt(parts[1], 10);
      const s = parseInt(parts[2], 10);
      return (!isNaN(h) && !isNaN(m) && !isNaN(s)) ? Math.max(0, h * 3600 + m * 60 + s) : -1;
    }
    if (parts.length === 2) {
      const m = parseInt(parts[0], 10);
      const s = parseInt(parts[1], 10);
      return (!isNaN(m) && !isNaN(s)) ? Math.max(0, m * 60 + s) : -1;
    }
    const n = parseInt(clean, 10);
    return isNaN(n) ? -1 : Math.max(0, n);
  }
}
