# CamStream v1.6.80

从 1.6.75 到 1.6.80，这一批改动集中在「播放器」和「APP 界面」上，插件侧沿用 1.6.75 的 rc12。

## 新：麦克风输入（1.6.76）

- 主界面复选框「启用麦克风输入」，状态存在 `Config.micon`，服务重启按配置自恢复
- 新端点 `GET /api/mic`：`audio/L16;rate=48000;channels=2`，与 `/api/audio` 同性质（私网直连放行），关闭时返回 `{"error":"mic off"}`
- 采集链：`AudioRecord` MIC 44.1k 单声道 → 线性插值重采样 48k → 复制双声道 16bit LE → 2 秒环形缓冲 → 50ms 一块（19200 字节）写出。**不写 AudioTrack**，声音只走网络
- 权限补齐：`RECORD_AUDIO`、`FOREGROUND_SERVICE_MICROPHONE`，前台服务类型 `camera|dataSync|microphone`——Android 14 起不声明 `microphone` 类型，后台录音会被系统拦成静音数据

## 修：拖动进度条后回原点（1.6.77）

根因在 `Pcm` 解码循环：

```java
posMs = (long) (framesOut * 1000L / RATE);   // 漏了本段起点
```

`framesOut` 在 seek 后清零，于是位置从 0 重新数，而 `/api/player/status` 的 `pos` 正是这个值 → 时间显示（APP 手算）跳到了目标，进度条（服务端 pos）回到原点。加 `baseMs` 记录本段起点：

```c
posMs = baseMs + (long) (framesOut * 1000L / RATE);
```

另外 seek 是异步的（解码线程下一轮才真正跳），松手后 900ms 内先用目标位置顶住显示，避免 ticker 拿旧位置把进度条拽回。`camctl player` 的方向键也改成发完 seek 立即按目标位置重画。

## 新：播放列表 + M3U8 导入导出（1.6.78）

- 主界面新增播放列表，列出当前队列，点一行即切播，当前曲金色高亮
- 「导入播放列表（M3U8，导入即播放）」：UTF-8 逐行解析，`#` 开头的注释/`#EXTINF` 全跳过，支持 `file://` 前缀与 `%20` 转义
- 跨设备同名回退：电脑上 Audacious 导出的 m3u8 全是那台机的绝对路径，手机上不存在时退回「按同名文件在当前曲库目录里找」
- 「导出播放列表（M3U8）」：标准 `#EXTM3U` + `#EXTINF:-1,名称` + 绝对路径，Audacious / VLC 可直接打开

## 修：列表空表 / 全局滚动（1.6.79）

- 列表看起来「没有名字」其实是系统 `simple_list_item_single_choice` 的黑字配深色底。改成自绘 `BaseAdapter`：常规项 `#E5E7EB`、当前项 `#F0B429`、行底色交替、长文件名中段省略
- 列表嵌在 `ScrollView` 里时父级会抢竖向手势，导致列表里外都在滚整页。加 `requestDisallowInterceptTouchEvent(true)`（按下/移动）与 `false`（抬手/取消），并 `return false` 让事件照常交给 ListView

## 新：播放列表集合 + 自动化切换器（1.6.80）

照 OBS 的「场景集合」做的：

- 多套命名播放列表，同一时刻只有一套「当前集合」生效，切一套 = 换整条队列并立刻开播
- 当前集合名持久化，重启回到那一套；落盘 `playlists.json`（APP 私有目录）
- 集合只存路径，应用时过滤已不存在的文件；整集合都失效则回落曲库目录
- 「集合管理」：新建（把当前队列存成一套）、重命名、删除（至少保留一套）、从 M3U8 导入为新集合（名字取文件名，重名自动加后缀）、导出当前集合

自动化切换器：

- `☑ 自动切换集合` + 分钟数。填 N：每 N 分钟按声明顺序轮换到下一套；填 0：当前集合整轮播完（序号回到 1）再换
- 判定在 500ms 的 UI 心跳里做（分钟模式比时间差，整轮模式看序号回跳），只有一套集合时不动

## 资产

- `CameraStreamingService-1.6.80.apk`（149 KB，versionCode 87，签名 SHA-1 `bff7221faa7e9334f4f7ea31f44fa2ec4d20e0ff`）
- `camctl-aarch64`（Termux 控制台，含 seek 后即时重画）
- `dist/remote-camera-termux-aarch64.so` 仍是 v1.6.75 的 rc12（修 OBS 画布全黑那版）
