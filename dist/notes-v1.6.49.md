## 改设置改不进去的真原因：被门禁挡了，不是没保存

上一版把「每次改配置都验口令」补上了，但另一件事暴露出来：Windows 上的 Chrome 从头到尾没有配对 token（服务端日志里一次「网页已配对」都没有），所以它的写请求全部撞在「清单 + 已配对签名 / 网页 token」这关，回 `signature required`，配置压根没落盘。页面 1 秒后重新读 `/api/status`，把旧值填回控件里 —— 看上去就是"改了又被改回去"。

日志原话（16:49 起，来自 10.224.86.134）：

```
改配置被拒（app not paired）：10.224.86.134 app=anon
```

### 改法
口令本身就能证明是本人，所以把口令提成写操作的第三条通道：

- `/api/config`、`/api/save`、`/api/reload`：放行条件从「已配对签名 或 网页 token」+「口令」
  改成「已配对签名 或 网页 token 或 口令正确」，且口令仍然必验。
- 没签名、没 token、口令也不对 → 回 `pass or signature required`（网页那边按"口令不对"提示，不再误弹配对框）。
- 清单（`X-Cam-Manifest`）要求不变。
- `/api/guard/request`（重置口令）保持原样：重置是"忘了口令"的场合，不能用口令给自己开路。

### 现状
- `versionCode 56` / `versionName 1.6.49`；APK 119,313 B；签名 SHA-256 不变 `9578acfa…68e04`。
- camctl 与 Windows 资产本轮未重编。
