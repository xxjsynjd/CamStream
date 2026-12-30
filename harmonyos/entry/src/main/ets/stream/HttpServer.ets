import socket from '@ohos.net.socket';
import util from '@ohos.util';
import connection from '@ohos.net.connection';
import common from '@ohos.app.ability.common';
import { FrameHub } from './FrameHub';
import { Frames } from './Frames';
import { Tls } from './Tls';
import { Mic } from '../cam/Mic';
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

/** 一条客户端连接；明文与 TLS 只在 send/close/remote 三个闭包上不同 */
class Client {
  send: (d: string | ArrayBuffer) => Promise<void>;
  close: () => Promise<void>;
  remote: () => Promise<string>;
  secure: boolean = false;
  streaming: boolean = false;
  audio: boolean = false;
  busy: boolean = false;
  lastSeq: number = -1;
  lastAudioAt: number = 0;
  hub: number = 0;
  req: string = '';

  constructor(send: (d: string | ArrayBuffer) => Promise<void>, close: () => Promise<void>,
    remote: () => Promise<string>, secure: boolean) {
    this.send = send;
    this.close = close;
    this.remote = remote;
    this.secure = secure;
  }
}

const AUDIO_CHUNK: number = 19200;

export class HttpServer {
  private tcp: socket.TCPSocketServer | null = null;
  private tls: socket.TLSSocketServer | null = null;
  private clients: Array<Client> = [];
  private timer: number = -1;
  private active: boolean = false;
  private port: number = 12568;
  private tlsUp: boolean = false;
  private hubs: Array<FrameHub> = [];
  private framesSent: number = 0;
  private logs: Array<string> = [];
  private ctx: common.UIAbilityContext | null = null;
  onLog: (s: string) => void = (s: string) => {};

  hubRef(i: number): FrameHub {
    while (this.hubs.length <= i) {
      this.hubs.push(new FrameHub());
    }
    return this.hubs[i];
  }

  running(): boolean {
    return this.active;
  }

  tlsRunning(): boolean {
    return this.tlsUp;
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

  audioCount(): number {
    let n: number = 0;
    for (const c of this.clients) {
      if (c.audio) {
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
    if (this.tcp !== null && this.port === port) {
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
      const c: Client = new Client((d: string | ArrayBuffer) => conn.send({ data: d }),
        () => conn.close(),
        async () => {
          const a: socket.NetAddress = await conn.getRemoteAddress();
          return a.address;
        }, false);
      this.attach(c);
      conn.on('message', (info: socket.SocketMessageInfo) => {
        this.onMessage(c, info.message);
      });
      conn.on('close', () => {
        this.clients = this.clients.filter((x: Client) => x !== c);
      });
    });
    this.tcp = srv;
    this.active = true;
    this.startPump();
    return true;
  }

  /** 起 TLS 监听（12569）；证书缺失就返回 false，不影响明文端口 */
  async startTls(): Promise<boolean> {
    if (this.tls !== null) {
      this.tlsUp = true;
      return true;
    }
    try {
      const srv: socket.TLSSocketServer | null = await Tls.listen();
      if (srv === null) {
        const why: string = Tls.errorText();
        this.log('TLS：本机证书不可用' + (why.length > 0 ? '（' + why + '）' : '') + '，跳过 12569，明文端口照常');
        return false;
      }
      srv.on('connect', (conn: socket.TLSSocketConnection) => {
        if (!this.active) {
          conn.close();
          return;
        }
        const c: Client = new Client((d: string | ArrayBuffer) => conn.send(d),
          () => conn.close(),
          async () => {
            const a: socket.NetAddress = await conn.getRemoteAddress();
            return a.address;
          }, true);
        this.attach(c);
        conn.on('message', (info: socket.SocketMessageInfo) => {
          this.onMessage(c, info.message);
        });
        conn.on('close', () => {
          this.clients = this.clients.filter((x: Client) => x !== c);
        });
      });
      this.tls = srv;
      this.tlsUp = true;
      this.log('TLS 已监听 12569（自签证书 + 指纹 pinning）');
      return true;
    } catch (e) {
      this.log('TLS 起不来：' + JSON.stringify(e));
      return false;
    }
  }

  private attach(c: Client): void {
    this.clients.push(c);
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
    this.tlsUp = false;
    if (this.timer >= 0) {
      clearInterval(this.timer);
      this.timer = -1;
    }
    for (const c of this.clients) {
      try {
        await c.close();
      } catch (e) {
      }
    }
    this.clients = [];
  }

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

  static hdr(h: Map<string, string>, k: string): string {
    const v: string | undefined = h.get(k);
    return v === undefined ? '' : v;
  }

  private async route(c: Client, req: string): Promise<void> {
    const headEnd: number = req.indexOf('\r\n\r\n');
    const head: string = headEnd >= 0 ? req.substring(0, headEnd) : req;
    const lines: Array<string> = head.split('\r\n');
    const parts: Array<string> = lines.length > 0 ? lines[0].split(' ') : [];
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
      const colon: number = lines[i].indexOf(':');
      if (colon > 0) {
        headers.set(lines[i].substring(0, colon).trim().toLowerCase(), lines[i].substring(colon + 1).trim());
      }
    }
    const ua: string = HttpServer.hdr(headers, 'user-agent');
    const ip: string = await c.remote();
    this.log('HTTP' + (c.secure ? 'S' : '') + ' ' + method + ' ' + target + ' ' + ip + ' ua=' + Acl.tag(ua));

    if (route === '/video' || route === '/stream') {
      if (!(await this.gate(c, headers, 'stream', query, ip, ua, 0))) {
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
      if (!(await this.gate(c, headers, 'stream', query, ip, ua, 1))) {
        return;
      }
      await this.beginStream(c, 1);
      return;
    }
    if (route === '/snapshot' || route === '/shot.jpg') {
      if (!(await this.gate(c, headers, 'snapshot', query, ip, ua, 0))) {
        return;
      }
      await this.sendOne(c, 0);
      return;
    }
    if (route === '/snapshot2') {
      if (!(await this.gate(c, headers, 'snapshot', query, ip, ua, 1))) {
        return;
      }
      await this.sendOne(c, 1);
      return;
    }
    if (route === '/api/audio' || route === '/api/mic') {
      if (!(await this.gateAudio(c, headers, query, ip))) {
        return;
      }
      await this.beginAudio(c);
      return;
    }
    if (route === '/cameras' || route === '/api/cameras') {
      await this.sendJson(c, '{"ok":true,"count":' + this.hubs.length + ',"dual":' + (Cfg.get().dual() ? 'true' : 'false') + '}');
      return;
    }
    if (route === '/api/tls') {
      const fp: string = await Tls.fingerprint();
      const spki: string = await Tls.spkiBase64();
      await this.sendJson(c, '{"ok":' + (fp.length > 0 ? 'true' : 'false') + ',"port":' + Tls.PORT
        + ',"sha256":"' + fp + '"' + (spki.length > 0 ? ',"spki":"' + spki + '"' : '') + '}');
      return;
    }
    if (route === '/api/manifest') {
      if (!PairCode.verify(this.qv(query, 'pair'))) {
        await this.sendJson(c, '{"ok":false,"err":"pair required"}');
        return;
      }
      await this.sendText(c, '200 OK', 'application/xml', CamManifest.plain());
      return;
    }
    if (route === '/api/pair') {
      const pair: string = this.qv(query, 'pair');
      const app: string = HttpServer.hdr(headers, 'x-app-id').length > 0
        ? HttpServer.hdr(headers, 'x-app-id') : this.qv(query, 'app');
      if (!PairCode.verify(pair)) {
        await this.sendJson(c, '{"ok":false,"err":"pair code invalid or expired"}');
        return;
      }
      const key: Uint8Array = await PairStore.issue(app);
      const fp: string = await Tls.fingerprint();
      await this.sendJson(c, '{"ok":true,"app":"' + AppId.tag(app) + '","key":"' + this.hex(key)
        + '","alg":"HmacSHA256","tlsport":' + Tls.PORT + ',"tlsfp":"' + fp + '"}');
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
      const ok: boolean = Cfg.get().passHash().length === 0;
      await this.sendJson(c, '{"ok":' + (ok ? 'true' : 'false') + ',"note":"no password set"}');
      return;
    }
    if (route === '/api/config') {
      const cfg: Cfg = Cfg.get();
      await this.sendJson(c, '{"ok":true,"name":"' + cfg.devName() + '","port":' + this.port
        + ',"tlsport":' + (this.tlsUp ? Tls.PORT : 0)
        + ',"camera":' + cfg.camera() + ',"dual":' + (cfg.dual() ? 'true' : 'false')
        + ',"quality":' + cfg.quality() + ',"preset":"' + cfg.preset() + '"'
        + ',"mic":' + (Mic.isOn() ? 'true' : 'false')
        + ',"clients":' + this.clientCount() + ',"audioClients":' + this.audioCount()
        + ',"frames":' + this.framesSent + '}');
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

  private qv(query: string, key: string): string {
    for (const kv of query.split('&')) {
      const eq: number = kv.indexOf('=');
      if (eq > 0 && kv.substring(0, eq) === key) {
        return decodeURIComponent(kv.substring(eq + 1));
      }
    }
    return '';
  }

  /** 音频闸：私网直连放行（与安卓 audioStreamRoute + isPrivateIp 同口径），外网要 web token */
  private async gateAudio(c: Client, headers: Map<string, string>, query: string, ip: string): Promise<boolean> {
    if (!Mic.isOn()) {
      await this.sendJson(c, '{"ok":false,"err":"microphone is off"}');
      return false;
    }
    const wt: string = HttpServer.hdr(headers, 'x-web-token').length > 0
      ? HttpServer.hdr(headers, 'x-web-token') : this.qv(query, 'wt');
    if (ip.indexOf('192.168.') === 0 || ip.indexOf('10.') === 0 || ip.indexOf('172.') === 0 || ip === '127.0.0.1') {
      return true;
    }
    if (WebAuth.check(wt)) {
      return true;
    }
    await this.sendJson(c, '{"ok":false,"err":"audio needs web token from non-private net"}');
    return false;
  }

  /** 闸链：manifest → 配对签名 → 站点规则 → 设备授权 */
  private async gate(c: Client, headers: Map<string, string>, perm: string,
    query: string, ip: string, ua: string, hub: number): Promise<boolean> {
    const manifest: string = HttpServer.hdr(headers, 'x-cam-manifest');
    const wt: string = HttpServer.hdr(headers, 'x-web-token').length > 0
      ? HttpServer.hdr(headers, 'x-web-token') : this.qv(query, 'wt');
    const webOk: boolean = WebAuth.check(wt);
    if (!CamManifest.declared(manifest, perm) && !webOk) {
      this.log('未带 manifest/未声明 ' + perm + '：' + ip);
      await this.streamPlaceholder(c, hub, true);
      return false;
    }
    const app: string = HttpServer.hdr(headers, 'x-app-id');
    const sig: string = HttpServer.hdr(headers, 'x-app-sig');
    if (await PairStore.paired(app)) {
      const path: string = HttpServer.hdr(headers, 'x-path').length > 0
        ? HttpServer.hdr(headers, 'x-path') : '/';
      const sc: number = await SigCheck.verify(AppId.tag(app), path, sig);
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
    try {
      await c.send('HTTP/1.0 200 OK\r\n'
        + 'Content-Type: multipart/x-mixed-replace; boundary=frame\r\n'
        + 'Cache-Control: no-store\r\n'
        + 'Connection: close\r\n\r\n');
      await c.send('--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ' + img.byteLength + '\r\n\r\n');
      await c.send(img);
      await c.send('\r\n');
      await c.close();
    } catch (e) {
    }
  }

  private async beginStream(c: Client, hub: number): Promise<void> {
    try {
      await c.send('HTTP/1.0 200 OK\r\n'
        + 'Content-Type: multipart/x-mixed-replace; boundary=frame\r\n'
        + 'Cache-Control: no-store\r\n'
        + 'Connection: close\r\n\r\n');
      c.hub = hub;
      c.streaming = true;
      this.log('开始推流 ' + hub + '，客户端 ' + this.clientCount());
    } catch (e) {
      this.log('推流头发送失败');
    }
  }

  private async beginAudio(c: Client): Promise<void> {
    try {
      await c.send('HTTP/1.0 200 OK\r\n'
        + 'Content-Type: audio/L16;rate=' + Mic.RATE + ';channels=' + Mic.CH + '\r\n'
        + 'Cache-Control: no-store\r\n'
        + 'Connection: close\r\n\r\n');
      c.audio = true;
      c.lastAudioAt = 0;
      this.log('开始音频流，音频客户端 ' + this.audioCount());
    } catch (e) {
    }
  }

  private async sendOne(c: Client, hub: number): Promise<void> {
    const buf: ArrayBuffer | null = this.hubRef(hub).latest();
    const img: ArrayBuffer | null = buf === null ? Frames.noSignalJpeg() : buf;
    if (img === null) {
      await this.sendText(c, '503 Service Unavailable', 'text/plain', 'no frame');
      return;
    }
    try {
      await c.send('HTTP/1.0 200 OK\r\n'
        + 'Content-Type: image/jpeg\r\n'
        + 'Content-Length: ' + img.byteLength + '\r\n'
        + 'Cache-Control: no-store\r\n'
        + 'Connection: close\r\n\r\n');
      await c.send(img);
      await c.close();
    } catch (e) {
    }
  }

  private async sendJson(c: Client, body: string): Promise<void> {
    await this.sendText(c, '200 OK', 'application/json', body);
  }

  private async sendText(c: Client, status: string, type: string, body: string): Promise<void> {
    const len: number = new util.TextEncoder().encodeInto(body).byteLength;
    try {
      await c.send('HTTP/1.0 ' + status + '\r\n'
        + 'Content-Type: ' + type + '\r\n'
        + 'Content-Length: ' + len + '\r\n'
        + 'Connection: close\r\n\r\n');
      await c.send(body);
      await c.close();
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
    const now: number = Date.now();
    for (const c of this.clients) {
      if (c.audio) {
        if (now - c.lastAudioAt < 100) {
          continue;
        }
        c.lastAudioAt = now;
        try {
          await c.send(Mic.get().read(AUDIO_CHUNK).buffer as ArrayBuffer);
        } catch (e) {
          c.audio = false;
        }
        continue;
      }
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
      try {
        await c.send('--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ' + buf.byteLength + '\r\n\r\n');
        await c.send(buf);
        await c.send('\r\n');
        this.framesSent++;
      } catch (e) {
        c.streaming = false;
      }
      c.busy = false;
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
