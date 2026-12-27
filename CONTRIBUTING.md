# 构建与测试 Booth

从仓库根目录运行命令。两个客户端独立构建，共用 [AST 协议](protos/) 和[字幕回放样本](testdata/replay/)。修改协议或字幕逻辑时，请在两个平台上验证。提交问题时附上系统版本、Booth 版本、翻译方向和复现步骤，隐去密钥、个人字幕和音频。

## macOS

桌面端在 [src-tauri](src-tauri/) 和 [ui](ui/)，采集、同传协议与命令行工具在 [crates](crates/)。需要 macOS 14.2 及以上、Xcode 命令行工具、Rust、Node.js 22.18 及以上、pnpm、protoc 和 CMake。

```bash
xcode-select --install   # 已安装时跳过
brew install rust node pnpm protobuf cmake
./scripts/booth          # 安装锁定依赖，打包、验证签名并打开应用
./scripts/booth dev      # 开发窗口和前端热更新
./scripts/booth demo     # 浏览器离线示例，只需 Node.js 和 pnpm
./scripts/booth check    # 格式、Clippy、Rust 测试、类型检查、回放测试和前端构建
./scripts/booth build    # 仅打包和校验签名
```

应用生成在 `target/release/bundle/macos/Booth.app`。本地构建使用临时签名，替换应用后可能需要重新授权系统音频。

### 命令行

```bash
cargo build --locked --release -p booth-cli
./target/release/booth config
./target/release/booth check
./target/release/booth live --from ja --to zh --mode s2t
./target/release/booth translate --input testdata/speech_en_8k.wav \
  --from en --to zh --mode s2s --dump-events events.jsonl --decode-out translation.wav
```

`config` 隐藏密钥。`check` 连接火山服务，`live` 实时采集，按 Ctrl-C 停止。`translate` 按实时速度上传 WAV。输出参数需指定尚不存在的文件。不要提交配置、音频或会话日志。

桌面端与 CLI 共用 `~/.booth/config.json`，CLI 可用 `--config` 指定其他文件。环境变量 `BOOTH_API_KEY` 优先，也可设置 `BOOTH_APP_KEY` 和 `BOOTH_ACCESS_KEY`，资源 ID 可用 `BOOTH_RESOURCE_ID` 覆盖。应用不会将这些环境变量的值写入配置文件。

## Android

用 Android Studio 打开 [android](android/)，安装 Android SDK 37 和 Build Tools 36.0.0。可使用 Android Studio 内置 JDK，或配置 JDK 17 / 21 和 `ANDROID_HOME`。Windows 可在 `android` 下直接运行 `gradlew.bat`。

```bash
./scripts/booth android              # 构建调试 APK
./scripts/booth android install      # 安装到已连接的开发设备
./scripts/booth android check        # JVM 单元测试、Lint 和调试版构建
./scripts/booth android device-test  # 在测试设备上运行仪器测试
```

调试包位于 `android/app/build/outputs/apk/debug/app-debug.apk`。发布版与调试版使用不同签名，请使用专用测试设备。手动验证播放采集时，可运行 `./android/gradlew -p android :audio-fixture:installDebug` 安装独立测试音源，再从 Booth 启动「检测系统音频」，切到测试音源播放。正式 APK 不包含测试音源。

## 提交前

运行所改平台的 `check`，自动化检查不需要火山密钥。涉及采集和浮窗的改动，请在设备上检查首次授权、拒绝授权、开始、切换应用、停止和再次开始。实测云端翻译时使用有权上传的短音频，检查开头与结束时的字幕、译音和导出。

## 发布新版本

从已测试的 `main` 提交推送一个新的稳定版标签即可。以下以 2.0.3 为例。

```bash
git switch main
git pull --ff-only
git tag v2.0.3
git push origin v2.0.3
```

[Release 工作流](https://github.com/sakinijino/booth/actions/workflows/release.yml)会从标签读取版本号，构建并签名 Android APK。每次正式发布都包含 APK、Apple 芯片 Mac 的 DMG 和 `SHA256SUMS.txt`。请保留文件名，确保首页和应用内下载链接始终可用。

只改 Android 时，更新 `android/app/build.gradle.kts` 的默认版本即可，保留桌面端的版本号。工作流会[对比上一个正式版](.github/reuse-macos.sh)。如果变动仅限 Android、相关说明和发布流程，就在 Linux 上下载并校验上一版 DMG，跳过 Mac 构建。发布页标出 DMG 的实际版本。修改 Rust、桌面界面、共享协议、回放样本等内容，或无法确认上一版来源时，会重新构建 Mac 版。校验值不符会停止发布。

- 标签格式为 `v主版本.次版本.修订号`，三个数字都不带前导零。次版本和修订号各不超过 999。Android 的 `versionCode` 由主版本 × 1,000,000 + 次版本 × 1,000 + 修订号生成。请始终递增版本号。
- Android 版从 GitHub 最新正式发布读取唯一的 `Booth-Android.apk`。请保留此文件名、版本号规则和原签名。发布后可用旧版验证齿轮红点、下载校验与系统安装确认。
- 要只检查构建和签名，在 Actions → Release → Run workflow 选择 `main` 并输入测试标签。手动运行不创建 Git 标签，也不发布 Release。
- 签名任务使用 GitHub 环境 `android-release`，仅允许 `main` 和 `v*.*.*` 标签。环境 Secrets 中的 `ANDROID_KEYSTORE_BASE64` 保存 PKCS#12 文件的 Base64 编码，`ANDROID_KEYSTORE_PASSWORD` 保存密码。别名为 `booth`。签名任务独立运行并校验首版证书指纹。请另行加密备份原始文件和密码，勿提交到仓库。构建不需要火山密钥。
