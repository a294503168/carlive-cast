import { bundleManager, common, Want } from '@kit.AbilityKit';
import { CarLinkAppItem } from '../model/CastModels';

interface HarmonyAppSpec {
  id: string;
  name: string;
  subtitle: string;
  category: string;
  accentHex: string;
  iconText: string;
  bundleName: string;
  abilityName: string;
  uriScheme: string;
}

const HARMONY_CURATED_APPS: Array<HarmonyAppSpec> = [
  {
    id: 'hicar',
    name: '华为 HiCar 智行',
    subtitle: '鸿蒙原生智慧车载',
    category: 'carlink',
    accentHex: '#EF4444',
    iconText: 'HC',
    bundleName: 'com.huawei.hmos.hicar',
    abilityName: 'EntryAbility',
    uriScheme: 'hicar://'
  },
  {
    id: 'petalmaps',
    name: '花瓣地图',
    subtitle: '华为鸿蒙实景导航',
    category: 'nav',
    accentHex: '#2DD4BF',
    iconText: '瓣',
    bundleName: 'com.huawei.hmos.maps.app',
    abilityName: 'EntryAbility',
    uriScheme: 'petalmaps://'
  },
  {
    id: 'amap',
    name: '高德地图',
    subtitle: '鸿蒙原生车道导航',
    category: 'nav',
    accentHex: '#38BDF8',
    iconText: '高',
    bundleName: 'com.amap.hmapp',
    abilityName: 'EntryAbility',
    uriScheme: 'amapuri://'
  },
  {
    id: 'baidumap',
    name: '百度地图',
    subtitle: '实时路况导航',
    category: 'nav',
    accentHex: '#2563EB',
    iconText: '百',
    bundleName: 'com.baidu.hmmap',
    abilityName: 'EntryAbility',
    uriScheme: 'baidumap://'
  },
  {
    id: 'hwmusic',
    name: '华为音乐',
    subtitle: '空间音频车载曲库',
    category: 'media',
    accentHex: '#F97316',
    iconText: '乐',
    bundleName: 'com.huawei.hmsapp.music',
    abilityName: 'EntryAbility',
    uriScheme: 'hwmusic://'
  },
  {
    id: 'qqmusic',
    name: 'QQ 音乐',
    subtitle: '高品质车载曲库',
    category: 'media',
    accentHex: '#22C55E',
    iconText: 'Q',
    bundleName: 'com.tencent.hm.qqmusic',
    abilityName: 'EntryAbility',
    uriScheme: 'qqmusic://'
  },
  {
    id: 'netease',
    name: '网易云音乐',
    subtitle: '歌单与车载播客',
    category: 'media',
    accentHex: '#DC2626',
    iconText: '云',
    bundleName: 'com.netease.cloudmusic.hm',
    abilityName: 'EntryAbility',
    uriScheme: 'orpheus://'
  },
  {
    id: 'bilibili',
    name: '哔哩哔哩',
    subtitle: '视频与弹幕直推',
    category: 'media',
    accentHex: '#EC4899',
    iconText: 'B',
    bundleName: 'yylx.danmaku.bili',
    abilityName: 'EntryAbility',
    uriScheme: 'bilibili://'
  },
  {
    id: 'douyin',
    name: '抖音',
    subtitle: '短视频与直播',
    category: 'media',
    accentHex: '#94A3B8',
    iconText: '抖',
    bundleName: 'com.ss.hm.ugc.aweme',
    abilityName: 'EntryAbility',
    uriScheme: 'snssdk1128://'
  }
];

export class LaunchResult {
  ok: boolean;
  message: string;

  constructor(ok: boolean, message: string) {
    this.ok = ok;
    this.message = message;
  }
}

export class HarmonyCarLinkLauncher {
  static scanApps(): Array<CarLinkAppItem> {
    const out: Array<CarLinkAppItem> = [];
    for (let i = 0; i < HARMONY_CURATED_APPS.length; i++) {
      const spec = HARMONY_CURATED_APPS[i];
      let available = true;
      try {
        available = bundleManager.canOpenLink(spec.uriScheme);
      } catch (_err) {
        // Keep clickable if querySchemes is not explicitly declared for a given third-party URI
        available = true;
      }
      out.push(new CarLinkAppItem(
        spec.id,
        spec.name,
        spec.subtitle,
        spec.category,
        spec.accentHex,
        spec.iconText,
        spec.bundleName,
        spec.abilityName,
        spec.uriScheme,
        available
      ));
    }
    return out;
  }

  static scanAppsJson(): Array<Record<string, Object>> {
    const list = HarmonyCarLinkLauncher.scanApps();
    const out: Array<Record<string, Object>> = [];
    for (let i = 0; i < list.length; i++) {
      out.push(list[i].toJsonObject());
    }
    return out;
  }

  static async launchApp(context: common.UIAbilityContext | null, bundleOrId: string): Promise<LaunchResult> {
    if (!context) {
      return new LaunchResult(false, '当前上下文尚未就绪');
    }
    let spec: HarmonyAppSpec | null = null;
    for (let i = 0; i < HARMONY_CURATED_APPS.length; i++) {
      const item = HARMONY_CURATED_APPS[i];
      if (item.bundleName === bundleOrId || item.id === bundleOrId) {
        spec = item;
        break;
      }
    }
    const targetName = spec ? spec.name : bundleOrId;

    // 1. Try App Linking / URI Scheme via openLink (HarmonyOS NEXT recommended way)
    if (spec && spec.uriScheme.length > 0) {
      try {
        await context.openLink(spec.uriScheme, { appLinkingOnly: false });
        return new LaunchResult(true, `已打开 ${targetName}`);
      } catch (_err) {}
    }

    // 2. Fallback to explicit Want
    try {
      const want: Want = {
        bundleName: spec ? spec.bundleName : bundleOrId,
        abilityName: spec ? spec.abilityName : 'EntryAbility'
      };
      await context.startAbility(want);
      return new LaunchResult(true, `已打开 ${targetName}`);
    } catch (_err) {
      return new LaunchResult(false, `未能拉起 ${targetName}（请确认手机已安装对应鸿蒙原生版应用）`);
    }
  }
}
