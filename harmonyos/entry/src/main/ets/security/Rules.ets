import fs from '@ohos.file.fs';
import util from '@ohos.util';
import common from '@ohos.app.ability.common';

/**
 * 站点与请求规则（对应安卓 Rules.java，对标 Windows 高级防火墙）。
 * 存储格式用竖线分隔的纯文本行，避免 ArkTS 里 JSON 反序列化的类型断言问题；
 * export() 仍然吐标准 JSON，给接口用。
 */
export class Rule {
  dir: number = Rules.IN;
  action: number = Rules.ASK;
  enabled: boolean = true;
  name: string = '';
  addr: string = '*';
  ports: string = '*';
  note: string = '';
  kind: number = Rules.KIND_WEB;
}

export class Rules {
  static readonly IN: number = 0;
  static readonly OUT: number = 1;
  static readonly ALLOW: number = 1;
  static readonly DENY: number = 2;
  static readonly ASK: number = 3;
  static readonly KIND_WEB: number = 0;
  static readonly KIND_PROGRAM: number = 1;

  private static list: Array<Rule> = [];
  private static file: string = '';

  static init(ctx: common.UIAbilityContext): void {
    Rules.file = ctx.filesDir + '/rules.txt';
    Rules.list = [];
    try {
      if (!fs.accessSync(Rules.file)) {
        return;
      }
      const st = fs.statSync(Rules.file);
      if (st.size === 0) {
        return;
      }
      const buf: ArrayBuffer = new ArrayBuffer(st.size);
      const f = fs.openSync(Rules.file, fs.OpenMode.READ_ONLY);
      fs.readSync(f.fd, buf);
      fs.closeSync(f);
      const text: string = util.TextDecoder.create('utf-8').decodeToString(new Uint8Array(buf));
      for (const line of text.split('\n')) {
        if (line.trim().length === 0) {
          continue;
        }
        const p: Array<string> = line.split('|');
        if (p.length < 8) {
          continue;
        }
        const r: Rule = new Rule();
        r.dir = Number.parseInt(p[0], 10);
        r.action = Number.parseInt(p[1], 10);
        r.enabled = p[2] === '1';
        r.name = p[3];
        r.addr = p[4];
        r.ports = p[5];
        r.note = p[6];
        r.kind = Number.parseInt(p[7], 10);
        Rules.list.push(r);
      }
    } catch (e) {
    }
  }

  private static save(): void {
    if (Rules.file.length === 0) {
      return;
    }
    let out: string = '';
    for (const r of Rules.list) {
      out += r.dir + '|' + r.action + '|' + (r.enabled ? '1' : '0') + '|'
        + r.name + '|' + r.addr + '|' + r.ports + '|' + r.note + '|' + r.kind + '\n';
    }
    try {
      const f = fs.openSync(Rules.file, fs.OpenMode.READ_WRITE | fs.OpenMode.CREATE | fs.OpenMode.TRUNC);
      fs.writeSync(f.fd, out);
      fs.closeSync(f);
    } catch (e) {
    }
  }

  static all(): Array<Rule> {
    return Rules.list;
  }

  static add(r: Rule): number {
    Rules.list.push(r);
    Rules.save();
    return Rules.list.length - 1;
  }

  static removeAt(i: number): boolean {
    if (i < 0 || i >= Rules.list.length) {
      return false;
    }
    Rules.list.splice(i, 1);
    Rules.save();
    return true;
  }

  static clear(): void {
    Rules.list = [];
    Rules.save();
  }

  static exportJson(): string {
    let out: string = '[';
    for (let i = 0; i < Rules.list.length; i++) {
      const r: Rule = Rules.list[i];
      if (i > 0) {
        out += ',';
      }
      out += '{"dir":' + r.dir + ',"action":' + r.action + ',"enabled":' + (r.enabled ? 'true' : 'false')
        + ',"name":"' + Rules.esc(r.name) + '","addr":"' + Rules.esc(r.addr)
        + '","ports":"' + Rules.esc(r.ports) + '","note":"' + Rules.esc(r.note)
        + '","kind":' + r.kind + '}';
    }
    return out + ']';
  }

  private static esc(s: string): string {
    return s.split('\\').join('\\\\').split('"').join('\\"');
  }

  /** 返回命中的 action，0 = 没命中 */
  static evaluate(dir: number, host: string, port: number, ua: string): number {
    for (const r of Rules.list) {
      if (!r.enabled || r.dir !== dir) {
        continue;
      }
      if (r.kind === Rules.KIND_PROGRAM) {
        if (!Rules.programMatch(r.addr, ua)) {
          continue;
        }
      } else if (!Rules.addrMatch(r.addr, host)) {
        continue;
      }
      if (!Rules.portMatch(r.ports, port)) {
        continue;
      }
      return r.action;
    }
    return 0;
  }

  private static programMatch(path: string, ua: string): boolean {
    const p: string = path.trim();
    if (p.length === 0 || p === '*') {
      return true;
    }
    let base: string = p;
    const slash: number = p.lastIndexOf('/');
    if (slash >= 0) {
      base = p.substring(slash + 1);
    }
    if (base.endsWith('.so')) {
      base = base.substring(0, base.length - 3);
    }
    if (ua === null || ua === undefined || ua.length === 0) {
      return false;
    }
    return ua.toLowerCase().indexOf(base.toLowerCase()) >= 0;
  }

  private static addrMatch(rule: string, ip: string): boolean {
    for (const raw of rule.split(',')) {
      const r: string = raw.trim();
      if (r.length === 0 || r === '*') {
        return true;
      }
      if (r === ip) {
        return true;
      }
      const slash: number = r.indexOf('/');
      if (slash > 0) {
        const base: number = Rules.ip2long(r.substring(0, slash));
        const want: number = Rules.ip2long(ip);
        if (base < 0 || want < 0) {
          continue;
        }
        let bits: number = Number.parseInt(r.substring(slash + 1).trim(), 10);
        if (Number.isNaN(bits)) {
          continue;
        }
        bits = bits < 0 ? 0 : (bits > 32 ? 32 : bits);
        const mask: number = bits === 0 ? 0 : ((0xFFFFFFFF << (32 - bits)) >>> 0);
        if ((base & mask) >>> 0 === (want & mask) >>> 0) {
          return true;
        }
      }
    }
    return false;
  }

  private static portMatch(rule: string, port: number): boolean {
    if (rule === null || rule.trim().length === 0 || rule.trim() === '*') {
      return true;
    }
    for (const raw of rule.split(',')) {
      const r: string = raw.trim();
      if (r.length === 0 || r === '*') {
        return true;
      }
      const dash: number = r.indexOf('-');
      if (dash > 0) {
        const a: number = Number.parseInt(r.substring(0, dash).trim(), 10);
        const b: number = Number.parseInt(r.substring(dash + 1).trim(), 10);
        if (!Number.isNaN(a) && !Number.isNaN(b) && port >= Math.min(a, b) && port <= Math.max(a, b)) {
          return true;
        }
      } else {
        const n: number = Number.parseInt(r, 10);
        if (!Number.isNaN(n) && n === port) {
          return true;
        }
      }
    }
    return false;
  }

  private static ip2long(ip: string): number {
    const p: Array<string> = ip.trim().split('.');
    if (p.length !== 4) {
      return -1;
    }
    let v: number = 0;
    for (const seg of p) {
      const n: number = Number.parseInt(seg, 10);
      if (Number.isNaN(n) || n < 0 || n > 255) {
        return -1;
      }
      v = ((v << 8) | n) >>> 0;
    }
    return v;
  }
}
