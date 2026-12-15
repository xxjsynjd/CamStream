## 配置通道也上鉴权（本次重点）

- `/api/status`、`/api/config`、`/api/passwd`、`/api/rules` 统一三层：清单声明 → 已配对 HMAC 签名 → 配置口令（设了才查）
- 补掉实测出来的口子：此前 `/api/status` 与 `/api/config` 不带任何头就返回 200，改配置也直接生效
- 不可退化：未配对且无网页 token 一律 401，日志留「改配置被拒（reason）：IP app=」

## camctl（Termux CLI，本版 111 KB）

- `camctl pair <配对码>`：私网 + 配对码换 32B 密钥，存 `~/.config/camstream/apppair.txt`（600）
- `camctl passwd` / `password`：设配置口令（隐藏输入、两次确认），`--clear` 清除；本地算 sha256 再发，明文不出内存
- `camctl network`：入站/出站规则，无参进 `net>` 子菜单，带参直设（`network add in deny 192.168.1.9 12569 屏蔽那台`）
- `camctl config` 控制台：`system-view` 前先验口令；`network`、`display network` 已进控制台
- `camctl config export|import <文件>`：`# camstream-config v2` 格式，与 APP 导入导出互认
- 每条请求自动带 `X-Cam-Manifest`、`X-App-Id`、`X-App-Sig`，设了口令再叠 `X-Cam-Pass`

## 网页端

- 没配对不再「浏览器连接报错」：页面弹配对框，输 6 位配对码 → `/api/web/pair` 换 8 小时 token
- 进控制台即验口令（登录视角），口令错不显示任何状态；口令只存 sessionStorage
- 预览流支持 `wt=` token，配对一次整页可用

## APP 1.6.42

- 设置文件全部迁到 `/data/data/com.xxjsynjd.remotecam/files/cfg`（日志、截图、录像仍留在 /sdcard 给 Termux/OBS）
- 导出配置到文件 / 从文件导入配置，格式与 camctl 一致；导入前若设了口令先弹密码框
- `/api/rules` 入站/出站规则读写接口，与 APP 规则表同源，改完立即生效

## 资产

- `CameraStreamingService-1.6.42.apk`（versionCode 49，签名证书指纹不变）
- `camctl-aarch64`（Termux 直接覆盖 `$PREFIX/bin/camctl`）
- `remote-camera-termux-aarch64.so`、`remote-camera-windows-x64.dll`（插件侧未改动，沿用 1.6.39 修复版）
