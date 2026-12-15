## 改配置每次都验本人

上一版网页只在「进控制台」时问一次口令，之后同一页面上点「应用」换摄像头 / 分辨率就一路直通 —— 看起来像"没验证就改了"。这一版把写操作单独拎出来，每次改配置都重新问一次口令。

### 改动
- `applyCfg()` 不再判断 `CAM_PASS` 是否已在内存：只要设备设了口令，每次点「应用」都弹口令遮罩，输对了才发 `/api/config`。
- 口令仍然只在内存里活一次请求：不改 localStorage / sessionStorage；输错就清空并提示重输，配置不动。
- 修掉一个小坑：设备没设口令时 `ensurePass()` 提前 return，导致 `PASS_OK` 一直是 false、预览区不解锁。现在无口令直接放行画面。
- 系统锁屏验证加了看门狗：`guardRequest` 拉起 `GuardActivity` 后 2 秒内 Activity 没真的被创建（后台启动被限制吞掉），日志记「系统锁屏界面没有出现，改发通知」并补发通知，不再出现"点了没反应"。

### 现状对照
- 服务端本来就硬校验：`/api/config`、`/api/save`、`/api/reload` 都是「清单 + 已配对签名 / 网页 token」+「口令」两关，缺一律 `pass required` / `signature required`。
- 这一版改的只是前端别再把已登录当成已授权。

### 其它
- `versionCode 55` / `versionName 1.6.48`；APK 119,313 B；签名 SHA-256 `9578acfa272e76eeac9fd63803f143adde8e71c2cacb48919a17e9408c268e04`。
- `camctl-aarch64` 与 Windows 侧资产本轮未重编，沿用 1.6.47 / 1.6.42 的产物。
