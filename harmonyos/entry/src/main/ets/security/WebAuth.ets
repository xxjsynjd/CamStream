import { Crypto } from './Crypto';

/** 网页端登录令牌（对应安卓 WebAuth.java）：配对码换 token，8 小时过期 */
export class WebAuth {
  private static readonly TTL_MS: number = 28800000;
  private static token: string = '';
  private static issuedAt: number = 0;

  static issue(): string {
    WebAuth.token = Crypto.hex(Crypto.rand(24));
    WebAuth.issuedAt = Date.now();
    return WebAuth.token;
  }

  static check(given: string): boolean {
    if (given === null || given === undefined || WebAuth.token.length === 0) {
      return false;
    }
    if (Date.now() - WebAuth.issuedAt > WebAuth.TTL_MS) {
      WebAuth.token = '';
      return false;
    }
    return Crypto.constantEq(given, WebAuth.token);
  }

  static revoke(): void {
    WebAuth.token = '';
  }
}
