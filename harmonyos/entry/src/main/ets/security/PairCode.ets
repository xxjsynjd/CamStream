import { Crypto } from './Crypto';

/** 一次性配对码（对应安卓 CamPair）：6 位数字，10 分钟有效，用掉即作废 */
export class PairCode {
  private static readonly TTL_MS: number = 600000;
  private static code: string = '';
  private static at: number = 0;

  static issue(): string {
    const b: Uint8Array = Crypto.rand(3);
    let n: number = ((b[0] << 16) | (b[1] << 8) | b[2]) % 1000000;
    let s: string = n.toString();
    while (s.length < 6) {
      s = '0' + s;
    }
    PairCode.code = s;
    PairCode.at = Date.now();
    return s;
  }

  static current(): string {
    if (PairCode.code.length === 0 || Date.now() - PairCode.at > PairCode.TTL_MS) {
      return '';
    }
    return PairCode.code;
  }

  static verify(given: string): boolean {
    const c: string = PairCode.current();
    if (c.length === 0 || given === null || given === undefined) {
      return false;
    }
    if (!Crypto.constantEq(c, given.trim())) {
      return false;
    }
    PairCode.code = '';
    PairCode.at = 0;
    return true;
  }
}
