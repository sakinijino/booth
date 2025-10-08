# RT Translate - Development Roadmap

This document outlines the planned development roadmap for rt_translate.

## Version History

### v0.1 - Demo Version (Current) ✅

**Completed Features:**
- [x] Volcano Engine API WebSocket client
- [x] Real-time audio capture via BlackHole
- [x] Speech-to-Speech translation (s2s mode)
- [x] Audio playback with Opus decoding
- [x] CLI interface
- [x] English ↔ Chinese translation
- [x] Test suite (config, API client, audio I/O, translator)
- [x] TDD development approach

**Known Issues:**
- ⚠️ **Audio feedback loop**: BlackHole captures ALL system output, including translated audio → 中英混杂
- ⚠️ Queue buildup: API returns faster than playback → delayed translations
- ⚠️ Manual audio device setup required
- ⚠️ Some tests may hang (requires manual process cleanup)

## Upcoming Versions

### v0.2 - Audio Routing Fix (High Priority)

**Goal**: Fix audio feedback loop issue

**Tasks:**

1. **Virtual Audio Device Solution** 🎯
   - Research approaches:
     - Option A: Create custom virtual audio device (like Zoom/Teams)
     - Option B: Use loopback audio with selective routing
   - Compare approaches (complexity, reliability, performance)
   - Implement chosen solution

2. **Automatic Audio Device Management**
   - Detect and save current audio device on startup
   - Auto-switch to appropriate devices for translation
   - Restore original devices on exit
   - Handle device failures gracefully

3. **Improved Audio Pipeline**
   - Separate input and output audio streams
   - Implement audio stream tagging/filtering
   - Prevent translated audio from being recaptured

**Success Criteria:**
- ✅ No audio feedback loop (clean translations)
- ✅ Auto device switching (no manual setup)
- ✅ Original audio + translation playback without interference

---

### v0.3 - GUI Development (High Priority)

**Goal**: Replace CLI with modern GUI interface

**Tasks:**

1. **GUI Framework Selection**
   - Evaluate options:
     - PyQt6 (native, fast)
     - Electron (web-based, modern)
     - Tauri (Rust + web, lightweight)
   - Prototype basic UI
   - Choose framework

2. **Core GUI Features**
   - System tray integration (run in background)
   - Start/Stop translation controls
   - Language selection dropdown
   - Real-time translation display (text + audio)
   - Audio device selection
   - Settings panel (API credentials, preferences)

3. **Advanced GUI Features**
   - Translation history view
   - Export translations (text/audio)
   - Dark mode / Light mode
   - Keyboard shortcuts
   - Notifications for translation start/stop

**Design Principles:**
- Clean, minimal interface
- Low latency UI updates
- Non-intrusive (can run in background)
- Easy access to controls

**Success Criteria:**
- ✅ Fully functional GUI replacing CLI
- ✅ All existing features accessible
- ✅ Better user experience than CLI

---

## Contributing

See planned features above and [README.md](README.md) for contribution guidelines.

To propose a new feature or change priorities:
1. Open an issue on GitHub
2. Describe the feature and use case
3. Discuss implementation approach
4. Submit PR with tests and documentation

## Versioning Strategy

- **v0.x**: Pre-release versions (breaking changes allowed)
- **v1.0**: First stable release (audio routing fixed, GUI complete)
- **v1.x**: Minor updates (new features, backward compatible)
- **v2.0+**: Major updates (breaking changes, architectural rewrites)

## License

[To be determined - add license information]
