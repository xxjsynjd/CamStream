# CamStream

> 作者：**沈诗淳**（GitHub [`xxjsynjd`](https://github.com/xxjsynjd)）· 全网 ID「信息技术疑难解答」· 2006 年生 · 江苏商贸职业学院

把一台 Android 设备变成局域网里的网络摄像头，OBS 直接当视频源用。

> 隐私政策：[网页版](https://xxjsynjd.github.io/CamStream/privacy.html) · [源码 docs/privacy.md](docs/privacy.md) · [English](docs/privacy-en.md)

同时它是**一套反电诈工具**：专门用来堵「把别人手机当自己的摄像头」这条链——骗子诱导受害者在设备上装个「投屏 / 摄像头共享」App，然后把远端的活体画面当成本人去过人脸核验。CamStream 从 1.6.34 起把这条链拆成了五道关：清单密文、配对码、请求签名、TLS + 证书指纹 pinning、APP 用户态身份。任何一环对不上，取到的都是 `No Signal`，不是画面。

两条链路自己实现，不依赖 IP Webcam、mjpg-streamer 这类现成服务端：

- **CamStream.apk** —— Android 端服务端。Camera2 持续出帧，内置 HTTP 数据面（MJPEG）和管理面（网页控制台）。
- **remote-camera.so** —— OBS 插件。拉 `http://`（MJPEG）或 `tcp://`（长度前缀裸帧），解码成 BGRA 送进 OBS，属性面板里能直接改服务端参数。

```
Android (CamStream.apk)                 OBS (remote-camera.so)
┌───────────────────────┐              ┌────────────────────────┐
│ Camera2 会话           │  JPEG 帧     │ 取流线程 → libjpeg 解码 │
│  ├ YUV_420_888 → NV21 │ ──────────▶  │  → BGRA → OBS 画布      │
│  └ JPEG (HAL 直出)     │   HTTP/TCP   │                        │
│ HTTP 服务 :12569       │              │ 属性面板 → /api/config  │
└───────────────────────┘              └────────────────────────┘
```

## 快速开始

1. 装 `dist/CamStream-1.5.apk`，授予相机权限（想按作者方式落日志，再授「所有文件访问权限」）。
2. 打开 App 点「启动服务」，界面会给出地址，例如 `http://192.168.1.20:12569/video`。
3. 浏览器打开 `http://<ip>:12569/` 可以先确认画面。
4. OBS 里「来源 → ＋ → 远端摄像头（网络取流）」，地址填上一步那个 `/video`。
5. 同一台机器上跑的话，用 `http://127.0.0.1:12569/video` 最稳，不受 IP 变化影响。

## 各平台怎么装

| 平台 | 文件 | 放到哪 |
|---|---|---|
| Termux（Android） | 按下方命令自行编译（`mbedtls` 已随 pkg 安装） | `$PREFIX/lib/obs-modules/core/remote-camera.so` |
| Linux x86_64 | CI 产物（Actions → `remote-camera-linux-x86_64`） | `~/.config/obs-studio/plugins/remote-camera/bin/64bit/remote-camera.so` |
| Linux aarch64 | CI 产物（Actions → `remote-camera-linux-arm64`） | 同上 |
| Windows x64 | `remote-camera-windows-x64.dll` | `%ProgramData%\obs-studio\plugins\remote-camera\bin\64bit\remote-camera.dll` |
| macOS（Intel + Apple Silicon 通用） | CI 产物（Actions → `remote-camera-macos`） | `~/Library/Application Support/obs-studio/plugins/remote-camera/bin/remote-camera.so` |

macOS 版**不需要 Mac**：用 zig 自带 Darwin libc/ld64 交叉出 Mach-O，`-undefined dynamic_lookup` 让 `obs_*` 留到运行期由 OBS 解析，两条架构再用 `macho-fat.py` 拼 universal，最后 rcodesign 做 ad-hoc 签名（Apple Silicon 强制要求）。整条链在 Linux/Termux 上跑，脚本见 `obs-plugin/macbuild/build-mac.sh`。

Windows 版是用 llvm-mingw 交叉编译的，导入库由 `dlltool` 按 `obs-plugin/winbuild/obs.def` 生成，导出只留模块入口。构建细节见 `obs-plugin/winbuild/README.md`。

Linux 的两个二进制由 GitHub Actions 在本仓库 CI 里编出（`libobs-dev` + `libjpeg`），跨发行版加载的前提是 OBS 版本 ABI 兼容。

**Windows / macOS 不想编译插件**：用 OBS 自带的「浏览器源」也能收流，把 `dist/camstream-browser.html` 填进浏览器源地址，末尾加参数即可，例如

```
file:///C:/CamStream/camstream-browser.html?s=http://192.168.1.20:12569/video
```

这个页面做了断流退避重连，宽高在浏览器源里设 1920×1080。代价是没有属性面板那组服务端控制，改参数得走网页控制台。

## 插件属性面板

除地址、解码缩放、读超时外，还有一组「服务端」下拉，直接调 App 的 `/api/config`：摄像头、分辨率、JPEG 质量、采集模式、帧率上限、画面方向。

每项首项是「保持不变」，选完会自动复位。它不会去回读服务端状态，所以不会覆盖你在网页端调好的值。改动会让服务端重启采集，画面断一两秒后插件自动重连。

## HTTP 接口

| 路径 | 说明 |
|---|---|
| `/` | 管理控制台（深色卡片式，实时预览 + 状态 + 参数） |
| `/video`、`/stream` | MJPEG 流，`multipart/x-mixed-replace` |
| `/snapshot`、`/shot.jpg` | 单张 JPEG |
| `/api/status` | 状态 JSON：分辨率、帧率、在线客户端、模式、方向、运行时长 |
| `/api/config?key=value` | 改参数：`cam` `preset` `quality` `mode` `fps` `rot` `port` |
| `/api/log` | 日志尾部（含日志文件绝对路径） |

`tcp://` 模式帧格式：`[4 字节大端长度][JPEG 数据]`，循环粘包。插件两种都支持，App 目前只开 HTTP。

## 踩过的坑

**Camera2 `ERROR_CAMERA_DEVICE(4)`**：把 JPEG 输出塞进 `TEMPLATE_RECORD` 的重复请求，部分 HAL 会直接报 4 并关设备，表现为相机指示灯亮一下就灭、一帧都拿不到。正确做法是 `YUV_420_888` + `TEMPLATE_PREVIEW`，取帧后自己转 NV21 再压缩；要用 HAL 直出 JPEG，就必须走 `TEMPLATE_PREVIEW` 并用 `JPEG_ORIENTATION` 旋转。

**方向**：传感器朝向和显示朝向不一致，`SENSOR_ORIENTATION` 常见 90/270。本项目在 NV21 阶段就按角度旋转，网页、快照、OBS 三处方向自然一致，不用各个客户端单独扭。

**比 Termux:API 相机流畅**：`termux-camera-photo` 每次都是一次进程启动 + 落盘 + 读取，帧率被卡在个位数；这里是持续会话直接取内存帧，实测 1080p / 15fps / 单帧 147KB。

## 构建

**App**（不需要 gradle，五步命令行打包）

```bash
cd android
bash gen-keystore.sh            # 首次：生成自签证书
JAVA_HOME=~/jdk17 ANDROID_HOME=~/android-sdk bash build.sh
# 产出 out/CamStream-1.5.apk
```

需要 JDK 17 + Android SDK 34（build-tools 34.0.0、platforms;android-34）。链路是 aapt2 → javac → d8 → zipalign → apksigner，不联网拉依赖。

**OBS 插件**

推荐放进 OBS 源码树编译：

```bash
cp -r obs-plugin ~/obs-studio/plugins/remote-camera
# 在 obs-studio/plugins/CMakeLists.txt 里加 add_subdirectory(remote-camera)
cmake -S ~/obs-studio -B ~/obs-build -DENABLE_REMOTE_CAMERA=ON
cmake --build ~/obs-build --target remote-camera
```

需要 libobs 头文件、libjpeg。Termux 下这套（OBS 33.0.3 + aarch64）是实际验证过的组合。

## 配对自证（可选）

服务端 1.6.37 起支持「APP 配对」：配对过的 APP 每次请求必须带 `X-App-Id` + `X-App-Sig`
（HMAC-SHA256，覆盖 `app|path|ts|nonce`，30 秒窗口、nonce 一次性）。没配对就跟以前一样走人工授权。

**步骤**

1. 手机 APP 界面点「生成权限清单配对码」，拿到 6 位数字（10 分钟、一次、错 5 次作废）
2. 在插件所在设备上执行一条命令，把服务端返回的 `app=... / key=...` 直接存成配对文件

```bash
# 同一个设备上采集（Termux）
mkdir -p ~/.config/obs-studio/plugins/remote-camera
curl -s "http://127.0.0.1:8080/api/pair?app=remote-camera/pad&pair=123456" \
  > ~/.config/obs-studio/plugins/remote-camera/apppair.txt
```

```powershell
# Windows：换成手机/平板的局域网 IP
curl.exe -s "http://192.168.1.20:8080/api/pair?app=remote-camera/pc&pair=123456" ^
  -o "%APPDATA%\obs-studio\plugins\remote-camera\apppair.txt"
```

3. 重启 OBS，之后每次请求自动带签名。日志里能看到「已加载配对身份：remote-camera/pc」。

**注意**：签名对时间敏感（±30 秒），手机和插件的系统时间要一致；`app=` 一旦配对就固定，
改了名字要重新配对（`/sdcard/CamStream/pairs/` 里是按 app 名哈希的文件）。

## TLS 与证书指纹 pinning（1.6.38 起）

服务端主端口默认就是 HTTPS。证书**由 App 首次启动时在本机生成**（`CertGen.java`，RSA2048 + 自签，私钥只落 APP 私有目录 `files/tls/srv.pk8`），APK 里**不再夹带任何证书或私钥**——每台设备一张、互不相同，谁解包也拿不到能冒充服务端的私钥。证书 SHA-256 在配对响应里以 `cert=` 下发，插件只认这一张，自签同样能挡住同网段的 ARP 欺骗与中间人。

```bash
# 拿服务端证书指纹（和配对响应里的 cert= 是同一个值）
camctl fingerpoint                 # → cert=72c29ab6...
curl -sk https://192.168.1.20:12569/api/fingerprint
```

端口拓扑：

| 端口 | 协议 | 用途 |
|---|---|---|
| 12569 | **HTTPS** | 浏览器、camctl、签名版插件（默认） |
| 12568 | HTTP | 兼容旧版插件的过渡口，升级完可以不放行 |

`apppair.txt` 里除了 `app=` / `key=`，多了一行 `cert=<64 位小写 hex>`；插件握手完成后把对端叶子证书的 SHA-256 和它逐字比对，不匹配立刻断开并打日志。

插件端用的是 **post-handshake pinning**：握手阶段 `VERIFY_NONE`（不依赖 CA 链），握手成功后用 `mbedtls_ssl_get_peer_cert()` 取证书自己算指纹。原因是 mbedTLS 3.6 在 `authmode=VERIFY_REQUIRED` 且没设 CA 链时，会把「缺信任锚」报成 `-0x7680 BAD_HS_SERVER_HELLO`，看起来像协议不兼容，其实只是配置错。中间人没有服务端私钥，伪造不出同一张证书，所以指纹比对与链校验等价，且省掉了自签证书的信任锚问题。

## 已知限制与安全边界

已经堵住的：

- 明文取流（同网段抓包）——TLS `:12569` + pinning
- 重放与伪造请求——HMAC 覆盖 path + 30 秒时间窗 + nonce 去重
- 陌生设备偷偷取流——需要配对码或人工授权弹窗
- 清单被拷走——磁盘上是 AES/CTR 密文，密钥在 APP 私有目录

**挡不住的**（这是设计边界，别当它不存在）：

- 设备被 root / HAL 注入：恶意程序绕开本服务直接读相机
- 验证方被 hook：`BiometricPrompt` 被 Frida 打补丁，或系统装了虚拟相机
- 用户自己点了「允许」：社会工程学，最后一道永远是人
- 流出去之后的滥用：合法取走的画面被拿去做深度伪造素材，只能靠水印和审计日志追责

- 单机位；多机位就装多台设备、各开一个端口。
- 帧率上限受设备 HAL 与 JPEG 编码能力约束，不是设多高就能跑多高。

## 换签名后覆盖安装

换了 `.keystore`（或用了别人打的包）会报「签名不一致」，覆盖安装被拒。首选是找回原钥重签；找不回来又想保住配置，用 `pm uninstall -k` 只卸 APK 留数据目录，再装新包。命令、报错对照、分身/工作资料的处理都在 [`docs/keep-data-reinstall.md`](docs/keep-data-reinstall.md)。

## 许可

GPL-2.0。插件动态链接 libobs（GPL-2.0），整体按同一许可发布。

## Windows 一键安装

不想手动解压放目录的话，用安装包装：

`CamStream-OBS-plugin-<版本>-win64-setup.exe`

向导会：读注册表找 OBS → 选组件 → 装到 `C:\ProgramData\obs-studio\plugins\remote-camera` → 写卸载项和开始菜单。卸载走「应用和功能」或开始菜单里的卸载快捷方式。

安装包本身是 NSIS 打的，在 Termux 里就能交叉出 exe（`installer/build-installer.sh`），不依赖 Windows 机器。
