# CamStream v1.6.75

## 修：OBS 画布全黑（关键）

插件侧日志一直「正常」——画面亮度 80–108/255、20–24 fps、坏帧 0、混音器电平在跳，但 OBS 画布永远全黑。加了一条诊断日志后问题一眼看清：

```
[remote-camera] 输出被跳过：源=有 已销毁=0（累计输出 0）
```

源指针有效、源也没销毁，却被判成「不能输出」。根因是把函数返回值 `ok` 当成了「能不能输出」的开关：

- `rc_push_jpeg()` 里 `bool ok = false;`
- `ok = true` 写在整张图解码完、也就是函数最后一行
- 而 `obs_source_output_video()` 的判断是 `if (ok)`，发生在解码中途

于是解码成功 → 走到输出判断时 `ok` 仍是 false → **每一帧都被静默丢弃** → 函数照常返回 true。看起来哪儿都对，画面就是黑的。

现在改用独立标志：

```c
bool can_output = (src && !ctx->doomed);
if (can_output) {
    obs_source_output_video(src, frame);
    ctx->out_frames++;
}
```

修好后实测：`[OUT] 累计输出 424 → 467 次` 持续递增，画布正常出图（320x240，19–21 fps，约 1.8 MB/s）。

## 新：插件属性页配对码

源属性里新增：

- **配对码**文本框（手机 APP 里的 6 位数字，填好点确定即自动配对）
- **立即配对**按钮（用已保存的配对码重配一次）

配对走服务端 `GET /api/pair?app=<id>&pair=<6位码>`，用系统 `curl -k` 取回三行：

```
app=<APP ID>
key=<base64 32 字节>
cert=<SHA-256 指纹>
```

写入 `apppair.txt` 后自动把 `url` / `audio_url` 切到 `https://<host>:8080/video`。这样 HTTPS 不再是死路——此前 `apppair.txt` 缺 `cert=` 行时，插件会自己拒绝建链，只能退到 8079 明文口。

## 修：APP 主界面按钮被挤出屏幕

手机 APP 主界面是一个没有滚动容器的竖 `LinearLayout`，控件堆到 23 个，总高早超过一屏，靠后的「生成配对码」等按钮被直接裁掉，看着就像「按钮不见了」。

- 整个界面套上 `ScrollView`，上下滑动可取到全部控件
- 配对码从 Toast 改成 **AlertDialog 大字号显示**（44sp 金色数字、可长按选中、带「复制」按钮）——Toast 只亮 3.5 秒，6 位数字经常没看清就消失
- 按钮文案改为「生成配对码（清单 / OBS 插件 / 网页通用）」，因为这个码在 `CamManifest`、`/api/pair`、`/api/web/pair` 三处通用

## 其他

- `[OUT]` 统计行每秒打印累计输出次数与 OBS 侧实际宽高，黑屏类问题一眼可辨
- 输出被跳过时按 2 秒限流打错误日志，附源指针状态与销毁标志

## 资产

- `CameraStreamingService-1.6.75.apk`（137 KB，versionCode 82，签名 SHA-1 `bff7221faa7e9334f4f7ea31f44fa2ec4d20e0ff`）
- `remote-camera-termux-aarch64.so`（Termux/OBS aarch64 插件）

安装：`cp remote-camera-termux-aarch64.so $PREFIX/lib/obs-modules/core/remote-camera.so && chmod 755`，同时覆盖 `$PREFIX/lib/obs-plugins/remote-camera.so`（OBS 实际加载的是前一份）。
