## v1.6.57：设口令不再要求「已配对签名」

### 你怀疑对了：口令真的没写进去
日志里两次明明白白：

```
20:25:44  设口令被拒（app not paired）：127.0.0.1 app=anon
20:28:25  设口令被拒（app not paired）：127.0.0.1 app=anon
```

`app=anon` 就是浏览器：它既没有配对签名，也没有 web token，`/api/pass/set` 的关卡只认「已配对签名 / 网页 token」，于是**写口令的请求直接被拒**。你在网页里输的、改的密码，全都没落到服务端 —— 后面怎么试“密码”当然都不生效。

### 改法
`/api/pass/set` 与 `/api/guard/request` 的关卡从「配对签名 或 网页 token」改成「配对签名 或 authOk」，而 `authOk` 本身就含「清单声明 / 网页 token / **口令正确**」：

```java
if ((!PairStore.paired(pTag) || pSc != SigCheck.OK) && !authOk) { ...拒绝... }
```

设备没设口令时 `checkPass()` 一律放行 → authOk 成立 → 首次设口令是允许的；设好之后要改口令，必须口令正确才放行，安全边界没松。

### 顺带确认：HTTPS 已经修好了
20:28 的启动日志：

```
TLS 证书指纹：72c29ab6…67ba4e
HTTPS 已监听 :8080
兼容明文端口已监听 :8079
```

`HTTPS 起不来` 那条彻底消失了，1.6.54 换的 legacy 封装生效了。

### 版本
- `versionCode 64` / `versionName 1.6.57`。
