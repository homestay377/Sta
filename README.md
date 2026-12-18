# StockDesk

一个把单文件 HTML 工作台封装成 Android 原生 App 的极简外壳工程，附带一套开箱可用的 GitHub Actions 打包流水线：推代码即出签名 APK。

## 一、这是什么

StockDesk 的前身是一份 507,368 字节的自包含 HTML 文件（`app/src/main/assets/index.html`），行情抓取、图表绘制、自选股管理、CSV 导出全部由这一个文件里的 JavaScript 完成，不依赖任何 CDN 与后端服务。本仓库做的事情只有一件：给它套一个 Android 壳。

- 壳层结构：`MainActivity.kt` 负责创建 WebView、加载 `file:///android_asset/index.html`、处理返回键与下载；`WebBridge.kt` 通过 `@JavascriptInterface` 暴露少量原生能力给页面 JS 调用。
- 原生能力清单（`window.AndroidBridge.*`）：`getVersion()`、`isOnline()`、`saveJson(key, json)`、`loadJson(key)`、`listKeys()`、`removeJson(key)`、`toast(msg)`、`pickFile()`、`share(text)`、`openUrl(url)`。
- 持久化落在 SharedPreferences 的 JSON 字符串上，卸载应用即清空，不写外部存储（只有导出 CSV 时经 `DownloadManager` 落到公共下载目录）。
- 网络层：`network_security_config.xml` 对 eastmoney 的行情域名显式放行明文与用户证书，其余域名走系统信任链；`usesCleartextTraffic` 打开仅为兜底，实际接口都是 https。
- compileSdk 35 / minSdk 24 / targetSdk 34，AGP 8.6.1 + Kotlin 1.9.24 + Gradle 8.7，纯 Kotlin，无 native 代码，无第三方 SDK。

## 二、三种用法

1. **纯网页**：直接双击 `app/src/main/assets/index.html` 用桌面浏览器打开。所有本地功能可用，仅 `AndroidBridge` 相关能力（存盘、分享、选文件）不存在，代码里已做 `typeof` 探测，缺失时自动降级到 `localStorage`。
2. **装成 App**：下载 Releases 里的 `StockDesk-signed.apk` 直接安装。这是推荐方式，桌面图标、全屏、返回键、离线可用、文件导出都正常。
3. **自己改再装**：fork 或克隆本仓库，改 `app/src/main/assets/index.html` 或 Kotlin 层，push 后由 Actions 自动构建，到 Actions 的 Artifacts 或 Releases 取产物。

三种用法共用同一份 HTML，改一处三处生效，不存在版本分叉。

## 三、一键构建（GitHub Actions）

前置条件只有一个：一个 GitHub 账号，无需本地装 JDK、Android SDK、Gradle。

1. **把代码放进 GitHub**。两种走法：
   - Fork 本仓库，改完直接在自己仓库里跑；
   - 新建空仓库，把本目录内容整体推上去：
     ```sh
     git init
     git add -A
     git commit -m "init: StockDesk Android shell"
     git branch -M main
     git remote add origin https://github.com/<你的用户名>/<仓库名>.git
     git push -u origin main
     ```
2. **触发构建**。push 到 `main` / `master` 会自动触发（只改 `*.md` 或 `.github/**` 的提交被 `paths-ignore` 跳过）。想手动跑就进仓库的 **Actions** 页，左侧选 `Build Signed APK`，右上角 **Run workflow**，`version_name` 可填 `1.0.0` 之类，点绿色按钮。
3. **等 3–6 分钟**。首次构建要下载 Gradle 发行包、AGP、Android SDK 平台包，通常 5 分钟上下；之后有缓存，2–3 分钟。进度在 run 页面按步骤展开可见。
4. **取 APK**。构建成功后有两个入口：
   - **Releases**：workflow 最后一步用 `softprops/action-gh-release@v2` 建 tag `v<version_name>` 并挂上 `StockDesk-signed.apk`，在仓库首页右侧 Releases 区点进去下载；
   - **Artifacts**：run 页面底部 `StockDesk-APK` 压缩包，解压即得同名 APK。
5. **首次跑完务必再取一次 `keystore-backup`**。原因见 `keystore/README.md`：不把密钥固化回仓库，下次构建会换一把新钥匙，装新版时系统会因签名不一致拒绝覆盖。把 artifact 里的 `release.keystore.b64` 提交到 `keystore/` 目录即可一劳永逸。

流水线内部按顺序做这些事：checkout → JDK 17（temurin）→ Android SDK → 安装 `platforms;android-35`、`build-tools;35.0.0` → 缓存 `~/.gradle` → 还原或生成 keystore 并写 `keystore.properties` → 缺 wrapper jar 时补 `gradle wrapper --gradle-version 8.7` → `assembleRelease` → `zipalign -p -f 4` → `apksigner sign` 并 `verify --print-certs` 打印证书指纹 → 上传 APK 与密钥 artifact → 建/更新 Release。

## 四、手动构建（本地）

需要 JDK 17、Android SDK（platform 35 + build-tools 35.0.0），环境变量 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT` 指向 SDK 根目录，并在 `local.properties` 写 `sdk.dir=...`（该文件已被忽略）。

```sh
./gradlew assembleDebug          # 调试包，签名用 debug 证书
./gradlew assembleRelease        # 正式包；无 keystore.properties 时回落 debug 签名
```

产物在 `app/build/outputs/apk/{debug,release}/`。想用正式签名，先在仓库根目录写 `keystore.properties`（四项：`storeFile`、`storePassword`、`keyAlias`、`keyPassword`），`app/build.gradle.kts` 检测到文件且文件存在就切到 release 签名配置；否则打印一行警告后仍用 debug 签名，保证 `assembleRelease` 永远能出包。

仓库里另有 `scripts/make-keystore.sh`（用 keytool 生成自用密钥）和 `scripts/sign-apk.sh`（对已构建 APK 做 zipalign + apksigner），配合 `Makefile` 的 `make apk` / `make sign` 目标，适合不想碰 Gradle 签名的场景。

## 五、更新内嵌 HTML 内容

页面逻辑全在 `app/src/main/assets/index.html` 这一个文件里，更新流程就是替换文件：

1. 本地改好新版本 HTML（保持单文件、无外部依赖，避免 WebView 里出现混合内容拦截）。
2. 用新文件覆盖 `app/src/main/assets/index.html`，确认大小变化符合预期：`wc -c app/src/main/assets/index.html`。
3. 顺手改 `app/build.gradle.kts` 里的 `versionCode`（每次 +1）和 `versionName`，否则装新版时系统会判定为同版本。
4. `git add -A && git commit -m "feat: update workbench html" && git push`。

push 的这次提交不在 `paths-ignore` 范围内，Actions 会立刻开跑，几分钟后 Releases 出现新 APK。也可以完全不动 HTML，只改 Kotlin 壳层或资源文件，流程一样。

如果只想验证 HTML 改动而不出包，浏览器直接打开该文件即可，AndroidBridge 缺失时会自动降级。

## 六、数据口径

- **行情来源**：东方财富公开行情接口（`push2.eastmoney.com`、`push2his.eastmoney.com`、`push2ex.eastmoney.com`、`searchapi.eastmoney.com`、`quote.eastmoney.com` 及其子域），JSONP 回调方式取数，不走任何自建中转。
- **刷新节奏**：页面内的轮询间隔由 JS 侧控制，切到后台时 WebView 暂停 JS，恢复前台后补一次全量刷新。
- **字段含义**：现价、涨跌幅、成交额、换手率等字段原样沿用接口返回值，未做二次加工；K 线前复权处理在页面内完成。
- **本地数据**：自选股、分组、参数设置以 JSON 字符串存在 SharedPreferences（经 `saveJson` / `loadJson`），键名由页面 JS 指定，`listKeys` 可枚举，`removeJson` 单键清除。应用不做云同步，不采集任何设备信息。
- **导出**：CSV 经 `DownloadManager` 写入公共 `Download` 目录，文件名带时间戳。
- **免责**：数据来自第三方公开接口，可能延迟、缺失或口径变化；本应用仅做展示与本地整理，不构成任何投资建议。

## 七、已知限制

- 接口是公开行情源，无 SLA、可能改版或限流；改版时需要更新 HTML 里的解析逻辑，壳层无需改动。
- 只支持 Android 7.0（API 24）及以上；WebView 依赖系统组件，旧机型上建议先在系统里更新 Android System WebView。
- 页面体积约 500 KB 且全部内联，冷启动首次解析有几百毫秒开销，属正常现象。
- 不支持多进程、不申请通知权限（下载进度借 `DownloadManager` 的系统通知）。
- 未做混淆（`isMinifyEnabled = false`），因为 WebView 壳依赖 JS 桥的方法名字符串，混淆会切断调用；代价是包体略大、反编译门槛低。
- CI 生成的默认密钥口令是固定的 `stockdesk`，仅供个人自用；对外分发请换成自己的密钥并用 Secrets 传参。
- `release.keystore.b64` 若提交进公开仓库，等于公开私钥，任何人都能签出同签名 APK，务必评估这一点。
- 未适配平板分栏与大屏多窗口布局，横屏仅做 `configChanges` 不重建。

## 八、目录结构

```
.github/workflows/android.yml            CI：JDK17 + SDK35 → assembleRelease → zipalign → apksigner → Release
.gitignore                               忽略 build/、.gradle/、keystore.properties、明文 *.keystore
LICENSE                                  MIT
README.md                                本文件
settings.gradle.kts                      仓库源与模块声明，include(":app")
build.gradle.kts                         插件版本锁定（AGP 8.6.1 / Kotlin 1.9.24）
gradle.properties                        JVM 参数与 AndroidX 开关
gradle/wrapper/gradle-wrapper.properties Gradle 8.7 发行包地址
gradlew / gradlew.bat                    POSIX 与 Windows 启动脚本
keystore/README.md                       密钥固化流程与安全说明
keystore/release.keystore.b64            可选：Base64 密钥，提交后可跨构建复用同一签名
setup/keystore.b64                       密钥生成步骤备忘，不含任何真实密钥
Makefile                                 make apk / make sign 等本地快捷目标
scripts/make-keystore.sh                 keytool 生成自用密钥
scripts/sign-apk.sh                      zipalign + apksigner 手动签名
app/build.gradle.kts                     模块配置，含 signingConfigs 与 release 回落逻辑
app/proguard-rules.pro                   保留 JS 桥方法名的规则
app/src/main/AndroidManifest.xml         权限、Activity、网络安全配置引用
app/src/main/java/com/wb/stockdesk/MainActivity.kt   WebView 宿主与返回键处理
app/src/main/java/com/wb/stockdesk/WebBridge.kt      @JavascriptInterface 原生能力
app/src/main/assets/index.html           单文件工作台，507,368 字节
app/src/main/res/values/*.xml            字符串、颜色、主题、图标背景
app/src/main/res/values-night/themes.xml 深色主题
app/src/main/res/xml/network_security_config.xml  行情域名信任配置
app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml 自适应图标
app/src/main/res/drawable/ic_launcher_foreground.xml 图标前景矢量
```

许可证：MIT，见 `LICENSE`。