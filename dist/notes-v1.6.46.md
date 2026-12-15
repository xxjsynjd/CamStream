## reset password

新增 `reset password`：重置配置口令前必须先过一道「锁屏验证」——验证当前口令通过才允许写新口令，验证失败原口令不动。

### 服务端
- `/api/passwd` 支持 `reset=1`：此时必须同时给 `verify=<当前口令>`（明文或 `sha256("camstream-pass:"+口令)` 的 64 位 hex 均可），校验不通过直接返回 `{"error":"verify failed"}`；原有「清单 + 已配对签名/网页 token」关卡不变。
- 服务端原本没设口令时，`reset` 等同于首次设置。

### camctl（Termux / 命令行）
- 新命令 `reset password`（也认 `reset pass` / `reset pwd`）：先打印 ANSI 锁屏框，隐藏输入当前口令 → 新口令 → 确认，验证通过才下发。
- `system-view` 控制台里同一条命令可用，`?` 帮助里已列出。
- 成功后本会话自动切换到新口令，不必重进。

### 网页
- 底部新增「重置口令」按钮，点击弹出「锁屏验证」遮罩：当前口令 → 新口令 → 确认，三步都是密码输入框，界面不回显明文。
- 校验失败提示「锁屏验证失败：当前口令不对」，口令保持原样。

### 版本
- `versionCode 53` / `versionName 1.6.46`，`camctl-aarch64` 同步更新（122,144 B）。
- Windows 安装包与 OBS 插件本轮未重编，沿用 `1.6.42` 资产。
