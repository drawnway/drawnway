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
        app.launchEnvironment["DW_FRESH"] = "1"
        // A test that stopped early can leave the question on the screen, over all that follows.
        let left = Self.allow
        if left.exists { left.tap() }
        // Asked in each test again, whatever the one before answered.
        app.resetAuthorizationStatus(for: .location)
        app.launchArguments = ["-AppleLanguages", "(\(language))", "-AppleLocale", language] + more
        if !more.contains("-toured") { app.launchArguments += ["-toured", "1"] }
        app.launch()
    }

    private func picture(_ name: String) {
        let kept = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        kept.name = name
        kept.lifetime = .keepAlways
        add(kept)
    }

    private static var allow: XCUIElement {
        XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow While Using App"]
    }

    /// The system's own question. One that is missed is answered with a no by the next tap of the test.
    private func allowLocation() {
        let allow = Self.allow
        XCTAssertTrue(allow.waitForExistence(timeout: 40), "The location was not asked for")
        allow.tap()
    }

    private func tap(_ name: String) {
        let button = app.buttons[name].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 20), "No button: \(name)")
        if button.isHittable { return button.tap() }
        // One of the same name can lie under the sheet that is open.
        let seen = app.buttons.matching(identifier: name).allElementsBoundByIndex.last { $0.isHittable }
        if let seen { return seen.tap() }
        // Or further down in a panel that scrolls.
        for _ in 0..<4 where !button.isHittable { app.swipeUp(velocity: .slow) }
        button.tap()
    }

    private func sees(_ text: String, within seconds: Double = 20) -> Bool {
        app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
            .waitForExistence(timeout: seconds)
    }

    func testASampleTripIsDriven() {
        launch("en-US", ["-agreed", "0", "-toured", "0", "-lookups", "ask"])
        XCTAssertTrue(sees("Before you drive"))
        picture("1-first-run")
        tap("I agree")
        // The first time every step is seen.
        XCTAssertTrue(sees("Why Drawnway?"))
        XCTAssertFalse(app.buttons["Skip"].exists)
        sleep(4)
        picture("2-why")
        for (number, title) in ["Make your own route", "", "Avoid dangerous streets", "Free, and it works offline"]
            .enumerated()
        {
            tap("Next")
            XCTAssertTrue(sees(title.isEmpty ? "Step 3 of 5" : title))
            sleep(4)
            picture("47-tour-\(number + 2)")
        }
        XCTAssertTrue(app.buttons["Done"].exists)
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

    /// The services answer what they once did, recorded in the folder Answers.
    func testAPlaceIsSearchedForAndItsRoutesOffered() throws {
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 48.8590, longitude: 2.2934))
        app.launchEnvironment["DW_ANSWERS"] = Bundle(for: Self.self).resourcePath
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        tap("Where to?")
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30), "The search did not open")
        field.tap()
        field.typeText("Musée du Louvre\n")
        let place = app.buttons.matching(NSPredicate(format: "label CONTAINS[c] 'Louvre'")).firstMatch
        XCTAssertTrue(place.waitForExistence(timeout: 15))
        sleep(1)
        picture("12-places")
        place.tap()
        allowLocation()
        tap("Not now")
        sleep(5)
        picture("13-routes-offered")
        XCTAssertTrue(app.buttons["Start"].exists)
        let ways = app.buttons.matching(NSPredicate(format: "label CONTAINS ' min'"))
        XCTAssertGreaterThan(ways.count, 1)
    }

    /// A place is saved as home and gone to, with a stop on the way, off a street the driver avoids.
    func testHomeAStopAndAStreetToAvoid() throws {
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 48.8590, longitude: 2.2934))
        app.launchEnvironment["DW_ANSWERS"] = Bundle(for: Self.self).resourcePath
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        tap("Home, Tap to set")
        find("Musée du Louvre", "Louvre")
        // The place on the button is the one just set.
        XCTAssertTrue(app.buttons["Home"].waitForExistence(timeout: 10))
        picture("16-home-set")
        tap("Saved places")
        XCTAssertTrue(sees("Louvre"))
        picture("17-saved-places")
        tap("Close")

        tap("More options")
        let list = app.buttons["Avoided streets and areas"].firstMatch
        for _ in 0..<6 where !list.isHittable { app.swipeUp() }
        list.tap()
        tap("Avoid a street")
        find("Rue de Rivoli", "Rue de Rivoli")
        XCTAssertTrue(app.switches["Avoid Rue de Rivoli"].waitForExistence(timeout: 15))
        picture("18-avoided")
        tap("When to avoid Rue de Rivoli")
        flip("Always")
        sleep(1)
        picture("18b-when-avoided")
        tap("Save")
        XCTAssertTrue(app.switches["Avoid Rue de Rivoli"].waitForExistence(timeout: 5))
        tap("When to avoid Rue de Rivoli")
        flip("Always")
        tap("Save")
        app.navigationBars.buttons.firstMatch.tap()
        tap("Close")

        tap("Home")
        allowLocation()
        tap("Not now")
        XCTAssertTrue(app.buttons["Start"].waitForExistence(timeout: 20))
        sleep(4)
        picture("19-routes-home")
        tap("Add a stop")
        find("Musée du Louvre", "Louvre")
        XCTAssertTrue(sees("More options for Musée du Louvre"))
        sleep(3)
        picture("20-with-a-stop")
        tap("Close")

        app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3)).press(forDuration: 1.2)
        XCTAssertTrue(app.buttons["Never take me through here"].waitForExistence(timeout: 5))
        picture("21-pressed-place")
    }

    /// Made-up car parks near a museum: one is looked at on the map, and the trip then ends there.
    func testACarParkNearTheDestinationEndsTheTrip() throws {
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 48.8590, longitude: 2.2934))
        app.launchEnvironment["DW_ANSWERS"] = try answers([
            "route": "route", "places": "places", "interpreter": "parking",
        ])
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        tap("Where to?")
        find("Musée du Louvre", "Louvre")
        allowLocation()
        tap("Not now")
        tap("Search the route")
        XCTAssertTrue(app.buttons["Food"].waitForExistence(timeout: 10))
        sleep(1)
        picture("32-search-the-route")
        // The list, and not the panel under it, which offers the same.
        app.collectionViews.buttons["Park near the destination"].firstMatch.tap()
        XCTAssertTrue(sees("Carrousel Garage"))
        sleep(1)
        XCTAssertFalse(sees("nearby_", within: 1))
        picture("33-car-parks")
        app.buttons.matching(NSPredicate(format: "label CONTAINS 'Carrousel Garage'")).firstMatch.tap()
        XCTAssertTrue(app.buttons["Park here"].waitForExistence(timeout: 10))
        sleep(4)
        picture("34-car-park-on-the-map")
        tap("Park here")
        XCTAssertTrue(app.buttons["Start"].waitForExistence(timeout: 20))
        XCTAssertTrue(sees("Carrousel Garage"))
        sleep(4)
        picture("35-trip-to-the-car-park")
        tap("Start")
        tap("Search the route")
        XCTAssertTrue(app.buttons["Food"].waitForExistence(timeout: 10))
        tap("Close")
        sleep(2)
        picture("36-search-while-driving")
    }

    /// No road is asked for: the lines are straight, or as the finger draws them.
    func testARouteIsDrawnKeptAndChanged() throws {
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 48.8590, longitude: 2.2934))
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        tap("Show where I am")
        allowLocation()
        sleep(5)
        tap("Draw route")
        flip("Follow the roads")
        touch(0.3, 0.3)
        touch(0.5, 0.2)
        touch(0.7, 0.3)
        XCTAssertTrue(sees("3 points"))
        picture("37-three-points")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2)).press(
            forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.12)))
        XCTAssertTrue(sees("Point 2 of 3"))
        // Resting on the line between two points pulls it.
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.21)).press(
            forDuration: 1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.75, dy: 0.18)))
        XCTAssertTrue(sees("4 points"))
        picture("38-a-point-moved-and-the-line-pulled")
        tap("Undo")
        XCTAssertTrue(sees("3 points"))
        flip("Draw by hand")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.7, dy: 0.3)).press(
            forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.15)))
        XCTAssertTrue(sees("4 points"))
        picture("39-drawn-by-hand")
        tap("Save")
        let name = app.alerts.textFields.firstMatch
        XCTAssertTrue(name.waitForExistence(timeout: 10))
        name.typeText("By the tower")
        app.alerts.buttons["Save"].tap()
        tap("Not now")
        XCTAssertTrue(app.buttons["Start"].waitForExistence(timeout: 20))
        XCTAssertTrue(sees("By the tower"))
        sleep(3)
        picture("40-the-drawn-route")
        tap("Change the route")
        XCTAssertTrue(sees("4 points"))
        sleep(3)
        picture("41-changing-it")
        // Nothing was changed, so nothing is asked.
        tap("Close")
        XCTAssertTrue(app.buttons["Start"].waitForExistence(timeout: 10))
    }

    private func touch(_ x: Double, _ y: Double) {
        app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)).tap()
        // Two touches in a row would bring the map nearer.
        sleep(1)
    }

    private func flip(_ name: String) {
        let toggle = app.switches[name].firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 10))
        // The switch is at the end of its row.
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
    }

    private func find(_ text: String, _ row: String) {
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30), "The search did not open")
        field.tap()
        field.typeText("\(text)\n")
        let place = app.buttons.matching(
            NSPredicate(format: "label CONTAINS[c] %@ AND NOT label BEGINSWITH 'More options'", row)
        ).firstMatch
        XCTAssertTrue(place.waitForExistence(timeout: 15))
        place.tap()
    }

    /// The phone is in the pocket or shows another app: the trip goes on to its end.
    /// The last position is far from the route, so only what was heard meanwhile can have arrived.
    func testATripGoesOnWhileAnotherAppIsOpen() throws {
        let line = try sampleLine()
        place(line[0], toward: line[1])
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        try openLineOfParis()
        tap("Not now")
        tap("Start")
        allowLocation()
        XCTAssertTrue(app.buttons["Stop"].waitForExistence(timeout: 20))
        XCTAssertTrue(sees("mph"))
        picture("9-real-trip")

        XCUIDevice.shared.press(.home)
        let end = line[line.count - 1]
        drive(line + Array(repeating: end, count: 5))
        XCTAssertNotEqual(app.state, .runningForeground)
        picture("10-in-the-background")
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 48.9, longitude: 2.5))
        Thread.sleep(forTimeInterval: 2)
        app.activate()
        XCTAssertTrue(sees("You have arrived"))
        picture("11-arrived")

        // First what was told at the end, then the route it was told of.
        tap("Close")
        XCTAssertTrue(app.buttons["Start"].waitForExistence(timeout: 10))
        tap("Close")
        XCTAssertTrue(app.buttons["Back to the parked car"].waitForExistence(timeout: 10))
        sleep(2)
        picture("42-parked-car")
        tap("More options")
        let trips = app.buttons["Trips"].firstMatch
        for _ in 0..<6 where !trips.isHittable { app.swipeUp() }
        trips.tap()
        XCTAssertTrue(sees("1 trip ·"))
        picture("43-trips")
    }

    /// With no route the app shows the drive, and a recorded one is a route at its end.
    func testADriveIsRecordedAsARoute() throws {
        let line = Array(try sampleLine().prefix(40))
        place(line[0], toward: line[1])
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        picture("44-first-screen")
        tap("Record route")
        allowLocation()
        tap("Not now")
        XCTAssertTrue(app.buttons["Stop"].waitForExistence(timeout: 20))
        drive(line)
        XCTAssertTrue(sees("Recording your route"))
        picture("45-recording")
        tap("Stop")
        XCTAssertTrue(sees("End this trip?"))
        app.sheets.buttons["Stop"].tap()
        XCTAssertTrue(sees("Recorded drive"))
        picture("46-recorded-route")
        // A slow simulator gives no position for a while. Such a drive is shown to be checked, and then saved.
        if !app.buttons["Start"].waitForExistence(timeout: 5) {
            XCTAssertTrue(sees("Part of the drive had no GPS signal"))
            XCTAssertTrue(app.buttons["Save"].isEnabled)
        }
    }

    /// The limit of the road is shown, and leaving the line gives a way back to it.
    func testLeavingTheLineGivesAWayBack() throws {
        app.launchEnvironment["DW_ANSWERS"] = try answers(["route": "back", "trace_attributes": "trace_attributes"])
        let line = try sampleLine()
        place(line[0], toward: line[1])
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        try openLineOfParis()
        tap("Allow")
        tap("Start")
        allowLocation()
        XCTAssertTrue(app.buttons["Stop"].waitForExistence(timeout: 20))
        drive(Array(line.prefix(6)))
        XCTAssertTrue(sees("Speed limit 19 mph"))
        picture("14-speed-limit")

        // Where the recorded way back begins, a street to the south.
        let street = CLLocation(latitude: 48.860255, longitude: 2.2999)
        drive(between(line[5], street))
        // Only a path held by the app is told like this: pointing at the route has other words.
        drive(Array(repeating: street, count: 9))
        XCTAssertTrue(sees("back to the route"))
        picture("15-way-back")
    }

    /// A route brought from elsewhere runs against the traffic: nobody starts on it before that part is
    /// gone around, and nothing of it changes before a yes.
    func testARouteAgainstTheTrafficIsGoneAround() throws {
        let folder = try answers(["route": "around", "trace_attributes": "trace_attributes"])
        let roads = URL(filePath: folder).appending(path: "trace_attributes.json")
        try turnAround("Quai des Tuileries", in: roads)
        app.launchEnvironment["DW_ANSWERS"] = folder
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        XCTAssertTrue(app.buttons["Where to?"].waitForExistence(timeout: 20))
        let file = URL(filePath: folder).appending(path: "Along the Seine.gpx")
        try FileManager.default.copyItem(at: sample, to: file)
        app.open(file)
        tap("Allow")

        XCTAssertTrue(sees("Quai des Tuileries"))
        XCTAssertFalse(app.buttons["Start"].isEnabled)
        sleep(4)
        picture("22-against-the-traffic")

        // What is known of the roads of the new line: one good street under every point of it.
        let points = Array(repeating: #"{"edge_index":0,"type":"matched"}"#, count: 294).joined(separator: ",")
        let good = #"{"use":"road","traversability":"both","forward":true,"names":["Rue de Rivoli"]}"#
        try Data(#"{"edges":[\#(good)],"matched_points":[\#(points)]}"#.utf8).write(to: roads)
        tap("Recalculate")
        XCTAssertTrue(app.buttons["As drawn"].waitForExistence(timeout: 20))
        sleep(4)
        picture("23-gone-around")
        XCTAssertTrue(app.buttons["Start"].isEnabled)
        tap("As drawn")
        sleep(4)
        picture("24-as-drawn")
        XCTAssertFalse(app.buttons["Start"].isEnabled)
    }

    /// The map of a short route comes from its server, and goes again.
    func testTheMapOfARouteIsKeptOnThePhone() throws {
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        XCTAssertTrue(app.buttons["Where to?"].waitForExistence(timeout: 20))
        let file = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: file, withIntermediateDirectories: true)
        try FileManager.default.copyItem(at: sample, to: file.appending(path: "Along the Seine.gpx"))
        app.open(file.appending(path: "Along the Seine.gpx"))
        tap("Not now")
        tap("Keep this route offline")
        // Quick to come, it may be there before the picture is taken.
        picture("25-downloading")
        XCTAssertTrue(app.buttons["Delete the offline map"].waitForExistence(timeout: 120))
        XCTAssertTrue(sees("Offline map kept"))
        picture("26-route-kept")
        tap("Close")

        tap("More options")
        let page = app.buttons["Offline maps"].firstMatch
        for _ in 0..<8 where !page.isHittable { app.swipeUp() }
        page.tap()
        XCTAssertTrue(app.buttons["Delete Eiffel Tower to the Louvre, Paris"].waitForExistence(timeout: 10))
        picture("27-offline-maps")
        tap("Delete Eiffel Tower to the Louvre, Paris")
        tap("Delete")
        XCTAssertTrue(sees("No map is kept on this device yet."))
        picture("28-no-maps")
    }

    /// An area is marked on the map over an open route, which then says that it enters it. So is a stretch.
    func testAnAreaAndAStretchAreMarkedOnTheMap() throws {
        app.launchEnvironment["DW_ANSWERS"] = Bundle(for: Self.self).resourcePath
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        XCTAssertTrue(app.buttons["Where to?"].waitForExistence(timeout: 20))
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appending(path: "Along the Seine.gpx")
        try FileManager.default.copyItem(at: sample, to: file)
        app.open(file)
        tap("Not now")
        sleep(3)

        let window = app.windows.firstMatch
        let middle = window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3))
        middle.press(forDuration: 1.2)
        tap("Avoid an area here")
        XCTAssertTrue(sees("Tap the map to place the circle."))
        app.buttons["Corners"].firstMatch.tap()
        for (dx, dy) in [(0.1, 0.14), (0.75, 0.14), (0.75, 0.42), (0.1, 0.42)] {
            window.coordinate(withNormalizedOffset: CGVector(dx: dx, dy: dy)).tap()
            sleep(1)
        }
        sleep(2)
        picture("29-area")
        XCTAssertTrue(app.buttons["Save"].isEnabled)
        tap("Save")
        XCTAssertTrue(sees("goes through an area you avoid"))
        sleep(2)
        picture("30-route-enters-it")

        // What was just told stands over the map, and is closed by a touch.
        let told = app.buttons["Added to your avoided streets and areas"].firstMatch
        if told.exists { told.tap() }
        XCTAssertTrue(told.waitForNonExistence(timeout: 10))
        // The panel has grown, and covers what was the middle of the map.
        window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2)).press(forDuration: 1.2)
        tap("Avoid a stretch from here")
        XCTAssertTrue(sees("Tap where the part ends."))
        XCTAssertFalse(app.buttons["Save"].isEnabled)
        sleep(2)
        picture("31-stretch")
        tap("Close")
        XCTAssertTrue(app.buttons["Start"].waitForExistence(timeout: 10))
    }

    /// Two lines of one file become two routes, which go in a folder, are compared, shared and planned.
    func testRoutesAreKeptInAFolderComparedSharedAndPlanned() throws {
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        XCTAssertTrue(app.buttons["Where to?"].waitForExistence(timeout: 20))
        let file = FileManager.default.temporaryDirectory.appending(path: "Two walks.gpx")
        let lines = [("Along the river", 2.3200), ("By the gardens", 2.3250)].map { name, east in
            let points = (0..<20).map { at in
                "<trkpt lat=\"\(48.8610 - Double(at) * 0.0004)\" lon=\"\(east + Double(at) * 0.0011)\"/>"
            }
            return "<trk><name>\(name)</name><trkseg>\(points.joined())</trkseg></trk>"
        }
        try Data("<gpx version=\"1.1\">\(lines.joined())</gpx>".utf8).write(to: file)
        app.open(file)
        XCTAssertTrue(sees("This file has more than one line"))
        picture("48-which-line")
        tap("Each one as its own route")
        XCTAssertTrue(sees("2 routes added to your list"))
        app.alerts.buttons["Close"].tap()

        tap("Your routes")
        choose("Put in a folder", of: "Along the river")
        let folder = app.textFields["New folder"]
        XCTAssertTrue(folder.waitForExistence(timeout: 20))
        folder.tap()
        folder.typeText("Paris")
        picture("49-new-folder")
        tap("Save")
        XCTAssertTrue(row("Paris").waitForExistence(timeout: 20))
        XCTAssertTrue(row("Along the river").waitForExistence(timeout: 20))
        picture("50-folders")

        choose("Show as a QR code", of: "By the gardens")
        XCTAssertTrue(sees("Read it with the camera"))
        picture("51-qr-code")
        tap("Close")

        choose("Compare with another", of: "By the gardens")
        XCTAssertTrue(sees("Which other route?"))
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Along the river'"))
            .allElementsBoundByIndex.last { $0.isHittable }?.tap()
        XCTAssertTrue(app.buttons["Open Along the river"].waitForExistence(timeout: 20))
        sleep(4)
        picture("52-compared")
        tap("Close")

        tap("More options")
        let plans = app.buttons["Planned drives"].firstMatch
        for _ in 0..<6 where !(plans.exists && plans.isHittable) { app.swipeUp() }
        tap("Planned drives")
        tap("Plan a drive")
        tap("By the gardens")
        XCTAssertTrue(app.buttons["Save"].waitForExistence(timeout: 20))
        picture("53-plan-a-drive")
        tap("Save")
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow"]
        if allow.waitForExistence(timeout: 20) { allow.tap() }
        XCTAssertTrue(sees("Leave: "))
        picture("54-planned-drives")
    }

    /// A row of a list. The first screen, under it, can have a button of the same name.
    private func row(_ name: String) -> XCUIElement {
        app.collectionViews.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
    }

    /// Something of the menu a route of the list has under a long press.
    private func choose(_ action: String, of route: String) {
        let row = row(route)
        XCTAssertTrue(row.waitForExistence(timeout: 20), "No route: \(route)")
        row.press(forDuration: 1.2)
        tap(action)
    }

    /// Makes a street of a recorded answer one way, against the line.
    private func turnAround(_ street: String, in file: URL) throws {
        var answer = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
        let edges = try XCTUnwrap(answer["edges"] as? [[String: Any]])
        answer["edges"] = edges.map { edge in
            guard (edge["names"] as? [String])?.contains(street) == true else { return edge }
            return edge.merging(["forward": false, "traversability": "forward"]) { $1 }
        }
        try JSONSerialization.data(withJSONObject: answer).write(to: file)
    }

    /// A folder with recorded answers under the names the app asks for.
    private func answers(_ names: [String: String]) throws -> String {
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for (name, recorded) in names {
            let file = try XCTUnwrap(Bundle(for: Self.self).url(forResource: recorded, withExtension: "json"))
            try FileManager.default.copyItem(at: file, to: folder.appending(path: "\(name).json"))
        }
        return folder.path
    }

    private func drive(_ line: [CLLocation]) {
        for (from, to) in zip(line, line.dropFirst()) {
            place(from, toward: to)
            Thread.sleep(forTimeInterval: 1)
        }
    }

    private static let metersPerSecond = 30.0

    private func place(_ here: CLLocation, toward next: CLLocation, speed: Double = metersPerSecond) {
        let north = next.coordinate.latitude - here.coordinate.latitude
        let squeeze = cos(here.coordinate.latitude * .pi / 180)
        let east = (next.coordinate.longitude - here.coordinate.longitude) * squeeze
        let course = (atan2(east, north) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
        XCUIDevice.shared.location = XCUILocation(
            location: CLLocation(
                coordinate: here.coordinate, altitude: 35, horizontalAccuracy: 5, verticalAccuracy: 5, course: course,
                speed: speed, timestamp: Date()))
    }

    /// The sample trip, one place for each second of it.
    /// The line of the sample trip as a file of the driver: the sample itself is only simulated.
    private func openLineOfParis() throws {
        XCTAssertTrue(app.buttons["Where to?"].waitForExistence(timeout: 20))
        let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appending(path: "Along the Seine.gpx")
        try FileManager.default.copyItem(at: sample, to: file)
        app.open(file)
    }

    private var sample: URL {
        URL(filePath: #filePath).deletingLastPathComponent()
            .appending(path: "../../android/app/src/main/assets/samples/paris.gpx").standardized
    }

    private func sampleLine() throws -> [CLLocation] {
        let text = try String(contentsOf: sample, encoding: .utf8)
        let corners = text.matches(of: /<trkpt lat="([-0-9.]+)" lon="([-0-9.]+)"/).compactMap { found in
            zip2(Double(found.1), Double(found.2)).map { CLLocation(latitude: $0, longitude: $1) }
        }
        XCTAssertGreaterThan(corners.count, 1)
        var line = [corners[0]]
        for corner in corners.dropFirst() { line += between(line[line.count - 1], corner).dropFirst() }
        return line + [corners[corners.count - 1]]
    }

    /// From a place towards another, one place for each second. The last is less than a second away from it.
    private func between(_ from: CLLocation, _ to: CLLocation, every meters: Double = metersPerSecond) -> [CLLocation] {
        var line = [from]
        while let last = line.last, last.distance(from: to) > meters {
            let share = meters / last.distance(from: to)
            let (a, b) = (last.coordinate, to.coordinate)
            line.append(
                CLLocation(
                    latitude: a.latitude + (b.latitude - a.latitude) * share,
                    longitude: a.longitude + (b.longitude - a.longitude) * share))
        }
        return line
    }

    private func zip2(_ a: Double?, _ b: Double?) -> (Double, Double)? {
        guard let a, let b else { return nil }
        return (a, b)
    }

    /// Heavy rain on a way that floods, rest stops, a place marked while driving and a road seen closed.
    func testWhatIsAheadIsShownAndMarked() throws {
        let here = CLLocation(latitude: 48.8590, longitude: 2.2934)
        XCUIDevice.shared.location = XCUILocation(location: here)
        let folder = try answers(["route": "route", "places": "places", "flood": "flood"])
        func write(_ text: String, _ name: String) throws {
            try Data(text.utf8).write(to: URL(filePath: folder).appending(path: "\(name).json"))
        }
        let hourly =
            #"{"hourly":{"time":[HOURS],"weather_code":[65,65,65,65],"wind_gusts_10m":[10,10,10,10],"#
            + #""visibility":[24000,24000,24000,24000]}}"#
        try write("[\(hourly),\(hourly)]", "forecast")
        try write(
            #"{"elements":[{"type":"node","id":1,"lat":48.86262,"lon":2.31867,"tags":{"highway":"rest_area"}},"#
                + #"{"type":"node","id":2,"lat":48.8609,"lon":2.3300,"tags":{"amenity":"toilets","opening_hours":"24/7"}}]}"#,
            "interpreter")
        app.launchEnvironment["DW_ANSWERS"] = folder
        launch("en-US", ["-agreed", "4", "-lookups", "ask", "-weatherAhead", "YES"])
        tap("Where to?")
        find("Musée du Louvre", "Louvre")
        allowLocation()
        tap("Allow")
        XCTAssertTrue(app.buttons["Start"].waitForExistence(timeout: 30))
        XCTAssertTrue(sees("Heavy rain, a storm"), "What floods on the route is not told")
        sleep(4)
        picture("55-rain-and-floods")
        tap("Weather on the way")
        XCTAssertTrue(sees("Weather data by"), "The weather of the route is not told")
        sleep(1)
        picture("55b-weather")
        tap("Search the route")
        XCTAssertTrue(app.buttons["Food"].waitForExistence(timeout: 10))
        app.collectionViews.buttons["Rest stops"].firstMatch.tap()
        XCTAssertTrue(sees("Rest area"))
        sleep(1)
        picture("56-rest-stops")
        tap("Close")
        tap("Start")
        XCTAssertTrue(app.buttons["Stop"].waitForExistence(timeout: 20))
        // Along the street: beside it the app is not sure of the place, and marks nothing.
        let road = between(here, CLLocation(latitude: 48.860123, longitude: 2.295024))
        drive(Array(road.prefix(8)))
        picture("57-driving-into-the-rain")
        // A moving car that goes silent is guessed forward after two seconds, and no guess is marked: it stands.
        let end = road[road.count - 2]
        let corner = CLLocation(latitude: 48.860123, longitude: 2.295024)
        let standing = between(end, corner, every: 1)
        place(standing[1], toward: corner, speed: 0)
        tap("Mark an alert here")
        XCTAssertTrue(app.buttons["Hole"].waitForExistence(timeout: 5))
        picture("58-what-to-mark")
        tap("Hole")
        XCTAssertTrue(sees("Hole marked. Undo"), "The mark cannot be taken back")
        picture("59-marked")
        place(standing[2], toward: corner, speed: 0)
        tap("Road closed ahead")
        tap("Yes, closed")
        // Every recorded way goes through it: the driver is told so, and the route stays.
        XCTAssertTrue(sees("the closure"), "Nothing is said of the closed road")
        picture("60-road-closed")
    }

    /// What a trip costs, the tolls on it and where an electric car has to charge.
    func testTheCostAndTheChargeOfARouteAreShown() throws {
        XCUIDevice.shared.location = XCUILocation(location: CLLocation(latitude: 48.8590, longitude: 2.2934))
        let folder = try answers(["route": "route", "places": "places"])
        try Data(
            (#"{"elements":[{"type":"node","id":1,"lat":48.86262,"lon":2.31867,"tags":{"barrier":"toll_booth","#
                + #""charge":"4.50 EUR"}},{"type":"node","id":2,"lat":48.8627,"lon":2.3185,"tags":{"#
                + #""amenity":"charging_station","name":"Blue Plug","socket:type2_combo":"2","#
                + #""socket:type2_combo:output":"50 kW"}}]}"#).utf8
        ).write(to: URL(filePath: folder).appending(path: "interpreter.json"))
        app.launchEnvironment["DW_ANSWERS"] = folder
        launch("en-US", ["-agreed", "4", "-lookups", "ask"])
        tap("More options")
        scrollTo(app.buttons["Electric vehicle"].firstMatch)
        tap("Electric vehicle")
        flip("My vehicle is electric")
        // Enough for a part of the way only.
        for (name, number) in [("Battery", "4"), ("Consumption", "100"), ("Fastest charging", "50")] {
            let field = app.textFields.matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
            XCTAssertTrue(field.waitForExistence(timeout: 10), "No field: \(name)")
            field.tap()
            field.typeText(number)
        }
        sleep(1)
        picture("61-electric-car")
        XCTAssertFalse(sees("Without them the battery", within: 1), "What was typed was not taken")
        app.navigationBars.buttons.firstMatch.tap()
        tap("Close")
        tap("Where to?")
        find("Musée du Louvre", "Louvre")
        allowLocation()
        tap("Allow")
        XCTAssertTrue(app.buttons["Start"].waitForExistence(timeout: 30))
        XCTAssertTrue(sees("attery"), "Nothing is said of the battery")
        sleep(3)
        picture("62-costs-on-the-route")
        scrollTo(app.buttons["Details"].firstMatch)
        tap("Details")
        let cost = row("Cost per mile")
        XCTAssertTrue(cost.waitForExistence(timeout: 10))
        cost.tap()
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText("0.25")
        picture("63-cost-per-mile")
        tap("Save")
        XCTAssertTrue(sees("Fuel or energy"), "The cost of the trip is not told")
        XCTAssertTrue(sees("4.50"), "The toll is not told")
        sleep(1)
        picture("64-details")
        let chargers = app.buttons["Find chargers on the way"].firstMatch
        scrollTo(chargers)
        chargers.tap()
        XCTAssertTrue(sees("Blue Plug"), "The charger on the way is not told")
        sleep(1)
        picture("65-charging-stops")
    }

    private func scrollTo(_ element: XCUIElement) {
        for _ in 0..<12 where !(element.exists && element.isHittable) { app.swipeUp() }
        XCTAssertTrue(element.exists, "Not found by scrolling")
    }

    /// A simulator hears nothing, so what the driver says is given to the app, one line for each time it listens.
    func testTheAppIsToldWhatToDoByVoice() {
        app.launchEnvironment["DW_SAID"] = ["sing a song", "menu", "pause"].joined(separator: "\n")
        app.resetAuthorizationStatus(for: .microphone)
        launch("en-US", ["-agreed", "4", "-lookups", "NO"])
        tap("Say a command")
        XCTAssertTrue(sees("That is not a command I know"))
        picture("66-not-understood")
        app.buttons.matching(identifier: "Say a command").allElementsBoundByIndex.last?.tap()
        let voice = app.buttons["Voice to hear"].firstMatch
        XCTAssertTrue(voice.waitForExistence(timeout: 20), "The menu did not open")
        voice.tap()
        XCTAssertTrue(app.buttons["Import a voice"].waitForExistence(timeout: 10))
        sleep(2)
        picture("67-voices")
        tap("Import a voice")
        XCTAssertTrue(app.alerts["Voice from someone else"].waitForExistence(timeout: 10))
        app.alerts.buttons["Cancel"].tap()
        tap("Record my voice")
        let asked = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow"]
        if asked.waitForExistence(timeout: 10) { asked.tap() }
        XCTAssertTrue(app.buttons["Record"].waitForExistence(timeout: 10), "There is nothing to record")
        sleep(1)
        picture("68-record-a-voice")
        app.buttons.matching(identifier: "Close").allElementsBoundByIndex.last { $0.isHittable }?.tap()
        app.navigationBars["Voice"].buttons.firstMatch.tap()
        tap("Close")
        tap("See a simulated trip")
        tap("Simulate route")
        XCTAssertTrue(app.staticTexts["Simulation"].waitForExistence(timeout: 20))
        sleep(2)
        picture("69-microphone-on-a-trip")
        tap("Say a command")
        XCTAssertTrue(sees("Guidance paused"), "The trip was not paused by voice")
        picture("70-paused-by-voice")
        tap("Stop")
    }

    /// Nothing leaves the phone here: what would go to a server of the driver is turned down before.
    func testBackupTrackerCalendarAndReportAreReached() {
        launch("en-US", ["-agreed", "4", "-lookups", "NO"])
        tap("More options")
        func open(_ page: String) {
            let link = app.buttons[page].firstMatch
            scrollTo(link)
            link.tap()
        }
        func type(_ text: String, in name: String) {
            let field = app.textFields[name].firstMatch
            scrollTo(field)
            field.tap()
            field.typeText(text)
        }
        open("Backup")
        type("http://example.org/folder", in: "Address of the folder (https)")
        picture("71-backup")
        scrollTo(app.buttons["Connect"].firstMatch)
        tap("Connect")
        XCTAssertTrue(sees("The address must start with https"), "An address that is not safe was taken")
        picture("72-own-server")
        app.navigationBars["Backup"].buttons.firstMatch.tap()
        open("Locate my vehicle")
        XCTAssertTrue(app.textFields["Traccar server address"].waitForExistence(timeout: 10))
        picture("73-tracker")
        app.navigationBars["Locate my vehicle"].buttons.firstMatch.tap()
        open("Planned drives")
        XCTAssertTrue(app.switches["Drives from the calendar"].waitForExistence(timeout: 10))
        picture("74-calendar")
        app.navigationBars["Planned drives"].buttons.firstMatch.tap()
        open("Report a bug in the app")
        XCTAssertTrue(sees("Drawnway version"), "The report says nothing of the app")
        picture("75-bug-report")
    }

    /// What the widget opens. Home is not set, so the app asks for it instead of a route.
    func testTheWidgetLeadsToTheSearch() throws {
        launch("en-US", ["-agreed", "4", "-lookups", "NO"])
        XCTAssertTrue(app.buttons["Where to?"].waitForExistence(timeout: 20))
        app.open(try XCTUnwrap(URL(string: "drawnway://go/home")))
        XCTAssertTrue(app.searchFields.firstMatch.waitForExistence(timeout: 20), "The widget opened nothing")
        sleep(1)
        picture("76-home-from-the-widget")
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
