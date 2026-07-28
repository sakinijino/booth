# Core Audio Process Tap spike（阶段 3 参考存档）

2026-07-28 在 macOS 26.5.2 真机验证通过的独立 spike 工程，证明无需 BlackHole /
SwitchAudioSource 即可捕获系统音频。结论与坑详见根目录 REWRITE.md 阶段 3-spike 一节。

复现：把本目录四个文件放进 `cargo new tap-spike` 的对应位置
（`main.rs` → `src/main.rs`），`cargo build` 后直接运行。
首次运行会触发"仅录制系统音频"授权弹窗——必须从真实终端 App（Ghostty/Terminal）
或 .app bundle 启动，tmux 下会被静默拒绝。

验证链路：mono 全局 tap → 私有聚合设备（默认输出设备作时钟子设备 + tap list）
→ IOProc 收 48kHz mono f32 → 落 `/tmp/tap_capture.wav` 并打印 RMS，
同时后台 `afplay` 播放已知音频作为信号源。
