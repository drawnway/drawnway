import DrawnwayCore
import Foundation
import OSLog

/// A drawing kept while it is made, in case the system closes the app: the route file, and what it has no place for.
struct Draft: Codable, Sendable {
    let file: Data
    let name: String
    /// The legs still to find a road for.
    let waiting: Set<Int>
    /// Those straight only because nobody answered. Nothing in a draft of before this was told.
    let unanswered: Set<Int>?
    /// The kept route it was made from.
    let from: UUID?
    /// The way of a drive with stretches that no GPS saw. Nothing in a draft of before this was told.
    let incomplete: Bool?
    /// The kept route stays, and another is made. Nothing in a draft of before this was told.
    let copies: Bool?

    init(_ drawing: Drawing, name: String, from: UUID?, copies: Bool = false, incomplete: Bool) async throws {
        file = try await Task.detached { try plannedRouteFile(plan: drawing.plan(named: name), before: nil) }.value
        let legs = drawing.trace.legs
        (self.name, waiting, self.from) = (name, Set(legs.indices.filter { legs[$0].isWaiting }), from)
        unanswered = Set(legs.indices.filter { legs[$0].isUnanswered })
        (self.copies, self.incomplete) = (copies, incomplete)
    }
}

/// The route the driver is drawing. Legs are asked for one at a time, and only those a touch made.
@MainActor @Observable
final class Drawer: Identifiable {
    /// The kept route a drawing was made from.
    struct Source: Sendable {
        let id: UUID
        let name: String
        let bytes: Data
        let trace: Trace
        /// Whether what is drawn takes its place. One that was not planned here stays, and another is kept.
        let replaces: Bool

        var copied: Source { Source(id: id, name: name, bytes: bytes, trace: trace, replaces: false) }
    }

    enum Question { case name, discard }

    fileprivate static let log = Logger(subsystem: "app.drawnway", category: "drawing")

    nonisolated let id = UUID()
    let source: Source?
    /// The name offered when it is kept.
    let name: String
    private(set) var drawing: Drawing
    /// Worked out once for each change: a route that was brought can have a great many points.
    private(set) var lengthM: Double
    var byHand = false
    /// What the driver is asked before it is kept or thrown away.
    var question: Question?
    /// The name being typed for it.
    var typed = ""
    fileprivate(set) var saving = false
    fileprivate(set) var saveFailed = false
    /// Brought back after the app was closed under it. What was done before then cannot be undone any more.
    let restored: Bool
    /// The way of a drive with stretches that no GPS saw, which roads were put in for.
    let incomplete: Bool

    @ObservationIgnored private let ask: (LegRequest) async -> LegAnswer
    @ObservationIgnored private let others: (LegRequest) async -> [LegWays.Way]?
    @ObservationIgnored private let keep: (Draft?) async -> Void
    @ObservationIgnored private let draftAfter: Duration
    @ObservationIgnored private var solving: Task<Void, Never>?
    @ObservationIgnored private var drafting: Task<Void, Never>?
    @ObservationIgnored private var comparing: Task<Void, Never>?
    @ObservationIgnored private var ended = false

    init(
        _ drawing: Drawing = Drawing(), source: Source? = nil, name: String = "", restored: Bool = false,
        incomplete: Bool = false, draftAfter: Duration, ask: @escaping (LegRequest) async -> LegAnswer,
        others: @escaping (LegRequest) async -> [LegWays.Way]?,
        keep: @escaping (Draft?) async -> Void
    ) {
        self.drawing = drawing
        lengthM = drawing.trace.lengthM
        self.source = source
        self.name = name
        self.restored = restored
        self.incomplete = incomplete
        self.draftAfter = draftAfter
        self.ask = ask
        self.others = others
        self.keep = keep
        // What was done to it already is not to be lost while the roads are asked for.
        if drawing.canUndo, !restored { keepDraft() }
        solve()
    }

    /// Whether closing it loses something the driver did.
    var losesWork: Bool { drawing.canUndo || restored }

    /// Nothing changes while the route is being written: what was changed then would be lost.
    func edit(_ change: (inout Drawing) -> Void) {
        guard !saving, !ended else { return }
        let before = drawing.trace
        change(&drawing)
        guard drawing.trace != before else { return }
        lengthM = drawing.trace.lengthM
        saveFailed = false
        keepDraft()
        solve()
    }

    private func solve() {
        guard solving == nil, drawing.waiting else { return }
        solving = Task {
            while !Task.isCancelled, let leg = drawing.pending {
                let answer = await ask(leg)
                if Task.isCancelled { break }
                drawing.solved(leg.id, answer)
                lengthM = drawing.trace.lengthM
                keepDraft()
            }
            solving = nil
        }
    }

    /// A moment after the last change, so that a row of touches writes it once.
    private func keepDraft() {
        drafting?.cancel()
        drafting = Task {
            do { try await Task.sleep(for: draftAfter) } catch { return }
            // One point is no route, and what was kept before is not what is drawn now.
            guard drawing.trace.spots.count > 1 else { return await keep(nil) }
            do {
                let draft = try await Draft(
                    drawing, name: name, from: source?.id, copies: source?.replaces == false, incomplete: incomplete)
                if !Task.isCancelled { await keep(draft) }
            } catch {
                Self.log.error("The drawing could not be written as a draft")
            }
        }
    }

    /// Looks for the ways to drive the leg that starts at a point.
    func compareWays(at index: Int) {
        guard !saving, !ended, let leg = drawing.askWays(at: index) else { return }
        comparing?.cancel()
        comparing = Task {
            let found = await others(leg)
            if !Task.isCancelled { drawing.take(found, for: leg.id) }
        }
    }

    func compared() async { await comparing?.value }

    /// Ends when every leg has its answer.
    func solved() async { await solving?.value }

    /// Nothing of it is written after this.
    func end() async {
        ended = true
        solving?.cancel()
        drafting?.cancel()
        comparing?.cancel()
        await drafting?.value
    }

    func drafted() async { await drafting?.value }
}

/// What a finger did to the line being drawn.
public enum DrawTouch: Equatable, Sendable {
    case select(Int)
    case move(Int, to: Point)
    /// A leg was pulled to a place.
    case insert(Int, at: Point)
    case drawn([Point])
}

/// The drawing as the map shows it, and what of it a finger can take hold of.
public struct DrawnScene: Equatable {
    /// The most points of a line drawn in one go: a finger that never lifts must not fill the memory.
    public static let mostByHand = 2000
    private static let metersPerDegree = 111_320.0

    public let id: UUID
    public let points: [Point]
    public let legs: [[Point]]
    public let byHand: Bool
    /// Nothing was changed yet.
    public let untouched: Bool
    /// The places where the driver stops, the two ends not counted.
    public let stops: [Point]
    private let locked: [Bool]
    private let canAdd: Bool

    @MainActor init(_ drawer: Drawer) {
        id = drawer.id
        points = drawer.drawing.trace.points
        legs = drawer.drawing.trace.lines
        byHand = drawer.byHand
        untouched = !drawer.drawing.canUndo
        stops = drawer.drawing.trace.spots.filter(\.stop).map(\.at)
        locked = drawer.drawing.trace.legs.map(\.locked)
        canAdd = drawer.drawing.canAdd
    }

    public var line: [Point] { joined(legs) }
    /// The legs that no change may touch.
    public var lockedLegs: [[Point]] { zip(legs, locked).filter(\.1).map(\.0) }

    /// Whether the point can be moved: no leg that touches it is locked.
    public func isFree(_ index: Int) -> Bool {
        ![index - 1, index].contains { locked.indices.contains($0) && locked[$0] }
    }

    /// The leg that passes nearest to a place, when that is near enough and it takes another point.
    public func leg(near place: Point, withinM: Double) -> Int? {
        guard canAdd else { return nil }
        // Flat ground is close enough for the few meters a finger covers.
        let east = Self.metersPerDegree * cos(place.lat * .pi / 180)
        func flat(_ point: Point) -> SIMD2<Double> {
            // Where east meets west the nearer way around is taken.
            let across = (point.lng - place.lng).remainder(dividingBy: 360)
            return SIMD2(across * east, (point.lat - place.lat) * Self.metersPerDegree)
        }
        func away(_ line: [Point]) -> Double {
            let line = line.map(flat)
            return zip(line, line.dropFirst()).map { from, to in
                let way = to - from
                let length = (way * way).sum()
                let along = length == 0 ? 0 : min(max(-(from * way).sum() / length, 0), 1)
                let nearest = from + along * way
                return (nearest * nearest).sum().squareRoot()
            }.min() ?? .infinity
        }
        let near = legs.indices.map { ($0, away(legs[$0])) }.filter { $0.1 <= withinM }.min { $0.1 < $1.1 }
        return near.flatMap { locked[$0.0] ? nil : $0.0 }
    }
}

extension DriveModel {
    /// What was being drawn when the app was closed comes first: a new drawing would be written over it.
    func startDrawing() async {
        guard !driving, drawer == nil else { return }
        leaveRequest()
        await restoreDrawing()
        guard !driving, drawer == nil else { return }
        drawer = makeDrawer()
    }

    /// Opens a kept route to change it.
    func change(_ kept: KeptRoute) async {
        guard !driving, drawer == nil else { return }
        await restoreDrawing()
        guard !driving, drawer == nil else { return }
        let asked = leaveRequest()
        guard let (drawing, source) = await reopened(kept) else {
            problem = L("error_bad_file")
            return
        }
        guard asked == request, !driving, drawer == nil else { return }
        drawer = makeDrawer(drawing, source: source, name: kept.name)
    }

    /// How a driver who is not at the start of a route comes into it.
    struct Joining: Identifiable {
        let id = UUID()
        fileprivate let drawing: Drawing
        fileprivate let source: Drawer.Source
        let from: Point
        /// How far its start is.
        let startM: Double
        /// Its nearest point, when that is neither its start nor its end.
        let near: RouteJoin?
    }

    /// Nearer than this the driver is at the start already.
    private static let atStartM = 300.0

    /// Whether the driver has a way to go before the route starts. A calculated one leaves from the driver.
    var startsAway: Bool {
        guard !driving, let route, route.kept != nil, !route.calculated, let start = route.info.geometry.first,
            let here = locationAllowed ? positions.last : nil
        else { return false }
        return here.meters(to: start) > Self.atStartM
    }

    /// Where the driver can come into the open route from where they are.
    func joining() async -> Joining? {
        guard !driving, drawer == nil, let route, let kept = route.kept else { return nil }
        let asked = leaveRequest()
        guard await mayLocate(), asked == request else { return nil }
        locating = true
        defer { locating = false }
        let here = await positions.here()
        guard asked == request else { return nil }
        guard let here else {
            problem = L("error_no_position")
            return nil
        }
        guard let (drawing, source) = await reopened(kept, reversed: route.reversed) else {
            problem = L("error_bad_file")
            return nil
        }
        let lines = drawing.trace.lines
        let near = try? await Task.detached { try routeJoin(legs: lines, from: here) }.value
        guard asked == request, !driving, let start = drawing.trace.points.first else { return nil }
        return Joining(drawing: drawing, source: source, from: here, startM: here.meters(to: start), near: near)
    }

    /// Opens the route as a drawing with the way to it. What is kept is another route: this one stays.
    func join(_ joining: Joining, near: Bool) async {
        await restoreDrawing()
        guard !driving, drawer == nil else { return }
        var drawing = joining.drawing
        drawing.leave(from: Spot(at: joining.from), joining: near ? joining.near : nil)
        drawer = makeDrawer(drawing, source: joining.source.copied, name: joining.source.name)
    }

    /// Shows again what was being drawn when the app was closed under it. During a trip it waits for its turn.
    func restoreDrawing() async {
        // A recorded drive that just ended may be on its way there.
        if !driving { await recorded() }
        await showDraft()
    }

    /// Shows the draft that waits, unless something else is on the screen.
    func showDraft() async {
        guard draftWaits else { return }
        guard let draft = await shelf.draft(), let plan = readPlannedRoute(bytes: draft.file) else {
            draftWaits = false
            return
        }
        var source: Drawer.Source?
        if let kept = routes.first(where: { $0.id == draft.from }) { source = await reopened(kept)?.1 }
        if draft.copies == true { source = source?.copied }
        guard draftWaits, drawer == nil, !driving else { return }
        draftWaits = false
        drawer = makeDrawer(
            Drawing(plan, waiting: draft.waiting, unanswered: draft.unanswered ?? []), source: source, name: draft.name,
            restored: true,
            incomplete: draft.incomplete == true)
    }

    func closeDrawing() async {
        guard let drawer else { return }
        self.drawer = nil
        await drawer.end()
        // Another one may have been begun meanwhile, with a draft of its own.
        if self.drawer == nil { await shelf.forgetDraft() }
    }

    /// Keeps what is drawn and opens it. Until it is kept the drawing stays.
    func saveDrawing(as name: String) async {
        guard let drawer, drawer.drawing.whole, !drawer.saving, !driving else { return }
        let typed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = typed.isEmpty ? L("draw_unnamed") : typed
        let (drawing, source) = (drawer.drawing, drawer.source)
        drawer.saving = true
        defer { drawer.saving = false }
        if let source, source.replaces, source.trace == drawing.trace, source.name == name,
            let kept = routes.first(where: { $0.id == source.id })
        {
            // Closed after it: a file that waits for the drawing to end must not come between.
            await open(kept)
            return await closeDrawing()
        }
        let file = try? await Task.detached {
            try plannedRouteFile(plan: drawing.plan(named: name), before: source?.bytes)
        }.value
        var done = false
        if let file {
            done =
                if let source, source.replaces {
                    await openChanged(file, name: name, insteadOf: source.id)
                } else {
                    await openDrawn(file, name: name)
                }
        }
        if done { await closeDrawing() } else { drawer.saveFailed = true }
    }

    public func drew(_ touch: DrawTouch) {
        guard !driving else { return }
        drawer?.edit { drawing in
            switch touch {
            case .select(let index): drawing.select(index)
            case .move(let index, let place): drawing.move(index, to: place)
            case .insert(let leg, let place): drawing.insert(on: leg, at: place)
            case .drawn(let line): drawing.addByHand(line)
            }
        }
    }

    func makeDrawer(
        _ drawing: Drawing = Drawing(), source: Drawer.Source? = nil, name: String = "", restored: Bool = false,
        incomplete: Bool = false
    ) -> Drawer {
        Drawer(
            drawing, source: source, name: name, restored: restored, incomplete: incomplete, draftAfter: second * 0.7,
            ask: { [planner, settings] in await planner.leg($0, options: settings.routeOptions) },
            others: { [planner, settings] in await planner.ways(of: $0, options: settings.routeOptions) },
            keep: { [shelf] draft in
                guard let draft else { return await shelf.forgetDraft() }
                do {
                    try await shelf.keepDraft(draft)
                } catch {
                    Drawer.log.error("The draft of the drawing was not kept")
                }
            })
    }

    /// A kept route as a drawing. One that was not planned here opens as its line, to be kept as another
    /// route, and so does the corrected line when that is the one in use.
    private func reopened(_ kept: KeptRoute, reversed: Bool = false) async -> (Drawing, Drawer.Source)? {
        let beside = await shelf.beside(kept.id, reversed: reversed)
        let corrected = goodToday(beside).flatMap { $0.chosen ? $0.gpx : nil }
        guard let bytes = if let corrected { corrected } else { try? await shelf.file(of: kept.id) } else { return nil }
        return await Task.detached {
            let plan = corrected == nil ? readPlannedRoute(bytes: bytes) : nil
            guard
                let drawing = plan.map({ Drawing($0) })
                    ?? (try? routeInfo(bytes: bytes)).flatMap({ Drawing(on: $0.geometry) })
            else { return nil }
            let source = Drawer.Source(
                id: kept.id, name: kept.name, bytes: bytes, trace: drawing.trace, replaces: plan != nil)
            // A corrected line is kept the way it is driven.
            return (reversed && corrected == nil ? drawing.turnedRound : drawing, source)
        }.value
    }
}

extension Planner {
    /// The road of a leg. One that leads onto a line already there is asked for with less and less: that
    /// line may run beside the roads, or along a street the driver avoids, which leaves no way to it. The
    /// route is checked once it is kept, and the driver is asked about such streets then.
    func leg(_ leg: LegRequest, options: RouteOptions) async -> LegAnswer {
        let less: [(onto: [Point], keepsOff: Bool)] =
            leg.onto.isEmpty ? [] : [([], true), (leg.onto, false), ([], false)]
        for (onto, keepsOff) in [(leg.onto, true)] + less {
            let answer = await road(from: leg.from, to: leg.to, onto: onto, options: options, keepsOff: keepsOff)
            if answer != .noRoad { return answer }
        }
        return .noRoad
    }

    private func road(
        from: Point, to: Point, onto: [Point], options: RouteOptions, keepsOff: Bool
    ) async -> LegAnswer {
        let way = [from, to]
        let held = avoided.inForce()
        do {
            let request = try roadLegRequest(
                from: from, to: to, options: options,
                avoided: keepsOff ? spotsToAvoid(own: [], kept: held.spots, way: way) : [],
                streets: keepsOff ? held.streets(near: way) : [], onto: onto)
            let answer =
                keepsOff
                ? try await held.route(held.off(request), by: service) : try await service.route(request)
            let line = try await Task.detached { try roadLeg(answer: answer) }.value
            return line.count > 1 ? .road(line, seconds: roadLegTime(answer: answer)) : .noRoad
        } catch let trouble as RoadProblem {
            return [.noWay, .noRoad, .tooFar].contains(trouble) ? .noRoad : .nobody
        } catch is CoreError {
            return .noRoad
        } catch {
            return .nobody
        }
    }
}
