import cryptoFramework from '@ohos.security.cryptoFramework';
import util from '@ohos.util';

/**
 * 本机自签证书生成（对应安卓 CertGen.java）。
 *
 * 鸿蒙端原来和安卓犯过同一个错：证书打包在 rawfile 里，所有安装包共用一张、
 * 私钥随包分发，谁都能解包拿到私钥然后冒充服务端。改成首次启动本机生成，
 * 私钥只落应用私有目录。
 *
 * OpenHarmony 只提供「解析」X.509 的能力，没有「签发」的 API，所以这里自己
 * 组 DER：TBSCertificate + SHA256withRSA 签名 + 外层 Certificate。
 */

export interface GenCert {
  certDer: Uint8Array;
  spkiDer: Uint8Array;   // 公钥 SubjectPublicKeyInfo（curl --pinnedpubkey 认它的哈希）
  certPem: string;
  keyPem: string;
}

export class CertGen {
  private static readonly ORG: string = 'xxjsynjd CamStream';

  private static readonly OID_SHA256_RSA: Uint8Array =
    new Uint8Array([0x06, 0x09, 0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x0B]);
  private static readonly OID_CN: Uint8Array = new Uint8Array([0x06, 0x03, 0x55, 0x04, 0x03]);
  private static readonly OID_O: Uint8Array = new Uint8Array([0x06, 0x03, 0x55, 0x04, 0x0A]);
  private static readonly OID_SAN: Uint8Array = new Uint8Array([0x06, 0x03, 0x55, 0x1D, 0x11]);
  private static readonly OID_BC: Uint8Array = new Uint8Array([0x06, 0x03, 0x55, 0x1D, 0x13]);
  private static readonly OID_KU: Uint8Array = new Uint8Array([0x06, 0x03, 0x55, 0x1D, 0x0F]);

  static async make(cn: string): Promise<GenCert> {
    const gen: cryptoFramework.AsyKeyGenerator = cryptoFramework.createAsyKeyGenerator('RSA2048');
    const kp: cryptoFramework.KeyPair = await gen.generateKeyPair();

    const spkiDer: Uint8Array = CertGen.derOf(kp.pubKey.getEncoded().data);
    const keyEnc: Uint8Array = kp.priKey.getEncoded().data;
    const keyPem: string = CertGen.keyToPem(keyEnc);

    const tbs: Uint8Array = CertGen.tbs(cn, spkiDer);

    const signer: cryptoFramework.Signer = cryptoFramework.createSign('RSA2048|PKCS1|SHA256');
    await signer.init(kp.priKey);
    const input: cryptoFramework.DataBlob = { data: tbs };
    const sigBlob: cryptoFramework.DataBlob = await signer.sign(input);

    const certDer: Uint8Array = CertGen.seq([
      tbs,
      CertGen.seq([CertGen.OID_SHA256_RSA, CertGen.NULL()]),
      CertGen.tlv(0x03, CertGen.cat([new Uint8Array([0x00]), sigBlob.data]))
    ]);

    const out: GenCert = {
      certDer: certDer,
      spkiDer: spkiDer,
      certPem: CertGen.pem('CERTIFICATE', certDer),
      keyPem: keyPem
    };
    return out;
  }

  /** getEncoded() 个别版本给的是 PEM 字节，这里统一成 DER */
  private static derOf(b: Uint8Array): Uint8Array {
    if (b.length > 11 && b[0] === 0x2D) {   // '-'，说明是 PEM
      let s: string = '';
      for (let i = 0; i < b.length; i++) {
        s += String.fromCharCode(b[i]);
      }
      let b64: string = '';
      for (let i = 0; i < s.length; i++) {
        const ch: string = s.charAt(i);
        if (ch !== '-' && ch !== '\n' && ch !== '\r' && ch !== ' ' && ch !== '\t') {
          b64 += ch;
        }
      }
      const cut: number = b64.indexOf('KEY');
      if (cut >= 0) {
        b64 = b64.substring(cut + 3);
      }
      const end: number = b64.indexOf('END');
      if (end > 0) {
        b64 = b64.substring(0, end);
      }
      const h: util.Base64Helper = new util.Base64Helper();
      return h.decodeSync(b64);
    }
    return b;
  }

  private static keyToPem(enc: Uint8Array): string {
    if (enc.length > 11 && enc[0] === 0x2D) {
      let s: string = '';
      for (let i = 0; i < enc.length; i++) {
        s += String.fromCharCode(enc[i]);
      }
      return s;
    }
    return CertGen.pem('PRIVATE KEY', enc);   // PKCS#8
  }

  private static tbs(cn: string, spki: Uint8Array): Uint8Array {
    const alg: Uint8Array = CertGen.seq([CertGen.OID_SHA256_RSA, CertGen.NULL()]);
    const name: Uint8Array = CertGen.name(cn, CertGen.ORG);

    const now: number = Date.now();
    const nb: Uint8Array = CertGen.utc(new Date(now - 86400000));
    const na: Uint8Array = CertGen.utc(new Date(now + 3650 * 86400000));

    const exts: Uint8Array = CertGen.seq([
      CertGen.ext(CertGen.OID_BC, true, CertGen.seq([CertGen.tlv(0x01, new Uint8Array([0xFF]))])),
      CertGen.ext(CertGen.OID_KU, true, CertGen.tlv(0x03, new Uint8Array([0x05, 0xA0]))),
      CertGen.ext(CertGen.OID_SAN, false, CertGen.san())
    ]);

    return CertGen.seq([
      CertGen.tlv(0xA0, CertGen.integerSmall(2)),
      CertGen.integerSerial(),
      alg,
      name,
      CertGen.seq([nb, na]),
      name,
      spki,
      CertGen.tlv(0xA3, exts)
    ]);
  }

  /** 鸿蒙拿本机 IP 要过 connection/wifi 权限，这里只放固定名 + 回环；
   *  客户端走 pinning 不依赖 hostname，浏览器有警告属正常 */
  private static san(): Uint8Array {
    return CertGen.seq([
      CertGen.tlv(0x82, CertGen.ascii('localhost')),
      CertGen.tlv(0x82, CertGen.ascii('camstream.local')),
      CertGen.tlv(0x82, CertGen.ascii('camstream')),
      CertGen.tlv(0x87, new Uint8Array([127, 0, 0, 1]))
    ]);
  }

  private static name(cn: string, org: string): Uint8Array {
    return CertGen.seq([
      CertGen.set([CertGen.seq([CertGen.OID_CN, CertGen.tlv(0x0C, CertGen.utf8(cn))])]),
      CertGen.set([CertGen.seq([CertGen.OID_O, CertGen.tlv(0x0C, CertGen.utf8(org))])])
    ]);
  }

  private static ext(oid: Uint8Array, critical: boolean, value: Uint8Array): Uint8Array {
    if (critical) {
      return CertGen.seq([oid, CertGen.tlv(0x01, new Uint8Array([0xFF])), CertGen.tlv(0x04, value)]);
    }
    return CertGen.seq([oid, CertGen.tlv(0x04, value)]);
  }

  private static utc(d: Date): Uint8Array {
    const p2 = (n: number): string => (n < 10 ? '0' + n : '' + n);
    const s: string = p2(d.getUTCFullYear() % 100) + p2(d.getUTCMonth() + 1) + p2(d.getUTCDate())
      + p2(d.getUTCHours()) + p2(d.getUTCMinutes()) + p2(d.getUTCSeconds()) + 'Z';
    return CertGen.tlv(0x17, CertGen.ascii(s));
  }

  private static integerSmall(v: number): Uint8Array {
    return CertGen.tlv(0x02, new Uint8Array([v]));
  }

  private static integerSerial(): Uint8Array {
    const rnd: cryptoFramework.Random = cryptoFramework.createRandom();
    const b: Uint8Array = rnd.generateRandomSync(16).data;
    b[0] = b[0] & 0x7F;          // 保证正数
    if (b[0] === 0) {
      b[0] = 0x01;
    }
    return CertGen.tlv(0x02, b);
  }

  private static NULL(): Uint8Array {
    return new Uint8Array([0x05, 0x00]);
  }

  private static ascii(s: string): Uint8Array {
    const out: Uint8Array = new Uint8Array(s.length);
    for (let i = 0; i < s.length; i++) {
      out[i] = s.charCodeAt(i) & 0xFF;
    }
    return out;
  }

  private static utf8(s: string): Uint8Array {
    return new util.TextEncoder().encodeInto(s);
  }

  private static seq(parts: Uint8Array[]): Uint8Array {
    return CertGen.tlv(0x30, CertGen.cat(parts));
  }

  private static set(parts: Uint8Array[]): Uint8Array {
    return CertGen.tlv(0x31, CertGen.cat(parts));
  }

  private static cat(parts: Uint8Array[]): Uint8Array {
    let n: number = 0;
    for (let i = 0; i < parts.length; i++) {
      n += parts[i].length;
    }
    const out: Uint8Array = new Uint8Array(n);
    let p: number = 0;
    for (let i = 0; i < parts.length; i++) {
      out.set(parts[i], p);
      p += parts[i].length;
    }
    return out;
  }

  private static tlv(tag: number, body: Uint8Array): Uint8Array {
    const len: Uint8Array = CertGen.lenBytes(body.length);
    const out: Uint8Array = new Uint8Array(1 + len.length + body.length);
    out[0] = tag;
    out.set(len, 1);
    out.set(body, 1 + len.length);
    return out;
  }

  private static lenBytes(n: number): Uint8Array {
    if (n < 0x80) {
      return new Uint8Array([n]);
    }
    if (n < 0x100) {
      return new Uint8Array([0x81, n]);
    }
    if (n < 0x10000) {
      return new Uint8Array([0x82, (n >> 8) & 0xFF, n & 0xFF]);
    }
    return new Uint8Array([0x83, (n >> 16) & 0xFF, (n >> 8) & 0xFF, n & 0xFF]);
  }

  private static pem(label: string, der: Uint8Array): string {
    const h: util.Base64Helper = new util.Base64Helper();
    const b64: string = h.encodeToStringSync(der);
    let out: string = '-----BEGIN ' + label + '-----\n';
    let i: number = 0;
    while (i < b64.length) {
      const end: number = Math.min(i + 64, b64.length);
      out += b64.substring(i, end) + '\n';
      i = end;
    }
    out += '-----END ' + label + '-----\n';
    return out;
  }
}
