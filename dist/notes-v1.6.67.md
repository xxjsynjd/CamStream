## v1.6.67 —— 用户视图只读，写操作必须进配置视图

按交换机 `login / enable` 的权限分层，把 `camctl config` 的两级视图改成真正不一样：

**用户视图 `<设备名>`（只读）**

```
display status / display current-configuration / display network
ident show        local show        history [clear]      help      quit
system-view       ← 输配置口令后进配置视图
```

**配置视图 `[设备名]`（可写）**

```
camera / preset / quality / mode / fps / rot / port
ident [name|reset]      local address|clear      network ...
remote https|ssh|off    save config              reload
reset password          export / import          return
```

用户视图里敲任何写命令，一律回：

```
不能执行： save 是写操作，用户视图只读 —— 先 system-view 再改
```

改动全部在客户端 `camctl`，服务端与 APK 逻辑未动（APK 仅版本号跟进）。

- `camctl`：新增 `cfg_need()` 守卫；`save` / `reload` / `remote <x>` / `reset password` / `ident name|reset` / `local address|clear` / `network` / `export` / `import` / 七项采集参数全部前置于守卫；只读侧保留 `display *` / `status` / `ident show` / `local show` / `history`。
- `display network` 现在真的打印规则表（之前会掉进运行状态分支）。
- `help` 按当前视图分两段列命令，不再把写命令混进用户视图。
