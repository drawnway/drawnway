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
    case cameras, redLights, zones, bumps, crossings, rough, closed, schools, lowEmission

    var text: String {
        switch self {
        case .cameras: L("camera_alerts")
        case .redLights: L("red_light_alerts")
        case .zones: L("zone_alerts")
        case .bumps: L("bump_alerts")
        case .crossings: L("crossing_alerts")
        case .rough: L("rough_alerts")
        case .closed: L("closed_alerts")
        case .schools: L("school_alerts")
        case .lowEmission: L("low_emission_alerts")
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

/// Which route a trip follows, and which way.
struct Underway: Equatable {
    let route: UUID
    let reversed: Bool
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
    /// Whether the crossings without a light on the routes offered are counted, and more ways looked for.
    var unlitCounts: Bool { didSet { keep(unlitCounts, "unlitCounts") } }
    var lightCrossings: Bool { didSet { keep(lightCrossings, "lightCrossings") } }
    var lightDetour: LightDetour { didSet { keep(lightDetour.rawValue, "lightDetour") } }
    var leftRoute: LeftRoute { didSet { keep(leftRoute.rawValue, "leftRoute") } }
    var roadLimits: Bool { didSet { keep(roadLimits, "roadLimits") } }
    var limitEstimates: Bool { didSet { keep(limitEstimates, "limitEstimates") } }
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
        }
    }

    public init(store: UserDefaults = .standard, locale: Locale = .current) {
        self.store = store
        look = store.string(forKey: "look").flatMap(Look.init) ?? .daylight
        imperial = store.object(forKey: "imperial") as? Bool ?? (locale.measurementSystem != .metric)
        spoken = store.string(forKey: "spoken").flatMap(Spoken.init) ?? .full
        muted = store.bool(forKey: "muted")
        northUp = store.bool(forKey: "northUp")
        flat = store.bool(forKey: "flat")
        speedometer = store.object(forKey: "speedometer") as? Bool ?? true
        lookups = store.object(forKey: "lookups") as? Bool
        fastest = store.bool(forKey: "fastest")
        avoidTolls = store.bool(forKey: "avoidTolls")
        avoidHighways = store.bool(forKey: "avoidHighways")
        avoidFerries = store.bool(forKey: "avoidFerries")
        avoidUnpaved = store.bool(forKey: "avoidUnpaved")
        unlitCounts = store.object(forKey: "unlitCounts") as? Bool ?? true
        lightCrossings = store.object(forKey: "lightCrossings") as? Bool ?? true
        lightDetour = store.string(forKey: "lightDetour").flatMap(LightDetour.init) ?? .medium
        leftRoute = store.string(forKey: "leftRoute").flatMap(LeftRoute.init) ?? .automatic
        roadLimits = store.object(forKey: "roadLimits") as? Bool ?? true
        limitEstimates = store.object(forKey: "limitEstimates") as? Bool ?? true
        camerasOnlyOver = store.object(forKey: "camerasOnlyOver") as? Bool ?? true
        silenced = Set((store.stringArray(forKey: "silenced") ?? []).compactMap(Warning.init))
        toured = store.bool(forKey: "toured")
        agreed = store.integer(forKey: "agreed")
        underway = store.string(forKey: "underway").flatMap(UUID.init).map {
            Underway(route: $0, reversed: store.bool(forKey: "underwayReversed"))
        }
    }

    var units: Units { imperial ? .imperial : .metric }
    var hasAgreed: Bool { agreed == Self.termsVersion }
    func agree() { agreed = Self.termsVersion }

    /// Whether the roads under the whole line may be asked for. They are always of use: a line that was
    /// brought can run against the traffic.
    var wantsRoads: Bool { lookups == true }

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
        [
            core.setUnits(units: units, nowMs: nowMs),
            core.setTalk(talk: muted ? .mute : spoken.talk, nowMs: nowMs),
            core.setWayBackMode(mode: leftRoute.mode, nowMs: nowMs),
            core.setRoadLimitShown(on: roadLimits, estimates: limitEstimates, nowMs: nowMs),
            core.setCamerasOnlyOver(on: camerasOnlyOver, nowMs: nowMs),
            core.setCameraAlerts(on: isOn(.cameras), nowMs: nowMs),
            core.setRedLightAlerts(on: isOn(.redLights), nowMs: nowMs),
            core.setZoneAlerts(on: isOn(.zones), nowMs: nowMs),
            core.setBumpAlerts(on: isOn(.bumps), nowMs: nowMs),
            core.setCrossingAlerts(on: isOn(.crossings), nowMs: nowMs),
            core.setRoughAlerts(on: isOn(.rough), nowMs: nowMs),
            core.setClosedAlerts(on: isOn(.closed), nowMs: nowMs),
            core.setSchoolAlerts(on: isOn(.schools), nowMs: nowMs),
            core.setLowEmissionAlerts(on: isOn(.lowEmission), nowMs: nowMs),
        ]
    }
}
