import DrawnwayCore
import SwiftUI

/// The streets, spots and areas the driver never wants to be led through.
struct AvoidedPage: View {
    let model: DriveModel
    let addStreet: () -> Void
    /// Goes to the map, to mark something there.
    let mark: (Marking.Kind) -> Void
    @State private var deleting: RefusedEntry?
    @State private var timing: RefusedEntry?

    var body: some View {
        List {
            part(L("refused_list_streets")) { if case .street = $0 { true } else { false } }
            part(L("refused_list_spots")) { if case .spot = $0 { true } else { false } }
            part(L("refused_list_areas")) { if case .area = $0 { true } else { false } }
            Section {
                Button(L("avoid_street"), systemImage: "plus", action: addStreet).frame(minHeight: 44)
                if !model.driving, model.drawer == nil {
                    Button(
                        L("refused_list_add_stretch"), systemImage: "point.topleft.down.to.point.bottomright.curvepath"
                    ) {
                        mark(.stretch)
                    }
                    .frame(minHeight: 44)
                    Button(L("refused_list_add_area"), systemImage: "circle.dashed") { mark(.circle) }
                        .frame(minHeight: 44)
                }
            } footer: {
                Text(
                    model.avoided.entries.isEmpty
                        ? "\(L("refused_list_empty")) \(L("refused_list_add_spot_hint"))"
                        : L("refused_list_add_spot_hint"))
            }
        }
        .navigationTitle(L("refused_list_title"))
        // Too long a title for the large letters.
        .toolbarTitleDisplayMode(.inline)
        .sheet(item: $timing) { entry in
            HoursSheet(hours: entry.hours) { hours in Task { await model.setAvoided(entry, hours: hours) } }
        }
        .toolbar { if model.busy { ProgressView().accessibilityLabel(L("road_finding")) } }
        .alert(
            deleting.map { L("refused_list_delete", $0.title) } ?? "", isPresented: .present($deleting),
            presenting: deleting
        ) { entry in
            Button(L("delete"), role: .destructive) { Task { await model.removeAvoided(entry) } }
            Button(L("cancel"), role: .cancel) {}
        }
    }

    @ViewBuilder private func part(_ title: String, _ holds: (RefusedPlace) -> Bool) -> some View {
        let entries = model.avoided.entries.filter { holds($0.place) }
        if !entries.isEmpty {
            Section(title) {
                ForEach(entries, id: \.id) { entry in
                    VStack(alignment: .leading, spacing: 0) {
                        HStack {
                            Toggle(
                                isOn: Binding {
                                    entry.enabled
                                } set: { on in
                                    Task { await model.setAvoided(entry, on: on) }
                                }
                            ) {
                                Text(entry.title)
                                if let part = entry.part { Text(part).font(.footnote).foregroundStyle(.secondary) }
                            }
                            .accessibilityLabel(
                                [L("refused_list_switch", entry.title), entry.part].compactMap(\.self).joined(
                                    separator: ", "))
                            Button {
                                deleting = entry
                            } label: {
                                Image(systemName: "trash").frame(width: 44, height: 44).contentShape(.rect)
                            }
                            .buttonStyle(.borderless)
                            .accessibilityLabel(L("refused_list_delete", entry.title))
                        }
                        Button {
                            timing = entry
                        } label: {
                            Label(entry.hoursText, systemImage: entry.hours == nil ? "clock" : "clock.fill")
                                .font(.footnote).multilineTextAlignment(.leading)
                                .frame(minWidth: 44, minHeight: 44, alignment: .leading).contentShape(.rect)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(L("refused_hours_of", entry.title))
                        .accessibilityValue(entry.hoursText)
                    }
                }
            }
        }
    }
}

extension RefusedEntry: Identifiable {}

extension RefusedEntry {
    fileprivate var hoursText: String { hours.map(WeekHours.text) ?? L("refused_hours_always") }

    /// Said of a street avoided only in part.
    fileprivate var part: String? {
        guard case .street(_, .some, let oneWay) = place else { return nil }
        return L(oneWay ? "refused_list_part_one_way" : "refused_list_part")
    }
}

/// Days and times as the driver's region writes them.
enum WeekHours {
    static let allDays: UInt8 = 127
    /// Ten at night to five in the morning, every day.
    static let nights = RefusedHours(days: allDays, from: 1320, until: 300)

    /// The days, Monday being zero, from the one a week begins on here, with their short names.
    static func week(_ calendar: Calendar = .current) -> [(day: Int, name: String)] {
        (0..<7).map { index in
            let fromSunday = (calendar.firstWeekday - 1 + index) % 7
            return ((fromSunday + 6) % 7, calendar.shortStandaloneWeekdaySymbols[fromSunday])
        }
    }

    /// On the first day of a year: today the clocks may change, and a time be missing.
    static func time(_ minute: UInt16, in zone: TimeZone = .current) -> Date {
        calendar(zone).date(
            from: DateComponents(year: 2001, month: 1, day: 1, hour: Int(minute) / 60, minute: Int(minute) % 60))
            ?? Date()
    }

    private static func calendar(_ zone: TimeZone) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        return calendar
    }

    static func minute(_ time: Date, in zone: TimeZone = .current) -> UInt16 {
        let parts = calendar(zone).dateComponents([.hour, .minute], from: time)
        return UInt16((parts.hour ?? 0) * 60 + (parts.minute ?? 0))
    }

    /// In one line: the days, unless it is all of them, and the times.
    static func text(_ hours: RefusedHours) -> String {
        let times = L("refused_hours_times", clock(hours.from), clock(hours.until))
        if hours.days == allDays { return times }
        let days = week().filter { hours.days & (1 << $0.day) != 0 }.map(\.name).joined(separator: ", ")
        return L("refused_hours_days", days, times)
    }

    static func clock(_ minute: UInt16) -> String {
        time(minute).formatted(date: .omitted, time: .shortened)
    }
}

/// When a place is avoided.
private struct HoursSheet: View {
    @State private var hours: RefusedHours?
    private let before: RefusedHours?
    let save: (RefusedHours?) -> Void
    @Environment(\.dismiss) private var dismiss

    init(hours: RefusedHours?, save: @escaping (RefusedHours?) -> Void) {
        _hours = State(initialValue: hours)
        before = hours
        self.save = save
    }

    var body: some View {
        NavigationStack {
            Form {
                Toggle(
                    L("refused_hours_always"),
                    isOn: Binding {
                        hours == nil
                    } set: {
                        hours = $0 ? nil : before ?? WeekHours.nights
                    })
                if let set = hours {
                    Section {
                        ForEach(WeekHours.week(), id: \.day) { day, name in
                            Toggle(
                                name,
                                isOn: Binding {
                                    set.days & (1 << day) != 0
                                } set: { on in
                                    hours?.days = on ? set.days | (1 << day) : set.days & ~(1 << day)
                                })
                        }
                    }
                    Section {
                        picker(L("refused_hours_from", WeekHours.clock(set.from)), set.from) { hours?.from = $0 }
                        picker(L("refused_hours_until", WeekHours.clock(set.until)), set.until) { hours?.until = $0 }
                    }
                }
            }
            .navigationTitle(L("refused_hours_title"))
            .toolbarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(L("save")) {
                        save(hours)
                        dismiss()
                    }
                    .disabled(hours?.days == 0)
                }
            }
        }
    }

    private func picker(_ title: String, _ minute: UInt16, _ change: @escaping (UInt16) -> Void) -> some View {
        DisclosureGroup(title) {
            DatePicker(
                title,
                selection: Binding {
                    WeekHours.time(minute)
                } set: {
                    change(WeekHours.minute($0))
                }, displayedComponents: .hourAndMinute
            )
            .labelsHidden()
            #if os(iOS)
                .datePickerStyle(.wheel)
            #endif
        }
    }
}

/// What is always avoided and matters to this trip, each with a way to let it through this once.
struct AvoidedHere: View {
    let model: DriveModel
    @State private var all = false
    private static let few = 3

    var body: some View {
        let entries = model.avoidedHere
        if !entries.isEmpty {
            let shown = all || entries.count == Self.few + 1 ? entries : Array(entries.prefix(Self.few))
            VStack(alignment: .leading, spacing: 4) {
                Text(L("avoided_here")).font(.subheadline.weight(.semibold))
                ForEach(shown) { entry in
                    let lifted = model.plan?.lifted.contains(entry.id) == true
                    let label = L(lifted ? "avoided_again" : "avoided_lift")
                    HStack {
                        Text(entry.title).fixedSize(horizontal: false, vertical: true)
                        Spacer(minLength: 8)
                        Button(label) { Task { await model.lift(entry, !lifted) } }
                            .frame(minHeight: 44)
                            .accessibilityLabel(L("avoided_action_label", label, entry.title))
                    }
                }
                if shown.count < entries.count {
                    Button(L("avoided_more", entries.count - shown.count)) { all = true }.frame(minHeight: 44)
                }
            }
        }
    }
}

/// Finds a street by its name, to avoid it from end to end.
struct StreetSheet: View {
    let model: DriveModel
    /// The street to begin with, where the driver said its name.
    var named: String?
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var open = true
    @State private var found: [FoundPlace]?
    @State private var trouble: String?
    /// What is being asked. Another question, or closing the sheet, ends it.
    @State private var asked: String?
    /// The one picked, while all of it is looked up. Closing the sheet calls it off.
    @State private var adding: FoundPlace?

    var body: some View {
        NavigationStack {
            List(Array((found ?? []).enumerated()), id: \.offset) { _, street in
                Button {
                    adding = street
                } label: {
                    PlaceLine(place: street, units: model.settings.units)
                }
                .buttonStyle(.plain)
                .disabled(adding != nil)
            }
            .overlay {
                if asked != nil || adding != nil {
                    ProgressView(L("place_searching"))
                } else if let trouble {
                    Text(trouble).padding(24)
                } else if found?.isEmpty == true {
                    Text(L("place_search_none")).foregroundStyle(.secondary).padding(24)
                }
            }
            .searchable(text: $name, isPresented: $open, prompt: L("avoid_street_hint"))
            .onSubmit(of: .search, look)
            .onAppear { if name.isEmpty, let named { said(named) } }
            .safeAreaInset(edge: .bottom) { VoiceSearch(listening: model.listening, heard: said) }
            .autocorrectionDisabled()
            .task(id: asked) { await search() }
            .task(id: adding) { await add() }
            .navigationTitle(L("avoid_street"))
            .toolbar { Button(L("close")) { dismiss() } }
        }
        .problems(model)
    }

    private func said(_ street: String) {
        name = street
        look()
    }

    private func look() {
        let text = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if !text.isEmpty { asked = text }
    }

    private func add() async {
        guard let adding else { return }
        if await model.keepOff(street: adding) {
            dismiss()
            // Goes on after the sheet is gone.
            Task { await model.offerAgain(avoidsMore: true) }
        }
        self.adding = nil
    }

    private func search() async {
        guard let asked else { return }
        trouble = nil
        do {
            let streets = try await model.streets(asked)
            guard !Task.isCancelled else { return }
            found = streets
        } catch {
            guard !Task.isCancelled else { return }
            found = nil
            trouble = (error as? RoadProblem)?.text ?? L("error_generic")
        }
        self.asked = nil
    }
}
