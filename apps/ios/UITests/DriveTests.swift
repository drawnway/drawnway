import CoreLocation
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
        let kept = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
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
        launch("en-US", ["-agreed", "0", "-lookups", "ask"])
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

    /// Asks the real public services once. When they do not answer there is nothing to judge here.
    func testAPlaceIsSearchedForAndItsRoutesOffered() throws {
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 48.8590, longitude: 2.2934))
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        tap("Where to?")
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText("Musée du Louvre\n")
        let place = app.buttons.matching(NSPredicate(format: "label CONTAINS[c] 'Louvre'")).firstMatch
        guard place.waitForExistence(timeout: 30) else { throw XCTSkip("The place search did not answer") }
        sleep(1)
        picture("12-places")
        place.tap()
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow While Using App"]
        if allow.waitForExistence(timeout: 5) { allow.tap() }
        let notNow = app.buttons["Not now"]
        guard notNow.waitForExistence(timeout: 40) else {
            picture("13-no-route")
            throw XCTSkip("The route service did not answer")
        }
        notNow.tap()
        sleep(5)
        picture("13-routes-offered")
        XCTAssertTrue(app.buttons["Start"].exists)
    }

    /// The phone is in the pocket or shows another app: the trip goes on to its end.
    /// The last position is far from the route, so only what was heard meanwhile can have arrived.
    func testATripGoesOnWhileAnotherAppIsOpen() throws {
        let line = try sampleLine()
        place(line[0], toward: line[1])
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        tap("See a simulated trip")
        tap("Not now")
        tap("Start")
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow While Using App"]
        if allow.waitForExistence(timeout: 10) { allow.tap() }
        XCTAssertTrue(app.buttons["Stop"].waitForExistence(timeout: 20))
        XCTAssertTrue(sees("mph"))
        picture("9-real-trip")

        XCUIDevice.shared.press(.home)
        for (from, to) in zip(line, line.dropFirst()) {
            place(from, toward: to)
            Thread.sleep(forTimeInterval: 1)
        }
        for _ in 0..<5 {
            place(line[line.count - 1], toward: line[line.count - 1])
            Thread.sleep(forTimeInterval: 1)
        }
        XCTAssertNotEqual(app.state, .runningForeground)
        picture("10-in-the-background")
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 48.9, longitude: 2.5))
        Thread.sleep(forTimeInterval: 2)
        app.activate()
        XCTAssertTrue(sees("You have arrived"))
        picture("11-arrived")
    }

    private static let metersPerSecond = 30.0

    private func place(_ here: CLLocation, toward next: CLLocation) {
        let north = next.coordinate.latitude - here.coordinate.latitude
        let squeeze = cos(here.coordinate.latitude * .pi / 180)
        let east = (next.coordinate.longitude - here.coordinate.longitude) * squeeze
        let course = (atan2(east, north) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
        XCUIDevice.shared.location = XCUILocation(
            location: CLLocation(
                coordinate: here.coordinate, altitude: 35, horizontalAccuracy: 5, verticalAccuracy: 5, course: course,
                speed: Self.metersPerSecond, timestamp: Date()))
    }

    /// The sample trip, one place for each second of it.
    private func sampleLine() throws -> [CLLocation] {
        let file = URL(filePath: #filePath).deletingLastPathComponent()
            .appending(path: "../../android/app/src/main/assets/samples/paris.gpx").standardized
        let text = try String(contentsOf: file, encoding: .utf8)
        let corners = text.matches(of: /<trkpt lat="([-0-9.]+)" lon="([-0-9.]+)"/).compactMap { found in
            zip2(Double(found.1), Double(found.2)).map { CLLocation(latitude: $0, longitude: $1) }
        }
        XCTAssertGreaterThan(corners.count, 1)
        var line = [corners[0]]
        for corner in corners.dropFirst() {
            while let last = line.last, last.distance(from: corner) > Self.metersPerSecond {
                let share = Self.metersPerSecond / last.distance(from: corner)
                let (a, b) = (last.coordinate, corner.coordinate)
                line.append(
                    CLLocation(
                        latitude: a.latitude + (b.latitude - a.latitude) * share,
                        longitude: a.longitude + (b.longitude - a.longitude) * share))
            }
        }
        return line + [corners[corners.count - 1]]
    }

    private func zip2(_ a: Double?, _ b: Double?) -> (Double, Double)? {
        guard let a, let b else { return nil }
        return (a, b)
    }

    func testTheScreensInPortugueseAtNightWithLargeLetters() {
        launch(
            "pt-BR",
            [
                "-agreed", "4", "-look", "dark", "-UIPreferredContentSizeCategoryName",
                "UICTContentSizeCategoryAccessibilityL",
            ])
        XCTAssertTrue(app.buttons["Abrir rota"].waitForExistence(timeout: 20))
        picture("7-home-pt-large")
        app.buttons["Mais opções"].firstMatch.tap()
        sleep(1)
        picture("8-settings-pt-large")
    }
}
