import DrawnwayCore
import SwiftUI

/// The address and the token of the driver's own Traccar server, and then which vehicle is theirs.
struct TrackerPage: View {
    let model: DriveModel
    /// Closes what is over the map, for the way to the vehicle to be seen.
    let leave: () -> Void
    @State private var address = ""
    @State private var token = ""
    @State private var help: HowTo?

    private var tracker: Tracker { model.tracker }

    var body: some View {
        Form {
            if let server = tracker.server { setUp(server) } else { form }
            Section { HowToRow(subject: .tracker, open: $help) }
        }
        .formStyle(.grouped)
        .navigationTitle(L("tracker_title"))
    }

    private var form: some View {
        Section {
            TextField(L("tracker_address"), text: $address)
                .autocorrectionDisabled()
                #if os(iOS)
                    .keyboardType(.URL).textInputAutocapitalization(.never)
                #endif
            SecureField(L("tracker_token"), text: $token)
            Button(tracker.busy ? L("tracker_checking") : L("tracker_check")) {
                Task {
                    await tracker.check(address, token)
                    if tracker.server != nil { token = "" }
                }
            }
            .disabled(tracker.busy || address.isEmpty || token.isEmpty)
        } header: {
            Text(L("tracker_what")).textCase(nil)
        } footer: {
            TrackerNews(tracker: tracker)
        }
    }

    @ViewBuilder private func setUp(_ server: String) -> some View {
        Section {
            ForEach(tracker.offered, id: \.id) { device in
                Button {
                    tracker.pick(device)
                } label: {
                    HStack {
                        Text(device.name)
                        Spacer(minLength: 8)
                        if device.id == tracker.picked?.id { Image(systemName: "checkmark").foregroundStyle(.tint) }
                    }
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(device.id == tracker.picked?.id ? .isSelected : [])
            }
            // After a restart only the one picked is known.
            if tracker.devices.isEmpty {
                Button(tracker.busy ? L("tracker_checking") : L("tracker_list")) { Task { await tracker.listAgain() } }
                    .disabled(tracker.busy)
            }
        } header: {
            Text(tracker.ready ? server : L("tracker_which")).textCase(nil)
        } footer: {
            // Once a vehicle is picked its own row says it.
            if !tracker.ready { TrackerNews(tracker: tracker) }
        }
        if tracker.ready {
            Section {
                TrackedCar(model: model, leave: leave)
            } footer: {
                Text(L("tracker_where"))
            }
        }
        Section { Button(L("tracker_forget"), role: .destructive) { tracker.forget() } }
    }
}

/// Why the tracker gave nothing, said aloud as well as shown.
private struct TrackerNews: View {
    let tracker: Tracker

    var body: some View {
        if let text = tracker.trouble?.text {
            Text(text)
                .foregroundStyle(.wrong)
                .onAppear { AccessibilityNotification.Announcement(text).post() }
                .id(text)
        }
    }
}

/// The button that locates the vehicle and, once found, how long ago it was seen there and the way to it.
struct TrackedCar: View {
    let model: DriveModel
    var leave: () -> Void = {}

    private var tracker: Tracker { model.tracker }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let car = tracker.car {
                found(car)
                HStack(spacing: 20) {
                    Button {
                        leave()
                        Task { await model.goToTracked() }
                    } label: {
                        Text(L("tracker_go")).fontWeight(.semibold).frame(minHeight: 44).contentShape(.rect)
                    }
                    Button {
                        tracker.putAway()
                    } label: {
                        Text(L("close")).frame(minHeight: 44).contentShape(.rect)
                    }
                }
            }
            Button {
                Task { await tracker.locate() }
            } label: {
                Label(
                    tracker.busy ? L("tracker_checking") : L("tracker_locate"),
                    systemImage: "antenna.radiowaves.left.and.right"
                )
                .frame(minHeight: 44).contentShape(.rect)
            }
            .disabled(tracker.busy)
            TrackerNews(tracker: tracker)
        }
        .buttonStyle(.borderless)
    }

    private func found(_ car: Sighting) -> some View {
        // The age goes on growing while the screen stays open.
        TimelineView(.periodic(from: .now, by: 30)) { time in
            VStack(alignment: .leading, spacing: 2) {
                Label(L("tracker_car"), systemImage: "car.fill").font(.headline)
                Text(car.age(at: time.date))
                    .foregroundStyle(
                        car.isOld(at: time.date) ? AnyShapeStyle(.wrong) : AnyShapeStyle(.secondary))
                if let kph = car.movingKph {
                    let units = model.settings.units
                    Text(L("tracker_moving", "\(Shown.speed(kph, units)) \(Shown.speedUnit(units))"))
                        .foregroundStyle(.secondary)
                }
            }
            .accessibilityElement(children: .combine)
        }
        .modifier(Followed(tracker: tracker))
    }
}

/// A vehicle that moves is followed while it is looked at, and nobody is asked behind the driver's back.
private struct Followed: ViewModifier {
    let tracker: Tracker
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        content.task(id: phase) {
            guard phase == .active else { return }
            while !Task.isCancelled {
                do { try await Task.sleep(for: .seconds(30)) } catch { return }
                await tracker.refresh()
            }
        }
    }
}

extension DriveModel {
    /// The routes to where the vehicle was last seen.
    func goToTracked() async {
        guard let car = tracker.car else { return }
        await routes(
            to: FoundPlace(
                name: L("tracker_car"), detail: "", point: car.point, awayM: nil, isStreet: false, approximate: false))
    }
}
