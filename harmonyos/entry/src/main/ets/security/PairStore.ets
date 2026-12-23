import fs from '@ohos.file.fs';
import common from '@ohos.app.ability.common';
import { AppId } from './AppId';
import { Crypto } from './Crypto';

/**
 * 配对密钥库（对应安卓 PairStore.java）：一个 APP 一份 32 字节会话密钥，
 * 存放 <filesDir>/pairs/<sha256(app)前16hex>.key，靠密钥自证身份。
 */
export class PairStore {
  private static dir: string = '';

  static init(ctx: common.UIAbilityContext): void {
    PairStore.dir = ctx.filesDir + '/pairs';
    try {
      if (!fs.accessSync(PairStore.dir)) {
        fs.mkdirSync(PairStore.dir);
      }
    } catch (e) {
    }
  }

  private static async keyPath(app: string): Promise<string> {
    const h: string = await Crypto.sha256Hex(AppId.tag(app));
    return h.substring(0, 16) + '.key';
  }

  static async paired(app: string): Promise<boolean> {
    if (AppId.anonymous(app) || PairStore.dir.length === 0) {
      return false;
    }
    try {
      return fs.accessSync(PairStore.dir + '/' + await PairStore.keyPath(app));
    } catch (e) {
      return false;
    }
  }

  /** 生成并落盘，返回密钥（由调用方下发给客户端） */
  static async issue(app: string): Promise<Uint8Array> {
    const k: Uint8Array = Crypto.rand(32);
    const p: string = PairStore.dir + '/' + await PairStore.keyPath(app);
    const f = fs.openSync(p, fs.OpenMode.READ_WRITE | fs.OpenMode.CREATE | fs.OpenMode.TRUNC);
    fs.writeSync(f.fd, k.buffer as ArrayBuffer);
    fs.closeSync(f);
    return k;
  }

  static async find(app: string): Promise<Uint8Array | null> {
    if (PairStore.dir.length === 0) {
      return null;
    }
    try {
      const p: string = PairStore.dir + '/' + await PairStore.keyPath(app);
      if (!fs.accessSync(p)) {
        return null;
      }
      const st = fs.statSync(p);
      if (st.size !== 32) {
        return null;
      }
      const buf: ArrayBuffer = new ArrayBuffer(32);
      const f = fs.openSync(p, fs.OpenMode.READ_ONLY);
      fs.readSync(f.fd, buf);
      fs.closeSync(f);
      return new Uint8Array(buf);
    } catch (e) {
      return null;
    }
  }
}
