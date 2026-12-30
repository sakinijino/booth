import SwiftUI
import UIKit

// Keep both palettes in step with android/.../Appearance.kt.
enum Ink {
    static let base = pair(0xf3f6f5, 0x18221f)
    static let surface = pair(0xffffff, 0x202e2a)
    static let text = pair(0x182d2a, 0xe0e5de)
    static let secondary = pair(0x546c67, 0xb0beb9)
    static let line = pair(0xdce8e4, 0x364943)
    static let soft = pair(0xe7f5f0, 0x293f3a)
    static let teal = pair(0x007961, 0x9bdbca)
    static let onTeal = pair(0xffffff, 0x10382f)
    static let danger = pair(0xb54131, 0xffb4a7)
    static let blush = pair(0xfff0eb, 0x502e29)
    static let waveTop = pair(0x27c6a6, 0x9bdbca)
    static let waveBottom = pair(0x058976, 0x28b49a)

    private static func pair(_ light: Int, _ dark: Int) -> Color {
        Color(uiColor: UIColor { traits in
            let rgb = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(
                red: CGFloat(rgb >> 16) / 255,
                green: CGFloat((rgb >> 8) & 255) / 255,
                blue: CGFloat(rgb & 255) / 255,
                alpha: 1
            )
        })
    }
}

extension View {
    func boothCard() -> some View {
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        return background(Ink.surface).clipShape(shape)
            .overlay { shape.strokeBorder(Ink.line, lineWidth: 1).allowsHitTesting(false) }
    }
}

struct BoothButtonStyle: ButtonStyle {
    enum Kind { case primary, secondary, stop }
    var kind: Kind = .primary
    var height: CGFloat = 52
    @Environment(\.isEnabled) private var enabled

    init(kind: Kind = .primary, height: CGFloat = 52) {
        self.kind = kind
        self.height = height
    }

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .lineLimit(1)
            .minimumScaleFactor(0.76)
            .foregroundStyle(kind == .primary ? Ink.onTeal : kind == .stop ? Ink.danger : Ink.teal)
            .padding(.horizontal, 8)
            .frame(maxWidth: .infinity, minHeight: height)
            .background(
                kind == .primary ? Ink.teal : kind == .stop ? Ink.blush : Ink.soft,
                in: RoundedRectangle(cornerRadius: 15, style: .continuous)
            )
            .contentShape(Rectangle())
            .opacity(enabled ? configuration.isPressed ? 0.75 : 1 : 0.5)
    }
}

@MainActor
extension BoothModel {
    // Read the latest config at mutation time so a menu can't undo other changes.
    func preference<T>(_ key: WritableKeyPath<BoothConfig, T>) -> Binding<T> {
        Binding(get: { self.config[keyPath: key] }, set: { value in
            self.update { $0[keyPath: key] = value }
        })
    }
}

struct BoothWave: View {
    private static let heights: [CGFloat] = [
        4, 6, 11, 7, 16, 24, 11, 18, 38, 55, 34, 20, 43, 70,
        44, 23, 15, 31, 49, 35, 17, 24, 12, 8, 14, 6, 4
    ]

    var body: some View {
        Canvas { context, size in
            let scale = min(size.width / 214, size.height / 74)
            let gradient = GraphicsContext.Shading.linearGradient(
                Gradient(colors: [Ink.waveTop, Ink.waveBottom]),
                startPoint: .zero, endPoint: CGPoint(x: 0, y: size.height)
            )
            for (i, height) in Self.heights.enumerated() {
                let x = size.width / 2 + CGFloat(i - 13) * 8 * scale
                let half = (height - 3) * scale / 2
                var bar = Path()
                bar.move(to: CGPoint(x: x, y: size.height / 2 - half))
                bar.addLine(to: CGPoint(x: x, y: size.height / 2 + half))
                context.opacity = 1 - Double(abs(i - 13)) * 15 / 255
                context.stroke(bar, with: i == 16 ? .color(Color(red: 0.93, green: 0.69, blue: 0.30)) : gradient,
                               style: StrokeStyle(lineWidth: 4 * scale, lineCap: .round))
            }
        }
        .accessibilityHidden(true)
    }
}
