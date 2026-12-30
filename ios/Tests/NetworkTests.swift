import Foundation
import Testing
@testable import BoothCore

private func sampleConfig() -> BoothConfig {
    var config = BoothConfig()
    config.singleKey = true
    config.apiKey = " sample "
    config.resourceId = "test-resource"
    config.source = "en"
    config.target = "zh"
    config.mode = "s2s"
    config.enZhTerms = ""
    return config
}

private func hex(_ data: Data) -> String {
    data.map { String(format: "%02x", $0) }.joined()
}

struct NetworkTests {
    @Test func compatibleFrames() throws {
        // Same golden frames as crates/booth-core/src/frames.rs.
        let id = "golden-session-id"
        let meta = "0a133211676f6c64656e2d73657373696f6e2d696410"
        let user = "1a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e74"
        let source = "220377617638807d40104801"
        let target = "2a0e22086f67675f6f70757338c0bb01"
        let start = try ASTWire.start(id, sampleConfig())
        let task = ASTWire.task(id, Data([1, 2, 3, 4]))
        #expect(hex(start) == meta + "64" + user + "220c" + source + target + "320d0a037332731202656e1a027a68")
        #expect(hex(task) == meta + "c801" + user + "2212" + source + "720401020304" + target)
        #expect(hex(ASTWire.finish(id)) == meta + "66" + user)
    }

    @Test func handshake() throws {
        var config = sampleConfig()
        let single = try ASTWire.request(config)
        #expect(single.url?.absoluteString == "wss://openspeech.bytedance.com/api/v4/ast/v2/translate")
        #expect(single.value(forHTTPHeaderField: "X-Api-Key") == "sample")
        #expect(single.value(forHTTPHeaderField: "X-Api-Access-Key") == nil)
        #expect(single.value(forHTTPHeaderField: "X-Api-Resource-Id") == "test-resource")
        config.singleKey = false
        config.appKey = "app"
        config.accessKey = "access"
        let legacy = try ASTWire.request(config)
        #expect(legacy.value(forHTTPHeaderField: "X-Api-Key") == nil)
        #expect(legacy.value(forHTTPHeaderField: "X-Api-App-Key") == "app")
        #expect(legacy.value(forHTTPHeaderField: "X-Api-Access-Key") == "access")
        #expect(single.value(forHTTPHeaderField: "X-Api-Connect-Id") != legacy.value(forHTTPHeaderField: "X-Api-Connect-Id"))
        for bad in ["", "api\r\ninjected", "has spaces"] {
            config.accessKey = bad
            #expect(throws: ASTError.self) { try ASTWire.request(config) }
        }
    }

    @Test func glossaryOnlyForEnglishToChinese() throws {
        var config = sampleConfig()
        config.enZhTerms = " x \r\n\n y = z "
        let frame = try ASTWire.start("a", config)
        #expect(hex(frame).hasSuffix("a2060b4a017852060a017912017a"))
        for bad in ["x=", "=y", "x\nx=y", (0...1_000).map(String.init).joined(separator: "\n")] {
            config.enZhTerms = bad
            #expect(throws: ASTError.self) { try ASTWire.start("a", config) }
        }
        config.source = "ja"
        let japanese = try ASTWire.start("a", config)
        config.enZhTerms = ""
        #expect(try ASTWire.start("a", config) == japanese)
        config.target = "ja"
        #expect(throws: ASTError.self) { try ASTWire.start("a", config) }
    }

    @Test func downstreamFrames() throws {
        // Produced with protoc using the checked-in TranslateResponse schema.
        let source = Data([0x10, 0x8b, 5, 0x22, 3, 97, 98, 99, 0x30, 0xc8, 1])
        let target = Data([0x10, 0x8f, 5, 0x22, 3, 0xe7, 0x94, 0xb2, 0x28, 12, 0x30, 0xa4, 7])
        let audio = Data([0x10, 0xe0, 2, 0x1a, 4, 0x4f, 0x67, 0x67, 0x53])
        #expect(try ASTWire.decode(source) == .event(.source("abc", false, 0, 200)))
        #expect(try ASTWire.decode(target) == .event(.translation("甲", true, 12, 932)))
        #expect(try ASTWire.decode(audio) == .event(.speech(Data("OggS".utf8))))
        #expect(try ASTWire.decode(source + Data([0x38, 1, 0x40, 2])) == ASTWire.decode(source))
        #expect(try ASTWire.decode(Data([0x10, 0xde, 2])) == .event(.speechStart))
        #expect(try ASTWire.decode(Data([0x10, 0xdf, 2])) == .event(.speechEnd))
        #expect(try ASTWire.decode(Data([0x10, 0x8d, 5])) == .ignored)
    }

    @Test func badFramesAreRejected() {
        let invalid = [
            Data(), Data([0x10]), Data([0x10, 1, 0x22, 1, 0xff]), Data([0x10, 1, 0x0a, 2, 0]),
            Data([0x10, 0x96, 0x81, 0x80, 0x80, 0x10]), // wider than int32, low bits equal SessionStarted
            Data([0x10, 1, 0x1a]) + Data(repeating: 0xff, count: 10),
            Data(repeating: 0, count: ASTWire.maxFrameBytes + 1)
        ]
        for frame in invalid {
            #expect(throws: ASTError.self) { try ASTWire.decode(frame) }
        }
    }

    @Test @MainActor func retryPolicyAndErrors() throws {
        #expect(ASTClient.retryDelayMS(1) == 500)
        #expect(ASTClient.retryDelayMS(100) == 30_000)
        #expect(ASTTransport.classify(URLError(.timedOut), status: nil).retryable)
        #expect(ASTTransport.classify(URLError(.badServerResponse), status: 503).retryable)
        #expect(!ASTTransport.classify(URLError(.badServerResponse), status: 403).retryable)
        let rejected = Data([10, 12, 24, 0xc0, 0x57, 34, 7]) + Data("private".utf8) + Data([16, 0x99, 1])
        let issue = try #require(throws: ASTError.self) { try ASTWire.decode(rejected) }
        #expect(!issue.retryable)
        #expect(issue.message.contains("11200"))
        #expect(!issue.message.contains("private"))
    }

    @Test @MainActor func reconnectSkipsStaleAudioAndStopDrains() async throws {
        let first = TestSocket(), second = TestSocket()
        var sockets = [first, second]
        var events: [ASTEvent] = []
        let client = ASTClient(config: sampleConfig(), open: { _ in sockets.removeFirst() }) { events.append($0) }
        defer { client.cancel() }
        client.start()
        let pcm = Data(repeating: 1, count: ASTWire.packetBytes)
        client.send(pcm.prefix(1280))
        client.send(pcm.suffix(1280))
        first.reply([10, 3, 10, 1, 97, 16, 0x96, 1]) // SessionStarted("a")
        try await eventually { first.sent.count >= 2 }
        #expect(first.sent[1] == ASTWire.task("a", pcm))
        first.reply([10, 5, 24, 0x91, 0xcb, 0xba, 0x15, 16, 0x99, 1]) // SessionFailed(45000081)
        try await eventually { events.last == .reconnecting(1) }
        client.send(pcm)
        try await eventually { !second.sent.isEmpty }
        client.send(pcm)
        second.reply([10, 3, 10, 1, 98, 16, 0x96, 1]) // SessionStarted("b")
        try await eventually { events.last == .connected }
        let tail = Data([2, 3, 4, 5])
        client.send(tail)
        client.stop()
        try await eventually { second.sent.count >= 3 }
        #expect(Array(second.sent.dropFirst()) == [ASTWire.task("b", tail), ASTWire.finish("b")])
        second.reply([16, 0x98, 1])
        try await eventually { events.last == .finished }
        #expect(events == [.connected, .reconnecting(1), .connected, .finished])
    }

    @Test @MainActor func cancelSilencesLateResults() async throws {
        let socket = TestSocket()
        var events: [ASTEvent] = []
        let client = ASTClient(config: sampleConfig(), open: { _ in socket }) { events.append($0) }
        client.start()
        try await eventually { !socket.sent.isEmpty }
        socket.reply([16, 0x96, 1])
        client.cancel()
        await Task.yield()
        #expect(events.isEmpty)
    }

    @Test @MainActor func startupAudioIsBounded() async throws {
        let socket = TestSocket()
        let client = ASTClient(config: sampleConfig(), open: { _ in socket }) { _ in }
        defer { client.cancel() }
        client.start()
        for value in 0..<64 {
            client.send(Data(repeating: UInt8(value), count: ASTWire.packetBytes))
        }
        socket.reply([10, 3, 10, 1, 97, 16, 0x96, 1])
        try await eventually { socket.sent.count >= 63 }
        let firstKept = Data(repeating: 2, count: ASTWire.packetBytes)
        #expect(socket.sent[1] == ASTWire.task("a", firstKept))
        #expect(socket.sent.count == 63) // one StartSession, 62 × 80 ms
    }
}

@MainActor
final class TestSocket: ASTSocket {
    nonisolated let status: Int? = nil
    nonisolated private let replies = AsyncStream<Data>.makeStream()
    private(set) var sent: [Data] = []

    func reply(_ frame: [UInt8]) { replies.continuation.yield(Data(frame)) }
    func read() async throws -> Data {
        var iterator = replies.stream.makeAsyncIterator()
        guard let frame = await iterator.next() else { throw URLError(.networkConnectionLost) }
        return frame
    }
    func write(_ data: Data) async throws { sent.append(data) }
    func ping() async throws {}
    nonisolated func close() { replies.continuation.finish() }
}

@MainActor
func eventually(_ condition: () -> Bool) async throws {
    for _ in 0..<200 {
        if condition() { return }
        try await Task.sleep(nanoseconds: 10_000_000)
    }
    throw URLError(.timedOut)
}
