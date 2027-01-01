import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

/// The public services, answering what a test gives them and remembering what they were asked.
private actor Services {
    private(set) var asked: [URLRequest] = []
    private let places: String
    private let routes: (String, Int)

    init(places: String = Services.found, routes: (String, Int) = (Services.twoWays, 200)) {
        self.places = places
        self.routes = routes
    }

    func answer(_ request: URLRequest) -> (Data, Int) {
        asked.append(request)
        return request.httpMethod == "POST" ? (Data(routes.0.utf8), routes.1) : (Data(places.utf8), 200)
    }

    nonisolated var service: RoadService { RoadService(between: 0) { await self.answer($0) } }

    static let found = """
        {"type":"FeatureCollection","features":[{"type":"Feature",
        "geometry":{"type":"Point","coordinates":[2.35,48.87]},
        "properties":{"name":"Museum","osm_key":"tourism","osm_value":"museum","city":"Paris"}}]}
        """

    /// Straight up the street, or around the block.
    static let twoWays = """
        {"trip":{"legs":[{"shape":"\(shape([(48.85, 2.35), (48.87, 2.35)]))","summary":{"time":300,"length":2.2}}],
        "summary":{"time":300,"length":2.2}},
        "alternates":[{"trip":{"legs":[{"shape":"\(shape([(48.85, 2.35), (48.85, 2.36), (48.87, 2.36), (48.87, 2.35)]))",
        "summary":{"time":420,"length":3.7}}],"summary":{"time":420,"length":3.7}}}]}
        """

    /// A line as the router writes it.
    private static func shape(_ line: [(Double, Double)]) -> String {
        var before = (0, 0)
        return line.map { lat, lng in
            let here = (Int((lat * 1e6).rounded()), Int((lng * 1e6).rounded()))
            defer { before = here }
            return number(here.0 - before.0) + number(here.1 - before.1)
        }.joined()
    }

    private static func number(_ value: Int) -> String {
        var left = value < 0 ? ~(value << 1) : value << 1
        var text = ""
        while left >= 0x20 {
            text.unicodeScalars.append(UnicodeScalar(UInt8((left & 0x1F | 0x20) + 63)))
            left >>= 5
        }
        text.unicodeScalars.append(UnicodeScalar(UInt8(left + 63)))
        // A backslash has to be written twice in JSON.
        return text.replacingOccurrences(of: "\\", with: "\\\\")
    }
}

@MainActor
struct PlannerTests {
    private let corner = Corner()
    private let here = Point(lat: 48.85, lng: 2.35)

    private func model(_ services: Services, at place: Point? = Point(lat: 48.85, lng: 2.35)) throws -> DriveModel {
        let positions = NoPositions()
        positions.place = place
        return try corner.model(positions: positions, service: services.service)
    }

    private func toTheMuseum(_ model: DriveModel) async throws {
        model.planner.text = " museum "
        await model.search()
        await model.routes(to: try #require(model.planner.found?.first))
    }

    @Test func aPlaceIsFoundAndItsRoutesAreOffered() async throws {
        let model = try model(Services())
        try await toTheMuseum(model)
        #expect(model.planner.found?.first?.name == "Museum")
        #expect(model.planner.ways.count == 2)
        #expect(model.route?.name == "Museum")
        // Looked at only: nothing is kept yet.
        #expect(model.routes.isEmpty)
    }

    @Test func theWayChosenIsTheOneDrivenAndKept() async throws {
        let model = try model(Services())
        try await toTheMuseum(model)
        let other = try #require(model.planner.ways.first { $0.id != model.planner.chosen })
        await model.choose(other)
        #expect(abs((model.route?.info.lengthM ?? 0) - other.choice.lengthM) < 50)
        await model.go()
        #expect(model.driving)
        #expect(model.routes.map(\.name) == ["Museum"])
        model.stop()
    }

    @Test func theSamePlaceAgainDoesNotFillTheList() async throws {
        let model = try model(Services())
        for way in 0...1 {
            try await toTheMuseum(model)
            await model.choose(model.planner.ways[way])
            await model.go()
            model.stop()
        }
        #expect(model.routes.map(\.name) == ["Museum"])
    }

    @Test func aRouteOfTheDriverIsNeverReplacedByASearch() async throws {
        let model = try model(Services())
        await model.open(file: try corner.file("Museum"))
        try await toTheMuseum(model)
        await model.go()
        model.stop()
        #expect(model.routes.map(\.name).sorted() == ["Museum", "Museum (2)"])
    }

    @Test func theSearchIsToldOnlyRoughlyWhereTheDriverIs() async throws {
        let services = Services()
        let model = try model(services, at: Point(lat: 48.856789, lng: 2.351234))
        await model.start()
        model.planner.text = "C+A café"
        await model.search()
        let url = try #require(await services.asked.first?.url)
        let items = try #require(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
        #expect(items.first { $0.name == "lat" }?.value == "48.86")
        #expect(items.first { $0.name == "lon" }?.value == "2.35")
        #expect(url.absoluteString.contains("q=C%2BA%20caf%C3%A9"))
        #expect(url.host() == "photon.komoot.io")
    }

    @Test func nothingIsSearchedForNoText() async throws {
        let services = Services()
        let model = try model(services)
        model.planner.text = "   "
        await model.search()
        #expect(await services.asked.isEmpty)
    }

    @Test(arguments: [(442, RoadProblem.noWay), (171, .noRoad), (154, .tooFar), (999, .nothing)])
    func aRefusalOfTheRouterIsTold(_ code: Int, _ problem: RoadProblem) async throws {
        let model = try model(Services(routes: ("{\"error_code\":\(code)}", 400)))
        try await toTheMuseum(model)
        #expect(model.problem == problem.text)
        #expect(model.route == nil && !model.busy)
    }

    @Test func withNoPositionNothingIsAsked() async throws {
        let services = Services()
        let model = try model(services, at: nil)
        try await toTheMuseum(model)
        #expect(model.problem == L("error_no_position"))
        #expect(await services.asked.allSatisfy { $0.httpMethod != "POST" })
    }

    @Test func aServiceThatRefusedIsLeftAlone() async throws {
        let services = Services(routes: ("", 429))
        let service = services.service
        for _ in 0...1 {
            await #expect(throws: RoadProblem.refused) { try await service.route("{}") }
        }
        #expect(await services.asked.count == 1)
    }

    @Test func questionsAtOnceWaitForEachOther() async throws {
        let services = Services()
        let service = RoadService(between: 0.1) { await services.answer($0) }
        let began = ContinuousClock.now
        async let first = service.route("{}")
        async let second = service.route("{}")
        async let third = service.route("{}")
        _ = try await (first, second, third)
        #expect(ContinuousClock.now - began >= .milliseconds(190))
    }
}
