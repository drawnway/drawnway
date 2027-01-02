import DrawnwayCore
import Foundation

/// Going to a place, for a driver who brings no route of their own.
extension DriveModel {
    /// Where the phone was last seen, when the driver allowed it. Nothing is asked for it.
    private var lastPlace: Point? { locationAllowed ? positions.last : nil }

    func find(_ text: String) async throws -> [FoundPlace] { try await planner.find(text, near: lastPlace) }

    func search() async { await planner.search(near: lastPlace) }

    /// Offers the routes to a place, and shows the first. Choosing another or none costs nothing.
    func routes(to place: FoundPlace) async { await routes(of: Plan(destination: place)) }

    private enum Outcome {
        case shown, failed
        /// The driver went on to something else.
        case left
    }

    @discardableResult
    private func routes(of plan: Plan, bestOrder: Bool = false) async -> Outcome {
        let outcome = await calculate(plan, bestOrder: bestOrder)
        // The route on the screen goes through what the driver asked to avoid since it was calculated.
        if outcome == .failed, unmet, planner.plan != nil || route?.calculated == true { closeRoute() }
        // Those now offered, or those of before when there are no others.
        if outcome != .left { lookFurther() }
        return outcome
    }

    /// Looks for more ways than those offered, as far as the driver lets it.
    func lookFurther() {
        guard !driving, let further = settings.further else { return planner.stopLooking() }
        let mine = request
        planner.lookFurther(further) { [weak self] way in
            guard let self, mine == request, !driving else { return }
            await show(way)
        }
    }

    private func calculate(_ plan: Plan, bestOrder: Bool) async -> Outcome {
        guard !driving, !loading else { return .left }
        let mine = leaveRequest()
        let allowed = await mayLocate()
        guard mine == request, !driving else { return .left }
        guard allowed else { return .failed }
        wanted = plan
        let here = await positions.here()
        guard mine == request else { return .left }
        guard let here else {
            wanted = nil
            problem = L("error_no_position")
            return .failed
        }
        let trouble = await planner.routes(
            of: plan, from: here, options: settings.routeOptions, bestOrder: bestOrder)
        guard mine == request else { return .left }
        wanted = nil
        guard trouble == nil, let way = planner.way else {
            problem = trouble ?? L("error_no_road")
            return .failed
        }
        unmet = false
        await show(way)
        return .shown
    }

    // MARK: Stops

    /// What is asked for and not answered yet, or else what the routes offered are of.
    var plan: Plan? { wanted ?? planner.plan }

    /// Nothing changes unless there is a route through them all.
    private func change(bestOrder: Bool = false, _ change: (inout [Stop]) -> Void) async {
        guard let before = self.plan else { return }
        var plan = before
        change(&plan.stops)
        guard bestOrder || plan != before else { return }
        await routes(of: plan, bestOrder: bestOrder)
    }

    func addStop(_ place: FoundPlace) async {
        guard plan?.takesStops == true else { return }
        await change { $0.append(Stop(id: UUID(), name: place.name, point: place.point)) }
    }

    func stop(at place: NearbyPlace) async {
        await addStop(place.found(named: place.shownName))
    }

    /// The trip ends at a car park, still for the place it was for.
    func park(at lot: NearbyPlace) async {
        guard mayPark, let before = plan else { return }
        let place = before.place
        var plan = before
        plan.destination = lot.found(named: lot.name ?? place.name)
        plan.parksFor = place
        await routes(of: plan)
    }

    func removeStop(_ id: UUID) async { await change { $0.removeAll { $0.id == id } } }

    func moveStop(_ id: UUID, by places: Int) async {
        await change { stops in
            guard let from = stops.firstIndex(where: { $0.id == id }), stops.indices.contains(from + places) else {
                return
            }
            stops.swapAt(from, from + places)
        }
    }

    func putStopsInBestOrder() async { await change(bestOrder: true) { _ in } }

    // MARK: Places kept and avoided

    /// A long press on the map. While driving it means nothing: a finger there only looks around.
    public func press(_ place: Point) { if !driving, !busy, marker == nil, drawer == nil { pressed = place } }

    /// Whether it was saved.
    @discardableResult
    func save(_ place: FoundPlace, as mark: PlaceMark? = nil) -> Bool {
        trying { () throws(PlaceTrouble) in try saved.keep(place, as: mark) }
    }

    func rename(_ place: SavedPlace, to name: String) {
        trying { () throws(PlaceTrouble) in try saved.rename(place.id, to: name) }
    }

    func forget(_ place: SavedPlace) { trying { () throws(PlaceTrouble) in try saved.forget(place.id) } }

    @discardableResult
    private func trying(_ work: () throws(PlaceTrouble) -> Void) -> Bool {
        do {
            try work()
            return true
        } catch {
            problem = error.text
            return false
        }
    }

    /// The streets of a name, to pick the one to avoid.
    func streets(_ name: String) async throws -> [FoundPlace] { try await planner.streets(name, near: lastPlace) }

    /// Puts a street on the list. `offerAgain` is then due. Returns whether it is there: not when it was
    /// called off meanwhile.
    func keepOff(street: FoundPlace) async -> Bool {
        // No trip begins on a route that is about to change.
        owed = true
        let whole = await planner.whole(street)
        let kept =
            !Task.isCancelled
            && changing { () throws(AvoidTrouble) in try avoided.add(whole, name: street.name) }
        owed = kept
        return kept
    }

    func avoid(spot: Point) async {
        guard changing({ () throws(AvoidTrouble) in try avoided.add(.spot(point: spot), name: nil) }) else { return }
        notice = L("refused_list_saved")
        await offerAgain(avoidsMore: true)
    }

    func setAvoided(_ entry: RefusedEntry, on: Bool) async {
        if changing({ () throws(AvoidTrouble) in try avoided.set(entry.id, on: on) }) {
            await offerAgain(avoidsMore: on)
        }
    }

    func setAvoided(_ entry: RefusedEntry, hours: RefusedHours?) async {
        if changing({ () throws(AvoidTrouble) in try avoided.set(entry.id, hours: hours) }) {
            await offerAgain(avoidsMore: true)
        }
    }

    /// What is always avoided and matters to the trip being planned.
    var avoidedHere: [RefusedEntry] {
        guard let plan, !driving, let route, route.calculated else { return [] }
        let way = route.info.geometry.prefix(1) + plan.stops.map(\.point) + [plan.destination.point]
        return avoided.near(
            Array(way), lifted: plan.lifted,
            met: planner.way?.avoidedPlaces ?? [])
    }

    /// Lets a street or a place through on this trip only, or avoids it again. The list stays as it is.
    func lift(_ entry: RefusedEntry, _ lifts: Bool) async {
        guard let before = plan, !driving else { return }
        var plan = before
        if lifts { plan.lifted.insert(entry.id) } else { plan.lifted.remove(entry.id) }
        guard plan != before else { return }
        if !lifts { unmet = true }
        await routes(of: plan)
    }

    func removeAvoided(_ entry: RefusedEntry) async {
        if changing({ () throws(AvoidTrouble) in try avoided.remove(entry.id) }) {
            // The next one on the list can be given its number.
            planner.forgetLift(entry.id)
            wanted?.lifted.remove(entry.id)
            await offerAgain(avoidsMore: false)
        }
    }

    func changing(_ change: () throws(AvoidTrouble) -> Void) -> Bool {
        do {
            try change()
            // What was answered for the list as it was is asked again.
            if correction != .asking { correction = .none }
            lookAtRoute()
            return true
        } catch {
            problem = error.text
            return false
        }
    }

    /// The routes on offer, or on their way, are of the list as it was: they are calculated again. When
    /// that fails and there is more to avoid, the one of before is not offered any more.
    func offerAgain(avoidsMore: Bool) async {
        owed = false
        edits += 1
        defer { edits -= 1 }
        await opened()
        guard var plan, !driving else { return }
        // One let through can be gone from the list since.
        plan.lifted.formIntersection(avoided.entries.map(\.id))
        // Until a route without it is shown, whatever else is asked for meanwhile.
        if avoidsMore { unmet = true }
        await routes(of: plan)
    }

    func choose(_ way: Way) async {
        guard !driving, !loading else { return }
        let shown = way.id == planner.chosen
        planner.choose(way)
        if !shown { await show(way) }
    }
}

extension Settings {
    var routeOptions: RouteOptions {
        RouteOptions(
            style: fastest ? .fastest : .comfortable, avoidHighways: avoidHighways, avoidTolls: avoidTolls,
            vehicleKind: .car, avoidFerries: avoidFerries, avoidUnpaved: avoidUnpaved)
    }
}
