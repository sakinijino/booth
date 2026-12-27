# Booth

在 Mac 上看外语视频、听直播或参加会议时，Booth 可以给正在播放的声音配上实时双语字幕，也可以朗读译文。

适用于 **macOS 14.2 及以上**。桌面应用使用原生系统音频采集，默认从当前输出设备播放。运行已打包的应用无需安装 Python、虚拟声卡或 FFmpeg。

![Booth 离线字幕演示](docs/booth.png)

## 第一次使用

1. 打开 **Booth.app**。如果拿到的是源代码，先按下方说明构建。
2. 点击 **体验离线字幕** 即可查看一段英译中示例。它只回放内置文字和时间码，不录音、不联网、不需要密钥。
3. 要翻译自己的音频，在[火山引擎](https://www.volcengine.com/docs/6561/1756902)开通 AST 服务。点击 **配置服务** 或 **设置**，填入 App Key、Access Key 和 Resource ID。可以先测试连接，再保存。
4. 选择语言和模式，播放音频，点击 **开始翻译**。首次使用请允许 Booth 录制系统音频。已有 Booth 1 配置的用户可以直接使用原来的密钥。

**隐私与费用**　实时翻译会把各应用正在播放的系统音频发送至火山引擎，可能产生服务费用。请在有权限的场合使用，结束后点 **停止翻译**。关闭主窗口会隐藏窗口，翻译仍会继续。可以从菜单栏停止或退出，也可以点 Dock 图标重新打开窗口。

## 常用操作

| 想做什么 | 怎么做 |
| --- | --- |
| 看原声视频 | 选 **仅字幕**，系统声音保持可听 |
| 听译文 | 选 **语音同传**，拖动译音音量滑块，范围为 0–150%。默认静音原声，需要同时听两种声音时勾选 **保留原声** |
| 边看视频边读 | 打开 **浮动字幕**。可拖动、缩放和取消置顶 |
| 回看前文 | 向上滚动会暂停跟随，点 **回到最新** 继续。更早的字幕可以分页加载 |
| 保存字幕 | 在 **导出** 菜单中复制全文或保存 TXT、SRT、JSON 到下载文件夹。取消 **显示原文** 可只导出译文 |
| 快捷操作 | 主窗口按 `⌘ Enter` 启停，按 `⌘ ,` 打开设置 |

字幕只保留在本次运行的内存中。导出会使用已定稿的句子，SRT 还需要有效时间码。建议在停止翻译、尾句完成后导出，退出应用前记得保存。

## 从源代码启动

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

## 命令行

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

桌面端和 CLI 共用 `~/.booth/config.json`。密钥以明文保存在本机，应用保存时设置为仅当前用户可读写。也可以使用 `BOOTH_APP_KEY`、`BOOTH_ACCESS_KEY`、`BOOTH_RESOURCE_ID` 覆盖对应字段，环境变量的值不会写入配置。CLI 可用 `--config` 指定其他文件。

## 排查问题

- **没有字幕**　先确认其他应用正在播放有声内容。在“系统设置 → 隐私与安全性”中检查屏幕与系统音频录制权限，授权后重新启动 Booth。旧版用户还应检查系统输出是否仍选中了 BlackHole。
- **连接失败**　使用设置中的 **测试连接**，核对凭据、资源 ID 以及服务支持的语言对。网络中断时 Booth 会重试，长时间断网可能丢失部分字幕。
- **没有译音**　检查是否选了语音同传，确认译音音量和 macOS 默认输出设备。切换输出设备后请重新开始翻译。
- **CLI 收到静音**　从 Terminal 等终端应用直接运行。可以用 `booth capture --seconds 5 --unmuted --out sample.wav` 把系统声音录到本地排查。

[开发说明](docs/DEVELOPMENT.md) · [从旧版迁移](REWRITE.md)
