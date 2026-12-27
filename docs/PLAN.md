# Booth 重构计划：Python/BlackHole → Tauri v2 + Rust / Core Audio Tap

> 历史设计稿，保留早期方案和取舍。当前使用方法见 [README](../README.md)，实际实现和验证步骤见 [开发说明](DEVELOPMENT.md)。

## 背景与目标

Booth 是 macOS 实时同声传译应用：捕获系统音频 → 火山引擎 AST WebSocket 翻译 → 播放译文语音。
重构前为 ~7300 行 Python（PySide6 + qasync）。本次重构解决三类问题：

1. **去 BlackHole**：旧方案靠 BlackHole 虚拟声卡 + SwitchAudioSource 切系统输出来捕获/隔离回声，
   依赖两个 brew 工具、有崩溃后系统静音的事故场景（为此维护了整套 state.json 崩溃恢复）。
   改用 Core Audio Process Tap（macOS 14.2+，CATapDescription + AudioHardwareCreateProcessTap，
   只需「系统音频录制」TCC 权限），虚拟声卡、设备切换、崩溃恢复机制全部消失。
2. **改 Tauri v2 + Rust**：同仓库重写。旧 .app 打包只是 uv run 启动器壳不可分发；每句译文
   fork 一个 ffmpeg 子进程解码 Opus（延迟大）；无断线重连（ping_interval=None，任一任务异常整体崩）；
   GUI 桥接层复制了一份接收逻辑。Rust 原生管线一并解决。
3. **可用性/易用性**：partial 字幕（651/654 事件）从未上屏；无 s2t 快捷模式；无历史导出；
   onboarding 被 brew 安装引导占了大半。UI 重新设计为菜单栏常驻 + 整合主窗口 + 浮动字幕 NSPanel。

已拍板：Core Audio Tap（14.2+）／同仓库重写（Python 保留作参考，稳定后删）／UI 重新设计。

**双机开发模式**：Linux 写码 + 全量 cargo check/test + 真实凭据跑协议端到端；
Mac 做 git pull + cargo run 真机音频/UI 验证。测试凭据只存两机 `~/.booth/config.json`
（支持 `BOOTH_APP_KEY` 等环境变量覆盖），git 层面 .gitignore 防呆，**永不入库**。

## 已探明的协议事实（Rust 移植的字节级参照）

- URL：`wss://openspeech.bytedance.com/api/v4/ast/v2/translate`；认证走 4 个 HTTP header：
  `X-Api-App-Key` / `X-Api-Access-Key` / `X-Api-Resource-Id` / `X-Api-Connect-Id`(uuid4)；
  响应头读 `X-Tt-Logid`。protobuf 二进制 WS 帧，无 gzip / 无长度头。
- proto 真相源在 `protos/`（ast_service.proto / common/*.proto / au_base.proto）。
  勿参考旧 CLAUDE.md 事件表（651/653 标注有错、"16ms 帧"实为 100ms）。
- 时序：↑StartSession(100) → ↓SessionStarted(150) → ↑TaskRequest(200)（100ms/帧，16kHz s16le
  mono 裸 PCM，format 字段填 "wav" 但无 WAV 头，为服务端接受的现状，保持原样勿"修正"）→
  ↓TTS 350(清缓冲)/352(分片)/351(整句) + 字幕 651(原文 partial)/652(原文整句)、
  654(译文 partial)/655(译文整句) → ↑FinishSession(102)。TTS 输出 24kHz mono Ogg Opus 流。
- RequestMeta 只填 SessionID（服务端可能回空 SessionID，客户端 uuid 兜底）；
  user.uid=did="booth_client" 硬编码；ReqParams{mode: "s2s"|"s2t", source_language, target_language}。
- 服务端可能发大帧：tungstenite max_message_size 放开（≥64MB）。
- 配置兼容：继续读写 `~/.booth/config.json`（serde 保留未知键），沿用
  app_key/access_key/resource_id/show_source_text/auto_scroll/onboarding_completed；
  新增 mode、语言对持久化、浮窗位置等字段。

## Workspace 结构

```
booth/
├── Cargo.toml                  # [workspace]
├── protos/                     # 现有 .proto 复用（唯一真相源）
├── crates/
│   ├── booth-proto/            # prost-build 编译 protos/，导出消息 + 事件常量
│   ├── booth-core/             # 协议客户端 + 管线（Linux 可全测）
│   │   └── src/: config.rs, client.rs, session.rs, pipeline.rs, decode.rs, playback.rs
│   ├── booth-capture/          # Core Audio Tap（非 macOS 编译为 stub）
│   └── booth-cli/              # headless：live / WAV 推流 / 事件录制回放
├── src-tauri/                  # Tauri v2（tray.rs / panel.rs + Info.plist）
├── ui/                         # Vite + Svelte 5 + TS，无组件库
└── src/ gui/ app.py ...        # Python 参考，阶段 8 删除
```

## 技术选型

| 领域 | 选型 | 备注 |
|------|------|------|
| protobuf | prost + prost-build | 无 gRPC，不用 tonic |
| WebSocket | tokio-tungstenite + rustls | http::Request 加 4 header；读 X-Tt-Logid |
| Opus 解码 | 手写 Ogg 分页解析 + opus crate (libopus) | symphonia 无可用 Opus decoder。增量解码：完整 packet 逐个（20ms）解码 → 句内流式播放；按句（350）reset decoder |
| 播放 | cpal + rtrb 环形缓冲 + 线性重采样 | 统一重采样到设备默认采样率，不赌 24k 支持（语音场景线性插值够用，未引 rubato） |
| capture | 首选 cidre，备选 objc2-core-audio，兜底内嵌 Swift static lib 走 C ABI | cidre 2 天 timebox，失败即转 Swift 桥不恋战（实际：cidre 半天通过） |
| 前端 | Vite + Svelte 5 + TS + window-vibrancy | partial 字幕流式上屏需要细粒度响应式 |
| Tauri 插件 | TrayIconBuilder（内置）、tauri-nspanel | nspanel 是社区插件，逻辑隔离在 panel.rs，坏了退化为 always-on-top 普通窗口 |

## 关键设计

### booth-capture API（已定型，见 crates/booth-capture/src/lib.rs）

```rust
pub enum MuteBehavior { Unmuted, MutedWhenTapped /* 默认：tap 时系统静音原声，替代 BlackHole */ }
pub struct CaptureConfig { mute, target_sample_rate /*16k*/, chunk_ms /*100*/, exclude_own_process /*true*/ }
pub fn is_supported() -> bool;   // >=14.2 运行时检查
pub fn start(cfg) -> Result<(CaptureHandle, mpsc::Receiver<Bytes>)>;  // 内部完成下混+重采样
impl CaptureHandle { pub fn set_mute(&self, m: MuteBehavior); }       // Drop 完整销毁 tap/aggregate
```

- 流程：CATapDescription（**全局 tap 必须 exclude 自身进程**，否则译文播放被再捕获形成回音循环——
  本方案最大新增风险，阶段 4 首要验收项）→ AudioHardwareCreateProcessTap → aggregate device
  （输出设备作时钟子设备）→ IOProc 取 PCM。
- TCC 无公开查询 API：首次 start() 触发系统弹窗；无权限时系统**喂静音而非报错**，
  UI 侧靠"首秒全零检测"提示 + deep link 到系统设置。Info.plist 加 NSAudioCaptureUsageDescription。

### 管线（booth-core/pipeline.rs）

- Supervisor 重连监督循环内并发任务：uplink（音频帧上行）、单一事件流解析 →
  SessionEvent broadcast + 350/351/352 喂解码器、keepalive（20s WS Ping）。
  解码任务 → PCM → 播放 ring buffer。
- 音频源统一为 `mpsc::Receiver<Vec<u8>>`（双机开发关键抽象）：Tap / WAV 实时推流 / replay 都是生产者。
- SessionEvent 枚举含 SourcePartial/SourceFinal/TranslationPartial/TranslationFinal/Reconnecting/Fatal 等；
  src-tauri 薄适配层 serde 后 emit("booth://session-event")，GUI 与 CLI 消费同一事件流。
- 错误分级：可恢复（WS 断开、IO 错误、SERVER_BUSY 11303、QPS 11301、SERVICE_UNAVAILABLE 11305、
  55000001 simul err、keepalive 超时）→ capture 不停、音频进有界缓冲（5s 丢最旧）、
  指数退避 0.5s→30s 重连开新会话、上限 10 次；致命（AUTH 11200、PARAMS 11500、握手 401/403、
  TCC 拒绝、<14.2）→ 停机报错附 logid。错误码见 protos/.../au_base.proto。

### UI 信息架构

1. **Tray**（唯一常驻入口，ActivationPolicy::Accessory 无 Dock）：状态化图标
   （idle/翻译中/重连黄/错误红）；菜单：启停、模式 s2s/s2t、语言对、浮动字幕开关、打开主窗口、退出。
2. **主窗口**：字幕历史双语对照（partial 打字机效果灰色实时显示，652/655 固化为条目；
   沿用 show_source_text/auto_scroll）+ 状态条（连接状态/logid/语言对）+ 导出按钮；
   设置页（凭据、语言、音量、原声行为、浮窗设置）；onboarding 缩为 2 步
   （填 key 测连接 → 触发 TCC 弹窗），brew 引导全删。
3. **浮动字幕**（tauri-nspanel）：非激活 NSPanel 不抢焦点、置顶全空间、可拖动、位置持久化、
   vibrancy 半透明、当前句原文小字+译文大字、空闲自动淡出。

Tauri commands：get_config / save_config / test_connection / start_translation / stop_translation /
set_volume / toggle_float_panel / export_history(format) / capture_supported。

## 可用性增强（优先级）

- **P0**（重构内置）：651/654 partial 实时上屏；s2t 纯字幕模式一键切换。
- **P1**：字幕历史导出 txt/srt（用 652/655 start_ms/end_ms）/json；
  原声 ducking（MutedWhenTapped + 捕获 PCM 低增益与 TTS 混音代播）。
- **P2**：corpus 术语表/热词（ReqParams.corpus，设置页维护）。

## 分阶段里程碑（L=Linux 可验证，M=须 Mac；进度打勾见 REWRITE.md）

- **阶段 0** 骨架+协议层【L】：workspace、booth-proto、config.rs 兼容单测；
  StartSession 帧与 Python 序列化逐字节比对。
- **阶段 1** 协议客户端+CLI WAV 推流【L，真实凭据】：`booth translate --input x.wav
  --dump-events out.jsonl`；产出 352 分片 Ogg page 边界实测数据；jsonl 成为 UI replay 素材。
- **阶段 2** 流式解码+播放+重连【L】：decode.rs / pipeline.rs / keepalive /
  --simulate-disconnect；断网自动重连字幕连续。
- **阶段 3** booth-capture 定型【M】：cidre spike（tap→PCM→干净销毁→mute→exclude PID）；
  `booth capture --out rec.wav`。验收：播放源录音正确；MutedWhenTapped 本机无声录音有；
  反复启停无 aggregate 泄漏（Audio MIDI Setup 检查）；TCC 弹窗/拒绝路径。
- **阶段 4** CLI 实时同传 = Python 对等【M】：tap 接入 pipeline，`booth live`。
  验收：**全链路无回音循环**；≥30 分钟稳定；断 Wi-Fi 重连。
- **阶段 5** Tauri 壳+主窗口【L 开发/M 验证】：tray、commands、事件桥、主窗口三区 + onboarding。
  Linux 用 replay jsonl 驱动全部 UI 开发。
- **阶段 6** 浮动字幕 NSPanel+打磨【M】：非激活面板、全屏视频上字幕可见不抢焦点、多显示器。
- **阶段 7** 增强 P0/P1【L+M】：s2t UI、导出（格式单测+replay 驱动）、ducking、音量完善。
- **阶段 8** 打包收尾【M】：tauri build 独立 .app（NSAudioCaptureUsageDescription/LSUIElement/
  MinimumSystemVersion 14.2）、ad-hoc 签名（notarization 留后续）；删除 Python 代码
  （src/ gui/ app.py scripts/ tests/ pyproject/uv.lock，protos/ 保留）；重写 README/CLAUDE.md。
  验收：干净账户全流程。

## 风险清单

1. tap 回环回音（exclude 自身进程，阶段 4 首要验收）
2. cidre tap 绑定成熟度（✅ 已过：timebox 内真机验证通过）
3. 352 分片 page 粒度（✅ 已过：首分片即含完整 page，句内流式可行）
4. aggregate device 泄漏（Drop 全清理 + 启动扫描 booth 命名残留）
5. TCC 无状态查询（try-and-handle + 静音检测 + deep link 文案）
6. 重连重推缓冲可能致末句重译/重复计费（✅ 阶段 2 实测：5s 有界缓冲可接受）
7. tauri-nspanel 社区插件版本滞后（隔离 panel.rs，坏了退化 always-on-top）
8. audiopus_sys 需 cmake（两机已装）

## 验证总纲

- Linux：cargo check/test --workspace 全绿是每步门槛；真实凭据跑 CLI 端到端；UI 用 replay 素材开发。
- Mac：每阶段末 git pull + 清单化验证（音频、TCC、panel、长稳、打包）。
