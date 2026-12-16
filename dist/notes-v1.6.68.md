## v1.6.68 —— 手机上直接播放媒体，APP 和终端各一套

手机里的音乐/视频现在不用退出去开别的播放器了，CamStream 自己播，入口两套：APP 主界面一张卡片，和终端里的两条命令。

**APP 主界面**
- 新增「媒体播放器」卡片：曲名、`mm:ss / mm:ss`、可拖动进度条、上一曲/播放暂停/下一曲、音量条、重新扫描曲库
- 进度条每 0.5 秒刷新；拖动时不打架（松手才 seek）；退到后台自动停刷新

**终端**
```
camctl media                # 列曲库，当前曲目打 *，media play <序号> 选曲
camctl player               # 播放控制台
```
`camctl player` 里：`←→` 进度 ±10 秒、`↑↓` 音量 ±5、`回车` 下一曲、`空格` 播放/暂停、`q` 退出；40 格进度条原地重画，切曲自动换标题。

**服务端**
- 新增 `Player`（MediaPlayer 统一管理，所有操作回主线程）
- 新增 `/api/player/status`、`/api/player/list`（读）、`/api/player/ctl`（写，需配对签名/网页 token/登录口令之一）
- 曲库目录可在配置里改（默认 `/sdcard/Music`，空了退 `/sdcard/Download`），支持 mp3/m4a/aac/wav/ogg/flac/opus/mp4/mkv/webm/3gp/ts

**素材打包**
- `camctl-aarch64` 已同步重编（`media` / `player` 进帮助与分发）
- OBS 插件二进制沿用 1.6.42（本次未改插件侧）
