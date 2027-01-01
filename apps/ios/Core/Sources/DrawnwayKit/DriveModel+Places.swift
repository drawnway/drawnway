import DrawnwayCore
import Foundation

/// Going to a place, for a driver who brings no route of their own.
extension DriveModel {
    /// Where the phone was last seen, when the driver allowed it. Nothing is asked for it.
    private var lastPlace: Point? { locationAllowed ? positions.last : nil }

    func search() async { await planner.search(near: lastPlace) }

    /// Offers the routes to a place, and shows the first. Choosing another or none costs nothing.
    func routes(to place: FoundPlace) async { await routes(of: Plan(destination: place)) }

    private func routes(of plan: Plan, bestOrder: Bool = false) async {
        guard !driving, !loading else { return }
        let mine = leaveRequest()
        guard await mayLocate(), mine == request else { return }
        preparing = true
        let here = await positions.here()
        guard mine == request, !driving else { return }
        preparing = false
        guard let here else {
            problem = L("error_no_position")
            return
        }
        await planner.routes(of: plan, from: here, options: settings.routeOptions, bestOrder: bestOrder)
        guard mine == request, !driving else { return }
        if let trouble = planner.problem {
            planner.problem = nil
            problem = trouble
            return
        }
        if let way = planner.way { await show(way) }
    }

    // MARK: Stops

    /// Nothing changes unless there is a route through them all.
    private func change(bestOrder: Bool = false, _ change: (inout [Stop]) -> Void) async {
        guard var plan = planner.plan else { return }
        change(&plan.stops)
        guard bestOrder || plan != planner.plan else { return }
        await routes(of: plan, bestOrder: bestOrder)
    }

    func addStop(_ place: FoundPlace) async {
        guard planner.plan?.takesStops == true else { return }
        await change { $0.append(Stop(id: UUID(), name: place.name, point: place.point)) }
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
    public func press(_ place: Point) { if !driving, !busy { pressed = place } }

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

    func avoid(street: FoundPlace) async {
        let whole = await planner.whole(street)
        await avoiding { () throws(AvoidTrouble) in try avoided.add(whole, name: street.name) }
    }

    func avoid(spot: Point) async {
        await avoiding { () throws(AvoidTrouble) in try avoided.add(.spot(point: spot), name: nil) }
    }

    func setAvoided(_ entry: RefusedEntry, on: Bool) async {
        await avoiding { () throws(AvoidTrouble) in try avoided.set(entry.id, on: on) }
    }

    func removeAvoided(_ entry: RefusedEntry) async {
        await avoiding { () throws(AvoidTrouble) in try avoided.remove(entry.id) }
    }

    /// The routes on offer were calculated with the list as it was: they are calculated again.
    private func avoiding(_ change: () throws(AvoidTrouble) -> Void) async {
        do {
            try change()
        } catch {
            problem = error.text
            return
        }
        if let plan = planner.plan, !driving { await routes(of: plan) }
    }

    func choose(_ way: Way) async {
        guard !driving, !loading, way.id != planner.chosen else { return }
        planner.choose(way)
        await show(way)
    }
}

extension Settings {
    var routeOptions: RouteOptions {
        RouteOptions(
            style: fastest ? .fastest : .comfortable, avoidHighways: avoidHighways, avoidTolls: avoidTolls,
            vehicleKind: .car, avoidFerries: avoidFerries, avoidUnpaved: avoidUnpaved)
    }
}
