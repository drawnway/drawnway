import DrawnwayCore
import SwiftUI

/// What a place is looked for.
enum PlacePurpose: Identifiable, Hashable {
    case go, stop
    case save(PlaceMark?)

    var id: Self { self }

    var title: String {
        switch self {
        case .go: L("search_where")
        case .stop: L("stop_add")
        case .save(.home): L("place_where_home")
        case .save(.work): L("place_where_work")
        case .save(nil): L("place_where_new")
        }
    }
}

/// Home, work and the others, one tap away from the routes there.
struct QuickPlaces: View {
    let model: DriveModel
    let set: (PlaceMark) -> Void
    let showAll: () -> Void

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 10) { buttons }
            VStack(spacing: 10) { buttons }
        }
    }

    @ViewBuilder private var buttons: some View {
        ForEach(PlaceMark.allCases, id: \.self) { mark in
            let place = model.saved[mark]
            Button {
                if let place { Task { await model.routes(to: place.found) } } else { set(mark) }
            } label: {
                QuickLabel(text: mark.text, detail: place == nil ? L("place_set") : nil, symbol: mark.symbol)
            }
        }
        Button(action: showAll) { QuickLabel(text: L("saved_places"), detail: nil, symbol: "star.fill") }
    }
}

private struct QuickLabel: View {
    let text: String
    let detail: String?
    let symbol: String

    var body: some View {
        VStack(spacing: 4) {
            Image(systemName: symbol).font(.title3).accessibilityHidden(true)
            Text(text).font(.subheadline.weight(.semibold)).multilineTextAlignment(.center)
            if let detail { Text(detail).font(.caption).foregroundStyle(.secondary) }
        }
        .frame(maxWidth: .infinity, minHeight: 60)
        .padding(.horizontal, 6)
        .background(.primary.opacity(0.08), in: .rect(cornerRadius: 16))
        .contentShape(.rect)
    }
}

/// Every saved place, to go to, name and remove.
struct SavedPlacesSheet: View {
    let model: DriveModel
    @Environment(\.dismiss) private var dismiss
    @State private var looking: PlacePurpose?
    @State private var renaming: SavedPlace?
    @State private var name = ""
    @State private var removing: SavedPlace?

    var body: some View {
        NavigationStack {
            List {
                Section { ForEach(PlaceMark.allCases, id: \.self, content: marked) }
                Section {
                    ForEach(model.saved.others) { line($0) }
                    Button(L("place_add"), systemImage: "plus") { looking = .save(nil) }.frame(minHeight: 44)
                } footer: {
                    if model.saved.all.isEmpty { Text(L("saved_places_empty")) }
                }
            }
            .navigationTitle(L("saved_places"))
            .toolbar { Button(L("close")) { dismiss() } }
        }
        .sheet(item: $looking, onDismiss: model.planner.forgetSearch) {
            PlacesSheet(model: model, planner: model.planner, purpose: $0)
        }
        .alert(L("place_name"), isPresented: .present($renaming), presenting: renaming) { place in
            TextField(L("place_name"), text: $name)
            Button(L("save")) { model.rename(place, to: name) }
            Button(L("cancel"), role: .cancel) {}
        }
        .alert(L("place_forget_title"), isPresented: .present($removing), presenting: removing) { place in
            Button(L("place_forget_yes"), role: .destructive) { model.forget(place) }
            Button(L("cancel"), role: .cancel) {}
        } message: {
            Text($0.title)
        }
        .problems(model, covered: looking != nil)
    }

    @ViewBuilder private func marked(_ mark: PlaceMark) -> some View {
        if let place = model.saved[mark] {
            line(place)
        } else {
            Button {
                looking = .save(mark)
            } label: {
                SavedLine(title: mark.text, detail: L("place_set"), symbol: mark.symbol)
            }
            .buttonStyle(.plain)
        }
    }

    private func line(_ place: SavedPlace) -> some View {
        HStack {
            Button {
                dismiss()
                Task { await model.routes(to: place.found) }
            } label: {
                SavedLine(
                    title: place.title, detail: place.mark == nil ? "" : place.name,
                    symbol: place.mark?.symbol ?? "star.fill")
            }
            .buttonStyle(.plain)
            .accessibilityHint(L("place_drive"))
            Menu {
                if let mark = place.mark {
                    Button(L("place_change"), systemImage: "magnifyingglass") { looking = .save(mark) }
                } else {
                    Button(L("rename"), systemImage: "pencil") {
                        name = place.name
                        renaming = place
                    }
                }
                Button(L("place_forget"), systemImage: "trash", role: .destructive) { removing = place }
            } label: {
                MoreMark()
            }
            .accessibilityLabel(L("place_more_of", place.title))
        }
    }
}

struct MoreMark: View {
    var body: some View {
        Image(systemName: "ellipsis.circle").font(.title3).frame(width: 44, height: 48).contentShape(.rect)
    }
}

private struct SavedLine: View {
    let title: String
    let detail: String
    let symbol: String

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: symbol).font(.title3).frame(width: 32).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.body.weight(.semibold))
                if !detail.isEmpty { Text(detail).font(.subheadline).foregroundStyle(.secondary) }
            }
            Spacer(minLength: 0)
        }
        .frame(minHeight: 48)
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
    }
}

/// The stops of a calculated route, in the order they are driven.
struct StopList: View {
    let model: DriveModel
    let add: () -> Void

    var body: some View {
        if let plan = model.plan {
            VStack(alignment: .leading, spacing: 4) {
                ForEach(Array(plan.stops.enumerated()), id: \.element.id) { place, stop in
                    HStack {
                        Text("\(place + 1)").font(.subheadline.bold()).monospacedDigit().frame(minWidth: 24)
                        Text(stop.name).lineLimit(2)
                        Spacer(minLength: 4)
                        Menu {
                            if place > 0 {
                                Button(L("stop_move_up", stop.name), systemImage: "arrow.up") { move(stop, -1) }
                            }
                            if place < plan.stops.count - 1 {
                                Button(L("stop_move_down", stop.name), systemImage: "arrow.down") { move(stop, 1) }
                            }
                            Button(L("stop_remove", stop.name), systemImage: "trash", role: .destructive) {
                                Task { await model.removeStop(stop.id) }
                            }
                        } label: {
                            MoreMark()
                        }
                        .accessibilityLabel(L("place_more_of", stop.name))
                    }
                }
                HStack(spacing: 20) {
                    if plan.takesStops {
                        Button(L("stop_add"), systemImage: "plus", action: add).frame(minHeight: 44)
                    }
                    if plan.stops.count > 1 {
                        Button(L("stop_best_order"), systemImage: "arrow.up.arrow.down") {
                            Task { await model.putStopsInBestOrder() }
                        }
                        .frame(minHeight: 44)
                    }
                }
            }
        }
    }

    private func move(_ stop: Stop, _ places: Int) { Task { await model.moveStop(stop.id, by: places) } }
}
