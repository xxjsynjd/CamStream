/** 对应安卓 AppId.java：客户端自报身份 X-App-Id: pkg/fp[:显示名] */
export class AppId {
  static readonly ANON: string = 'anon';

  static normalize(v: string): string {
    if (v === null || v === undefined) {
      return '';
    }
    let s: string = v.trim();
    if (s.length === 0) {
      return '';
    }
    s = s.split('|').join('/');
    if (s.length > 96) {
      s = s.substring(0, 96);
    }
    return s;
  }

  static tag(v: string): string {
    const s: string = AppId.normalize(v);
    return s.length === 0 ? AppId.ANON : s;
  }

  static anonymous(v: string): boolean {
    return AppId.tag(v) === AppId.ANON;
  }
}
