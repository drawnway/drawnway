import DrawnwayCore
import Foundation

/// Going to a place, for a driver who brings no route of their own.
extension DriveModel {
    /// Where the phone was last seen, when the driver allowed it. Nothing is asked for it.
    private var lastPlace: Point? { locationAllowed ? positions.last : nil }

    func search() async { await planner.search(near: lastPlace) }

    /// Offers the routes to a place, and shows the first. Choosing another or none costs nothing.
    func routes(to place: FoundPlace) async {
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
        await planner.routes(from: here, to: place, options: settings.routeOptions)
        guard mine == request, !driving else { return }
        if let trouble = planner.problem {
            planner.problem = nil
            problem = trouble
        }
        if let way = planner.way { await show(way) }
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
