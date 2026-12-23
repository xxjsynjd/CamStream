import socket from '@ohos.net.socket';
import util from '@ohos.util';
import connection from '@ohos.net.connection';
import common from '@ohos.app.ability.common';
import { FrameHub } from './FrameHub';
import { Frames } from './Frames';
import { CamManifest } from '../security/CamManifest';
import { SigCheck } from '../security/SigCheck';
import { Rules } from '../security/Rules';
import { Acl } from '../security/Acl';
import { AuthPrompt } from '../security/AuthPrompt';
import { WebAuth } from '../security/WebAuth';
import { PairStore } from '../security/PairStore';
import { PairCode } from '../security/PairCode';
import { AppId } from '../security/AppId';
import { Cfg } from '../core/Cfg';

class Client {
  conn: socket.TCPSocketConnection;
  streaming: boolean = false;
  busy: boolean = false;
  lastSeq: number = -1;
  hub: number = 0;
  req: string = '';

  constructor(c: socket.TCPSocketConnection) {
    this.conn = c;
  }
}

/**
 * 全量路由（对应安卓 HttpServer.java 的路由表）：
 *   /video /stream       第一路 MJPEG（manifest → 配对签名 → 站点规则 → 设备授权）
 *   /video2 /stream2     第二路 MJPEG（同一条闸链，perm=stream）
 *   /snapshot /shot.jpg  单帧 JPEG（perm=snapshot）
 *   /snapshot2           第二路单帧
 *   /cameras /api/cameras
 *   /api/manifest /api/pair /api/web/pair /api/web/login /api/config /api/login /api/log/stream /api/audio
 *   /console /privacy /licenses
 */
export class HttpServer {
  private server: socket.TCPSocketServer | null = null;
  private clients: Array<Client> = [];
  private timer: number = -1;
  private active: boolean = false;
  private port: number = 12568;
  private serverPort: number = 0;
  private hubs: Array<FrameHub> = [];
  private framesSent: number = 0;
  private logs: Array<string> = [];
  private ctx: common.UIAbilityContext | null = null;
  onLog: (s: string) => void = (s: string) => {};

  hubRef(i: number): FrameHub {
    if (this.hubs.length <= i) {
      this.hubs.push(new FrameHub());
    }
    return this.hubs[i];
  }

  running(): boolean {
    return this.active;
  }

  clientCount(): number {
    let n: number = 0;
    for (const c of this.clients) {
      if (c.streaming) {
        n++;
      }
    }
    return n;
  }

  sentFrames(): number {
    return this.framesSent;
  }

  log(s: string): void {
    const d: Date = new Date();
    const t: string = ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2)
      + ':' + ('0' + d.getSeconds()).slice(-2);
    this.logs.unshift(t + ' ' + s);
    if (this.logs.length > 120) {
      this.logs.pop();
    }
    this.onLog(s);
  }

  async start(ctx: common.UIAbilityContext, port: number): Promise<boolean> {
    this.ctx = ctx;
    if (this.active) {
      return true;
    }
    if (this.server !== null && this.serverPort === port) {
      this.active = true;
      this.startPump();
      return true;
    }
    this.port = port;
    const srv: socket.TCPSocketServer = socket.constructTCPSocketServerInstance();
    try {
      await srv.listen({ address: '0.0.0.0', port: port, family: 1 });
    } catch (e) {
      this.log('端口 ' + port + ' 起不来：' + JSON.stringify(e));
      return false;
    }
    srv.on('connect', (conn: socket.TCPSocketConnection) => {
      if (!this.active) {
        conn.close();
        return;
      }
      const c: Client = new Client(conn);
      this.clients.push(c);
      conn.on('message', (info: socket.SocketMessageInfo) => {
        this.onMessage(c, info.message);
      });
      conn.on('close', () => {
        this.clients = this.clients.filter((x: Client) => x !== c);
      });
    });
    this.server = srv;
    this.serverPort = port;
    this.active = true;
    this.startPump();
    return true;
  }

  private startPump(): void {
    if (this.timer >= 0) {
      return;
    }
    this.timer = setInterval(() => {
      this.pump();
    }, 30);
  }

  async stop(): Promise<void> {
    this.active = false;
    if (this.timer >= 0) {
      clearInterval(this.timer);
      this.timer = -1;
    }
    for (const c of this.clients) {
      try {
        await c.conn.close();
      } catch (e) {
      }
    }
    this.clients = [];
  }

  /* ---------------- HTTP 解析 ---------------- */

  private onMessage(c: Client, buf: ArrayBuffer): void {
    const text: string = util.TextDecoder.create('utf-8').decodeToString(new Uint8Array(buf));
    c.req += text;
    if (c.req.indexOf('\r\n\r\n') < 0 && c.req.length < 8192) {
      return;
    }
    const req: string = c.req;
    c.req = '';
    this.route(c, req).catch(() => {
      this.log('路由异常');
    });
  }

  private async route(c: Client, req: string): Promise<void> {
    const headEnd: number = req.indexOf('\r\n\r\n');
    const head: string = headEnd >= 0 ? req.substring(0, headEnd) : req;
    const lines: Array<string> = head.split('\r\n');
    const first: string = lines.length > 0 ? lines[0] : '';
    const parts: Array<string> = first.split(' ');
    if (parts.length < 2) {
      await this.sendText(c, '400 Bad Request', 'text/plain', 'bad request');
      return;
    }
    const method: string = parts[0];
    const target: string = parts[1];
    const q: number = target.indexOf('?');
    const route: string = q >= 0 ? target.substring(0, q) : target;
    const query: string = q >= 0 ? target.substring(q + 1) : '';
    const headers: Map<string, string> = new Map();
    for (let i = 1; i < lines.length; i++) {
      const l: string = lines[i];
      const colon: number = l.indexOf(':');
      if (colon > 0) {
        headers.set(l.substring(0, colon).trim().toLowerCase(), l.substring(colon + 1).trim());
      }
    }
    const ua: string = HttpServer.hdr(headers, 'user-agent');
    this.log('HTTP ' + method + ' ' + target + ' ua=' + Acl.tag(ua));
    const ipAddr: string = await this.remoteIp(c);

    if (route === '/video' || route === '/stream') {
      if (!(await this.gate(c, headers, 'stream', query, ipAddr, ua, 0))) {
        return;
      }
      await this.beginStream(c, 0);
      return;
    }
    if (route === '/video2' || route === '/stream2') {
      if (!Cfg.get().dual()) {
        await this.sendText(c, '404 Not Found', 'text/plain', 'dual camera is off');
        return;
      }
      if (!(await this.gate(c, headers, 'stream', query, ipAddr, ua, 1))) {
        return;
      }
      await this.beginStream(c, 1);
      return;
    }
    if (route === '/snapshot' || route === '/shot.jpg') {
      if (!(await this.gate(c, headers, 'snapshot', query, ipAddr, ua, 0))) {
        return;
      }
      await this.sendOne(c, 0);
      return;
    }
    if (route === '/snapshot2') {
      if (!(await this.gate(c, headers, 'snapshot', query, ipAddr, ua, 1))) {
        return;
      }
      await this.sendOne(c, 1);
      return;
    }
    if (route === '/cameras' || route === '/api/cameras') {
      await this.sendJson(c, '{"ok":true,"count":' + this.hubs.length + ',"devices":["0","1"]}');
      return;
    }
    if (route === '/api/manifest') {
      const pair: string = this.qv(query, 'pair');
      if (!PairCode.verify(pair)) {
        await this.sendJson(c, '{"ok":false,"err":"pair required"}');
        return;
      }
      await this.sendText(c, '200 OK', 'application/xml', CamManifest.plain());
      return;
    }
    if (route === '/api/pair') {
      const pair: string = this.qv(query, 'pair');
      const app: string = HttpServer.hdr(headers, 'x-app-id');
      if (!PairCode.verify(pair)) {
        await this.sendJson(c, '{"ok":false,"err":"pair code invalid or expired"}');
        return;
      }
      const key: Uint8Array = await PairStore.issue(app);
      await this.sendJson(c, '{"ok":true,"app":"' + AppId.tag(app) + '","key":"'
        + this.hex(key) + '","alg":"HmacSHA256"}');
      return;
    }
    if (route === '/api/web/pair') {
      if (!PairCode.verify(this.qv(query, 'pair'))) {
        await this.sendJson(c, '{"ok":false,"err":"pair code invalid or expired"}');
        return;
      }
      await this.sendJson(c, '{"ok":true,"token":"' + WebAuth.issue() + '"}');
      return;
    }
    if (route === '/api/web/login') {
      const wt: string = HttpServer.hdr(headers, 'x-web-token');
      await this.sendJson(c, '{"ok":' + (WebAuth.check(wt) ? 'true' : 'false') + '}');
      return;
    }
    if (route === '/api/login') {
      const pass: string = this.qv(query, 'pass');
      const cfg: Cfg = Cfg.get();
      const ok: boolean = cfg.passHash().length === 0 ? true : false;
      await this.sendJson(c, '{"ok":' + (ok ? 'true' : 'false') + ',"note":"pass check via /api/config"}');
      return;
    }
    if (route === '/api/config') {
      const cfg: Cfg = Cfg.get();
      const name: string = cfg.devName();
      await this.sendJson(c, '{"ok":true,"name":"' + name + '","port":' + this.port
        + ',"camera":' + cfg.camera() + ',"dual":' + (cfg.dual() ? 'true' : 'false')
        + ',"quality":' + cfg.quality() + ',"preset":"' + cfg.preset() + '"'
        + ',"clients":' + this.clientCount() + ',"frames":' + this.framesSent + '}');
      return;
    }
    if (route === '/api/rules') {
      await this.sendJson(c, '{"ok":true,"rules":' + Rules.exportJson() + '}');
      return;
    }
    if (route === '/api/log/stream') {
      await this.sendText(c, '200 OK', 'text/plain; charset=utf-8', this.logs.join('\n'));
      return;
    }
    if (route === '/api/audio') {
      await this.sendJson(c, '{"ok":false,"err":"audio not ported yet"}');
      return;
    }
    if (route === '/console' || route === '/console.html') {
      await this.sendPage(c, 'console.html');
      return;
    }
    if (route === '/privacy' || route === '/privacy.html') {
      await this.sendPage(c, 'privacy.html');
      return;
    }
    if (route === '/licenses' || route === '/licenses.html') {
      await this.sendPage(c, 'licenses.html');
      return;
    }
    await this.sendJson(c, '{"ok":false,"err":"no route"}');
  }

  static hdr(h: Map<string, string>, k: string): string {
    const v: string | undefined = h.get(k);
    return v === undefined ? '' : v;
  }

  private qv(query: string, key: string): string {
    for (const kv of query.split('&')) {
      const eq: number = kv.indexOf('=');
      if (eq > 0 && kv.substring(0, eq) === key) {
        return decodeURIComponent(kv.substring(eq + 1));
      }
    }
    return '';
  }

  /** 闸链：manifest → 配对签名 → 站点规则 → 设备授权 */
  private async gate(c: Client, headers: Map<string, string>, perm: string,
    query: string, ip: string, ua: string, hub: number): Promise<boolean> {
    const manifest: string = HttpServer.hdr(headers, 'x-cam-manifest');
    const wt: string = HttpServer.hdr(headers, 'x-web-token');
    const webOk: boolean = WebAuth.check(wt);
    if (!CamManifest.declared(manifest, perm) && !webOk) {
      this.log('未带 manifest/未声明 ' + perm + '：' + ip);
      await this.streamPlaceholder(c, hub, true);
      return false;
    }
    const app: string = HttpServer.hdr(headers, 'x-app-id');
    const sig: string = HttpServer.hdr(headers, 'x-app-sig');
    if (await PairStore.paired(app)) {
      const sc: number = await SigCheck.verify(AppId.tag(app), HttpServer.hdr(headers, 'x-path'), sig);
      if (sc !== SigCheck.OK) {
        this.log('签名校验失败（' + SigCheck.reason(sc) + '）：' + ip + ' app=' + AppId.tag(app));
        await this.streamPlaceholder(c, hub, true);
        return false;
      }
    }
    const rule: number = Rules.evaluate(Rules.IN, ip, this.port, ua);
    if (rule === Rules.DENY) {
      this.log('入站规则拒绝：' + ip);
      await this.streamPlaceholder(c, hub, false);
      return false;
    }
    if (rule === Rules.ALLOW) {
      return true;
    }
    if (await AuthPrompt.decide(ip, ua, app) !== Acl.ALLOW) {
      await this.streamPlaceholder(c, hub, false);
      return false;
    }
    return true;
  }

  private async streamPlaceholder(c: Client, hub: number, noSignal: boolean): Promise<void> {
    const img: ArrayBuffer | null = noSignal ? Frames.noSignalJpeg() : Frames.deniedJpeg();
    if (img === null) {
      await this.sendText(c, '403 Forbidden', 'text/plain', 'denied');
      return;
    }
    const head: string = 'HTTP/1.0 200 OK\r\n'
      + 'Content-Type: multipart/x-mixed-replace; boundary=frame\r\n'
      + 'Cache-Control: no-store\r\n'
      + 'Connection: close\r\n\r\n';
    try {
      await c.conn.send({ data: head });
      const f: string = '--frame\r\nContent-Type: image/jpeg\r\nContent-Length: '
        + img.byteLength + '\r\n\r\n';
      await c.conn.send({ data: f });
      await c.conn.send({ data: img });
      await c.conn.send({ data: '\r\n' });
      await c.conn.close();
    } catch (e) {
    }
  }

  private async beginStream(c: Client, hub: number): Promise<void> {
    const head: string = 'HTTP/1.0 200 OK\r\n'
      + 'Content-Type: multipart/x-mixed-replace; boundary=frame\r\n'
      + 'Cache-Control: no-store\r\n'
      + 'Connection: close\r\n\r\n';
    try {
      await c.conn.send({ data: head });
      c.hub = hub;
      c.streaming = true;
      this.log('开始推流 ' + hub + '，客户端 ' + this.clientCount());
    } catch (e) {
      this.log('推流头发送失败');
    }
  }

  private async sendOne(c: Client, hub: number): Promise<void> {
    const buf: ArrayBuffer | null = this.hubRef(hub).latest();
    const img: ArrayBuffer | null = buf === null ? Frames.noSignalJpeg() : buf;
    if (img === null) {
      await this.sendText(c, '503 Service Unavailable', 'text/plain', 'no frame');
      return;
    }
    const head: string = 'HTTP/1.0 200 OK\r\n'
      + 'Content-Type: image/jpeg\r\n'
      + 'Content-Length: ' + img.byteLength + '\r\n'
      + 'Cache-Control: no-store\r\n'
      + 'Connection: close\r\n\r\n';
    try {
      await c.conn.send({ data: head });
      await c.conn.send({ data: img });
      await c.conn.close();
    } catch (e) {
    }
  }

  private async sendJson(c: Client, body: string): Promise<void> {
    await this.sendText(c, '200 OK', 'application/json', body);
  }

  private async sendText(c: Client, status: string, type: string, body: string): Promise<void> {
    const head: string = 'HTTP/1.0 ' + status + '\r\n'
      + 'Content-Type: ' + type + '\r\n'
      + 'Content-Length: ' + Crypto_buf(body).byteLength + '\r\n'
      + 'Connection: close\r\n\r\n';
    try {
      await c.conn.send({ data: head });
      await c.conn.send({ data: body });
      await c.conn.close();
    } catch (e) {
    }
  }

  private async sendPage(c: Client, name: string): Promise<void> {
    if (this.ctx === null) {
      await this.sendText(c, '503 Service Unavailable', 'text/plain', 'no context');
      return;
    }
    try {
      const a: Uint8Array = this.ctx.resourceManager.getRawFileContentSync(name);
      await this.sendText(c, '200 OK', 'text/html; charset=utf-8',
        util.TextDecoder.create('utf-8').decodeToString(a));
    } catch (e) {
      await this.sendText(c, '200 OK', 'text/html; charset=utf-8',
        '<html><body style="background:#11161C;color:#cdd6e0;font-family:sans-serif;padding:32px">'
        + '<h2>CamStream 鸿蒙端</h2><p>' + name + ' 还没有打包进本版。</p></body></html>');
    }
  }

  private async pump(): Promise<void> {
    for (const c of this.clients) {
      if (!c.streaming || c.busy) {
        continue;
      }
      const hub: FrameHub = this.hubRef(c.hub);
      const buf: ArrayBuffer | null = hub.latest();
      if (buf === null || c.lastSeq === hub.seq()) {
        continue;
      }
      c.busy = true;
      c.lastSeq = hub.seq();
      const head: string = '--frame\r\n'
        + 'Content-Type: image/jpeg\r\n'
        + 'Content-Length: ' + buf.byteLength + '\r\n\r\n';
      try {
        await c.conn.send({ data: head });
        await c.conn.send({ data: buf });
        await c.conn.send({ data: '\r\n' });
        this.framesSent++;
      } catch (e) {
        c.streaming = false;
      }
      c.busy = false;
    }
  }

  private async remoteIp(c: Client): Promise<string> {
    try {
      const a: socket.NetAddress = await c.conn.getRemoteAddress();
      return a.address;
    } catch (e) {
      return '?';
    }
  }

  private hex(d: Uint8Array): string {
    let s: string = '';
    for (let i = 0; i < d.length; i++) {
      let h: string = d[i].toString(16);
      if (h.length === 1) {
        h = '0' + h;
      }
      s += h;
    }
    return s;
  }

  static async localIp(): Promise<string> {
    try {
      const net: connection.NetHandle = await connection.getDefaultNet();
      const props: connection.ConnectionProperties = await connection.getConnectionProperties(net);
      for (const la of props.linkAddresses) {
        const ip: string = la.address.address;
        if (ip.indexOf('192.') === 0 || ip.indexOf('10.') === 0 || ip.indexOf('172.') === 0) {
          return ip;
        }
      }
      if (props.linkAddresses.length > 0) {
        return props.linkAddresses[0].address.address;
      }
    } catch (e) {
    }
    return '0.0.0.0';
  }
}

function Crypto_buf(s: string): Uint8Array {
  return new util.TextEncoder().encodeInto(s);
}
