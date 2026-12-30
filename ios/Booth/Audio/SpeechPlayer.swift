import AVFoundation

@MainActor
final class SpeechPlayer {
    private let onError: @MainActor (String) -> Void
    private let queue = DispatchQueue(label: "Booth.translatedSpeech", qos: .userInitiated)
    private var output: SpeechOutput?
    private var volume = 100
    private var pending = 0
    private var pendingBytes = 0

    init(onError: @escaping @MainActor (String) -> Void) {
        self.onError = onError
    }

    isolated deinit { stop() }

    func setVolume(_ percent: Int) {
        volume = min(150, max(0, percent))
        submit { [volume] in $0.setVolume(volume) }
    }

    func beginSentence() {
        if output == nil {
            output = SpeechOutput()
            setVolume(volume)
        }
        submit { $0.decoder = OpusDecoder() }
    }

    func push(_ data: Data) {
        submit(bytes: data.count) { output in
            try output.decoder?.push(data) { try output.play($0) }
        }
    }

    func endSentence() {
        // Already scheduled PCM must be allowed to finish after the server closes a sentence.
        submit { $0.decoder = nil }
    }

    func stop() {
        guard let output else { return }
        output.cancel()
        queue.async { output.close() }
        self.output = nil
        pending = 0
        pendingBytes = 0
    }

    private func submit(bytes: Int = 0, _ operation: @escaping @Sendable (SpeechOutput) throws -> Void) {
        guard let output else { return }
        guard pending < 256, pendingBytes + bytes <= 4 * 1_024 * 1_024 else {
            stop()
            onError("译音积压，已跳过当前句。")
            return
        }
        pending += 1
        pendingBytes += bytes
        queue.async { [weak self, weak output] in
            guard let output, !output.cancelled else { return }
            var message: String?
            do {
                try operation(output)
            } catch OpusDecoder.Failure.malformedStream {
                output.decoder = nil
                message = "当前句译音不完整，已跳过。"
            } catch {
                output.close()
                message = "暂时无法播放译音，字幕会继续显示。"
            }
            DispatchQueue.main.async { [weak self, weak output, message] in
                guard let self, let output, self.output === output else { return }
                self.pending -= 1
                self.pendingBytes -= bytes
                if let message { self.onError(message) }
            }
        }
    }
}

/// All decoding and engine operations run on one serial queue. Cancellation also interrupts
/// a burst of packets within a single WebSocket message, without blocking the UI.
private final class SpeechOutput: @unchecked Sendable {
    var decoder: OpusDecoder?
    private lazy var engine = AVAudioEngine()
    private lazy var node = AVAudioPlayerNode()
    private let lock = NSLock()
    private var stopped = false
    private var queuedFrames = 0

    var cancelled: Bool { lock.withLock { stopped } }

    func cancel() {
        lock.withLock { stopped = true }
    }

    func close() {
        decoder = nil
        if node.engine != nil {
            node.stop()
            engine.stop()
        }
    }

    func setVolume(_ percent: Int) {
        // AVAudioPlayerNode.volume is 0...1. Reserve enough gain for Booth's 150% setting.
        node.volume = Float(percent) / 150
    }

    func play(_ pcm: AVAudioPCMBuffer) throws {
        guard !cancelled else { throw CancellationError() }
        if !engine.isRunning {
            let route = engine.outputNode.outputFormat(forBus: 0)
            guard route.channelCount > 0, route.sampleRate > 0 else { throw OpusDecoder.Failure.unavailable }
            if node.engine == nil { engine.attach(node) }
            try engine.connectNode(node, to: engine.mainMixerNode, format: pcm.format)
            try engine.start()
        }
        let frames = Int(pcm.frameLength)
        guard let samples = pcm.floatChannelData?[0], engine.isRunning else {
            throw OpusDecoder.Failure.unavailable
        }
        let accepted = lock.withLock {
            guard !stopped, queuedFrames + frames <= 20 * OpusDecoder.sampleRate else { return false }
            queuedFrames += frames
            return true
        }
        guard accepted else { throw OpusDecoder.Failure.unavailable }
        for i in 0..<frames { samples[i] *= 1.5 }
        node.scheduleBuffer(pcm, completionCallbackType: .dataPlayedBack) { [weak self] _ in
            guard let self else { return }
            self.lock.withLock { self.queuedFrames -= frames }
        }
        if !node.isPlaying { try node.playAudio(at: nil) }
    }
}
