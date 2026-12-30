import Foundation
import Testing
@testable import BoothCore

@MainActor
struct SessionTests {
    private func configured(_ socket: TestSocket) throws -> BoothModel {
        let root = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent()
        let model = BoothModel(open: { _ in socket }, sampleURL: root.appending(path: "testdata/replay/harvard_en_zh_s2s.jsonl"))
        var config = BoothConfig()
        config.apiKey = "test"
        try model.save(config)
        return model
    }

    private func translateOne(_ model: BoothModel, _ socket: TestSocket) async throws {
        model.start()
        model.capture.grant()
        #expect(model.paused && model.active && model.capture.paused)
        #expect(!model.started && socket.sent.isEmpty)
        model.togglePiP()
        model.pip.onPlay?(true)
        socket.reply([16, 0x96, 1])
        socket.reply([0x10, 0x8c, 5, 0x22, 3, 97, 98, 99, 0x30, 0xc8, 1])
        socket.reply([0x10, 0x8f, 5, 0x22, 3, 0xe7, 0x94, 0xb2, 0x28, 12, 0x30, 0xa4, 7])
        try await eventually { model.entries.last?.translation == "甲" }
        #expect(model.pip.translation == "甲")
        #expect(model.started && !model.paused)
    }

    @Test func cancelPermissionNeverConnects() throws {
        let initial = BoothModel()
        initial.start()
        #expect(initial.showSetup && !initial.busy)
        let socket = TestSocket()
        let model = try configured(socket)
        model.start()
        #expect(model.busy && !model.active)
        model.capture.cancel()
        #expect(!model.busy && !model.active && socket.sent.isEmpty)
    }

    @Test func deletingCredentialsPreservesPreferencesAndCaptions() async throws {
        let socket = TestSocket()
        let model = try configured(socket)
        var config = model.config
        config.singleKey = false
        config.appKey = "test-app"
        config.accessKey = "test-access"
        config.enZhTerms = "Booth"
        config.source = "ja"
        config.theme = "dark"
        try model.save(config)
        try await translateOne(model, socket)
        #expect(throws: ASTError.self) { try model.deleteCredentials() }
        #expect(model.config == config)
        model.togglePause()
        model.stop()

        let entries = model.entries
        try model.deleteCredentials()
        #expect(model.config == config.preferences)
        #expect(!model.config.ready)
        #expect(model.entries == entries)
        model.start()
        #expect(model.showSetup && !model.busy)
    }

    @Test func previewAndCancelKeepUnexportedHistory() async throws {
        let socket = TestSocket()
        let model = try configured(socket)
        try await translateOne(model, socket)
        model.pip.onPlay?(false)
        #expect(model.paused && model.capture.paused)
        model.stop()
        #expect(!model.pipActive && !model.active)
        let before = model.entries
        model.startPreview()
        try await eventually { model.entries.first?.source.hasPrefix("The") == true }
        model.togglePause()
        #expect(model.preview && model.paused)
        model.stop()
        #expect(model.entries == before)
        model.start()
        #expect(model.confirmReplacement && !model.busy)
        model.requestCapture()
        model.capture.cancel()
        #expect(model.entries == before)
    }

    @Test func onlyCompletedExportsPreventWarnings() async throws {
        let socket = TestSocket()
        let model = try configured(socket)
        try await translateOne(model, socket)
        model.interrupt()
        #expect(model.paused && model.capture.paused)
        model.stop()
        let cancelled = try model.export("txt")
        model.didExport(cancelled, completed: false)
        #expect(!FileManager.default.fileExists(atPath: cancelled.path))
        model.start()
        #expect(model.confirmReplacement)
        model.confirmReplacement = false
        let saved = try model.export("srt")
        let text = try String(contentsOf: saved, encoding: .utf8)
        #expect(text.contains("abc\n甲"))
        model.didExport(saved, completed: true)
        model.start()
        #expect(model.busy && !model.confirmReplacement)
        model.capture.cancel()
    }

    @Test func silentAudioAndSystemStop() async throws {
        let socket = TestSocket()
        let model = try configured(socket)
        try await translateOne(model, socket)
        for _ in 0..<38 { model.capture.play(Data(repeating: 0, count: 2560)) }
        #expect(model.status == "等待声音")
        model.capture.play(Data(repeating: 8, count: 2560))
        #expect(model.status == "翻译中")
        model.capture.cancel()
        #expect(model.busy)
        socket.reply([16, 0x98, 1])
        try await eventually { !model.active }
        #expect(!model.pipActive && !model.busy)
        #expect(model.entries.count == 1)
    }

    @Test func failedHandshakeNeverReplacesHistory() async throws {
        let first = TestSocket(), second = TestSocket()
        var sockets = [first, second]
        let model = BoothModel(open: { _ in sockets.removeFirst() })
        var config = BoothConfig()
        config.apiKey = "test"
        try model.save(config)
        try await translateOne(model, first)
        model.togglePause()
        model.stop()
        model.requestCapture()
        model.capture.grant()
        model.togglePause()
        second.reply([10, 3, 24, 0xc0, 0x57, 16, 0x99, 1])
        try await eventually { model.paused && model.message != nil }
        #expect(!model.started && model.entries.first?.translation == "甲")
        model.stop()
    }
}
