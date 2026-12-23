import promptAction from '@ohos.promptAction';
import { Acl } from './Acl';

/**
 * 访问授权中枢（对应安卓 AuthPrompt.java）：
 * 新客户端第一次来取流时弹「允许使用摄像头吗」，25 秒不回按拒绝处理。
 * 鸿蒙端没有后台弹窗权限，弹不出来就一律拒绝（安全性优先）。
 */
export class AuthPrompt {
  private static readonly WAIT_MS: number = 25000;

  static async decide(ip: string, ua: string, app: string): Promise<number> {
    const st: number = Acl.lookup(ip, ua, app);
    if (st === Acl.ALLOW || st === Acl.ONCE) {
      return Acl.ALLOW;
    }
    if (st === Acl.DENY) {
      return Acl.DENY;
    }
    const k: string = Acl.key(ip, ua, app);
    const r: number = await AuthPrompt.ask(ip, ua, app);
    if (r === 1) {
      Acl.set(k, Acl.ALLOW);
      return Acl.ALLOW;
    }
    if (r === 2) {
      Acl.set(k, Acl.ONCE);
      return Acl.ALLOW;
    }
    Acl.set(k, Acl.DENY);
    return Acl.DENY;
  }

  private static ask(ip: string, ua: string, app: string): Promise<number> {
    const opts: promptAction.ShowDialogOptions = {
      title: '允许使用摄像头吗',
      message: '设备 ' + ip + ' · ' + Acl.tag(ua) + (app === undefined ? '' : ' · ' + app),
      buttons: [
        { text: '允许', color: '#4bbf8a' },
        { text: '仅本次', color: '#e0a458' },
        { text: '拒绝并拉黑', color: '#e0685f' }
      ]
    };
    return new Promise<number>((resolve: (v: number) => void) => {
      let done: boolean = false;
      const timer: number = setTimeout(() => {
        if (!done) {
          done = true;
          resolve(3);
        }
      }, AuthPrompt.WAIT_MS);
      promptAction.showDialog(opts).then((res: promptAction.ShowDialogSuccessResponse) => {
        if (!done) {
          done = true;
          clearTimeout(timer);
          resolve(res.index + 1);
        }
      }).catch(() => {
        if (!done) {
          done = true;
          clearTimeout(timer);
          resolve(3);
        }
      });
    });
  }
}
