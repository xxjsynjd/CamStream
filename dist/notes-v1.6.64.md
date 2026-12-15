## v1.6.64：设备标识子菜单 —— 改设备名称

### 命令
```
camctl ident show                 # 看当前设备名称
camctl ident name 客房摄像头       # 改名（可用空格，整段作为一个名字）
camctl ident reset                # 恢复默认 Camera Streaming Service
```
控制台里同样可用：`ident show` / `ident name 客房摄像头` / `ident reset`。
别名 `device` / `devname`。

### 名字跟着变的地方
- 网页控制台抬头 `<h1>` 与浏览器窗口标题
- APP 主界面标题
- `camctl status` 第一行抬头
- 状态 JSON 的 `name` 字段（OBS 插件/外部程序可读到）

### 实现
- `Config.devName()`（默认 `Camera Streaming Service`，空值回默认，最长 48 字符），`setDevName()`。
- `statusJson()` 增加 `"name":"…"`（引号/反斜杠先清理，不会把 JSON 打坏）。
- 新端点 `GET /api/name`（读：清单声明 / 网页 token）、`GET /api/name?n=<新名>`（写：配对签名 或 网页 token 或配置口令，且必须口令正确）——与改配置同一套写关卡。
- `camctl` 侧：读 `/api/name` 走清单；写之前先 `ensure_cam_pass()`，没口令不给改，避免“命令行绕过口令改名”。

### 版本
- `versionCode 71` / `versionName 1.6.64`；`camctl-aarch64` 176,352 B。
