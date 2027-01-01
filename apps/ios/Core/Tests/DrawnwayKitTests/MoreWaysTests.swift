import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

/// A town with as many streets side by side as are asked for. The plain way crosses a large road without
/// a light, and the others cross it with one.
actor Grid {
    private(set) var asked: [(path: String, body: String)] = []
    private var meanwhile: (@Sendable (String) async -> Void)?

    nonisolated var service: RoadService { RoadService(between: 0) { await self.answer($0) } }
    func before(_ meanwhile: (@Sendable (String) async -> Void)?) { self.meanwhile = meanwhile }

    private func answer(_ request: URLRequest) async -> (Data, Int) {
        let (path, bytes) = (request.url?.lastPathComponent ?? "", request.httpBody ?? Data())
        asked.append((path, String(decoding: bytes, as: UTF8.self)))
        await meanwhile?(path)
        let body = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any] ?? [:]
        if path == "trace_attributes" {
            let line = body["shape"] as? [[String: Double]] ?? []
            return (Self.roads(line.count, lit: line.contains { $0["lon"] != 2.35 }), 200)
        }
        let met = (body["linear_cost_factors"] as? [Any])?.count ?? 0
        return (Data(Self.trip(body["exclude_locations"] == nil ? met : 9).utf8), 200)
    }

    private static func trip(_ street: Int) -> String {
        let east = 2.35 + Double(street) * 0.002
        let line = street == 0 ? [] : [(48.85, east), (48.87, east)]
        let shape = Services.shape([(48.85, 2.35)] + line + [(48.87, 2.35)])
        let time = 300 + street
        return """
            {"trip":{"legs":[{"shape":"\(shape)","summary":{"time":\(time),"length":2.5}}],
            "summary":{"time":\(time),"length":2.5}}}
            """
    }

    /// The first third of the line leads to the large road, and the second to a light: a map
    /// with no light at all is one that does not know them.
    private static func roads(_ points: Int, lit: Bool) -> Data {
        let others = [90.0, 270.0].map {
            ["begin_heading": $0, "driveability": "both", "road_class": "secondary", "use": "road"] as [String: Any]
        }
        let edges = [(others, lit), ([], true), ([], false)].map { others, lit -> [String: Any] in
            [
                "road_class": "residential", "use": "road", "length": 0.74, "begin_heading": 0, "end_heading": 0,
                "end_node": ["intersecting_edges": others, "traffic_signal": lit] as [String: Any],
            ]
        }
        let matched = (0..<points).map { at -> [String: Any] in
            let along = Double(at) / Double(max(points - 1, 1)) * 3
            return [
                "type": "matched", "edge_index": min(Int(along), 2), "distance_from_trace_point": 1,
                "distance_along_edge": along - Double(min(Int(along), 2)),
            ]
        }
        return (try? JSONSerialization.data(withJSONObject: ["edges": edges, "matched_points": matched])) ?? Data()
    }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct MoreWaysTests {
    private let corner = Corner()
    private let grid = Grid()
    private let museum = FoundPlace(
        name: "Museum", detail: "", point: Point(lat: 48.87, lng: 2.35), awayM: nil, isStreet: false, approximate: false
    )

    private func model(_ change: (Settings) -> Void = { _ in }) throws -> DriveModel {
        let positions = NoPositions()
        positions.place = Point(lat: 48.85, lng: 2.35)
        let settings = corner.settings
        settings.agree()
        settings.lookups = true
        change(settings)
        return try corner.model(settings, positions: positions, service: grid.service)
    }

    @Test func otherWaysAreFoundAndTheOneWithTheLightsIsShown() async throws {
        let model = try model()
        await model.routes(to: museum)
        #expect(model.planner.ways.count == 1 && model.planner.looking)
        let plain = try #require(model.route?.file)
        await model.planner.lookedFurther()
        await model.opened()
        let ways = model.planner.ways
        #expect((5...MoreWays.mostShown).contains(ways.count) && !model.planner.looking)
        #expect(Set(ways.map(\.choice.gpx)).count == ways.count && Set(ways.map(\.id)).count == ways.count)
        #expect(ways.first { $0.choice.gpx == plain }?.unlit == 1)
        #expect(ways.first?.unlit == 0 && model.planner.chosen == ways.first?.id)
        #expect(model.route?.file == ways.first?.choice.gpx && model.route?.file != plain)
    }

    @Test func theWayTheDriverPickedStays() async throws {
        let model = try model()
        await model.routes(to: museum)
        let plain = try #require(model.planner.way)
        // Picked while the others are looked for.
        await model.choose(plain)
        await model.planner.lookedFurther()
        await model.opened()
        #expect(model.planner.ways.count > 1 && model.planner.chosen == plain.id)
        #expect(model.route?.file == plain.choice.gpx)
    }

    @Test func nothingMoreIsAskedWithoutAYes() async throws {
        for change: (Settings) -> Void in [{ $0.lookups = nil }, { $0.lookups = false }, { $0.unlitCounts = false }] {
            let model = try model(change)
            await model.routes(to: museum)
            await model.planner.lookedFurther()
            #expect(model.planner.ways.count == 1)
        }
        let asked = await grid.asked
        #expect(asked.filter { $0.path == "route" }.count == 3)
        // The one for the speed limits is another question.
        #expect(!asked.contains { $0.body.contains("edge.lane_count") && $0.body.contains("driveability") })
    }

    /// The trip goes on with the line it began with.
    @Test func aStartEndsTheSearch() async throws {
        let model = try model()
        await model.routes(to: museum)
        await model.planner.lookedFurther()
        model.closeRoute()
        // Once more, with the answer held until the trip is under way.
        let (reached, reach) = AsyncStream.makeStream(of: Void.self)
        let (open, release) = AsyncStream.makeStream(of: Void.self)
        await grid.before { path in
            guard path == "trace_attributes" else { return }
            reach.yield()
            for await _ in open {}
        }
        await model.routes(to: museum)
        let plain = try #require(model.route?.file)
        for await _ in reached { break }
        let search = Task { await model.planner.lookedFurther() }
        await Task.yield()
        await model.go()
        release.finish()
        await search.value
        #expect(model.driving && !model.planner.looking && model.route?.file == plain)
    }

    /// The check of the roads under the route takes its time, and the search may come to its end meanwhile.
    @Test func aStartIsNotLostWhenTheSearchEndsMeanwhile() async throws {
        let model = try model()
        await model.routes(to: museum)
        let plain = try #require(model.route?.file)
        async let going: Void = model.go()
        for _ in 0..<50 { await Task.yield() }
        await model.planner.lookedFurther()
        await going
        #expect(model.driving && model.route?.file == plain)
    }

    @Test func aYesTakenBackEndsTheSearchAndOneThatComesLateBeginsIt() async throws {
        for turnOff: (Settings) -> Void in [{ $0.lookups = false }, { $0.unlitCounts = false }] {
            let model = try model()
            await model.routes(to: museum)
            turnOff(model.settings)
            #expect(!model.planner.looking)
            await model.planner.lookedFurther()
            #expect(model.planner.ways.count == 1)
        }
        let model = try model { ($0.lookups, $0.unlitCounts) = (nil, true) }
        await model.routes(to: museum)
        #expect(!model.planner.looking)
        // The question is asked once the route is there.
        model.allowLookups(true)
        await model.planner.lookedFurther()
        #expect(model.planner.ways.count > 1)
        let asked = await grid.asked.count
        model.lookFurther()
        await model.planner.lookedFurther()
        #expect(await grid.asked.count == asked)
    }

    @Test func nothingIsLeftOfASearchWhoseRouteWasClosed() async throws {
        let model = try model()
        await model.routes(to: museum)
        model.closeRoute()
        await model.planner.lookedFurther()
        await model.opened()
        #expect(model.route == nil && model.planner.ways.isEmpty && !model.planner.looking)
    }

    /// Off the fast roads is not what was asked for then. A trip with stops has no other ways.
    @Test(arguments: [true, false]) func theFastestAndATripWithStopsAreAskedForAsTheyAre(_ fastest: Bool) async throws {
        let model = try model { $0.fastest = fastest }
        await model.routes(to: museum)
        await model.planner.lookedFurther()
        await model.opened()
        let first = await grid.asked.filter { $0.path == "route" }.dropFirst().map(\.body)
        // Every other question of the fastest is for a way beside those met.
        #expect(!first.isEmpty && first.allSatisfy { $0.contains("linear_cost_factors") } == fastest)
        var stop = museum
        stop.point = Point(lat: 48.86, lng: 2.35)
        await model.addStop(stop)
        let before = await grid.asked.count
        await model.planner.lookedFurther()
        let after = await grid.asked.dropFirst(before)
        #expect(model.plan?.stops.count == 1 && !after.contains { $0.body.contains("linear_cost_factors") })
    }

    /// A tap on Start in the car just as more ways come is not lost.
    @Test func theCarStartsAWayOfAnOfferThatGrew() async throws {
        let model = try model()
        await model.routes(to: museum)
        guard case .offer(let offer) = model.carFace else { throw CancellationError() }
        await model.planner.lookedFurther()
        await model.opened()
        await model.carStart(offer.chosen, of: offer)
        #expect(model.driving && model.route?.info.geometry.count == 2)
    }
}
