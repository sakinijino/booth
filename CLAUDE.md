# CLAUDE.md

本文件为 Claude Code 提供项目导航和开发规范。

---

## 项目概述

**Booth** 是一款 macOS 实时同声传译客户端，捕获系统音频（YouTube、飞书、Zoom 等任意应用），通过火山引擎 AST API 进行翻译，并以语音形式播放译文。

**当前状态：v0.2**
- ✅ 核心翻译流水线（音频捕获 → API 翻译 → 音频播放）
- ✅ macOS Dock GUI（PySide6 + qasync）
- ✅ 音频反馈回路已修复（输入/输出设备隔离）
- ✅ 自动设备检测

---

## 架构：三层设计

```
┌─────────────────────────────┐
│     界面层 (gui/ + app.py)  │  PySide6 菜单栏 GUI / scripts/cli.py
├─────────────────────────────┤
│   核心层 (src/translator)   │  翻译流水线协调器
├─────────────────────────────┤
│   API 层 (src/volcano_*)    │  火山引擎 WebSocket 客户端
└─────────────────────────────┘
```

**原则**：`src/` 不依赖 `gui/`，两层完全解耦。

---

## 文件结构

```
app.py                          # GUI 入口，main() 函数
scripts/
├── cli.py                      # CLI 入口（无界面模式）
├── test_connection.py          # 手动测试 API 连通性
└── debug_audio.py              # 手动调试音频捕获
src/
├── config.py                   # Config 数据类，从 JSON 加载
├── volcano_client.py           # VolcanoClient：WebSocket + Protobuf
├── translator.py               # Translator：协调三个并发 asyncio 任务
├── audio_capture.py            # AudioCapture：从 BlackHole 录音（16kHz mono）
├── audio_player.py             # AudioPlayer：FFmpeg 解码 Ogg Opus，sounddevice 播放
├── audio_device_manager.py     # AudioDeviceManager：检测设备、防回路路由
└── python_protogen/            # Protobuf 生成代码（勿手动修改）
gui/
├── controller.py               # BoothApp：组装所有 GUI 组件
├── state.py                    # AppConfig（继承 Config）+ StateManager
├── translator_bridge.py        # TranslatorBridge：async ↔ Qt 信号桥
├── tray_icon.py                # 菜单栏图标
├── popover.py                  # 弹出控制面板
├── floating_panel.py           # 浮动翻译字幕面板
├── settings_window.py          # 设置窗口（API 凭据、语言等）
└── onboarding.py               # 首次使用引导流程
tests/
├── gui/
│   ├── conftest.py             # session 级 QApplication fixture
│   ├── test_state.py           # AppConfig + StateManager 测试
│   └── test_translator_bridge.py
├── test_audio_capture.py
├── test_audio_device_manager.py
├── test_audio_player.py
├── test_config.py
├── test_translator.py
└── test_volcano_client.py
docs/
├── PRD.md                      # 产品需求文档
├── TECH_DECISION.md            # GUI 框架选型说明（PySide6 + qasync）
└── UX_SPEC.md                  # 界面交互规格
```

---

## 运行方式

```bash
# 安装依赖
uv sync

# GUI 应用（主要入口）
uv run python app.py
uv run python app.py --debug

# CLI 模式
uv run python scripts/cli.py
uv run python scripts/cli.py --from en --to zh --debug

# 开发工具
uv run python scripts/test_connection.py
uv run python scripts/debug_audio.py

# 测试
uv run pytest
uv run pytest tests/gui/ -v
uv run pytest --cov=src --cov-report=html
```

---

## 核心模块说明

### `src/volcano_client.py` — API 客户端

WebSocket 连接火山引擎，收发 Protobuf 消息。

**生命周期**：`connect → start_session → [send_audio / receive_response] → end_session → disconnect`

```python
async with VolcanoClient(config) as client:
    await client.start_session()
    await client.send_audio_chunk(pcm_bytes)
    response = await client._receive_response()
    await client.end_session()
```

**关键事件类型**（`src/python_protogen/common/events_pb2.py`）：

| 事件值 | 名称 | 含义 |
|--------|------|------|
| 100 | StartSession | 发起会话 |
| 150 | SessionStarted | 会话已建立 |
| 200 | TaskRequest | 发送音频帧 |
| 350 | TTSSentenceStart | TTS 句子开始，清空缓冲区 |
| 352 | TTSResponse | TTS 音频分片，追加缓冲区 |
| 351 | TTSSentenceEnd | TTS 句子结束，播放完整音频 |
| 651 | SourceSubtitleEnd | 原文识别完成 |
| 653 | TranslationSubtitleEnd | 译文生成完成 |
| 900 | FinishSession | 结束会话请求 |

**已知行为**：API 有时返回空 `session_id`，需用客户端生成的 UUID 兜底：
```python
if response.response_meta.SessionID:
    self.session_id = response.response_meta.SessionID
```

---

### `src/translator.py` — 翻译流水线

协调三个并发 asyncio 任务：

```python
await translator.start()
capture_task = asyncio.create_task(translator._run_translation_loop())
receive_task = asyncio.create_task(translator._receive_responses())
play_task    = asyncio.create_task(translator._play_audio_queue())
```

**音频 Buffer 逻辑**（Ogg Opus 必须整句拼接后才能解码）：

```python
# 事件 350：清空
self._current_sentence_audio = []
# 事件 352：追加
self._current_sentence_audio.append(response.data)
# 事件 351：整句入队
complete_audio = b"".join(self._current_sentence_audio)
await self._audio_queue.put(complete_audio)
```

---

### `src/audio_device_manager.py` — 设备管理

**音频路由架构**（防回路）：

```
系统音频 → BlackHole（系统输出）
               ↓
       AudioCapture（从 BlackHole 录入）
               ↓
       火山引擎 API 翻译
               ↓
       AudioPlayer（输出到内置扬声器，排除 BlackHole）
               ↓
       用户只听到译文
```

---

### `gui/state.py` — 状态管理

**AppConfig**：继承 `src.config.Config`，在 API 凭据字段之外增加 GUI 偏好设置，持久化到 `~/.booth/config.json`。

```python
# AppConfig IS a Config — 可直接传给 Translator、VolcanoClient
translator = Translator(app_config)
client = VolcanoClient(app_config)
```

**StateManager**：继承 `QObject`，通过 Qt Signal 驱动 UI 更新。

**AppState** 状态机：
`UNCONFIGURED → IDLE ↔ CONNECTING → TRANSLATING → IDLE`
（任意状态可跳转到 `ERROR` 或 `WARNING`）

---

### `gui/translator_bridge.py` — 异步桥接

将 `async def` 翻译管道与 Qt 信号系统桥接：

- `start_translation(config)` — 启动三个并发任务，发射 `started` 信号
- `stop_translation()` — 取消任务，发射 `stopped` 信号
- `check_blackhole_installed()` — 同步检查设备是否可用
- `test_connection(config)` — 测试 API 连通性，返回 `(bool, str)`

---

## 火山引擎 API 集成

**音频格式**：
- 输入：16kHz、16-bit、单声道 WAV
- 输出：24kHz、单声道 Ogg Opus

**完整翻译流程**：
1. WebSocket 连接
2. 发送 StartSession（事件 100）→ 收到 SessionStarted（150）
3. 循环：发送 16ms 音频帧（事件 200）
4. 收到 350 → 清缓冲；352 → 追加；351 → 播放
5. 发送 FinishSession（900）→ SessionFinished（950）

---

## 测试规范

### 运行

```bash
uv run pytest                          # 全部测试（当前 89 个）
uv run pytest tests/gui/ -v            # 仅 GUI 测试
uv run pytest tests/test_config.py -v  # 单个文件
```

### 模式

- `pytest-asyncio`（`asyncio_mode = "auto"`）：所有 `async def test_*` 自动识别
- GUI 测试用 `qapp` fixture（session 级 `QApplication`），无需 `qtbot`
- 信号测试：用 lambda 收集结果，不依赖 Qt 事件循环：
  ```python
  received = []
  manager.state_changed.connect(lambda s: received.append(s))
  manager.set_state(AppState.IDLE)
  assert received == [AppState.IDLE]
  ```
- 外部依赖全部 Mock（WebSocket、音频设备、FFmpeg）

### 常见坑

- **AsyncMock**：用 `AsyncMock(return_value=...)` 而非 `return_value=AsyncMock(...)`
- **Protobuf 事件**：用 `events_pb2.py` 中的实际枚举值，不要硬编码整数
- **测试卡死**：先杀掉后台运行的 `app.py` / `scripts/cli.py` 进程

---

## 开发规范

### 新增功能流程（TDD）

1. 写测试（先红）
2. 实现代码（变绿）
3. 运行 `uv run pytest`
4. 更新 CLAUDE.md（如果架构有变化）

### 关键约束

- `src/` **不能**导入任何 `gui/` 模块
- `AppConfig` 继承 `Config`，可直接传给 `src/` 层，无需适配器
- 所有 I/O 操作必须用 `async/await`
- API 凭据**不提交到 git**（`~/.booth/config.json` 在用户家目录，不在仓库内）
- 不自行重新生成 Protobuf 代码（除非 `.proto` 文件有改动）

### 会话生命周期（必须完整）

```python
async with VolcanoClient(config) as client:
    await client.start_session()
    try:
        ...
    finally:
        await client.end_session()
```

---

## 配置说明

**统一配置文件**：`~/.booth/config.json`（GUI 与 CLI 共用）。

- GUI 通过设置界面写入，由 `AppConfig.save()` / `AppConfig.load()` 管理
- CLI 通过 `Config.load()` 读取（默认路径即 `~/.booth/config.json`）

**必填字段**：`app_key`、`access_key`、`resource_id`

**完整示例**：
```json
{
  "app_key": "your_app_key",
  "access_key": "your_access_key",
  "resource_id": "volc.service_type.10053",
  "source_language": "en",
  "target_language": "zh",
  "mode": "s2s"
}
```

---

## 参考资料

- 火山引擎 AST 文档：https://www.volcengine.com/docs/6561/1756902
- 参考实现：`./ve_ast_demo/ast_demo.py`
- 产品设计文档：`docs/PRD.md`
- 技术选型：`docs/TECH_DECISION.md`
- UX 规格：`docs/UX_SPEC.md`
