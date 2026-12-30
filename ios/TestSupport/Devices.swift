import Foundation

// Only the Mac test package includes this file. The app target uses the
// iPhone's permissions, system player and Keychain.
@MainActor
final class SystemCapture {
    private var startHandler: (() -> Void)?
    private var endHandler: ((String?) -> Void)?
    private var frameHandler: ((Data) -> Void)?
    private(set) var paused = false

    func start(onStart: @escaping @MainActor () -> Void,
               onPCM: @escaping @MainActor (Data) -> Void,
               onEnd: @escaping @MainActor (String?) -> Void) {
        startHandler = onStart
        endHandler = onEnd
        frameHandler = onPCM
    }

    func setPaused(_ paused: Bool) { self.paused = paused }
    func grant() { startHandler?() }
    func cancel() { endHandler?(nil) }
    func play(_ data: Data) { if !paused { frameHandler?(data) } }
    func stop() {
        startHandler = nil
        endHandler = nil
        frameHandler = nil
    }
}

@MainActor
final class CaptionPiP {
    let supported = true
    var onActive: ((Bool) -> Void)?
    var onPlay: ((Bool) -> Void)?
    var onError: ((String) -> Void)?
    private(set) var translation = ""

    func update(source: String, translation: String, status: String, paused: Bool, size: Int) {
        self.translation = translation
    }
    func toggle() { onActive?(true) }
    func stop() { onActive?(false) }
}

enum SettingsStore {
    static func load() throws -> BoothConfig { BoothConfig() }
    static func save(_ config: BoothConfig) throws {}
    static func savePreferences(_ config: BoothConfig) throws {}
    static func deleteCredentials() throws {}
}

enum PlaybackSession {
    static func activate() async throws {}
    static func deactivate() async {}
}
