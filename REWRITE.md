# Tauri + Rust 重构状态

完整计划见 `~/.claude/plans/https-github-com-sakinijino-booth-1-elegant-willow.md`（Linux 机）。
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
- [ ] **阶段 3** booth-capture：Core Audio Process Tap（须 Mac，cidre spike 2 天 timebox）
- [ ] **阶段 4** CLI `booth live` 实时同传（须 Mac）
- [ ] **阶段 5-8** Tauri 壳 / NSPanel / 增强 / 打包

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
