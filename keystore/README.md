# keystore 目录说明

这个目录存放**签名用的密钥材料**。仓库里只提交 Base64 编码后的 `release.keystore.b64`，明文 `.keystore` 被 `.gitignore` 忽略，永远不会进入版本库。

## 为什么是这样设计的

GitHub Actions 的 runner 每次都是全新的空机器，上一次构建生成的东西不会留到下一次。所以第一次构建时 CI 会临时生成一对随机 RSA 密钥，用它签名 APK；如果没人把这对密钥留下来，第二次构建就会生成另一对，签出的 APK 签名指纹不同，用户安装时会被系统拒绝覆盖安装（只能先卸载旧版）。为了打破这个循环，workflow 里做了两件事：

1. 若仓库里存在 `keystore/release.keystore.b64`，就解码还原成 `release.keystore` 复用；
2. 若不存在，就现场 `keytool -genkeypair` 生成一对，再 `base64` 编码写回 `keystore/release.keystore.b64`，并作为 artifact 上传。

## 固化密钥的三步操作

1. 跑一次 Actions（push 或手动 Run workflow）。

2. 在本次 run 页面底部的 Artifacts 区下载 `keystore-backup`，解压得到 `release.keystore.b64`。

3. 把该文件放回仓库的 `keystore/` 目录并提交：

```sh
cp ~/Downloads/release.keystore.b64 keystore/release.keystore.b64
git add keystore/release.keystore.b64
git commit -m "chore: pin release keystore"
git push
```

从这之后每次构建都会命中 `STATUS=restored from repo` 分支，用同一把钥匙签名，版本之间可以互相覆盖安装。

## 密钥口令

CI 里的默认口令固定为 `stockdesk`（storePassword / keyPassword / alias 都是它），仅用于本地个人构建。想换口令就同时改 `.github/workflows/android.yml` 里 `Generate or restore keystore` 步骤和 `Sign APK` 步骤的参数，两处必须一致。

本地已经有自己的 keystore 时，不必走 CI 生成流程：在仓库根目录写一个 `keystore.properties`（已被忽略，不会泄露）：

```properties
storeFile=/absolute/path/to/your.keystore
storePassword=yourStorePass
keyAlias=yourAlias
keyPassword=yourKeyPass
```

`app/build.gradle.kts` 检测到这个文件存在就使用正式签名，不存在则回落到 debug 签名（仍可 assembleRelease，只是签名是调试证书）。

## 密钥丢失的后果

`release.keystore` 一旦丢失且没有 `.b64` 备份，就无法再签出与旧版同签名的 APK。此时唯一的出路是让用户卸载旧版再装新版；数据存在 App 私有目录里，卸载即清空。所以 `keystore-backup` artifact 建议长期保留，或者把 `release.keystore.b64` 提交进**私有**仓库。

## 安全提示

`release.keystore.b64` 提交进公开仓库等于公开你的签名私钥，任何人都能签出与你同签名的 APK 冒充更新。个人自用、只装自己设备的情况下影响有限；一旦要分发给别人，请改用私有仓库保存密钥、或用 GitHub Secrets 传 `KEYSTORE_B64` 环境变量并在 workflow 里解码。