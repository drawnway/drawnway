import DrawnwayCore
import Foundation
import Observation

public enum Look: String, CaseIterable, Sendable {
    case daylight, light, dark

    var text: String {
        switch self {
        case .daylight: L("theme_daylight")
        case .light: L("theme_light")
        case .dark: L("theme_dark")
        }
    }
}

public enum Spoken: String, CaseIterable, Sendable {
    case full, less, alerts

    var text: String {
        switch self {
        case .full: L("talk_full")
        case .less: L("talk_less")
        case .alerts: L("talk_alerts")
        }
    }

    var talk: Talk {
        switch self {
        case .full: .full
        case .less: .less
        case .alerts: .alertsOnly
        }
    }
}

/// What the driver is warned of. Each has its own switch and starts on.
public enum Warning: String, CaseIterable, Sendable {
    case cameras, redLights, zones, bumps, crossings, rough, closed, floods, schools, lowEmission, tolls

    var text: String {
        switch self {
        case .cameras: L("camera_alerts")
        case .redLights: L("red_light_alerts")
        case .zones: L("zone_alerts")
        case .bumps: L("bump_alerts")
        case .crossings: L("crossing_alerts")
        case .rough: L("rough_alerts")
        case .closed: L("closed_alerts")
        case .floods: L("flood_alerts")
        case .schools: L("school_alerts")
        case .lowEmission: L("low_emission_alerts")
        case .tolls: L("toll_alerts")
        }
    }
}

/// What is done when the driver leaves the route.
enum LeftRoute: String, CaseIterable {
    case automatic, ask, never

    var text: String {
        switch self {
        case .automatic: L("way_back_automatic")
        case .ask: L("way_back_ask")
        case .never: L("way_back_never")
        }
    }

    fileprivate var mode: WayBackMode {
        switch self {
        case .automatic: .automatic
        case .ask: .ask
        case .never: .never
        }
    }
}

/// How far over a limit the driver may be before the warning.
enum SpeedMargin: Hashable {
    case speed(UInt8)
    case share(UInt8)

    static let all: [SpeedMargin] = [0, 3, 5, 10, 15, 20].map(speed) + [5, 10, 15, 20].map(share)

    fileprivate init?(kept: String) {
        guard let one = Self.all.first(where: { $0.kept == kept }) else { return nil }
        self = one
    }

    fileprivate var kept: String {
        switch self {
        case .speed(let kph): "\(kph)"
        case .share(let percent): "\(percent)%"
        }
    }

    var kph: UInt8 { if case .speed(let kph) = self { kph } else { 0 } }
    var percent: UInt8 { if case .share(let percent) = self { percent } else { 0 } }

    func text(_ units: Units) -> String {
        switch self {
        case .speed(0): L("speed_margin_none")
        case .speed(let kph):
            L("speed_margin_over", "\(Shown.speed(Double(kph), units)) \(Shown.speedUnit(units))")
        case .share(let percent): L("speed_margin_over", "\(percent)%")
        }
    }
}

/// Which route a trip follows, and which way.
struct Underway: Equatable {
    let route: UUID
    let reversed: Bool
    /// The roads the driver marked as closed on it.
    var closed: [Point] = []
}

/// What the driver chose, kept on the phone. `changed` is called after each change, for the core to
/// be told of it.
@MainActor @Observable
public final class Settings {
    /// The version of the Terms that is agreed to here. It is the one of the Android app.
    static let termsVersion = 4

    @ObservationIgnored private let store: UserDefaults
    @ObservationIgnored var changed: () -> Void = {}

    public var look: Look { didSet { keep(look.rawValue, "look") } }
    var imperial: Bool { didSet { keep(imperial, "imperial") } }
    var spoken: Spoken { didSet { keep(spoken.rawValue, "spoken") } }
    var muted: Bool { didSet { keep(muted, "muted") } }
    /// The voice chosen: one of the phone or a recorded one. Nothing is the usual one of the phone.
    var voice: String? { didSet { keep(voice, "voice") } }
    /// Whether the driver was told that the voices of others are not checked.
    var voiceTermsAccepted: Bool { didSet { keep(voiceTermsAccepted, "voiceTermsAccepted") } }
    public var northUp: Bool { didSet { keep(northUp, "northUp") } }
    public var flat: Bool { didSet { keep(flat, "flat") } }
    var speedometer: Bool { didSet { keep(speedometer, "speedometer") } }
    /// Whether road details may be looked up online. Absent until the driver was asked: nothing is
    /// looked up before a yes.
    var lookups: Bool? { didSet { keep(lookups, "lookups") } }
    /// How a route by road is calculated.
    var fastest: Bool { didSet { keep(fastest, "fastest") } }
    var avoidTolls: Bool { didSet { keep(avoidTolls, "avoidTolls") } }
    var avoidHighways: Bool { didSet { keep(avoidHighways, "avoidHighways") } }
    var avoidFerries: Bool { didSet { keep(avoidFerries, "avoidFerries") } }
    var avoidUnpaved: Bool { didSet { keep(avoidUnpaved, "avoidUnpaved") } }
    /// Places that flood, in heavy rain.
    var avoidFloods: Bool { didSet { keep(avoidFloods, "avoidFloods") } }
    var avoidLowEmission: Bool { didSet { keep(avoidLowEmission, "avoidLowEmission") } }
    /// Whether the driver is told of heavy rain ahead. Rough places of the route are sent for it, so it is
    /// off until they turn it on.
    var weatherAhead: Bool { didSet { keep(weatherAhead, "weatherAhead") } }
    /// Whether the driver marks places and is told of them.
    var ownAlerts: Bool { didSet { keep(ownAlerts, "ownAlerts") } }
    /// Whether the voice says the price of a toll too.
    var tollPricesSaid: Bool { didSet { keep(tollPricesSaid, "tollPricesSaid") } }
    /// What the driver paid at tolls.
    var paidTolls: PaidTolls { didSet { store.set(try? JSONEncoder().encode(paidTolls), forKey: "paidTolls") } }
    /// What a kilometer costs the driver, in millionths of their money.
    var costPerKmMicros: Int64? { didSet { store.set(costPerKmMicros, forKey: "costPerKmMicros") } }
    var electricCar: ElectricCar {
        didSet {
            store.set(try? JSONEncoder().encode(electricCar), forKey: "electricCar")
            changed()
        }
    }
    /// The charge the car has. On a trip it changes all the time, and nothing else hangs on it.
    var chargePercent: Int { didSet { store.set(chargePercent, forKey: "chargePercent") } }
    /// Whether the crossings without a light on the routes offered are counted, and more ways looked for.
    var unlitCounts: Bool { didSet { keep(unlitCounts, "unlitCounts") } }
    var lightCrossings: Bool { didSet { keep(lightCrossings, "lightCrossings") } }
    var lightDetour: LightDetour { didSet { keep(lightDetour.rawValue, "lightDetour") } }
    var leftRoute: LeftRoute { didSet { keep(leftRoute.rawValue, "leftRoute") } }
    var roadLimits: Bool { didSet { keep(roadLimits, "roadLimits") } }
    var limitEstimates: Bool { didSet { keep(limitEstimates, "limitEstimates") } }
    /// Whether the driver is warned above the limit on the signs of the road.
    var signWarning: Bool { didSet { keep(signWarning, "signWarning") } }
    /// Whether the warning is heard too.
    var speedSound: Bool { didSet { keep(speedSound, "speedSound") } }
    /// A speed of the driver's own to be warned above, in km/h.
    var speedAlert: Int? { didSet { keep(speedAlert, "speedAlert") } }
    /// How far over either of them the warning starts.
    var speedMargin: SpeedMargin { didSet { keep(speedMargin.kept, "speedMargin") } }
    /// Whether the events of the phone's calendar are offered to plan a drive to.
    var calendarDrives: Bool { didSet { keep(calendarDrives, "calendarDrives") } }
    var camerasOnlyOver: Bool { didSet { keep(camerasOnlyOver, "camerasOnlyOver") } }
    private var silenced: Set<Warning> { didSet { keep(silenced.map(\.rawValue).sorted(), "silenced") } }
    /// Whether the driver was shown what this app does and others do not.
    var toured: Bool { didSet { keep(toured, "toured") } }
    private var agreed: Int { didSet { keep(agreed, "agreed") } }
    /// The trip under way, to go on with it if the system closes the app.
    @ObservationIgnored var underway: Underway? {
        didSet {
            store.set(underway?.route.uuidString, forKey: "underway")
            store.set(underway?.reversed, forKey: "underwayReversed")
            store.set(underway?.closed.flatMap { [$0.lat, $0.lng] }, forKey: "underwayClosed")
        }
    }

    public init(store: UserDefaults = .standard, locale: Locale = .current) {
        self.store = store
        look = store.string(forKey: "look").flatMap(Look.init) ?? .daylight
        imperial = store.object(forKey: "imperial") as? Bool ?? (locale.measurementSystem != .metric)
        spoken = store.string(forKey: "spoken").flatMap(Spoken.init) ?? .full
        muted = store.bool(forKey: "muted")
        voice = store.string(forKey: "voice")
        voiceTermsAccepted = store.bool(forKey: "voiceTermsAccepted")
        northUp = store.bool(forKey: "northUp")
        flat = store.bool(forKey: "flat")
        speedometer = store.object(forKey: "speedometer") as? Bool ?? true
        lookups = store.object(forKey: "lookups") as? Bool
        fastest = store.bool(forKey: "fastest")
        avoidTolls = store.bool(forKey: "avoidTolls")
        avoidHighways = store.bool(forKey: "avoidHighways")
        avoidFerries = store.bool(forKey: "avoidFerries")
        avoidUnpaved = store.bool(forKey: "avoidUnpaved")
        avoidFloods = store.object(forKey: "avoidFloods") as? Bool ?? true
        avoidLowEmission = store.bool(forKey: "avoidLowEmission")
        weatherAhead = store.bool(forKey: "weatherAhead")
        ownAlerts = store.object(forKey: "ownAlerts") as? Bool ?? true
        tollPricesSaid = store.bool(forKey: "tollPricesSaid")
        func read<Kept: Decodable>(_ name: String) -> Kept? {
            store.data(forKey: name).flatMap { try? JSONDecoder().decode(Kept.self, from: $0) }
        }
        paidTolls = read("paidTolls") ?? PaidTolls()
        costPerKmMicros = (store.object(forKey: "costPerKmMicros") as? Int64).flatMap {
            Costs.perKmMicros.contains($0) ? $0 : nil
        }
        electricCar = read("electricCar") ?? ElectricCar()
        chargePercent =
            (store.object(forKey: "chargePercent") as? Int).flatMap { (0...100).contains($0) ? $0 : nil } ?? 80
        unlitCounts = store.object(forKey: "unlitCounts") as? Bool ?? true
        lightCrossings = store.object(forKey: "lightCrossings") as? Bool ?? true
        lightDetour = store.string(forKey: "lightDetour").flatMap(LightDetour.init) ?? .medium
        leftRoute = store.string(forKey: "leftRoute").flatMap(LeftRoute.init) ?? .automatic
        roadLimits = store.object(forKey: "roadLimits") as? Bool ?? true
        limitEstimates = store.object(forKey: "limitEstimates") as? Bool ?? true
        signWarning = store.object(forKey: "signWarning") as? Bool ?? true
        speedSound = store.bool(forKey: "speedSound")
        speedAlert = (store.object(forKey: "speedAlert") as? Int).flatMap { Self.alertSpeeds.contains($0) ? $0 : nil }
        speedMargin = store.string(forKey: "speedMargin").flatMap(SpeedMargin.init(kept:)) ?? .speed(3)
        calendarDrives = store.bool(forKey: "calendarDrives")
        camerasOnlyOver = store.object(forKey: "camerasOnlyOver") as? Bool ?? true
        silenced = Set((store.stringArray(forKey: "silenced") ?? []).compactMap(Warning.init))
        toured = store.bool(forKey: "toured")
        agreed = store.integer(forKey: "agreed")
        underway = store.string(forKey: "underway").flatMap(UUID.init).map {
            let degrees = store.array(forKey: "underwayClosed") as? [Double] ?? []
            let closed = stride(from: 0, to: degrees.count - degrees.count % 2, by: 2)
                .map { Point(lat: degrees[$0], lng: degrees[$0 + 1]) }
            return Underway(route: $0, reversed: store.bool(forKey: "underwayReversed"), closed: closed)
        }
    }

    var units: Units { imperial ? .imperial : .metric }
    var hasAgreed: Bool { agreed == Self.termsVersion }
    func agree() { agreed = Self.termsVersion }

    /// Whether the roads under the whole line may be asked for. They are always of use: a line that was
    /// brought can run against the traffic.
    var wantsRoads: Bool { lookups == true }

    static let firstAlert = 80
    static let alertSpeeds = 20...200
    var speedIsHeard: Bool { speedSound && !muted }
    var warnsOfSpeed: Bool { speedAlert != nil || (roadLimits && signWarning) }

    /// The warning speed one step up or down, 10 km/h or 5 mph, on a round number of the driver's units.
    func stepAlert(up: Bool) {
        guard let speedAlert else { return }
        let (unit, step) = imperial ? (1.609344, 5.0) : (1, 10)
        let shown = (Double(speedAlert) / unit / step).rounded() * step + (up ? step : -step)
        let most = Self.alertSpeeds
        self.speedAlert = min(max(Int((shown * unit).rounded()), most.lowerBound), most.upperBound)
    }

    func isOn(_ warning: Warning) -> Bool { !silenced.contains(warning) }

    func set(_ warning: Warning, on: Bool) {
        if on { silenced.remove(warning) } else { silenced.insert(warning) }
    }

    private func keep(_ value: Any?, _ name: String) {
        store.set(value, forKey: name)
        changed()
    }

    /// Tells the core everything chosen here.
    func apply(to core: Core, nowMs: UInt64) -> [Update] {
        // The one in use goes first: with neither for a moment, the vehicle could be found too fast.
        let (kph, percent) = (speedMargin.kph, speedMargin.percent)
        let first =
            percent > 0
            ? core.setSpeedTolerancePercent(percent: percent, nowMs: nowMs)
            : core.setSpeedTolerance(kph: kph, nowMs: nowMs)
        return [
            first,
            core.setUnits(units: units, nowMs: nowMs),
            core.setTalk(talk: muted ? .mute : spoken.talk, nowMs: nowMs),
            core.setWayBackMode(mode: leftRoute.mode, nowMs: nowMs),
            core.setRoadLimitShown(on: roadLimits, estimates: limitEstimates, nowMs: nowMs),
            core.setSignWarning(on: roadLimits && signWarning, nowMs: nowMs),
            core.setSpeedLimit(kph: speedAlert.map(UInt16.init), nowMs: nowMs),
            core.setSpeedTolerance(kph: kph, nowMs: nowMs),
            core.setSpeedTolerancePercent(percent: percent, nowMs: nowMs),
            core.setCamerasOnlyOver(on: camerasOnlyOver, nowMs: nowMs),
            core.setCameraAlerts(on: isOn(.cameras), nowMs: nowMs),
            core.setRedLightAlerts(on: isOn(.redLights), nowMs: nowMs),
            core.setZoneAlerts(on: isOn(.zones), nowMs: nowMs),
            core.setBumpAlerts(on: isOn(.bumps), nowMs: nowMs),
            core.setCrossingAlerts(on: isOn(.crossings), nowMs: nowMs),
            core.setRoughAlerts(on: isOn(.rough), nowMs: nowMs),
            core.setClosedAlerts(on: isOn(.closed), nowMs: nowMs),
            core.setFloodAlerts(on: isOn(.floods), nowMs: nowMs),
            core.setSchoolAlerts(on: isOn(.schools), nowMs: nowMs),
            core.setLowEmissionAlerts(on: isOn(.lowEmission), nowMs: nowMs),
            core.setTollAlerts(on: isOn(.tolls), nowMs: nowMs),
            core.setTollPricesSaid(on: tollPricesSaid, nowMs: nowMs),
        ]
    }
}
