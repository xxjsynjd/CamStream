# camctl — Termux 端控制台（C 版）

Camera Streaming Service 的 Termux 控制台。**C 写的单文件程序，编译成 aarch64 二进制**，不依赖 Python、不依赖 libobs，只链 libc + pthread。

仓库里同时留了早期的 `camctl.py`（Python 版），功能对齐但需要 python3；日常用 C 版。

## 文件

| 文件 | 说明 |
|---|---|
| `camctl.c` | 源码，单文件，约 900 行 |
| `page.html` | 网页控制端页面 |
| `page_html.h` | 由 `xxd -i page.html` 生成的字节数组（编译时被 include） |
| `camctl-aarch64` | 在小米平板 2410CRP4CC（Android 17 / Termux / aarch64）上编译好的二进制，65 KB |
| `camctl.py` | Python 版（备选，未部署） |

## 编译

平板上原生编译：

```bash
cd ~/src-camctl
gcc -std=gnu11 -O2 -pthread -o camctl camctl.c
```

不需要 libobs 头文件，也不需要 `-lobs`——这个控制台只和 APP 的 HTTP 接口、gcc、pgrep/pkill、curl、termux-open 打交道。

## 安装

```bash
install -m755 camctl ~/tools/bin/camctl
echo 'alias camctl="~/tools/bin/camctl"' >> ~/.bashrc
source ~/.bashrc
```

## 命令

| 命令 | 作用 |
|---|---|
| `camctl status` | 帧率、分辨率、在线客户端、已出帧、单帧大小、运行时长、当前参数 |
| `camctl scene` | 集合 / 场景 / 这一场挂的几路媒体源（`player`、`player#2`…），当前项标 `*` |
| `camctl scene set <场景名>` | 切场景；APP 开着会一起切过去 |
| `camctl scene inst <实例id>` | 选当前在编辑哪一路，例 `player#2` |
| `camctl add <类型\|后缀> [目录...] [-d N]` | 按后缀递归扫目录，追加进当前场景当前那一路；不给目录用当前目录 |
| `camctl cwd` / `camctl cd <目录>` | 看 / 换「当前目录」——和 APP 命令弹窗、追加本地音频页是同一份 |
| `camctl ls [目录]` | 列目录内容（目录名带 `/`） |
| `camctl fingerpoint [host:port]` | 打印服务端 TLS 证书 SHA-256（`cert=` 行，直接可粘进 apppair.txt） |
| `camctl url` | OBS 源、快照、网页控制台、状态接口 |
| `camctl config -q 85 -f 20` | 改参数（`-c` 摄像头 `-p` 档位 `-q` 质量 `-m` 模式 `-f` 帧率 `-r` 方向 `-P` 端口） |
| `camctl log` / `camctl log -f` | 拉最近日志 / 持续跟踪（新增部分只增量输出） |
| `camctl snap -n 3` | 抓图存 `~/snaps` |
| `camctl update-app --check` | 检查新版 APP |
| `camctl update-app` | 下载最新 APK 并拉起安装器 |
| `camctl plugin check` | 看 `.so` 在 `obs-plugins` 与 `obs-modules/core` 的状态 |
| `camctl plugin fetch` | 从仓库拉最新 `remote-camera.c` |
| `camctl plugin build` | 用 Termux 的 gcc 编 aarch64 |
| `camctl plugin install` | 拷进两个插件目录（core 是指向源码的软链时自动跳过） |
| `camctl plugin update --fetch` | 拉源码 → 编译 → 安装 |
| `camctl obs restart` | 清 `.sentinel` 后重启 OBS，先检查 X11 存在 |
| `camctl doctor` | 环境体检 |
| `camctl web [-p 12570]` | 网页控制端 |

全局参数：`camctl -P 12569 status` 指定服务端端口。

## 网页控制端

`camctl web` 在 `127.0.0.1:12570` 起一个 CLI 风格页面：黑底等宽、命令输入行、`↑/↓` 翻历史、快捷按钮、状态栏 2 秒刷新。命令与 Termux 里完全一致，输出实时回显。

- 只绑 `127.0.0.1`，同网段其它设备打不开
- 后端只放行白名单子命令（`status config log snap url update-app plugin obs doctor help`），不经过 shell
- 页面 8 语言（中 / 英 / 俄 / 法 / 日 / 德 / 西 / 葡），跟随系统语言，也可手动切

## 实现要点

- **HTTP**：自己实现的 socket 客户端，`Connection: close` + 读到 EOF，额外处理 `Transfer-Encoding: chunked`
- **网页服务**：`accept` 后每个连接一个 detach 线程，避免状态轮询把主线程堵住
- **输出捕获**：`/exec` 不需要重定向 stdout，统一走 `oputs/of`，`g_capture` 打开时写内存缓冲，关闭时写终端——同一套命令两种出口
- **下载/编译**：`curl`、`gcc`、`pgrep`/`pkill`、`termux-open` 都是 `fork/exec` 或 `popen`，不引入第三方库
- **颜色**：只在 `isatty(stdout)` 且非捕获模式时上色，网页输出是纯文本

## 实测（小米平板 2410CRP4CC）

```
$ camctl status
运行       ● 运行中      帧率  18 fps      分辨率 1920 x 1080
在线客户端 1            已出帧 240         单帧大小 617 KB
$ camctl snap -n 1
  ✔ /data/data/com.termux/files/home/snaps/snap-1213-104831-01.jpg   617 KB
$ camctl web -p 12570
GET / → 200 7773B    /exec status → 实时回显    /exec "rm -rf /tmp/x" → 被白名单拦下
```

## 常见问题

**服务端没响应**：APP 里点「启动服务」；也可以用 `am start-foreground-service -n com.xxjsynjd.remotecam/.CameraServerService` 直接拉起。

**plugin install 只报 core 软链**：说明 `obs-modules/core/remote-camera.so` 已指向 `~/src-rc/remote-camera.so`，编译后自动生效，属正常。

**OBS 起不来**：先看 `camctl obs start` 的提示——X11 没起来它会直接报错，不会让 OBS abort；`.sentinel` 会被自动清理。

**pidof 看不到 APP 进程**：Android 权限限制，Termux 只能看到自己 uid 的进程，属正常。以 `camctl status` 是否返回为准。
