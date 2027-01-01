import DrawnwayCore
import Foundation
import Observation

/// One of the routes offered to a place.
struct Way: Identifiable, Equatable {
    let id: Int
    let choice: RoadChoice
    let reason: ChoiceReason?

    /// The spots and areas the driver avoids that this one still goes through.
    var enters: [String] = []
    /// The crossings and turns without a traffic light, once they are counted.
    var unlit: Int?
    /// It floods least of those offered.
    var drier = false

    /// What speaks for it.
    var why: String {
        let told = [drier ? L("reason_drier") : nil, reason?.text].compactMap(\.self)
        return told.isEmpty ? L("reason_other") : told.joined(separator: " · ")
    }

    /// What the driver avoids that this one still uses.
    var avoidedPlace: String? { avoidedPlaces.first }
    var avoidedPlaces: [String] { choice.stillAlong.map(\.street) + enters }
}

/// A place to pass on the way.
struct Stop: Identifiable, Equatable, Sendable {
    let id: UUID
    let name: String
    let point: Point
}

/// Where to, and through where, in the order it is driven.
struct Plan: Equatable {
    /// The core asks the route service for no more.
    static let mostStops = 8

    var destination: FoundPlace
    var stops: [Stop] = []
    /// The place the driver walks to, when the trip ends at a car park near it.
    var parksFor: FoundPlace?
    /// What the driver lets through this once, by its number in the list of what to avoid.
    var lifted: Set<UInt32> = []

    /// What the trip is for, wherever the car stays.
    var place: FoundPlace { parksFor ?? destination }

    var takesStops: Bool { stops.count < Self.mostStops }
}

/// Finds places by name, and the routes to one of them. It offers, and the driver chooses.
@MainActor @Observable
final class Planner {
    var text = ""
    private(set) var found: [FoundPlace]?
    private(set) var searching = false
    /// The routes to the place chosen, the most comfortable first.
    private(set) var ways: [Way] = []
    private(set) var chosen: Int?
    /// More ways are being looked for.
    private(set) var looking = false
    /// What the routes offered are of.
    private(set) var plan: Plan?
    /// What went wrong with the search.
    var problem: String?

    /// Why the routes offered enter a low emission zone, for the driver who avoids them.
    private(set) var zoneTrouble: ZoneTrouble?

    private static let rounds = 3

    @ObservationIgnored let service: RoadService
    @ObservationIgnored let avoided: Avoided
    @ObservationIgnored private let finder: FloodFinder?
    /// What they were to stay out of and met.
    @ObservationIgnored private var met = Met()
    /// What else the routes offered stay out of. Asked anew for each calculation.
    @ObservationIgnored var apart: () -> Apart? = { nil }
    @ObservationIgnored private let language: String
    @ObservationIgnored private var lookingUp: Task<Void, Never>?
    @ObservationIgnored private var calculation: Task<String?, Never>?
    @ObservationIgnored private var furtherLook: Task<Void, Never>?
    /// What `ways` are made of, in the same order, and what finds more of them.
    @ObservationIgnored private var routes: [Counted] = []
    @ObservationIgnored private var more: MoreWays?
    /// What was looked for to the end.
    @ObservationIgnored private var looked: Further?
    /// What was in force when they were calculated.
    @ObservationIgnored private var keptOff: Set<UInt32> = []
    /// The driver picked one of them: no other takes its place.
    @ObservationIgnored private var picked = false

    init(
        service: RoadService, avoided: Avoided, finder: FloodFinder? = nil, language: String = shownLanguage
    ) {
        self.service = service
        self.avoided = avoided
        self.finder = finder
        self.language = language
    }

    /// The places of a name, for what is not the search on the screen.
    func find(_ text: String, near here: Point?) async throws -> [FoundPlace] { try await places(text, here) }

    /// Looks for what was typed. `here` ranks the nearest first, and is told to the service only roughly.
    func search(near here: Point?) async {
        let asked = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !asked.isEmpty else { return }
        problem = nil
        // One search at a time: a new one ends the one before.
        lookingUp?.cancel()
        let before = lookingUp
        let mine = Task {
            await before?.value
            guard !Task.isCancelled else { return }
            searching = true
            defer { searching = false }
            do {
                let places = try await self.places(asked, here)
                try Task.checkCancellation()
                found = places
            } catch let trouble as RoadProblem {
                // Nobody waits for the answer to a question that was ended.
                if !Task.isCancelled { problem = trouble.text }
            } catch is CancellationError {
                return
            } catch {
                if !Task.isCancelled { problem = L("error_generic") }
            }
        }
        lookingUp = mine
        await mine.value
    }

    /// The routes of a plan. Nothing is chosen for good: the first is the one shown. A plan that only
    /// changed keeps its routes until there are new ones, and as it was when there are none. Returns what
    /// went wrong.
    @discardableResult
    func routes(of plan: Plan, from here: Point, options: RouteOptions, bestOrder: Bool = false) async -> String? {
        if plan.place != self.plan?.place { clearWays() }
        calculation?.cancel()
        let before = calculation
        let mine = Task { () -> String? in
            _ = await before?.value
            guard !Task.isCancelled else { return nil }
            do {
                let keptOff = inForce(for: plan)
                let answer = try await ways(
                    from: here, through: plan.stops, to: plan.destination.point, name: plan.destination.name,
                    options: options, lifting: plan.lifted, bestOrder: bestOrder)
                var ordered = plan
                ordered.stops = answer.stops
                // Asked for the best order of stops again, the answer could be of another trip.
                let (routes, trouble, met) = try await outOf(
                    answer.routes, answer.more, ordered, from: here, asking: !bestOrder || plan.stops.isEmpty)
                try Task.checkCancellation()
                self.plan = ordered
                self.keptOff = keptOff
                stopLooking()
                (more, looked) = (answer.more, nil)
                picked = false
                chosen = nil
                offer(routes)
                (zoneTrouble, self.met) = (trouble, met)
                return nil
            } catch {
                // Nobody waits for the answer to a question that was ended.
                if Task.isCancelled || error is CancellationError { return nil }
                return (error as? RoadProblem)?.text ?? L("error_no_road")
            }
        }
        calculation = mine
        return await mine.value
    }

    private func outOf(
        _ routes: [Counted], _ more: MoreWays?, _ plan: Plan, from here: Point, asking: Bool
    ) async throws -> (routes: [Counted], trouble: ZoneTrouble?, met: Met) {
        guard var more, let finder, let apart = apart() else { return (routes, nil, Met()) }
        more.now = { @MainActor [weak self] in self?.apart() }
        return try await more.apart(
            routes, apart, by: finder, among: [here] + plan.stops.map(\.point) + [plan.destination.point],
            asking: asking)
    }

    /// What was found between two points.
    struct Found {
        /// The one to offer first at the front.
        let routes: [Counted]
        /// In the order they are driven.
        let stops: [Stop]
        /// There is no way without going through what the driver avoids.
        var throughAvoided = false
        /// Finds more of them, when they were asked for as the driver likes them.
        var more: MoreWays?

        var first: Way? { Planner.ways(of: routes).first }

        /// Only the routes that pass. Nothing when none does.
        @MainActor func only(_ passes: @MainActor (Counted) async -> Bool) async -> Found? {
            var left: [Counted] = []
            for route in routes where await passes(route) { left.append(route) }
            return left.isEmpty ? nil : Found(routes: left, stops: stops, throughAvoided: throughAvoided, more: more)
        }
    }

    /// The routes between two points. `heading` is for a driver on the move. With `evenThrough`, a way
    /// through what the driver avoids is better than none.
    func ways(
        from: Point, heading: Double? = nil, through stops: [Stop] = [], to: Point, name: String,
        options: RouteOptions, lifting lifted: Set<UInt32> = [], bestOrder: Bool = false, evenThrough: Bool = false,
        offPlaces: [FloodPlace] = []
    ) async throws -> Found {
        let all = [from] + stops.map(\.point) + [to]
        let held = avoided.inForce(lifting: lifted)
        let spots = spotsToAvoid(own: held.closed, kept: held.spots, way: all)
        var streets = held.streets(near: all)
        var asked = ""
        var best: (routes: [Counted], stops: [Stop])?
        let entries = held.entries
        func read(_ answer: Data) async throws -> (routes: [Counted], stops: [Stop]) {
            let ordered = bestOrder ? try Self.inBestOrder(stops, answer) : stops
            let along = streets
            let choices = try await Task.detached {
                try roadChoices(
                    answer: answer, name: name, stops: ordered.map(Self.place), streets: along, options: options,
                    refused: entries.partsOfStreets)
            }.value
            var routes: [Counted] = []
            for choice in choices {
                routes.append(Counted(choice: choice, enters: await Avoided.entered(by: choice, of: entries)))
            }
            return (Self.inOrder(routes, options), ordered)
        }
        func written(through stops: [Stop]) throws -> String {
            let request = held.off(
                try roadRouteRequest(
                    from: from, headingDeg: heading, stops: stops.map(\.point), to: to, options: options,
                    avoided: spots, streets: streets))
            return offPlaces.isEmpty ? request : try offFloods(request: request, fromPlaces: offPlaces) ?? request
        }
        func finder(through stops: [Stop]) -> MoreWays? {
            guard let request = try? written(through: stops) else { return nil }
            return MoreWays(
                service: service, request: request, name: name, stops: stops.map(Self.place), streets: streets,
                entries: entries, options: options)
        }
        // A street is known by points on it. Where a route still runs along one tells what they missed.
        for _ in 0..<Self.rounds {
            let request = try written(through: stops)
            if request == asked { break }
            asked = request
            let answer: Data
            do {
                answer = try await held.route(request, bestOrder: bestOrder, by: service)
            } catch let trouble as RoadProblem
                where best == nil && (trouble == .noWay || trouble == .noRoad)
            {
                // What the driver avoids is to blame only when there is a way without avoiding it.
                let bare = try roadRouteRequest(
                    from: from, headingDeg: heading, stops: stops.map(\.point), to: to, options: options, avoided: [],
                    streets: [])
                guard request != bare else { throw trouble }
                let through = try await service.route(bare, bestOrder: bestOrder)
                guard evenThrough else { throw RoadProblem.noWayAround }
                let found = try await read(through)
                return Found(routes: found.routes, stops: found.stops, throughAvoided: true)
            } catch let trouble as RoadProblem {
                guard best != nil else { throw trouble }
                try Task.checkCancellation()
                break
            }
            let (routes, ordered) = try await read(answer)
            let clear = routes.filter(\.avoids)
            if !clear.isEmpty { return Found(routes: clear, stops: ordered, more: finder(through: ordered)) }
            best = (routes, ordered)
            streets = streets.map { street in
                var street = street
                for met in routes.flatMap(\.choice.stillAlong)
                where met.street == street.name && !street.missed.contains(met.at) {
                    street.missed.append(met.at)
                }
                return street
            }
        }
        // No way is clear of them: the driver is told on the route.
        guard let best else { throw RoadProblem.noWay }
        return Found(
            routes: best.routes, stops: best.stops, throughAvoided: true, more: finder(through: best.stops))
    }

    nonisolated private static func place(_ stop: Stop) -> Place { Place(name: stop.name, position: stop.point) }

    /// Counts what is on the routes offered and looks for more of them, while the driver looks at these.
    /// `changed` is told when another one is the first, and the driver had picked none.
    func lookFurther(_ further: Further, changed: @escaping @MainActor (Way) async -> Void) {
        stopLooking()
        guard let more, !routes.isEmpty, looked != further else { return }
        let first = routes
        looking = true
        furtherLook = Task {
            do {
                let counted = try await more.count(first)
                try Task.checkCancellation()
                offer(counted)
                var best = try await more.improved(counted, further)
                var (trouble, met) = (zoneTrouble, met)
                if let plan, let here = counted.first?.choice.line.first {
                    let found = try await outOf(best, more, plan, from: here, asking: false)
                    best = found.routes
                    // What was looked at is offered when the others cannot be.
                    if found.trouble == .unknown, trouble != .unknown {
                        best = best.filter { route in counted.contains { $0.choice == route.choice } }
                    } else {
                        trouble = found.trouble
                        met.zones = (met.zones + found.met.zones).uniqued()
                        met.zonePlaces = (met.zonePlaces + found.met.zonePlaces).uniqued()
                        met.inZone = found.met.inZone
                    }
                    if let floods = found.met.floods {
                        met.floods = ((met.floods ?? []) + floods).uniqued()
                    } else if met.floods?.isEmpty == false, let driest = counted.first {
                        // Nobody knows what floods on the new ones: the one that was driest stays ahead of them.
                        best = [driest] + best.filter { $0.choice != driest.choice }
                        // Nor what is known of those looked at before.
                        best = best.map { route in counted.first { $0.choice == route.choice } ?? route }
                    }
                }
                try Task.checkCancellation()
                let before = chosen
                offer(best)
                (zoneTrouble, self.met) = (trouble, met)
                (looking, looked) = (false, further)
                if let way, way.id != before { await changed(way) }
            } catch {
                // Ended by what the driver did next, which set the rest right.
                if !Task.isCancelled { looking = false }
            }
        }
    }

    func stopLooking() {
        furtherLook?.cancel()
        furtherLook = nil
        looking = false
    }

    /// Waits until no more ways are looked for.
    func lookedFurther() async { await furtherLook?.value }

    /// Puts these on offer. A way that was there keeps its number, and the one the driver picked is kept:
    /// what is found only adds to the first ones.
    private func offer(_ found: [Counted]) {
        var found = found
        if picked, let way, !found.contains(where: { $0.choice == way.choice }),
            let mine = routes.first(where: { $0.choice == way.choice })
        {
            found = found.prefix(MoreWays.mostShown - 1) + [mine]
        }
        var next = (ways.map(\.id).max() ?? -1) + 1
        let numbers = found.map { route in
            if chosen != nil, let known = ways.first(where: { $0.choice == route.choice }) { return known.id }
            defer { next += 1 }
            return next
        }
        routes = found
        ways = Self.ways(of: found, numbers: numbers)
        if !picked { chosen = ways.first?.id }
    }

    /// The stops as the answer drives them. The list must not say another order than the route.
    private static func inBestOrder(_ stops: [Stop], _ answer: Data) throws -> [Stop] {
        guard stops.count > 1 else { return stops }
        let order = roadStopOrder(answer: answer, stops: UInt32(stops.count)).map(Int.init)
        guard order.sorted() == Array(stops.indices) else { throw RoadProblem.nothing }
        return order.map { stops[$0] }
    }

    /// A way around one stretch of a line. Nothing when there is none: then it was asked for once more, to
    /// leave what the driver avoids at the first chance.
    func wayAround(_ stretch: RouteCorrection) async throws -> Data? {
        for request in [stretch.request, stretch.partialRequest].compactMap(\.self) {
            do {
                return try await service.route(request)
            } catch RoadProblem.noWay {
                continue
            }
        }
        return nil
    }

    /// The streets called `name`, the nearest first. Asked around here at first: a name many towns have
    /// fills the wide answer with those of other towns.
    func streets(_ name: String, near here: Point?) async throws -> [FoundPlace] {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if let here {
            let near = try foundStreets(answer: try await service.stretches(name, around: here), text: name, near: here)
            if near.contains(where: { $0.name.localizedStandardContains(name) }) { return near }
        }
        return try foundStreets(answer: try await service.streets(name, near: here), text: name, near: here)
    }

    /// The whole street, by a point on each of its stretches. With no list of them, the one found is a start.
    func whole(_ street: FoundPlace) async -> RefusedPlace {
        let answer = try? await service.stretches(street.name, around: street.point)
        let points = answer.flatMap { try? streetPoints(answer: $0, name: street.name, near: street.point) } ?? []
        return .street(points: points.isEmpty ? [street.point] : points, stretch: nil, oneWay: false)
    }

    /// The plain way, whatever the driver likes: it is a line on the map, not a trip.
    nonisolated static let plain = RouteOptions(
        style: .shortest, avoidHighways: false, avoidTolls: false, vehicleKind: .car)

    /// The road between two places marked on the map, asked for in both directions: against a street of one
    /// direction only the way back follows it.
    func part(from: Point, to: Point, oneWay: Bool) async throws(MarkTrouble) -> MarkedPart {
        func way(_ from: Point, _ to: Point) async -> Result<Data, RoadProblem> {
            do {
                let request = try roadRouteRequest(
                    from: from, headingDeg: nil, stops: [], to: to, options: Self.plain, avoided: [], streets: [])
                return .success(try await service.route(request))
            } catch {
                return .failure(error as? RoadProblem ?? .nothing)
            }
        }
        let there = await way(from, to)
        let back = oneWay || Task.isCancelled ? nil : await way(to, from)
        // Of one direction alone a street against the traffic would be another one, round the block.
        if Self.isSilent(there) || back.map(Self.isSilent) == true { throw .unreachable }
        let answers = [there, back].compactMap { try? $0?.get() }
        guard
            let place = try? roadPart(
                there: try? there.get(), back: try? back?.get(), from: from, to: to, oneWay: oneWay)
        else { throw .notOneRoad }
        let part = MarkedPart(place: place, name: nil)
        return MarkedPart(place: place, name: Self.road(under: part.line, in: answers))
    }

    /// How long the drive takes, or nothing when no service tells.
    func time(from: Point, to: Point, options: RouteOptions) async -> TimeInterval? {
        guard
            let request = try? roadRouteRequest(
                from: from, headingDeg: nil, stops: [], to: to, options: options, avoided: [], streets: []),
            let answer = try? await service.route(request),
            let way = try? roadChoices(answer: answer, name: "", stops: [], streets: [], options: options).first
        else { return nil }
        return way.timeS > 0 ? way.timeS : nil
    }

    private static func isSilent(_ answer: Result<Data, RoadProblem>) -> Bool {
        if case .failure(let trouble) = answer { trouble == .unreachable || trouble == .refused } else { false }
    }

    /// The name of the one road a line follows, read from the answer it came in.
    private static func road(under line: [Point], in answers: [Data]) -> String? {
        guard let first = line.first, let last = line.last else { return nil }
        let marks = [first, line[line.count / 4], line[line.count / 2], line[line.count * 3 / 4], last]
        for answer in answers {
            let choices = try? roadChoices(answer: answer, name: "", stops: [], streets: [], options: plain)
            // Other ways of the same length may come along.
            for choice in choices ?? [] where marks.allSatisfy({ isNear($0, choice.line) }) {
                return choice.mainRoads.count == 1 ? choice.mainRoads.first : nil
            }
        }
        return nil
    }

    /// Whether a place is on a line, but for what a screen cannot show.
    private static func isNear(_ place: Point, _ line: [Point]) -> Bool {
        let metersPerDegree = 111_195.0
        let east = cos(place.lat * .pi / 180) * metersPerDegree
        func flat(_ point: Point) -> (x: Double, y: Double) {
            ((point.lng - place.lng) * east, (point.lat - place.lat) * metersPerDegree)
        }
        return zip(line, line.dropFirst()).contains { from, to in
            let (a, b) = (flat(from), flat(to))
            let (dx, dy) = (b.x - a.x, b.y - a.y)
            let square = dx * dx + dy * dy
            let part = square > 0 ? min(max(-(a.x * dx + a.y * dy) / square, 0), 1) : 0
            return hypot(a.x + part * dx, a.y + part * dy) <= 15
        }
    }

    func choose(_ way: Way) {
        picked = true
        chosen = way.id
    }

    func clearWays() {
        dropWays()
        plan = nil
        met = Met()
    }

    /// What a new route on the way keeps off, of what was met before the trip. A driver who picked a way that
    /// floods more than another knows what they do.
    func toKeepOff(_ settings: Settings) -> Met {
        var met = met
        if !settings.avoidLowEmission { (met.zones, met.zonePlaces) = ([], []) }
        if !settings.avoidFloods || pickedWetter { met.floods = nil }
        return met
    }

    private var pickedWetter: Bool { picked && routes.first { $0.choice == way?.choice }?.wetter == true }

    /// Another route took their place, of the same plan.
    func dropWays() {
        calculation?.cancel()
        stopLooking()
        if pickedWetter { met.floods = nil }
        routes = []
        more = nil
        ways = []
        chosen = nil
        zoneTrouble = nil
    }

    /// What was let through for a trip ends with it. Whether there was anything.
    func endLifts() -> Bool {
        guard plan?.lifted.isEmpty == false else { return false }
        plan?.lifted = []
        return true
    }

    func forgetLift(_ id: UInt32) { plan?.lifted.remove(id) }

    /// Whether the hours of something on the list began since the routes were calculated.
    var avoidsMoreNow: Bool { plan.map { !inForce(for: $0).isSubset(of: keptOff) } ?? false }

    private func inForce(for plan: Plan) -> Set<UInt32> {
        Set(avoided.inForce(lifting: plan.lifted).entries.map(\.id))
    }

    func stopCalculating() {
        calculation?.cancel()
        stopLooking()
    }

    /// Closing the search ends it, and not the routes to what was just picked there.
    func forgetSearch() {
        lookingUp?.cancel()
        found = nil
        text = ""
        problem = nil
    }

    var way: Way? { ways.first { $0.id == chosen } }

    /// Asked in both spellings of a name that has two: Luis is Luiz as often as not.
    private func places(_ text: String, _ here: Point?) async throws -> [FoundPlace] {
        let answer = try await service.places(text, near: here, language: language)
        var answers = [answer]
        if let other = otherSpelling(text: text),
            let more = try? await service.places(other, near: here, language: language)
        {
            answers.append(more)
        }
        let first = try rankedPlaces(answers: answers, text: text, around: here, here: here)
        if first.allSaid { return first.places }
        do {
            return try await onStreet(text, here) ?? first.places
        } catch let trouble as RoadProblem {
            // What was found already is worth more than an error.
            if first.places.isEmpty { throw trouble }
            return first.places
        }
    }

    /// The address typed on the street it names, for a house the map does not have. It says it is only about there.
    private func onStreet(_ text: String, _ here: Point?) async throws -> [FoundPlace]? {
        guard let typed = typedAddress(text: text) else { return nil }
        let answer = try await service.places(typed.street, near: here, language: language)
        let streets = try rankedPlaces(answers: [answer], text: typed.street, around: here, here: here)
            .places.filter(\.isStreet)
        guard !streets.isEmpty else { return nil }
        return streets.map { street in
            var house = street
            house.name = "\(street.name), \(typed.number)"
            house.approximate = true
            return house
        }
    }

    /// The most comfortable first, unless the quickest was asked for: that is how the service gives them.
    nonisolated private static func inOrder(_ routes: [Counted], _ options: RouteOptions) -> [Counted] {
        guard options.style != .fastest else { return routes }
        return comfortOrder(choices: routes.map(\.facts)).map(Int.init).filter(routes.indices.contains)
            .map { routes[$0] }
    }

    /// The routes with what each is better in than the others.
    nonisolated static func ways(of routes: [Counted], numbers: [Int]? = nil) -> [Way] {
        let reasons = choiceReasons(choices: routes.map(\.facts))
        return zip(routes, reasons).enumerated().map { place, one in
            Way(
                id: numbers?[place] ?? place, choice: one.0.choice, reason: one.1, enters: one.0.enters,
                unlit: one.0.spots?.count, drier: one.0.drier)
        }
    }
}
