import DrawnwayCore
import Foundation

/// The lines of a table in a backup: a name, a tab and what it stands for.
enum BackupTable {
    /// As many as either app writes.
    private static let mostLines = 1000

    static func written(_ rows: [(String, String)]) -> Data {
        Data(rows.map { "\($0)\t\(clean($1, tabs: true))" }.joined(separator: "\n").utf8)
    }

    static func lines(_ bytes: Data) -> [String] {
        String(decoding: bytes, as: UTF8.self).replacing("\r\n", with: "\n").split(separator: "\n")
            .prefix(mostLines).map(String.init)
    }

    static func read(_ bytes: Data) -> [String: String] {
        lines(bytes).reduce(into: [:]) { table, line in
            let fields = line.split(separator: "\t", maxSplits: 1, omittingEmptySubsequences: false)
            if fields.count == 2 { table[String(fields[0])] = String(fields[1]) }
        }
    }

    /// A text that stays on its line, and in its field unless it is the last one.
    static func clean(_ text: String, tabs: Bool = false) -> String {
        String(text.map { $0.isNewline || ($0 == "\t" && !tabs) ? " " : $0 })
    }
}

/// The choices as the Android app names and writes them, so that a backup of one phone opens on the other.
extension Settings {
    private static let version = "settings_version"
    private static let format = 1

    private static let warnings: [(String, Warning)] = [
        ("camera_alerts", .cameras), ("red_light_alerts", .redLights), ("zone_alerts", .zones),
        ("bump_alerts", .bumps), ("crossing_alerts", .crossings), ("rough_alerts", .rough),
        ("closed_alerts", .closed), ("flood_alerts", .floods), ("school_alerts", .schools),
        ("low_emission_alerts", .lowEmission), ("toll_alerts", .tolls),
    ]

    private static let switches: [(String, ReferenceWritableKeyPath<Settings, Bool>)] = [
        ("muted", \.muted), ("north_up", \.northUp), ("flat_map", \.flat), ("speedometer", \.speedometer),
        ("avoid_tolls", \.avoidTolls), ("avoid_highways", \.avoidHighways), ("avoid_ferries", \.avoidFerries),
        ("avoid_unpaved", \.avoidUnpaved), ("avoid_floods", \.avoidFloods),
        ("avoid_low_emission", \.avoidLowEmission), ("my_alerts", \.ownAlerts),
        ("toll_prices_said", \.tollPricesSaid), ("unlit_counts", \.unlitCounts),
        ("light_crossings", \.lightCrossings), ("road_limits", \.roadLimits),
        ("road_limit_estimates", \.limitEstimates), ("sign_warning", \.signWarning),
        ("speed_sound_wanted", \.speedSound), ("cameras_only_over", \.camerasOnlyOver),
    ]

    private static let looks: [(String, Look)] = [("Daylight", .daylight), ("Light", .light), ("Dark", .dark)]
    private static let talks: [(String, Spoken)] = [("Full", .full), ("Less", .less), ("AlertsOnly", .alerts)]
    private static let waysBack: [(String, LeftRoute)] = [("Automatic", .automatic), ("Ask", .ask), ("Never", .never)]
    private static let detours: [(String, LightDetour)] = [("Short", .short), ("Medium", .medium), ("Long", .long)]
    private static let styles: [(String, Bool)] = [("Comfortable", false), ("Fastest", true)]

    /// What the driver agreed to be sent out is not among them: it is agreed on each phone.
    var backup: [(String, String)] {
        func name<Choice: Equatable>(_ choice: Choice, in names: [(String, Choice)]) -> String {
            names.first { $0.1 == choice }?.0 ?? ""
        }
        var rows = [
            (Self.version, "\(Self.format)"), ("units", imperial ? "Imperial" : "Metric"),
            ("theme", name(look, in: Self.looks)), ("talk", name(spoken, in: Self.talks)),
            ("way_back", name(leftRoute, in: Self.waysBack)), ("light_detour", name(lightDetour, in: Self.detours)),
            ("route_style", name(fastest, in: Self.styles)),
            ("speed_margin_kph", "\(speedMargin.kph)"), ("speed_margin_percent", "\(speedMargin.percent)"),
            ("own_tolls", paidTolls.text),
        ]
        rows += Self.switches.map { ($0, "\(self[keyPath: $1])") }
        rows += Self.warnings.map { ($0, "\(isOn($1))") }
        if let speedAlert { rows.append(("speed_alert_kph", "\(speedAlert)")) }
        if let costPerKmMicros { rows.append(("trip_cost_per_km", "\(costPerKmMicros)")) }
        return rows + electricCar.backup
    }

    /// Whether these are choices this version can tell the meaning of. With no version they are damaged.
    static func canRestore(_ values: [String: String]) -> Bool {
        values[version].flatMap { Int($0) }.map { $0 <= format } ?? false
    }

    /// Takes the choices of a backup over. One it does not have, or this phone does not know, stays as it is here.
    func restore(_ values: [String: String]) {
        func choice<Choice>(_ name: String, _ names: [(String, Choice)]) -> Choice? {
            names.first { $0.0 == values[name] }?.1
        }
        func flag(_ name: String) -> Bool? { values[name].flatMap { Bool($0) } }
        imperial = choice("units", [("Imperial", true), ("Metric", false)]) ?? imperial
        look = choice("theme", Self.looks) ?? look
        spoken = choice("talk", Self.talks) ?? spoken
        leftRoute = choice("way_back", Self.waysBack) ?? leftRoute
        lightDetour = choice("light_detour", Self.detours) ?? lightDetour
        fastest = choice("route_style", Self.styles) ?? fastest
        for (name, path) in Self.switches { if let on = flag(name) { self[keyPath: path] = on } }
        for (name, warning) in Self.warnings { if let on = flag(name) { set(warning, on: on) } }
        let margin: SpeedMargin? =
            values["speed_margin_percent"].flatMap { UInt8($0) }.flatMap { $0 > 0 ? .share($0) : nil }
            ?? values["speed_margin_kph"].flatMap { UInt8($0) }.map { .speed($0) }
        if let margin, SpeedMargin.all.contains(margin) { speedMargin = margin }
        // None is a choice too: it is written by leaving the line out.
        speedAlert = values["speed_alert_kph"].flatMap { Int($0) }.flatMap { Self.alertSpeeds.contains($0) ? $0 : nil }
        if let cost = values["trip_cost_per_km"].flatMap({ Int64($0) }), Costs.perKmMicros.contains(cost) {
            costPerKmMicros = cost
        }
        if let tolls = values["own_tolls"] { paidTolls = PaidTolls(text: tolls) }
        electricCar = electricCar.restored(values)
    }
}

extension ElectricCar {
    private static let names: [(Measure, String)] = [
        (.capacity, "electric_kwh"), (.consumption, "electric_kwh_per_100_km"), (.power, "electric_max_kw"),
    ]
    private static let plugNames: [(Plug, String)] = [
        (.type1, "TYPE1"), (.type2, "TYPE2"), (.ccs1, "CCS1"), (.ccs2, "CCS2"), (.chademo, "CHADEMO"),
        (.nacs, "NACS"), (.gbAc, "GB_AC"), (.gbDc, "GB_DC"),
    ]

    fileprivate var backup: [(String, String)] {
        var rows = [
            ("electric_car", "\(on)"), ("electric_reserve", "\(reservePercent)"), ("electric_outside_c", "\(outsideC)"),
            ("electric_plugs", Self.plugNames.filter { plugs.contains($0.0) }.map(\.1).joined(separator: ",")),
        ]
        rows += Self.names.compactMap { measure, name in measures[measure].map { (name, "\($0)") } }
        if let leastKw { rows.append(("electric_least_kw", "\(leastKw)")) }
        if !learned.isEmpty { rows.append(("electric_learned", learned.map { "\($0)" }.joined(separator: ","))) }
        return rows
    }

    /// The car of a backup. A backup that tells of none leaves this one.
    fileprivate func restored(_ values: [String: String]) -> ElectricCar {
        guard let on = values["electric_car"].flatMap({ Bool($0) }) else { return self }
        func number(_ name: String, in range: ClosedRange<Double>) -> Double? {
            values[name].flatMap { Double($0) }.flatMap { range.contains($0) ? $0 : nil }
        }
        func whole(_ name: String, in range: ClosedRange<Int>) -> Int? {
            values[name].flatMap { Int($0) }.flatMap { range.contains($0) ? $0 : nil }
        }
        var car = ElectricCar()
        car.on = on
        for (measure, name) in Self.names { car.measures[measure] = number(name, in: measure.range) }
        car.reservePercent = whole("electric_reserve", in: Self.reservePercents) ?? car.reservePercent
        car.outsideC = whole("electric_outside_c", in: Self.outsideC) ?? car.outsideC
        car.leastKw = number("electric_least_kw", in: Self.leastKws)
        let plugs = Set((values["electric_plugs"] ?? "").split(separator: ",").map(String.init))
        car.plugs = Set(Self.plugNames.filter { plugs.contains($0.1) }.map(\.0))
        for ratio in (values["electric_learned"] ?? "").split(separator: ",").compactMap({ Double($0) })
        where ratio.isFinite && ratio > 0 {
            car.learn(ratio)
        }
        return car
    }
}
