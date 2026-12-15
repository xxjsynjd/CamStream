## v1.6.62：修 webpass 参数被吃掉（设了密码却只显示用法）

### 现象
```
u0_a372 ~> camctl webpass 820204shen
控制台登录密码： 没设（进控制台不拦）
  用法：camctl webpass <新密码> | webpass clear | webpass show
```
密码给了，却走了「看状态」那一支。

### 原因
`run_cmd()` 里 `argv[0]` 已经是子命令本身（`webpass`），我在分发行又做了一次 `(argc - 1, argv + 1)` 的位移，于是 `cmd_webpass` 拿到的 `argc` 是 1、`argv[1]` 是 NULL —— 正好命中 `argc < 2` 的“只看状态”分支。密码在位移时被丢在 `argv[0]` 外面，等于没传进来。

### 修法
分发行改成原样传 `(argc, argv)`，并在旁边留了一句注释，防止以后又挪一次。

### 版本
- `versionCode 69` / `versionName 1.6.62`；`camctl-aarch64` 172,880 B。
