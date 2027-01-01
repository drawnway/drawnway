import DrawnwayCore
import Foundation

/// The path back to the line, asked for one request at a time: when the core says it is due, or on
/// a tap. How often is the core's to say. The line itself never changes: this only leads to it.
@MainActor @Observable
final class WayBack {
    enum Problem {
        case offline, service, noWay

        init(_ trouble: RoadProblem) {
            self =
                switch trouble {
                case .unreachable: .offline
                case .refused, .nothing: .service
                case .noWay, .noRoad, .tooFar, .noWayAround: .noWay
                }
        }

        var text: String {
            switch self {
            case .offline: L("way_back_offline")
            case .service: L("way_back_service_error")
            case .noWay: L("way_back_none")
            }
        }
    }

    /// Drawn only while the core holds it, which the drive tells.
    private(set) var path: [Point] = []
    private(set) var asking = false
    private(set) var problem: Problem?

    /// Takes what the core answered besides the path.
    @ObservationIgnored var handOn: (Update) -> Void = { _ in }
    /// Told the names of what the driver avoids that the path goes through all the same.
    @ObservationIgnored var enters: ([String]) -> Void = { _ in }
    /// Calculates a route again for a driver who left it. Nothing once the trip is on the new one.
    @ObservationIgnored var calculateAgain: () async -> Problem? = { .noWay }
    /// Whether the route is one to calculate again: only the core tells. A drawn line never is.
    @ObservationIgnored var reroutes: () -> Bool = { false }
    @ObservationIgnored private let core: Core
    @ObservationIgnored private let service: RoadService
    @ObservationIgnored private let now: () -> UInt64
    @ObservationIgnored private let options: () -> RouteOptions
    /// What the driver avoids.
    @ObservationIgnored private let off: () -> KeptOff
    @ObservationIgnored private let avoided: () -> [RefusedEntry]
    /// The roads seen closed, which no way back goes through.
    @ObservationIgnored private let closed: () -> [Point]
    /// What is asked instead of the way back to the line: the way to a charger, or nothing.
    @ObservationIgnored var instead: (String) -> String? = { $0 }
    /// The driver is headed somewhere else than the line.
    @ObservationIgnored var detours: () -> Bool = { false }
    /// Keeps a request off the areas and parts of streets as well.
    @ObservationIgnored private let keepOff: (String) -> String
    /// What was told of already on this way back.
    @ObservationIgnored private var entered: [String] = []
    /// The driver tapped, before the request under way or during it: they are told how it ends.
    @ObservationIgnored private var awaited = false
    @ObservationIgnored private var work: Task<Void, Never>?

    /// How long a second request may take. The driver goes on meanwhile.
    private static let secondAsk: Duration = .seconds(4)

    init(
        core: Core, service: RoadService, now: @escaping () -> UInt64, options: @escaping () -> RouteOptions,
        off: @escaping () -> KeptOff, closed: @escaping () -> [Point],
        avoided: @escaping () -> [RefusedEntry], keepOff: @escaping (String) -> String
    ) {
        self.core = core
        self.service = service
        self.now = now
        self.options = options
        self.off = off
        self.closed = closed
        self.avoided = avoided
        self.keepOff = keepOff
    }

    func ask() { start(tapped: true) }

    /// Asks for the way to somewhere else than before: an answer still on its way would lead to the old place.
    func askAnew() {
        drop()
        ask()
    }

    /// Nobody waits for the way asked for any more.
    func drop() {
        guard asking else { return }
        work?.cancel()
        (asking, awaited) = (false, false)
        handOn(core.wayBackFailed(nowMs: now()))
    }

    /// Called when the core says a request is due.
    func askByItself() { start(tapped: false) }

    func dismiss() { problem = nil }

    /// Ends when nothing is asked any more.
    func ended() async { await work?.value }

    /// The trip is over.
    func end() {
        work?.cancel()
        path = []
        entered = []
        asking = false
        awaited = false
        problem = nil
    }

    private func start(tapped: Bool) {
        awaited = tapped || (asking && awaited)
        guard !asking else { return }
        asking = true
        problem = nil
        work = Task { [weak self] in await self?.answer() }
    }

    private func answer() async {
        handOn(core.wayBackAsked(nowMs: now()))
        let found = reroutes() ? await newRoute() : await pathBack()
        // Another trip may have begun: what it shows is not this one's to change.
        guard !Task.isCancelled else { return }
        asking = false
        switch found {
        case .success(let path): self.path = path
        case .failure(let trouble):
            // Nobody waits for a request made by itself: what went wrong is told on a tap only.
            if awaited { problem = trouble.problem }
            handOn(core.wayBackFailed(nowMs: now()))
        }
    }

    /// No path. With no problem when nobody needs one any more.
    private struct Nothing: Error {
        let problem: Problem?
    }

    private func newRoute() async -> Result<[Point], Nothing> {
        if let problem = await calculateAgain() { return .failure(Nothing(problem: problem)) }
        return .success([])
    }

    private func pathBack() async -> Result<[Point], Nothing> {
        guard let body = request(past: nil) else {
            // On the line there is nothing to lead back from: that is no trouble.
            return .failure(Nothing(problem: isAway ? .noWay : nil))
        }
        do {
            let first = try await firstAnswer(body)
            let on = await places(on: first)
            var better = await withNoLoop(first)
            var onBetter: [String] = []
            if let other = better {
                onBetter = await places(on: other)
                // A way with no loop is not worth a street the driver avoids.
                if !Set(onBetter).isSubset(of: on) { better = nil }
            }
            try Task.checkCancellation()
            let taken =
                if let better {
                    try core.takeEitherWayBack(answer: first, past: better, nowMs: now())
                } else {
                    try core.takeWayBack(answer: first, nowMs: now())
                }
            handOn(taken.update)
            if !taken.path.isEmpty {
                let onTaken = taken.past ? onBetter : on
                if onTaken != entered, !onTaken.isEmpty { enters(onTaken) }
                entered = onTaken
                return .success(taken.path)
            }
            return .failure(Nothing(problem: request(past: nil) == nil ? nil : .noWay))
        } catch let trouble as RoadProblem {
            // Back on the route, or stopped, while the answer was on its way: nobody waits for it.
            guard request(past: nil) != nil else { return .failure(Nothing(problem: nil)) }
            return .failure(Nothing(problem: Problem(trouble)))
        } catch {
            return .failure(Nothing(problem: .noWay))
        }
    }

    /// The line itself can run along a street the driver avoids, or they stand on one: then the way is through it.
    /// One more question at most keeps it off a spot: the driver is off the line meanwhile.
    private func firstAnswer(_ body: String) async throws -> Data {
        do {
            return try await InForce(entries: avoided()).route(body, rounds: 2, by: service)
        } catch let trouble as RoadProblem where trouble == .noWay || trouble == .noRoad {
            guard let through = request(past: nil, through: true), through != body else { throw trouble }
            return try await service.route(through)
        }
    }

    /// What the driver avoids along a path. The router is given points to keep off, and can come by a street
    /// between two of them.
    private func places(on answer: Data) async -> [String] {
        let entries = avoided()
        guard !entries.isEmpty else { return [] }
        let streets = off().streets
        let read = try? await Task.detached {
            let choices = try? roadChoices(
                answer: answer, name: "", stops: [], streets: streets, options: Planner.plain,
                refused: entries.partsOfStreets)
            return (try roadLeg(answer: answer), choices?.first)
        }.value
        guard let (path, choice) = read else { return [] }
        // The line of the choice is a simpler one, and can pass beside a place the path goes through.
        var found = choice?.stillAlong.map(\.street) ?? []
        if let choice { found += await Avoided.entered(by: choice, of: entries) }
        found += await Avoided.entered(by: path, of: entries)
        var names: [String] = []
        for name in found where !names.contains(name) {
            names.append(name)
        }
        return names
    }

    private var isAway: Bool {
        (try? core.wayBackRequest(options: options(), off: KeptOff(points: [], streets: []), pastM: nil))
            .flatMap { $0 } != nil
    }

    /// What to ask with. Nothing when the driver is not off a route.
    private func request(past: Double?, through: Bool = false) -> String? {
        // A street with no point keeps nothing off. It asks for the names of the roads, by which it is told.
        func named(_ name: String) -> AvoidedStreet { AvoidedStreet(name: name, points: [], missed: []) }
        var off = off()
        if through { off = KeptOff(points: closed(), streets: off.streets.map { named($0.name) }) }
        off.streets += avoided().partsOfStreets.compactMap(\.name).map(named)
        let request = (try? core.wayBackRequest(options: options(), off: off, pastM: past)).flatMap { $0 }.flatMap(
            instead)
        return through ? request : request.map(keepOff)
    }

    /// A way that goes round the block to come to the line from behind is asked for once more, to
    /// join it where it met it. Nothing when that is no better, or comes too late.
    private func withNoLoop(_ first: Data) async -> Data? {
        // A way to somewhere else does not join the line.
        guard !detours() else { return nil }
        guard let past = try? core.wayBackLoops(answer: first), let body = request(past: past) else { return nil }
        let service = service
        let second = await withTaskGroup(of: Data?.self) { group in
            group.addTask { try? await service.route(body) }
            group.addTask {
                try? await Task.sleep(for: Self.secondAsk)
                return nil
            }
            defer { group.cancelAll() }
            return await group.next() ?? nil
        }
        guard let second, (try? wayBackSparesALoop(answer: first, other: second)) == true else { return nil }
        return second
    }
}
