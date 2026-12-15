## v1.6.58：回滚 1.6.56 / 1.6.57 的鉴权放宽

按用户要求回滚。原因很明确：那次「密码不生效」是**没配对**造成的，不是授权模型缺一条通道。

### 回滚掉的东西
- `authOk`（把「口令正确」抬成和清单声明 / 网页 token 同级的读授权）—— 移除，九处读关卡恢复为
  `if (!CamManifest.declared(manif, null) && !WebAuth.check(webTok))`。
- `/api/hello` 探路端点 —— 删除。
- 网页 `passLogin()` 口令进门逻辑 —— 删除，回归「没 token 就弹配对码」。
- `/api/pass/check` 的免关卡 —— 恢复关卡。
- `/api/pass/set`、`/api/guard/request` 的 `authOk` 放行 —— 恢复为「已配对签名 或 网页 token」。

### 保留的东西
- **p12 legacy 封装修复**（Android 13 及以下 HTTPS 起不来）：`HTTPS 已监听 :8080` 已实测生效，留着。
- **`tlsOn` 驱动「在浏览器打开管理界面」的协议选择**：留着。
- **camctl 的 HTTPS→同端口明文→明文口 兜底**：留着。

### 结论口径
口令 != 通道授权。口令只证明「改配置的是本人」，读/写通道仍然要求清单 + 已配对签名，或网页配对码换来的 token。没配对就先去 APP 里取配对码，`/api/web/pair` 换 token 一次。

- `versionCode 65` / `versionName 1.6.58`。
