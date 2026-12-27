# 开发与验证

## 代码位置

| 路径 | 职责 |
| --- | --- |
| `protos/`、`crates/booth-proto` | 共用 AST 协议，Cargo 生成 Rust 类型，Gradle 生成 Java Lite 类型 |
| `crates/booth-capture` | macOS Process Tap、回调缓冲、下混和重采样 |
| `crates/booth-core` | 配置、WebSocket、协议帧、重连监督、Opus 解码与播放、实时会话 |
| `crates/booth-cli` | 配置诊断、文件翻译、实时翻译、离线录音诊断 |
| `src-tauri/` | 窗口、菜单栏、设置和导出命令、事件转发 |
| `ui/src/` | 主窗口、凭据设置、浮动字幕、字幕合并和导出格式 |
| `android/app/` | Kotlin 原生界面、采集前台服务、悬浮窗、AST 和译音 |
| `android/audio-fixture/` | 单独安装的 Android 测试音源，仅启用 debug |
| `testdata/` | WAV、真实字幕事件和一段 Ogg Opus 回归样本 |

## macOS 会话和音频

CLI 和桌面端通过 `booth_core::live::start` 使用相同的状态和生命周期。语音模式先建播放器，使进程注册到 HAL，再从全局 tap 排除本进程，避免译文回授。仅字幕模式跳过播放和解码，保留系统原声。

采集线程持有所有 Core Audio 对象。私有聚合设备以默认输出设备为时钟，缺少时钟可能导致 AudioDeviceStart 报错。IOProc 仅写无锁环形缓冲，转换线程按 100 ms 输出一块音频。队列满时丢弃块，以免采集线程无法响应停止。连续三秒全零触发提示，静音不代表一定缺少授权。

停止时先释放 tap，让接收端读到 EOF，再发 FinishSession。实时会话最多等待五秒收尾，避免网络中断、积压语音阻塞退出。致命错误也会回收采集与播放对象。桌面端清除会话占用后再通知界面，避免重试时误判已有会话。

## Android 会话和音频

- `MainActivity` 按次申请录音权限和系统共享授权。`CaptureService` 先显示前台通知，再从授权结果创建 MediaProjection 并注册撤销回调。服务不重用授权，不从后台自动重启。
- 播放采集排除本应用 UID，AudioTrack 也禁止自身被采集。读取线程用非阻塞方式收集 16 kHz 单声道 PCM，按 100 ms 分包。检测模式不创建网络客户端。停止时先停止采集，再给尾句最多五秒收尾。
- `Booth` 通过主线程把活动会话状态同步给 Activity 和 `CaptionOverlay`。会话不归 Activity 所有，切换应用和旋转屏幕不应丢失字幕。旧连接的延迟回调按会话身份丢弃。
- `AstClient` 由单线程调度 WebSocket、重连和关闭。`SpeechPlayer` 用独立线程解析 Ogg、通过 MediaCodec 将 Opus 解到 48 kHz 单声道，再用 AudioTrack 播放。手机端保持系统原声。
- 调用 `./scripts/booth android check` 覆盖协议、字幕配对、重连和导出。设备与双应用测试见 [Android 说明](../android/README.md)。所有自动化测试均可在不配置火山密钥的情况下执行。

## 协议要点

- 凭据走 WebSocket 握手请求头。连接和会话启动各有十秒超时。服务端返回的日志 ID 用于排障。
- StartSession 为 100，TaskRequest 为 200，FinishSession 为 102。上行写入每帧 3200 字节的裸 PCM，16 kHz、单声道、s16le。协议字段仍填写 `wav`。黄金帧测试保留了旧版序列化的字节序列。
- 651 和 654 是原文和译文的增量片段。652 和 655 是带时间码的完整句子。两路分别推进，重连时封存上一会话的未完成条目，新会话的相对时间从上一次末尾累加。SRT 时间不包含断网等待时长。
- 350、352、351 分别表示一段语音开始、Ogg Opus 分片、结束。解码器在每句开始时重置，Mac 按完整 packet 输出 24 kHz PCM，Android 使用系统解码器的 48 kHz 输出。回调读取音量，使已排队的语音即时响应音量调节。
- 重连退避从 0.5 秒增长到 30 秒，上限十次。退避时保留最近五秒的音频。心跳默认 20 秒，下一轮仍未收到响应时触发重连。

## 验证

在 Mac 上运行 `./scripts/booth check`。浏览器可通过 `./scripts/booth demo` 检查回放、滚动和导出。Linux 可运行 `cargo test -p booth-core -p booth-proto -p booth-capture -p booth-cli`，需要系统 C 编译工具、protoc 和 libopus 开发包。测试不依赖真实密钥。

发布前用 `./scripts/booth build` 生成独立应用并验证签名，随后检查这些情形。

1. 干净账户启动、旧版配置、环境变量覆盖、无效配置保护。
2. 离线演示显示十组原文与译文，检查窗口缩放、浮窗跟随、关闭和重新打开、仅译文导出。
3. 在可授权、可计费的环境测试真实连接、首次音频权限、仅字幕原声、语音回授和调节音量。
4. 测试断网重连、连接中停止、鉴权失败后重试、长时间运行及设备切换。网络实验可用 CLI 的 `--simulate-disconnect`。
5. 检查包内 Info.plist 的录音用途、最低系统版本，以及可执行文件的动态库依赖。对外分发还需自行配置开发者签名和公证。
