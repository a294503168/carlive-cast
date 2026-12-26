import { AbilityConstant, UIAbility, Want } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { CastRuntime } from '../service/CastRuntime';

const TAG = 'CarLiveEntryAbility';

export default class EntryAbility extends UIAbility {
  onCreate(_want: Want, _launchParam: AbilityConstant.LaunchParam): void {
    hilog.info(0x3200, TAG, 'EntryAbility onCreate');
    CastRuntime.init(this.context).catch(() => {});
  }

  onWindowStageCreate(windowStage: window.WindowStage): void {
    windowStage.getMainWindow().then((win: window.Window) => {
      win.setWindowSystemBarProperties({
        statusBarColor: '#060B12',
        statusBarContentColor: '#F1F5F9',
        navigationBarColor: '#060B12',
        navigationBarContentColor: '#F1F5F9'
      }).catch(() => {});
    }).catch(() => {});

    windowStage.loadContent('pages/Index', (err) => {
      if (err.code) {
        hilog.error(0x3200, TAG, `Failed to load pages/Index: ${JSON.stringify(err)}`);
      }
    });
  }

  onDestroy(): void {
    CastRuntime.shutdown().catch(() => {});
  }
}
