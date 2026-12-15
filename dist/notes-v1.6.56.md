## v1.6.56：口令不再只是「写授权」，重启后密码就管用了

### 为什么“密码什么的全都不生效”
网页的读权限（`/api/status`、`/api/config`、`/api/pass/check`、`/api/log`、`/api/save`…）原先只认两个凭据：

1. `X-Cam-Manifest` 清单声明（配合已配对签名）
2. `X-Web-Token` 网页令牌 —— 而令牌是 `WebAuth.issue()` **存在服务进程内存里的**，`/api/web/pair` 换一次，**服务一重启就没了**

口令（`X-Cam-Pass`）只被当「写授权」用在改配置那一两个口子上。于是服务重启后：页面还拿着旧 token → 全部接口 401 → 页面弹配对框要求配对码——**你输的密码根本没参与判定**，看起来就是“密码不生效”。

### 改法
- `HttpServer` 里把三道凭据拉平：

```java
boolean authOk = CamManifest.declared(manif, null)
        || WebAuth.check(webTok)
        || host.checkCamPass(camPass);
```

九处读关卡统一改成 `if (!authOk)`。口令正确 = 本人 = 有读权限，跟「验证是不是你本人」的既定口径一致。

- 新增 `GET /api/hello`：只回 `{"pass":true/false,"https":true/false}`，不需要任何凭据。页面进门先问它一句，就能知道“这台设了口令还是要求配对码”。
- `/api/pass/check` 取消关卡：否则「口令错」会被答成 `{"error":"manifest required"}`，前端永远分不清是错在哪。
- `CameraServerService` 补 `hasCamPass()`。
- 页面逻辑：`refresh()` 收到 401 时不再无脑弹配对框 —— 先问 `/api/hello`，设了口令就走新的 `passLogin()`（输口令 → `/api/pass/check` 通过 → 直接进控制台，不再需要配对码）。没设口令的设备本来就是 `checkPass()` 一律放行，等于免凭据可用。

### 结果
- 服务重启后，页面刷新输一次口令就能满血，不用再去翻配对码。
- 没设口令的设备：打开就是能用，不弹任何框。
- `versionCode 63` / `versionName 1.6.56`。
