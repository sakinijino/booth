import SwiftUI

struct ServiceSettingsView: View {
    @ObservedObject var model: BoothModel
    @Environment(\.dismiss) private var dismiss
    @FocusState private var focus: Field?
    @State private var draft: BoothConfig
    @State private var testTask: Task<Void, Never>?
    @State private var failure: String?
    @State private var verified = false

    private enum Field { case api, app, access, resource, terms }

    init(model: BoothModel) {
        self.model = model
        // The form holds replacements only. Never put a saved secret in a text field.
        var form = model.config
        form.apiKey = ""
        form.appKey = ""
        form.accessKey = ""
        _draft = State(initialValue: form)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("鉴权方式", selection: $draft.singleKey) {
                        Text("API Key").tag(true)
                        Text("App Key + Access Key").tag(false)
                    }
                    .pickerStyle(.segmented)
                    if draft.singleKey {
                        secret("API Key", field: .api, key: \.apiKey)
                    } else {
                        secret("App Key", field: .app, key: \.appKey)
                        secret("Access Key", field: .access, key: \.accessKey)
                    }
                    DisclosureGroup("资源 ID") {
                        TextField("Resource ID", text: $draft.resourceId)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .keyboardType(.asciiCapable)
                            .focused($focus, equals: .resource)
                    }
                } header: {
                    Text("火山引擎 · 语音同传 2.0")
                } footer: {
                    Text("凭据保存在这台设备的钥匙串中。粘贴时请只填写对应的值，避免带上字段名。")
                }
                .listRowBackground(Ink.surface)

                Section {
                    DisclosureGroup("英译中术语") {
                        TextField("Booth\nstreaming = 流式传输", text: $draft.enZhTerms, axis: .vertical)
                            .lineLimit(3...8)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .accessibilityLabel("英译中术语")
                            .focused($focus, equals: .terms)
                        Text("每行填写一个热词或「原词 = 译文」，最多 1000 条。英译中时，测试连接和实时翻译都会将术语发送至火山引擎。")
                            .font(.footnote)
                            .foregroundStyle(Ink.secondary)
                    }
                } footer: {
                    Text("测试连接不会采集声音。实时翻译会将播放音频发送至火山引擎，可能产生服务费用。")
                }
                .listRowBackground(Ink.surface)
            }
            .disabled(testTask != nil)
            .scrollDismissesKeyboard(.interactively)
            .scrollContentBackground(.hidden)
            .background(Ink.base)
            .safeAreaInset(edge: .bottom) { actions }
            .navigationTitle("翻译服务设置")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("取消") { dismiss() }
                }
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("完成") { focus = nil }
                }
            }
            .onChange(of: draft) {
                failure = nil
                verified = false
            }
            .onDisappear { testTask?.cancel() }
        }
        .tint(Ink.teal)
    }

    private func secret(_ name: String, field: Field, key: WritableKeyPath<BoothConfig, String>) -> some View {
        let saved = !model.config[keyPath: key].isEmpty
        return VStack(alignment: .leading, spacing: 5) {
            Text(name).font(.footnote.weight(.medium)).foregroundStyle(Ink.secondary)
            SecureField(saved ? "已保存，留空保持不变" : "输入 \(name)", text: $draft[dynamicMember: key])
                .accessibilityLabel(name)
                .privacySensitive()
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.asciiCapable)
                .focused($focus, equals: field)
        }
        .padding(.vertical, 3)
    }

    private var actions: some View {
        VStack(spacing: 12) {
            if let failure {
                Label(failure, systemImage: "exclamationmark.circle")
                    .font(.subheadline)
                    .foregroundStyle(Ink.danger)
            } else if verified {
                Label("连接成功，可保存设置", systemImage: "checkmark.circle")
                    .font(.subheadline)
                    .foregroundStyle(Ink.teal)
            }
            HStack(spacing: 10) {
                Button(testTask == nil ? "测试连接" : "正在连接…") { submit(test: true) }
                    .buttonStyle(BoothButtonStyle(kind: .secondary, height: 48))
                Button("保存设置") { submit(test: false) }
                    .buttonStyle(BoothButtonStyle(height: 48))
            }
            .disabled(testTask != nil)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .background(Ink.base)
    }

    private func submit(test: Bool) {
        focus = nil
        failure = nil
        verified = false
        var next = model.config
        next.singleKey = draft.singleKey
        next.resourceId = draft.resourceId.trimmingCharacters(in: .whitespacesAndNewlines)
        next.enZhTerms = draft.enZhTerms
        let keys: [WritableKeyPath<BoothConfig, String>] = next.singleKey ? [\.apiKey] : [\.appKey, \.accessKey]
        for key in keys where !draft[keyPath: key].isEmpty {
            next[keyPath: key] = draft[keyPath: key].trimmingCharacters(in: .whitespacesAndNewlines)
        }
        guard next.ready else {
            failure = "请填写完整的凭据和资源 ID"
            return
        }
        if test {
            testTask = Task {
                defer { testTask = nil }
                do {
                    try await model.test(next)
                    verified = !Task.isCancelled
                } catch {
                    if !Task.isCancelled { failure = error.localizedDescription }
                }
            }
        } else {
            do {
                try model.save(next)
                dismiss()
            } catch {
                failure = error.localizedDescription
            }
        }
    }
}

struct BoothAbout: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 18) {
                    Image("BoothMark").resizable().scaledToFit()
                        .frame(width: 78, height: 78)
                        .clipShape(RoundedRectangle(cornerRadius: 19, style: .continuous))
                        .accessibilityHidden(true)
                    VStack(spacing: 4) {
                        Text("Booth").font(.system(size: 34, weight: .bold, design: .serif))
                        if let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String {
                            Text("iOS · \(version)").font(.subheadline).foregroundStyle(Ink.secondary)
                        }
                    }
                    VStack(alignment: .leading, spacing: 20) {
                        tip("key", "配置服务", "在设置中填入火山引擎凭据。想先看效果，可以直接选择「字幕预览」。")
                        tip("waveform", "开始翻译", "按系统提示允许屏幕共享。选好语言和模式后，开始翻译并切换到播放器。部分受保护的内容无法采集。")
                        tip("pip.enter", "画中画字幕", "在支持的设备上，轻点「画中画」就能带着字幕切换到其他 App。返回 Booth 可调整语言、字号和译音音量。")
                        tip("square.and.arrow.up", "保存字幕", "长按单句复制。点「导出」可将字幕存为 TXT、SRT 或 JSON 文件。")
                    }
                    .padding(20)
                    .boothCard()
                }
                .padding(20)
            }
            .foregroundStyle(Ink.text)
            .background(Ink.base)
            .navigationTitle("关于 Booth")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } }
            }
        }
        .tint(Ink.teal)
    }

    private func tip(_ icon: String, _ title: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: icon).foregroundStyle(Ink.teal).frame(width: 24)
            VStack(alignment: .leading, spacing: 5) {
                Text(title).font(.headline)
                Text(text).font(.subheadline).foregroundStyle(Ink.secondary).lineSpacing(3)
            }
        }
    }
}
