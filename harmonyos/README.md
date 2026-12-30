# CamStream · HarmonyOS 端（v0.1.0）

手机当摄像头、局域网推 MJPEG，让现有的 OBS 插件 `remote-camera` 直接拉流。
**不移植**安卓端的 HTTPS/证书指纹、配对码、CamManifest、ACL、音频 —— 这一版只做「采集 + 推流」最小闭环。

## 接口

| 路径 | 行为 |
| --- | --- |
| `/video` | `multipart/x-mixed-replace; boundary=frame`，每帧 `Content-Type: image/jpeg` + `Content-Length` |
| `/api/*` | `{"ok":true,"ver":"hos-0.1.0"}` |
| `/cameras` | `{"ok":true,"cameras":[]}` |

报文格式与 `android/.../HttpServer.java` 逐字节一致：响应头 `HTTP/1.0 200 OK` / `Cache-Control: no-store` / `Connection: close`，帧分隔 `--frame\r\n`。
带 `Content-Length` 是硬要求：OBS 插件 `rc_drain_jpegs` 优先按长度切帧，退回 SOI/EOI 扫描会被 JPEG 内嵌 Exif 缩略图切坏。

端口固定 **12568**（明文）。默认 960×540 测试图；切到「相机」后走相机档位里最大的 YUV420 档。

## 编译

```bash
bash ../build.sh .            # 或 /home/user/Doubao/chats/.../harmonyos/build.sh <此目录>
# 产物 entry/build/default/outputs/default/entry-default-unsigned.hap
```

工具链 Ohos_sdk_public 5.1.0.125 / API 18、hvigor 5.18.5。


## v0.2.0 全量移植（对照安卓 HttpServer.java）

安卓端的四道闸门与服务端逻辑已按 1:1 语义搬到 ArkTS，不再是「只翻最后一公里」：

| 安卓类 | 鸿蒙类 | 说明 |
|---|---|---|
| `Config.java` | `core/Cfg.ets` | preferences 库 `camstream`，port/camera/dual/preset/quality/maxFps/devName/passhash/consolehash |
| `CamManifest.java` | `security/CamManifest.ets` | 沙箱私有文件 `cammanifest.xml`；**不搬 AES/CTR 加密层**（鸿蒙侧他人本就不可读该目录，安全边界等价，少一份密钥管理） |
| `AppId.java` | `security/AppId.ets` | 包名归一化与匿名判定 |
| `PairStore.java` | `security/PairStore.ets` | `filesDir/pairs/<sha256(app) 前 16 hex>.key`，32 字节随机 |
| `SigCheck.java` | `security/SigCheck.ets` | `app\npath\nts\nnonce` 的 HMAC-SHA256；30 秒时间窗、nonce 600 秒防重放（上限 1024 淘汰最旧） |
| `Acl.java` | `security/Acl.ets` | preferences 库 `acl` + 内存 session，key=`ip\|UA 前 48 字\|appTag`，ALLOW/ONCE/DENY/UNKNOWN |
| `WebAuth.java` | `security/WebAuth.ets` | 24 字节 token，8 小时 TTL |
| `Rules.java` | `security/Rules.ets` | CIDR 地址匹配、`a-b` 端口区间、按 UA 认程序；落盘改为竖线分隔纯文本 |
| `AuthPrompt.java` | `security/AuthPrompt.ets` | `promptAction.showDialog` 三按钮（允许/仅本次/拒绝并拉黑），25 秒超时按拒绝 |
| `CamPair` | `security/PairCode.ets` | 6 位数字配对码，10 分钟有效，用掉即废 |
| `HttpServer.java` | `stream/HttpServer.ets` | 全路由 + 四道闸 + 双路 hub |
| `NoSignalFrame / DenyFrame` | `stream/Frames.ets` + `rawfile/*.jpg` | 占位帧预生成，运行期直读 |

已实现的路由：

```
/video /stream         第一路 MJPEG（manifest → 配对签名 → 站点规则 → 设备授权）
/video2 /stream2       第二路 MJPEG（需 dual 开启）
/snapshot /shot.jpg    单帧 JPEG（perm=snapshot）
/snapshot2             第二路单帧
/cameras /api/cameras
/api/manifest          用配对码换 manifest 原文
/api/pair              配对，返回 HMAC 密钥
/api/web/pair          网页配对换 token
/api/web/login         校验 token
/api/config            设备状态
/api/rules             站点规则只读导出
/api/log/stream        访问日志
/console               控制台页面（rawfile/console.html）
/privacy /licenses     隐私政策 / 开放源代码许可
```

四道闸与安卓一致，顺序不可换：没带 manifest 且无 web token → 打 `no_signal.jpg`；已配对的 app 签名不过 → 打 `denied.jpg`；
站点规则命中 DENY → `denied.jpg`；授权弹窗非 ALLOW → `denied.jpg`。

## v0.3.0 补的三块：TLS / 音频 / 双路

### HTTPS 12569 + 指纹 pinning（`stream/Tls.ets`）

- 证书在**首次启动时本机生成**（`stream/CertGen.ets`，纯 ArkTS 手写 DER：RSA2048 + PKCS#1 v1.5 SHA-256 自签，10 年），私钥只落应用私有目录 `files/tls/srv.key`，
  之后每次启动复用；**不再把 `rawfile/server.key` / `server.crt` 打进包里**，`tls-gen.sh` 已废弃。
  这样每台设备证书唯一，没人能靠解包拿到通用私钥来冒充服务端。
- 服务端 `socket.constructTLSSocketServerInstance()` 监听 12569，`protocols: TLSv1.2`。
- 指纹算法与安卓 `Tls.fingerprint` 同口径：PEM → DER → **SHA-256 小写无冒号**。指纹**每台设备不同、首次生成后固定**，
  运行时取 `/api/tls` 与 `/api/pair` 返回的 `tlsfp`，不要写死。
- 万一证书生成失败：TLS（12569）不启动、明文 12568 照常，控制台会打一行原因；不会再退回任何内置证书。
- 明文 12568 与 TLS 12569 共用同一套路由与四道闸，客户端用哪个都行。

### 音频 `/api/audio`（`cam/Mic.ets`）

- `AudioCapturer` 采 MIC，`48kHz / 双声道 / S16LE / RAW`，`on('readData')` 推环形缓冲（2 秒上限，溢出丢最旧）。
- 输出格式与安卓一致：`Content-Type: audio/L16;rate=48000;channels=2`，无 Content-Length，100ms 一块（19200 字节）持续写，缓冲空时补静音不断流。
- 权限：`ohos.permission.MICROPHONE`（user_grant，首页「麦克风」按钮触发申请）。不写 AudioRenderer，本机不出声。
- 闸门与安卓一致：私网直连放行（`192.168./10./172./127.0.0.1`），外网必须带 `x-web-token`。

### 双路采集

- `CameraSource.open(ctx, hub, index)`：index=0 优先后置，index=1 优先前置。
- 双路开启后第二路写入 `hubRef(1)`，`/video2` `/snapshot2` 走它；第二路打不开时用测试图兜底，不影响主路。

### 仍未移植

- 播放列表 / m3u / 本地媒体文件中转（安卓 `Player.java` `PlayerVideo.java` `Pcm.java` `M3u.java` `PlaylistStore.java`）。
- 用户体系与隐私开关（安卓 `Users.java` `PrivCfg.java`）、生物识别门（`BiometricGate.java`）。
- 控制台仍是精简版：状态 / 单帧 / 规则只读 / 日志，不含安卓那套完整编辑界面。

## 构建模式：上架必须 release

默认 `build.sh` 的 buildMode 是 `debug`，出来的包 `module.json` 里 `debug: true`，**这种包 AGC 正式发布不收**。上架用：

```bash
bash build.sh <工程目录> default release      # debug=false
bash check-release.sh dist/CamStream-x.y.z-appgallery.app   # 交付前自检，debug 非 False 直接退出 1
```

另需确认 `.p7b` 是**发布 Profile**（`"type":"release"`、`"app-distribution-type":"app_gallery"`、无 `device-ids`），调试 Profile 带设备白名单，发出去别人装不上。

## 装到真机

unsigned HAP 装不上 HarmonyOS NEXT 商用设备，需要 AGC 上申请的**调试证书 + .p7b profile**：

```bash
java -jar hap-sign-tool.jar sign-app \
  -keyAlias "<alias>" -signAlg "SHA256withECDSA" \
  -mode "localSign" -appCertFile "<cert>.cer" -profileFile "<profile>.p7b" \
  -inFile entry-default-unsigned.hap -keystoreFile "<store>.p12" \
  -outFile CamStream-0.1.0-signed.hap -keyPwd "<pwd>" -keystorePwd "<pwd>"
```

本机只能自签，商用设备不认自签证书。

## 已验证 / 未验证

- 已验证：工程编译通过，HAP 产出 95,088 B，模块声明 `INTERNET` / `GET_NETWORK_INFO` / `CAMERA`，页面与 `EntryAbility` 打包完整。
- **未验证（无鸿蒙真机）**：相机链路的实际取帧。怀疑点两处 —— `ImageReceiver` 能否作为 `VideoOutput` 的 sink、`createVideoOutput` 的 `VideoProfile.format` 与 `ImageReceiver` 的 `ImageFormat` 是否必须一致。任一步失败，界面日志会打印原因并自动退回测试图，不会白屏。
- 已知限制：`TCPSocketServer` 在 API 18 没有 `close()`，所以「停止服务」= 停止推流并断开所有客户端，监听句柄留在进程里；重启不需要重新占端口。
