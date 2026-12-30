import Foundation

enum ASTEvent: Equatable, Sendable {
    case connected, reconnecting(Int)
    // Partial text is a delta; a final result replaces the entire sentence.
    case source(String, Bool, Int?, Int?)
    case translation(String, Bool, Int?, Int?)
    case speechStart, speech(Data), speechEnd
    case finished, failed(String)
}

/// Only locally generated descriptions reach the UI. A failed handshake or
/// server error can contain credentials, glossary entries or response headers.
struct ASTError: LocalizedError, Sendable {
    let message: String
    let retryable: Bool
    var errorDescription: String? { message }

    init(_ message: String, retryable: Bool = false) {
        self.message = message
        self.retryable = retryable
    }

    static let invalidResponse = ASTError("翻译服务返回了无效的消息")
    static let timeout = ASTError("连接超时，请检查网络后重试", retryable: true)

    static func rejection(_ status: Int) -> ASTError {
        let reason: String
        let retryable: Bool
        switch status {
        case 11301, 11303, 11305, 55000000...55099999:
            reason = "翻译服务暂时不可用"; retryable = true
        case 45000081:
            reason = "翻译服务等待音频超时"; retryable = true
        case 11200:
            reason = "没有访问权限，请检查 API 凭据和资源授权"; retryable = false
        case 11100, 11500, 45000001:
            reason = "请求参数无效，请检查语言和翻译模式"; retryable = false
        case 11302:
            reason = "翻译额度已用完，请检查服务配额"; retryable = false
        case 11104, 11105, 45000002:
            reason = "服务未检测到声音，请检查播放内容"; retryable = false
        default:
            reason = "翻译服务返回错误"; retryable = false
        }
        return ASTError("\(reason)（状态码 \(status)）", retryable: retryable)
    }
}

// Wire numbers are defined in protos/products/understanding/{ast,base} and
// protos/common/{rpcmeta,events}. Only the fields used by the AST client are
// encoded. NetworkTests checks alignment with the Rust and Android clients.
enum ASTWire {
    static let maxFrameBytes = 2 * 1024 * 1024
    static let packetBytes = 2_560 // 80 ms of mono 16 kHz s16le

    enum Response: Equatable {
        case started(String), event(ASTEvent), ignored
    }

    static func request(_ config: BoothConfig) throws -> URLRequest {
        func header(_ raw: String) throws -> String {
            let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !value.isEmpty else { throw ASTError("请填写完整的 API 凭据和资源 ID") }
            guard value.utf8.count <= 8_192, value.utf8.allSatisfy({ (33...126).contains($0) }) else {
                throw ASTError("API 凭据或资源 ID 格式无效")
            }
            return value
        }

        var request = URLRequest(url: URL(string: "wss://openspeech.bytedance.com/api/v4/ast/v2/translate")!)
        if config.singleKey {
            request.setValue(try header(config.apiKey), forHTTPHeaderField: "X-Api-Key")
        } else {
            request.setValue(try header(config.appKey), forHTTPHeaderField: "X-Api-App-Key")
            request.setValue(try header(config.accessKey), forHTTPHeaderField: "X-Api-Access-Key")
        }
        request.setValue(try header(config.resourceId), forHTTPHeaderField: "X-Api-Resource-Id")
        request.setValue(UUID().uuidString, forHTTPHeaderField: "X-Api-Connect-Id")
        return request
    }

    private static func corpus(_ text: String) throws -> Data {
        guard text.utf8.count <= 256 * 1024 else { throw ASTError("英译中术语内容过长") }
        var seen: Set<String> = []
        var corpus = Data()
        for (index, line) in text.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline).enumerated() {
            let item = line.trimmingCharacters(in: .whitespaces)
            if item.isEmpty { continue }
            guard seen.count < 1_000 else { throw ASTError("英译中术语最多支持 1000 条") }
            let pair = item.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
                .map { $0.trimmingCharacters(in: .whitespaces) }
            guard !pair.contains("") else { throw ASTError("第 \(index + 1) 行的原词或译文为空") }
            guard seen.insert(pair[0]).inserted else { throw ASTError("第 \(index + 1) 行的原词重复") }
            if pair.count == 1 {
                corpus.string(9, pair[0])
            } else {
                var entry = Data()
                entry.string(1, pair[0])
                entry.string(2, pair[1])
                corpus.bytes(10, entry)
            }
        }
        return corpus
    }

    static func start(_ id: String, _ config: BoothConfig) throws -> Data {
        guard BoothConfig.supports(config.source, config.target) else {
            throw ASTError("请选择两种不同的语言，其中一种须为中文或英语")
        }
        guard config.mode == "s2s" || config.mode == "s2t" else { throw ASTError("请选择翻译模式") }
        var parameters = Data()
        parameters.string(1, config.mode)
        parameters.string(2, config.source)
        parameters.string(3, config.target)
        if config.source == "en", config.target == "zh" {
            parameters.bytes(100, try corpus(config.enZhTerms))
        }
        var frame = frame(id, event: 100, audio: Data())
        frame.bytes(6, parameters)
        return frame
    }

    static func task(_ id: String, _ pcm: Data) -> Data { frame(id, event: 200, audio: pcm) }
    static func finish(_ id: String) -> Data { frame(id, event: 102, audio: nil) }

    private static func frame(_ id: String, event: Int, audio: Data?) -> Data {
        var meta = Data()
        meta.string(6, id)
        var request = Data()
        request.bytes(1, meta)
        request.integer(2, event)
        request.bytes(3, user)
        if let audio {
            var source = sourceFormat
            source.bytes(14, audio) // "wav" in the metadata; no RIFF header in the payload.
            request.bytes(4, source)
            request.bytes(5, targetFormat)
        }
        return request
    }

    private static let user: Data = {
        var user = Data()
        user.string(1, "booth_client")
        user.string(2, "booth_client")
        return user
    }()
    private static let sourceFormat: Data = {
        var audio = Data()
        audio.string(4, "wav")
        audio.integer(7, 16_000)
        audio.integer(8, 16)
        audio.integer(9, 1)
        return audio
    }()
    private static let targetFormat: Data = {
        var audio = Data()
        audio.string(4, "ogg_opus")
        audio.integer(7, 24_000)
        return audio
    }()

    static func decode(_ data: Data) throws -> Response {
        guard data.count <= maxFrameBytes else { throw ASTError.invalidResponse }
        var event = 0, status = 0
        var id = "", text = ""
        var speech = Data()
        var start: Int?, end: Int?
        var frame = Reader(data)
        while let key = try frame.key() {
            switch key {
            case (1, 2):
                var meta = Reader(try frame.bytes())
                while let field = try meta.key() {
                    switch field {
                    case (1, 2): id = try meta.string(max: 512)
                    case (3, 0): status = try meta.int32()
                    default: try meta.skip(field.type)
                    }
                }
            case (2, 0): event = try frame.int32()
            case (3, 2): speech = try frame.bytes()
            case (4, 2): text = try frame.string(max: 128 * 1024)
            case (5, 0): start = try frame.timestamp()
            case (6, 0): end = try frame.timestamp()
            default: try frame.skip(key.type)
            }
        }
        // proto3 usually omits a startTime of zero on the first sentence.
        if start == nil, end != nil { start = 0 }
        switch event {
        case 0: throw ASTError.invalidResponse
        case 51, 153: throw ASTError.rejection(status)
        case 150: return .started(id)
        case 151, 152: return .event(.finished)
        case 350: return .event(.speechStart)
        case 351, 359: return .event(.speechEnd)
        case 352: return .event(.speech(Data(speech)))
        case 651, 652: return .event(.source(text, event == 652, start, end))
        case 654, 655: return .event(.translation(text, event == 655, start, end))
        default: return .ignored // Usage, subtitle boundaries and future events.
        }
    }
}

// The writer accepts only known, nonnegative field numbers and metadata.
private extension Data {
    mutating func varint(_ value: Int) {
        var remaining = value
        while remaining >= 128 {
            append(UInt8(remaining & 127) | 128)
            remaining >>= 7
        }
        append(UInt8(remaining))
    }

    mutating func integer(_ field: Int, _ value: Int) {
        varint(field << 3)
        varint(value)
    }

    mutating func bytes(_ field: Int, _ payload: Data) {
        guard !payload.isEmpty else { return }
        varint((field << 3) | 2)
        varint(payload.count)
        append(payload)
    }

    mutating func string(_ field: Int, _ string: String) { bytes(field, Data(string.utf8)) }
}

private struct Reader {
    private var rest: Data
    // AST responses contain at most a few dozen fields including metadata.
    private var remainingFields = 128
    init(_ data: Data) { rest = data }

    private mutating func varint() throws -> UInt64 {
        var value: UInt64 = 0
        for shift in stride(from: 0, through: 63, by: 7) {
            guard let byte = rest.popFirst(), shift < 63 || byte <= 1 else { throw ASTError.invalidResponse }
            value |= UInt64(byte & 127) << shift
            if byte < 128 { return value }
        }
        throw ASTError.invalidResponse
    }

    mutating func key() throws -> (field: Int, type: Int)? {
        guard !rest.isEmpty else { return nil }
        guard remainingFields > 0 else { throw ASTError.invalidResponse }
        remainingFields -= 1
        let key = try varint()
        guard key >= 8, key <= UInt32.max else { throw ASTError.invalidResponse }
        return (Int(key >> 3), Int(key & 7))
    }

    mutating func int32() throws -> Int {
        guard let value = Int32(exactly: Int64(bitPattern: try varint())) else { throw ASTError.invalidResponse }
        return Int(value)
    }

    mutating func timestamp() throws -> Int? {
        let value = try int32()
        return value >= 0 ? value : nil
    }

    mutating func bytes() throws -> Data {
        let size = try varint()
        guard size <= rest.count else { throw ASTError.invalidResponse }
        defer { rest.removeFirst(Int(size)) }
        return rest.prefix(Int(size))
    }

    mutating func string(max: Int) throws -> String {
        let field = try bytes()
        guard field.count <= max, let value = String(data: field, encoding: .utf8) else {
            throw ASTError.invalidResponse
        }
        return value
    }

    mutating func skip(_ type: Int) throws {
        switch type {
        case 0: _ = try varint()
        case 2: _ = try bytes()
        case 1, 5:
            let size = type == 1 ? 8 : 4
            guard size <= rest.count else { throw ASTError.invalidResponse }
            rest.removeFirst(size)
        default: throw ASTError.invalidResponse
        }
    }
}
