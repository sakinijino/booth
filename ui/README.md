# Booth 界面

从仓库根目录运行 `./scripts/booth demo` 预览字幕，`./scripts/booth dev` 调试桌面应用。浏览器预览仅使用仓库内的英译中示例，真实录音、设置和浮窗由 Tauri 提供。

- `App.svelte` 处理会话状态、翻译选项和分页历史。
- `Settings.svelte` 接受凭据更新，已保存密钥只显示存在标记。
- `Panel.svelte` 通过事件接收主窗口的最近字幕。
- `transcript.ts` 是纯 TypeScript 的事件处理与导出逻辑。在本目录用 `pnpm test` 运行回归测试。
- `public/favicon.svg` 为图标源文件。使用 Tauri CLI 的 `icon` 命令重新生成应用图标。

完整检查见 [开发说明](../docs/DEVELOPMENT.md)。
