import { common, wantAgent, WantAgent } from '@kit.AbilityKit';
import { backgroundTaskManager } from '@kit.BackgroundTasksKit';
import { hilog } from '@kit.PerformanceAnalysisKit';

const TAG = 'CarLiveKeepAlive';

/**
 * HarmonyOS NEXT Continuous Task (DATA_TRANSFER) manager.
 * Keeps LAN HTTP/WebSocket server, DLNA receiver, and screen mirroring active when the app moves to background.
 */
export class BackgroundKeepAlive {
  private active: boolean = false;

  isActive(): boolean {
    return this.active;
  }

  async start(context: common.UIAbilityContext): Promise<boolean> {
    if (this.active) {
      return true;
    }
    try {
      const wantAgentInfo: wantAgent.WantAgentInfo = {
        wants: [
          {
            bundleName: context.abilityInfo.bundleName,
            abilityName: context.abilityInfo.name
          }
        ],
        actionType: wantAgent.OperationType.START_ABILITY,
        requestCode: 1001,
        wantAgentFlags: [wantAgent.WantAgentFlags.UPDATE_PRESENT_FLAG]
      };
      const agent: WantAgent = await wantAgent.getWantAgent(wantAgentInfo);
      await backgroundTaskManager.startBackgroundRunning(
        context,
        backgroundTaskManager.BackgroundMode.DATA_TRANSFER,
        agent
      );
      this.active = true;
      hilog.info(0x3200, TAG, 'Started HarmonyOS DATA_TRANSFER continuous task.');
      return true;
    } catch (err) {
      hilog.error(0x3200, TAG, `Failed to start continuous task: ${JSON.stringify(err)}`);
      this.active = false;
      return false;
    }
  }

  async stop(context: common.UIAbilityContext): Promise<void> {
    if (!this.active) {
      return;
    }
    try {
      await backgroundTaskManager.stopBackgroundRunning(context);
    } catch (_err) {}
    this.active = false;
  }
}
