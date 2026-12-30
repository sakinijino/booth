import SwiftUI

struct BoothView: View {
    @ObservedObject var model: BoothModel
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var panelExpanded = true
    @State private var showControls = false
    @State private var showAbout = false

    var body: some View {
        GeometryReader { canvas in
            let small = canvas.size.height < 600 || typeSize.isAccessibilitySize
            let gap: CGFloat = small ? 8 : 14
            VStack(spacing: 0) {
                header.frame(minHeight: small ? 52 : 70)
                CaptionHistory(model: model, compact: small)
                    .frame(maxHeight: .infinity)
                if model.active {
                    VStack(spacing: 0) {
                        playerBar(compact: small, height: canvas.size.height)
                        if panelExpanded && !small {
                            TranslationSettings(model: model)
                                .padding(.bottom, 12)
                                .transition(.opacity)
                        }
                    }
                    .padding(.horizontal, 14)
                    .boothCard()
                    .padding(.top, gap)
                }
                actions(compact: small).padding(.top, gap)
            }
            .frame(maxWidth: 800)
            .padding(.horizontal, canvas.size.width < 360 ? 12 : 18)
            .padding(.bottom, small ? 6 : 10)
            .frame(width: canvas.size.width, height: canvas.size.height)
            .overlay(alignment: .top) {
                if let message = model.message {
                    notice(message).padding(.top, small ? 50 : 64)
                }
            }
        }
        .background(Ink.base.ignoresSafeArea())
        .foregroundStyle(Ink.text)
        .tint(Ink.teal)
        .onChange(of: model.active) { _, active in
            panelExpanded = active && model.paused && !model.preview
            if !active { showControls = false }
        }
        .onChange(of: model.paused) { _, paused in
            if model.active && !model.preview {
                withAnimation(reduceMotion ? nil : .snappy) {
                    panelExpanded = paused
                }
            }
        }
        .sheet(isPresented: $model.showSetup) {
            ServiceSettingsView(model: model)
        }
        .sheet(isPresented: $showAbout) { BoothAbout() }
        .sheet(isPresented: $showControls) {
            NavigationStack {
                ScrollView {
                    TranslationSettings(model: model).padding(18)
                }
                .background(Ink.surface)
                .navigationTitle("翻译设置")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("完成") { showControls = false }
                    }
                }
            }
            .presentationDetents([.medium, .large])
        }
    }

    private var header: some View {
        HStack(spacing: 10) {
            Image("BoothMark").resizable().scaledToFit().frame(width: 35, height: 35)
                .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                .accessibilityHidden(true)
            Text("Booth")
                .font(.system(size: 31, weight: .bold, design: .serif))
                .tracking(-0.6)
                .accessibilityAddTraits(.isHeader)
            if model.active || model.busy {
                HStack(spacing: 5) {
                    Circle().fill(Ink.teal).frame(width: 7, height: 7)
                    Text(model.status)
                    if model.active {
                        Text(model.elapsed)
                            .monospacedDigit()
                            .foregroundStyle(Ink.secondary)
                    }
                }
                .font(.footnote)
                .foregroundStyle(Ink.teal)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .accessibilityElement(children: .combine)
            }
            Spacer(minLength: 0)
            Menu {
                Picker("外观", selection: model.preference(\.theme)) {
                    Label("跟随系统", systemImage: "circle.lefthalf.filled").tag("system")
                    Label("浅色", systemImage: "sun.max").tag("light")
                    Label("深色", systemImage: "moon").tag("dark")
                }
                .pickerStyle(.menu)
                Divider()
                if model.active {
                    Button { showControls = true } label: {
                        Label("翻译设置", systemImage: "slider.horizontal.3")
                    }
                } else {
                    Button { model.startPreview() } label: {
                        Label("字幕预览", systemImage: "captions.bubble")
                    }
                    .disabled(model.busy)
                }
                Button { model.showSetup = true } label: {
                    Label("翻译服务设置", systemImage: "key")
                }
                .disabled(model.active || model.busy)
                Button { showAbout = true } label: { Label("关于 Booth", systemImage: "info.circle") }
            } label: {
                Image(systemName: "gearshape.fill")
                    .font(.system(size: 21))
                    .foregroundStyle(Ink.text)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("设置")
        }
    }

    private func notice(_ text: String) -> some View {
        HStack(spacing: 10) {
            Image(systemName: "info.circle.fill").foregroundStyle(Ink.teal)
            Text(text).font(.subheadline).fixedSize(horizontal: false, vertical: true)
            Button { model.dismissMessage() } label: {
                Image(systemName: "xmark.circle.fill")
                    .foregroundStyle(Ink.secondary)
                    .frame(width: 44, height: 44)
            }
            .accessibilityLabel("关闭提示")
        }
        .padding(.leading, 14)
        .padding(.vertical, 5)
        .boothCard()
        .shadow(color: .black.opacity(0.12), radius: 12, y: 4)
        .padding(.horizontal, 24)
        .frame(maxWidth: 540)
        .transition(.opacity)
    }

    private func playerBar(compact: Bool, height: CGFloat) -> some View {
        let narrow = compact || height < 700 || (!model.preview && !model.started) || model.pipActive
        let layout = narrow ? AnyLayout(HStackLayout(spacing: 10)) : AnyLayout(VStackLayout(spacing: 0))
        return layout {
            if model.pipSupported {
                Button { model.togglePiP() } label: {
                    CaptionPlayer(pip: model.pip)
                        .frame(height: narrow ? 36 : min(130, height * 0.145))
                        .frame(maxWidth: narrow ? 81 : .infinity)
                        .background(Color(red: 0.07, green: 0.12, blue: 0.11))
                        .overlay {
                            if model.pipActive {
                                ZStack {
                                    Color(red: 0.07, green: 0.12, blue: 0.11)
                                    if narrow {
                                        Image(systemName: "pip.exit")
                                    } else {
                                        Label("正在画中画显示", systemImage: "pip.exit")
                                            .font(.subheadline.weight(.medium))
                                    }
                                }
                                .foregroundStyle(.white)
                            }
                        }
                        .clipShape(RoundedRectangle(cornerRadius: narrow ? 8 : 13))
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(model.busy)
                .accessibilityHidden(true)
                .padding(.top, narrow ? 0 : 12)
            }
            sessionBar(compact: compact, iconOnly: compact || height < 700)
        }
    }

    private func sessionBar(compact: Bool, iconOnly: Bool) -> some View {
        let expanded = panelExpanded && !compact
        return HStack(spacing: 6) {
            Button {
                if compact { showControls = true }
                else { withAnimation(reduceMotion ? nil : .snappy) { panelExpanded.toggle() } }
            } label: {
                HStack(spacing: 8) {
                    Image(systemName: "slider.horizontal.3")
                    Text(expanded ? "翻译设置" : summary)
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                    Image(systemName: expanded ? "chevron.down" : "chevron.up")
                        .font(.caption2.bold())
                }
                .foregroundStyle(Ink.text)
                .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
                .contentShape(Rectangle())
            }
            .accessibilityLabel(expanded ? "收起翻译设置" : "展开翻译设置")
            if model.pipSupported {
                Button { model.togglePiP() } label: {
                    HStack(spacing: 5) {
                        Image(systemName: model.pipActive ? "pip.exit" : "pip.enter")
                        if !iconOnly { Text("画中画") }
                    }
                        .lineLimit(1)
                        .minimumScaleFactor(0.8)
                        .foregroundStyle(Ink.teal)
                        .padding(.horizontal, 9)
                        .frame(height: 32)
                        .background(model.pipActive ? Ink.soft : Color.clear, in: Capsule())
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(model.pipActive ? "关闭画中画字幕" : "打开画中画字幕")
                .disabled(model.busy)
            }
        }
        .font(.subheadline.weight(.semibold))
        .buttonStyle(.plain)
    }

    private var summary: String {
        if model.preview { return "字幕样式" }
        func name(_ code: String) -> String {
            BoothConfig.languages.first { $0.code == code }?.name ?? code
        }
        return name(model.config.source) + " → " + name(model.config.target)
    }

    private var playTitle: String {
        if model.replayDone { return "重新预览" }
        if !model.paused { return "暂停" }
        return model.started || model.preview ? "继续" : "开始翻译"
    }

    private func actions(compact: Bool) -> some View {
        let height: CGFloat = compact ? 46 : 52
        return HStack(spacing: 10) {
            if model.active {
                Button { model.togglePause() } label: {
                    Label(playTitle, systemImage: model.replayDone ? "arrow.clockwise" : model.paused ? "play.fill" : "pause.fill")
                }
                .buttonStyle(BoothButtonStyle(height: height))
                .disabled(model.busy)
                Button { model.stop() } label: {
                    Label(model.preview ? "结束预览" : "结束翻译", systemImage: "stop.fill")
                }
                .buttonStyle(BoothButtonStyle(kind: .stop, height: height))
            } else {
                Button {
                    if model.config.ready { model.start() }
                    else { model.showSetup = true }
                } label: {
                    if model.busy {
                        ProgressView().tint(Ink.onTeal)
                    } else if model.config.ready {
                        Label("开始翻译", systemImage: "play.fill")
                    } else {
                        Label("配置翻译服务", systemImage: "slider.horizontal.3")
                    }
                }
                .buttonStyle(BoothButtonStyle(height: height))
                .disabled(model.busy)
            }
        }
    }
}
