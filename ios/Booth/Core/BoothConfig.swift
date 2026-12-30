import Foundation

struct BoothConfig: Codable, Equatable, Sendable {
    static let languages: [(code: String, name: String)] = [
        ("en", "英语"), ("zh", "中文"), ("ja", "日语"), ("de", "德语"),
        ("fr", "法语"), ("es", "西班牙语"), ("pt", "葡萄牙语"), ("id", "印尼语")
    ]

    var apiKey = ""
    var appKey = ""
    var accessKey = ""
    var singleKey = true
    var resourceId = "volc.service_type.10053"
    var source = "en"
    var target = "zh"
    var mode = "s2s"
    var volume = 100
    var showSource = true
    var autoScroll = true
    var captionSize = 22
    var theme = "system"
    var enZhTerms = ""

    var ready: Bool {
        func present(_ value: String) -> Bool { !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        return present(resourceId) && (singleKey ? present(apiKey) : present(appKey) && present(accessKey))
    }

    static func supports(_ a: String, _ b: String) -> Bool {
        a != b && [a, b].contains(where: { $0 == "en" || $0 == "zh" })
            && [a, b].allSatisfy { code in languages.contains { $0.code == code } }
    }

    func changesStream(from old: Self) -> Bool {
        source != old.source || target != old.target || mode != old.mode
    }

    // Preferences can be stored in the app directory. Secrets and vocabulary stay in Keychain.
    var preferences: Self {
        var copy = self
        copy.apiKey = ""
        copy.appKey = ""
        copy.accessKey = ""
        copy.enZhTerms = ""
        return copy
    }
}
