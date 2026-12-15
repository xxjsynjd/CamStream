## v1.6.66：提示符用设备名称（只改客户端）

### 变化
以前提示符是写死的 `camstream`：

```
<camstream> sys
[camstream] quit
```

现在跟着「设备标识」里的名字走，`<>` 和 `[]` 里都换成设备名：

```
<Xiaomi 10S> sys
[Xiaomi 10S] quit
```

`ident name 客房摄像头` 之后再进控制台，就是 `<客房摄像头>` / `[客房摄像头]`。

### 实现（只在 camctl 里）
- 新增 `g_dev_name[]` 与 `dev_fetch_name()`：进控制台时先读 `/api/name`（读不到就退 `/api/status` 的 `name`），再不行退回 `camstream`。
- 提示符改成运行时拼串：`pr_usr = "<%s> "`、`pr_priv = "[%s] "`，交给 `con_readline`。
- 名字超长截到 32 字符，避免一行被提示符挤爆。
- 取名字失败不影响其他功能（照旧 `camstream`）。

### 版本
- `versionCode 73` / `versionName 1.6.66`；`camctl-aarch64` 179,104 B。
