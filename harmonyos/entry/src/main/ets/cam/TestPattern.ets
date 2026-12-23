/**
 * 无相机时的测试图：斜向滚动的橙条 + 100px 网格 + 竖向渐变。
 * 一眼能看出「流在动、没撕裂、宽高比对不对」。
 */
export class TestPattern {
  static render(w: number, h: number, tick: number): Uint8Array {
    const out: Uint8Array = new Uint8Array(w * h * 4);
    const bar: number = (tick * 12) % w;
    for (let j = 0; j < h; j++) {
      const gy: number = Math.floor(255 * j / h);
      for (let i = 0; i < w; i++) {
        const gx: number = Math.floor(255 * i / w);
        let r: number = 18 + Math.floor(gy * 0.30);
        let g: number = 26 + Math.floor(gx * 0.24);
        let b: number = 38;
        const d: number = Math.abs((i + Math.floor(j * 0.6)) % w - bar);
        if (d < 26) {
          r = 230;
          g = 170;
          b = 90;
        }
        if (i % 100 === 0 || j % 100 === 0) {
          r = 88;
          g = 98;
          b = 118;
        }
        const p: number = (j * w + i) * 4;
        out[p] = r;
        out[p + 1] = g;
        out[p + 2] = b;
        out[p + 3] = 255;
      }
    }
    return out;
  }
}
