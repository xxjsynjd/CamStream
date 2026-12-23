import camera from '@ohos.multimedia.camera';
import image from '@ohos.multimedia.image';
import common from '@ohos.app.ability.common';
import { JpegEncoder } from './JpegEncoder';
import { FrameHub } from '../stream/FrameHub';

/**
 * 相机 → ImageReceiver → YUV → JPEG → FrameHub。
 * 这条链路没在真机上验过；任何一步失败都由调用方回退到测试图。
 */
export class CameraSource {
  private receiver: image.ImageReceiver | null = null;
  private session: camera.VideoSession | null = null;
  private input: camera.CameraInput | null = null;
  private output: camera.VideoOutput | null = null;
  private running: boolean = false;
  private busy: boolean = false;
  private w: number = 1280;
  private h: number = 720;
  private hub: FrameHub | null = null;
  onLog: (s: string) => void = (s: string) => {};

  async open(ctx: common.UIAbilityContext, hub: FrameHub, index: number = 0): Promise<boolean> {
    this.hub = hub;
    try {
      const mgr: camera.CameraManager = camera.getCameraManager(ctx);
      const list: Array<camera.CameraDevice> = mgr.getSupportedCameras();
      if (list.length === 0) {
        this.onLog('没有可用相机');
        return false;
      }
      const dev: camera.CameraDevice = CameraSource.pick(list, index);
      const cap: camera.CameraOutputCapability =
        mgr.getSupportedOutputCapability(dev, camera.SceneMode.NORMAL_VIDEO);

      let profile: camera.VideoProfile | null = null;
      for (const p of cap.videoProfiles) {
        if (p.format === camera.CameraFormat.CAMERA_FORMAT_YUV_420_SP) {
          if (profile === null || (p.size.width * p.size.height > profile.size.width * profile.size.height)) {
            profile = p;
          }
        }
      }
      if (profile === null) {
        this.onLog('没有 YUV420 视频档位');
        return false;
      }
      this.w = profile.size.width;
      this.h = profile.size.height;
      this.onLog('档位 ' + this.w + 'x' + this.h);

      const fmt: image.ImageFormat = image.ImageFormat.YCBCR_422_SP;
      const recv: image.ImageReceiver = image.createImageReceiver({ width: this.w, height: this.h }, fmt, 8);
      const surfaceId: string = await recv.getReceivingSurfaceId();

      this.receiver = recv;
      this.output = mgr.createVideoOutput(profile, surfaceId);
      this.input = mgr.createCameraInput(dev);
      await this.input.open();

      const sess: camera.VideoSession = mgr.createSession<camera.VideoSession>(camera.SceneMode.NORMAL_VIDEO);
      sess.beginConfig();
      sess.addInput(this.input);
      sess.addOutput(this.output);
      await sess.commitConfig();
      await sess.start();
      this.session = sess;

      recv.on('imageArrival', () => {
        this.pull();
      });
      this.running = true;
      return true;
    } catch (e) {
      this.onLog('相机启动失败：' + JSON.stringify(e));
      await this.close();
      return false;
    }
  }

  /** 第一路优先后置；第二路优先前置（对应安卓双采集的主/副摄分工） */
  static pick(list: Array<camera.CameraDevice>, index: number): camera.CameraDevice {
    const back: Array<camera.CameraDevice> = [];
    const front: Array<camera.CameraDevice> = [];
    for (const d of list) {
      if (d.cameraPosition === camera.CameraPosition.CAMERA_POSITION_BACK) {
        back.push(d);
      } else if (d.cameraPosition === camera.CameraPosition.CAMERA_POSITION_FRONT) {
        front.push(d);
      }
    }
    if (index === 0) {
      if (back.length > 0) {
        return back[0];
      }
      return list[0];
    }
    if (front.length > 0) {
      return front[0];
    }
    if (list.length > 1) {
      return list[1];
    }
    return list[list.length - 1];
  }

  private async pull(): Promise<void> {
    if (this.busy || !this.running || this.receiver === null || this.hub === null) {
      return;
    }
    this.busy = true;
    const recv: image.ImageReceiver = this.receiver;
    try {
      const img: image.Image = await recv.readNextImage();
      const yc: image.Component = await img.getComponent(image.ComponentType.YUV_Y);
      const uc: image.Component = await img.getComponent(image.ComponentType.YUV_U);
      const vc: image.Component = await img.getComponent(image.ComponentType.YUV_V);
      const rgba: Uint8Array = JpegEncoder.yuvToRgba(
        new Uint8Array(yc.byteBuffer), yc.rowStride, yc.pixelStride,
        new Uint8Array(uc.byteBuffer), uc.rowStride, uc.pixelStride,
        new Uint8Array(vc.byteBuffer), vc.rowStride, vc.pixelStride,
        this.w, this.h);
      const jpeg: ArrayBuffer = await JpegEncoder.packRgba(rgba, this.w, this.h, 72);
      const hub: FrameHub = this.hub;
      hub.set(jpeg);
      img.release();
    } catch (e) {
      this.onLog('取帧失败：' + JSON.stringify(e));
    }
    this.busy = false;
  }

  async close(): Promise<void> {
    this.running = false;
    try {
      if (this.session !== null) {
        await this.session.stop();
        this.session.release();
        this.session = null;
      }
      if (this.input !== null) {
        await this.input.close();
        this.input = null;
      }
      if (this.output !== null) {
        this.output.release();
        this.output = null;
      }
      if (this.receiver !== null) {
        await this.receiver.release();
        this.receiver = null;
      }
    } catch (e) {
    }
  }

  isRunning(): boolean {
    return this.running;
  }
}
