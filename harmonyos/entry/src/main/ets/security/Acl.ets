import preferences from '@ohos.data.preferences';
import common from '@ohos.app.ability.common';
import { AppId } from './AppId';

/** 客户端授权表（对应安卓 Acl.java）：按 IP + UA + APP 记录 允许 / 仅本次 / 拉黑 */
export class Acl {
  static readonly UNKNOWN: number = 0;
  static readonly ALLOW: number = 1;
  static readonly DENY: number = 2;
  static readonly ONCE: number = 3;

  private static sp: preferences.Preferences | null = null;
  private static session: Map<string, number> = new Map();

  static async init(ctx: common.UIAbilityContext): Promise<void> {
    if (Acl.sp === null) {
      Acl.sp = await preferences.getPreferences(ctx, 'acl');
    }
  }

  static tag(ua: string): string {
    if (ua === null || ua === undefined || ua.trim().length === 0) {
      return 'unknown';
    }
    const s: string = ua.trim();
    return s.length > 48 ? s.substring(0, 48) : s;
  }

  static key(ip: string, ua: string, app: string): string {
    const base: string = (ip === null || ip === undefined ? '?' : ip) + '|' + Acl.tag(ua);
    const a: string = AppId.tag(app);
    return AppId.anonymous(app) ? base : base + '|' + a;
  }

  static lookup(ip: string, ua: string, app: string): number {
    const k: string = Acl.key(ip, ua, app);
    const s: number | undefined = Acl.session.get(k);
    if (s !== undefined) {
      return s;
    }
    if (Acl.sp === null) {
      return Acl.UNKNOWN;
    }
    const v = Acl.sp.getSync(k, Acl.UNKNOWN);
    return typeof v === 'number' ? v : Acl.UNKNOWN;
  }

  static set(k: string, v: number): void {
    if (v === Acl.ONCE) {
      Acl.session.set(k, Acl.ONCE);
      if (Acl.sp !== null) {
        Acl.sp.deleteSync(k);
        Acl.sp.flush();
      }
      return;
    }
    Acl.session.delete(k);
    if (Acl.sp === null) {
      return;
    }
    if (v === Acl.UNKNOWN) {
      Acl.sp.deleteSync(k);
    } else {
      Acl.sp.putSync(k, v);
    }
    Acl.sp.flush();
  }

  static stateName(v: number): string {
    if (v === Acl.ALLOW) {
      return 'allow';
    }
    if (v === Acl.DENY) {
      return 'deny';
    }
    if (v === Acl.ONCE) {
      return 'once';
    }
    return 'unknown';
  }
}
