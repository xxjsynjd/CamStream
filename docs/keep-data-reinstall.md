# 换签名后怎么「保住数据」重装

适用于：APK 的包名没变、但签名证书变了（例如换了 `.keystore`、或用了别人打的包），安装器报「签名不一致 / 应用未安装」，而你又不想丢掉 App 里的配置。

> 前置判断：先试着重签，别急着卸载。能找回原 `.keystore` 的话，用原钥重签是最干净的解法——见文末「先别卸载：能不能重签」。

## 0. 会丢什么

CamStream 的配置都在 App 私有目录 `/data/data/com.xxjsynjd.remotecam/`：控制台登录密码、配对码、设备名称、端口 / TLS 开关、曲库目录、播放列表、导入过的配置。卸载会连目录一起删，重装就是全新状态。

`pm uninstall -k` 的作用就是**只删 APK、留下这个目录**，重装时系统发现目录已存在，通常会把原来的 uid 和目录继续分配给新包，于是配置看起来还在。这个复用是系统的既有行为，不是文档承诺，个别机型 / 精简 ROM 上可能不生效，所以第 1 步一定要先做备份。

## 1. 先备份（重要）

**必须用 App 内的导出**，不要指望 `adb` 直接拷私有目录：

- App 主界面 →「导出配置到文件」，存到 `/sdcard/Download/` 之类你能拿到的地方。
- `adb` 的 `run-as com.xxjsynjd.remotecam` 只对 `android:debuggable="true"` 的包有效，release 包会直接拒绝（`run-as: package not debuggable`）；没有 root 也读不到 `/data/data`。

顺手记下当前状态，回滚时好对照：

```bash
adb shell dumpsys package com.xxjsynjd.remotecam | grep -E "versionName|versionCode"
adb shell pm path com.xxjsynjd.remotecam
```

## 2. 准备 adb

1. 手机：设置 → 关于手机 → 连点「版本号」7 次开开发者选项；再到 开发者选项 → 打开「USB 调试」。
2. 电脑装 platform-tools（`adb` 来自 Android SDK，或官方独立包）。
3. USB 连上，手机上点「允许 USB 调试」，然后确认：

```bash
adb devices
# List of devices attached
# 3f9c1b2a	device        <- 出现 device 才行，unauthorized 表示还没在手机上授权
```

## 3. 保数据卸载 + 安装

```bash
# 1) 只卸 APK，保留 /data/data 目录
adb shell pm uninstall -k com.xxjsynjd.remotecam
# Success

# 2) 确认包真的没了（这一步很关键，还在就会继续报签名冲突）
adb shell pm list packages | grep remotecam
# 应该没有任何输出

# 3) 装新包
adb install -r CameraStreamingService-1.6.91.apk
# Success

# 4) 核对版本
adb shell dumpsys package com.xxjsynjd.remotecam | grep versionName
```

装完直接打开 App：如果登录密码、配对码、设备名还在，说明数据目录被复用了；如果一片空白，就是这台机器没复用，回到第 1 步用导出的文件「从文件导入配置」。

### 分身 / 多用户要单独处理

MIUI / HyperOS 的「应用双开」、工作资料（work profile）、手机分身，各自是独立的用户空间，主用户的 `pm uninstall` 管不到它们：

```bash
adb shell pm list users                     # 看有哪些用户，例如 UserInfo{0:机主} / UserInfo{999:工作资料}
adb shell pm list packages --user 999 | grep remotecam
adb shell pm uninstall -k --user 999 com.xxjsynjd.remotecam
```

双开的那一份如果还装着旧签名，主用户装新包也会被系统拒——先把所有用户空间里的旧包都 `-k` 掉，再装。

## 4. 报错对照

| 现象 | 原因 | 处理 |
|---|---|---|
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 旧包还在，且证书不同 | 确认 `pm list packages` 已无该包；检查分身 / work profile |
| `INSTALL_FAILED_VERSION_DOWNGRADE` | 新包 `versionCode` 比已装的小 | 换更高版本号，或 `adb install -r -d` 强制降级 |
| `INSTALL_FAILED_INSUFFICIENT_STORAGE` | 空间不足（`-k` 留下的旧目录也占空间） | 清空间后重试 |
| `Failure [DELETE_FAILED_INTERNAL_ERROR]` | 系统策略 / 设备管理员限制 | 关掉「设备管理」类授权后再卸 |
| `adb devices` 显示 `unauthorized` | 没在手机上点允许 | 重插线、点「允许」，必要时撤销 USB 调试授权重来 |
| `pm uninstall -k` 返回 `Success` 但包还在 | 装在了别的用户空间 | 见上面「分身 / 多用户」 |
| 装完配置全空 | 系统没有复用数据目录 | 用第 1 步导出的文件导入 |

## 5. 不用 adb 的退路

拿不到 USB 调试（比如手机不在手上）时，走「导出 → 卸载 → 安装 → 导入」：

1. App 里「导出配置到文件」，把文件拷到电脑或另一个存储位置；
2. 在系统设置里正常卸载 App；
3. 装新 APK；
4. App 里「从文件导入配置」，选第 1 步那个文件。

丢的是导出功能覆盖不到的东西：正在进行的录像、临时目录里的快照、以及 OBS 插件侧的配对记录（这版证书改成 App 本机生成，`files/tls/` 会随卸载清掉，TLS 指纹本来就要重配，见下）。

## 6. 装完之后

- **别再换密钥**。这次之后的构建都复用同一把 `.keystore`（`android/camstream.keystore`，口令 `camstream`），换一次就要再卸载一次。把它拷到仓库之外的地方备份，别提交进 git。
- **TLS 指纹会变**。证书现在由 App 首次启动本机生成（`CertGen.java` → `files/tls/srv.der` + `srv.pk8`），重装后私钥目录被清空、会重新签一张，指纹必然与重装前不同，OBS 插件 / 已配对的客户端要重新配对。旧版本（1.8.x 及更早）用的是 APK 内置证书，升级到新版同样会换一次。指纹可以在 APP 主界面、`/api/fingerprint` 或 `/api/hello` 里看到。
- 想看旧目录到底留没留、占了多大：无 root 时 `adb shell du -s /data/data/com.xxjsynjd.remotecam` 可能被 SELinux 拒绝，属正常；系统若没复用，这个目录会变成孤儿，重启后由系统清理。

## 先别卸载：能不能重签

如果只是「本地没有 `.keystore`」，先按这几处找，找到就能重签、一行数据都不用动：

```bash
# 任何跑过 android/build.sh 的机器（Termux、PC 都算）
find ~ -name "camstream.keystore" 2>/dev/null
```

验一下是不是当初那把（指纹应与线上包一致）：

```bash
keytool -list -v -keystore camstream.keystore -storepass camstream | grep SHA256
# SHA256: 95:78:AC:FA:27:2E:76:EE:AC:9F:D6:38:03:F1:43:AD:DE:8E:71:C2:CA:CB:48:91:9A:17:E9:40:8C:26:8E:04
```

对上就把包重签一遍（不用重新编译，`android/build/aligned.apk` 就是未签名的中间产物）：

```bash
$ANDROID_HOME/build-tools/34.0.0/apksigner sign \
  --ks camstream.keystore --ks-pass pass:camstream --key-pass pass:camstream \
  --ks-key-alias camstream \
  --out CameraStreamingService-resigned.apk android/build/aligned.apk
```

签名一致，直接 `adb install -r` 覆盖，数据、配对、指纹全都不变——这才是首选路径，`pm uninstall -k` 是找不到原钥时的兜底。
