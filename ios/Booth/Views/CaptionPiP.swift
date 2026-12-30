import AVFoundation
import AVKit
import CoreText
import CoreVideo
import SwiftUI
import UIKit

/// The inline player and system PiP share one display layer. Its only video
/// frames are locally typeset captions, never images of the shared screen.
@MainActor
final class CaptionPiP: NSObject {
    let supported = AVPictureInPictureController.isPictureInPictureSupported()
    var onActive: ((Bool) -> Void)?
    var onPlay: ((Bool) -> Void)?
    var onError: ((String) -> Void)?

    fileprivate let surface = CaptionSurface(frame: .zero)
    private let clock = AVSampleBufferRenderSynchronizer()
    private lazy var receiver = clock.sampleBufferReceiver(adding: surface.video.sampleBufferRenderer)
    private lazy var pool = CaptionFrame.makePool()
    private var controller: AVPictureInPictureController?
    private var latest: CaptionFrame?
    private var pendingDraw: Task<Void, Never>?
    private var pendingStart: Task<Void, Never>?
    private var opening = false

    func update(source: String, translation: String, status: String, paused: Bool, size: Int) {
        guard supported else { return }
        let frame = CaptionFrame(
            source: String(source.suffix(240)), translation: String(translation.suffix(240)),
            status: status, paused: paused, size: size
        )
        guard frame != latest else { return }
        let immediate = latest?.paused != paused || latest?.size != size
        latest = frame
        if controller == nil {
            _ = receiver
            clock.delaysRateChangeUntilHasSufficientMediaData = false
            clock.setRate(1, time: .zero)
            let content = AVPictureInPictureController.ContentSource(
                sampleBufferDisplayLayer: surface.video, playbackDelegate: self
            )
            let player = AVPictureInPictureController(contentSource: content)
            player.requiresLinearPlayback = true
            player.delegate = self
            controller = player
        }
        if immediate {
            pendingDraw?.cancel()
            pendingDraw = nil
            draw()
            controller?.invalidatePlaybackState()
        } else if pendingDraw == nil {
            // Coalesce recognition fragments. No timer runs while captions are still.
            pendingDraw = Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(85))
                guard !Task.isCancelled else { return }
                self?.pendingDraw = nil
                self?.draw()
            }
        }
    }

    @discardableResult
    private func draw() -> Bool {
        guard let latest, let pool else { return false }
        // The live clock keeps running while translation is paused so that
        // appearance changes and pause messages can still replace the image.
        if clock.rate == 0 { clock.rate = 1 }
        guard let image = latest.render(pool: pool) else { return false }
        let frame = CMReadySampleBuffer(pixelBuffer: image, presentationTimeStamp: clock.currentTime())
        let sample = CMReadySampleBuffer<CMSampleBuffer.DynamicContent>(frame)
        if case .enqueued = receiver.enqueueImmediately(sample) { return true }
        // Decoding resources may be reclaimed while the device is locked.
        receiver.flush()
        if case .enqueued = receiver.enqueueImmediately(sample) { return true }
        return false
    }

    func toggle() {
        guard let controller, latest != nil else {
            onError?("当前无法打开画中画")
            return
        }
        if controller.isPictureInPictureActive {
            controller.stopPictureInPicture()
            return
        }
        guard !opening else { return }
        guard draw() else {
            onError?("暂时无法显示画中画字幕，请稍后重试")
            return
        }
        opening = true
        // Starting immediately after capture can race AVKit's first displayed frame.
        pendingStart = Task { [weak self] in
            for _ in 0..<20 {
                guard !Task.isCancelled else { return }
                if controller.isPictureInPicturePossible {
                    controller.startPictureInPicture()
                    return
                }
                try? await Task.sleep(for: .milliseconds(100))
            }
            guard !Task.isCancelled else { return }
            self?.opening = false
            self?.onError?("画中画暂不可用，请关闭其他画中画后重试")
        }
    }

    func stop() {
        pendingDraw?.cancel()
        pendingDraw = nil
        pendingStart?.cancel()
        pendingStart = nil
        latest = nil
        opening = false
        guard let controller else { return }
        controller.stopPictureInPicture()
        controller.invalidatePlaybackState()
        clock.rate = 0
        Task { [weak self] in
            guard let self, latest == nil else { return }
            await receiver.flush(removingDisplayedImage: true)
            if latest != nil { draw() }
        }
    }
}

extension CaptionPiP: @MainActor AVPictureInPictureControllerDelegate {
    func pictureInPictureControllerDidStartPictureInPicture(_ controller: AVPictureInPictureController) {
        opening = false
        if latest == nil { controller.stopPictureInPicture() }
        else { onActive?(true) }
    }

    func pictureInPictureControllerDidStopPictureInPicture(_ controller: AVPictureInPictureController) {
        opening = false
        onActive?(false)
        draw()
    }

    func pictureInPictureController(
        _ controller: AVPictureInPictureController, failedToStartPictureInPictureWithError error: Error
    ) {
        opening = false
        onActive?(false)
        if latest != nil { onError?("画中画启动失败，请回到 Booth 后重试") }
    }

    func pictureInPictureController(
        _ controller: AVPictureInPictureController,
        restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completion: @escaping (Bool) -> Void
    ) {
        completion(latest != nil)
    }
}

extension CaptionPiP: @MainActor AVPictureInPictureSampleBufferPlaybackDelegate {
    func pictureInPictureController(_ controller: AVPictureInPictureController, setPlaying playing: Bool) {
        if latest != nil { onPlay?(playing) }
        controller.invalidatePlaybackState()
    }

    func pictureInPictureControllerIsPlaybackPaused(_ controller: AVPictureInPictureController) -> Bool {
        latest?.paused ?? true
    }

    func pictureInPictureControllerTimeRangeForPlayback(_ controller: AVPictureInPictureController) -> CMTimeRange {
        latest == nil ? .invalid : CMTimeRange(start: .zero, duration: .positiveInfinity)
    }

    func pictureInPictureController(_ controller: AVPictureInPictureController,
                                    didTransitionToRenderSize newRenderSize: CMVideoDimensions) {}

    func pictureInPictureController(_ controller: AVPictureInPictureController,
                                    skipByInterval interval: CMTime, completion: @escaping () -> Void) {
        completion()
    }
}

struct CaptionPlayer: UIViewRepresentable {
    let pip: CaptionPiP
    func makeUIView(context: Context) -> UIView { pip.surface }
    func updateUIView(_ uiView: UIView, context: Context) {}
}

fileprivate final class CaptionSurface: UIView {
    let video = AVSampleBufferDisplayLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        video.videoGravity = .resizeAspect
        layer.addSublayer(video)
        isUserInteractionEnabled = false
    }

    required init?(coder: NSCoder) { return nil }

    override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        video.frame = bounds
        CATransaction.commit()
    }
}

private struct CaptionFrame: Equatable {
    let source: String
    let translation: String
    let status: String
    let paused: Bool
    let size: Int

    static func makePool() -> CVMutablePixelBuffer.Pool? {
        var attributes = CVPixelBufferCreationAttributes(
            pixelFormatType: CVPixelFormatType(rawValue: kCVPixelFormatType_32BGRA),
            size: CVImageSize(width: 720, height: 320), compatibility: [.cgBitmapContext, .ioSurfaceCoreAnimation]
        )
        attributes.backing = .ioSurface
        // A pool may be created successfully even when the first surface is
        // unavailable. Probe it once and fall back to ordinary bitmap memory.
        if let pool = try? CVMutablePixelBuffer.Pool(pixelBufferAttributes: attributes),
           let _ = try? pool.makeMutablePixelBuffer() {
            return pool
        }
        attributes.backing = .memory
        attributes.compatibility = [.cgBitmapContext]
        return try? CVMutablePixelBuffer.Pool(pixelBufferAttributes: attributes)
    }

    func render(pool: CVMutablePixelBuffer.Pool) -> CVReadOnlyPixelBuffer? {
        guard var buffer = try? pool.makeMutablePixelBuffer(.init(allocationThreshold: 5)) else { return nil }
        let drawn = buffer.accessUnsafeMutableRawPlaneBytes { planes -> Bool in
            guard let plane = planes.first, let data = plane.bytes.baseAddress,
                  let context = CGContext(
                      data: data, width: 720, height: 320, bitsPerComponent: 8,
                      bytesPerRow: plane.properties.bytesPerRow, space: CGColorSpaceCreateDeviceRGB(),
                      bitmapInfo: CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.premultipliedFirst.rawValue
                  ) else { return false }
            context.scaleBy(x: 2, y: 2)
            paint(context)
            return true
        }
        guard drawn else { return nil }
        return CVReadOnlyPixelBuffer(buffer)
    }

    private func paint(_ context: CGContext) {
        context.setFillColor(red: 0.07, green: 0.12, blue: 0.11, alpha: 1)
        context.fill(CGRect(x: 0, y: 0, width: 360, height: 160))
        let primary = translation.isEmpty ? source : translation
        let secondary = translation.isEmpty ? "" : source
        let points = CGFloat(min(32, max(16, size)))
        let font = UIFont.systemFont(ofSize: points, weight: .semibold)
        let small = UIFont.systemFont(ofSize: max(14, points * 0.74))
        let mint = UIColor(red: 0.64, green: 0.88, blue: 0.82, alpha: 1)
        let placeholder = status.isEmpty ? "等待字幕" : status
        let lines = wrap(primary.isEmpty ? placeholder : primary, font: font, color: primary.isEmpty ? mint : .white)
        let original = wrap(secondary, font: small, color: mint)
        let step = ceil(font.lineHeight) + 2
        let substep = ceil(small.lineHeight) + 2
        let gap: CGFloat = original.isEmpty ? 0 : 5
        let showState = !primary.isEmpty && !status.isEmpty
        let statusHeight: CGFloat = showState ? 22 : 0
        let budget: CGFloat = 140 - gap - statusHeight
        let reserve = original.isEmpty ? 0 : substep
        let mainCount = min(lines.count, Int((budget - reserve) / step))
        let subCount = min(2, original.count, Int((budget - CGFloat(mainCount) * step) / substep))
        let height = CGFloat(mainCount) * step + CGFloat(subCount) * substep + gap
        var y = 80 + (height + statusHeight) / 2
        func draw(_ lines: ArraySlice<CTLine>, _ font: UIFont, _ spacing: CGFloat) {
            for line in lines {
                let width = CGFloat(CTLineGetTypographicBounds(line, nil, nil, nil))
                context.textPosition = CGPoint(x: (360 - width) / 2, y: y - font.ascender)
                CTLineDraw(line, context)
                y -= spacing
            }
        }
        if showState {
            let label = UIFont.systemFont(ofSize: 14, weight: .medium)
            draw(wrap(status, font: label, color: mint).prefix(1), label, statusHeight)
        }
        draw(original.suffix(subCount), small, substep)
        y -= gap
        draw(lines.suffix(mainCount), font, step)
    }

    private func wrap(_ text: String, font: UIFont, color: UIColor) -> [CTLine] {
        guard !text.isEmpty else { return [] }
        let string = NSAttributedString(string: text, attributes: [.font: font, .foregroundColor: color])
        let typesetter = CTTypesetterCreateWithAttributedString(string)
        var lines = [CTLine]()
        var start = 0
        while start < string.length {
            let count = CTTypesetterSuggestLineBreak(typesetter, start, 332)
            guard count > 0 else { break }
            lines.append(CTTypesetterCreateLine(typesetter, CFRange(location: start, length: count)))
            start += count
        }
        return lines
    }
}
