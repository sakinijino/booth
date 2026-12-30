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

## iPhone

需要 Xcode 27+ 和 iOS 27+。首次打开 Xcode 时完成组件安装，在 Settings → Accounts 登录 Apple 账户。真机调试时，连接并信任 Mac，在 iPhone 上打开「设置 → 隐私与安全性 → 开发者模式」。

用 Xcode 打开 [Booth.xcodeproj](ios/Booth.xcodeproj)，选中 Booth 目标，在 Signing & Capabilities 选择自己的 Team。选择 iPhone，按 `⌘ R` 安装。若标识符已被占用，可在本机换成唯一的 Bundle Identifier。请勿提交个人签名设置或 API 密钥。

```sh
./scripts/booth ios test   # 在 Mac 上离线验证翻译流程、音频和导出
./scripts/booth ios check  # 测试并构建未签名的 iPhone 应用
./scripts/booth ios run    # 打开独立的 iPhone Air 模拟器，需要 iOS 27 模拟器运行时
./scripts/booth ios ui-test  # 在同一台模拟器检查设置、双语字幕和横屏控制
```

模拟器可用于检查首页、预览和导出。iOS 27 的 [ScreenCaptureKit](https://developer.apple.com/documentation/screencapturekit/capturing-screen-content-on-ios) 需要真机。验证时先用「仅字幕」，再打开「语音同传」，切到播放器后确认画中画和后台采集持续工作，译音没有被重复翻译。

### TestFlight

[TestFlight 工作流](.github/workflows/testflight.yml)和 Android、Mac 的 Release 独立运行。

- 从 `main` 手动运行时，默认只测试和归档。勾选 `upload` 才会签名上传。版本留空时沿用 Xcode 工程版本。
- 给 `main` 历史中的提交打 `ios-vX.Y.Z` 标签只上传 iPhone 版。打 `vX.Y.Z` 标签则三个平台分别执行发布。iPhone 上传后仍需等待 Apple 处理和[外部测试审核](https://developer.apple.com/help/app-store-connect/test-a-beta-version/invite-external-testers/)。

首次发布先在 App Store Connect 创建 `com.sakinijino.booth.ios` 对应的 App。仅在受保护的 GitHub 环境 `ios-testflight` 保存 `APPLE_TEAM_ID`、`ASC_ISSUER_ID`、`ASC_KEY_ID`、`ASC_PRIVATE_KEY`（完整的多行 `.p8` 内容）。使用具有云签名和上传权限的专用[团队 API 密钥](https://developer.apple.com/documentation/appstoreconnectapi/creating-api-keys-for-app-store-connect-api)。团队密钥的权限可能覆盖其他 App，须限制发布分支和标签。构建与上传都不使用火山密钥。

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

- 提交前运行对应平台的 `check`。修改[共享协议](protos/)或[字幕样本](testdata/replay/)时，三个平台都要测。反馈问题请附系统版本、Booth 版本和复现步骤，并移除密钥、音频和私人字幕。
- 从已验证的 `main` 推送递增的 `vX.Y.Z` 标签，[Release 工作流](.github/workflows/release.yml)会签名并发布。只改 Android 时更新 [Android 版本](android/app/build.gradle.kts)，工作流会[校验并复用 Mac 安装包](.github/reuse-macos.sh)。在 Actions 手动运行 Release 只做验证。
- 只发 Mac 版时，更新 README 中的 Mac 版本链接，并在打标签的提交说明末尾空一行加 `Reuse-Android: v2.1.2`（换成当前 Android 版本）。工作流会校验并复用原 APK，保留 GitHub Latest 指向 Android 版本，避免手机误报升级。
- 应用内更新依赖原签名和文件名 `Booth-Android.apk`。签名使用 GitHub 环境 `android-release` 的 `ANDROID_KEYSTORE_BASE64` 和 `ANDROID_KEYSTORE_PASSWORD`，密钥别名为 `booth`。请在仓库外备份签名文件和密码。
