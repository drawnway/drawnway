import DrawnwayCore
import SwiftUI

struct SettingsSheet: View {
    let model: DriveModel
    @Bindable var settings: Settings
    @Environment(\.dismiss) private var dismiss
    /// What the driver goes on to from the end of the tour.
    let toured: (TourEnd) -> Void
    @State private var addsStreet = false
    @State private var tours = false

    var body: some View {
        NavigationStack {
            Form {
                Section(L("voice")) {
                    Toggle(L("mute"), isOn: $settings.muted)
                    Picker(L("voice"), selection: $settings.spoken) {
                        ForEach(Spoken.allCases, id: \.self) { Text($0.text) }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                    NavigationLink(L("voice_choice")) { VoicePage(model: model, settings: settings) }
                }
                Section {
                    Toggle(L("speedometer"), isOn: $settings.speedometer)
                    Toggle(L("road_limits"), isOn: $settings.roadLimits)
                    if settings.roadLimits { Toggle(L("road_limit_estimates"), isOn: $settings.limitEstimates) }
                    SpeedWarningRows(settings: settings)
                    ForEach(Warning.allCases, id: \.self) { warning in
                        Toggle(
                            warning.text,
                            isOn: Binding {
                                settings.isOn(warning)
                            } set: {
                                settings.set(warning, on: $0)
                            }
                        )
                    }
                    if settings.isOn(.tolls) { Toggle(L("toll_price_said"), isOn: $settings.tollPricesSaid) }
                    Toggle(L("weather_tell"), isOn: $settings.weatherAhead)
                    Text(L("weather_tell_note")).font(.footnote).foregroundStyle(.secondary)
                    if settings.isOn(.floods) {
                        Text(L("flood_note")).font(.footnote).foregroundStyle(.secondary)
                    }
                    Toggle(L("cameras_only_over"), isOn: $settings.camerasOnlyOver)
                    Toggle(
                        L("lookups_switch"),
                        isOn: Binding {
                            settings.lookups == true
                        } set: {
                            model.allowLookups($0)
                        })
                } header: {
                    Text(L("settings_alerts"))
                } footer: {
                    Text(L("camera_law_note"))
                }
                Section {
                    Picker(L("route_style"), selection: $settings.fastest) {
                        Text(L("route_comfortable")).tag(false)
                        Text(L("route_fastest")).tag(true)
                    }
                    Toggle(L("road_unlit_counts"), isOn: $settings.unlitCounts)
                    if settings.unlitCounts, !settings.fastest {
                        Toggle(L("light_crossings"), isOn: $settings.lightCrossings)
                        if settings.lightCrossings {
                            Picker(L("light_crossings"), selection: $settings.lightDetour) {
                                ForEach(LightDetour.allCases, id: \.self) { Text($0.text) }
                            }
                            .pickerStyle(.inline)
                            .labelsHidden()
                            if settings.lookups != true {
                                Text(L("light_crossings_needs")).font(.footnote).foregroundStyle(.secondary)
                            }
                        }
                    }
                    Toggle(L("route_avoid_tolls"), isOn: $settings.avoidTolls)
                    Toggle(L("route_avoid_highways"), isOn: $settings.avoidHighways)
                    Toggle(L("route_avoid_ferries"), isOn: $settings.avoidFerries)
                    Toggle(L("route_avoid_unpaved"), isOn: $settings.avoidUnpaved)
                    Toggle(L("route_avoid_floods"), isOn: $settings.avoidFloods)
                    Toggle(L("route_avoid_low_emission"), isOn: $settings.avoidLowEmission)
                    NavigationLink(L("refused_list_title")) {
                        AvoidedPage(model: model) {
                            addsStreet = true
                        } mark: {
                            model.mark($0)
                            // Without room for it the list stays, and says so.
                            if model.marker != nil { dismiss() }
                        }
                    }
                } header: {
                    Text(L("route_style"))
                } footer: {
                    Text(settings.fastest ? L("route_fastest_about") : L("route_comfortable_about"))
                }
                Section {
                    NavigationLink(L("electric_title")) { ElectricCarPage(settings: settings) }
                    KilometerCost(settings: settings)
                }
                Section {
                    Toggle(L("own_alerts_switch"), isOn: $settings.ownAlerts)
                    NavigationLink(L("own_alerts_list", model.ownAlerts.all.count)) {
                        OwnAlertsPage(alerts: model.ownAlerts)
                    }
                } footer: {
                    Text(L("own_alerts_note"))
                }
                Section(L("way_back")) {
                    Picker(L("way_back"), selection: $settings.leftRoute) {
                        ForEach(LeftRoute.allCases, id: \.self) { Text($0.text) }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }
                Section(L("settings_map")) {
                    Picker(L("theme"), selection: $settings.look) {
                        ForEach(Look.allCases, id: \.self) { Text($0.text) }
                    }
                    Toggle(L("north_up"), isOn: $settings.northUp)
                    if let maps = model.maps {
                        NavigationLink(L("offline_maps")) { OfflinePage(model: model, maps: maps) }
                    }
                    Picker(L("units"), selection: $settings.imperial) {
                        Text(L("units_metric")).tag(false)
                        Text(L("units_imperial")).tag(true)
                    }
                }
                Section {
                    NavigationLink(L("trips")) { TripsPage(model: model) }
                    NavigationLink(L("planned_drives")) {
                        PlannedPage(model: model) { plan in
                            dismiss()
                            model.dueID = plan.id
                        }
                    }
                }
                Section { NavigationLink(L("tracker_title")) { TrackerPage(model: model) { dismiss() } } }
                Section { NavigationLink(L("backup_group")) { BackupPage(backups: model.backups) } }
                Section(L("about")) {
                    NavigationLink(L("howto_how")) {
                        HowToPage {
                            dismiss()
                            toured(.sample)
                        }
                    }
                    Button(L("howto_tour")) { tours = true }
                    NavigationLink(L("terms_heading")) { LegalPage(text: .terms) }
                    NavigationLink(L("privacy_heading")) { LegalPage(text: .privacy) }
                    NavigationLink(L("about_licenses")) { LicensesPage() }
                    NavigationLink(L("bug_report")) { BugReportPage() }
                    Text(L("map_credit")).foregroundStyle(.secondary)
                }
            }
            .formStyle(.grouped)
            .navigationTitle(L("settings_more"))
            .toolbar { Button(L("close")) { dismiss() } }
        }
        .sheet(isPresented: $addsStreet) { StreetSheet(model: model) }
        .sheet(isPresented: $tours) {
            Tour(required: false) { end in
                tours = false
                guard end != .home else { return }
                dismiss()
                toured(end)
            }
        }
        .problems(model, covered: addsStreet || tours)
    }
}

/// What has to be read and agreed to before anything else. Nothing is sent before it.
/// The warning above the limit of the road, or above a speed of the driver's own.
private struct SpeedWarningRows: View {
    @Bindable var settings: Settings

    var body: some View {
        if settings.roadLimits { Toggle(L("sign_warning"), isOn: $settings.signWarning) }
        Toggle(
            L("speed_warning"),
            isOn: Binding {
                settings.speedAlert != nil
            } set: {
                settings.speedAlert = $0 ? Settings.firstAlert : nil
            })
        if let kph = settings.speedAlert {
            let shown = "\(Shown.speed(Double(kph), settings.units)) \(Shown.speedUnit(settings.units))"
            Stepper(
                L("speed_warn_above", shown), onIncrement: { settings.stepAlert(up: true) },
                onDecrement: { settings.stepAlert(up: false) }
            )
            .accessibilityValue(shown)
        }
        if settings.warnsOfSpeed {
            Picker(L("speed_margin_title"), selection: $settings.speedMargin) {
                ForEach(SpeedMargin.all, id: \.self) { Text($0.text(settings.units)) }
            }
            Toggle(L("speed_sound"), isOn: $settings.speedSound)
        }
        if settings.speedAlert != nil, settings.roadLimits, settings.signWarning {
            Text(L("speed_warning_sign_first")).font(.footnote).foregroundStyle(.secondary)
        }
    }
}

struct FirstRun: View {
    let agree: () -> Void

    private static let points = [
        ("eye.fill", L("first_road")), ("signpost.right.fill", L("first_signs")),
        ("point.bottomleft.forward.to.point.topright.scurvepath", L("first_route")),
        ("camera.fill", L("first_cameras")), ("hand.raised.fill", L("first_liability")),
        ("network", L("first_data")),
    ]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    Text(L("first_title")).font(.largeTitle.bold())
                    ForEach(Self.points, id: \.0) { symbol, text in
                        HStack(alignment: .firstTextBaseline, spacing: 14) {
                            Image(systemName: symbol)
                                .foregroundStyle(Palette.deepGreen)
                                .frame(width: 28)
                                .accessibilityHidden(true)
                            Text(text)
                        }
                    }
                    NavigationLink(L("first_read_terms")) { LegalPage(text: .terms) }.frame(minHeight: 44)
                    NavigationLink(L("first_read_privacy")) { LegalPage(text: .privacy) }.frame(minHeight: 44)
                }
                .padding(24)
                .frame(maxWidth: 640, alignment: .leading)
            }
            .safeAreaInset(edge: .bottom) {
                Button(L("first_agree"), action: agree)
                    .buttonStyle(MainButton())
                    .padding(.horizontal, 24)
                    .padding(.vertical, 12)
                    .background(.bar)
            }
        }
    }
}

enum LegalText {
    case terms, privacy

    /// The paragraphs in the order of the Android app, without those of what is not on the iPhone.
    fileprivate var names: [String] {
        switch self {
        case .terms:
            [
                "terms_01", "terms_02", "terms_03", "terms_04", "terms_05", "terms_06", "terms_07", "terms_08",
                "terms_09", "terms_10", "terms_11", "terms_12", "terms_13", "terms_13_5", "terms_13_6", "terms_14",
                "terms_15", "terms_16", "terms_17", "terms_17_1", "terms_18", "terms_19", "terms_19_keeps", "terms_20",
                "terms_21", "terms_22", "terms_23", "terms_24",
            ]
        case .privacy:
            [
                "privacy_intro", "privacy_responsible", "privacy_requests", "privacy_row_map",
                "privacy_row_download", "privacy_row_search",
                "privacy_row_route", "privacy_row_drawing", "privacy_row_way_back", "privacy_row_line",
                "privacy_row_unlit",
                "privacy_row_squares", "privacy_row_around",
                "privacy_row_overpass", "privacy_row_lists", "privacy_row_tolls", "privacy_row_heights",
                "privacy_row_chargers",
                "privacy_row_rest", "privacy_row_weather",
                "privacy_row_planned", "privacy_row_calendar", "privacy_row_tracker", "privacy_row_cloud",
                "privacy_row_share", "privacy_row_recorded", "privacy_cameras_alone", "privacy_stays",
                "privacy_microphone_iphone", "privacy_speech",
                "privacy_basis",
                "privacy_countries", "privacy_retention", "privacy_rights", "privacy_children", "privacy_changes",
            ]
        }
    }

    /// The limits the law wants set apart.
    fileprivate static let strong: Set = ["terms_13_5", "terms_13_6", "terms_19", "terms_19_keeps"]
}

struct LegalPage: View {
    let text: LegalText

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text(L("legal_version", Settings.termsVersion, L("legal_effective_date"))).font(.headline)
                ForEach(text.names, id: \.self) { name in
                    Text(Self.paragraph(name)).fontWeight(LegalText.strong.contains(name) ? .bold : nil)
                }
            }
            .textSelection(.enabled)
            .padding(20)
        }
        .navigationTitle(text == .terms ? L("terms_heading") : L("privacy_heading"))
    }

    private static func paragraph(_ name: String) -> String {
        switch name {
        case "terms_01", "privacy_responsible": L(name, L("publisher_name"), L("publisher_contact"))
        case "terms_24": L(name, L("publisher_contact"))
        default: L(name)
        }
    }
}

private struct LicensesPage: View {
    private static let files = ["notice", "apache-2.0", "mit-bsd", "mpl-2.0", "rust-crates"]

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 24) {
                ForEach(Self.files, id: \.self) { Text(SharedFiles.license($0)).font(.footnote.monospaced()) }
            }
            .padding(20)
        }
        .navigationTitle(L("about_licenses"))
    }
}
