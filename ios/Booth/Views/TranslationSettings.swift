import SwiftUI

struct TranslationSettings: View {
    @ObservedObject var model: BoothModel

    var body: some View {
        VStack(spacing: 9) {
            if !model.preview {
                HStack(spacing: 0) {
                    language(isSource: true)
                    Button {
                        model.update { config in
                            (config.source, config.target) = (config.target, config.source)
                        }
                    } label: {
                        Image(systemName: "arrow.left.arrow.right")
                            .frame(width: 44, height: 44)
                    }
                    .accessibilityLabel("交换语言")
                    language(isSource: false)
                }
                .background(Ink.soft, in: RoundedRectangle(cornerRadius: 13))
                .disabled(model.busy)

                Picker("翻译模式", selection: model.preference(\.mode)) {
                    Text("语音同传").tag("s2s")
                    Text("仅字幕").tag("s2t")
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .disabled(model.busy)

                if model.config.mode == "s2s" {
                    HStack(spacing: 12) {
                        Text("译音")
                        Slider(
                            value: Binding(
                                get: { Double(model.config.volume) },
                                set: { value in model.update { $0.volume = Int(value) } }
                            ),
                            in: 0...150, step: 1
                        )
                        .accessibilityLabel("译音音量")
                        .accessibilityValue("\(model.config.volume)%")
                        Text("\(model.config.volume)%")
                            .monospacedDigit()
                            .frame(minWidth: 45, alignment: .trailing)
                    }
                }
            }

            HStack(spacing: 12) {
                Text("字号")
                Picker("字幕字号", selection: model.preference(\.captionSize)) {
                    Text("小").tag(16)
                    Text("中").tag(22)
                    Text("大").tag(26)
                    Text("特大").tag(32)
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .accessibilityLabel("字幕字号")
            }

            Toggle("显示原文", isOn: model.preference(\.showSource))
                .toggleStyle(.switch)
        }
        .font(.subheadline)
        .foregroundStyle(Ink.secondary)
        .tint(Ink.teal)
    }

    private func language(isSource: Bool) -> some View {
        let key: WritableKeyPath<BoothConfig, String> = isSource ? \.source : \.target
        let code = model.config[keyPath: key]
        let other = isSource ? model.config.target : model.config.source
        let title = isSource ? "原文语言" : "译文语言"
        let name = BoothConfig.languages.first { $0.code == code }?.name ?? code
        return Menu {
            Picker(title, selection: model.preference(key)) {
                ForEach(BoothConfig.languages.indices, id: \.self) { index in
                    let item = BoothConfig.languages[index]
                    Text(item.name)
                        .tag(item.code)
                        .disabled(!(isSource ? BoothConfig.supports(item.code, other) : BoothConfig.supports(other, item.code)))
                }
            }
        } label: {
            HStack {
                Text(name)
                    .font(.body.weight(.semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                Image(systemName: "chevron.down").font(.caption.weight(.medium))
            }
            .foregroundStyle(Ink.text)
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(Rectangle())
        }
        .accessibilityLabel(title)
        .accessibilityValue(name)
    }
}
