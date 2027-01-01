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
    private func leave(_ model: DriveModel, to end: () -> Bool = { false }) async throws {
        if model.route == nil { await model.open(file: try corner.file()) }
        await model.go()
        for step in 0...5 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), heading: 0) }
        for step in 0...20 { try await give(Point(lat: away.lat, lng: 2.35 + Double(step) * 0.00015), heading: 90) }
        if end() { return }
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

    /// From where the driver stands off the route to where the museum is.
    private static let again = """
        {"trip":{"legs":[{"shape":"\(Services.shape([(48.8509, 2.3530), (48.87, 2.3530), (48.87, 2.35)]))",
        "summary":{"time":200,"length":2.4}}],"summary":{"time":200,"length":2.4}}}
        """

    private func toTheMuseum(_ model: DriveModel) async throws {
        positions.place = Point(lat: 48.85, lng: 2.35)
        model.planner.text = "museum"
        await model.search()
        await model.routes(to: try #require(model.planner.found?.first))
    }

    @Test func aCalculatedRouteThatWasLeftIsCalculatedAgain() async throws {
        let services = Services()
        let settings = corner.settings
        let model = try corner.model(settings, positions: positions, service: services.service)
        try await toTheMuseum(model)
        let first = model.route?.info.load
        await services.send(Self.again)
        // The new route can be there before the last position is given.
        try await leave(model, to: { model.route?.info.load != first })
        try await wait(model) {
            model.route?.info.load != first && model.drive?.offRoute == false && !model.wayBack.asking
        }
        #expect(model.route?.info.geometry.first?.lng == 2.3530)
        #expect(model.driving && model.problem == nil)
        // It took the place of the one before, and is the one to go on with.
        #expect(model.routes.map(\.name) == ["Museum"])
        #expect(settings.underway?.route == model.routes.first?.id)
        model.stop()
    }

    @Test func aCalculatedRouteBroughtFromAFileIsNeverReplaced() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        try await toTheMuseum(model)
        let shared = try corner.file("shared")
        try #require(model.planner.way).choice.gpx.write(to: shared)
        await model.open(file: shared)
        let line = model.route?.info.geometry
        await services.send(Self.back)
        try await leave(model)
        try await wait(model) { model.drive?.wayBack == true }
        #expect(model.route?.info.geometry == line)
        model.stop()
    }

    @Test func aRequestMadeByItselfFailsInSilence() async throws {
        let services = Services(routes: ("", 500))
        let model = try corner.model(positions: positions, service: services.service)
        try await leave(model)
        try await wait(model) { await !services.asked.isEmpty && !model.wayBack.asking }
        #expect(model.wayBack.problem == nil && model.problem == nil)
        model.stop()
    }

    @Test func anAnswerAfterTheEndOfTheTripChangesNothing() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        try await toTheMuseum(model)
        let line = model.route?.info.geometry
        await services.send(Self.again)
        await services.before { _ in await model.stop() }
        try await leave(model, to: { !model.driving })
        await model.wayBack.ended()
        #expect(!model.driving && !model.wayBack.asking)
        #expect(model.route?.info.geometry == line)
    }

    @Test func theLimitsOfACalculatedRouteAreKeptWithIt() async throws {
        let settings = corner.settings
        settings.lookups = true
        let online = try corner.model(
            settings, positions: positions,
            service: RoadService(between: 0) { request in
                switch request.url?.lastPathComponent {
                case "route": (Data(Services.twoWays.utf8), 200)
                case "trace_attributes": try await Self.fifty(request)
                default: (Data(Services.found.utf8), 200)
                }
            })
        try await toTheMuseum(online)
        await online.limitsFound()
        await online.go()
        online.stop()

        let offline = try corner.model(settings, positions: positions)
        await offline.start()
        await offline.open(try #require(offline.routes.first))
        await offline.limitsFound()
        await offline.go()
        for step in 0...5 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), heading: 0) }
        #expect(offline.drive?.roadLimit?.kph == 50)
        offline.stop()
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
    private static let fiftyEverywhere = RoadService(between: 0) { try await fifty($0) }

    @Sendable private nonisolated static func fifty(_ request: URLRequest) async throws -> (Data, Int) {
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
