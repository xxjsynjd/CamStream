## v1.6.55：主界面「在浏览器打开管理界面」跟着真实地址走

### 原来的问题
`MainActivity` 里那行是写死的明文：

```java
String url = "http://127.0.0.1:" + cfg.port() + "/";
```

两个坑：
1. 端口虽然在跟着配置变，但**协议写死了 http**。HTTPS 真起来的时候，主端口只听 TLS，浏览器拿 http 去敲，直接是「该网站无法提供安全连接」。
2. 老 ROM 上 TLS 起不来、回落明文时，这行又刚好“蒙对”，于是问题一直藏着。

### 改法
- `HttpServer` 加一个 `public static volatile boolean tlsOn`，在 `start()` 里按实际结果置位：TLS 监听成功→`true`，回落明文→`false`。
- 按钮改成按 `tlsOn` 选协议：

```java
String url = (HttpServer.tlsOn ? "https" : "http")
        + "://127.0.0.1:" + cfg.port() + "/";
```

主机名仍是 `127.0.0.1`（本机浏览器访问自己，不需要过局域网），端口取当前真实端口（你改成 8080 就跟着是 8080）。

### 结果
- 小米10S：TLS 修好后按钮直接给 `https://127.0.0.1:8080/`；若 TLS 又失败，自动给 `http://127.0.0.1:8080/`，不会再指到一个不通的协议上。
- `versionCode 62` / `versionName 1.6.55`。
