import image from '@ohos.multimedia.image';

/**
 * 把 RGBA 缓冲压成 JPEG。鸿蒙 ArkTS 没有直接给相机帧的 JPEG 出口，
 * 统一走 PixelMap + ImagePacker，测试图和相机帧共用这一条。
 */
export class JpegEncoder {
  static async packRgba(rgba: Uint8Array, w: number, h: number, quality: number): Promise<ArrayBuffer> {
    const opts: image.InitializationOptions = {
      size: { width: w, height: h },
      srcPixelFormat: image.PixelMapFormat.RGBA_8888,
      editable: false
    };
    const pm: image.PixelMap = await image.createPixelMap(rgba.buffer as ArrayBuffer, opts);
    const packer: image.ImagePacker = image.createImagePacker();
    const opt: image.PackingOption = { format: 'image/jpeg', quality: quality };
    const out: ArrayBuffer = await packer.packing(pm, opt);
    packer.release();
    pm.release();
    return out;
  }

  /**
   * 通用 YUV → RGBA：按每平面实际 stride / pixelStride 采样，
   * 兼容 I420（pixelStride=1）和 NV21 半平面（pixelStride=2）两种排布。
   */
  static yuvToRgba(y: Uint8Array, yStride: number, yPix: number,
    u: Uint8Array, uStride: number, uPix: number,
    v: Uint8Array, vStride: number, vPix: number,
    w: number, h: number): Uint8Array {
    const out: Uint8Array = new Uint8Array(w * h * 4);
    for (let j = 0; j < h; j++) {
      const yRow: number = j * yStride;
      const cRowU: number = Math.floor(j / 2) * uStride;
      const cRowV: number = Math.floor(j / 2) * vStride;
      for (let i = 0; i < w; i++) {
        const yv: number = y[yRow + i * yPix];
        const ci: number = Math.floor(i / 2);
        const uv: number = u[cRowU + ci * uPix] - 128;
        const vv: number = v[cRowV + ci * vPix] - 128;
        let r: number = yv + ((1436 * vv) >> 10);
        let g: number = yv + ((-352 * uv - 731 * vv) >> 10);
        let b: number = yv + ((1815 * uv) >> 10);
        r = r < 0 ? 0 : (r > 255 ? 255 : r);
        g = g < 0 ? 0 : (g > 255 ? 255 : g);
        b = b < 0 ? 0 : (b > 255 ? 255 : b);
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
