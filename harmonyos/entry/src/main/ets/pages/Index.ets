import common from '@ohos.app.ability.common';
import abilityAccessCtrl from '@ohos.abilityAccessCtrl';
import promptAction from '@ohos.promptAction';
import { HttpServer } from '../stream/HttpServer';
import { CameraSource } from '../cam/CameraSource';
import { TestPattern } from '../cam/TestPattern';
import { JpegEncoder } from '../cam/JpegEncoder';
import { FrameHub } from '../stream/FrameHub';
import { Frames } from '../stream/Frames';
import { Cfg } from '../core/Cfg';
import { CamManifest } from '../security/CamManifest';
import { PairStore } from '../security/PairStore';
import { Rules } from '../security/Rules';
import { Acl } from '../security/Acl';
import { PairCode } from '../security/PairCode';
import { Mic } from '../cam/Mic';
import { Tls } from '../stream/Tls';

const PORT: number = 12568;
const PW: number = 1280;
const PH: number = 720;

@Entry
@Component
struct Index {
  @State running: boolean = false;
  @State addr: string = '--';
  @State clients: number = 0;
  @State fps: number = 0;
  @State logs: Array<string> = [];
  @State useCamera: boolean = true;
  @State camNote: string = '待启动';
  @State pair: string = '------';
  @State ready: boolean = false;
  @State micOn: boolean = false;
  @State tlsOn: boolean = false;
  @State audioClients: number = 0;

  private server: HttpServer = new HttpServer();
  private cam: CameraSource = new CameraSource();
  private cam2: CameraSource = new CameraSource();
  private tick: number = 0;
  private genTimer: number = -1;
  private statTimer: number = -1;
  private pairTimer: number = -1;
  private lastSent: number = 0;
  private lastAt: number = 0;

  private log(s: string): void {
    const next: Array<string> = [this.now() + ' ' + s];
    for (const l of this.logs) {
      next.push(l);
    }
    this.logs = next.slice(0, 60);
  }

  private now(): string {
    const d: Date = new Date();
    return ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2)
      + ':' + ('0' + d.getSeconds()).slice(-2);
  }

  aboutToAppear(): void {
    this.boot().catch(() => {
    });
  }

  /** 安全链初始化：配置 → manifest → 配对库 → 站点规则 → 设备授权 → 占位帧 */
  async boot(): Promise<void> {
    const ctx: common.UIAbilityContext = getContext(this) as common.UIAbilityContext;
    try {
      await Cfg.load(ctx);
      CamManifest.init(ctx);
      PairStore.init(ctx);
      Rules.init(ctx);
      await Acl.init(ctx);
      Frames.init(ctx);
      await Tls.init(ctx);
      this.ready = true;
      this.log('安全链已就绪（manifest/配对/规则/授权）');
    } catch (e) {
      this.log('初始化失败：' + JSON.stringify(e));
    }
    this.pairTimer = setInterval(() => {
      const p: string = PairCode.current();
      this.pair = p.length === 0 ? '------' : p;
    }, 1000);
  }

  async startAll(): Promise<void> {
    if (this.running) {
      return;
    }
    const ctx: common.UIAbilityContext = getContext(this) as common.UIAbilityContext;
    this.server.onLog = (s: string) => {
      this.log(s);
    };
    this.cam.onLog = (s: string) => {
      this.log('[相机] ' + s);
    };
    const ok: boolean = await this.server.start(ctx, Cfg.get().port());
    if (!ok) {
      promptAction.showToast({ message: '端口被占用，换个端口' });
      return;
    }
    this.running = true;
    this.tlsOn = await this.server.startTls();
    const ip: string = await HttpServer.localIp();
    this.addr = (this.tlsOn ? 'https://' : 'http://') + ip + ':' + Cfg.get().port() + '/video';
    this.log('服务已启动 ' + this.addr);

    let camOk: boolean = false;
    if (this.useCamera) {
      const at: abilityAccessCtrl.AtManager = abilityAccessCtrl.createAtManager();
      const res = await at.requestPermissionsFromUser(ctx, ['ohos.permission.CAMERA']);
      if (res.authResults.length > 0 && res.authResults[0] === 0) {
        camOk = await this.cam.open(ctx, this.server.hubRef(0));
      } else {
        this.log('相机权限被拒');
      }
    }
    let cam2Ok: boolean = false;
    if (camOk && Cfg.get().dual()) {
      this.cam2.onLog = (m: string) => {
        this.log('[副摄] ' + m);
      };
      cam2Ok = await this.cam2.open(ctx, this.server.hubRef(1), 1);
      this.log(cam2Ok ? '副摄已开（/video2）' : '副摄打不开，/video2 走测试图');
      if (!cam2Ok) {
        this.startTestPattern2();
      }
    }
    this.camNote = camOk ? (Cfg.get().dual() ? '双路采集' : '相机采集') : '测试图兜底';
    if (!camOk) {
      this.startTestPattern();
    }
    this.lastAt = Date.now();
    this.lastSent = this.server.sentFrames();
    this.statTimer = setInterval(() => {
      this.refreshStat();
    }, 1000);
  }

  startTestPattern(): void {
    if (this.genTimer >= 0) {
      return;
    }
    const hub: FrameHub = this.server.hubRef(0);
    this.genTimer = setInterval(() => {
      this.tick++;
      const rgba: Uint8Array = TestPattern.render(PW, PH, this.tick);
      JpegEncoder.packRgba(rgba, PW, PH, 70).then((buf: ArrayBuffer) => {
        hub.set(buf);
      }).catch(() => {
      });
    }, 66);
  }

  startTestPattern2(): void {
    const hub: FrameHub = this.server.hubRef(1);
    let t: number = 0;
    setInterval(() => {
      t++;
      const rgba: Uint8Array = TestPattern.render(640, 360, t + 500);
      JpegEncoder.packRgba(rgba, 640, 360, 65).then((buf: ArrayBuffer) => {
        hub.set(buf);
      }).catch(() => {
      });
    }, 100);
  }

  async toggleMic(): Promise<void> {
    const ctx: common.UIAbilityContext = getContext(this) as common.UIAbilityContext;
    if (this.micOn) {
      await Mic.get().stop();
      this.micOn = false;
      this.log('麦克风已关');
      return;
    }
    const at: abilityAccessCtrl.AtManager = abilityAccessCtrl.createAtManager();
    const res = await at.requestPermissionsFromUser(ctx, ['ohos.permission.MICROPHONE']);
    if (res.authResults.length === 0 || res.authResults[0] !== 0) {
      this.log('麦克风权限被拒');
      return;
    }
    Mic.get().onLog = (m: string) => {
      this.log('[麦克风] ' + m);
    };
    this.micOn = await Mic.get().start(ctx);
  }

  stopTestPattern(): void {
    if (this.genTimer >= 0) {
      clearInterval(this.genTimer);
      this.genTimer = -1;
    }
  }

  refreshStat(): void {
    this.clients = this.server.clientCount();
    this.audioClients = this.server.audioCount();
    const sent: number = this.server.sentFrames();
    const t: number = Date.now();
    const dt: number = (t - this.lastAt) / 1000;
    if (dt > 0) {
      this.fps = Math.round((sent - this.lastSent) / dt);
    }
    this.lastSent = sent;
    this.lastAt = t;
  }

  async stopAll(): Promise<void> {
    this.stopTestPattern();
    await this.cam2.close();
    await Mic.get().stop();
    this.micOn = false;
    if (this.statTimer >= 0) {
      clearInterval(this.statTimer);
      this.statTimer = -1;
    }
    await this.cam.close();
    await this.server.stop();
    this.running = false;
    this.clients = 0;
    this.fps = 0;
    this.addr = '--';
    this.log('服务已停止');
  }

  build() {
    Column() {
      Text('CamStream · 鸿蒙端')
        .fontSize(22).fontWeight(FontWeight.Bold).fontColor('#e8edf3')
        .margin({ top: 16, bottom: 2 })
      Text('局域网 MJPEG 服务端 · v0.2.0 全路由移植')
        .fontSize(12).fontColor('#7f8b9c').margin({ bottom: 12 })

      Column() {
        Row() {
          Text(this.running ? '运行中' : '已停止')
            .fontSize(13).fontColor(this.running ? '#4bbf8a' : '#7f8b9c')
          Blank()
          Text(this.camNote).fontSize(12).fontColor('#7f8b9c')
        }.width('100%').margin({ bottom: 8 })

        Text(this.addr).fontSize(13).fontColor('#4f9cf2').width('100%')
        Text('控制台 /console · 单帧 /snapshot · 第二路 /video2')
          .fontSize(11).fontColor('#6b7684').width('100%').margin({ top: 4 })

        Row() {
          Text('拉流 ' + this.clients).fontSize(12).fontColor('#9aa6b6')
          Text('  |  ').fontSize(12).fontColor('#3a434f')
          Text('出帧 ' + this.fps + ' fps').fontSize(12).fontColor('#9aa6b6')
          Text('  |  ').fontSize(12).fontColor('#3a434f')
          Text('TLS ' + (this.tlsOn ? '12569' : '关')).fontSize(12)
            .fontColor(this.tlsOn ? '#4bbf8a' : '#7f8b9c')
          Blank()
          Text('配对码 ' + this.pair).fontSize(12).fontColor('#e0a458')
        }.width('100%').margin({ top: 8 })
      }
      .padding(14)
      .width('92%')
      .backgroundColor('#171b21')
      .borderRadius(14)
      .border({ width: 1, color: '#2a323c' })

      Row() {
        Button(this.running ? '停止服务' : '启动服务')
          .layoutWeight(1)
          .backgroundColor(this.running ? '#e0685f' : '#e0a458')
          .fontColor('#141414')
          .onClick(() => {
            if (this.running) {
              this.stopAll();
            } else {
              this.startAll();
            }
          })
        Button('生成配对码')
          .layoutWeight(1)
          .margin({ left: 10 })
          .backgroundColor('#232b35')
          .fontColor('#cdd6e0')
          .onClick(() => {
            this.pair = PairCode.issue();
            this.log('新配对码 ' + this.pair + '（10 分钟内有效）');
          })
      }
      .width('92%')
      .margin({ top: 12 })

      Row() {
        Button(this.micOn ? '麦克风：开' : '麦克风：关')
          .layoutWeight(1)
          .backgroundColor('#232b35')
          .fontColor(this.micOn ? '#4bbf8a' : '#cdd6e0')
          .onClick(() => {
            this.toggleMic();
          })
        Text('音频 ' + this.audioClients).fontSize(12).fontColor('#9aa6b6').margin({ left: 10 })
      }
      .width('92%')
      .margin({ top: 10 })

      Row() {
        Button(this.useCamera ? '源：相机' : '源：测试图')
          .layoutWeight(1)
          .backgroundColor('#232b35')
          .fontColor('#cdd6e0')
          .onClick(() => {
            if (this.running) {
              promptAction.showToast({ message: '先停止服务再换源' });
              return;
            }
            this.useCamera = !this.useCamera;
            this.camNote = this.useCamera ? '相机（未启动）' : '测试图';
          })
        Button(Cfg.get().dual() ? '双路：开' : '双路：关')
          .layoutWeight(1)
          .margin({ left: 10 })
          .backgroundColor('#232b35')
          .fontColor('#cdd6e0')
          .onClick(() => {
            const on: boolean = !Cfg.get().dual();
            Cfg.get().setDual(on);
            this.log('双路采集 ' + (on ? '开启' : '关闭'));
          })
      }
      .width('92%')
      .margin({ top: 10 })

      Text('未配对客户端取流会弹授权框；25 秒不选按拒绝处理')
        .fontSize(11).fontColor('#6b7684').width('92%').margin({ top: 10 })

      Scroll() {
        Column() {
          ForEach(this.logs, (item: string) => {
            Text(item).fontSize(11).fontColor('#8b96a5').width('100%').margin({ bottom: 3 })
          }, (item: string) => item)
        }.width('100%').alignItems(HorizontalAlign.Start)
      }
      .layoutWeight(1)
      .width('92%')
      .margin({ top: 12, bottom: 12 })
      .padding(10)
      .backgroundColor('#11161c')
      .borderRadius(10)
    }
    .width('100%')
    .height('100%')
    .backgroundColor('#0f1114')
  }
}
