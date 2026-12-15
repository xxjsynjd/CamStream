## v1.6.61：camctl 有了设置登录密码的命令

### 用法
```
camctl webpass <新密码>     # 设（网页 + 命令行控制台同一把）
camctl webpass clear        # 清（之后进控制台不拦）
camctl webpass show         # 看设没设
```
别名：`loginpass`、`wpass`。控制台里同样能用（`webpass show` / `webpass 123456`）。

### 实现
- 走服务端 `/api/web/setpass?new=…`（要已授权：camctl 带的清单声明就够）+ `/api/web/needs` 查状态。
- 密码在 URL 里做编码；HTTPS 通道下整条请求不可见。
- 设置成功后网页「登录密码」按钮和 `camctl` 进控制台都用这一把，无需两边分别设。

### 版本
- `versionCode 68` / `versionName 1.6.61`；`camctl-aarch64` 172,880 B。
