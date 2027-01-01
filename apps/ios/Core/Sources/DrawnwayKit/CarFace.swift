import DrawnwayCore
import Foundation
import SwiftUI

/// What the screen of the car shows now, in the words of the driver's language. The app puts it in
/// the templates of CarPlay, and decides nothing of it.
public enum CarFace: Equatable {
    /// Something has to be done on the phone first, as agreeing to the Terms.
    case setup(title: String, text: String)
    case home
    case busy
    case offer(CarOffer)
    case driving(CarTrip)
    case arrived(title: String, text: String)
}

/// A route shown before the trip, with the other ways to the same place.
public struct CarOffer: Equatable {
    public struct Option: Equatable, Identifiable {
        public let id: Int
        public let summary: String
        public let facts: String
    }

    /// The kept route, for two of one name.
    let kept: UUID?
    let reversed: Bool
    public let name: String
    /// Where it ends: two places can have one name.
    let end: Point?
    public let options: [Option]
    public let chosen: Int
    public let length: CarLength

    /// The same ways to the same place, whichever of them is chosen.
    public func isSame(as other: CarOffer) -> Bool {
        isSameRoute(as: other) && options == other.options
    }

    /// Whether a way of the other offer is in this one too. More ways may have come meanwhile.
    func still(has id: Int, of other: CarOffer) -> Bool {
        func facts(_ offer: CarOffer) -> String? { offer.options.first { $0.id == id }?.facts }
        return isSameRoute(as: other) && facts(self) != nil && facts(self) == facts(other)
    }

    private func isSameRoute(as other: CarOffer) -> Bool {
        kept == other.kept && reversed == other.reversed && name == other.name && end == other.end
    }
}

public struct CarTrip: Equatable {
    public let name: String
    /// What to do next, or what keeps that from being told.
    public let step: CarStep
    /// Nothing on a drive with no route.
    public let left: CarLength?
    public let secondsLeft: Double?
    public let muted: Bool
    public let offersWayBack: Bool
}

public struct CarStep: Equatable {
    public let symbol: String
    public let text: String
    /// Nothing for what is not at a place, as a lost signal.
    public let away: CarLength?
}

/// A distance as the core rounds it, for the car to write.
public struct CarLength: Equatable {
    public let amount: Double
    public let unit: UnitLength

    init(_ meters: Double, _ units: Units) {
        let shown = shownDistance(meters: meters, units: units)
        amount = shown.amount
        unit =
            switch shown.unit {
            case .meters: .meters
            case .kilometers: .kilometers
            case .feet: .feet
            case .miles: .miles
            }
    }

    public var measurement: Measurement<UnitLength> { Measurement(value: amount, unit: unit) }
}

public struct CarRoute: Identifiable, Equatable {
    public let id: UUID
    public let name: String
    public let facts: String
}

/// The words on the buttons of the car.
public enum CarWords {
    public static var routes: String { L("car_routes") }
    public static var noRoutes: String { L("car_no_routes") }
    public static var start: String { L("start") }
    public static var stop: String { L("stop") }
    public static var close: String { L("close") }
    public static var wayBack: String { L("way_back") }
    public static var goOn: String { L("resume_continue") }
    public static var noLocation: String { L("locate_not_allowed") }
    public static var otherRoutes: String { L("car_next_route") }
}

extension DriveModel {
    public var carFace: CarFace {
        guard settings.hasAgreed else { return .setup(title: L("car_setup_title"), text: L("car_setup_text")) }
        if driving { return .driving(carTrip) }
        if let totals = arrived {
            let text = "\(Shown.distance(totals.distanceM, settings.units)) · \(Shown.duration(totals.durationS))"
            return .arrived(title: L("arrived"), text: text)
        }
        // Another way being read leaves the offer where it is, or it would blink at each choice.
        if busy, route == nil || calculating { return .busy }
        if let route { return .offer(carOffer(route)) }
        return .home
    }

    /// The kept routes, as many as a driver looks through.
    public var carRoutes: [CarRoute] {
        routes.map { kept in
            CarRoute(id: kept.id, name: kept.name, facts: Shown.distance(kept.lengthM, settings.units))
        }
    }

    public func carOpen(_ id: UUID) async {
        guard let kept = routes.first(where: { $0.id == id }) else { return }
        await open(kept)
    }

    public func carChoose(_ id: Int) async {
        if let way = planner.ways.first(where: { $0.id == id }) { await choose(way) }
    }

    /// Starts with the way the car shows as chosen, and only what the car showed: the phone may
    /// have opened something else meanwhile.
    public func carStart(_ id: Int, of offer: CarOffer) async {
        planner.stopLooking()
        await opened()
        guard case .offer(let now) = carFace, now.still(has: id, of: offer) else { return }
        await carChoose(id)
        await go()
    }

    public var carMayLocate: Bool { locationAllowed }
    /// A trip the system ended, to go on with.
    public var carUnfinished: Bool { unfinished != nil }
    public func carGoOn() async { await goOn() }
    /// What a recorded drive came to is told in the car too.
    public func carStop() async {
        stop()
        await recorded()
    }
    public func carClose() async {
        if arrived != nil { return closeArrival() }
        // A way still being read would open the offer again.
        await opened()
        closeRoute()
    }
    public func carMute() { settings.muted.toggle() }
    public func carWayBack() async {
        wayBack.ask()
        await wayBack.ended()
    }

    /// What went wrong, told once: on the car when it was asked for there.
    public func carProblem() -> String? {
        defer {
            problem = nil
            needsSettings = false
            wayBack.dismiss()
        }
        if let trouble = problem ?? wayBack.problem?.text { return trouble }
        return carNotice()
    }

    public var hasCarNotice: Bool { driving && notice != nil }

    /// What came up on the road by itself, told once: here, when the car is connected.
    public func carNotice() -> String? {
        guard driving, let notice else { return nil }
        self.notice = nil
        return notice
    }

    private func carOffer(_ route: OpenRoute) -> CarOffer {
        let units = settings.units
        let ways = planner.ways.map { way in
            var facts = [Shown.duration(way.choice.timeS), Shown.distance(way.choice.lengthM, units)]
            if let street = way.avoidedPlace { facts.append(L("blocked_ways_through", street)) }
            if let trouble = planner.zoneTrouble { facts.append(trouble.text) }
            return CarOffer.Option(
                id: way.id, summary: way.why, facts: facts.joined(separator: " · "))
        }
        let only = CarOffer.Option(id: 0, summary: route.name, facts: Shown.distance(route.info.lengthM, units))
        return CarOffer(
            kept: route.kept?.id, reversed: route.reversed, name: route.name,
            end: planner.plan?.destination.point ?? route.info.geometry.last, options: ways.isEmpty ? [only] : ways,
            chosen: planner.chosen ?? 0,
            length: CarLength(route.info.lengthM, units))
    }

    private var carTrip: CarTrip {
        CarTrip(
            name: freely.on ? freely.text : route?.name ?? L("unnamed_route"), step: carStep,
            left: freely.on ? nil : CarLength(drive?.remainingM ?? route?.info.lengthM ?? 0, settings.units),
            secondsLeft: drive?.timeLeftS, muted: settings.muted, offersWayBack: drive?.wayBackOffered == true)
    }

    private var carStep: CarStep {
        if signalLost { return CarStep(symbol: "location.slash", text: L("signal_lost_title"), away: nil) }
        guard let drive else { return CarStep(symbol: "location", text: L("waiting_for_gps"), away: nil) }
        if drive.offRoute, !drive.wayBack {
            let away = drive.offRouteByM.map { CarLength($0, settings.units) }
            return CarStep(symbol: "exclamationmark.triangle.fill", text: L("off_route"), away: away)
        }
        if freely.on { return CarStep(symbol: freely.symbol, text: freely.text, away: nil) }
        guard let next = drive.next else { return CarStep(symbol: "location", text: L("waiting_for_gps"), away: nil) }
        let text = [next.sign.text, next.leadsTo(wayBack: drive.wayBack)].compactMap(\.self)
        return CarStep(
            symbol: next.sign.symbol, text: text.joined(separator: " · "),
            away: CarLength(next.distanceM, settings.units))
    }
}

/// The map on the screen of the car: nothing else may be drawn there.
public struct CarMap<Map: View>: View {
    private let model: DriveModel
    private let map: (MapScene, Binding<Bool>) -> Map
    @Environment(\.colorScheme) private var carScheme

    public init(model: DriveModel, @ViewBuilder map: @escaping (MapScene, Binding<Bool>) -> Map) {
        self.model = model
        self.map = map
    }

    public var body: some View {
        // Before the yes nothing is asked of any server, and the map asks for its tiles.
        if model.settings.hasAgreed {
            map(scene, .constant(true)).ignoresSafeArea()
                .overlay(alignment: .bottomTrailing) { MapCredit().padding(4) }
        } else {
            Palette.navy.ignoresSafeArea()
        }
    }

    private var scene: MapScene {
        var scene = MapScene(model: model, night: (model.chosenScheme ?? carScheme) == .dark, inCar: true)
        // The car puts the next turn beside the map, and says so in its safe area.
        scene.coveredLeading = 1
        return scene
    }
}
