import common from '@ohos.app.ability.common';

/** 占位帧（对应安卓 NoSignalFrame / DenyFrame）：构建期生成好的 JPEG，运行期直接吐 */
export class Frames {
  private static noSignal: ArrayBuffer | null = null;
  private static denied: ArrayBuffer | null = null;

  static init(ctx: common.UIAbilityContext): void {
    try {
      const a: Uint8Array = ctx.resourceManager.getRawFileContentSync('no_signal.jpg');
      Frames.noSignal = a.buffer.slice(0) as ArrayBuffer;
    } catch (e) {
      Frames.noSignal = null;
    }
    try {
      const b: Uint8Array = ctx.resourceManager.getRawFileContentSync('denied.jpg');
      Frames.denied = b.buffer.slice(0) as ArrayBuffer;
    } catch (e) {
      Frames.denied = null;
    }
  }

  static noSignalJpeg(): ArrayBuffer | null {
    return Frames.noSignal;
  }

  static deniedJpeg(): ArrayBuffer | null {
    return Frames.denied;
  }
}
