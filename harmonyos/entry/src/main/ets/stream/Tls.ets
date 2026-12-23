import socket from '@ohos.net.socket';
import common from '@ohos.app.ability.common';
import util from '@ohos.util';
import { Crypto } from '../security/Crypto';

/**
 * 服务端 TLS（对应安卓 Tls.java）：12569 端口，用打包进 rawfile 的自签证书起 TLSSocketServer。
 * 客户端不"信任任何证书"，而是"只认这一张"——配对时把 SHA-256 指纹下发给它做 pinning。
 */
export class Tls {
  static readonly PORT: number = 12569;
  private static keyPem: string = '';
  private static certPem: string = '';
  private static fp: string = '';

  static init(ctx: common.UIAbilityContext): void {
    try {
      const k: Uint8Array = ctx.resourceManager.getRawFileContentSync('server.key');
      Tls.keyPem = util.TextDecoder.create('utf-8').decodeToString(k);
      const c: Uint8Array = ctx.resourceManager.getRawFileContentSync('server.crt');
      Tls.certPem = util.TextDecoder.create('utf-8').decodeToString(c);
      Tls.fp = '';
    } catch (e) {
      Tls.keyPem = '';
      Tls.certPem = '';
    }
  }

  static available(): boolean {
    return Tls.certPem.length > 0 && Tls.keyPem.length > 0;
  }

  /** PEM → DER → SHA-256（小写无冒号），与安卓 server.sha256 同口径 */
  static async fingerprint(): Promise<string> {
    if (Tls.fp.length > 0) {
      return Tls.fp;
    }
    if (!Tls.available()) {
      return '';
    }
    let b64: string = '';
    for (let i = 0; i < Tls.certPem.length; i++) {
      const ch: string = Tls.certPem.charAt(i);
      if (ch !== '-' && ch !== '\n' && ch !== '\r' && ch !== ' ' && ch !== '\t') {
        b64 += ch;
      }
    }
    const cut: number = b64.indexOf('CERTIFICATE');
    if (cut >= 0) {
      b64 = b64.substring(cut + 'CERTIFICATE'.length);
    }
    const end: number = b64.indexOf('END');
    if (end > 0) {
      b64 = b64.substring(0, end);
    }
    try {
      const der: Uint8Array = Crypto.b64decode(b64);
      Tls.fp = await Crypto.sha256Bytes(der);
    } catch (e) {
      Tls.fp = '';
    }
    return Tls.fp;
  }

  static async listen(): Promise<socket.TLSSocketServer | null> {
    if (!Tls.available()) {
      return null;
    }
    const srv: socket.TLSSocketServer = socket.constructTLSSocketServerInstance();
    const opts: socket.TLSConnectOptions = {
      address: { address: '0.0.0.0', port: Tls.PORT, family: 1 },
      secureOptions: {
        key: Tls.keyPem,
        cert: Tls.certPem,
        protocols: socket.Protocol.TLSv12
      }
    };
    await srv.listen(opts);
    return srv;
  }
}
