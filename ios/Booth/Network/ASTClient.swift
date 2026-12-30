import Foundation

/// A logical translation, potentially spanning several AST sessions.
/// The actor serializes state changes. URLSession performs the network I/O.
@MainActor
final class ASTClient {
    private enum Phase { case idle, connecting, live, waiting, finishing, closed }
    private static let maxPCMBytes = (5_000 / 80) * ASTWire.packetBytes

    private let config: BoothConfig
    private let onEvent: @MainActor (ASTEvent) -> Void
    private let open: (URLRequest) -> ASTSocket

    private var phase: Phase = .idle
    private var socket: ASTSocket?
    private var sessionID = ""
    private var attempts = 0
    private var liveSince = ContinuousClock.now
    private var pending = Data()
    private var reader: Task<Void, Never>?
    private var writer: Task<Void, Never>?
    private var heartbeat: Task<Void, Never>?
    private var deadline: Task<Void, Never>?

    init(config: BoothConfig, open: @escaping (URLRequest) -> ASTSocket = ASTTransport.open,
         onEvent: @escaping @MainActor (ASTEvent) -> Void) {
        self.config = config
        self.open = open
        self.onEvent = onEvent
    }

    deinit {
        reader?.cancel()
        writer?.cancel()
        heartbeat?.cancel()
        deadline?.cancel()
        socket?.close()
    }

    static func validate(_ config: BoothConfig) throws {
        _ = try ASTWire.request(config)
        _ = try ASTWire.start("validation", config)
    }

    /// Use the same handshake but close immediately on the first result,
    /// without opening an audio device or waiting through network retries.
    static func check(_ config: BoothConfig) async throws {
        try Task.checkCancellation()
        let (events, pipe) = AsyncStream<ASTEvent>.makeStream()
        let probe = ASTClient(config: config) { pipe.yield($0) }
        defer { probe.cancel(); pipe.finish() }
        probe.start()
        for await event in events {
            try Task.checkCancellation()
            switch event {
            case .connected: return
            case .failed(let reason): throw ASTError(reason)
            default: throw ASTError("无法连接翻译服务，请检查网络后重试")
            }
        }
        throw CancellationError()
    }

    func start() {
        guard phase == .idle else { return }
        connect()
    }

    func send(_ pcm: Data) {
        let opening = phase == .connecting && attempts == 0
        guard (phase == .live || opening), !pcm.isEmpty else { return }
        if opening {
            // Preserve the first words on startup, but never replay an outage.
            pending.append(pcm.suffix(Self.maxPCMBytes))
            let overflow = pending.count - Self.maxPCMBytes
            if overflow > 0 { pending.removeFirst(overflow) }
        } else {
            guard pcm.count <= Self.maxPCMBytes - pending.count else {
                disconnect(ASTError.timeout)
                return
            }
            pending.append(pcm)
            flush()
        }
    }

    /// Drain buffered audio and give the translator time for its last sentence.
    func stop() {
        guard phase != .closed && phase != .finishing else { return }
        guard phase == .live else { complete(.finished); return }
        phase = .finishing
        heartbeat?.cancel()
        setTimeout(seconds: 5)
        flush()
    }

    /// Pause or discard a session immediately, without any more callbacks.
    func cancel() {
        phase = .closed
        releaseSocket()
    }

    private func connect() {
        phase = .connecting
        sessionID = UUID().uuidString
        do {
            let request = try ASTWire.request(config)
            let start = try ASTWire.start(sessionID, config)
            let ws = open(request)
            socket = ws
            setTimeout(seconds: 10)
            reader = Task { [weak self] in
                guard !Task.isCancelled, self?.socket === ws else { return }
                do {
                    try await ws.write(start)
                    while !Task.isCancelled {
                        let frame = try await ws.read()
                        guard let self, self.socket === ws else { return }
                        try self.receive(ASTWire.decode(frame))
                    }
                } catch {
                    if self?.socket === ws { self?.disconnect(error) }
                }
            }
        } catch { disconnect(error) }
    }

    private func receive(_ response: ASTWire.Response) throws {
        if phase == .connecting {
            guard case .started(let id) = response, let ws = socket else { throw ASTError.invalidResponse }
            if !id.isEmpty { sessionID = id }
            deadline?.cancel()
            liveSince = .now
            phase = .live
            heartbeat = Task { [weak self] in
                do {
                    while !Task.isCancelled {
                        try await Task.sleep(nanoseconds: 20_000_000_000)
                        guard self?.socket === ws, self?.phase == .live else { return }
                        self?.setTimeout(seconds: 10)
                        try await ws.ping()
                        guard self?.socket === ws, self?.phase == .live else { return }
                        self?.deadline?.cancel()
                    }
                } catch {
                    if !Task.isCancelled, self?.socket === ws { self?.disconnect(error) }
                }
            }
            onEvent(.connected)
            flush()
        } else if case .event(let event) = response {
            if event == .finished { complete(.finished) }
            else { onEvent(event) }
        }
    }

    private func nextWrite() -> Data? {
        if pending.count >= ASTWire.packetBytes || (phase == .finishing && !pending.isEmpty) {
            let size = min(pending.count, ASTWire.packetBytes)
            defer { pending.removeFirst(size) }
            return ASTWire.task(sessionID, pending.prefix(size))
        }
        return nil
    }

    /// At most one outstanding send. FinishSession must follow the last PCM
    /// frame even when stop() is called during a suspended send.
    private func flush() {
        guard let ws = socket, writer == nil,
              pending.count >= ASTWire.packetBytes || phase == .finishing else { return }
        writer = Task { [weak self] in
            do {
                while self?.socket === ws, let frame = self?.nextWrite() {
                    try await ws.write(frame)
                }
                guard self?.socket === ws else { return }
                if self?.phase == .finishing, let id = self?.sessionID {
                    try await ws.write(ASTWire.finish(id))
                }
                if self?.socket === ws { self?.writer = nil }
            } catch {
                if self?.socket === ws { self?.disconnect(error) }
            }
        }
    }

    private func setTimeout(seconds: UInt64) {
        deadline?.cancel()
        deadline = Task { [weak self] in
            try? await Task.sleep(nanoseconds: seconds * 1_000_000_000)
            if !Task.isCancelled { self?.disconnect(ASTError.timeout) }
        }
    }

    static func retryDelayMS(_ attempt: Int) -> UInt64 {
        min(30_000, 500 << (min(max(1, attempt), 7) - 1))
    }

    private func disconnect(_ error: Error) {
        if phase == .finishing { complete(.finished); return }
        let problem = ASTTransport.classify(error, status: socket?.status)
        guard problem.retryable else { complete(.failed(problem.message)); return }
        if phase == .live, liveSince.duration(to: .now) >= .seconds(20) { attempts = 0 }
        phase = .waiting
        releaseSocket()
        attempts += 1
        let delay = Self.retryDelayMS(attempts)
        deadline = Task { [weak self] in
            try? await Task.sleep(nanoseconds: delay * 1_000_000)
            if !Task.isCancelled, self?.phase == .waiting { self?.connect() }
        }
        onEvent(.reconnecting(attempts))
    }

    private func complete(_ event: ASTEvent) {
        guard phase != .closed else { return }
        cancel()
        onEvent(event)
    }

    private func releaseSocket() {
        deadline?.cancel()
        reader?.cancel()
        writer?.cancel()
        heartbeat?.cancel()
        writer = nil
        socket?.close()
        socket = nil
        pending = Data()
    }
}

protocol ASTSocket: AnyObject, Sendable {
    var status: Int? { get }
    func read() async throws -> Data
    func write(_ data: Data) async throws
    func ping() async throws
    func close()
}

private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? { nil }
}

enum ASTTransport {
    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        return URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
    }()

    static func open(_ request: URLRequest) -> ASTSocket {
        let socket = session.webSocketTask(with: request)
        socket.maximumMessageSize = ASTWire.maxFrameBytes
        socket.resume()
        return socket
    }

    static func classify(_ error: Error, status: Int?) -> ASTError {
        if let issue = error as? ASTError { return issue }
        if let status, (300..<500).contains(status), ![408, 425, 429].contains(status) {
            return ASTError("连接被拒绝（HTTP \(status)），请检查 API 凭据和资源 ID")
        }
        if let urlError = error as? URLError {
            switch urlError.code {
            case .serverCertificateHasBadDate, .serverCertificateNotYetValid, .serverCertificateUntrusted,
                 .serverCertificateHasUnknownRoot, .clientCertificateRejected, .clientCertificateRequired:
                return ASTError("无法验证安全连接，请检查网络和系统时间")
            case .dataLengthExceedsMaximum: return .invalidResponse
            default: break
            }
        }
        return ASTError("连接中断，请检查网络", retryable: true)
    }
}

extension URLSessionWebSocketTask: ASTSocket {
    var status: Int? { (response as? HTTPURLResponse)?.statusCode }
    func read() async throws -> Data {
        guard case .data(let data) = try await receive() else { throw ASTError.invalidResponse }
        return data
    }
    func write(_ data: Data) async throws { try await send(.data(data)) }
    func ping() async throws {
        try await withCheckedThrowingContinuation { (reply: CheckedContinuation<Void, Error>) in
            sendPing { error in
                if let error { reply.resume(throwing: error) }
                else { reply.resume() }
            }
        }
    }
    func close() { cancel(with: .goingAway, reason: nil) }
}
