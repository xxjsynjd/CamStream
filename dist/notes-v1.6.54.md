## v1.6.54：修好老 ROM 上「HTTPS 起不来」的真因

### 症状
小米10S 上服务能跑、能出画面，但日志每次启动都有：

```
HTTPS 起不来，回落明文: java.io.IOException: error constructing MAC:
java.security.InvalidKeyException: No installed provider supports this key:
com.android.org.bouncycastle.jcajce.PKCS12Key
```

结果这台只开了明文口，`https://…` 永远是 000，camctl 一直报「服务端没响应」。

### 真因
`server.p12` 是用 **OpenSSL 3 默认参数**导出的：

```
PKCS7 Encrypted data: PBES2, PBKDF2, AES-256-CBC, Iteration 2048, PRF hmacWithSHA256
Shrouded Keybag:      PBES2, PBKDF2, AES-256-CBC, PRF hmacWithSHA256
```

Android 13 及更老的 ROM 里，PKCS12 只认 `PBE-SHA1-3DES` 那套老算法，读到 PBES2/AES 的文件就在算 MAC 那步炸掉。新系统（平板那台）能读，所以“同一份包，一台能用一台不能”。

### 修法
证书和私钥不动，**只把封装换成老算法重新导出**：

```
openssl pkcs12 -export -in cert.pem -inkey key.pem -out server.p12 \
  -name camstream -passout pass:camstream \
  -keypbe PBE-SHA1-3DES -certpbe PBE-SHA1-3DES -macalg sha1
```

- 证书本身没换，**指纹不变**（`72C29A…67BA4E`），已配对过的客户端 / 证书 pinning 不用重做。
- 现在这两个算法新系统也读，不存在“修老系统坏新系统”的问题。

### camctl 也跟着改了一处
HTTPS 失败后的兜底顺序改成：**同端口明文** → 再退「主端口 -1」。因为 APP 回落明文时端口不变（这台就是 8080 直接讲明文），老逻辑只会去试 8079，永远打空。

### 结果
- 小米10S：`camctl status` 正常出「运行中 / 192.168.105.8 / 端口 8080 / 23 fps / 1920×1080」。
- `camctl-aarch64` 166,328 B。
- `versionCode 61` / `versionName 1.6.54`。
