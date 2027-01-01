import CoreLocation
import DrawnwayCore

/// How the line goes from one point to the next. The `id` tells a leg from the one that takes its place.
struct DrawnLeg: Equatable, Sendable {
    enum Way: Equatable, Sendable {
        /// `unanswered` says it is straight only because the route service was not reached: there may be a road.
        case straight(unanswered: Bool = false)
        /// To follow the roads, and not answered yet.
        case waiting
        case road([Point], seconds: Double? = nil)
        /// As the finger drew it, where the map has no road.
        case byHand([Point])
    }

    let id: Int
    var way: Way
    /// Set by the driver: no change may touch the leg or its two ends.
    var locked = false

    var isWaiting: Bool { way == .waiting }
    /// An answer may still come for it. A locked one stays as the driver left it.
    var isUnanswered: Bool { way == .straight(unanswered: true) && !locked }
    var isByHand: Bool { if case .byHand = way { true } else { false } }
}

/// A point of the route. A `stop` is a place to halt at, any other only pulls the line its way.
struct Spot: Equatable, Sendable {
    var at: Point
    var name: String?
    var stop = false
}

/// The points of the driver and the leg between each two of them: one leg less than points.
struct Trace: Equatable, Sendable {
    /// The core announces this many stops on the way. The two ends are not counted.
    static let mostStops = 8

    var spots: [Spot] = []
    var legs: [DrawnLeg] = []

    var points: [Point] { spots.map(\.at) }
    fileprivate var stopsOnTheWay: Int { spots.dropFirst().dropLast().count(where: \.stop) }
    var takesStops: Bool { stopsOnTheWay < Self.mostStops }
    /// Whether the route ends where it starts.
    var closed: Bool { spots.count > 1 && spots.first?.at == spots.last?.at }

    /// The line of each leg, both ends included. One still waiting for its road is shown straight.
    var lines: [[Point]] {
        legs.indices.map { index in
            switch legs[index].way {
            case .road(let line, _), .byHand(let line): line
            case .straight, .waiting: [spots[index].at, spots[index + 1].at]
            }
        }
    }

    var line: [Point] { joined(lines) }

    var lengthM: Double {
        let line = line
        return zip(line, line.dropFirst()).reduce(0) { $0 + $1.0.meters(to: $1.1) }
    }
}

extension Trace {
    /// What is left of it from the place where it is joined.
    fileprivate func from(_ join: RouteJoin) -> Trace? {
        let index = Int(join.leg)
        guard legs.indices.contains(index), let first = join.rest.first else { return nil }
        var leg = legs[index]
        if case .road = leg.way { leg.way = .road(join.rest) } else { leg.way = .byHand(join.rest) }
        return Trace(spots: [Spot(at: first)] + spots[(index + 1)...], legs: [leg] + legs[(index + 1)...])
    }

    /// Makes two legs one when there is no room for one more point. False when every point is a stop.
    fileprivate mutating func makeRoom(_ most: Int) -> Bool {
        guard spots.count >= most else { return true }
        guard let index = spots.indices.dropFirst().dropLast().first(where: { !spots[$0].stop }) else { return false }
        let lines = lines
        legs[index - 1].way = .byHand(joined([lines[index - 1], lines[index]]))
        legs.remove(at: index)
        spots.remove(at: index)
        return true
    }
}

/// Where one line ends the next begins: the point is there once.
func joined(_ lines: [[Point]]) -> [Point] {
    lines.reduce(into: []) { whole, line in
        for point in line where whole.last != point { whole.append(point) }
    }
}

extension Point {
    func meters(to other: Point) -> Double {
        CLLocation(latitude: lat, longitude: lng).distance(from: CLLocation(latitude: other.lat, longitude: other.lng))
    }
}

/// A leg to ask the route service for.
struct LegRequest: Equatable, Sendable {
    let id: Int
    let from: Point
    let to: Point
    /// The first points of the line this leg leads onto, which it is to join the way that one runs.
    var onto: [Point] = []
}

/// What came of asking for a leg.
enum LegAnswer: Equatable, Sendable {
    case road([Point], seconds: Double?)
    case noRoad
    /// Nobody answered, so nothing is known of the roads.
    case nobody
}

/// A route being drawn. A change makes new legs only where it touches the line, so a leg already
/// answered is never asked for or changed again.
struct Drawing: Equatable, Sendable {
    /// Each leg can be a request to a service shared by everyone.
    static let mostPoints = min(100, Int(planMaxPoints()))
    private static let mostUndos = 100
    /// Enough points of a line to tell which way it starts.
    private static let ontoPoints = 50

    private(set) var trace = Trace()
    /// What `undo` and `redo` go back to, the last one first to return.
    private var past: [Trace] = []
    private var future: [Trace] = []
    /// Whether the legs made from now on follow the roads.
    var followRoads = true
    /// The point picked to be moved or removed.
    private(set) var selected: Int?
    /// The last leg asked for has no road, and is straight.
    private(set) var roadMissed = false
    private var nextLeg = 0
    /// The ways looked for of one leg.
    var ways: LegWays?

    init() {}

    init(_ trace: Trace) {
        self.trace = trace
        nextLeg = (trace.legs.map(\.id).max() ?? -1) + 1
    }

    /// A route somebody else drew, to go on from. Its line is one locked leg, so it stays as it came
    /// until the driver frees it. Nothing for a line too short to be one.
    init?(on line: [Point]) {
        guard line.count > 1, let first = line.first, let last = line.last else { return nil }
        self.init(
            Trace(spots: [Spot(at: first), Spot(at: last)], legs: [DrawnLeg(id: 0, way: .byHand(line), locked: true)]))
    }

    var canUndo: Bool { !past.isEmpty }
    var canRedo: Bool { !future.isEmpty }
    var canAdd: Bool { trace.spots.count < Self.mostPoints }
    var waiting: Bool { trace.legs.contains(where: \.isWaiting) }
    var unanswered: Bool { trace.legs.contains(where: \.isUnanswered) }
    /// A route has two points, and the road between each two of them is known.
    var whole: Bool { trace.spots.count > 1 && !waiting }

    /// Whether the point can be moved or removed: no leg that touches it is locked.
    func isFree(_ index: Int) -> Bool {
        trace.spots.indices.contains(index)
            && ![index - 1, index].contains { trace.legs.indices.contains($0) && trace.legs[$0].locked }
    }

    mutating func add(_ point: Point) {
        guard canAdd else { return }
        change(select: nil) { trace, leg in
            if !trace.spots.isEmpty { trace.legs.append(leg()) }
            trace.spots.append(Spot(at: point))
        }
    }

    mutating func move(_ index: Int, to point: Point) {
        guard isFree(index) else { return }
        change(select: index) { trace, leg in
            // The name was that of the place it stood at.
            trace.spots[index].at = point
            trace.spots[index].name = nil
            for touched in [index - 1, index] where trace.legs.indices.contains(touched) { trace.legs[touched] = leg() }
        }
    }

    mutating func remove(_ index: Int) {
        guard isFree(index) else { return }
        change(select: nil) { trace, leg in
            trace.spots.remove(at: index)
            if index > 0, index < trace.spots.count {
                trace.legs.replaceSubrange((index - 1)...index, with: [leg()])
            } else if !trace.legs.isEmpty {
                trace.legs.remove(at: max(index - 1, 0))
            }
        }
    }

    /// Puts a point on a leg, to pull the line at that place. The two halves are new legs.
    mutating func insert(on index: Int, at point: Point) {
        guard trace.legs.indices.contains(index), !trace.legs[index].locked, canAdd else { return }
        change(select: index + 1) { trace, leg in
            trace.spots.insert(Spot(at: point), at: index + 1)
            trace.legs.replaceSubrange(index...index, with: [leg(), leg()])
        }
    }

    /// Goes on from the last point along the line a finger drew. With no point yet the line starts the route.
    mutating func addByHand(_ line: [Point]) {
        guard let start = trace.spots.last?.at ?? line.first else { return }
        let way = joined([[start], line])
        guard way.count > 1, let end = way.last, trace.spots.count + (trace.spots.isEmpty ? 2 : 1) <= Self.mostPoints
        else { return }
        change(select: nil) { trace, leg in
            if trace.spots.isEmpty { trace.spots.append(Spot(at: start)) }
            var drawn = leg()
            drawn.way = .byHand(way)
            trace.legs.append(drawn)
            trace.spots.append(Spot(at: end))
        }
    }

    /// Locks a leg, or frees it. One still waiting for its road has nothing to keep yet.
    mutating func toggleLock(_ index: Int) {
        guard trace.legs.indices.contains(index), !trace.legs[index].isWaiting else { return }
        change(select: selected) { trace, _ in trace.legs[index].locked.toggle() }
    }

    /// Makes the point a place to halt at, or only a point to pass.
    mutating func toggleStop(_ index: Int) {
        guard trace.spots.indices.contains(index), trace.spots[index].stop || trace.takesStops else { return }
        change(select: selected) { trace, _ in trace.spots[index].stop.toggle() }
    }

    /// Puts the way by road from `start` before the route: to its first point, or to the place where it is
    /// joined. What is kept of its line is locked, so it stays as it came.
    mutating func leave(from start: Spot, joining join: RouteJoin?) {
        guard var kept = join.map(trace.from) ?? trace, let first = kept.spots.first else { return }
        for index in kept.legs.indices { kept.legs[index].locked = true }
        let isThere = first.at == start.at
        guard !(isThere && join == nil), isThere || kept.makeRoom(Self.mostPoints) else { return }
        change(select: nil) { trace, leg in
            trace = kept
            guard !isThere else { return }
            var way = leg()
            way.way = .waiting
            trace.spots.insert(start, at: 0)
            trace.legs.insert(way, at: 0)
        }
    }

    /// The same line driven from its end to its start. How long its roads take the other way is not known.
    var turnedRound: Drawing {
        let legs = trace.legs.reversed().map { leg in
            var leg = leg
            switch leg.way {
            case .road(let line, _): leg.way = .road(line.reversed())
            case .byHand(let line): leg.way = .byHand(line.reversed())
            case .straight, .waiting: break
            }
            return leg
        }
        return Drawing(Trace(spots: trace.spots.reversed(), legs: legs))
    }

    /// The route goes back to where it starts.
    mutating func goBack() {
        guard trace.spots.count > 1, !trace.closed, let start = trace.spots.first else { return }
        add(start.at)
    }

    mutating func undo() {
        guard let before = past.popLast() else { return }
        future.append(trace)
        show(before)
    }

    mutating func redo() {
        guard let after = future.popLast() else { return }
        past.append(trace)
        show(after)
    }

    mutating func select(_ index: Int?) { selected = index.flatMap { trace.spots.indices.contains($0) ? $0 : nil } }

    /// The point after the one selected, or before it, going round. The first or the last with none.
    mutating func selectNext(by step: Int) {
        let count = trace.spots.count
        guard count > 0 else { return }
        let from = selected ?? (step > 0 ? -1 : count)
        selected = ((from + step) % count + count) % count
    }

    /// The first leg still to be answered.
    var pending: LegRequest? {
        guard let index = trace.legs.firstIndex(where: \.isWaiting) else { return nil }
        var onto: [Point] = []
        if index + 1 < trace.legs.count, trace.legs[index + 1].isByHand || trace.legs[index + 1].locked {
            onto = Array(trace.lines[index + 1].prefix(Self.ontoPoints))
        }
        return LegRequest(
            id: trace.legs[index].id, from: trace.spots[index].at, to: trace.spots[index + 1].at, onto: onto)
    }

    /// Takes the answer for a leg. It is written also where `undo` or `redo` would bring the leg back.
    /// A leg that is gone changes nothing.
    mutating func solved(_ id: Int, _ answer: LegAnswer) {
        let way: DrawnLeg.Way =
            switch answer {
            case .road(let line, let seconds): .road(line, seconds: seconds)
            case .noRoad: .straight()
            case .nobody: .straight(unanswered: true)
            }
        if answer == .noRoad, trace.legs.contains(where: { $0.id == id && $0.isWaiting }) { roadMissed = true }
        everywhere { if $0.id == id, $0.isWaiting { $0.way = way } }
    }

    /// Has the legs nobody answered for asked for again.
    mutating func askAgain() { everywhere { if $0.isUnanswered { $0.way = .waiting } } }

    private mutating func everywhere(_ change: (inout DrawnLeg) -> Void) {
        func changed(_ trace: Trace) -> Trace {
            var trace = trace
            for index in trace.legs.indices { change(&trace.legs[index]) }
            return trace
        }
        trace = changed(trace)
        past = past.map(changed)
        future = future.map(changed)
    }

    private mutating func show(_ other: Trace) {
        trace = other
        selected = nil
        roadMissed = false
    }

    mutating func change(select: Int?, _ change: (inout Trace, () -> DrawnLeg) -> Void) {
        past = (past + [trace]).suffix(Self.mostUndos)
        future = []
        var next = nextLeg
        let way: DrawnLeg.Way = followRoads ? .waiting : .straight()
        change(&trace) {
            defer { next += 1 }
            return DrawnLeg(id: next, way: way)
        }
        // A marked end that a longer route goes past is a stop on the way like the others.
        // It is the one to lose its mark: the stops of before stay.
        if trace.stopsOnTheWay > Trace.mostStops, let before = past.last {
            let stops = trace.spots.indices.dropFirst().dropLast().filter { trace.spots[$0].stop }
            // The route can pass twice by the place of an end: the end is the one nearest to its side.
            let start = before.spots.first == trace.spots.first ? nil : before.spots.first
            let end = before.spots.last == trace.spots.last ? nil : before.spots.last
            let extra =
                stops.last { trace.spots[$0] == end } ?? stops.first { trace.spots[$0] == start } ?? stops.last
            if let extra {
                trace.spots[extra].stop = false
            }
        }
        nextLeg = next
        selected = select
        roadMissed = false
    }
}

extension Drawing {
    /// What the core writes into the route file, so that the drawing can be opened and changed again.
    func plan(named name: String) -> PlannedRoute {
        let lines = trace.lines
        return PlannedRoute(
            name: name,
            points: trace.spots.map { PlanPoint(point: $0.at, name: $0.name, stop: $0.stop) },
            legs: trace.legs.indices.map { index in
                let leg = trace.legs[index]
                let (kind, seconds): (PlanLegKind, Double?) =
                    switch leg.way {
                    case .road(_, let seconds): (.road, seconds)
                    case .byHand: (.byHand, nil)
                    case .straight, .waiting: (.straight, nil)
                    }
                return PlanLeg(kind: kind, locked: leg.locked, line: lines[index], timeS: seconds)
            })
    }

    /// The drawing a planned route was saved from. Every leg keeps its line: none is asked for again,
    /// but those that were `waiting` when a draft was kept.
    init(_ plan: PlannedRoute, waiting: Set<Int> = [], unanswered: Set<Int> = []) {
        let legs = plan.legs.enumerated().map { index, leg in
            let way: DrawnLeg.Way =
                switch leg.kind {
                case _ where waiting.contains(index): .waiting
                case .road: .road(leg.line, seconds: leg.timeS)
                case .byHand: .byHand(leg.line)
                case .straight: .straight(unanswered: unanswered.contains(index))
                }
            return DrawnLeg(id: index, way: way, locked: leg.locked)
        }
        self.init(Trace(spots: plan.points.map { Spot(at: $0.point, name: $0.name, stop: $0.stop) }, legs: legs))
    }
}
