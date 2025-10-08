# RT Translate

Real-time simultaneous interpretation client for macOS using Volcano Engine API.

## Features

- **System Audio Capture**: Capture audio from any application (YouTube, meetings, videos, etc.)
- **Real-time Translation**: Powered by Volcano Engine AST (Audio Speech Translation) API
- **Live Audio Playback**: Hear translated audio in real-time
- **Bidirectional Translation**: Supports English ↔ Chinese
- **CLI Interface**: Simple command-line operation

## Status

✅ **Demo Version Complete** - Core translation pipeline working

⚠️ **Known Issue**: Audio feedback loop (translated audio is recaptured, causing混杂)
- See [ROADMAP.md](ROADMAP.md) for planned fixes

## Prerequisites

### System Requirements
- macOS 11.0 or later
- Python 3.13+

### System Dependencies

Install required system libraries via Homebrew:

```bash
# FFmpeg for audio decoding
brew install ffmpeg

# PortAudio for audio I/O
brew install portaudio

# BlackHole virtual audio device for system audio capture
brew install blackhole-2ch
```

### Volcano Engine API

1. Sign up at [Volcano Engine](https://www.volcengine.com/)
2. Create an AST (Audio Speech Translation) service
3. Obtain credentials:
   - `app_key`
   - `access_key`
   - `resource_id`

API Documentation: https://www.volcengine.com/docs/6561/1756902

## Installation

```bash
# Clone the repository
git clone <your-repo-url>
cd rt_translate

# Install Python dependencies
uv sync
# or using pip:
# pip install -e .
```

## Configuration

1. Copy the example configuration:
```bash
cp config.example.json config.json
```

2. Edit `config.json` with your Volcano Engine credentials:
```json
{
  "app_key": "your_app_key_here",
  "access_key": "your_access_key_here",
  "resource_id": "your_resource_id_here",
  "source_language": "en",
  "target_language": "zh",
  "mode": "s2s"
}
```

**Supported Languages:**
- `en` - English
- `zh` - Chinese
- And more (check Volcano Engine documentation)

**Translation Modes:**
- `s2s` - Speech-to-Speech (recommended for real-time)
- `s2t` - Speech-to-Text (translation text only)

## Usage

### Audio Setup (macOS)

**Current Setup (Manual):**

1. **Create Multi-Output Device**:
   - Open **Audio MIDI Setup** (`/Applications/Utilities/Audio MIDI Setup.app`)
   - Click **+** button → **Create Multi-Output Device**
   - Check both:
     - ✓ BlackHole 2ch (for audio capture)
     - ✓ Built-in Output (for hearing audio)
   - Set as **Master Device**: Built-in Output

2. **Configure System Audio**:
   - Open **System Settings** → **Sound**
   - **Output**: Select "Multi-Output Device"
   - **Input**: Select "BlackHole 2ch"

3. **Play audio** from any source (YouTube, Zoom, etc.) - it will be captured

⚠️ **Important**: This setup captures ALL system audio, including the translated output, causing feedback loops. See [ROADMAP.md](ROADMAP.md) for planned improvements.

### Running the Application

```bash
# Basic usage (uses config.json)
uv run python main.py

# With debug logging
uv run python main.py --debug

# Custom config file
uv run python main.py --config /path/to/config.json

# Override language settings
uv run python main.py --from en --to zh

# Show help
uv run python main.py --help
```

**Example Output:**
```
============================================================
RT Translate - Real-time Translation Client
============================================================
Translation: en → zh
Mode: s2s
Press Ctrl+C to stop
============================================================
Starting translation pipeline...
Connected to Volcano Engine (logid=...)
Session started (ID=...)
📝 Translation (event=651): Hello
🔊 Playing translated audio (4202 bytes)
```

### Testing Connection

Test your API credentials and network connectivity:

```bash
uv run python test_connection.py
```

### Testing Audio Capture

Verify BlackHole audio routing:

```bash
uv run python debug_audio.py
```

Play some audio while running this script - you should see volume levels detected.

## Development

### Project Structure

```
rt_translate/
├── src/
│   ├── config.py              # Configuration management
│   ├── volcano_client.py      # Volcano Engine WebSocket client
│   ├── translator.py          # Translation pipeline coordinator
│   ├── audio_capture.py       # System audio capture (BlackHole)
│   ├── audio_player.py        # Audio playback (Opus decoding)
│   └── python_protogen/       # Protobuf generated code
├── tests/                     # Test suite (pytest)
├── config.example.json        # Example configuration template
├── main.py                    # CLI entry point
├── test_connection.py         # API connection test utility
├── debug_audio.py            # Audio capture debug utility
├── CLAUDE.md                  # Project guide for Claude Code
└── ROADMAP.md                 # Future development plan
```

### Architecture

The project follows a **layered architecture** to enable future GUI development:

1. **API Layer** (`volcano_client.py`)
   - WebSocket connection management
   - Protobuf message serialization/parsing
   - Session lifecycle handling

2. **Core Functionality** (`translator.py`, `audio_*.py`)
   - Audio capture from system
   - Translation pipeline coordination
   - Audio playback with Opus decoding

3. **Interface Layer** (`main.py`)
   - CLI argument parsing
   - User interaction
   - Designed to be replaceable with GUI

### Running Tests

```bash
# Run all tests
uv run pytest
```

**Test Coverage:**
- Configuration loading and validation
- Volcano API client operations
- Audio capture and playback
- Translation coordinator
- CLI interface

## Troubleshooting

### No Audio Captured

**Symptoms**: No translation output, or "AudioMuted" events in debug logs

**Solutions**:
1. Verify BlackHole is installed: `brew list | grep blackhole`
2. Check **System Settings → Sound → Input** = "BlackHole 2ch"
3. Ensure audio is actually playing (test with `debug_audio.py`)
4. Verify Multi-Output Device includes BlackHole

### No Audio Playback

**Symptoms**: See translation text but no audio

**Solutions**:
1. Check **System Settings → Sound → Output** = "Multi-Output Device"
2. Verify Multi-Output Device includes "Built-in Output"
3. Check volume levels (not muted)
4. Run with `--debug` to see if audio data is received

### API Connection Errors

**Symptoms**: "Failed to connect to Volcano Engine" or session errors

**Solutions**:
1. Verify `config.json` credentials are correct
2. Check network connectivity
3. Ensure Volcano Engine service is active and has quota
4. Check firewall settings (allow WebSocket connections)

### Audio Quality Issues

**Symptoms**: Choppy, distorted, or delayed audio

**Known Issues**:
- Audio feedback loop (translated audio recaptured) - see [ROADMAP.md](ROADMAP.md)
- Queue buildup causing delays (API returns faster than playback)

**Temporary Workarounds**:
- Restart the application periodically
- Use headphones to monitor original audio separately

### Tests Hanging

**Symptoms**: `pytest` hangs or times out

**Solutions**:
1. Kill any background main.py processes
2. Run with timeout: `pytest --timeout=10`
3. Check for leaked asyncio tasks

## Known Limitations

1. **Audio Feedback Loop**: Translated audio is recaptured, causing混杂 (planned fix: virtual audio device)
2. **Manual Audio Setup**: Requires manual Multi-Output Device configuration (planned: auto-switching)
4. **No GUI**: CLI only (planned for future versions)

See [ROADMAP.md](ROADMAP.md) for planned improvements.

## Contributing

This project uses Test-Driven Development (TDD). When contributing:

1. **Write tests first** for new functionality
2. **Implement** the feature
3. **Ensure all tests pass**: `uv run pytest`
4. **Update documentation** (README, CLAUDE.md, docstrings)
5. **Submit pull request** with clear description

## Acknowledgments

- **Volcano Engine** for providing AST (Audio Speech Translation) API
- **BlackHole** for macOS virtual audio routing
- **FFmpeg** for audio codec support
- **sounddevice** and **portaudio** for cross-platform audio I/O

## References

- [Volcano Engine AST Documentation](https://www.volcengine.com/docs/6561/1756902)
- [BlackHole Audio Driver](https://github.com/ExistentialAudio/BlackHole)
- [FFmpeg Documentation](https://ffmpeg.org/documentation.html)
