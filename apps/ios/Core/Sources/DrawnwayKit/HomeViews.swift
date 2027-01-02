import DrawnwayCore
import SwiftUI

/// The ways to start: a file, or a route already here.
struct HomePanel: View {
    let model: DriveModel
    let whereTo: () -> Void
    let openFile: () -> Void
    let showRoutes: () -> Void
    let setPlace: (PlaceMark) -> Void
    let showPlaces: () -> Void

    private static let recent = 3

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let kept = model.unfinished { unfinished(kept) }
            Button(action: whereTo) { Label(L("search_where"), systemImage: "magnifyingglass") }
                .buttonStyle(SideButton())
            if model.trips.parked != nil { ParkedRow(model: model) }
            if model.tracker.ready { TrackedCar(model: model) }
            QuickPlaces(model: model, set: setPlace, showAll: showPlaces).buttonStyle(.plain)
            Button(action: openFile) { Label(L("open_route"), systemImage: "square.and.arrow.down") }
                .buttonStyle(MainButton())
            FreeWays(model: model)
            if model.routes.isEmpty {
                Button(L("sample_trip")) { Task { await model.openSample() } }.buttonStyle(SideButton())
            } else {
                ForEach(model.routes.prefix(Self.recent)) { kept in
                    Button {
                        Task { await model.open(kept) }
                    } label: {
                        RouteLine(kept: kept, units: model.settings.units)
                    }
                    .buttonStyle(.plain)
                }
                Button(L("your_routes"), action: showRoutes).buttonStyle(SideButton())
            }
        }
        .disabled(model.busy)
    }

    private func unfinished(_ kept: KeptRoute) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(L("resume_trip")).font(.headline)
            Text(kept.name).foregroundStyle(.secondary)
            HStack {
                Button(L("resume_continue")) { Task { await model.goOn() } }.buttonStyle(MainButton())
                Button(L("close")) { model.letUnfinishedGo() }.buttonStyle(SideButton())
            }
        }
    }
}

struct RouteLine: View {
    let kept: KeptRoute
    let units: Units

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "point.bottomleft.forward.to.point.topright.scurvepath")
                .font(.title3)
                .frame(width: 32)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(kept.name).font(.body.weight(.semibold)).lineLimit(2)
                Text("\(Shown.distance(kept.lengthM, units)) · \(counted("turns", kept.turns))")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
        }
        .frame(minHeight: 48)
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
    }
}

/// What the panel of the open route opens. It is told when one of them is gone.
struct RouteSheets: ViewModifier {
    let model: DriveModel
    @Binding var showsDetails: Bool
    @Binding var joining: DriveModel.Joining?
    let closed: () -> Void

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: $showsDetails, onDismiss: closed) { RouteDetails(model: model) }
            .sheet(item: $joining, onDismiss: closed) { one in
                JoinSheet(joining: one, units: model.settings.units) { near in
                    Task { await model.join(one, near: near) }
                }
            }
    }
}

/// The open route, before it is driven.
struct RoutePanel: View {
    let model: DriveModel
    let route: OpenRoute
    let addStop: () -> Void
    let showNearby: (NearbyTarget?) -> Void
    let showDetails: () -> Void
    @Binding var joining: DriveModel.Joining?
    /// A route calculated between the same two ends, to compare this one with.
    @State private var twin: KeptRoute?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(route.name).font(.title3.bold()).lineLimit(2)
                    Text(facts).foregroundStyle(.secondary)
                }
                Spacer(minLength: 8)
                RoundButton(text: L("close"), symbol: "xmark") { model.closeRoute() }
            }
            // Closing stays possible while something is calculated. A start would leave it out.
            choices.disabled(model.busy)
        }
        .task(id: route.kept?.id) {
            twin = nil
            guard let kept = route.kept, kept.searched == nil else { return }
            twin = await model.calculatedTwin(of: kept)
        }
    }

    private var choices: some View {
        VStack(alignment: .leading, spacing: 14) {
            if model.planner.ways.count > 1 || model.planner.looking { WayPicker(model: model) }
            if let street = model.planner.way?.avoidedPlace {
                VStack(alignment: .leading, spacing: 2) {
                    Label(L("blocked_ways_through", street), systemImage: "exclamationmark.triangle.fill")
                        .font(.subheadline.weight(.semibold))
                    Text(L("avoid_street_still")).font(.footnote).foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
            }
            if let trouble = model.planner.zoneTrouble {
                Label(trouble.text, systemImage: "leaf.fill").font(.subheadline)
            }
            if let floods = model.weatherWatch.shown { FloodRow(shown: floods) }
            RouteSums(model: model)
            AvoidedHere(model: model)
            StopList(model: model, add: addStop)
            CheckCard(model: model)
            HStack(spacing: 12) {
                if route.sample {
                    Button(L("simulate")) { model.simulate() }.buttonStyle(MainButton())
                } else {
                    Button(L("start")) { Task { await model.go() } }.buttonStyle(MainButton())
                        .disabled(!model.mayStart)
                    Button(L("simulate")) { model.simulate() }.buttonStyle(SideButton())
                }
            }
            if model.nearbyTargets.contains(.destination) {
                more(L("nearby_destination"), "parkingsign") { showNearby(.destination) }
            }
            more(L("nearby_along"), "magnifyingglass") { showNearby(nil) }
            if route.kept != nil {
                Button {
                    Task { await model.turnAround() }
                } label: {
                    Label(L("drive_reversed"), systemImage: route.reversed ? "checkmark" : "arrow.left.arrow.right")
                        .frame(minHeight: 44)
                }
                .accessibilityAddTraits(route.reversed ? .isSelected : [])
            }
            if let kept = route.kept, !route.reversed {
                more(L("plan_change"), "scribble") { Task { await model.change(kept) } }
            }
            if let twin, let kept = route.kept {
                more(L("compare_with_calculated"), "arrow.triangle.branch") {
                    Task { await model.compare(kept, with: twin) }
                }
            }
            if model.startsAway {
                more(L("join_route"), "arrow.triangle.merge") { Task { joining = await model.joining() } }
            }
            if let plan = model.plan {
                CheckOnGoogle(model: model, line: route.info.geometry, stops: plan.stops.map(\.point))
            }
            more(L("route_details"), "list.bullet.rectangle", showDetails)
            WeatherRows(model: model, route: route.info)
            RouteMapRow(model: model, route: route)
        }
    }

    private func more(_ text: String, _ symbol: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Label(text, systemImage: symbol).frame(minHeight: 44) }
    }

    private var facts: String {
        var parts = [Shown.distance(route.info.lengthM, model.settings.units), counted("turns", Int(route.info.turns))]
        if !route.info.stops.isEmpty { parts.append(counted("stops_on_way", route.info.stops.count)) }
        if route.reversed { parts.append(L("reversed")) }
        return parts.joined(separator: " · ")
    }
}

/// Asks whether the route is driven whole or from its nearest point.
private struct JoinSheet: View {
    let joining: DriveModel.Joining
    let units: Units
    let join: (_ near: Bool) -> Void
    @State private var near = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    choice(L("join_whole"), L("join_whole_detail", Shown.distance(joining.startM, units)), false)
                    if let skipped = joining.near?.skippedM {
                        choice(L("join_near"), L("join_near_detail", Shown.distance(skipped, units)), true)
                    }
                } header: {
                    Text(L("join_title"))
                } footer: {
                    Text(L("join_from_here"))
                }
            }
            .navigationTitle(L("join_route"))
            .toolbarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(L("join_accept")) {
                        dismiss()
                        join(near)
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func choice(_ title: String, _ detail: String, _ isNear: Bool) -> some View {
        Button {
            near = isNear
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                    Text(detail).font(.subheadline).foregroundStyle(.secondary)
                }
                Spacer()
                if near == isNear { Image(systemName: "checkmark").foregroundStyle(.tint) }
            }
            .frame(minHeight: 48)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(near == isNear ? .isSelected : [])
    }
}

extension Binding {
    /// Whether there is something to show. Closing it lets that go.
    static func present<Item>(_ item: Binding<Item?>) -> Binding<Bool> where Value == Bool, Item: Sendable {
        Binding {
            item.wrappedValue != nil
        } set: {
            if !$0 { item.wrappedValue = nil }
        }
    }
}

extension View {
    /// What went wrong, told once, with the way to the settings of the phone where that helps.
    /// Not by a screen that is under another: it could not show it.
    func problems(_ model: DriveModel, covered: Bool = false) -> some View {
        modifier(Problems(model: model, covered: covered))
    }
}

private struct Problems: ViewModifier {
    let model: DriveModel
    let covered: Bool
    @Environment(\.openURL) private var openURL

    private var shows: Binding<Bool> {
        Binding {
            model.problem != nil && !covered
        } set: {
            if !$0, !covered { model.problem = nil }
        }
    }

    func body(content: Content) -> some View {
        content.alert(model.problem ?? "", isPresented: shows) {
            #if os(iOS)
                if model.needsSettings, let settings = URL(string: UIApplication.openSettingsURLString) {
                    Button(L("open_app_settings")) {
                        model.needsSettings = false
                        openURL(settings)
                    }
                }
            #endif
            Button(L("close"), role: .cancel) { model.needsSettings = false }
        }
    }
}
