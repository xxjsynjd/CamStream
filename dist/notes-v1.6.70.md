## v1.6.70 —— 曲库可换目录，声音改走 OBS（手机不发声）

两条要求一起落地。

**① 曲库目录自定义**
- APP：播放器卡片下面「曲库文件夹」按钮，弹框直接填绝对路径（`/sdcard/车载音乐`、`/storage/emulated/0/我的歌` 都行），确定即换目录并重扫
- 终端：`camctl media dir /sdcard/车载音乐`
- 接口：`/api/player/ctl?a=dir&d=<路径>`（写操作，走原来的口令/配对关卡）；路径会写进配置，重启还在

**② 音频不走手机扬声器，走 OBS**
播放引擎从 MediaPlayer 换成自解封装 + MediaCodec 解码：
- 解出来的 PCM 一律不写 AudioTrack，手机完全静音
- 统一重采样成 **48 kHz / 双声道 / 16 bit 小端**，按 1x 实时速度产出（不抢跑），开流时清掉积压，免得一上来先放 3 秒旧数据
- 新增 `GET /api/audio`（长连接裸 PCM），给插件当音频源
- OBS `remote-camera` 插件新增音频线程：拉 `/api/audio` 喂 `obs_source_output_audio`，属性页多了「接收手机音频」开关和 0–4.0 增益滑杆（默认开、1.0）

**实现要点**
- `Pcm.java`：MediaExtractor 找音轨 → MediaCodec 解码 → 线性插值重采样 → 环形缓冲（上限 3 秒，没人拉就丢最老，进度照走）
- seek / 暂停 / 音量全部是标记位，不抢锁；音量作用在送出去的 PCM 上（因为本地没声）
- 曲目播完自动下一曲，`/api/player/status` 多了 `rate` / `ch` 两个字段

**注意**：插件的 `.so` 是 aarch64，塞进平板的 `$PREFIX/lib/obs-plugins/` 才生效；属性里「接收手机音频」勾上后在 OBS 混音器里就能看到这路声音。
