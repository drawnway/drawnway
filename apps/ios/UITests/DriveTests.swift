import XCTest

/// Opens the app as a driver does, and keeps a picture of every screen.
@MainActor
final class DriveTests: XCTestCase {
    private let app = XCUIApplication()

    override func setUp() async throws {
        continueAfterFailure = false
    }

    private func launch(_ language: String, _ more: [String] = []) {
        // A value given here covers the kept one: the driver has agreed to nothing and was not asked yet.
        app.launchArguments = ["-AppleLanguages", "(\(language))", "-AppleLocale", language] + more
        app.launch()
    }

    private func picture(_ name: String) {
        let kept = XCTAttachment(screenshot: app.screenshot())
        kept.name = name
        kept.lifetime = .keepAlways
        add(kept)
    }

    private func tap(_ name: String) {
        let button = app.buttons[name].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 20), "No button: \(name)")
        button.tap()
    }

    private func sees(_ text: String) -> Bool {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
            .waitForExistence(timeout: 20)
    }

    func testASampleTripIsDriven() {
        launch("en-US")
        XCTAssertTrue(sees("Before you drive"))
        picture("1-first-run")
        tap("I agree")
        picture("2-home")
        tap("See a simulated trip")
        tap("Allow")
        sleep(6)
        picture("3-route")

        tap("Simulate route")
        XCTAssertTrue(app.staticTexts["Simulation"].waitForExistence(timeout: 10))
        XCTAssertTrue(sees("mph"))
        sleep(12)
        picture("4-driving")

        let map = app.windows.firstMatch
        map.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            .press(forDuration: 0.1, thenDragTo: map.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.35)))
        XCTAssertTrue(app.buttons["Re-center"].waitForExistence(timeout: 5))
        sleep(2)
        picture("5-looked-around")
        tap("Re-center")
        XCUIDevice.shared.orientation = .landscapeLeft
        sleep(4)
        picture("5b-on-its-side")
        XCUIDevice.shared.orientation = .portrait
        sleep(2)
        tap("Pause")
        XCTAssertTrue(app.staticTexts["Guidance paused"].waitForExistence(timeout: 5))
        picture("6-paused")
        tap("Continue")
        tap("Stop")
        XCTAssertTrue(app.buttons["Simulate route"].waitForExistence(timeout: 5))
        picture("6b-stopped")
    }

    func testTheScreensInPortugueseAtNightWithLargeLetters() {
        launch(
            "pt-BR",
            [
                "-agreed", "4", "-lookups", "NO", "-look", "dark", "-UIPreferredContentSizeCategoryName",
                "UICTContentSizeCategoryAccessibilityL",
            ])
        XCTAssertTrue(app.buttons["Abrir rota"].waitForExistence(timeout: 20))
        picture("7-home-pt-large")
        app.buttons["Mais opções"].firstMatch.tap()
        sleep(1)
        picture("8-settings-pt-large")
    }
}
