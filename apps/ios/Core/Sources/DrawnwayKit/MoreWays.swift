import DrawnwayCore
import Foundation

/// A route with what was counted on it, nothing where that is not known.
struct Counted: Equatable, Sendable {
    let choice: RoadChoice
    /// The spots and areas the driver avoids that it goes through.
    let enters: [String]
    /// The crossings and turns without a traffic light.
    var spots: [Point]?
    var weaves: UInt32?
    var lanes: Double?
    /// It floods least of those offered, and not just as much as all of them.
    var drier = false
    /// It floods more than the one that floods least.
    var wetter = false

    var avoids: Bool { choice.stillAlong.isEmpty && enters.isEmpty }
}

/// How much longer a way may be to have fewer crossings without a light.
enum LightDetour: String, CaseIterable {
    case short, medium, long

    var detour: Detour {
        switch self {
        case .short: .short
        case .medium: .medium
        case .long: .long
        }
    }

    var text: String {
        switch self {
        case .short: L("light_detour_short")
        case .medium: L("light_detour_medium")
        case .long: L("light_detour_long")
        }
    }
}

/// What the driver lets be looked for besides the first answer.
struct Further: Equatable, Sendable {
    /// How long a way around crossings without a light may be. Nothing when they do not matter.
    let detour: Detour?
    /// Whether the most comfortable goes first.
    let byComfort: Bool
}

/// Counts what is on the routes offered, and looks for more of them: around the crossings without a
/// light, and along other roads than those already met. It asks the service for each, and only once
/// the driver allowed online lookups.
struct MoreWays: Sendable {
    static let mostShown = 7
    /// The times other ways are asked for, one request each.
    private static let rounds = 5
    /// The times a way around crossings without a light is asked for.
    private static let tries = 3
    /// The routes one request counts: more of them are too long together.
    private static let countedAtOnce = 3

    let service: RoadService
    /// What the first answer was asked with.
    let request: String
    let name: String
    let stops: [Place]
    let streets: [AvoidedStreet]
    let entries: [RefusedEntry]
    let options: RouteOptions
    /// What the driver allows at this moment: a yes taken back counts for the next question already.
    var now: @Sendable () async -> Apart? = { nil }

    /// The routes with their counts, in the same order. Those that cannot be counted come back as they are.
    func count(_ routes: [Counted]) async throws -> [Counted] {
        let files = routes.map(\.choice.gpx)
        guard let body = roadCrossingsRequest(gpx: files),
            let answer = try await unlessFailed({ try await service.match(body) })
        else { return routes }
        let crossings = roadUnlitCrossings(answer: answer, gpx: files)
        let lanes = roadMeanLanes(answer: answer, gpx: files)
        return routes.enumerated().map { at, route in
            var route = route
            if at < crossings.count, let found = crossings[at] {
                (route.spots, route.weaves) = (found.spots, found.weaves)
            }
            if at < lanes.count { route.lanes = lanes[at] }
            return route
        }
    }

    /// `first` and the other ways found, the one to offer first at the front.
    func improved(_ first: [Counted], _ further: Further) async throws -> [Counted] {
        var met: [Counted] = []
        var best = first
        if let detour = further.detour { best = try await fewerCrossings(first, detour, met: &met) }
        // With stops the service takes no request for other ways.
        if stops.isEmpty { best = try await others(best, met: met, offFastRoads: further.byComfort) }
        try Task.checkCancellation()
        if further.byComfort {
            best = comfortOrder(choices: best.map(\.facts)).map(Int.init).filter(best.indices.contains).map { best[$0] }
        }
        return best.filter(\.avoids) + best.filter { !$0.avoids }
    }

    /// While the best has crossings without a light, a way around all those met so far is asked for.
    private func fewerCrossings(_ first: [Counted], _ detour: Detour, met: inout [Counted]) async throws -> [Counted] {
        func best(of routes: [Counted]) -> Counted? {
            let facts = routes.map { route in
                ComfortFacts(
                    timeS: route.choice.timeS, unlit: route.spots.map { UInt32($0.count) }, weaves: route.weaves)
            }
            return mostComfortableRoute(routes: facts, detour: detour).map(Int.init).flatMap {
                routes.indices.contains($0) ? routes[$0] : nil
            }
        }
        var routes = first
        var spots: [Point] = []
        var last = best(of: first)
        for _ in 0..<Self.tries {
            guard let more = last?.spots, !more.isEmpty else { break }
            spots += more
            guard let answer = try await again({ roadRequestAround(body: $0, spots: spots) }) else { break }
            let found = try await count(answer.clear)
            met += found
            routes += found
            // The next question goes around what the newest answer met, better or not.
            last = best(of: found)
        }
        guard let ahead = best(of: routes) else { return first }
        return [ahead] + first.filter { $0 != ahead }
    }

    /// `kept` and the ways different from them, out of those already `met` and of a few more questions.
    /// Each is for a way beside every one met so far. Those left out count too: a way the service is not
    /// told of comes back as its next answer, and the question is lost.
    private func others(_ kept: [Counted], met: [Counted], offFastRoads: Bool) async throws -> [Counted] {
        var offered = distinct(kept + met.filter { !kept.contains($0) }, kept: kept.count)
        var files = (kept + met).map(\.choice.gpx)
        var fresh: [Counted] = []
        for round in 0..<Self.rounds where offered.count < Self.mostShown {
            let asked = files
            let answer = try await again { body in
                (round == 0 && offFastRoads ? roadRequestOffFastRoads(body: body) : nil)
                    ?? roadRequestBeside(body: body, gpx: asked)
            }
            let new = (answer?.files ?? []).filter { !files.contains($0) }
            // The first question is of another kind than the ones after it, which may still find a way.
            if new.isEmpty, round > 0 { break }
            files += new
            let clear = answer?.clear ?? []
            fresh += clear
            offered = distinct(offered + clear, kept: offered.count)
        }
        offered = Array(offered.prefix(Self.mostShown))
        let untold = offered.filter(fresh.contains)
        var told: [Counted] = []
        for start in stride(from: 0, to: untold.count, by: Self.countedAtOnce) {
            told += try await count(Array(untold[start..<min(start + Self.countedAtOnce, untold.count)]))
        }
        return offered.filter { !fresh.contains($0) } + told
    }

    private func distinct(_ routes: [Counted], kept: Int) -> [Counted] {
        distinctWays(ways: routes.map { RoadWay(gpx: $0.choice.gpx, timeS: $0.choice.timeS) }, kept: UInt32(kept))
            .map(Int.init).filter(routes.indices.contains).map { routes[$0] }
    }

    /// The same trip, its request `written` anew. Nothing when there is nothing new to ask, or no answer.
    /// Another way through what the driver avoids would be no better, and only its file is told of.
    func again(_ written: (String) -> String?) async throws -> (clear: [Counted], files: [Data])? {
        guard let body = written(request),
            let answer = try await unlessFailed({
                try await InForce(entries: entries).route(body, rounds: 2, by: service)
            }),
            let choices = try? roadChoices(
                answer: answer, name: name, stops: stops, streets: streets, options: options,
                refused: entries.partsOfStreets)
        else { return nil }
        var clear: [Counted] = []
        for choice in choices where choice.stillAlong.isEmpty {
            if await Avoided.entered(by: choice, of: entries).isEmpty {
                clear.append(Counted(choice: choice, enters: []))
            }
        }
        return (clear, choices.map(\.gpx))
    }

    /// What is looked for here is extra: without it the driver has the routes of before.
    private func unlessFailed(_ ask: () async throws -> Data) async throws -> Data? {
        do {
            let answer = try await ask()
            try Task.checkCancellation()
            return answer
        } catch is RoadProblem {
            try Task.checkCancellation()
            return nil
        }
    }
}

extension Counted {
    /// What the core compares routes by.
    var facts: ChoiceFacts {
        ChoiceFacts(
            timeS: choice.timeS, lengthM: choice.lengthM, turns: choice.turns, hasHighway: choice.hasHighway,
            hasToll: choice.hasToll, hasFerry: choice.hasFerry, unlit: spots.map { UInt32($0.count) },
            bendsM: choice.bendsM, lanes: lanes, straight: choice.straight)
    }
}

extension Settings {
    /// What may be looked for, or nothing: without the count no line of another way may be sent, which is
    /// what the privacy page says of that switch.
    var further: Further? {
        guard lookups == true, unlitCounts else { return nil }
        return Further(detour: lightCrossings && !fastest ? lightDetour.detour : nil, byComfort: !fastest)
    }
}
