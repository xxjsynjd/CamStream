## v1.6.65：控制台里也有设备标识子菜单

### 之前的问题
`ident name xxx` 只能一行直通，跟 `network` 那种「进去一个子菜单、提示符变了、在里头操作」的交换机手感不一致。

### 现在
在 `camctl` 控制台敲 `ident`（不带参数）就进子菜单，提示符变成：

```
<camstream> ident
进入设备标识（设备名称）
设备名称： Camera Streaming Service
  name <新名称> 改名 ｜ reset 恢复默认 ｜ show 再看 ｜ back 退出
ident> show
设备名称： 客房摄像头
ident> name 客房摄像头
配置口令：          ← 写操作先验特权（等同 enable）
已改名为： 客房摄像头
ident> reset
已恢复默认名称： Camera Streaming Service
ident> back
已退出设备标识
<camstream>
```

- 子菜单内命令：`show` / `name <新名称>` / `reset` / `help` / `history` / `back`
- `back|exit|quit` 退出子菜单，`Ctrl+C` 仍然只清行不退出（和 `network` 一致）
- 带参直通仍然保留：`ident name 客房摄像头` 一行完成

### 版本
- `versionCode 72` / `versionName 1.6.65`；`camctl-aarch64` 178,640 B。
