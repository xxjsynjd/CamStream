import { Crypto } from './Crypto';
import { PairStore } from './PairStore';

/**
 * 请求签名校验（对应安卓 SigCheck.java）：
 * X-App-Sig: ts=<unix秒>;nonce=<hex>;sig=<hex>
 * 签名内容 = app + "\n" + path(含 query) + "\n" + ts + "\n" + nonce
 * 时间窗 30 秒、nonce 10 分钟内不许重放、常量时间比较。
 */
export class SigCheck {
  static readonly OK: number = 0;
  static readonly NO_PAIR: number = -1;
  static readonly BAD_TS: number = -2;
  static readonly REPLAY: number = -3;
  static readonly BAD_SIG: number = -4;
  static readonly BAD_FORMAT: number = -5;

  private static readonly WINDOW_S: number = 30;
  private static readonly NONCE_MAX: number = 1024;
  private static seen: Map<string, number> = new Map();

  static reason(c: number): string {
    if (c === SigCheck.OK) {
      return 'ok';
    }
    if (c === SigCheck.NO_PAIR) {
      return 'app not paired';
    }
    if (c === SigCheck.BAD_TS) {
      return 'timestamp out of window';
    }
    if (c === SigCheck.REPLAY) {
      return 'nonce replayed';
    }
    if (c === SigCheck.BAD_SIG) {
      return 'signature mismatch';
    }
    return 'malformed X-App-Sig';
  }

  static async verify(app: string, path: string, header: string): Promise<number> {
    const key: Uint8Array | null = await PairStore.find(app);
    if (key === null) {
      return SigCheck.NO_PAIR;
    }
    if (header === null || header === undefined || header.length === 0) {
      return SigCheck.BAD_FORMAT;
    }

    let ts: string = '';
    let nonce: string = '';
    let sig: string = '';
    for (const part of header.split(';')) {
      const p: string = part.trim();
      const eq: number = p.indexOf('=');
      if (eq <= 0) {
        continue;
      }
      const k: string = p.substring(0, eq).trim().toLowerCase();
      const v: string = p.substring(eq + 1).trim();
      if (k === 'ts') {
        ts = v;
      } else if (k === 'nonce') {
        nonce = v;
      } else if (k === 'sig') {
        sig = v;
      }
    }
    if (ts.length === 0 || nonce.length === 0 || sig.length === 0) {
      return SigCheck.BAD_FORMAT;
    }

    const t: number = Number.parseInt(ts, 10);
    if (Number.isNaN(t)) {
      return SigCheck.BAD_FORMAT;
    }
    const now: number = Math.floor(Date.now() / 1000);
    if (Math.abs(now - t) > SigCheck.WINDOW_S) {
      return SigCheck.BAD_TS;
    }
    if (nonce.length < 8 || nonce.length > 64) {
      return SigCheck.BAD_FORMAT;
    }

    const old: number | undefined = SigCheck.seen.get(nonce);
    if (old !== undefined && Math.abs(now - old) <= 600) {
      return SigCheck.REPLAY;
    }
    SigCheck.seen.set(nonce, now);
    if (SigCheck.seen.size > SigCheck.NONCE_MAX) {
      const first: string | undefined = SigCheck.seen.keys().next().value;
      if (first !== undefined) {
        SigCheck.seen.delete(first);
      }
    }

    const msg: string = app + '\n' + path + '\n' + ts + '\n' + nonce;
    const want: string = await Crypto.hmacHex(key, msg);
    return Crypto.constantEq(want, sig.toLowerCase()) ? SigCheck.OK : SigCheck.BAD_SIG;
  }
}
