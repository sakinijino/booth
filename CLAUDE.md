# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

**rt_translate** is a macOS real-time simultaneous interpretation client that captures system audio (e.g., YouTube videos, Feishu meetings) and provides live translation using the Volcano Engine API.

### Current Status

✅ **v0.2 - Audio Routing Fixed**
- Core translation pipeline working
- Audio capture from system via BlackHole
- Real-time translation via Volcano Engine API
- Audio playback of translations
- **Audio feedback loop RESOLVED** - separate input/output devices
- Automatic device detection and management

### Key Features
- Capture system audio from any source (browser, video conferencing apps, etc.)
- Real-time translation via Volcano Engine API (English ↔ Chinese)
- Live audio playback of translations
- CLI-based interface (v1)

## Architecture

The codebase follows a **layered architecture** to support future GUI integration:

### 1. API Layer
**File**: `src/volcano_client.py`

- WebSocket client for Volcano Engine AST API
- Protobuf message serialization/deserialization
- Session management (connect → start session → send audio → receive responses → end session)
- Key methods:
  - `connect()` - Establish WebSocket connection
  - `start_session()` - Initialize translation session
  - `send_audio_chunk()` - Send audio data
  - `_receive_response()` - Receive translation responses
  - `end_session()` - Clean shutdown

**Important**: Session ID handling
```python
# API may return empty session_id, use client-generated UUID as fallback
if response.response_meta.SessionID:
    self.session_id = response.response_meta.SessionID
```

### 2. Core Functionality Layer

**Translation Coordinator** (`src/translator.py`):
- Coordinates capture → translate → play pipeline
- Three concurrent asyncio tasks:
  - `_run_translation_loop()` - Captures and sends audio
  - `_receive_responses()` - Receives and queues translated audio
  - `_play_audio_queue()` - Plays queued audio
- Event-based audio accumulation:
  - Event 350 (TTSSentenceStart) → clear buffer
  - Event 352 (TTSResponse) → accumulate audio chunks
  - Event 351 (TTSSentenceEnd) → join chunks and queue complete sentence

**Audio Device Manager** (`src/audio_device_manager.py`):
- Detects BlackHole and system audio devices
- Manages device routing to prevent feedback
- Saves and restores user audio configuration
- Key methods:
  - `detect_devices()` - Find BlackHole and output devices
  - `setup_translation_routing()` - Configure for translation
  - `get_blackhole_device_id()` - Get BlackHole device ID
  - `get_output_device_id()` - Get non-BlackHole output ID

**Audio Capture** (`src/audio_capture.py`):
- Captures system audio via BlackHole virtual device
- 16kHz mono PCM format (Volcano API requirement)
- Uses sounddevice for cross-platform compatibility
- **Auto-detects BlackHole device** (v0.2+)
- Accepts device_id in constructor for explicit routing

**Audio Player** (`src/audio_player.py`):
- Decodes Ogg Opus to PCM using FFmpeg
- 24kHz mono output (Volcano API format)
- Async playback using run_in_executor
- **Excludes BlackHole from output** to prevent feedback (v0.2+)
- Accepts device_id in constructor for explicit routing
- Key methods:
  - `play(opus_data)` - Async decode and play
  - `_decode_opus()` - FFmpeg Ogg Opus → PCM
  - `_play_pcm()` - Output PCM to sounddevice
  - `_find_output_device()` - Find non-BlackHole output

**Configuration** (`src/config.py`):
- JSON-based configuration
- Validates required fields (app_key, access_key, resource_id)
- Supports language/mode overrides

### 3. Interface Layer

**CLI** (`main.py`):
- Argument parsing (--config, --from, --to, --debug)
- Graceful shutdown handling (SIGINT/SIGTERM)
- Main translation loop with three concurrent tasks
- Designed to be replaceable with GUI in future versions

**Keep these layers decoupled** to enable easy interface replacement.

## Development Setup

### Prerequisites
- Python >= 3.13
- BlackHole virtual audio device (for system audio capture)
- Volcano Engine API credentials

### Environment Setup
```bash
# Install dependencies
uv sync
# or: pip install -e .

# Create config file
cp config.example.json config.json
# Edit config.json with your API credentials
```

### Running the Application
```bash
# Normal mode
uv run python main.py

# Debug mode (verbose logging)
uv run python main.py --debug

# Test API connection
uv run python test_connection.py

# Test audio capture
uv run python debug_audio.py
```

## Volcano Engine API Integration

### Documentation
- Main docs: https://www.volcengine.com/docs/6561/1756902
- Reference implementation: `./ve_ast_demo/ast_demo.py`

### Key Concepts

**Event Types** (from `src/python_protogen/common/events_pb2.py`):
- 100: StartSession
- 150: SessionStarted
- 200: TaskRequest (send audio)
- 250: AudioMuted (API detected silence)
- 350: TTSSentenceStart (TTS output starting)
- 352: TTSResponse (translated audio chunk)
- 351: TTSSentenceEnd (TTS output complete)
- 650-655: Text translation events (ASR/MT results)
- 900: FinishSession
- 950: SessionFinished

**Audio Formats**:
- Input: 16kHz, 16-bit, mono WAV
- Output: 24kHz, mono Ogg Opus

**Translation Flow**:
```
1. Connect WebSocket
2. Start Session (event 100) → SessionStarted (150)
3. Loop:
   - Send audio chunks (event 200)
   - Receive responses:
     - Event 350: Start accumulating audio
     - Event 352: Append audio chunk
     - Event 351: Complete sentence, play accumulated audio
4. Finish Session (event 900) → SessionFinished (950)
```

### Known API Behaviors

1. **Session ID**: API may return empty session_id - use client UUID
2. **Event 350/351 unreliable**: May send multiple sentences in one 350-351 pair
3. **Fast responses**: API returns faster than playback → queue buildup
4. **Streaming mode**: Use s2s mode for real-time (not s2t)

## Configuration Management

API credentials must be stored in a separate config file:
- **Never commit credentials to git** (config.json in .gitignore)
- Config file template: `config.example.json`
- Application gracefully handles missing credentials with clear error messages

Example `config.json`:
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

## Code Organization

```
src/
├── config.py                 # Configuration management
├── volcano_client.py         # Volcano API WebSocket client
├── translator.py             # Translation pipeline coordinator
├── audio_device_manager.py   # Audio device detection & routing (v0.2+)
├── audio_capture.py          # System audio capture (BlackHole)
├── audio_player.py           # Audio playback (Opus decode)
└── python_protogen/          # Protobuf generated code
    ├── common/
    │   ├── events_pb2.py     # Event type definitions
    │   └── rpcmeta_pb2.py    # RPC metadata
    └── products/understanding/
        ├── base/
        │   └── au_base_pb2.py  # Base types
        └── ast/
            └── ast_service_pb2.py  # TranslateRequest/Response
```

Maintain clear separation between:
- System audio interfacing (may use third-party tools)
- Core translation logic (business logic)
- Interface layer (CLI/GUI)

## Testing

### Test Structure

```
tests/
├── test_config.py               # Configuration loading/validation
├── test_volcano_client.py       # API client operations (mocked)
├── test_audio_device_manager.py # Device detection & routing (v0.2+)
├── test_audio_capture.py        # Audio capture functionality
├── test_audio_player.py         # Audio playback (mocked FFmpeg)
├── test_translator.py           # Translation coordinator
└── test_main.py                 # CLI interface
```

### Running Tests

```bash
# All tests
uv run pytest

# With coverage
uv run pytest --cov=src --cov-report=html

# Specific file
uv run pytest tests/test_config.py -v

# With timeout (prevents hanging)
uv run pytest --timeout=10
```

### Test Patterns

- Use `pytest-asyncio` for async tests
- Mock external dependencies (WebSocket, audio devices)
- Use fixtures for common setup (config, mock clients)
- Test both success and error cases

### Known Test Issues

- **Tests may hang**: Kill background `main.py` processes first
- **AsyncMock gotcha**: Use `new=AsyncMock(return_value=...)`, not `return_value=AsyncMock(...)`
- **Protobuf events**: Use actual enum values from `events_pb2.py`

## Common Workflows

### Adding a New Feature

1. **Write tests first** (TDD approach)
   ```bash
   # Create test file
   touch tests/test_new_feature.py
   # Write failing tests
   uv run pytest tests/test_new_feature.py -v
   ```

2. **Implement feature**
   - Follow layered architecture
   - Add type hints
   - Write docstrings

3. **Verify tests pass**
   ```bash
   uv run pytest
   ```

4. **Update documentation**
   - Update this file if architecture changes
   - Update README.md if user-facing
   - Add docstrings to new functions

### Debugging Translation Issues

1. **Enable debug logging**:
   ```bash
   uv run python main.py --debug
   ```

2. **Check event flow**:
   - Look for Event 350 (sentence start)
   - Verify Event 352 chunks are received
   - Confirm Event 351 (sentence end)

3. **Inspect audio**:
   ```bash
   # Test audio capture
   uv run python debug_audio.py
   ```

4. **Check API connection**:
   ```bash
   uv run python test_connection.py
   ```

### Audio Routing Architecture (v0.2+)

**Problem Solved**: Audio feedback loop eliminated

**New Architecture**:
```
System Audio → BlackHole (system output)
                ↓
        AudioCapture (input from BlackHole)
                ↓
        Volcano API Translation
                ↓
        AudioPlayer (output to Built-in Output, NOT BlackHole)
                ↓
        User hears translation only
```

**Key Features**:
- AudioDeviceManager detects and configures devices
- AudioCapture forced to use BlackHole
- AudioPlayer excludes BlackHole from output
- No more 中英混杂 (mixed languages)!

**Trade-off**: User only hears translated audio (original is captured but not played)

## Important Implementation Details

### Protobuf Code Generation

Generated from `protos/` directory:
```bash
# Don't regenerate unless proto files change
# Imports were patched: python_protogen → src.python_protogen
```

### Session Management

Always follow proper lifecycle:
```python
async with VolcanoClient(config) as client:
    await client.start_session()
    try:
        # Send audio, receive responses
        pass
    finally:
        await client.end_session()
```

### Audio Buffer Accumulation

**Critical**: Ogg Opus chunks must be accumulated before decoding
```python
# Event 350: Clear buffer
self._current_sentence_audio = []

# Event 352: Accumulate
self._current_sentence_audio.append(response.data)

# Event 351: Join and play
complete_audio = b''.join(self._current_sentence_audio)
await self.player.play(complete_audio)
```

### Async Task Management

Three concurrent tasks in `main.py`:
```python
capture_task = asyncio.create_task(translator._run_translation_loop())
receive_task = asyncio.create_task(translator._receive_responses())
play_task = asyncio.create_task(translator._play_audio_queue())

# Wait for completion or error
done, pending = await asyncio.wait(
    [capture_task, receive_task, play_task],
    timeout=0.1,
    return_when=asyncio.FIRST_COMPLETED
)
```

## Future Development

See [ROADMAP.md](ROADMAP.md) for planned features:

**Completed in v0.2**:
- ✅ Audio feedback loop fixed
- ✅ Automatic device detection

**High Priority (v0.3+)**:
1. Fully automatic system audio switching (currently manual)
2. GUI interface (PyQt/Electron)
3. Option to hear both original + translation

**Medium Priority**:
- Translation history/export

## Best Practices

When working on this codebase:

1. **Always use async/await** for I/O operations
2. **Mock external dependencies** in tests
3. **Follow TDD** - write tests first
4. **Keep layers decoupled** - API, Core, Interface
5. **Handle errors gracefully** - provide user-friendly messages
6. **Log important events** - use appropriate log levels
7. **Update documentation** - keep CLAUDE.md and README.md in sync
8. **Never commit secrets** - use config.json (gitignored)

## Resources

- Volcano Engine docs: https://www.volcengine.com/docs/6561/1756902
- BlackHole: https://github.com/ExistentialAudio/BlackHole
- sounddevice docs: https://python-sounddevice.readthedocs.io/
- FFmpeg python: https://github.com/kkroening/ffmpeg-python
- asyncio patterns: https://docs.python.org/3/library/asyncio.html

## Questions?

If you're unsure about:
- **Architecture decisions**: Check this file and README.md
- **API behavior**: Check Volcano Engine docs or `ve_ast_demo/ast_demo.py`
- **Test patterns**: Look at existing tests in `tests/`
- **Audio issues**: Check [ROADMAP.md](ROADMAP.md) for known issues
