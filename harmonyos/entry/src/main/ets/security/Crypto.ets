import cryptoFramework from '@ohos.security.cryptoFramework';
import util from '@ohos.util';

/** SHA-256 / HMAC-SHA256 / 安全随机，供配对签名与口令哈希复用 */
export class Crypto {
  static buf(s: string): Uint8Array {
    return new util.TextEncoder().encodeInto(s);
  }

  static hex(d: Uint8Array): string {
    let out: string = '';
    for (let i = 0; i < d.length; i++) {
      let h: string = d[i].toString(16);
      if (h.length === 1) {
        h = '0' + h;
      }
      out += h;
    }
    return out;
  }

  static rand(n: number): Uint8Array {
    const rnd: cryptoFramework.Random = cryptoFramework.createRandom();
    const blob: cryptoFramework.DataBlob = rnd.generateRandomSync(n);
    return blob.data;
  }

  static async sha256Hex(s: string): Promise<string> {
    const md: cryptoFramework.Md = cryptoFramework.createMd('SHA256');
    const input: cryptoFramework.DataBlob = { data: Crypto.buf(s) };
    await md.update(input);
    const out: cryptoFramework.DataBlob = await md.digest();
    return Crypto.hex(out.data);
  }

  static async sha256Bytes(d: Uint8Array): Promise<string> {
    const md: cryptoFramework.Md = cryptoFramework.createMd('SHA256');
    const input: cryptoFramework.DataBlob = { data: d };
    await md.update(input);
    const out: cryptoFramework.DataBlob = await md.digest();
    return Crypto.hex(out.data);
  }

  static b64decode(s: string): Uint8Array {
    const h: util.Base64Helper = new util.Base64Helper();
    return h.decodeSync(s);
  }

  static async hmacHex(key: Uint8Array, msg: string): Promise<string> {
    const gen: cryptoFramework.SymKeyGenerator = cryptoFramework.createSymKeyGenerator('AES256');
    const keyBlob: cryptoFramework.DataBlob = { data: key };
    const sym: cryptoFramework.SymKey = await gen.convertKey(keyBlob);
    const mac: cryptoFramework.Mac = cryptoFramework.createMac('SHA256');
    await mac.init(sym);
    const input: cryptoFramework.DataBlob = { data: Crypto.buf(msg) };
    await mac.update(input);
    const out: cryptoFramework.DataBlob = await mac.doFinal();
    return Crypto.hex(out.data);
  }

  static constantEq(a: string, b: string): boolean {
    if (a === null || b === null || a.length !== b.length) {
      return false;
    }
    let d: number = 0;
    for (let i = 0; i < a.length; i++) {
      d |= a.charCodeAt(i) ^ b.charCodeAt(i);
    }
    return d === 0;
  }
}
