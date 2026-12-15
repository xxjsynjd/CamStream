## 新增 `camctl config --local`：指定本机连哪台设备

以前 camctl 只会连 `127.0.0.1`，端口还要靠 `-P` 或 `~/.config/camstream/port`。一台手机给另一台手机/平板部署场景下，本机命令行根本够不着对端。这一版把「远端目标」提成一条正式命令。

### 用法

```
camctl config --local address 192.168.105.37 port 12569   # 指向另一台设备
camctl config --local address 127.0.0.1 port 12569        # 指回本机
camctl config --local port 10086                          # 只改端口
camctl config --local show                                # 看当前目标
camctl config --local clear                               # 一键回 127.0.0.1:12569
```

控制台里同样有这条：`local address 192.168.105.37 port 12569`、`local show`、`local clear`。

### 行为

- 存在 `~/.config/camstream/target`（`host=` / `port=`），启动时自动加载，所有请求（status / config / log / snap / 重启 等）都打这个目标。
- 优先级：命令行 `-P` > `--local` 存下的 target > `~/.config/camstream/port` > 默认 12569。
- `address` 支持 IP，也支持主机名（`getaddrinfo` 解析，解析不了退回本机回环）。
- `0.0.0.0` / `::` / `*` 会被拒：那是监听地址，不是连接目标，提示改用对端 IP 或 127.0.0.1。
- `--local` 改端口的同时把老的 `port` 文件同步成同一个值，避免两个来源打架。
- HTTPS 通道的 curl URL、明文通道的 `Host:` 头、`status` 抬头、连不上时的报错提示，全部跟着目标走，不再写死 127.0.0.1。

### 其它
- `camctl-aarch64` 163,056 B。
- `versionCode 59` / `versionName 1.6.52`；APK 功能与 1.6.51 相同，只是版本号跟进，平板不必特意再装。
