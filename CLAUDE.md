# Booth 开发导航

macOS 使用 Rust、Tauri 2 和 Svelte 5，Android 位于 `android/`，使用原生 Kotlin。运行、配置、故障排查见 [README](README.md)，架构与验收见 [开发说明](docs/DEVELOPMENT.md)。

- 用 `./scripts/booth check` 检查桌面端，`./scripts/booth android check` 检查移动端。协议、重采样和字幕合并的行为变化应有对应回归测试。
- CLI 和 GUI 使用同一条实时管线。保持核心模块与界面解耦，音频回调中避免分配和阻塞操作。
- 协议定义在 `protos/`，生成类型由 Cargo 与 Gradle 分别构建，不提交生成物。
- Android 凭据在设备上加密保存。macOS 凭据使用环境变量或 `~/.booth/config.json`。调试优先使用离线样本，避免提交个人密钥、录音或会话记录。
