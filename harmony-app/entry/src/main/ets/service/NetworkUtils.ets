import { connection } from '@kit.NetworkKit';
import { wifiManager } from '@kit.ConnectivityKit';
import { LanAddress } from '../model/CastModels';

function intToIpv4(ipInt: number): string {
  const b0 = ipInt & 0xff;
  const b1 = (ipInt >>> 8) & 0xff;
  const b2 = (ipInt >>> 16) & 0xff;
  const b3 = (ipInt >>> 24) & 0xff;
  return `${b0}.${b1}.${b2}.${b3}`;
}

function isPrivateLanIpv4(ip: string): boolean {
  if (!ip || ip === '0.0.0.0' || ip.startsWith('127.')) {
    return false;
  }
  return ip.startsWith('192.168.') || ip.startsWith('10.') ||
    /^172\.(1[6-9]|2\d|3[0-1])\./.test(ip);
}

export class NetworkUtils {
  static discoverLanAddresses(): Array<LanAddress> {
    const result: Array<LanAddress> = [];
    const seen = new Set<string>();

    const addUnique = (ip: string, iface: string): void => {
      if (!isPrivateLanIpv4(ip) || seen.has(ip)) return;
      seen.add(ip);
      const isHotspot = ip.startsWith('192.168.43.') ||
        ip.startsWith('192.168.137.') ||
        ip.startsWith('172.20.10.') ||
        iface.startsWith('ap') ||
        iface.startsWith('swlan');
      const label = isHotspot
        ? '手机热点（车机连手机推荐）'
        : 'Wi-Fi 局域网（手机连车机推荐）';
      result.push(new LanAddress(ip, iface, label, isHotspot ? 1 : 2, isHotspot));
    };

    // 1. Inspect HarmonyOS active network interfaces via @kit.NetworkKit
    try {
      const nets = connection.getAllNetsSync();
      for (let i = 0; i < nets.length; i++) {
        try {
          const props = connection.getConnectionPropertiesSync(nets[i]);
          const iface = props.interfaceName || 'wlan0';
          const addrs = props.linkAddresses || [];
          for (let j = 0; j < addrs.length; j++) {
            const addr = addrs[j].address;
            if (addr && addr.family === 1 && addr.address) {
              addUnique(addr.address, iface);
            }
          }
        } catch (_err) {}
      }
    } catch (_err) {}

    // 2. Fallback via @kit.ConnectivityKit wifiManager.getIpInfo()
    try {
      const info = wifiManager.getIpInfo();
      if (info && info.ipAddress && info.ipAddress !== 0) {
        const ip = intToIpv4(info.ipAddress);
        addUnique(ip, 'wlan0');
      }
    } catch (_err) {}

    result.sort((a: LanAddress, b: LanAddress) => a.priority - b.priority);
    return result;
  }

  static toJsonList(list: Array<LanAddress>): Array<Record<string, Object>> {
    const out: Array<Record<string, Object>> = [];
    for (let i = 0; i < list.length; i++) {
      out.push(list[i].toJsonObject());
    }
    return out;
  }
}
