import fs from '@ohos.file.fs';
import util from '@ohos.util';
import common from '@ohos.app.ability.common';

/**
 * CamManifest 权限清单（对应安卓 CamManifest.java）。
 * 差异：安卓把清单 AES/CTR 加密后写在 /sdcard；鸿蒙这里只落在应用私有沙箱
 * （其他应用读不到），不再叠加一层自加密——安全边界等价，少一份密钥管理。
 */
export class CamManifest {
  static readonly DEFAULT_XML: string =
    '<?xml version="1.0" encoding="utf-8"?>\n'
    + '<camstream-manifest version="2">\n'
    + '  <client id="camstream-client" />\n'
    + '  <permissions>\n'
    + '    <permission name="stream" />\n'
    + '    <permission name="snapshot" />\n'
    + '    <permission name="log" />\n'
    + '  </permissions>\n'
    + '</camstream-manifest>\n';

  private static file: string = '';
  private static cached: string = '';

  static init(ctx: common.UIAbilityContext): void {
    CamManifest.file = ctx.filesDir + '/cammanifest.xml';
    if (CamManifest.cached.length === 0) {
      CamManifest.cached = CamManifest.plain();
    }
  }

  static plain(): string {
    if (CamManifest.cached.length > 0) {
      return CamManifest.cached;
    }
    try {
      if (CamManifest.file.length > 0 && fs.accessSync(CamManifest.file)) {
        const st = fs.statSync(CamManifest.file);
        const buf: ArrayBuffer = new ArrayBuffer(st.size);
        const f = fs.openSync(CamManifest.file, fs.OpenMode.READ_ONLY);
        fs.readSync(f.fd, buf);
        fs.closeSync(f);
        const s: string = util.TextDecoder.create('utf-8').decodeToString(new Uint8Array(buf));
        if (s.indexOf('camstream-manifest') >= 0) {
          CamManifest.cached = s;
          return s;
        }
      }
    } catch (e) {
    }
    CamManifest.replace(CamManifest.DEFAULT_XML);
    return CamManifest.DEFAULT_XML;
  }

  static replace(xml: string): void {
    if (xml.indexOf('camstream-manifest') < 0) {
      return;
    }
    CamManifest.cached = xml;
    try {
      const f = fs.openSync(CamManifest.file, fs.OpenMode.READ_WRITE | fs.OpenMode.CREATE | fs.OpenMode.TRUNC);
      fs.writeSync(f.fd, xml);
      fs.closeSync(f);
    } catch (e) {
    }
  }

  /** payload 支持 XML 原文或 base64；perm 为空表示只要清单合法即可 */
  static declared(payload: string, perm: string): boolean {
    const xml: string = CamManifest.decode(payload);
    if (xml.length === 0) {
      return false;
    }
    if (xml.indexOf('camstream-manifest') < 0) {
      return false;
    }
    if (perm === null || perm === undefined || perm.length === 0) {
      return true;
    }
    return xml.indexOf('name="' + perm + '"') >= 0
      || xml.indexOf("name='" + perm + "'") >= 0
      || xml.indexOf('name="*"') >= 0
      || xml.indexOf("name='*'") >= 0;
  }

  private static decode(payload: string): string {
    if (payload === null || payload === undefined) {
      return '';
    }
    const raw: string = payload.trim();
    if (raw.length === 0) {
      return '';
    }
    if (raw.indexOf('<') >= 0) {
      return raw.substring(raw.indexOf('<'));
    }
    let s: string = CamManifest.tryB64(raw);
    if (s.length === 0) {
      s = CamManifest.tryB64(decodeURIComponent(raw));
    }
    if (s.length === 0) {
      s = CamManifest.tryB64(raw.split(' ').join('+'));
    }
    if (s.length === 0) {
      return '';
    }
    const lt: number = s.indexOf('<');
    return lt >= 0 ? s.substring(lt) : s;
  }

  private static tryB64(s: string): string {
    try {
      const buf: Uint8Array = new util.Base64Helper().decodeSync(s);
      return util.TextDecoder.create('utf-8').decodeToString(buf);
    } catch (e) {
      return '';
    }
  }
}
