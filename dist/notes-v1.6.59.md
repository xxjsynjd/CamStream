## v1.6.59：控制台登录密码

### 思路
之前只有两把钥匙：配对码（换网页 token）、配置口令（写授权）。网页每次重启服务后 token 作废，就得重新配对——你不想这么折腾。这一版补一把**只给网页进门用的「控制台登录密码」**：输了它换 token，之后所有读接口都按 token 走，不用再碰配对码。

分工：
- **控制台登录密码**：进控制台（看状态、画面、日志）用，`/api/web/login` → token。
- **配置口令**：点「应用」改参数时再验一次，仍是写授权，不受登录密码影响。

### 服务端
- `Config` 新增 `consolehash`（同样存 `sha256("camstream-pass:"+明文)`，不落明文）、`hasConsolePass()`、`checkConsolePass()`。
- `CameraServerService` 实现 `hasConsolePass()` / `checkConsolePass()` / `setConsolePass()`（clear 即清空）。
- 新端点 `GET /api/web/login?pass=…`：
  - 仅私网 / 回环；
  - 密码对 → `WebAuth.issue()` 发新 token，回 `token=…`；
  - 密码错 → `bad pass`，并写日志「控制台登录失败（密码不对）」；
  - **没设控制台密码时退回配置口令**；两把都没设 → 空密码直接给 token（这台本来就没锁）。
- 新端点 `GET /api/web/setpass?new=…`：设置/清除（`clear=1`）。必须先已授权（网页 token / 清单声明 / 配置口令正确），否则 `{"error":"unauthorized"}`。

### 网页
- 401 时不再直接弹配对框，先走 `consoleLogin()`：先用空密码静默试一次（没设密码的设备直接就进）；失败再弹「控制台登录密码」，对了就存 token 并刷新；密码错才退回配对码。
- 设置区多了个「登录密码」按钮：点它设置或清除控制台登录密码。

### 版本
- `versionCode 66` / `versionName 1.6.59`；`camctl-aarch64` 168,712 B（内嵌页同步）。
