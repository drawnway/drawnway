import DrawnwayCore
import SwiftUI

/// The streets and spots the driver never wants to be led through.
struct AvoidedPage: View {
    let model: DriveModel
    @State private var adding = false

    var body: some View {
        List {
            part(L("refused_list_streets")) { if case .street = $0 { true } else { false } }
            part(L("refused_list_spots")) { if case .spot = $0 { true } else { false } }
            part(L("refused_list_areas")) { if case .area = $0 { true } else { false } }
            Section {
                Button(L("avoid_street"), systemImage: "plus") { adding = true }.frame(minHeight: 44)
            } footer: {
                Text(
                    model.avoided.entries.isEmpty
                        ? "\(L("refused_list_empty")) \(L("refused_list_add_spot_hint"))"
                        : L("refused_list_add_spot_hint"))
            }
        }
        .navigationTitle(L("refused_list_title"))
        .sheet(isPresented: $adding) { StreetSheet(model: model) }
        .problems(model)
    }

    @ViewBuilder private func part(_ title: String, _ holds: (RefusedPlace) -> Bool) -> some View {
        let entries = model.avoided.entries.filter { holds($0.place) }
        if !entries.isEmpty {
            Section(title) {
                ForEach(entries, id: \.id) { entry in
                    HStack {
                        Toggle(
                            entry.title,
                            isOn: Binding {
                                entry.enabled
                            } set: { on in
                                Task { await model.setAvoided(entry, on: on) }
                            }
                        )
                        .accessibilityLabel(L("refused_list_switch", entry.title))
                        Button {
                            Task { await model.removeAvoided(entry) }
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

/// Finds a street by its name, to avoid it from end to end.
private struct StreetSheet: View {
    let model: DriveModel
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var open = true
    @State private var found: [FoundPlace]?
    @State private var trouble: String?
    /// What is being asked. Another question, or closing the sheet, ends it.
    @State private var asked: String?
    @State private var adding = false

    var body: some View {
        NavigationStack {
            List(Array((found ?? []).enumerated()), id: \.offset) { _, street in
                Button {
                    adding = true
                    Task {
                        await model.avoid(street: street)
                        dismiss()
                    }
                } label: {
                    PlaceLine(place: street, units: model.settings.units)
                }
                .buttonStyle(.plain)
                .disabled(adding)
            }
            .overlay {
                if asked != nil || adding {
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
            .navigationTitle(L("avoid_street"))
            .toolbar { Button(L("close")) { dismiss() } }
        }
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
