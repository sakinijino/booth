# Tauri + Rust 重构状态

完整计划见 [docs/PLAN.md](docs/PLAN.md)（2026-07-28 已从 Linux 机计划文件整理入库）。
本文件跟踪双机进度：Linux 写码 + 协议端到端验证，Mac 真机验证音频/UI。

## 进度（2026-07-28）

- [x] **阶段 0** workspace 骨架 + proto 层 + config（Linux ✅）
  - `crates/booth-proto`：prost 编译 `protos/`（需要 `protoc` 在 PATH）
  - `crates/booth-core/src/config.rs`：读写 `~/.booth/config.json`，兼容 Python 版字段，
    未知键保留；`BOOTH_APP_KEY/ACCESS_KEY/RESOURCE_ID` 环境变量可覆盖
  - 黄金样本测试：三种请求帧与 Python 序列化逐字节一致
    （重新生成：`uv run --no-project --with "protobuf>=6.31" python scripts/dump_reference_frames.py`）
- [x] **阶段 1** 协议客户端 + CLI WAV 推流（Linux ✅ 真实凭据端到端）
  - `client.rs`（4 认证 header / X-Tt-Logid / 大帧）、`session.rs`（事件→ServerEvent）
  - 实测：英文 WAV → 中文字幕正确，partial 字幕流式到达；s2t 模式验证通过（0 TTS）
  - **关键实验结论**：TTS 352 分片平均 ~3KB，每分片含多个完整小 Ogg page，
    首个完整 page 在第 1 个分片即到达 → **句内流式解码可行**
  - replay 素材：`testdata/replay/harvard_en_zh_s2s.jsonl`（阶段 5 UI 开发用）
- [x] **阶段 2** 流式解码 + 重连（Linux ✅；播放待 Mac 验证）
  - `decode.rs`：手写 Ogg page/packet 解析 + libopus（`opus` crate），逐分片出 PCM，
    用真实 TTS 夹具测试（`testdata/replay/sentence_001.ogg`）
  - `pipeline.rs`：单一事件流（替代 Python 两份接收逻辑）、20s keepalive、
    指数退避重连（0.5s→30s，上限 10 次）、断线期 5s 有界音频缓冲、错误分级
  - 实测：`--decode-out` 出 23.2s 中文语音 WAV；`--simulate-disconnect 8` 重连后字幕/TTS 延续
  - `playback.rs`（macOS-gated，cpal + rtrb + 线性重采样 + 原子音量）：**未编译验证，Mac 首要任务**
- [x] **阶段 3-spike** Core Audio Process Tap 可行性（Mac ✅ 2026-07-28，spike 代码在
  scratchpad，结论如下；正式并入 booth-capture 待做）
  - cidre 0.16.1（crates.io，需 default features——`at` 单独开会编译失败）全链路可用：
    `TapDesc::with_mono_global_tap_excluding_processes` → tap 格式 48kHz/mono/f32
    → 私有聚合设备 → IOProc 收 f32 → 实采 rms≈0.18 真实音频。**BlackHole 与
    SwitchAudioSource 可以彻底退役**（连"切系统输出"这步都不需要了）
  - **关键坑 1**：聚合设备必须 `set_full_sub_device_list([默认输出设备 uid])` 提供时钟，
    否则 `AudioDeviceStart` 报 `'nope'`（= kAudioHardwareIllegalOperationError，
    **不是权限错**，别被骗去查 TCC）
  - **关键坑 2**：TCC `kAudioTapPropertyFormat` 权限（"仅录制系统音频"）归因到*负责进程*。
    tmux 下跑永远静默拒绝（tmux 无法弹框）；Ghostty/Terminal 直跑会正常弹框。
    打包 .app 需要 `NSAudioCaptureUsageDescription`；纯 CLI 可用
    `-sectcreate __TEXT __info_plist` 嵌入（build.rs 用 `rustc-link-arg-bins`）
  - IOProc 实测：mono tap 下 input 为 1 个 buffer、1 声道、512 帧/回调（~10.7ms@48k）
- [x] **阶段 3** booth-capture 正式实现（Mac ✅ 2026-07-28）
  - `convert.rs`：线性重采样 + 100ms 分块（纯 DSP，Linux 可测，4 个单元测试）
  - `macos.rs`：专属线程持有全部 CoreAudio 对象（与 playback.rs 同模式），
    IOProc → rtrb 无锁环 → 20ms 一拍转换 → tokio mpsc（1s 背压上限）；
    运行中可切 mute（tap.set_desc）；Drop 即拆链路
  - `booth capture` CLI 子命令：采 N 秒落 16k WAV + RMS 报告，兼作 TCC 排查工具
  - 实测：afplay 信号源，MutedWhenTapped 模式采 4.9s rms≈0.18 真实语音
- [x] **阶段 4** CLI `booth live` 实时同传（Mac ✅ 2026-07-28 核心验收）
  - tap → pipeline → cpal Player 全链路：afplay 英文源 10/10 句实时翻译
  - **无回音循环验证通过**：tap 按进程对象排除自身（`exclude_own_process`，
    注意必须先建播放流再开采集，进程才在 HAL 注册得到）；TTS 播放未被再采集
  - Ctrl-C 优雅收尾：停采集 → 通道 EOF → FinishSession 冲刷尾句 →
    `PcmSink::finish()` 等播放 ring 排空（fatal 路径跳过保持立即退出）
  - playback ring 4s→30s：TTS 整句突发到达远快于实时播放，4s 会丢尾
  - 待用户协助的长测：≥30 分钟稳定（会持续静音系统+播译文，需选无干扰时段）、
    断 Wi-Fi 重连实测
- [~] **阶段 5** Tauri 壳（垂直切片已通 2026-07-28，待做主窗口三区/设置页/onboarding）
  - src-tauri 六命令 + 事件桥（SessionEvent serde 直发 `booth://session-event`）+ tray 菜单
  - ui/ Svelte 5 主窗口：状态条 + 启停 + 双语字幕流（partial 灰显打字机，Final 固化）
  - `./ui/node_modules/.bin/tauri dev` 从仓库根启动；beforeDevCommand 的 cwd 是 ui/
  - 待做：设置页（凭据/语言/音量）、onboarding 两步、历史导出、tray 状态化图标、
    Linux replay 驱动 UI 开发（testdata/replay/*.jsonl）
- [ ] **阶段 6-8** NSPanel 浮动字幕 / 增强 P0-P1 / 打包（计划见 docs/PLAN.md）

## Mac 端下一步（阶段 2 收尾 + 阶段 3）

```bash
# 前置：rustup、protoc、cmake（brew install protobuf cmake）
# 凭据：把 Linux 机 ~/.booth/config.json 复制到 Mac ~/.booth/config.json（不入 git）
cargo test --workspace                 # 应全绿（含 macOS 才编译的 playback）
cargo run -p booth-cli -- translate --input testdata/speech_en_8k.wav --decode-out /tmp/out.wav
afplay /tmp/out.wav                    # 听中文译文
# 然后开始阶段 3：cidre spike（见计划）
```

## 备忘

- `.cargo/config.toml` 里 `CMAKE_POLICY_VERSION_MINIMUM=3.5` 是给 audiopus_sys 内置 libopus 的，勿删
- 事件码以 `protos/common/events.proto` 为准（旧 CLAUDE.md 的事件表有错：
  partial 字幕是 651/654，整句是 652/655；上行结束是 FinishSession=102 非 900）
- 上行帧 `source_audio.format="wav"` 但实际是裸 PCM 无头，为服务端接受的现状，勿"修正"
- Python 侧（src/ gui/ 等）保留作行为参考，阶段 8 删除
