import DrawnwayCore
import SwiftUI

/// Whether the battery lasts for the open route and, asked for, where to charge.
struct ChargeSection: View {
    let model: DriveModel
    let electric: ElectricDrive

    private var settings: Settings { model.settings }
    private var units: Units { settings.units }

    var body: some View {
        Section(L("electric_title")) {
            if let incomplete = settings.electricCar.incomplete {
                Text(incomplete).foregroundStyle(.wrong)
                NavigationLink(L("electric_title")) { ElectricCarPage(settings: settings) }
            } else {
                percent
                conditions
                if let plan = electric.plan { rows(plan) }
            }
        }
    }

    private var percent: some View {
        let text = L("electric_now", electric.percent)
        return VStack(alignment: .leading) {
            Text(text)
            Slider(
                value: Binding {
                    Double(electric.percent)
                } set: {
                    electric.percent = Int($0.rounded())
                }, in: 5...100, step: 5
            )
            .accessibilityLabel(text)
            .accessibilityValue(Text(Double(electric.percent) / 100, format: .percent))
        }
    }

    /// What else the estimate counts: how cold it is, and the hills of the road.
    @ViewBuilder private var conditions: some View {
        @Bindable var settings = settings
        Stepper(
            L("ev_outside", degrees(settings.electricCar.outsideC)), value: $settings.electricCar.outsideC,
            in: ElectricCar.outsideC, step: 5)
        VStack(alignment: .leading, spacing: 4) {
            Text(electric.countsHills ? L("ev_hills_counted") : L("ev_flat")).font(.footnote).foregroundStyle(
                .secondary)
            if electric.hillsFailed { Text(L("plan_climbs_none")).foregroundStyle(.wrong) }
            if !electric.countsHills {
                Button(L("ev_count_hills")) { electric.countHills() }
                    .buttonStyle(.borderless).frame(minHeight: 44).disabled(electric.countingHills)
            }
        }
    }

    private func degrees(_ celsius: Int) -> String {
        units == .imperial
            ? L("ev_fahrenheit", Int((Double(celsius) * 1.8 + 32).rounded())) : L("ev_celsius", celsius)
    }

    @ViewBuilder private func rows(_ plan: ChargePlan) -> some View {
        Text(electric.news(plan, units)).font(.headline)
        ForEach(plan.stops, id: \.place.distanceM) { stop in
            VStack(alignment: .leading, spacing: 2) {
                Text("\(stop.place.shownName) · \(Shown.distance(stop.place.distanceM, units))")
                    .font(.subheadline.weight(.semibold))
                Text(
                    L(
                        "electric_stop", Int(stop.arrivePercent), Int(stop.leavePercent.rounded()),
                        Shown.duration(stop.minutes * 60)))
                if let charger = stop.place.charger {
                    Text(charger.texts.joined(separator: " · ")).font(.footnote).foregroundStyle(.secondary)
                }
            }
            .accessibilityElement(children: .combine)
        }
        if !plan.stops.isEmpty { Text(L("electric_source")).font(.footnote).foregroundStyle(.secondary) }
        if plan.arrivePercent == nil, electric.asked != .asking, !electric.knowsChargers {
            Button(L("electric_find")) { electric.findChargers() }
        }
    }
}

extension ElectricDrive {
    /// What is said of the battery beside the open route. It arrives with that much only by the stops on the way.
    func lines(_ units: Units) -> [String] {
        guard let car, car.on else { return [] }
        if let incomplete = car.incomplete { return [incomplete] }
        guard let plan else { return [] }
        guard let left = plan.arrivePercent else { return [L("electric_short", Shown.distance(plan.reachM, units))] }
        let stops = plan.stops.map(\.place.shownName).joined(separator: ", ")
        return (stops.isEmpty ? [] : [L("electric_note_text", stops)]) + [L("electric_arrives", Int(left))]
    }

    /// How far the battery goes on the open route, by all that is known now.
    func news(_ plan: ChargePlan, _ units: Units) -> String {
        switch asked {
        case .asking: L("electric_asking")
        case .failed: L("nearby_failed")
        case .no:
            if let left = plan.arrivePercent {
                L("electric_arrives", Int(left))
            } else {
                L(knowsChargers ? "electric_gap" : "electric_short", Shown.distance(plan.reachM, units))
            }
        }
    }
}

/// The battery while driving: what is left, what will be on arrival and the way to a charger.
struct ChargeDriving: View {
    let electric: ElectricDrive
    let offRoute: Bool
    let units: Units

    private static let step = 5
    private static let quickCharge = 80

    var body: some View {
        if let live = electric.live {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Label(L("ev_now", Int(live.nowPercent.rounded())), systemImage: "bolt.car.fill")
                            .font(.subheadline.weight(.semibold))
                        Text(news(live)).font(.footnote)
                            .foregroundStyle(live.short ? AnyShapeStyle(.wrong) : AnyShapeStyle(.secondary))
                    }
                    .accessibilityElement(children: .combine)
                    Spacer(minLength: 0)
                    RoundButton(text: L("ev_less", Self.step), symbol: "minus") { electric.nudge(-Self.step) }
                    RoundButton(text: L("ev_more", Self.step), symbol: "plus") { electric.nudge(Self.step) }
                }
                if let target = electric.target { headed(target, live) } else { offer }
            }
        }
    }

    private func news(_ live: LiveCharge) -> String {
        guard let arrive = live.arrivePercent else { return L("ev_not_reached") }
        return live.short ? L("ev_below_reserve", Int(arrive)) : L("electric_arrives", Int(arrive))
    }

    @ViewBuilder private var offer: some View {
        if electric.asking {
            Text(L("electric_asking")).font(.footnote)
        } else if electric.failed {
            Text(L("nearby_failed")).font(.footnote)
        } else if electric.none {
            Text(L("ev_none")).font(.footnote).foregroundStyle(.wrong)
        }
        if electric.holding {
            Button(L("ev_back"), action: electric.back).buttonStyle(SideButton())
        } else {
            Button(L("ev_go"), action: electric.go).buttonStyle(SideButton())
        }
    }

    @ViewBuilder private func headed(_ target: NearbyPlace, _ live: LiveCharge) -> some View {
        Text(whereTo(target, aheadM: target.distanceM - live.alongM)).font(.subheadline.weight(.semibold))
        if let charger = target.charger {
            Text(charger.texts.joined(separator: " · ")).font(.footnote).foregroundStyle(.secondary)
        }
        if electric.atCharger {
            Button(L("ev_charged", Self.quickCharge)) { electric.set(Self.quickCharge) }.buttonStyle(MainButton())
        }
        HStack(spacing: 8) {
            Button(L("ev_taken"), action: electric.taken).buttonStyle(SideButton())
            Button(L("ev_back"), action: electric.back).buttonStyle(SideButton())
        }
    }

    /// A driver who left the route is not told to leave it.
    private func whereTo(_ target: NearbyPlace, aheadM: Double) -> String {
        if electric.atCharger { return L("ev_at", target.shownName) }
        if offRoute || aheadM <= 0 { return L("ev_going", target.shownName) }
        return L("ev_leave", target.shownName, Shown.distance(aheadM, units))
    }
}

/// At the end of a drive the driver says what the car shows, and the next estimate is closer.
struct ChargeArrived: View {
    let electric: ElectricDrive
    let estimate: Int
    @State private var left: Double?

    private var percent: Int { Int((left ?? Double(estimate)).rounded()) }

    var body: some View {
        let question = L("ev_left_question", percent)
        VStack(alignment: .leading, spacing: 8) {
            Text(question).font(.headline)
            Slider(
                value: Binding {
                    Double(percent)
                } set: {
                    left = $0
                }, in: 0...100
            )
            .accessibilityLabel(question)
            HStack(spacing: 8) {
                Button(L("ev_keep")) { electric.learnt(percent) }.buttonStyle(SideButton())
                Button(L("ev_skip")) { electric.learnt(nil) }.buttonStyle(SideButton())
            }
        }
    }
}

extension ElectricCar {
    /// What still has to be filled in, in words. Nothing when the battery can be counted.
    fileprivate var incomplete: String? {
        missing.isEmpty ? nil : L("electric_incomplete", missing.map(\.text).joined(separator: ", "))
    }
}

/// The battery, the plugs and what was learned of an electric car.
struct ElectricCarPage: View {
    @Bindable var settings: Settings

    var body: some View {
        Form {
            Section {
                Toggle(L("electric_on"), isOn: $settings.electricCar.on)
                if settings.electricCar.on {
                    ForEach(ElectricCar.Measure.allCases, id: \.self) { measure in
                        NumberField(
                            text: measure.text, range: measure.range, value: $settings.electricCar.measures[measure])
                    }
                    if let incomplete = settings.electricCar.incomplete { Text(incomplete).foregroundStyle(.wrong) }
                }
            } footer: {
                Text(L("electric_note"))
            }
            if settings.electricCar.on {
                Section {
                    Stepper(
                        L("ev_reserve", settings.electricCar.reservePercent),
                        value: $settings.electricCar.reservePercent,
                        in: ElectricCar.reservePercents, step: 5)
                }
                Section {
                    ForEach(Plug.all, id: \.self) { plug in
                        Toggle(
                            plug.text,
                            isOn: Binding {
                                settings.electricCar.plugs.contains(plug)
                            } set: { on in
                                if on {
                                    settings.electricCar.plugs.insert(plug)
                                } else {
                                    settings.electricCar.plugs.remove(plug)
                                }
                            })
                    }
                    NumberField(
                        text: L("ev_least_kw"), range: ElectricCar.leastKws, value: $settings.electricCar.leastKw)
                } header: {
                    Text(L("ev_plugs"))
                } footer: {
                    Text(L("ev_plugs_none"))
                }
                let trips = settings.electricCar.learned.count
                if trips > 0 {
                    Section {
                        Text(counted("ev_learned", trips))
                        Button(L("ev_forget"), role: .destructive) { settings.electricCar.forget() }
                    }
                }
            }
        }
        .navigationTitle(L("electric_title"))
    }
}

/// A number with its limits. What is typed stays, also while it is no number that can be.
private struct NumberField: View {
    let text: String
    let range: ClosedRange<Double>
    @Binding var value: Double?
    @State private var typed: String

    init(text: String, range: ClosedRange<Double>, value: Binding<Double?>) {
        (self.text, self.range) = (text, range)
        _value = value
        _typed = State(initialValue: value.wrappedValue.map(Self.plain) ?? "")
    }

    private static func plain(_ number: Double) -> String {
        number.formatted(
            .number.grouping(.never).precision(.fractionLength(0...2)).locale(Locale(identifier: "en_US_POSIX")))
    }

    private var read: Double? {
        Costs.typed(typed).map { NSDecimalNumber(decimal: $0).doubleValue }.flatMap { range.contains($0) ? $0 : nil }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            NumberRow(text: text, typed: $typed)
            if !typed.isEmpty, read == nil {
                Text(L("electric_range", Self.plain(range.lowerBound), Self.plain(range.upperBound)))
                    .font(.footnote).foregroundStyle(.wrong)
            }
        }
        .onChange(of: typed) { value = read }
    }
}
