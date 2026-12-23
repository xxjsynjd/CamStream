/**
 * 最新一帧的 JPEG 与帧序号。采集端往里塞，HTTP 端按 seq 判断有没有新帧。
 */
export class FrameHub {
  private jpeg: ArrayBuffer | null = null;
  private counter: number = 0;
  private lastAt: number = 0;

  set(buf: ArrayBuffer): void {
    this.jpeg = buf;
    this.counter++;
    this.lastAt = Date.now();
  }

  latest(): ArrayBuffer | null {
    return this.jpeg;
  }

  seq(): number {
    return this.counter;
  }

  has(): boolean {
    return this.jpeg !== null;
  }

  lastFrameAt(): number {
    return this.lastAt;
  }
}
