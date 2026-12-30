import SwiftUI
import UIKit

struct CaptionHistory: View {
    @ObservedObject var model: BoothModel
    let compact: Bool
    @State private var confirmClear = false
    @State private var shareURL: URL?
    @State private var showShare = false
    @State private var shared = false

    var body: some View {
        VStack(spacing: 0) {
            toolbar
            Rectangle().fill(Ink.line).frame(height: 1)
            if model.entries.isEmpty {
                empty
            } else {
                SubtitleList(model: model)
            }
        }
        .boothCard()
        .alert("清空字幕缓存？", isPresented: $confirmClear) {
            Button("取消", role: .cancel) {}
            Button("清空", role: .destructive) { model.clear() }
        } message: {
            Text("未导出的字幕将无法找回。")
        }
        .sheet(isPresented: $showShare, onDismiss: {
            if let url = shareURL { model.didExport(url, completed: shared) }
            shareURL = nil
        }) {
            if let url = shareURL {
                FileShare(url: url) { completed in
                    shared = completed
                    showShare = false
                }
            }
        }
    }

    private var toolbar: some View {
        HStack(spacing: 8) {
            Text(model.preview ? "示例字幕" : "字幕缓存")
                .font(.headline)
                .foregroundStyle(Ink.text)
                .accessibilityAddTraits(.isHeader)
                .layoutPriority(1)
            if !model.entries.isEmpty {
                Text("\(model.entries.count) 句").font(.footnote)
            }
            Spacer(minLength: 0)
            Menu {
                Button("纯文本 TXT") { export("txt") }
                Button("视频字幕 SRT") { export("srt") }
                Button("结构化数据 JSON") { export("json") }
            } label: {
                Label("导出", systemImage: "square.and.arrow.up")
                    .font(.subheadline.weight(.semibold))
                    .frame(minWidth: 56, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .disabled(model.entries.isEmpty || shareURL != nil)
            .opacity(model.entries.isEmpty ? 0.48 : 1)
            Menu {
                Toggle("显示原文", isOn: model.preference(\.showSource))
                Toggle("自动滚动", isOn: model.preference(\.autoScroll))
                if !model.active && !model.entries.isEmpty {
                    Divider()
                    Button(role: .destructive) { confirmClear = true } label: {
                        Label("清空记录", systemImage: "trash")
                    }
                }
            } label: {
                Image(systemName: "ellipsis").font(.body.weight(.semibold))
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("字幕选项")
        }
        .padding(.leading, 18)
        .padding(.trailing, 6)
        .frame(minHeight: compact ? 44 : 52)
        .lineLimit(1)
        .minimumScaleFactor(0.8)
        .foregroundStyle(Ink.secondary)
        .tint(Ink.secondary)
    }

    private func export(_ format: String) {
        do {
            shareURL = try model.export(format)
            shared = false
            showShare = true
        } catch {
            model.notify(error.localizedDescription)
        }
    }

    private var empty: some View {
        ViewThatFits(in: .vertical) {
            VStack(spacing: compact ? 8 : 16) {
                BoothWave().frame(maxWidth: 206, minHeight: compact ? 32 : 64, maxHeight: compact ? 32 : 64)
                emptyTitle
                if !model.config.ready && !model.active {
                    Button { model.startPreview() } label: {
                        Label("字幕预览", systemImage: "play.fill")
                            .font(.subheadline.weight(.medium))
                            .padding(.horizontal, 14)
                            .frame(height: 36)
                            .background(Ink.soft, in: Capsule())
                    }
                    .disabled(model.busy)
                }
            }
            .padding(.vertical, 8)
            emptyTitle
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var emptyTitle: some View {
        Text(model.active && !model.paused ? "等待字幕" : "还没有字幕")
            .font(.headline)
            .foregroundStyle(Ink.text)
    }
}

private struct FileShare: UIViewControllerRepresentable {
    let url: URL
    let completion: (Bool) -> Void

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: [url], applicationActivities: nil)
        controller.completionWithItemsHandler = { _, completed, _, error in
            completion(completed && error == nil)
        }
        return controller
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

private struct SubtitleList: View {
    @ObservedObject var model: BoothModel
    @State private var following = true
    @State private var atBottom = true
    @State private var scrolling = false
    private let tail = "transcript-end"

    // Avoid publishing every pixel of a scroll gesture to SwiftUI.
    private struct ScrollMetrics: Equatable {
        let bottom: Bool
        let content: CGSize
        let viewport: CGSize
    }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(model.entries) { entry in
                        CaptionRow(
                            entry: entry,
                            showSource: model.config.showSource,
                            size: model.config.captionSize,
                            live: model.active && !model.paused && !entry.interrupted
                        ) { text in
                            UIPasteboard.general.string = text
                            model.notify("已复制字幕")
                        }
                    }
                    Color.clear.frame(height: 1).id(tail)
                }
                .padding(.horizontal, 16)
            }
            .onScrollPhaseChange { _, phase, context in
                scrolling = phase != .idle
                if phase == .idle || phase == .interacting {
                    following = nearEnd(context.geometry)
                }
            }
            .onScrollGeometryChange(for: ScrollMetrics.self) { g in
                ScrollMetrics(bottom: nearEnd(g), content: g.contentSize, viewport: g.containerSize)
            } action: { old, new in
                atBottom = new.bottom
                if scrolling { return }
                // Hang on to the reader's position when reviewing older lines.
                // Otherwise follow even when the last partial merely wraps.
                if following && model.config.autoScroll && (old.content != new.content || old.viewport != new.viewport) {
                    proxy.scrollTo(tail, anchor: .bottom)
                }
            }
            .onChange(of: model.entries.last?.id, initial: true) {
                if following && !scrolling && model.config.autoScroll {
                    proxy.scrollTo(tail, anchor: .bottom)
                }
            }
            .onChange(of: model.config.autoScroll) { _, enabled in
                if enabled {
                    following = true
                    proxy.scrollTo(tail, anchor: .bottom)
                }
            }
            .overlay(alignment: .bottom) {
                if !atBottom && (!following || !model.config.autoScroll) {
                    Button {
                        following = true
                        proxy.scrollTo(tail, anchor: .bottom)
                    } label: {
                        Label("回到最新", systemImage: "arrow.down")
                            .font(.subheadline.weight(.semibold))
                            .padding(.horizontal, 16)
                            .frame(minHeight: 44)
                            .background(Ink.surface, in: Capsule())
                            .overlay { Capsule().strokeBorder(Ink.line) }
                            .shadow(color: .black.opacity(0.12), radius: 5, y: 2)
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(Ink.teal)
                    .padding(.bottom, 10)
                }
            }
        }
    }

    private func nearEnd(_ geometry: ScrollGeometry) -> Bool {
        geometry.contentSize.height - geometry.visibleRect.maxY < 28
    }
}

private struct CaptionRow: View {
    let entry: CaptionEntry
    let showSource: Bool
    let size: Int
    let live: Bool
    let copy: (String) -> Void
    @ScaledMetric(relativeTo: .body) private var scale: CGFloat = 1

    private var original: Bool { showSource && !entry.source.isEmpty }
    private var stamp: String {
        guard let ms = entry.startMs else { return "···" }
        let seconds = ms / 1000
        return String(format: "%02d:%02d", seconds / 60, seconds % 60)
    }

    var body: some View {
        let points = max(15, CGFloat(size) - 3) * scale
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text(stamp).font(.system(.caption2, design: .monospaced))
                .foregroundStyle(Ink.secondary).frame(minWidth: 36, alignment: .leading)
            VStack(alignment: .leading, spacing: 5) {
                if original {
                    Text(entry.source)
                        .font(.system(size: points * 0.85))
                        .foregroundStyle(entry.sourceFinal || !live ? Ink.secondary : Ink.teal)
                }
                if !entry.translation.isEmpty {
                    Text(entry.translation)
                        .font(.system(size: points, weight: .semibold))
                        .foregroundStyle(entry.translationFinal || !live ? Ink.text : Ink.teal)
                } else if !original {
                    Text(live ? "正在翻译…" : "暂无译文")
                        .font(.subheadline)
                        .foregroundStyle(Ink.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .lineSpacing(3)
        }
        .padding(.vertical, 13)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .contextMenu {
            if !entry.translation.isEmpty {
                Button { copy(entry.translation) } label: { Label("复制译文", systemImage: "doc.on.doc") }
            }
            if original {
                Button { copy(entry.source) } label: { Label("复制原文", systemImage: "doc.on.doc") }
                if !entry.translation.isEmpty {
                    Button { copy(entry.source + "\n" + entry.translation) } label: {
                        Label("复制双语字幕", systemImage: "captions.bubble")
                    }
                }
            }
        }
    }
}
