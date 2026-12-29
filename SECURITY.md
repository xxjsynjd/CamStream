# 安全策略 / Security Policy

CamStream（Camera Streaming Service，`com.xxjsynjd.remotecam`）由 **沈诗淳**（GitHub [`xxjsynjd`](https://github.com/xxjsynjd)）个人维护。本文件说明怎么报安全问题、我会怎么处理、哪些问题不在范围内。

CamStream is maintained by a single developer. This file explains how to report a security issue, how it will be handled, and what is out of scope.

---

## 怎么报 / How to report

**唯一渠道：GitHub 私有漏洞报告**

👉 https://github.com/xxjsynjd/CamStream/security/advisories/new

- 报告内容只有仓库维护者可读，不进公开 issue，不会被人提前看到。
- 如果你无法使用 GitHub，可以在 issue 里只写「我有安全问题要报，请开私聊」，**不要贴任何技术细节**，我会单独联系你。
- 请尽量附：受影响版本（App 内「关于」或 `android/app/src/AndroidManifest.xml` 里的 `versionName`）、复现步骤、你的判断（CWE 类型）、影响范围。有 PoC 就贴上，没有也照报。

---

## 支持范围 / Supported versions

版本迭代较快，只对以下版本提供安全修复：

- **最新发行版**：`1.7.177`（versionCode 280）
- **它的前一个发行版**

更早的版本不再单独修复，请先升级到最新版再复现。用旧版本复现出来的问题，如果在新版已不存在，不会被当作漏洞处理。

---

## 我会怎么处理 / Response timeline

| 阶段 | 时限 |
|---|---|
| 确认收到、给出初判 | **3 个工作日内** |
| 高危 / 严重问题出修复 | **30 天内** |
| 中低危问题出修复 | **90 天内** |
| 修复发布后公开 advisory + 申请 CVE | **7 天内** |

如果判断不成立，我会说明理由，不会无声无息地关掉。

---

## 披露政策 / Disclosure policy

- 默认**协调披露**：漏洞细节在修复版本发布前不公开，给用户留升级时间。
- 修复版本发布后，我在仓库 Security → Advisories 发布公告，并向 GitHub 申请 CVE 编号；公告里写清受影响版本、修复版本、CWE 类型和致谢。
- 如果漏洞**已经在公开渠道被讨论或被实际利用**，我会缩短静默期，优先发修复和公告。
- 报告人希望提前公开、或希望延长静默期，可以谈，发我一条消息说明理由即可。

---

## 范围 / Scope

### 在范围内（欢迎报）

- 绕过取流鉴权：未经授权设备取到画面/声音。CamStream 自 1.6.34 起用五道关把这条链堵住——清单密文、配对码、请求签名、TLS + 证书指纹 pinning、APP 用户态身份，**任何一道被绕过都算漏洞**。
- 内置 HTTP 服务（默认 `:12569`）：数据面 `/video` 与管理面（网页控制台、`/api/config`）的未鉴权访问、路径穿越、命令注入、越权改配置。
- 更新模块：伪造更新包、降级攻击、跳过签名校验、劫持四个平台（GitHub / Gitee / 极狐 / AtomGit）的检查结果让 App 下载别的包。
- OBS 插件 `remote-camera` 与局域网接收端处理恶意/畸形流时的内存安全或路径问题。
- 命令弹窗中，**输入并非来自本机操作者**时的注入（例如路径、文件名、远端返回内容被拼进命令）。
- APK 内内置源码包（`assets/camstream-history.bundle`）意外包含密钥、口令、Token 等凭据。
- 把任意普通权限提升为更高权限、或突破 Android 沙箱的行为。

### 不在范围内（设计如此，报了也不当漏洞）

- **命令弹窗能执行 shell 命令、能删文件、能 `find -exec` 批量加载体**：这是功能。输入来自本机操作用户本人，等同于他自己在本机执行。
- 网页控制台能修改服务端配置：前提是已经通过上面五道关，属于授权操作者的正常能力。
- 明文 HTTP 本身：这是局域网内可选的工作模式，需要 TLS 的用户可以开 TLS 并 pin 指纹。
- 需要 root、需要物理接触已解锁设备、需要用户自己在设置里主动打开某开关才能触发的「利用」。
- 单纯扫描器/自动化工具的告警输出，没有复现步骤，也没有说明实际影响。
- 第三方依赖的已知 CVE：请先报给上游项目，我跟随升级。
- 旧版本问题（见「支持范围」）。
- 社会工程、钓鱼、以及「装上这个 App 之后骗子能看到画面」这类前提本身就要求受害者在自己设备上装并授权的场景。

---

## 信任模型 / Trust model

- **无云端、无账号服务器、无广告与统计 SDK**。摄像头/麦克风数据只在局域网内点对点发给经你本人逐台授权的客户端。
- 外发连接只有版本检查：会向 GitHub、Gitee、极狐 GitLab、AtomGit 四个发行版平台各查一次，都能在出站规则里拒绝。
- **只信任这个签名发布的包**，证书 SHA-256：

  ```
  9578acfa272e76eeac9fd63803f143adde8e71c2cacb48919a17e9408c268e04
  ```

  从任何渠道下到的 APK，签名对不上就不是我发的，别装。覆盖安装由 Android 系统校验签名一致性。

---

## 致谢 / Credits

- 报告人默认写进 advisory 的 credits，并作为 CVE 记录的 credits 字段提交。
- 想用什么名义（真名 / GitHub ID / 博客或主页链接 / 匿名）直接告诉我，按你的要求写。
- 同一个问题多人独立报告，按报告时间先后都记上。

---

## English summary

**Report privately:** https://github.com/xxjsynjd/CamStream/security/advisories/new — never open a public issue with details.

**Supported:** latest release `1.7.177` (versionCode 280) and the one before it. Older builds are not patched separately; reproduce on the latest release.

**Response:** acknowledgement within 3 business days, fix for high severity within 30 days, medium/low within 90 days, advisory + CVE request within 7 days of the fix shipping.

**Disclosure:** coordinated by default; details stay private until a fixed release exists. Shorter embargo if the issue is already public or exploited. Extensions are negotiable.

**In scope:** bypassing any of the five stream-authorization gates (manifest ciphertext, pairing code, request signature, TLS with cert pinning, app user identity); unauthenticated access to the HTTP data plane or management console; path traversal, command injection, config tampering; update-package forgery, downgrade attacks, signature-check bypass, hijacking the four release-check endpoints; memory-safety or path issues in the OBS plugin and LAN receiver when handling hostile streams; injection where the malicious input does **not** originate from the local operator; credentials leaking into the embedded source bundle; privilege escalation.

**Out of scope by design:** the command bar executing shell commands (input comes from the local operator), the management console editing config after authorization, plaintext HTTP as a chosen LAN mode, anything requiring root or an unlocked device, scanner output without reproduction steps, known CVEs in third-party dependencies, issues only present in unsupported old versions.

**Only trust packages signed with** `SHA-256 9578acfa272e76eeac9fd63803f143adde8e71c2cacb48919a17e9408c268e04`.

---

最后更新 / Last updated：2026-12-29 · 隐私政策 / Privacy：[PRIVACY.md](PRIVACY.md) · [网页版](https://xxjsynjd.github.io/CamStream/privacy.html)
