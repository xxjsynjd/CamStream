## reset password · 系统原生锁屏验证

上一版用的是「输入当前口令」的软验证，这一版改成真正的系统锁屏确认：点和 CLI 触发的是 Android 自己的设备凭据界面（PIN / 图案 / 密码 / 指纹由系统绘制），APP 拿不到你的凭据内容。

### 流程
1. 网页点「重置口令」或执行 `camctl reset password` → 请求 `/api/guard/request`。
2. APP 用 `KeyguardManager.createConfirmDeviceCredentialIntent` 拉起系统「验证身份」对话框。
3. 验证通过 → 系统回调 `RESULT_OK` → 发一次性令牌（16 字节随机，60 秒有效，用一次即作废）。
4. 网页 / CLI 轮询 `/api/guard/state` 拿到 `ok + token`，再要求输入并确认新口令。
5. `/api/passwd?reset=1&rtoken=…&new=…` 核销令牌后写入新口令；令牌不匹配或过期一律拒绝。

### 兜底
- 设备没设锁屏（`isDeviceSecure() == false`）：返回 `deny / no_device_credential`，网页与 CLI 自动退回「当前口令验证」，不至于把重置路径彻底堵死。
- 后台启动 Activity 被系统拦（BAL）：发一条「需要系统锁屏验证」通知，点开即是同一个系统确认框。

### 其它
- `versionCode 54` / `versionName 1.6.47`；`camctl-aarch64` 123,936 B。
- 新增 `GuardActivity`、`GuardState`；`/api/guard/request` 与 `/api/guard/state` 沿用清单 + 已配对签名 / 网页 token 关卡。
- Windows 安装包与 OBS 插件本轮未重编，沿用 `1.6.42` 资产。
