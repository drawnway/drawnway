import DrawnwayCore
import Foundation

/// What the routes offered are to stay out of besides the list of the driver, as far as the phone may ask.
struct Apart: Equatable, Sendable {
    /// Places that flood, while it rains hard there.
    let floods: Bool
    /// Rough places of a route may be told to the weather services.
    let places: Bool
    let zones: Bool
    /// Without the yes to the lookups nothing is asked for, and the driver is told that it is not known.
    let mayAsk: Bool
}

/// What the routes of a plan met that they were to stay out of. It is kept for the trip: a new route on the way
/// stays out of it too, and has nobody to wait for.
struct Met: Equatable, Sendable {
    /// The low emission zones another way could stay out of, by their boundaries.
    var zones: [[Point]] = []
    /// Those zones, with the roads the routes took in them.
    var zonePlaces: [FloodPlace] = []
    /// Every route goes into one of the zones, and the driver knows.
    var inZone = false
    /// Nothing when it is not known what floods.
    var floods: [FloodPlace]?

    /// The zones a line goes into, with the roads it takes there.
    static func places(of zones: [[Point]], on line: [Point], lengthM: Double) async -> [FloodPlace] {
        /// Areas in the form the core looks for along a line.
        struct Areas: Encodable {
            let name = "zones"
            let site = "https://drawnway.github.io"
            let date = "2026-01-01"
            let areas: [[[Double]]]
        }
        guard !zones.isEmpty,
            let file = try? JSONEncoder().encode(Areas(areas: zones.map { $0.map { [$0.lat, $0.lng] } }))
        else { return [] }
        let all = FloodStretch(fromM: 0, toM: lengthM)
        let found = await Task.detached { try? floodsAlong(files: [file], line: line, wet: [all]) }.value
        return found?.places.filter { !$0.driven.isEmpty } ?? []
    }
}

extension Settings {
    var apart: Apart? {
        guard avoidFloods || avoidLowEmission else { return nil }
        return Apart(floods: avoidFloods, places: weatherAhead, zones: avoidLowEmission, mayAsk: lookups == true)
    }
}

/// Why the routes offered enter a low emission zone, or may do so.
enum ZoneTrouble: Equatable {
    case endsInside, noWay, unknown

    var text: String {
        switch self {
        case .endsInside: L("low_emission_ends_inside")
        case .noWay: L("low_emission_no_way")
        case .unknown: L("low_emission_unknown")
        }
    }
}

extension Met {
    fileprivate mutating func add(_ found: [EmissionZone], on routes: [Counted]) async {
        zones = (zones + found.filter(\.avoidable).flatMap(\.outlines)).uniqued()
        for route in routes {
            zonePlaces += await Self.places(of: zones, on: route.choice.line, lengthM: route.choice.lengthM)
        }
        zonePlaces = zonePlaces.uniqued()
    }
}

extension MoreWays {
    /// A way around one thing may lead into the next one: that is looked at once more, and no further.
    private static let roundsApart = 2
    /// The routes wait no longer than this for the weather.
    private static let patience = Duration.seconds(4)

    /// The routes with what they are to stay out of looked at, the one to offer first at the front.
    /// With `asking`, other ways are asked for when none of these stays out.
    func apart(
        _ routes: [Counted], _ apart: Apart, by finder: FloodFinder, among places: [Point], asking: Bool
    ) async throws -> (routes: [Counted], trouble: ZoneTrouble?, met: Met) {
        var (offered, trouble, met) = (routes, ZoneTrouble?.none, Met())
        guard apart.mayAsk else { return (routes, apart.zones ? .unknown : nil, met) }
        if apart.zones {
            (offered, trouble) = try await outOfZones(offered, among: places, asking: asking, met: &met)
        }
        if apart.floods {
            offered = try await driestFirst(
                offered, apart, by: finder, asking: asking && trouble == nil, met: &met.floods)
        }
        return (offered, trouble, met)
    }

    // MARK: Low emission zones

    private func outOfZones(
        _ routes: [Counted], among places: [Point], asking: Bool, met: inout Met
    ) async throws -> ([Counted], ZoneTrouble?) {
        guard let zones = try await zones(on: routes, among: places) else { return (routes, .unknown) }
        await met.add(zones, on: routes)
        let clear = Self.outside(zones, routes)
        // One the trip begins or ends in is entered by every way, and says nothing of the others.
        let endsInside: ZoneTrouble? = zones.contains { !$0.avoidable } ? .endsInside : nil
        if !clear.isEmpty { return (clear, endsInside) }
        var files = routes.map(\.choice.gpx)
        for round in 0..<(asking ? Self.roundsApart : 0) {
            let (asked, entered) = (files, met.zonePlaces)
            // Off the roads that lead into the zone first. With stops the service takes no request for other ways.
            let other = try await again { body in
                let off = (try? offFloods(request: body, fromPlaces: entered)) ?? nil
                return stops.isEmpty && (round > 0 || off == nil) ? roadRequestBeside(body: body, gpx: asked) : off
            }
            guard let other, !other.clear.isEmpty else { continue }
            files += other.files
            if let zones = try await self.zones(on: other.clear, among: places) {
                await met.add(zones, on: other.clear)
                let clear = Self.outside(zones, other.clear)
                if !clear.isEmpty { return (clear, endsInside) }
            }
        }
        met.inZone = true
        return (routes, .noWay)
    }

    /// The zones the routes enter. Nothing when the map could not be asked.
    private func zones(on routes: [Counted], among places: [Point]) async throws -> [EmissionZone]? {
        guard await now()?.mayAsk == true else { return nil }
        let files = routes.map(\.choice.gpx)
        guard let query = (try? emissionZonesQuery(routes: files)) ?? nil else { return nil }
        do {
            return try await service.roads(query) { try? emissionZones(routes: files, answer: $0, places: places) }
        } catch is RoadProblem {
            try Task.checkCancellation()
            return nil
        }
    }

    /// Those that enter none of the zones that can be gone around.
    private static func outside(_ zones: [EmissionZone], _ routes: [Counted]) -> [Counted] {
        let inside = Set(zones.filter(\.avoidable).flatMap(\.routes))
        return routes.enumerated().filter { !inside.contains(UInt32($0.offset)) }.map(\.element)
    }

    // MARK: Places that flood

    /// The one that floods least goes first when the first one floods. No route offered is taken away.
    private func driestFirst(
        _ routes: [Counted], _ apart: Apart, by finder: FloodFinder, asking: Bool, met known: inout [FloodPlace]?
    ) async throws -> [Counted] {
        // What was said of them before was against others.
        let routes = routes.map { route in
            var route = route
            (route.drier, route.wetter) = (false, false)
            return route
        }
        guard let first = routes.first, let floods = await floods(on: routes, beside: nil, apart, by: finder) else {
            return routes
        }
        var ways = Array(zip(routes, floods))
        // The next question goes around what the newest answer met, better or not.
        var last = ways.first?.1
        var left = asking ? Self.roundsApart : 0
        while left > 0, last?.ahead.isEmpty == false, !ways[Self.driest(ways)].1.ahead.isEmpty {
            left -= 1
            let met = ways.flatMap(\.1.places).filter { !$0.driven.isEmpty }.uniqued()
            guard var found = try await again({ (try? offFloods(request: $0, fromPlaces: met)) ?? nil })?.clear
            else { break }
            if apart.zones, !found.isEmpty {
                // Nobody would be told that these were not looked at.
                found = try await zones(on: found, among: []).map { Self.outside($0, found) } ?? []
            }
            guard !found.isEmpty, let floods = await self.floods(on: found, beside: first, apart, by: finder) else {
                break
            }
            ways += zip(found, floods)
            last = floods.first
        }
        try Task.checkCancellation()
        known = ways.flatMap(\.1.places).filter { !$0.driven.isEmpty }.uniqued()
        var (best, least) = ways[Self.driest(ways)]
        let others = ways.filter { way in
            way.0.choice != best.choice && routes.contains { $0.choice == way.0.choice }
        }
        .map { route, floods in
            var route = route
            route.wetter = floods.floodedM > least.floodedM
            return (route, floods)
        }
        best.drier =
            others.allSatisfy { $0.1.floodedM >= least.floodedM }
            && others.contains { $0.1.floodedM > least.floodedM }
        return [best] + others.map(\.0)
    }

    private static func driest(_ ways: [(Counted, Floods)]) -> Int {
        let at = Int(driestWay(ways: ways.map { FloodedWay(seconds: $0.choice.timeS, floodedM: $1.floodedM) }))
        return ways.indices.contains(at) ? at : 0
    }

    /// What floods on each, by the weather on `first`, which was asked for already. Nothing when that is not
    /// known in time: the question goes on, and its answer serves the next one.
    private func floods(
        on routes: [Counted], beside first: Counted?, _ apart: Apart, by finder: FloodFinder
    ) async -> [Floods]? {
        let ways = ([first].compactMap(\.self) + routes).map { route in
            FloodWay(
                line: route.choice.line, seconds: route.choice.timeS > 0 ? route.choice.timeS : nil,
                lengthM: route.choice.lengthM)
        }
        guard let now = await now(), now.mayAsk else { return nil }
        let (answers, give) = AsyncStream.makeStream(of: [WayFloods]?.self, bufferingPolicy: .bufferingOldest(1))
        Task {
            give.yield(await finder.on(ways, places: now.places))
            give.finish()
        }
        let clock = Task {
            try await Task.sleep(for: Self.patience)
            give.finish()
        }
        defer { clock.cancel() }
        for await found in answers { return found.map { $0.suffix(routes.count).map(\.floods) } }
        return nil
    }
}
