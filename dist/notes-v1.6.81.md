# CamStream v1.6.81 — 源列表图标

这版只动 OBS 插件，APP 与 camctl 沿用 v1.6.80。

## 源列表里那张"白纸"是怎么回事

`remote_camera_source` 一直没声明 `icon_type`，OBS 就按 `OBS_ICON_TYPE_UNKNOWN` 处理，落到 `GetDefaultIcon()` —— 也就是你在源列表里看到的空白文档图标。它不是图片加载失败，是压根没告诉 OBS"我是个摄像头"。

OBS 33 支持自定义图标，链路是：

```c
.icon_type      = OBS_ICON_TYPE_CUSTOM,
.get_dark_icon  = rc_icon_dark,     /* 深色主题 → 亮线条版 */
.get_light_icon = rc_icon_light,    /* 浅色主题 → 深线条版 */
```

前端 `OBSBasic::GetSourceIcon()` 命中 `CUSTOM` 后会调 `obs_source_get_dark_icon(id)`，拿到路径直接 `QIcon(path)`；返回 NULL 才回退默认图标。主题切换时会自动换对应那一版，不需要重启。

## 为什么第一次改完还是白纸

`obs_module_file()` 靠模块在磁盘上的位置反推 data 目录。我们的 so 是手工放在 `lib/obs-modules/core/` 下的，不属于任何标准安装布局，反推失败，返回 NULL：

```
15:13:55  [remote-camera] 图标路径 dark=(null)（存在=0） light=(null)（存在=0）
```

于是 `GetCustomIcon()` 拿到空路径，还是回退默认图标 —— 看上去"改了没反应"，其实图标文件根本没被找到。

改成三段式查找，第一个命中就用：

1. `$PREFIX/share/obs/obs-plugins/remote-camera/<name>`
2. `~/.config/obs-studio/plugins/remote-camera/<name>`
3. 写死 `/data/data/com.termux/files/usr/share/obs/obs-plugins/remote-camera/<name>`

三段都不中才退回 `obs_module_file()`。返回串用 `bstrdup`，与 OBS 侧的 `bfree` 配对。

验证（rc14）：

```
15:19:11  [remote-camera] 图标路径 dark=/data/data/com.termux/files/usr/share/obs/obs-plugins/remote-camera/icon-dark.svg（存在=1）
          light=…/icon-light.svg（存在=1）
15:19:25  [remote-camera][STAT] 12.5 fps，坏帧 0，解码 14.1 ms/帧
15:19:25  [remote-camera][OUT] 累计输出 141 次，960x540
```

## 图标长什么样

单色线稿：圆角机身 + 顶部取景凸起 + 镜头环（实心内点）+ 右侧两道信号弧（表示远程取流），弧线用青蓝，方便在深色源列表里一眼认出来。两版同一几何，只换配色：

| 文件 | 线条 | 弧线 | 用途 |
|---|---|---|---|
| `icon-dark.svg` | `#EAF0F6` | `#5AC8FA` | 深色主题 |
| `icon-light.svg` | `#1B2430` | `#0A6E9E` | 浅色主题 |

机型 24px 下仍可辨，因为只保留四条主线，没有渐变和阴影。

## 安装位置（Termux）

```
$PREFIX/share/obs/obs-plugins/remote-camera/icon-dark.svg
$PREFIX/share/obs/obs-plugins/remote-camera/icon-light.svg
$PREFIX/lib/obs-modules/core/remote-camera.so   ← 实际被加载
$PREFIX/lib/obs-plugins/remote-camera.so        ← 另一处副本
```

`remote-camera.c` 的 `CMakeLists.txt` 里补了 `install(FILES …)`，按标准布局编译安装时不需要手工拷。

## 资产说明

- `remote-camera-termux-aarch64.so` — rc14，82032 字节，含图标逻辑
- `icon-dark.svg` / `icon-light.svg` — 源列表图标两版
- `CameraStreamingService-1.6.80.apk` — 手机/平板端沿用上一版，无需重装
- `camctl-aarch64` — 沿用上一版
