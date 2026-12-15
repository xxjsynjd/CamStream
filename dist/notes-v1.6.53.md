## camctl 1.6.53：HTTPS 走不通就自动换明文口

### 为什么之前“服务在跑却报没响应”
camctl 的 HTTPS 通道不是自己实现的，是**每次请求 shell 出去调 `curl`**：

```
curl -sk -m N ... 'https://<host>:<port>/api/status'
```

所以 Termux 里**没装 curl**（或 curl 被别的包装坏、或 TLS 握手失败）时，curl 根本跑不起来，`http_alive()` 拿不到 200，就统一打「服务端没响应：…」——跟服务是否在跑完全无关。平板上有 curl，所以能用；手机上没装，就死活不通。

### 这一版做了什么
- 每条请求先走 HTTPS；返回 -2（连不上）/ -3（curl 没装或握手失败）时，**自动改用明文口再打一次**，命中就照常用。
- 明文口默认是主端口 -1（12569 → 12568），随 `--local` 一起存进 `~/.config/camstream/target`（`plain=` 行），`config --local clear` 回到 12568。
- 「服务端没响应」的提示改成同时列出两个地址和三条排查线索（服务没启动 / 没装 curl / 端口被改过）。

### 用法
```
camctl status                      # 先 HTTPS，不通自动换明文
camctl config --local show          # 现在会同时显示主端口与兜底明文口
pkg install -y curl                 # 最省事的正解：把 curl 装上，HTTPS 才是首选
```

### 其它
- `camctl-aarch64` 166,552 B。
- `versionCode 60` / `versionName 1.6.53`，APK 功能同 1.6.52，仅版本号跟进。
