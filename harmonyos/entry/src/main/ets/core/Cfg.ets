import preferences from '@ohos.data.preferences';
import common from '@ohos.app.ability.common';

/** 对应安卓 Config.java：全部可调参数的持久化（preferences 版） */
export class Cfg {
  private static inst: Cfg | null = null;
  private sp: preferences.Preferences | null = null;

  static async load(ctx: common.UIAbilityContext): Promise<Cfg> {
    if (Cfg.inst !== null) {
      return Cfg.inst;
    }
    const c: Cfg = new Cfg();
    c.sp = await preferences.getPreferences(ctx, 'camstream');
    Cfg.inst = c;
    return c;
  }

  static get(): Cfg {
    if (Cfg.inst === null) {
      Cfg.inst = new Cfg();
    }
    return Cfg.inst;
  }

  private num(k: string, d: number): number {
    if (this.sp === null) {
      return d;
    }
    const v = this.sp.getSync(k, d);
    return typeof v === 'number' ? v : d;
  }

  private str(k: string, d: string): string {
    if (this.sp === null) {
      return d;
    }
    const v = this.sp.getSync(k, d);
    return typeof v === 'string' ? v : d;
  }

  private put(k: string, v: string | number): void {
    if (this.sp === null) {
      return;
    }
    this.sp.putSync(k, v);
    this.sp.flush();
  }

  port(): number { return this.num('port', 12568); }
  setPort(p: number): void { this.put('port', p); }

  camera(): number { return this.num('camera', 0); }
  setCamera(i: number): void { this.put('camera', i); }

  dual(): boolean { return this.num('dual', 0) === 1; }
  setDual(on: boolean): void { this.put('dual', on ? 1 : 0); }

  preset(): string { return this.str('preset', '720p'); }
  quality(): number { return this.num('quality', 80); }
  maxFps(): number { return this.num('maxfps', 15); }
  devName(): string {
    const n: string = this.str('devname', '');
    return n.length === 0 ? 'CamStream 鸿蒙端' : n;
  }

  passHash(): string { return this.str('passhash', ''); }
  consoleHash(): string { return this.str('consolehash', ''); }

  static presetSize(p: string): Array<number> {
    if (p === '1080p') {
      return [1920, 1080];
    }
    if (p === '480p') {
      return [640, 480];
    }
    return [1280, 720];
  }
}
