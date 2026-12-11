# Windows x64 交叉编译

OBS 官方只给源码、不给 Windows 版 libobs 开发包，所以这里用两条普通手段绕过去：

1. **导入库**：`dlltool` 按 `obs.def`（我们实际调用的 22 个符号）生成 `libobs.a`，链接期只记录“运行期从 obs.dll 取”，不需要真 `.dll`。符号名已对照 `libobs.so` 的导出表逐项核对。
2. **导出控制**：静态链进去的 libjpeg 会把上千个符号写进导出表，用 `--exclude-all-symbols` + `module.def` 只保留 `obs_module_load` / `obs_module_ver` / `obs_module_set_pointer` / `obs_module_description`。

```bash
bash build-win.sh
```

产物 `remote-camera.dll` 装到：

```
%ProgramData%\obs-studio\plugins\remote-camera\bin\64bit\remote-camera.dll
```

或

```
%APPDATA%\obs-studio\plugins\remote-camera\bin\64bit\remote-camera.dll
```

重启 OBS 后「来源 → ＋」里应出现「远端摄像头（网络取流）」。

**注意**：这条链路只在 Linux/Termux 上验证到“编译链接通过、导入符号与 libobs 导出表一致”，没有在 Windows 实机加载过。若 OBS 加载时报缺少入口点，请把日志里的具体符号贴出来。
