import audio from '@ohos.multimedia.audio';
import common from '@ohos.app.ability.common';

/**
 * 手机麦克风（对应安卓 Mic.java）：AudioCapturer 采 MIC → 48k/双声道/16bit LE 环形缓冲，
 * 由 HttpServer 的 /api/audio 按 50ms 一块（19200 字节）吐给 OBS。
 * 和安卓一样：绝不写 AudioRenderer，声音只走网络，本机扬声器不发声。
 */
export class Mic {
  static readonly RATE: number = 48000;
  static readonly CH: number = 2;
  private static inst: Mic | null = null;

  private cap: audio.AudioCapturer | null = null;
  private q: Array<ArrayBuffer> = [];
  private qBytes: number = 0;
  private maxBytes: number = Mic.RATE * Mic.CH * 2 * 2;
  private running: boolean = false;
  onLog: (s: string) => void = (s: string) => {};

  static get(): Mic {
    if (Mic.inst === null) {
      Mic.inst = new Mic();
    }
    return Mic.inst;
  }

  static isOn(): boolean {
    return Mic.inst !== null && Mic.inst.running;
  }

  running_(): boolean {
    return this.running;
  }

  async start(ctx: common.UIAbilityContext): Promise<boolean> {
    if (this.running) {
      return true;
    }
    try {
      const opts: audio.AudioCapturerOptions = {
        streamInfo: {
          samplingRate: audio.AudioSamplingRate.SAMPLE_RATE_48000,
          channels: audio.AudioChannel.CHANNEL_2,
          sampleFormat: audio.AudioSampleFormat.SAMPLE_FORMAT_S16LE,
          encodingType: audio.AudioEncodingType.ENCODING_TYPE_RAW
        },
        capturerInfo: {
          source: audio.SourceType.SOURCE_TYPE_MIC,
          capturerFlags: 0
        }
      };
      const cap: audio.AudioCapturer = await audio.createAudioCapturer(opts);
      cap.on('readData', (buf: ArrayBuffer) => {
        this.push(buf);
      });
      await cap.start();
      this.cap = cap;
      this.running = true;
      this.q = [];
      this.qBytes = 0;
      this.onLog('麦克风已开启（48kHz 双声道 16bit，走 /api/audio）');
      return true;
    } catch (e) {
      this.onLog('麦克风启动失败：' + JSON.stringify(e));
      return false;
    }
  }

  async stop(): Promise<void> {
    this.running = false;
    const c: audio.AudioCapturer | null = this.cap;
    this.cap = null;
    if (c !== null) {
      try {
        await c.stop();
        await c.release();
      } catch (e) {
      }
    }
    this.q = [];
    this.qBytes = 0;
  }

  private push(buf: ArrayBuffer): void {
    if (!this.running) {
      return;
    }
    this.q.push(buf);
    this.qBytes += buf.byteLength;
    while (this.qBytes > this.maxBytes && this.q.length > 1) {
      const old: ArrayBuffer | undefined = this.q.shift();
      if (old !== undefined) {
        this.qBytes -= old.byteLength;
      }
    }
  }

  /** 取 n 字节；缓冲不够用静音补齐，绝不让客户端断流 */
  read(n: number): Uint8Array {
    const out: Uint8Array = new Uint8Array(n);
    let off: number = 0;
    while (off < n && this.q.length > 0) {
      const head: ArrayBuffer = this.q[0];
      const src: Uint8Array = new Uint8Array(head);
      const need: number = n - off;
      const take: number = src.byteLength < need ? src.byteLength : need;
      out.set(src.subarray(0, take), off);
      off += take;
      this.qBytes -= take;
      if (take === src.byteLength) {
        this.q.shift();
      } else {
        this.q[0] = src.buffer.slice(take);
      }
    }
    return out;
  }
}
