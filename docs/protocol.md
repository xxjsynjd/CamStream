# CamStream 协议

服务端默认监听 `0.0.0.0:12569`，管理面与数据面共用端口。

## 1. MJPEG（HTTP）

```
GET /video HTTP/1.1
```

响应头 `Content-Type: multipart/x-mixed-replace; boundary=--frameboundary`，每帧：

```
--frameboundary\r\n
Content-Type: image/jpeg\r\n
Content-Length: <n>\r\n
\r\n
<JPEG 字节>
\r\n
```

客户端可以完全不解析头部，靠扫描 `FFD8 … FFD9` 切帧——`remote-camera` 就是这么干的，因此也兼容 mjpg-streamer、motion 这类只吐裸 JPEG 序列的服务端。

## 2. 裸 TCP（长度前缀）

```
tcp://<host>:<port>
```

每帧：`[4 字节大端无符号长度][JPEG 数据]`。适合自写服务端，解析成本最低。

## 3. 状态

```
GET /api/status
```

```json
{
  "running": true, "camera": 1, "preset": "1080p", "quality": 80,
  "width": 1920, "height": 1080, "fps": 17, "clients": 1,
  "frames": 7128, "uptime": 630, "port": 12569, "ip": "192.168.1.20",
  "jpegBytes": 146926, "mode": "jpeg", "maxfps": 15,
  "rotation": "auto", "appliedRotation": 270
}
```

`width`/`height` 是编码后的实际尺寸，已经含旋转结果。`rotation` 是配置值，`appliedRotation` 是真正作用到画面上的顺时针角度。

## 4. 改配置

```
GET /api/config?cam=1&preset=1080p&quality=80&mode=jpeg&fps=15&rot=auto&port=12569
```

参数均可选，缺省表示不改。

| 参数 | 取值 | 说明 |
|---|---|---|
| `cam` | `0` / `1` | 后摄 / 前摄 |
| `preset` | `480p` `720p` `1080p` `max` | 会就近匹配设备支持的分辨率 |
| `quality` | 30–100 | JPEG 质量 |
| `mode` | `yuv` / `jpeg` | App 内转码 / HAL 直出 |
| `fps` | 1–60 | 帧率上限，超出直接丢帧 |
| `rot` | `auto` / `0` / `90` / `180` / `270` | 顺时针旋转 |
| `port` | 1024–65535 | 改端口会重启 HTTP 服务 |

响应 `{"ok":true, ...}`。改动采集相关参数会让服务端重启采集，正在拉的流会断，客户端需要自愈重连（`remote-camera` 是 2 秒退避重试）。

## 5. 日志

```
GET /api/log
```

纯文本，首行是日志文件绝对路径。优先级：`/sdcard/CamStream/camstream.log`（授予所有文件访问权限后），否则回退到应用专属目录 `Android/data/com.xxjsynjd.remotecam/files/camstream.log`。
