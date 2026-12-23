import socket from '@ohos.net.socket';
import util from '@ohos.util';
import connection from '@ohos.net.connection';
import { FrameHub } from './FrameHub';

class Client {
  conn: socket.TCPSocketConnection;
  streaming: boolean = false;
  busy: boolean = false;
  lastSeq: number = -1;

  constructor(c: socket.TCPSocketConnection) {
    this.conn = c;
  }
}

/**
 * 极简 HTTP 服务端（跑在 TCPSocketServer 上），只实现 CamStream OBS 插件要的那几口：
 *   GET /video      → multipart/x-mixed-replace; boundary=frame，每帧带 Content-Length
 *   GET /api/*      → {"ok":true}
 * 报文格式与安卓端 HttpServer.java 逐字节一致。
 */
export class MjpegServer {
  private server: socket.TCPSocketServer | null = null;
  private clients: Array<Client> = [];
  private timer: number = -1;
  private port: number = 12568;
  private serverPort: number = 0;
  private active: boolean = false;
  private hub: FrameHub = new FrameHub();
  private framesSent: number = 0;
  onLog: (s: string) => void = (s: string) => {};

  hubRef(): FrameHub {
    return this.hub;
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

  async start(port: number): Promise<boolean> {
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
      this.onLog('端口 ' + port + ' 起不来：' + JSON.stringify(e));
      return false;
    }
    srv.on('connect', (conn: socket.TCPSocketConnection) => {
      if (!this.active) {
        conn.close();
        return;
      }
      const c: Client = new Client(conn);
      this.clients.push(c);
      this.whoIs(conn);
      conn.on('message', (info: socket.SocketMessageInfo) => {
        this.handle(c, info.message);
      });
      conn.on('close', () => {
        this.clients = this.clients.filter((x: Client) => x !== c);
        this.onLog('断开，剩余 ' + this.clientCount());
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

  private whoIs(conn: socket.TCPSocketConnection): void {
    conn.getRemoteAddress().then((a: socket.NetAddress) => {
      this.onLog('连入 ' + a.address + ':' + a.port);
    }).catch(() => {
      this.onLog('连入（地址未知）');
    });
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

  private handle(c: Client, buf: ArrayBuffer): void {
    const dec: util.TextDecoder = util.TextDecoder.create('utf-8');
    const req: string = dec.decodeToString(new Uint8Array(buf));
    const first: string = req.split('\r\n')[0];
    const parts: Array<string> = first.split(' ');
    const path: string = parts.length > 1 ? parts[1] : '/';
    this.onLog('HTTP ' + first);
    if (path.indexOf('/video') === 0) {
      this.beginStream(c);
    } else if (path.indexOf('/api/') === 0) {
      this.sendText(c, '{"ok":true,"ver":"hos-0.1.0"}');
    } else if (path.indexOf('/cameras') === 0) {
      this.sendText(c, '{"ok":true,"cameras":[]}');
    } else {
      this.sendText(c, '{"ok":false,"err":"no route"}');
    }
  }

  private async sendText(c: Client, body: string): Promise<void> {
    const head: string = 'HTTP/1.0 200 OK\r\n'
      + 'Content-Type: application/json\r\n'
      + 'Content-Length: ' + body.length + '\r\n'
      + 'Connection: close\r\n\r\n' + body;
    try {
      await c.conn.send({ data: head });
    } catch (e) {
    }
  }

  private async beginStream(c: Client): Promise<void> {
    const head: string = 'HTTP/1.0 200 OK\r\n'
      + 'Content-Type: multipart/x-mixed-replace; boundary=frame\r\n'
      + 'Cache-Control: no-store\r\n'
      + 'Connection: close\r\n\r\n';
    try {
      await c.conn.send({ data: head });
      c.streaming = true;
      this.onLog('开始推流，客户端 ' + this.clientCount());
    } catch (e) {
      this.onLog('推流头发送失败');
    }
  }

  private async pump(): Promise<void> {
    if (this.clients.length === 0) {
      return;
    }
    const buf: ArrayBuffer | null = this.hub.latest();
    if (buf === null) {
      return;
    }
    const seq: number = this.hub.seq();
    for (const c of this.clients) {
      if (!c.streaming || c.busy || c.lastSeq === seq) {
        continue;
      }
      c.busy = true;
      c.lastSeq = seq;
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

  /** 本机局域网地址 */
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
