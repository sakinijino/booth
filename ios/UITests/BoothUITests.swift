import XCTest

@MainActor
final class BoothUITests: XCTestCase {
    private let app = XCUIApplication()

    override func setUp() async throws {
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .portrait
        app.launchArguments += ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
    }

    private func tap(_ title: String) {
        let button = app.buttons[title].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 6), "找不到「\(title)」")
        button.tap()
    }

    private func screenshot(_ name: String) {
        let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    func testServiceSettingsFromHome() {
        XCTAssertTrue(app.staticTexts["字幕缓存"].waitForExistence(timeout: 8))
        tap("设置")
        tap("翻译服务设置")
        XCTAssertTrue(app.buttons["测试连接"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["保存设置"].exists)
        tap("取消")
        XCTAssertTrue(app.staticTexts["字幕缓存"].waitForExistence(timeout: 5))
    }

    func testOfflineCaptionsAndControls() {
        XCTAssertTrue(app.staticTexts["字幕缓存"].waitForExistence(timeout: 8))
        screenshot("首页")
        if !app.buttons["字幕预览"].firstMatch.exists { tap("设置") }
        tap("字幕预览")
        XCTAssertTrue(app.staticTexts["示例字幕"].waitForExistence(timeout: 5))
        let translation = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS %@", "独木舟")).firstMatch
        XCTAssertTrue(translation.waitForExistence(timeout: 10))
        tap("暂停")
        XCTAssertTrue(app.buttons["继续"].waitForExistence(timeout: 5))
        screenshot("双语预览")
        tap("展开翻译设置")
        XCTAssertTrue(app.switches["显示原文"].waitForExistence(timeout: 4))
        tap("收起翻译设置")
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        let resume = app.buttons["继续"].firstMatch
        let landscape = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            resume.isHittable && resume.frame.width > 260
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [landscape], timeout: 8), .completed)
        XCTAssertTrue(app.buttons["结束预览"].firstMatch.isHittable)
        screenshot("横屏字幕")
        tap("继续")
        tap("结束预览")
        XCTAssertTrue(app.staticTexts["字幕缓存"].waitForExistence(timeout: 5))
    }
}
