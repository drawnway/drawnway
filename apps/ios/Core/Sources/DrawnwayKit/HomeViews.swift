import DrawnwayCore
import SwiftUI
import UniformTypeIdentifiers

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

/// The open route, before it is driven.
struct RoutePanel: View {
    let model: DriveModel
    let route: OpenRoute
    let addStop: () -> Void
    let showNearby: (NearbyTarget?) -> Void
    @State private var joining: DriveModel.Joining?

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
        .sheet(item: $joining) { one in
            JoinSheet(joining: one, units: model.settings.units) { near in Task { await model.join(one, near: near) } }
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
            AvoidedHere(model: model)
            StopList(model: model, add: addStop)
            CheckCard(model: model)
            HStack(spacing: 12) {
                Button(L("start")) { Task { await model.go() } }.buttonStyle(MainButton()).disabled(!model.mayStart)
                Button(L("simulate")) { model.simulate() }.buttonStyle(SideButton())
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
            if model.startsAway {
                more(L("join_route"), "arrow.triangle.merge") { Task { joining = await model.joining() } }
            }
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

/// Every route kept here, to open, name, share and delete.
struct RoutesSheet: View {
    let model: DriveModel
    @Environment(\.dismiss) private var dismiss
    @State private var search = ""
    @State private var renaming: KeptRoute?
    @State private var name = ""
    @State private var deleting: KeptRoute?

    private var found: [KeptRoute] {
        search.isEmpty ? model.routes : model.routes.filter { $0.name.localizedStandardContains(search) }
    }

    var body: some View {
        NavigationStack {
            List(found) { kept in
                Button {
                    dismiss()
                    Task { await model.open(kept) }
                } label: {
                    RouteLine(kept: kept, units: model.settings.units)
                }
                .buttonStyle(.plain)
                .swipeActions {
                    Button(L("delete"), role: .destructive) { deleting = kept }
                    Button(L("rename")) { rename(kept) }
                }
                .contextMenu {
                    Button(L("rename"), systemImage: "pencil") { rename(kept) }
                    Button(L("plan_change"), systemImage: "scribble") {
                        dismiss()
                        Task { await model.change(kept) }
                    }
                    ShareLink(item: SharedRoute(model: model, kept: kept), preview: SharePreview(kept.name)) {
                        Label(L("share_gpx"), systemImage: "square.and.arrow.up")
                    }
                    Button(L("delete"), systemImage: "trash", role: .destructive) { deleting = kept }
                }
            }
            .overlay { if found.isEmpty, !search.isEmpty { Text(L("search_none")).foregroundStyle(.secondary) } }
            .searchable(text: $search, prompt: L("search_routes"))
            .navigationTitle(L("your_routes"))
            .toolbar { Button(L("close")) { dismiss() } }
        }
        .alert(L("rename_route"), isPresented: .present($renaming), presenting: renaming) { kept in
            TextField(L("rename_route"), text: $name)
            Button(L("save")) { Task { await model.rename(kept, to: name) } }
            Button(L("cancel"), role: .cancel) {}
        }
        .alert(L("delete_route"), isPresented: .present($deleting), presenting: deleting) { kept in
            Button(L("delete"), role: .destructive) { Task { await model.delete(kept) } }
            Button(L("cancel"), role: .cancel) {}
        } message: {
            Text(L("delete_route_body", $0.name))
        }
        .problems(model)
    }

    private func rename(_ kept: KeptRoute) {
        name = kept.name
        renaming = kept
    }
}

/// A route handed to another app, as the GPX every navigation app reads.
private struct SharedRoute: Transferable {
    let model: DriveModel
    let kept: KeptRoute

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: UTType(filenameExtension: "gpx") ?? .xml) {
            try await $0.model.gpx(of: $0.kept)
        }
        .suggestedFileName { "\($0.kept.name).gpx" }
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
