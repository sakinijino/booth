# Booth

给正在播放的声音配上实时双语字幕。看英文视频、日语直播时，可以只看中文，也可以让 Booth 朗读译文。支持 **macOS 14.2+** 和 **Android 10+**。

| 平台 | 快速启动 | 系统音频 | 浮动字幕 |
| --- | --- | --- | --- |
| macOS | 打开 `Booth.app` 或运行 `./scripts/booth` | Core Audio Process Tap，支持保留或静音原声 | 独立置顶窗口，支持拖动和缩放 |
| Android | 安装 APK 或运行 `./scripts/booth android install` | 播放应用需允许系统采集，保留原声 | 跨应用悬浮窗，支持拖动、切换字号和回看 |

安装包运行时无需 Python、虚拟声卡或 FFmpeg。两个客户端共用 [AST 协议](protos/) 和[回放样本](testdata/replay/)。开发者可以单独构建任一平台。

![macOS 离线双语字幕](docs/booth.png)

<p>
  <img src="docs/android/home.png" width="30%" alt="Android 主界面">
  <img src="docs/android/transcript.png" width="30%" alt="Android 双语字幕">
  <img src="docs/android/overlay.png" width="30%" alt="Android 跨应用悬浮字幕">
</p>

## 第一次使用

1. 点 **体验离线字幕**。示例使用内置英文和中文文本，不录音、不联网、无需密钥。
2. Android 上可先点 **实时字幕 → ⋯ → 检测系统音频**。授权后切到视频应用开始播放。检测最长 30 秒，结果显示在 Booth 和已开启的悬浮窗中，不保存或上传音频。
3. 在[火山引擎](https://docs.volcengine.com/docs/doubao-voice/simultaneous-interpretation?lang=zh)开通同声传译服务。在 **配置服务** 中填入 API Key，旧版用户可切换为 App Key 和 Access Key。资源 ID 默认为 `volc.service_type.10053`。点 **测试连接** 后保存。两台设备需要分别配置。
4. 选 **英语 → 中文** 或 **日语 → 中文**，选择 **仅字幕** 或 **语音同传**，再点 **开始翻译**。按系统提示授权。点击 **浮动字幕** 后切换到正在播放内容的应用。
5. 结束时点 **停止翻译**，等待尾句完成后导出。关闭 Mac 主窗口或切换 Android 应用时翻译仍在继续，可从菜单栏或系统通知停止。

**隐私与费用**　实时翻译会将允许采集的应用播放音频发送至火山引擎，可能产生费用。请在开始前暂停其他音源，确保有权使用被翻译的内容。离线演示、音频检测均不调用翻译服务。

## 常用操作

| 想做什么 | 怎么做 |
| --- | --- |
| 听原声看字幕 | 选 **仅字幕**。关闭 **显示原文** 可只看译文 |
| 听中文译音 | 选 **语音同传**，译音音量可调至 0–150%。Mac 默认静音原声，可勾选 **保留原声**。Android 会同时播放原声 |
| 回看和导出 | 在主窗口向上滚动即可回看，点 **回到最新** 恢复跟随。支持复制全文，导出 TXT、SRT、JSON 到下载文件夹 |
| Mac 快捷键 | `⌘ Enter` 启停，`⌘ ,` 打开设置 |
| Android 悬浮字幕 | 允许“显示在其他应用上层”，拖动标题栏移动，点 **Aa** 调整字号。关闭浮窗不会停止翻译 |

字幕只保留在本次运行的内存中。导出只包含已定稿的句子，SRT 还需要有效时间码。关闭 **显示原文** 后导出只含译文。

## 从源码构建 Android

在 Android Studio 中打开 [android/](android/)，安装 Android SDK 37、Build Tools 36.0.0，使用内置 JDK。命令行可用 JDK 17 或 21，并配置 `ANDROID_HOME`。从仓库根目录运行以下命令。

```bash
./scripts/booth android           # 构建可安装的调试 APK
./scripts/booth android install   # 安装到已连接的测试设备
./scripts/booth android check     # 单元测试、Lint 和 APK 构建
```

APK 位于 `android/app/build/outputs/apk/debug/app-debug.apk`。只需安装主应用。系统可能把授权提示写作“麦克风”和“共享屏幕”。Booth 只读取允许采集的播放音频，不打开麦克风或获取画面。通话、禁止采集的应用和部分受保护媒体无法翻译。详见 [Android 使用与排查](android/README.md) 和 [Android 官方采集规则](https://developer.android.com/media/platform/av-capture)。

## 从源码构建 macOS

Mac 上准备好 Xcode 命令行工具、Rust、Node.js 22.18+、pnpm、protoc 和 CMake。首次安装可使用 Homebrew。

```bash
xcode-select --install  # 已安装命令行工具可跳过
brew install rust node pnpm protobuf cmake
```

在仓库根目录运行以下命令。首次构建会安装锁定的依赖。

```bash
./scripts/booth
```

生成的独立应用位于 `target/release/bundle/macos/Booth.app`，可以复制到“应用程序”文件夹。默认使用本地临时签名，未经过 Apple 公证。更换构建版本后系统可能再次询问录音权限。

| 命令 | 用途 |
| --- | --- |
| `./scripts/booth build` | 仅打包并校验签名 |
| `./scripts/booth dev` | 启动 Tauri 开发窗口，支持前端热更新 |
| `./scripts/booth demo` | 在浏览器试用字幕和导出，只需要 Node.js 和 pnpm |
| `./scripts/booth check` | 格式、Clippy、Rust 测试、前端类型检查、回放测试和生产构建 |

## macOS 命令行

```bash
cargo build --locked --release -p booth-cli
./target/release/booth config                   # 检查配置，隐藏密钥
./target/release/booth check                    # 连接服务，不采集声音
./target/release/booth live --from en --to zh --mode s2t
./target/release/booth live --mode s2s --volume 85 --unmuted
./target/release/booth translate --input testdata/speech_en_8k.wav \
  --mode s2s --dump-events events.jsonl --decode-out translation.wav
```

`live` 按 Ctrl-C 停止。文件翻译按实时速度读取 WAV 并上传。录音、翻译与字幕文件可能包含敏感内容，请妥善保存。为避免覆盖已有记录，`--out`、`--dump-events` 和 `--decode-out` 需要新的输出路径。

桌面端和 CLI 共用 `~/.booth/config.json`。密钥以明文保存在本机，应用保存时设置为仅当前用户可读写。可用 `BOOTH_API_KEY` 或 `BOOTH_APP_KEY` 与 `BOOTH_ACCESS_KEY` 覆盖本机密钥，单密钥优先。可选 `BOOTH_RESOURCE_ID`。环境变量的值不会写入配置。CLI 可用 `--config` 指定其他文件。

## macOS 排查问题

- **没有字幕**　先确认其他应用正在播放有声内容。在“系统设置 → 隐私与安全性”中检查屏幕与系统音频录制权限，授权后重新启动 Booth。旧版用户还应检查系统输出是否仍选中了 BlackHole。
- **连接失败**　使用设置中的 **测试连接**，核对凭据、资源 ID 以及服务支持的语言对。网络中断时 Booth 会重试，长时间断网可能丢失部分字幕。
- **没有译音**　检查是否选了语音同传，确认译音音量和 macOS 默认输出设备。切换输出设备后请重新开始翻译。
- **CLI 收到静音**　从 Terminal 等终端应用直接运行。可以用 `booth capture --seconds 5 --unmuted --out sample.wav` 把系统声音录到本地排查。

[开发与测试](docs/DEVELOPMENT.md) · [Android 使用说明](android/README.md) · [同传 API 对比](docs/TRANSLATION.md) · [从 Booth 1 迁移](REWRITE.md)
