import AVFAudio
import Combine
import SwiftUI

enum PlaybackSession {
    static func activate() async throws {
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playback, mode: .default, options: [.mixWithOthers])
        guard try await session.activate(options: []) else { throw ASTError("无法开启音频播放") }
    }

    static func deactivate() async {
        _ = try? await AVAudioSession.sharedInstance().deactivate(options: [.notifyOthersOnDeactivation])
    }
}

@main
struct BoothApp: App {
    @StateObject private var model = BoothModel()

    var body: some Scene {
        WindowGroup {
            BoothView(model: model)
                .preferredColorScheme(model.config.theme == "dark" ? .dark : model.config.theme == "light" ? .light : nil)
                .alert("开始新的翻译？", isPresented: $model.confirmReplacement) {
                    Button("取消", role: .cancel) {}
                    Button("继续", role: .destructive) { model.requestCapture() }
                } message: {
                    Text("连接成功后会替换未导出的字幕。需要保留时，请先导出。")
                }
                .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.didBecomeInactiveNotification)
                    .receive(on: RunLoop.main)) { notification in
                    let context = notification.userInfo?[AVAudioSession.deactivationContextKey] as? AVAudioSession.DeactivationContext
                    if context?.source == .app { return }
                    model.interrupt()
                }
        }
    }
}
