import DrawnwayCore
import SwiftUI

/// The streets, spots and areas the driver never wants to be led through.
struct AvoidedPage: View {
    let model: DriveModel
    let addStreet: () -> Void
    /// Goes to the map, to mark something there.
    let mark: (Marking.Kind) -> Void
    @State private var deleting: RefusedEntry?

    var body: some View {
        List {
            part(L("refused_list_streets")) { if case .street = $0 { true } else { false } }
            part(L("refused_list_spots")) { if case .spot = $0 { true } else { false } }
            part(L("refused_list_areas")) { if case .area = $0 { true } else { false } }
            Section {
                Button(L("avoid_street"), systemImage: "plus", action: addStreet).frame(minHeight: 44)
                if !model.driving {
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
                }
            }
        }
    }
}

extension RefusedEntry {
    /// Said of a street avoided only in part.
    fileprivate var part: String? {
        guard case .street(_, .some, let oneWay) = place else { return nil }
        return L(oneWay ? "refused_list_part_one_way" : "refused_list_part")
    }
}

/// Finds a street by its name, to avoid it from end to end.
struct StreetSheet: View {
    let model: DriveModel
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
            .onSubmit(of: .search) {
                let text = name.trimmingCharacters(in: .whitespacesAndNewlines)
                if !text.isEmpty { asked = text }
            }
            .autocorrectionDisabled()
            .task(id: asked) { await search() }
            .task(id: adding) { await add() }
            .navigationTitle(L("avoid_street"))
            .toolbar { Button(L("close")) { dismiss() } }
        }
        .problems(model)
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
