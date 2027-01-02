import DrawnwayCore
import EventKit
import SwiftUI

/// An event of the calendar, as far as it is looked at.
struct CalendarEvent: Equatable, Identifiable, Sendable {
    let id: String
    let title: String
    let place: String
    let begins: Date
    var allDay = false
}

/// The calendars of the phone. Read only, and never before the driver said yes.
struct Calendars: Sendable {
    var allowed: @Sendable () -> Bool
    var ask: @Sendable () async -> Bool
    var events: @Sendable (_ from: Date, _ to: Date) async -> [CalendarEvent]

    static let phone = Calendars(
        allowed: { EKEventStore.authorizationStatus(for: .event) == .fullAccess },
        ask: { (try? await EKEventStore().requestFullAccessToEvents()) == true },
        events: { from, to in
            // Reading them takes a while, and not on the main thread.
            await Task.detached {
                let store = EKEventStore()
                return store.events(matching: store.predicateForEvents(withStart: from, end: to, calendars: nil))
                    .map {
                        CalendarEvent(
                            id: "\($0.eventIdentifier ?? "") \($0.startDate.timeIntervalSince1970)",
                            title: $0.title ?? "", place: $0.location ?? "", begins: $0.startDate, allDay: $0.isAllDay)
                    }
            }.value
        })

    private static let ahead: TimeInterval = 14 * 24 * 60 * 60
    private static let most = 20
    private static let longest = 120

    /// The events a drive can be planned to: still to come, at an hour of a day, at a place that is not a link to a
    /// meeting on line. The next one first.
    func drivable(now: Date) async -> [CalendarEvent] {
        guard allowed() else { return [] }
        return await events(now, now + Self.ahead).compactMap { event -> CalendarEvent? in
            let place = event.place.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !event.allDay, event.begins > now, !place.isEmpty, !place.contains("://") else { return nil }
            let title = event.title.trimmingCharacters(in: .whitespacesAndNewlines)
            return CalendarEvent(
                id: event.id, title: String(title.prefix(Self.longest)), place: String(place.prefix(Self.longest)),
                begins: event.begins)
        }
        .sorted { $0.begins < $1.begins }
        .prefix(Self.most).map(\.self)
    }
}

/// The switch for the calendar, off until the driver turns it on, and the events it offers. The permission is asked
/// only then, after it is said what is read.
struct CalendarRows: View {
    let model: DriveModel
    @Bindable var settings: Settings
    let plan: (CalendarEvent) -> Void
    @State private var explains = false
    @State private var refused = false
    @State private var events: [CalendarEvent]?
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var phase

    /// Without the permission, taken back in the settings of the phone, the switch shows off.
    private var on: Bool { settings.calendarDrives && model.calendars.allowed() }

    var body: some View {
        Section {
            Toggle(
                L("calendar_switch"),
                isOn: Binding {
                    on
                } set: { wanted in
                    if wanted, !model.calendars.allowed() { explains = true } else { settings.calendarDrives = wanted }
                }
            )
            .task(id: on ? phase : nil) {
                guard on else { return }
                events = await model.calendars.drivable(now: model.clock())
            }
            .alert(L("calendar_switch"), isPresented: $explains) {
                Button(L("calendar_continue")) {
                    Task {
                        let yes = await model.calendars.ask()
                        (settings.calendarDrives, refused) = (yes, !yes)
                    }
                }
                Button(L("cancel"), role: .cancel) {}
            } message: {
                Text(L("calendar_explain"))
            }
            if refused, !on {
                Text(L("calendar_refused_iphone")).foregroundStyle(.secondary)
                #if os(iOS)
                    Button(L("open_app_settings")) {
                        if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                    }
                #endif
            }
            if on, let events {
                if events.isEmpty { Text(L("calendar_none")).foregroundStyle(.secondary) }
                ForEach(events) { event in row(event) }
            }
        }
    }

    private func row(_ event: CalendarEvent) -> some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text(event.title.isEmpty ? event.place : event.title).font(.body.weight(.semibold))
                Text("\(event.begins.formatted(date: .abbreviated, time: .shortened)) · \(event.place)")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            .accessibilityElement(children: .combine)
            Spacer(minLength: 8)
            Button(L("calendar_plan")) { plan(event) }.buttonStyle(.borderless).frame(minHeight: 44)
        }
    }
}

/// The places found for what an event says, and then when to leave. The search starts with the tap that opened this.
struct EventSheet: View {
    private enum Search {
        case going
        case found([FoundPlace])
        case failed
    }

    let model: DriveModel
    let event: CalendarEvent
    @State private var search = Search.going
    @State private var tries = 0
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                switch search {
                case .going: ProgressView(L("place_searching")).frame(maxWidth: .infinity)
                case .failed:
                    Text(L("error_road_service"))
                    Button(L("nearby_retry")) { tries += 1 }
                case .found(let places):
                    if places.isEmpty { Text(L("calendar_not_found")) }
                    ForEach(Array(places.enumerated()), id: \.offset) { _, place in
                        NavigationLink {
                            PlanForm(model: model, target: target(place), at: event.begins) { dismiss() }
                        } label: {
                            PlaceLine(place: place, units: model.settings.units)
                        }
                    }
                }
            }
            .navigationTitle(event.place)
            .toolbarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } } }
        }
        .task(id: tries) {
            // Coming back from the next page asks nothing again.
            if case .found = search { return }
            search = .going
            do {
                search = .found(try await model.find(event.place))
            } catch RoadProblem.nothing {
                search = .found([])
            } catch {
                if !Task.isCancelled { search = .failed }
            }
        }
    }

    private func target(_ place: FoundPlace) -> PlanTarget {
        PlanTarget(
            id: event.id, title: event.title.isEmpty ? place.name : event.title,
            goal: .place(lat: place.point.lat, lng: place.point.lng), driveS: nil)
    }
}
