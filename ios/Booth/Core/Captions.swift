import Foundation

struct CaptionEntry: Identifiable, Sendable, Equatable {
    let id: Int
    var source = ""
    var translation = ""
    var startMs: Int?
    var endMs: Int?
    var sourceFinal = false
    var translationFinal = false
    var interrupted = false
}

struct Captions {
    private(set) var entries: [CaptionEntry] = []
    private var original = 0
    private var translated = 0
    private var streamStart = 0
    private var offset = 0
    private var lastEnd = 0
    private(set) var revision = 0

    // Original recognition may run ahead of the translated sentences.
    // Once a stream ends, its unfinished pairs cannot receive data from a new one.
    mutating func seal(at elapsedMs: Int) {
        for i in min(original, translated)..<entries.count { entries[i].interrupted = true }
        original = entries.count
        translated = entries.count
        streamStart = entries.count
        offset = max(elapsedMs, lastEnd)
    }

    mutating func append(source: Bool, text: String, final: Bool, start: Int?, end: Int?) {
        let index = source ? original : translated
        if entries.count == index { entries.append(CaptionEntry(id: index)) }
        var entry = entries[index]
        let content = final ? text.trimmingCharacters(in: .whitespacesAndNewlines) : text
        if source {
            entry.source = final ? content : entry.source + content
            entry.sourceFinal = final
            if final { original += 1 }
        } else {
            entry.translation = final ? content : entry.translation + content
            entry.translationFinal = final
            if final { translated += 1 }
        }
        if final, let start, let end, end > max(0, start), end <= Int.max - offset {
            entry.startMs = offset + max(0, start)
            entry.endMs = offset + end
            lastEnd = max(lastEnd, offset + end)
        }
        entries[index] = entry
        revision += 1
    }

    var latestPair: CaptionEntry? {
        let current = entries[streamStart...]
        return current.last(where: { !$0.translation.isEmpty }) ?? entries.last
    }

    static func clock(_ ms: Int, srt: Bool = false) -> String {
        let s = max(ms, 0) / 1000
        let minutes = String(format: "%02d:%02d", s / 60 % 60, s % 60)
        let prefix = srt || s >= 3600 ? String(format: "%02d:", s / 3600) : ""
        return prefix + minutes + (srt ? String(format: ",%03d", ms % 1000) : "")
    }

    struct Export {
        let data: Data
        let complete: Bool
    }

    func export(_ format: String, bilingual: Bool) throws -> Export {
        struct Row: Encodable {
            let start_ms: Int?
            let end_ms: Int?
            let source: String?
            let translation: String?
        }
        guard ["txt", "srt", "json"].contains(format) else { throw ASTError("不支持的文件格式") }
        var complete = true
        let rows: [Row] = entries.compactMap { item in
            let source = bilingual && item.sourceFinal && !item.source.isEmpty ? item.source : nil
            let target = item.translationFinal && !item.translation.isEmpty ? item.translation : nil
            if source == nil && !item.source.isEmpty || target == nil && !item.translation.isEmpty { complete = false }
            if format == "srt" && (item.startMs == nil || item.endMs == nil) { complete = false; return nil }
            if source == nil && target == nil { return nil }
            return Row(start_ms: item.startMs, end_ms: item.endMs, source: source, translation: target)
        }
        guard !rows.isEmpty else { throw ASTError("还没有可以导出的完整字幕") }
        if format == "json" {
            let encoder = JSONEncoder()
            encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
            return Export(data: try encoder.encode(rows), complete: complete)
        }
        let lines = rows.enumerated().map { index, row in
            let line = [row.source, row.translation].compactMap { $0 }.joined(separator: "\n")
            guard format == "srt", let start = row.start_ms, let end = row.end_ms else { return line }
            return "\(index + 1)\n\(Self.clock(start, srt: true)) --> \(Self.clock(end, srt: true))\n\(line)"
        }
        return Export(data: Data((lines.joined(separator: "\n\n") + "\n").utf8), complete: complete)
    }
}

struct PreviewSample: Decodable {
    let name: String
    let t_ms: Int
    let text: String
    let start_ms: Int?
    let end_ms: Int?

    static func load(from url: URL) throws -> [Self] {
        let decoder = JSONDecoder()
        let lines = try String(contentsOf: url, encoding: .utf8)
        let valid = ["SourceSubtitleResponse", "SourceSubtitleEnd", "TranslationSubtitleResponse", "TranslationSubtitleEnd"]
        let samples: [Self] = lines.split(separator: "\n").compactMap { line in
            guard let sample = try? decoder.decode(Self.self, from: Data(line.utf8)),
                  valid.contains(sample.name) else { return nil }
            return sample
        }
        guard !samples.isEmpty else { throw ASTError("无法读取字幕样本") }
        return samples
    }

    var event: ASTEvent {
        name.hasPrefix("Source") ? .source(text, name.hasSuffix("End"), start_ms, end_ms)
            : .translation(text, name.hasSuffix("End"), start_ms, end_ms)
    }
}
