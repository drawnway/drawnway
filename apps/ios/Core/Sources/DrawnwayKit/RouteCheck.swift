import DrawnwayCore
import Foundation

/// What is kept beside a route driven one way: the line with the ways around in it, and what the driver
/// said of the line as it was brought. The file of the route itself is never changed.
struct Beside: Codable, Equatable, Sendable {
    struct Corrected: Codable, Equatable, Sendable {
        /// In the direction it is driven.
        let gpx: Data
        /// It goes around a street that is closed on this day only.
        var day: String?
        var chosen = true
        /// The entries of the driver's list it was made for. Any other is asked about.
        var entries: [UInt32] = []
        /// What was still on it when it was first looked at: no way around that was found. Nothing before.
        var left: [Told]?
        /// What the driver drives anyway since then.
        var asDrawn: [Told] = []

        func isGood(on today: String) -> Bool { day == nil || day == today }
    }

    var corrected: Corrected?
    /// What the driver drives anyway.
    var asDrawn: [Told] = []
}

/// A problem the driver knows of, to tell it from a new one.
struct Told: Codable, Equatable, Sendable {
    private static let sameM = 1.0

    let kind: String
    let refused: UInt32?
    let road: String?
    let fromM: Double
    let toM: Double

    init(_ problem: RouteProblem) {
        kind = String(describing: problem.kind)
        refused = problem.refused
        road = problem.road
        fromM = problem.fromM
        toM = problem.toM
    }

    func isAbout(_ problem: RouteProblem) -> Bool {
        kind == String(describing: problem.kind) && refused == problem.refused && road == problem.road
            && abs(fromM - problem.fromM) <= Self.sameM && abs(toM - problem.toM) <= Self.sameM
    }
}

/// What the corrected line of a route goes around, as it was made since the app was opened.
struct WentAround: Equatable {
    let id: UUID
    let reversed: Bool
    /// On the line as it was brought.
    let problems: [RouteProblem]
}

/// How far the driver's yes to a way around got.
enum Correction: Equatable {
    case none, asking, noneFound
    /// Why it could not be asked for.
    case failed(String)
}

struct Closings {
    let load: UInt64
    let files: [Data]
    /// Not while one of them could not be had.
    let complete: Bool
}

/// What the map says of the turns along the route of a load.
struct TurnRules {
    let load: UInt64
    let text: String
}

/// The check of the route of a load.
struct CheckedRoute: Equatable {
    let load: UInt64
    let found: RouteCheck
}

extension RouteProblem {
    /// Tells it from the others of the same route. Two can begin at one place.
    var key: String { "\(kind) \(refused ?? 0) \(fromM)" }

    /// What it means for the driver, with the name of the road where it has one.
    var text: String {
        switch kind {
        case .noRoad: road.map { L("ask_no_road", $0) } ?? L("ask_no_road_unnamed")
        case .wrongWay: road.map { L("ask_wrong_way", $0) } ?? L("ask_wrong_way_unnamed")
        case .notForCars: road.map { L("ask_not_cars", $0) } ?? L("ask_not_cars_unnamed")
        case .bannedTurn: L("ask_banned_turn")
        case .closedNow: road.map { L("ask_closed_now", $0) } ?? L("ask_closed_now_unnamed")
        case .lowBridge: road.map { L("ask_low_bridge", $0) } ?? L("ask_low_bridge_unnamed")
        case .narrowRoad: road.map { L("ask_narrow", $0) } ?? L("ask_narrow_unnamed")
        case .weakRoad: road.map { L("ask_weak", $0) } ?? L("ask_weak_unnamed")
        case .refusedStreet: road.map { L("ask_street", $0) } ?? L("ask_street_unnamed")
        case .refusedSpot: road.map { L("ask_spot", $0) } ?? L("ask_spot_unnamed")
        case .refusedArea: road.map { L("ask_area", $0) } ?? L("ask_area_unnamed")
        }
    }

    /// Of the driver's own list, or of the clock: what a line calculated on another day can run into too.
    fileprivate var comesLater: Bool { refused != nil || kind == .closedNow }
    fileprivate var warned: WarnedStretch { WarnedStretch(fromM: fromM, toM: toM, kind: kind) }
}

extension Forbidden {
    var text: String? {
        switch self {
        case .none: nil
        case .first: L("forbidden_first")
        case .choose: L("forbidden_choose")
        case .unsolved: L("forbidden_unsolved")
        case .remains: L("forbidden_remains")
        }
    }
}

/// Holding the open route against the map, the clock and the list of the driver. A line that was brought
/// is changed only after a yes, and never during a trip.
extension DriveModel {
    /// What is wrong on the line that is open.
    var problems: [RouteProblem] {
        guard let checked, checked.load == route?.info.load else { return [] }
        return checked.found.problems
    }

    /// Where the law lets no car through, with the stretches no way around could leave as drawn.
    private var forbiddenOnes: [RouteProblem] {
        let all = problems
        return toBeRecalculated(found: all.map(\.warned)).map(Int.init).filter(all.indices.contains).map { all[$0] }
    }

    /// What the driver has not answered yet.
    var question: [RouteProblem] {
        guard let route, !driving, correction == .none else { return [] }
        if route.corrected {
            guard let made = beside.corrected else { return [] }
            return problems.filter { found in
                if made.asDrawn.contains(where: { $0.isAbout(found) }) { return false }
                // Nobody looked for a way around what was put on the list since.
                if let entry = found.refused, !made.entries.contains(entry) { return true }
                return made.left.map { left in !left.contains { $0.isAbout(found) } } ?? false
            }
        }
        if fixed != nil { return [] }
        let must = forbiddenOnes
        return problems.filter { found in
            must.contains(found) || !beside.asDrawn.contains { $0.isAbout(found) }
        }
    }

    /// What the corrected line on the screen never enters. Not what it goes around only in part, which is told
    /// with the problems it still has.
    var goneAround: [RouteProblem] {
        guard let route, route.corrected, checked?.load == route.info.load, let around, around.id == route.kept?.id,
            around.reversed == route.reversed
        else { return [] }
        let left = problems
        return around.problems.filter { was in
            !left.contains { $0.kind == was.kind && $0.refused == was.refused && $0.road == was.road }
        }
    }

    func mustGoAround(_ problem: RouteProblem) -> Bool { forbiddenOnes.contains(problem) }

    /// The corrected line, when there is one that is good today.
    var fixed: Beside.Corrected? { goodToday(beside) }

    func goodToday(_ beside: Beside) -> Beside.Corrected? {
        beside.corrected.flatMap { $0.isGood(on: today) ? $0 : nil }
    }

    /// What the problems of the line mean for setting off.
    var forbidden: Forbidden {
        guard let route else { return .none }
        // Something new on a corrected line was not answered by it.
        let corrected = route.corrected && !question.contains(where: mustGoAround)
        let way: WayAround? =
            switch correction {
            case .asking: .asked
            case .noneFound: .noneFound
            case .failed: .unknown
            case .none: corrected || (!route.corrected && fixed != nil) ? .found : nil
            }
        return forbiddenOn(onLine: problems.map(\.kind), corrected: corrected, way: way)
    }

    var mayStart: Bool { route?.sample != true && letsGo(forbidden: forbidden) }

    private var today: String { LocalTime.day.string(from: clock()) }

    // MARK: Looking

    /// Looks again at the line that is open: its roads became known, the list of the driver changed, or
    /// a street closed meanwhile.
    func lookAtRoute() {
        looking?.cancel()
        checking?.cancel()
        guard let route, !route.calculated, !route.sample, !route.replaced else {
            checked = nil
            return
        }
        let load = route.info.load
        if checked?.load != load { checked = nil }
        if settings.lookups != true || asking?.load != load { stopAsking() }
        let (file, reversed) = route.driven
        let entries = avoided.inForce().entries
        let asks = settings.lookups == true
        let options = settings.routeOptions
        let at = clock()
        let moment = (Int64(at.timeIntervalSince1970 * 1000), Int16(TimeZone.current.secondsFromGMT(for: at) / 60))

        /// Nothing when the file cannot be checked.
        @Sendable func check(_ limits: Data?, _ closings: (files: [Data], complete: Bool), _ rules: String?) async
            -> RouteCheck?
        {
            try? await Task.detached {
                var found = try routeCheckKept(bytes: file, reversed: reversed, limits: limits, refused: entries)
                if let rules {
                    // The hours of the roads come from the files, which are newer, when they are all here.
                    let withTurns = try? routeCheckWithRules(
                        bytes: file, reversed: reversed, check: found, kept: rules, options: options,
                        nowMs: moment.0, utcOffsetMin: moment.1, newerHours: closings.complete)
                    found = withTurns ?? found
                }
                let files = closings.files.filter { !$0.isEmpty }
                // Files with a gap would take away what the rules say of the hours there.
                guard closings.complete || !found.turnsChecked, !files.isEmpty else { return found }
                // A file that cannot be read says nothing of the rest.
                let withHours = try? routeCheckWithHours(
                    bytes: file, reversed: reversed, check: found, files: files, options: options, nowMs: moment.0,
                    utcOffsetMin: moment.1)
                return withHours ?? found
            }.value
        }

        let first = Task { [weak self, closedRoads] in
            guard let self else { return }
            let limits = await keptLimits()
            var files = closings.flatMap { $0.load == load ? ($0.files, $0.complete) : nil }
            if files == nil { files = await closedRoads.kept(tiles(file, reversed)) }
            guard let found = await check(limits, files ?? ([], false), await keptRules()) else { return }
            take(found, of: load, whole: !asks || (knowsClosings(of: load) && knowsTurns(found)))
        }
        looking = first
        checking = Task { [weak self, closedRoads] in
            await first.value
            guard let self, asks, !Task.isCancelled else { return }
            if !knowsClosings(of: load) {
                let (files, complete) = await closedRoads.files(tiles(file, reversed))
                guard !Task.isCancelled, self.route?.info.load == load else { return }
                closings = Closings(load: load, files: files, complete: complete)
                let found = await check(await keptLimits(), (files, complete), await keptRules())
                guard let found else { return }
                take(found, of: load, whole: complete && knowsTurns(found))
            }
            guard let now = checked, now.load == load, !knowsTurns(now.found), !Task.isCancelled else { return }
            await askTurns(load, file, reversed, options)
            guard !Task.isCancelled, self.route?.info.load == load else { return }
            let files = closings.map { ($0.files, $0.complete) } ?? ([], false)
            guard let found = await check(await keptLimits(), files, await keptRules()) else { return }
            take(found, of: load, whole: knowsClosings(of: load))
        }
    }

    /// Whether there is nothing to ask of the turns. The router knows them, and a line it calculated has
    /// none that is banned.
    private func knowsTurns(_ found: RouteCheck) -> Bool {
        found.turnsChecked || (route.map { $0.kept?.searched != nil && !$0.corrected } ?? true)
    }

    /// One question for a route, however often it is looked at meanwhile, and none begun during a trip.
    private func askTurns(_ load: UInt64, _ file: Data, _ reversed: Bool, _ options: RouteOptions) async {
        if let asking, asking.load == load { return await asking.task.value }
        // What was told of this line is not asked again, even if the core made nothing of it.
        guard !driving, turns?.load != load else { return }
        let task = Task { [weak self] in
            guard let text = await self?.askRules(file, reversed, options), !Task.isCancelled else { return }
            guard let self, route?.info.load == load else { return }
            turns = TurnRules(load: load, text: text)
            await keepRules()
        }
        asking = (load, task)
        await task.value
        if asking?.task == task { asking = nil }
    }

    func stopAsking() {
        asking?.task.cancel()
        asking = nil
    }

    /// What the phone has of the turns of the open route.
    private func keptRules() async -> String? {
        guard let route else { return nil }
        if let turns, turns.load == route.info.load { return turns.text }
        guard let id = route.sameKept?.id else { return nil }
        return await shelf.rules(of: id, reversed: route.reversed, corrected: route.corrected)
    }

    private func keepRules() async {
        guard let turns, let route, turns.load == route.info.load, let id = route.sameKept?.id else { return }
        await shelf.keep(
            rules: turns.text, under: route.file, of: id, reversed: route.reversed, corrected: route.corrected)
    }

    /// Nothing when no map service answers, or its answer cannot be read.
    private nonisolated func askRules(_ file: Data, _ reversed: Bool, _ options: RouteOptions) async -> String? {
        guard let query = try? routeRulesQuery(bytes: file, reversed: reversed, options: options) else { return nil }
        return try? await service.roads(query) { answer in
            try? await Task.detached {
                try routeRulesKept(bytes: file, reversed: reversed, answer: answer, options: options)
            }.value
        }
    }

    private func knowsClosings(of load: UInt64) -> Bool { closings?.load == load && closings?.complete == true }

    private nonisolated func tiles(_ file: Data, _ reversed: Bool) -> [RoadTile] {
        (try? routeHoursTiles(bytes: file, reversed: reversed)) ?? []
    }

    /// A street closes and opens while the route stands on the screen, and while it is driven.
    func lookEachMinute() {
        minutes?.cancel()
        minutes = Task { [weak self, minute] in
            while true {
                do { try await Task.sleep(for: minute) } catch { return }
                guard let self, let route else { return }
                if !driving, !busy, route.corrected, fixed == nil, let kept = route.kept {
                    // It went around what is closed on another day.
                    return await open(kept, reversed: route.reversed)
                }
                // Also to ask again for what could not be had.
                let closes = closings.map { !$0.complete || $0.files.contains { !$0.isEmpty } } ?? false
                let found = checked.flatMap { $0.load == route.info.load ? $0.found : nil }
                let lacksTurns = !driving && settings.lookups == true && found.map(knowsTurns) == false
                let changes = found?.changesWithTheHour == true
                if closes || changes || lacksTurns || avoided.changesWithTheHour { lookAtRoute() }
            }
        }
    }

    /// Ends when what the phone has was held against the route. A look can take the place of another.
    func seen() async {
        while let now = looking {
            await now.value
            if looking == now { return }
        }
    }

    /// For the tests. Ends when there is nothing more to look for.
    func looked() async {
        while let now = checking {
            await now.value
            if checking == now { return }
        }
    }

    /// `whole` when there is nothing more to look for.
    private func take(_ found: RouteCheck, of load: UInt64, whole: Bool) {
        guard !Task.isCancelled, let route, route.info.load == load else { return }
        var found = found
        // A line the router calculated follows the roads already.
        if route.kept?.searched != nil, !route.corrected { found.problems.removeAll { !$0.comesLater } }
        checked = CheckedRoute(load: load, found: found)
        // The answer of before does not speak of what closed since.
        switch correction {
        case .noneFound, .failed:
            if !forbiddenOnes.allSatisfy({ one in tried.contains { $0.isAbout(one) } }) { correction = .none }
        case .none, .asking: break
        }
        warn(load, found.problems.map(\.warned))
        if whole, found.roadsChecked, route.corrected, beside.corrected?.left == nil {
            beside.corrected?.left = found.problems.map(Told.init)
            Task { await keepBeside() }
        }
    }

    // MARK: The driver's answer

    /// The driver's yes to a way around `chosen`. What the law forbids is always gone around, and what is
    /// neither stays as drawn.
    func goAround(_ chosen: [RouteProblem]) async {
        guard let route, !driving, !busy else { return }
        tried = problems.map(Told.init)
        // The way around is kept beside the route, and a route that could not be kept has no place for it.
        guard route.kept != nil else {
            correction = .failed(L("error_library"))
            return
        }
        let asked = question
        let yes = asked.filter { mustGoAround($0) || chosen.contains($0) }
        guard !yes.isEmpty else { return }
        let mine = leaveRequest()
        correction = .asking
        let (file, reversed) = route.driven
        let backwards = route.reversed
        let (entries, options) = (avoided.inForce().entries, settings.routeOptions)
        /// Whether the answer is still waited for, and about the list as it is. What was asked of an older one is asked anew.
        func isWanted() -> Bool {
            guard mine == request else { return false }
            let isSame = entries == avoided.inForce().entries
            if !isSame { correction = .none }
            return isSame
        }
        do {
            let plan = try await Task.detached {
                try routeCorrections(
                    bytes: file, reversed: reversed, problems: yes, options: options, refused: entries)
            }.value
            guard isWanted() else { return }
            if plan.tooMany {
                correction = .failed(L("route_version_too_many"))
                return
            }
            var answers: [RouteCorrectionAnswer] = []
            for one in plan.asked {
                let way = try await planner.wayAround(one)
                guard isWanted() else { return }
                answers.append(RouteCorrectionAnswer(fromM: one.fromM, toM: one.toM, answer: way))
            }
            let (ways, name) = (answers, route.name)
            let made = try await Task.detached {
                try correctedRoute(
                    bytes: file, reversed: reversed, problems: yes, answers: ways, refused: entries, name: name)
            }.value
            guard isWanted() else { return }
            guard made.replaced > 0 else {
                correction = .noneFound
                return
            }
            let day = yes.contains { $0.kind == .closedNow } ? today : fixed?.day
            let before = beside
            if !route.corrected { beside.asDrawn += asked.filter { !yes.contains($0) }.map(Told.init) }
            beside.corrected = Beside.Corrected(
                gpx: made.gpx, day: day, entries: entries.map(\.id),
                // With more than one answer can hold, the rest is asked about next.
                left: made.notAsked.isEmpty ? nil : [])
            guard await keepBeside() else {
                beside = before
                correction = .failed(L("error_library"))
                return
            }
            guard mine == request else { return }
            correction = .none
            if let id = route.kept?.id {
                // What an earlier correction of the same line went around it still does.
                let before =
                    route.corrected && around?.id == id && around?.reversed == backwards ? around?.problems ?? [] : []
                let stays = made.noWayAround + made.notAsked
                around = WentAround(
                    id: id, reversed: backwards, problems: before + yes.filter { !stays.contains($0) })
            }
            // Also when it takes the place of a corrected line.
            if let kept = self.route?.kept { await open(kept, reversed: backwards) }
        } catch {
            guard isWanted() else { return }
            correction = .failed((error as? RoadProblem)?.text ?? L("route_check_failed"))
        }
    }

    /// The driver keeps the line as it is. Not where no car may go.
    func keepAsDrawn() async {
        let asked = question.filter { !mustGoAround($0) }.map(Told.init)
        if route?.corrected == true {
            beside.corrected?.asDrawn += asked
        } else {
            beside.asDrawn += asked
        }
        await keepBeside()
    }

    /// Opens the corrected line, or the one that was brought.
    func show(corrected: Bool) async {
        guard !driving, !busy, let route, let kept = route.kept, route.corrected != corrected else { return }
        if corrected, fixed == nil { return }
        beside.corrected?.chosen = corrected
        await keepBeside()
        await open(kept, reversed: route.reversed)
    }

    func askAgain() { correction = .none }
}
