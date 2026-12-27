import socket from '@ohos.net.socket';
import common from '@ohos.app.ability.common';
import util from '@ohos.util';
import fs from '@ohos.file.fs';
import cryptoFramework from '@ohos.security.cryptoFramework';
import { Crypto } from '../security/Crypto';
import { CertGen, GenCert } from './CertGen';

/**
 * 服务端 TLS（对应安卓 Tls.java）：12569 端口。
 *
 * 证书不再是 rawfile 里那张「所有安装包共用、私钥随包分发」的固定证书——
 * 那样谁解包拿到私钥都能冒充服务端，客户端 pinning 形同虚设。
 * 现在首次启动在本机生成唯一证书，私钥落应用私有目录；rawfile 只作兜底。
 */
export class Tls {
  static readonly PORT: number = 12569;

  private static keyPem: string = '';
  private static certPem: string = '';
  private static certDer: Uint8Array = new Uint8Array(0);
  private static spkiDer: Uint8Array = new Uint8Array(0);
  private static fp: string = '';
  private static spkiFp: string = '';

  static async init(ctx: common.UIAbilityContext): Promise<void> {
    Tls.fp = '';
    Tls.spkiFp = '';

    const dir: string = ctx.filesDir + '/tls';
    const crt: string = dir + '/srv.crt';
    const key: string = dir + '/srv.key';
    const spki: string = dir + '/srv.spki';

    // 1) 私有目录里已经有本机证书
    try {
      if (fs.accessSync(crt) && fs.accessSync(key) && fs.accessSync(spki)) {
        const cp: string = Tls.readText(crt);
        const kp: string = Tls.readText(key);
        if (cp.length > 0 && kp.length > 0) {
          Tls.certPem = cp;
          Tls.keyPem = kp;
          Tls.certDer = Tls.derFromPem(cp);
          Tls.spkiDer = Tls.readBytes(spki);
          if (Tls.certDer.length > 0 && Tls.spkiDer.length > 0) {
            return;
          }
        }
      }
    } catch (e) {
      // 落到下面重新生成
    }

    // 2) 生成该设备唯一的证书
    try {
      const g: GenCert = await CertGen.make('CamStream Harmony Server');
      try {
        if (!fs.accessSync(dir)) {
          fs.mkdirSync(dir);
        }
      } catch (e) {
        fs.mkdirSync(dir, true);
      }
      Tls.writeText(crt, g.certPem);
      Tls.writeText(key, g.keyPem);
      Tls.writeBytes(spki, g.spkiDer);
      Tls.certPem = g.certPem;
      Tls.keyPem = g.keyPem;
      Tls.certDer = g.certDer;
      Tls.spkiDer = g.spkiDer;
      return;
    } catch (e) {
      // 生成失败，回退 rawfile
    }

    // 3) 兜底：打包进 rawfile 的老证书
    try {
      const k: Uint8Array = ctx.resourceManager.getRawFileContentSync('server.key');
      Tls.keyPem = util.TextDecoder.create('utf-8').decodeToString(k);
      const c: Uint8Array = ctx.resourceManager.getRawFileContentSync('server.crt');
      Tls.certPem = util.TextDecoder.create('utf-8').decodeToString(c);
      Tls.certDer = Tls.derFromPem(Tls.certPem);
      Tls.spkiDer = new Uint8Array(0);
    } catch (e) {
      Tls.keyPem = '';
      Tls.certPem = '';
      Tls.certDer = new Uint8Array(0);
      Tls.spkiDer = new Uint8Array(0);
    }
  }

  static available(): boolean {
    return Tls.certPem.length > 0 && Tls.keyPem.length > 0;
  }

  /** 整证书 SHA-256（小写无冒号），与安卓 server.sha256 同口径 */
  static async fingerprint(): Promise<string> {
    if (Tls.fp.length > 0) {
      return Tls.fp;
    }
    if (Tls.certDer.length === 0) {
      Tls.certDer = Tls.derFromPem(Tls.certPem);
    }
    if (Tls.certDer.length === 0) {
      return '';
    }
    Tls.fp = await Crypto.sha256Bytes(Tls.certDer);
    return Tls.fp;
  }

  /** 公钥指纹（SPKI DER 的 SHA-256，base64）——curl --pinnedpubkey 认这个 */
  static async spkiBase64(): Promise<string> {
    if (Tls.spkiFp.length > 0) {
      return Tls.spkiFp;
    }
    if (Tls.spkiDer.length === 0) {
      return '';
    }
    const md: cryptoFramework.Md = cryptoFramework.createMd('SHA256');
    const input: cryptoFramework.DataBlob = { data: Tls.spkiDer };
    await md.update(input);
    const out: cryptoFramework.DataBlob = await md.digest();
    const h: util.Base64Helper = new util.Base64Helper();
    Tls.spkiFp = h.encodeToStringSync(out.data);
    return Tls.spkiFp;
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

  /* ------------------------------------------------------------ PEM/DER */

  private static derFromPem(p: string): Uint8Array {
    let b64: string = '';
    for (let i = 0; i < p.length; i++) {
      const ch: string = p.charAt(i);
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
      return Crypto.b64decode(b64);
    } catch (e) {
      return new Uint8Array(0);
    }
  }

  /* --------------------------------------------------------------- 文件 */

  private static readBytes(p: string): Uint8Array {
    const st: fs.Stat = fs.statSync(p);
    const buf: ArrayBuffer = new ArrayBuffer(st.size);
    const f: fs.File = fs.openSync(p, fs.OpenMode.READ_ONLY);
    try {
      fs.readSync(f.fd, buf);
    } finally {
      fs.closeSync(f);
    }
    return new Uint8Array(buf);
  }

  private static readText(p: string): string {
    return util.TextDecoder.create('utf-8').decodeToString(Tls.readBytes(p));
  }

  private static writeBytes(p: string, b: Uint8Array): void {
    const f: fs.File = fs.openSync(p, fs.OpenMode.READ_WRITE | fs.OpenMode.CREATE | fs.OpenMode.TRUNC);
    try {
      fs.writeSync(f.fd, b.buffer as ArrayBuffer);
    } finally {
      fs.closeSync(f);
    }
  }

  private static writeText(p: string, s: string): void {
    const f: fs.File = fs.openSync(p, fs.OpenMode.READ_WRITE | fs.OpenMode.CREATE | fs.OpenMode.TRUNC);
    try {
      fs.writeSync(f.fd, s);
    } finally {
      fs.closeSync(f);
    }
  }
}
