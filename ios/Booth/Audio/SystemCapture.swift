#if targetEnvironment(simulator)
import Foundation

// The iOS Simulator SDK does not ship ScreenCaptureKit.
@MainActor
final class SystemCapture {
    func start(
        onStart: @escaping @MainActor () -> Void,
        onPCM: @escaping @MainActor (Data) -> Void,
        onEnd: @escaping @MainActor (String?) -> Void
    ) {
        onEnd("模拟器不支持系统音频采集。请用真机翻译，或在设置中选择「字幕预览」。")
    }
    func setPaused(_ paused: Bool) {}
    func stop() {}
}
#else
@preconcurrency import ScreenCaptureKit

@MainActor
final class SystemCapture {
    private var session: CaptureSession?

    isolated deinit { stop() }

    func start(
        onStart: @escaping @MainActor () -> Void,
        onPCM: @escaping @MainActor (Data) -> Void,
        onEnd: @escaping @MainActor (String?) -> Void
    ) {
        stop()
        let session = CaptureSession()
        self.session = session
        session.onStart = onStart
        session.onPCM = onPCM
        session.onEnd = { [weak self] error in
            self?.session = nil
            onEnd(error)
        }
        session.present()
    }

    func setPaused(_ paused: Bool) {
        session?.paused = paused
    }

    func stop() {
        session?.stop()
        session = nil
    }
}

/// A fresh observer per grant keeps late callbacks from a previous picker or stream isolated.
@MainActor
private final class CaptureSession: NSObject, SCContentSharingPickerObserver, SCStreamDelegate, @preconcurrency SCStreamOutput {
    private let picker = SCContentSharingPicker.shared
    private var stream: SCStream?
    private var framer = PCMFramer()
    var onStart: (() -> Void)?
    var onPCM: ((Data) -> Void)?
    var onEnd: ((String?) -> Void)?
    var paused = false {
        didSet { if paused { framer = PCMFramer() } }
    }

    func present() {
        guard picker.isAvailable else {
            finish("当前设备无法共享屏幕，请检查系统的录屏限制。")
            return
        }
        picker.add(self)
        picker.isActive = true
        picker.present()
    }

    func stop() {
        picker.remove(self)
        picker.isActive = false
        onStart = nil
        onPCM = nil
        onEnd = nil
        if let stream {
            self.stream = nil
            Task { try? await stream.stopCapture() }
        }
    }

    private func finish(_ message: String?) {
        guard let onEnd else { return }
        stop()
        onEnd(message)
    }

    private func begin(_ filter: SCContentFilter) async {
        guard onEnd != nil, stream == nil else { return }
        let config = SCStreamConfiguration()
        config.capturesAudio = true
        config.excludesCurrentProcessAudio = true
        config.sampleRate = PCMFramer.sampleRate
        config.channelCount = 1
        let stream = SCStream(filter: filter, configuration: config, delegate: self)
        self.stream = stream
        do {
            // Subscribe only to system audio. Neither screen nor microphone samples enter Booth.
            try stream.addStreamOutput(self, type: .audio, sampleHandlerQueue: .main)
            try await stream.startCapture()
            guard self.stream === stream else {
                try? await stream.stopCapture()
                return
            }
            let started = onStart
            onStart = nil
            started?()
        } catch {
            finish(Self.message(error))
        }
    }

    private static func message(_ error: Error) -> String? {
        if let error = error as? SCStreamError,
           error.code == .userStopped || error.code == .userDeclined { return nil }
        return "系统音频共享已中断，请重新开始翻译。"
    }

    nonisolated func contentSharingPicker(
        _ picker: SCContentSharingPicker, didUpdateWith filter: SCContentFilter, for stream: SCStream?
    ) {
        guard stream == nil else { return }
        Task { @MainActor [weak self] in await self?.begin(filter) }
    }

    nonisolated func contentSharingPicker(_ picker: SCContentSharingPicker, didCancelFor stream: SCStream?) {
        guard stream == nil else { return }
        Task { @MainActor [weak self] in self?.finish(nil) }
    }

    nonisolated func contentSharingPickerStartDidFailWithError(_ error: Error) {
        Task { @MainActor [weak self] in self?.finish(Self.message(error)) }
    }

    nonisolated func stream(_ stream: SCStream, didStopWithError error: Error) {
        Task { @MainActor [weak self] in
            guard self?.stream === stream else { return }
            self?.stream = nil
            self?.finish(Self.message(error))
        }
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sample: CMSampleBuffer, of type: SCStreamOutputType) {
        // The sample handler queue is explicitly .main. Consume the temporary audio buffers inline.
        guard type == .audio, self.stream === stream, onStart == nil, !paused,
              sample.isValid, sample.dataReadiness == .ready, sample.numSamples > 0 else { return }
        do {
            for frame in try framer.append(sample) where !paused { onPCM?(frame) }
        } catch {
            finish("无法读取系统音频格式，请重新开始翻译。")
        }
    }
}
#endif
