## v1.6.60：控制台登录密码也管命令行（camctl）

### 口径
「控制台登录密码」现在是**两个控制台的同一把钥匙**：
- 网页控制台：输密码 → `/api/web/login` → 网页 token；
- 命令行控制台：进 `camctl` 交互界面时先输同一个密码 → 换 token → 之后所有请求带 `X-Web-Token`。

配置口令（写授权）依旧是另一把，改参数时才用。

### camctl 侧
- 新端点探路 `GET /api/web/needs`（无需凭据，只回 `{"console":true}`），`camctl` 据此决定**要不要拦你输密码**：服务端没设登录密码就直接进，不骚扰。
- `console_login()`：隐藏输入（`read_hidden`，不回显）→ `/api/web/login?pass=…`（密码走 URL 编码，HTTPS 下不可见）→ 从 `token=…` 里取 token，存在进程内存 `g_web_tok`。
- `cfg_console()` 开头先 `console_login()`，输错三次直接退出控制台，不放空跑。
- 明文与 HTTPS 两条通道的请求头都追加 `X-Web-Token`（`camctl_sig_headers`、`camctl_curl_hdr`），所以登录后 `status`/`config`/`log`/`snap` 全按 token 授权走，不再依赖清单签名。
- token 只在内存：进程退出即失效，符合“重启即重新验证本人”。

### 服务端
- 新增 `GET /api/web/needs`：`{"console":<hasConsolePass>}`，无凭据、只回这一个布尔。

### 版本
- `versionCode 67` / `versionName 1.6.60`；`camctl-aarch64` 170,256 B。
