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
    /// What was told of already on this way back.
    @ObservationIgnored private var entered: [String] = []
    /// The driver tapped, before the request under way or during it: they are told how it ends.
    @ObservationIgnored private var awaited = false
    @ObservationIgnored private var work: Task<Void, Never>?

    /// How long a second request may take. The driver goes on meanwhile.
    private static let secondAsk: Duration = .seconds(4)

    init(
        core: Core, service: RoadService, now: @escaping () -> UInt64, options: @escaping () -> RouteOptions,
        off: @escaping () -> KeptOff, avoided: @escaping () -> [RefusedEntry]
    ) {
        self.core = core
        self.service = service
        self.now = now
        self.options = options
        self.off = off
        self.avoided = avoided
    }

    func ask() { start(tapped: true) }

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
        guard let body = request(past: nil) else { return .failure(Nothing(problem: .noWay)) }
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
    private func firstAnswer(_ body: String) async throws -> Data {
        do {
            return try await service.route(body)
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
        let along = try? await Task.detached {
            try roadChoices(answer: answer, name: "", stops: [], streets: streets, options: Self.plain)
                .prefix(1).flatMap(\.stillAlong).map(\.street)
        }.value
        let found = try? await Task.detached {
            let path = try roadLeg(answer: answer).map { "<trkpt lat=\"\($0.lat)\" lon=\"\($0.lng)\"/>" }.joined()
            let file = Data("<gpx version=\"1.1\"><trk><trkseg>\(path)</trkseg></trk></gpx>".utf8)
            return try routeCheckKept(bytes: file, reversed: false, limits: nil, refused: entries).problems
        }.value
        var names: [String] = []
        for street in along ?? [] where !names.contains(street) { names.append(street) }
        for problem in found ?? [] where problem.refused != nil {
            let name = entries.first { $0.id == problem.refused }?.name ?? problem.road ?? Self.unnamed(problem.kind)
            if !names.contains(name) { names.append(name) }
        }
        return names
    }

    /// Only what the answer says of its roads is read with it.
    private nonisolated static let plain = RouteOptions(
        style: .comfortable, avoidHighways: false, avoidTolls: false, vehicleKind: .car, avoidFerries: false,
        avoidUnpaved: false)

    private static func unnamed(_ kind: ProblemKind) -> String {
        switch kind {
        case .refusedStreet: L("avoided_unnamed_street")
        case .refusedArea: L("avoided_unnamed_area")
        default: L("avoided_unnamed_spot")
        }
    }

    /// What to ask with. Nothing when the driver is not off a route.
    private func request(past: Double?, through: Bool = false) -> String? {
        var off = off()
        if through {
            // A street with no point keeps nothing off. It asks for the names, by which it is told.
            off = KeptOff(
                points: [], streets: off.streets.map { AvoidedStreet(name: $0.name, points: [], missed: []) })
        }
        return try? core.wayBackRequest(options: options(), off: off, pastM: past)
    }

    /// A way that goes round the block to come to the line from behind is asked for once more, to
    /// join it where it met it. Nothing when that is no better, or comes too late.
    private func withNoLoop(_ first: Data) async -> Data? {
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
