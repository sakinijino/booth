import Foundation
import Testing
@testable import BoothCore

struct CaptionTests {
    @Test func previewReplaysRealSubtitleEvents() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
        let samples = try PreviewSample.load(from: root.appendingPathComponent("testdata/replay/harvard_en_zh_s2s.jsonl"))
        #expect(samples.first?.event == .source("The", false, nil, nil))
        #expect(samples.last?.t_ms == 33_204)
        var captions = Captions()
        for sample in samples {
            switch sample.event {
            case let .source(text, final, start, end):
                captions.append(source: true, text: text, final: final, start: start, end: end)
            case let .translation(text, final, start, end):
                captions.append(source: false, text: text, final: final, start: start, end: end)
            default: Issue.record("Only subtitle events should reach the preview")
            }
        }
        #expect(captions.entries.count == 10)
        #expect(captions.entries.allSatisfy { $0.sourceFinal && $0.translationFinal })
        #expect(captions.entries.first?.source == "The birch canoe slid on the smooth planks.")
        #expect(captions.entries.first?.translation == "桦木独木舟在光滑的木板上滑动。")
        #expect(captions.entries.first?.startMs == 432)
        #expect(captions.entries.last?.endMs == 32_132)
    }

    @Test func recognitionCanRunAheadOfTranslation() throws {
        var captions = Captions()
        captions.append(source: true, text: "go", final: false, start: nil, end: nil)
        captions.append(source: true, text: " now", final: false, start: nil, end: nil)
        #expect(captions.latestPair?.source == "go now")
        captions.append(source: true, text: " Go now! ", final: true, start: 40, end: 800)
        captions.append(source: true, text: "Next.", final: true, start: 900, end: 1_400)
        captions.append(source: false, text: "走", final: false, start: nil, end: nil)
        #expect(captions.latestPair?.source == "Go now!")
        captions.append(source: false, text: " 快走！\n", final: true, start: nil, end: nil)
        captions.append(source: false, text: "下一句。", final: true, start: nil, end: nil)
        try #require(captions.entries.count == 2)
        #expect(captions.entries[0].translation == "快走！")
        #expect(captions.entries[0].endMs == 800)
        #expect(captions.entries[1].translation == "下一句。")
        #expect(captions.latestPair == captions.entries[1])
    }

    @Test func reconnectSeparatesUnfinishedPairsAndOffsetsLocalTimestamps() throws {
        var captions = Captions()
        captions.append(source: true, text: "One", final: true, start: 0, end: 800)
        captions.append(source: false, text: "一", final: true, start: nil, end: nil)
        captions.append(source: true, text: "Two", final: true, start: 850, end: 1_200)
        captions.append(source: false, text: "未完", final: false, start: nil, end: nil)
        captions.seal(at: 2_000)
        captions.append(source: false, text: "三", final: true, start: 50, end: 300)
        captions.append(source: true, text: "Three", final: true, start: nil, end: nil)
        captions.seal(at: 2_150) // A late server timestamp is ahead of the local clock.
        captions.append(source: true, text: "Four", final: true, start: 0, end: 170)
        try #require(captions.entries.count == 4)
        #expect(captions.entries.map(\.interrupted) == [false, true, false, false])
        #expect(captions.entries[1].translation == "未完")
        #expect(captions.entries[2].source == "Three")
        #expect(captions.entries[2].translation == "三")
        #expect(captions.entries[2].startMs == 2_050)
        #expect(captions.entries[3].startMs == 2_300)
        #expect(captions.entries[3].endMs == 2_470)
    }

    @Test func exportIncludesOnlyFinalTextAndSRTRequiresTiming() throws {
        var captions = Captions()
        captions.append(source: true, text: "Untimed", final: true, start: 20, end: 10)
        captions.append(source: false, text: "无时间", final: true, start: nil, end: nil)
        captions.append(source: true, text: "Hello", final: true, start: 3_601_002, end: 3_602_345)
        captions.append(source: false, text: "你好", final: true, start: nil, end: nil)
        let full = try captions.export("txt", bilingual: true)
        #expect(full.complete)
        #expect(String(decoding: full.data, as: UTF8.self) == "Untimed\n无时间\n\nHello\n你好\n")
        captions.append(source: false, text: "待定", final: false, start: nil, end: nil)
        let text = try captions.export("txt", bilingual: false)
        #expect(!text.complete)
        #expect(String(decoding: text.data, as: UTF8.self) == "无时间\n\n你好\n")
        let srt = try captions.export("srt", bilingual: true)
        #expect(!srt.complete)
        #expect(String(decoding: srt.data, as: UTF8.self) == "1\n01:00:01,002 --> 01:00:02,345\nHello\n你好\n")
        let json = try captions.export("json", bilingual: false)
        let object = try JSONSerialization.jsonObject(with: json.data)
        let rows = try #require(object as? [[String: Any]])
        try #require(rows.count == 2)
        #expect(rows[0].keys.sorted() == ["translation"])
        #expect(rows[1]["source"] == nil)
        #expect(rows[1]["translation"] as? String == "你好")
        #expect(rows[1]["start_ms"] as? Int == 3_601_002)
        #expect(rows[1]["end_ms"] as? Int == 3_602_345)
    }

    @Test func exportRejectsEmptyAndUnsupportedOutputs() {
        var captions = Captions()
        captions.append(source: true, text: "draft", final: false, start: nil, end: nil)
        for format in ["txt", "json", "srt"] {
            #expect(throws: ASTError.self) { try captions.export(format, bilingual: true) }
        }
        captions.append(source: true, text: "final", final: true, start: nil, end: nil)
        #expect(throws: ASTError.self) { try captions.export("srt", bilingual: true) }
        #expect(throws: ASTError.self) { try captions.export("txt", bilingual: false) }
        #expect(throws: ASTError.self) { try captions.export("invalid", bilingual: true) }
    }
}

struct ConfigTests {
    @Test func readinessDependsOnSelectedCredentialType() {
        var config = BoothConfig()
        #expect(!config.ready)
        config.apiKey = "sample"
        #expect(config.ready)
        config.singleKey = false
        config.appKey = "app"
        config.accessKey = " \t\n"
        #expect(!config.ready)
        config.accessKey = "access"
        #expect(config.ready)
        config.resourceId = " "
        #expect(!config.ready)
    }

    @Test func preferencesKeepAppearanceAndExcludeSensitiveValues() throws {
        var config = BoothConfig()
        config.apiKey = "test-single-secret"
        config.appKey = "test-app-secret"
        config.accessKey = "test-access-secret"
        config.enZhTerms = "test-private-term=专有词"
        config.theme = "dark"
        config.volume = 36
        let data = try JSONEncoder().encode(config.preferences)
        let stored = try JSONDecoder().decode(BoothConfig.self, from: data)
        #expect(stored.apiKey.isEmpty && stored.appKey.isEmpty && stored.accessKey.isEmpty)
        #expect(stored.enZhTerms.isEmpty)
        #expect(stored.theme == "dark")
        #expect(stored.volume == 36)
        #expect(config.ready)
    }

    @Test func languageAndModeChangesRequireNewStream() {
        #expect(BoothConfig.supports("en", "zh"))
        #expect(BoothConfig.supports("ja", "zh"))
        #expect(!BoothConfig.supports("ja", "fr"))
        #expect(!BoothConfig.supports("en", "en"))
        #expect(!BoothConfig.supports("unknown", "zh"))
        let original = BoothConfig()
        var current = original
        current.captionSize += 2
        current.volume = 0
        current.showSource.toggle()
        #expect(!current.changesStream(from: original))
        current.source = "ja"
        #expect(current.changesStream(from: original))
        current = original
        current.mode = "s2t"
        #expect(current.changesStream(from: original))
    }
}
