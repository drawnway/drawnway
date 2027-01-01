import DrawnwayCore
import Foundation
import Observation
import os

extension DriveModel {
    /// The request for the way to the charger the driver heads for, in place of the one back to the line.
    fileprivate func wayToCharger(_ charger: Point) -> String? {
        guard let here = drive?.position else { return nil }
        let held = avoided.inForce(lifting: planner.plan?.lifted ?? [])
        return try? roadLegRequest(
            from: here, to: charger, options: settings.routeOptions, avoided: held.closed + held.spots,
            streets: held.streets(near: [here, charger]), onto: [])
    }

    func towardCharger(insteadOf request: String) -> String? {
        switch electric.heading {
        case .line: request
        case .charger(let place): wayToCharger(place)
        case .nowhere: nil
        }
    }
}

/// The battery of an electric car: whether it lasts for the open route, and, while it is driven, what is left and
/// the way to a charger. The line of the route is never changed: the way to a charger is a path of its own,
/// and the way back leads to the line again.
@MainActor @Observable
final class ElectricDrive {
    /// What the driver did about the chargers beside the open route.
    enum Asked: Equatable {
        case no, asking, failed
    }

    /// Where a request for the way back is to lead.
    enum Heading: Equatable {
        case line
        case charger(Point)
        /// The charger was given up with no other in reach: nobody is sent on.
        case nowhere
    }

    private static let log = Logger(subsystem: "app.drawnway", category: "battery")

    // MARK: Before the trip

    /// What the battery does for the open route.
    private(set) var plan: ChargePlan?
    private(set) var asked = Asked.no
    private(set) var countingHills = false
    private(set) var hillsFailed = false
    /// The route the chargers and the heights are of.
    private var chargers: (load: UInt64, answer: Data)?
    private var heights: (load: UInt64, found: RouteHeights)?

    // MARK: During the trip

    private(set) var live: LiveCharge?
    /// The charger the driver is going to.
    private(set) var target: NearbyPlace?
    private(set) var atCharger = false
    private(set) var asking = false
    private(set) var failed = false
    /// No charger can be got to with what is left.
    private(set) var none = false
    private(set) var holding = false
    /// After arrival: the estimate, for the driver to say what the car shows.
    private(set) var arrivedPercent: Int?

    /// It owns this, and a question under way does not keep it.
    @ObservationIgnored private weak var model: DriveModel?
    @ObservationIgnored private var meter: TripCharge?
    /// Taken or broken on this trip, for a meter made anew.
    @ObservationIgnored private var givenUp: [Point] = []
    /// How often the charge was told: an answer from before the last one is of an older charge.
    @ObservationIgnored private var tellings = 0
    @ObservationIgnored private var seen: ElectricCar?
    @ObservationIgnored private var built: (load: UInt64, car: ElectricCar)?
    @ObservationIgnored private var building: Task<Void, Never>?
    @ObservationIgnored private var search: Task<Void, Never>?
    @ObservationIgnored private var planning: Task<Void, Never>?
    @ObservationIgnored private var looking: Task<Void, Never>?
    @ObservationIgnored private var climbing: Task<Void, Never>?

    init(model: DriveModel) { self.model = model }

    var car: ElectricCar? { model.map(\.settings.electricCar) }

    /// The charge the car has: as the driver said before leaving, then as it is used on the way.
    var percent: Int {
        get { model?.settings.chargePercent ?? 80 }
        set {
            model?.settings.chargePercent = min(max(newValue, 0), 100)
            replan()
        }
    }

    /// Whether the driver is headed somewhere else than the route.
    var detouring: Bool { target != nil || holding }

    var heading: Heading {
        if let target { return .charger(target.position) }
        return holding ? .nowhere : .line
    }

    /// For the tests.
    func ended() async {
        for work in [building, search, planning, looking, climbing] { await work?.value }
    }

    // MARK: The open route

    var knowsChargers: Bool { model?.route.map { $0.info.load == chargers?.load } ?? false }
    var countsHills: Bool { model?.route.map { $0.info.load == heights?.load } ?? false }

    /// Another route, another car, or something more known of the route.
    func replan() {
        planning?.cancel()
        guard let model, let route = model.route?.info, !model.driving,
            let battery = car?.battery(Double(percent)), let needs = car?.needs
        else {
            plan = nil
            return
        }
        let ground = ground(of: route.load)
        planning = Task { [weak self] in
            let found = await Task.detached {
                try? chargePlan(
                    line: route.geometry, battery: battery, needs: needs, answer: ground.chargers,
                    heights: ground.heights, roads: ground.roads)
            }.value
            guard let self, !Task.isCancelled else { return }
            plan = found
        }
    }

    /// The battery is looked at again only when the car is another one: every switch of the settings ends here.
    func carChanged() {
        guard let car, car != seen else { return }
        seen = car
        replan()
        model?.chargersWantedChanged()
    }

    /// Another route is on the screen.
    func routeChanged() {
        looking?.cancel()
        climbing?.cancel()
        plan = nil
        (asked, countingHills, hillsFailed) = (.no, false, false)
        replan()
    }

    /// Everything known of a route beside its line.
    private func ground(of load: UInt64) -> (chargers: Data?, heights: RouteHeights?, roads: Data?) {
        (
            chargers?.load == load ? chargers?.answer : nil, heights?.load == load ? heights?.found : nil,
            model?.knownLimits(of: load)
        )
    }

    func findChargers() {
        guard let route = model?.route?.info, asked != .asking else { return }
        asked = .asking
        looking = Task { [weak self] in
            let answer = await self?.chargers(beside: route)
            guard let self, !Task.isCancelled else { return }
            asked = answer == nil ? .failed : .no
            guard answer != nil else { return }
            replan()
            // The driver may have left while the answer was on its way.
            await tellMeter()
        }
    }

    func countHills() {
        guard let model, let route = model.route?.info, !countingHills else { return }
        (countingHills, hillsFailed) = (true, false)
        climbing = Task { [weak self, service = model.service] in
            let found = await service.heights(along: route.geometry)
            guard let self, !Task.isCancelled else { return }
            (countingHills, hillsFailed) = (false, found == nil)
            guard let found else { return }
            heights = (route.load, found)
            replan()
            // The driver may have left while the answer was on its way.
            if model.driving, let now = model.route?.info, now.load == built?.load, let car {
                // A meter that counts already goes on with what it has learned.
                if let meter { await tellGround(meter, of: now.load) } else { build(now, car) }
            }
        }
    }

    /// The chargers known of the route, for a meter made before they were.
    private func tellMeter() async {
        guard let meter, let chargers, chargers.load == built?.load, let needs = car?.needs else { return }
        let answer = chargers.answer
        let live = await self.live(meter) { try? $0.chargers(answer: answer, needs: needs) }
        guard let live, meter === self.meter, model?.driving == true else { return }
        publish(live)
    }

    private func tellGround(_ meter: TripCharge, of load: UInt64) async {
        let ground = ground(of: load)
        let live = await self.live(meter) { $0.ground(heights: ground.heights, roads: ground.roads) }
        guard let live, meter === self.meter, model?.driving == true else { return }
        publish(live)
    }

    /// The charge with something more known. Asked again when it was told of meanwhile, as set right by the driver.
    private func live(
        _ meter: TripCharge, knowing tell: @escaping @Sendable (TripCharge) -> LiveCharge?
    ) async -> LiveCharge? {
        var warn = false
        while true {
            let before = tellings
            let found = await Task.detached { tell(meter) }.value
            guard var found else { return nil }
            // The meter warns once.
            warn = warn || found.warn
            found.warn = warn
            if before == tellings || meter !== self.meter || Task.isCancelled { return found }
        }
    }

    private func chargers(beside route: RouteInfo) async -> Data? {
        guard let model, let battery = car?.battery(Double(percent)), let needs = car?.needs else { return nil }
        let line = route.geometry
        guard let query = await Task.detached(operation: { try? chargersQuery(line: line) }).value else { return nil }
        let answer = try? await model.service.roads(query) { answer in
            // What the core cannot read is no answer: the next service is asked.
            await Task.detached {
                (try? chargePlan(
                    line: line, battery: battery, needs: needs, answer: answer, heights: nil, roads: nil)) != nil
            }.value ? answer : nil
        }
        guard let answer, !Task.isCancelled else { return nil }
        chargers = (route.load, answer)
        return answer
    }

    // MARK: The trip

    /// A position, as the core took it.
    func step(_ now: DriveState) {
        guard let model, model.driving, !model.paused, !model.freely.on, let route = model.route?.info, let car
        else { return }
        if built?.load != route.load || built?.car.isSameCar(as: car) != true {
            build(route, car)
        } else if now.confident, let meter {
            guard let live = Self.moved(meter, now, on: route) else { return }
            publish(live)
            atCharger = target.map { isAtCharger(at: now.position, charger: $0.position) } ?? false
        }
    }

    private static func moved(_ meter: TripCharge, _ now: DriveState, on route: RouteInfo) -> LiveCharge? {
        try? meter.moved(at: now.position, alongM: route.lengthM - now.remainingM, offRoute: now.offRoute)
    }

    private func build(_ route: RouteInfo, _ car: ElectricCar) {
        // The charge counted so far goes on into the new meter.
        let soFar = live?.nowPercent
        // Who waits for the way to a charger still does.
        let goesOn = asking && built?.load == route.load
        built = (route.load, car)
        dropMeter()
        asking = false
        guard let battery = car.battery(soFar ?? Double(percent)) else {
            // On the way to a charger the path held leads there: the way back to the line takes its place.
            if detouring { back() }
            reset()
            built = (route.load, car)
            return
        }
        let (ground, needs) = (ground(of: route.load), car.needs)
        building = Task { [weak self] in
            let made = await Task.detached {
                try? TripCharge(
                    line: route.geometry, battery: battery, needs: needs, answer: ground.chargers,
                    heights: ground.heights, roads: ground.roads)
            }.value
            guard let self, !Task.isCancelled else { return }
            if made == nil { Self.log.error("The charge of the trip cannot be told") }
            meter = made
            // Where the driver is, before anything is told: a charger already passed is not ahead.
            if let made, let now = self.model?.drive, now.confident,
                self.model?.route?.info.load == route.load, let live = Self.moved(made, now, on: route)
            {
                publish(live)
            }
            leaveOutGivenUp()
            // Who waits for a charger is led to the one this meter reaches.
            if ground.chargers == nil || goesOn { await tellMeter() }
            if goesOn, !Task.isCancelled, target == nil { go() }
        }
    }

    private func leaveOutGivenUp() {
        guard let meter else { return }
        let told = givenUp.compactMap { try? meter.giveUp(at: $0) }
        guard var last = told.last else { return }
        last.warn = told.contains(where: \.warn)
        publish(last)
    }

    private func publish(_ now: LiveCharge) {
        tellings += 1
        live = now
        guard let model else { return }
        // A demonstration drives no battery down.
        let percent = Int(now.nowPercent.rounded())
        if !model.simulated, model.settings.chargePercent != percent { model.settings.chargePercent = percent }
        if now.warn { model.sayChargeShort() }
    }

    private func dropMeter() {
        building?.cancel()
        search?.cancel()
        meter = nil
    }

    /// The trip ended, and may have arrived.
    func end(arrived: Bool) {
        let left = arrived && model?.simulated == false ? live.map { Int($0.nowPercent.rounded()) } : nil
        // What was learned is read from the meter once the driver says what the car shows.
        let kept = left == nil ? nil : meter
        reset()
        givenUp = []
        (arrivedPercent, meter) = (left, kept)
        replan()
    }

    private func reset() {
        dropMeter()
        built = nil
        if detouring { model?.setChargerStop(false) }
        (live, target, arrivedPercent) = (nil, nil, nil)
        (atCharger, asking, failed, none, holding) = (false, false, false, false, false)
    }

    // MARK: What the driver does

    /// The car shows this much.
    func set(_ percent: Int) {
        guard let meter else { return }
        publish(meter.correct(percent: Double(min(max(percent, 0), 100))))
    }

    /// The car shows this much more, or less, than the estimate.
    func nudge(_ by: Int) {
        guard let live else { return }
        set(Int(live.nowPercent.rounded()) + by)
    }

    func go() {
        guard let route = model?.route?.info else { return }
        if let next = live?.next {
            head(to: next.place)
        } else if chargers?.load != route.load {
            askThenGo(route)
        } else {
            none = true
        }
    }

    private func askThenGo(_ route: RouteInfo) {
        guard !asking else { return }
        (asking, failed, none) = (true, false, false)
        search = Task { [weak self] in
            let answer = await self?.chargers(beside: route)
            guard let self, !Task.isCancelled else { return }
            let (asked, needs) = (meter, car?.needs)
            var live: LiveCharge?
            if let answer, let needs, let asked {
                live = await self.live(asked) { try? $0.chargers(answer: answer, needs: needs) }
            }
            // The drive ended, or another route came, while the answer was on its way.
            guard !Task.isCancelled, asked === meter else { return }
            (asking, failed) = (false, live == nil)
            guard let live else { return }
            publish(live)
            if let place = live.next?.place { head(to: place) } else { none = true }
        }
    }

    private func head(to place: NearbyPlace) {
        (target, atCharger, none, holding, failed) = (place, false, false, false, false)
        model?.setChargerStop(true)
        model?.wayBack.askAnew()
    }

    /// The charger is taken or broken.
    func taken() {
        guard let target, let live = try? meter?.giveUp(at: target.position) else { return }
        givenUp.append(target.position)
        publish(live)
        if let next = live.next?.place {
            head(to: next)
        } else {
            (self.target, atCharger, none, holding) = (nil, false, true, true)
            // The way to it is not followed any more, nor waited for.
            model?.wayBack.drop()
            model?.setChargerStop(true)
        }
    }

    /// Back to the route.
    func back() {
        (target, atCharger, none, holding) = (nil, false, false, false)
        model?.setChargerStop(false)
        model?.wayBack.askAnew()
    }

    /// What was left at the end, to learn the use of the car. Nothing when not said.
    func learnt(_ left: Int?) {
        if let left {
            if let ratio = meter?.ratio(left: Double(left)) { model?.settings.electricCar.learn(ratio) }
            percent = left
        }
        meter = nil
        arrivedPercent = nil
    }
}
