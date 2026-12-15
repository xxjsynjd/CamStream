## 网页口令与画面门禁

这一版把浏览器控制台的入口收紧：口令必须每次重输、输入不可见、画面要口令通过才出来。

### APK（Android）
- 网页口令不再写入浏览器沙箱（`localStorage`/`sessionStorage` 全清），每次打开或刷新页面都重新要求输入。
- 口令输入改用页面自己的遮罩层，输入框是 `type=password`，界面只显示圆点，不再用 `window.prompt` 明文回显。
- 新增画面门禁：未输入口令、取消输入、口令错误时，`/video` 不发起请求，预览区被遮罩挡住并给出对应文案；口令校验通过后才设 `src` 拉流。服务端没设口令时直接放行。
- 网页凭据（权限清单）改为密文存储 `camstream.manifest.enc`（base64），旧明文键自动迁移并删除；导入弹框只显示密文首尾，按钮文案改为「导入凭据文件」。
- `api()` 所有请求自动携带 `X-Cam-Manifest`，状态轮询不再返回 `manifest required`，浏览器不再显示「未运行」。

### 修复
- 前台服务：`camera` 类型被系统拒绝时自动回退 `FOREGROUND_SERVICE_TYPE_DATA_SYNC`，并记录实际生效的类型；拦截通知按异常文本区分「权限受限」与「后台启动限制」。
- 回滚了主端口「单口双协议」实验：该实现会抽走 ClientHello 首字节，导致 TLS 握手失败（`SSL routines: unexpected message`），12569 恢复为纯 TLS，12568 保留明文兼容口。

### 已知限制
- `targetSdk=34` 下系统 UI 不提供相机「始终允许」；后台采集需要 `camera` 类型前台服务在应用可见时建立，或由 adb 把 `CAMERA` 的 appop 抬到 `allow`。
- Windows 安装包与 OBS 插件本轮未重编，沿用 `1.6.42` 资产。
