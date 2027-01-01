import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

/// What the roads tell of a route under way, and the way back to it. Each test uses a route of 400 m
/// due north, and a street to the east of it.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct GuidanceTests {
    private let corner = Corner()
    private let positions = NoPositions()
    private let away = Point(lat: 48.8509, lng: 2.3530)

    private static let back = """
        {"trip":{"legs":[{"shape":"\(Services.shape([(48.8509, 2.3530), (48.8527, 2.3530), (48.8527, 2.35)]))",
        "summary":{"time":60,"length":0.4}}],"summary":{"time":60,"length":0.4}}}
        """

    /// Leaves the route by the street to the east, and stops there.
    private func leave(_ model: DriveModel) async throws {
        await model.open(file: try corner.file())
        await model.go()
        for step in 0...5 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), heading: 0) }
        for step in 0...20 { try await give(Point(lat: away.lat, lng: 2.35 + Double(step) * 0.00015), heading: 90) }
        #expect(model.drive?.offRoute == true)
    }

    private func give(_ place: Point, heading: Double) async throws {
        positions.give(place, speedMps: 10, bearingDeg: heading)
        // A second of the trip.
        try await Task.sleep(for: .milliseconds(1))
    }

    /// Stays at the end of the street until something is as expected, or the test runs out of time.
    private func wait(_ model: DriveModel, until done: () async -> Bool) async throws {
        while await !done() {
            positions.give(away, speedMps: 0, bearingDeg: 90)
            try await Task.sleep(for: .milliseconds(5))
        }
    }

    @Test func aWayBackIsAskedForByItselfAndTheRouteStaysTheSame() async throws {
        let services = Services(routes: (Self.back, 200))
        let model = try corner.model(positions: positions, service: services.service)
        try await leave(model)
        let line = model.route?.info.geometry
        try await wait(model) { model.drive?.wayBack == true && !model.wayBack.path.isEmpty }
        #expect(model.wayBack.path.last?.lng == 2.35)
        #expect(model.route?.info.geometry == line)
        model.stop()
        #expect(model.wayBack.path.isEmpty)
    }

    @Test func nothingIsAskedOfADriverWhoWantsNoWayBack() async throws {
        let services = Services(routes: (Self.back, 200))
        let settings = corner.settings
        settings.leftRoute = .never
        let model = try corner.model(settings, positions: positions, service: services.service)
        try await leave(model)
        for _ in 0..<20 { try await give(away, heading: 90) }
        #expect(await services.asked.isEmpty)
        #expect(model.drive?.wayBack == false)
        model.stop()
    }

    @Test func onlyATapIsToldThatThereIsNoWayBack() async throws {
        let services = Services(routes: ("{\"error_code\":442}", 400))
        let settings = corner.settings
        settings.leftRoute = .ask
        let model = try corner.model(settings, positions: positions, service: services.service)
        try await leave(model)
        try await wait(model) { model.drive?.wayBackOffered == true }
        #expect(await services.asked.isEmpty)
        model.wayBack.ask()
        try await wait(model) { !model.wayBack.asking }
        #expect(model.wayBack.problem?.text == L("way_back_none"))
        model.stop()
        #expect(model.wayBack.problem == nil)
    }

    @Test func theLimitOfTheRoadIsShownAndKeptForATripWithNoNetwork() async throws {
        let settings = corner.settings
        settings.lookups = true
        let online = try corner.model(
            settings, positions: positions, service: Self.fiftyEverywhere)
        try await drive(online)
        #expect(online.drive?.roadLimit?.kph == 50)
        online.stop()

        let offline = try corner.model(settings, positions: positions)
        try await drive(offline)
        #expect(offline.drive?.roadLimit?.kph == 50)
        offline.stop()
    }

    /// Every point asked about is on one street, with a limit of 50.
    private static let fiftyEverywhere = RoadService(between: 0) { request in
        let asked = String(decoding: request.httpBody ?? Data(), as: UTF8.self)
        let points = Array(repeating: "{\"edge_index\":0,\"type\":\"matched\"}", count: asked.count(of: "\"lat\""))
        let roads = """
            {"edges":[{"speed_limit":50,"surface":"paved_smooth","use":"road","begin_heading":0}],
            "matched_points":[\(points.joined(separator: ","))]}
            """
        return (Data(roads.utf8), 200)
    }

    private func drive(_ model: DriveModel) async throws {
        await model.open(file: try corner.file())
        await model.limitsFound()
        await model.go()
        for step in 0...5 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), heading: 0) }
    }

    @Test func noLineIsSentBeforeTheDriverAllowsIt() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        try await drive(model)
        #expect(await services.asked.isEmpty)
        model.stop()
    }
}

extension String {
    fileprivate func count(of part: String) -> Int { components(separatedBy: part).count - 1 }
}
