// swift-tools-version: 6.0
import PackageDescription

// Offline protocol, subtitle and audio tests run directly on the Mac.
let package = Package(
    name: "BoothCore",
    platforms: [.macOS("27.0"), .iOS("27.0")],
    targets: [
        .target(name: "BoothCore", path: ".",
                exclude: ["Tests", "UITests", "Booth.xcodeproj", "Info.plist", "Booth/Views", "Booth/Assets.xcassets",
                          "Booth/App/BoothApp.swift", "Booth/App/SettingsStore.swift", "Booth/Audio/SystemCapture.swift"],
                sources: ["Booth", "TestSupport"]),
        .testTarget(name: "BoothTests", dependencies: ["BoothCore"], path: "Tests")
    ],
    swiftLanguageModes: [.v5]
)
