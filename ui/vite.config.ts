import { defineConfig } from 'vite'
import { svelte } from '@sveltejs/vite-plugin-svelte'

export default defineConfig({
  plugins: [svelte()],
  // Tauri 约定：固定端口、不清屏，构建目标对齐 macOS WKWebView
  clearScreen: false,
  server: { port: 5173, strictPort: true, fs: { allow: [".", "../testdata/replay"] } },
  build: { target: 'safari15' },
})
