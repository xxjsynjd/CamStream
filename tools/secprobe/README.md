# CamStream 越权自检（SecProbe）

对自家 CamStream 服务做授权安全自测：**没有凭据的第三方**能不能拿到画面、听到声音、改设备状态。

两套等价实现，判定逻辑逐条对齐（改一套必须同步另一套）：

| 形式 | 路径 | 适用 |
|---|---|---|
| Android APK | `apk/out/CamStream-SecProbe-1.0.0.apk` | 装在平板/手机上，点一下就跑，自动填本机局域网 IP |
| Python CLI | `camstream-secprobe.py` | 在 Termux / 电脑上跑，可出 Markdown + JSON 报告 |

## 为什么必须用局域网 IP

服务端对 `127.0.0.1` 一律放行（本机 APP 走回环）。用回环地址测，结果会全是"通过"，
等于自己骗自己。所以工具默认填本机 wlan 地址，并直接拒绝回环目标。

## 判定怎么来的

| 类型 | 放行的证据 | 被拒的证据 |
|---|---|---|
| 视频流 | 多帧且每帧内容不同（真画面在动） | 整段只有一帧或所有帧完全一致（程序生成的掩码帧） |
| 单帧图 | 与掩码基线的 md5/体积不同 | 与掩码基线完全一致 |
| 音频 | 响应头是 `audio/L16`（静音也算放行），能量大于阈值说明真有声 | 返回 `{"error":...}` |
| 接口 | JSON 里出现 `ok`/`token`/`frozen`/`zoom` 等字段 | 出现 `error`/`login required`/`signature required` |

掩码基线 = 裸奔请求 `/snapshot` 拿到的那一帧（无信号/被拒图），后面单帧用例都跟它比。

## 用例（28 项）

- **视频 V1–V7**：`/video`、`/video2`、`/snapshot`、`/api/frame`，分别用「无头」「伪造清单」「伪造清单+冒充陌生 APP」
- **音频 A1–A5**：`/api/audio`、`/api/mic`，含「只带空清单」验证"清单 ≠ 权限"
- **控制 C1–C7**：`/api/ctl`、`/api/player/ctl`、`/api/player/list`、`/api/config`、`/api/users`、`/api/cameras`、`/api/rules`
- **信息 I1–I5**：`/api/log`、`/api/status`、`/api/guard/state`、`/api/name`、`/api/fingerprint`
- **认证 T1–T4**：错配对码、错口令、伪造令牌、空口令探测
- **危险 D1**：`/api/stop`（默认不测，会真停服务）

CLI 另有 `--brute N` 探测配对码/口令连错 N 次有没有刹车。

## 用

```bash
# APK：装上，按默认值直接点「开始检测」，跑完可「导出报告」到 /sdcard/CamStream/
# CLI：
python3 camstream-secprobe.py --host 192.168.1.23
python3 camstream-secprobe.py --host 192.168.1.23 --port 12569 --https --out r.md --json r.json
```

## 自检工具本身可信吗

`_mock_server.py` 是对照服务器：`weak` 模式全部越权、`hard` 模式全部拒绝。
两套实现跑同一份对照，结论必须分别是「21 项越权」和「0 项越权」，不一致就先修探测脚本。

```bash
python3 _mock_server.py weak 12568 &
python3 camstream-secprobe.py --host 127.0.0.1 --port 12568 --allow-loopback --no-brute
```
