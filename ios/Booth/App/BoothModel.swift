import Combine
import Foundation

@MainActor
final class BoothModel: ObservableObject {
    private enum Phase { case idle, requesting, paused, connecting, live, retrying, stopping, playingSample }
    @Published private var phase = Phase.idle
    @Published private(set) var config = BoothConfig()
    @Published private(set) var elapsed = "00:00"
    @Published private(set) var started = false
    @Published private(set) var replayDone = false
    @Published private(set) var pipActive = false
    @Published private(set) var message: String?
    @Published private(set) var preview = false
    @Published var showSetup = false
    @Published var confirmReplacement = false
    @Published private var captions = Captions()
    @Published private var quiet = false

    var entries: [CaptionEntry] { captions.entries }
    var active: Bool { phase != .idle && phase != .requesting }
    var busy: Bool { phase == .requesting || phase == .stopping }
    var paused: Bool { phase == .paused }
    var pipSupported: Bool { pip.supported }
    var status: String {
        switch phase {
        case .idle: return ""
        case .requesting: return "等待授权"
        case .paused: return replayDone ? "预览结束" : "已暂停"
        case .connecting: return "连接中"
        case .live: return quiet ? "等待声音" : "翻译中"
        case .retrying: return "正在重连"
        case .stopping: return "收尾中"
        case .playingSample: return "字幕预览"
        }
    }

    let pip = CaptionPiP()
    let capture = SystemCapture()
    private let open: (URLRequest) -> ASTSocket
    private let sampleURL: URL?
    private lazy var speech = SpeechPlayer { [weak self] in self?.notify($0) }
    private var client: ASTClient?
    private var silentFrames = 0
    private var elapsedMS = 0
    private var ticking: Task<Void, Never>?
    private var hideMessage: Task<Void, Never>?
    private var saveTask: Task<Void, Never>?
    private var audioTask: Task<Void, Never>?
    private var wantsAudio = false
    private var replay: Task<Void, Never>?
    private var samples: [PreviewSample] = []
    private var sampleIndex = 0
    private var original: Captions?
    private var savedRevision = 0
    private var session = UUID()
    private var pendingShare: (url: URL, session: UUID, revision: Int)?

    init(open: @escaping (URLRequest) -> ASTSocket = ASTTransport.open,
         sampleURL: URL? = Bundle.main.url(forResource: "harvard_en_zh_s2s", withExtension: "jsonl")) {
        self.open = open
        self.sampleURL = sampleURL
        do { config = try SettingsStore.load() }
        catch { message = "读取设置失败，请解锁设备后重新打开 Booth。" }
        pip.onActive = { [weak self] active in self?.pipActive = active }
        pip.onError = { [weak self] text in self?.notify(text) }
        pip.onPlay = { [weak self] play in
            guard let self, self.active, play == self.paused else { return }
            self.togglePause()
        }
    }

    func start() {
        guard phase == .idle else { return }
        guard config.ready else { showSetup = true; return }
        if captions.revision != savedRevision { confirmReplacement = true }
        else { requestCapture() }
    }

    func requestCapture() {
        guard phase == .idle else { return }
        do { try ASTClient.validate(config) }
        catch { notify(error.localizedDescription); return }
        dismissMessage()
        phase = .requesting
        capture.start(onStart: { [weak self] in
            guard let self, self.phase == .requesting else { return }
            self.elapsedMS = 0
            self.elapsed = "00:00"
            self.phase = .paused
            self.refreshPiP()
        }, onPCM: { [weak self] in self?.send($0) }, onEnd: { [weak self] error in
            self?.stop()
            if let error { self?.notify(error) }
        })
        capture.setPaused(true)
    }

    private func send(_ frame: Data) {
        guard phase == .connecting || phase == .live else { return }
        silentFrames = PCMFramer.isSilent(frame) ? silentFrames + 1 : 0
        if quiet != (silentFrames >= 38) {
            quiet.toggle()
            refreshPiP()
        }
        client?.send(frame)
    }

    // A quick stop and restart must not let an old deactivation silence the new player.
    private func setAudio(_ enabled: Bool) {
        guard wantsAudio != enabled else { return }
        wantsAudio = enabled
        let previous = audioTask
        audioTask = Task { [weak self] in
            await previous?.value
            if !enabled { await PlaybackSession.deactivate(); return }
            guard self?.wantsAudio == true else { return }
            do { try await PlaybackSession.activate() }
            catch {
                guard let self, wantsAudio else { return }
                wantsAudio = false
                notify("无法开启音频播放，字幕仍可使用。")
            }
        }
    }

    func togglePause() {
        guard active, !busy else { return }
        if paused {
            if !preview || pipActive { setAudio(true) }
            if preview { playSample() } else { connect() }
        } else {
            pause()
        }
    }

    func interrupt() {
        wantsAudio = false
        guard active, !paused, !busy else { return }
        pause()
        notify("音频被打断，轻点继续恢复翻译。")
    }

    private func connect() {
        dismissMessage()
        phase = .connecting
        quiet = false
        silentFrames = 0
        speech.setVolume(config.volume)
        let next = ASTClient(config: config, open: open) { [weak self] event in self?.receive(event) }
        client = next
        capture.setPaused(false)
        refreshPiP()
        next.start()
    }

    private func pause() {
        phase = .paused
        capture.setPaused(true)
        client?.cancel()
        client = nil
        speech.stop()
        replay?.cancel()
        ticking?.cancel()
        if started && !preview { captions.seal(at: elapsedMS) }
        refreshPiP()
    }

    func stop() {
        guard phase != .idle, phase != .stopping else { return }
        phase = .stopping
        capture.stop()
        pip.stop()
        speech.stop()
        ticking?.cancel()
        replay?.cancel()
        setAudio(false)
        if let client { client.stop() }
        else { finish() }
    }

    private func finish() {
        if preview {
            if let original { captions = original }
            original = nil
            samples = []
            replayDone = false
            preview = false
        } else if started {
            captions.seal(at: elapsedMS)
        }
        client = nil
        started = false
        phase = .idle
    }

    private func receive(_ event: ASTEvent) {
        switch event {
        case .connected:
            guard phase != .stopping else { return }
            if !started {
                resetHistory()
                started = true
            } else if phase == .retrying {
                captions.seal(at: elapsedMS)
            }
            capture.setPaused(false)
            quiet = false
            silentFrames = 0
            phase = .live
            startClock()
        case .reconnecting:
            if phase == .live { captions.seal(at: elapsedMS) }
            capture.setPaused(true)
            speech.stop()
            phase = .retrying
        case let .source(text, final, begin, end):
            captions.append(source: true, text: text, final: final, start: begin, end: end)
        case let .translation(text, final, begin, end):
            captions.append(source: false, text: text, final: final, start: begin, end: end)
        case .speechStart:
            if phase == .live { speech.beginSentence() }
            return
        case .speech(let bytes):
            if phase == .live { speech.push(bytes) }
            return
        case .speechEnd:
            speech.endSentence()
            return
        case .finished:
            if phase == .stopping { finish() }
            else { pause(); notify("服务连接已结束，轻点继续可重新连接。") }
            return
        case .failed(let reason):
            if phase == .stopping { finish() } else { pause() }
            notify(reason)
            return
        }
        refreshPiP()
    }

    private func startClock() {
        ticking?.cancel()
        let base = elapsedMS
        let startedAt = ContinuousClock.now
        ticking = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(250))
                guard !Task.isCancelled, let self else { return }
                let delta = startedAt.duration(to: .now).components
                elapsedMS = base + Int(delta.seconds) * 1000 + Int(delta.attoseconds / 1_000_000_000_000_000)
                let label = Captions.clock(elapsedMS)
                if elapsed != label { elapsed = label }
            }
        }
    }

    func togglePiP() {
        guard active, !busy else { return }
        setAudio(true)
        refreshPiP()
        pip.toggle()
    }

    private func refreshPiP() {
        guard active, !busy, pip.supported else { return }
        let pair = started || preview ? captions.latestPair : nil
        let label: String
        switch phase {
        case .paused where !started && !preview: label = "点播放开始翻译"
        case .playingSample: label = ""
        case .live where !quiet: label = ""
        default: label = status
        }
        pip.update(source: config.showSource ? pair?.source ?? "" : "",
                   translation: pair?.translation ?? "", status: label, paused: paused, size: config.captionSize)
    }

    func startPreview() {
        guard phase == .idle else { return }
        guard let url = sampleURL,
              let sample = try? PreviewSample.load(from: url) else {
            notify("无法打开字幕样本。")
            return
        }
        dismissMessage()
        original = captions
        samples = sample
        preview = true
        replayDone = true
        playSample()
    }

    private func playSample() {
        if replayDone {
            captions = Captions()
            sampleIndex = 0
            elapsedMS = 0
            elapsed = "00:00"
            replayDone = false
        }
        phase = .playingSample
        startClock()
        refreshPiP()
        replay = Task { [weak self] in
            while let self, sampleIndex < samples.count, !Task.isCancelled {
                let current = samples[sampleIndex]
                let delay = sampleIndex == 0 ? 100 : current.t_ms - samples[sampleIndex - 1].t_ms
                try? await Task.sleep(for: .milliseconds(min(1600, max(10, delay))))
                guard !Task.isCancelled else { return }
                receive(current.event)
                sampleIndex += 1
            }
            guard let self, !Task.isCancelled else { return }
            replayDone = true
            pause()
        }
    }

    func update(_ change: (inout BoothConfig) -> Void) {
        var next = config
        change(&next)
        guard next != config, BoothConfig.supports(next.source, next.target) else { return }
        let restart = next.changesStream(from: config) && active && !paused && !busy && !preview
        if restart { pause() }
        if config.volume != next.volume { speech.setVolume(next.volume) }
        config = next
        if restart { connect() }
        else { refreshPiP() }
        // Coalesce slider changes without rewriting Keychain credentials.
        saveTask?.cancel()
        saveTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(200))
            guard let self, !Task.isCancelled else { return }
            do { try SettingsStore.savePreferences(config) }
            catch { notify("本次偏好设置未能保存。") }
        }
    }

    func test(_ config: BoothConfig) async throws {
        try await ASTClient.check(config)
    }

    func save(_ config: BoothConfig) throws {
        try ASTClient.validate(config)
        saveTask?.cancel()
        try SettingsStore.save(config)
        self.config = config
        notify("设置已保存")
    }

    func deleteCredentials() throws {
        guard phase == .idle else { throw ASTError("请先结束当前会话。") }
        try SettingsStore.deleteCredentials()
        config = config.preferences
        notify("已删除本机凭据和术语")
    }

    private func resetHistory() {
        session = UUID()
        captions = Captions()
        savedRevision = 0
    }

    func clear() {
        if phase == .idle { resetHistory() }
    }

    func export(_ format: String) throws -> URL {
        let result = try captions.export(format, bilingual: config.showSource)
        let url = FileManager.default.temporaryDirectory
            .appending(path: "Booth-\(UUID().uuidString.prefix(8)).\(format)")
        var options: Data.WritingOptions = .atomic
        #if os(iOS)
        options.insert(.completeFileProtection)
        #endif
        try result.data.write(to: url, options: options)
        if result.complete && !preview {
            pendingShare = (url, session, captions.revision)
        }
        return url
    }

    func didExport(_ url: URL, completed: Bool) {
        try? FileManager.default.removeItem(at: url)
        if let share = pendingShare, share.url == url {
            if completed, share.session == session { savedRevision = share.revision }
            pendingShare = nil
        }
    }

    func dismissMessage() {
        hideMessage?.cancel()
        message = nil
    }

    func notify(_ text: String) {
        dismissMessage()
        message = text
        hideMessage = Task { [weak self] in
            try? await Task.sleep(for: .seconds(6))
            if !Task.isCancelled { self?.message = nil }
        }
    }
}
