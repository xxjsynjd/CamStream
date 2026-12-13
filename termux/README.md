# camctl — Termux 端控制台

Camera Streaming Service（原 CamStream）在 Termux 里的命令行 + 网页控制端。只依赖 Python 标准库，不需要 pip。

## 安装

```bash
mkdir -p ~/tools/bin
cp camctl.py ~/tools/bin/camctl
chmod +x ~/tools/bin/camctl
echo 'alias camctl="python3 ~/tools/bin/camctl"' >> ~/.bashrc
```

`source ~/.bashrc` 之后就能直接 `camctl ...`。

## 命令

| 命令 | 作用 |
|---|---|
| `camctl status` | 帧率、分辨率、在线客户端、已出帧、运行时长、当前参数 |
| `camctl url` | OBS 源地址 / 快照地址 / 网页控制台地址 |
| `camctl config -q 85 -f 20` | 改参数（`-c` 摄像头 `-p` 档位 `-q` 质量 `-m` 模式 `-f` 帧率 `-r` 方向 `-P` 端口） |
| `camctl log` / `camctl log -f` | 拉最近日志 / 持续跟踪 |
| `camctl snap -n 3` | 抓图存 `~/snaps` |
| `camctl update-app --check` | 检查新版 APP |
| `camctl update-app` | 下载最新 APK 并拉起安装器 |
| `camctl plugin check` | 看插件 `.so` 在两个目录里的状态 |
| `camctl plugin fetch` | 从仓库拉最新 `remote-camera.c` |
| `camctl plugin build` | gcc 编译（aarch64，Termux 头文件） |
| `camctl plugin install` | 拷进 `obs-plugins` 与 `obs-modules/core` |
| `camctl plugin update --fetch` | 拉源码 → 编译 → 安装，一条命令 |
| `camctl obs restart` | 清 `.sentinel` 后重启 OBS |
| `camctl doctor` | 环境体检 |
| `camctl web` | 起网页控制端，`http://127.0.0.1:12570` |

## 网页控制端

`camctl web` 起一个只监听本机的 CLI 风格页面：黑底等宽字体、命令输入行、历史上下键、快捷按钮，状态栏每 2 秒刷新。页面里输入的命令和 Termux 里完全一致，输出实时回显。

- 只绑 `127.0.0.1`，局域网内其它设备打不开
- 后端只放行白名单子命令，不做任意 shell 执行
- 界面 8 语言（中 / 英 / 俄 / 法 / 日 / 德 / 西 / 葡），跟随系统语言，也可手动切

## 常见问题

**服务端没响应**：先在 APP 点「启动服务」；端口被改过就用 `camctl -P <端口> status`。

**plugin install 报 core 目录失败**：`obs-modules/core/remote-camera.so` 通常是指向 `~/src-rc/remote-camera.so` 的软链，指向正确时会跳过拷贝，属正常。

**OBS 起不来**：`camctl obs start` 会先检查 `X11`，没桌面就直接报错而不是让 OBS abort；`.sentinel` 目录会先清理。

**update-app 装了没反应**：安装弹窗在平板上，`termux-open` 只是把安装器拉起来，还需要点一下「安装」。
