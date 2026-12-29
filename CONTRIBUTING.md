# 开发 Booth

在仓库根目录运行命令。只需安装目标平台的工具。自动化测试不需要火山引擎密钥。

## Android

用 Android Studio 打开 [android](android/)，安装 SDK 37 和 Build Tools 36.0.0。命令行可用 Android Studio 自带的 JDK，或设置 JDK 17 / 21 和 `ANDROID_HOME`。

```sh
./scripts/booth android              # 构建调试 APK
./scripts/booth android check        # 单元测试、Lint 和构建
./scripts/booth android install      # 安装到测试设备
./scripts/booth android device-test  # 在设备上跑测试
```

调试包在 `android/app/build/outputs/apk/debug/`，与正式版签名不同。请使用独立的模拟器或测试机。

验证音频采集时，运行 `./android/gradlew -p android :audio-fixture:installDebug` 安装测试音源。在 Booth 点「检测系统音频」，切到测试音源播放。

## macOS

需要 macOS 14.2+、Xcode 命令行工具、Rust、Node.js 22.18+、pnpm、protoc 和 CMake。

```sh
./scripts/booth dev    # 热更新
./scripts/booth demo   # 浏览器离线演示，只需 Node.js 和 pnpm
./scripts/booth check  # Rust 和前端检查、测试及前端构建
./scripts/booth build  # 打包并验证签名
```

应用生成在 `target/release/bundle/macos/Booth.app`。直接运行 `./scripts/booth` 会打包并打开应用。

命令行工具与桌面版共用 `~/.booth/config.json`，也可以设置 `BOOTH_API_KEY`。运行 `cargo run --locked -p booth-cli -- --help` 查看命令。

## 提交与发布

- 提交前运行对应平台的 `check`。修改[共享协议](protos/)或[字幕样本](testdata/replay/)时，两端都要测。反馈问题请附系统版本、Booth 版本和复现步骤，并移除密钥、音频和私人字幕。
- 从已验证的 `main` 推送递增的 `vX.Y.Z` 标签，[Release 工作流](.github/workflows/release.yml)会签名并发布。只改 Android 时更新 [Android 版本](android/app/build.gradle.kts)，工作流会[校验并复用 Mac 安装包](.github/reuse-macos.sh)。在 Actions 手动运行 Release 只做验证。
- 只发 Mac 版时，更新 README 中的 Mac 版本链接，并在打标签的提交说明末尾空一行加 `Reuse-Android: v2.1.2`（换成当前 Android 版本）。工作流会校验并复用原 APK，保留 GitHub Latest 指向 Android 版本，避免手机误报升级。
- 应用内更新依赖原签名和文件名 `Booth-Android.apk`。签名使用 GitHub 环境 `android-release` 的 `ANDROID_KEYSTORE_BASE64` 和 `ANDROID_KEYSTORE_PASSWORD`，密钥别名为 `booth`。请在仓库外备份签名文件和密码。
