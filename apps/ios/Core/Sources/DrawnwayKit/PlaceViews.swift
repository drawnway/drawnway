import DrawnwayCore
import SwiftUI

/// Where to? The places that answer to what is typed.
struct PlacesSheet: View {
    let model: DriveModel
    @Bindable var planner: Planner
    @Environment(\.dismiss) private var dismiss
    @State private var open = true

    var body: some View {
        NavigationStack {
            List(Array((planner.found ?? []).enumerated()), id: \.offset) { _, place in
                Button {
                    dismiss()
                    Task { await model.routes(to: place) }
                } label: {
                    PlaceLine(place: place, units: model.settings.units)
                }
                .buttonStyle(.plain)
            }
            .overlay {
                if planner.searching {
                    ProgressView(L("place_searching"))
                } else if planner.found?.isEmpty == true {
                    Text(L("place_search_none")).foregroundStyle(.secondary).padding(24)
                }
            }
            .searchable(text: $planner.text, isPresented: $open, prompt: L("search_where"))
            // Only when asked to: the service is free and shared, and not for every letter.
            .onSubmit(of: .search) { Task { await model.search() } }
            .autocorrectionDisabled()
            .navigationTitle(L("search_where"))
            .toolbar { Button(L("close")) { dismiss() } }
            .onChange(of: planner.problem) { _, problem in
                if let problem { AccessibilityNotification.Announcement(problem).post() }
            }
            .safeAreaInset(edge: .bottom) {
                if let problem = planner.problem {
                    Text(problem).padding().frame(maxWidth: .infinity).background(.bar)
                }
            }
        }
    }
}

private struct PlaceLine: View {
    let place: FoundPlace
    let units: Units

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: place.isStreet ? "road.lanes" : "mappin.circle.fill")
                .font(.title3)
                .frame(width: 32)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(place.name).font(.body.weight(.semibold))
                if !place.detail.isEmpty { Text(place.detail).font(.subheadline).foregroundStyle(.secondary) }
                if place.approximate { Text(L("place_approximate")).font(.footnote).foregroundStyle(.secondary) }
            }
            Spacer(minLength: 8)
            if let away = place.awayM {
                Text(Shown.distance(away, units)).font(.subheadline).foregroundStyle(.secondary).monospacedDigit()
            }
        }
        .frame(minHeight: 48)
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
    }
}

/// The routes to a place, side by side. The one chosen is the one on the map.
struct WayPicker: View {
    let model: DriveModel

    var body: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 10) {
                ForEach(model.planner.ways) { way in
                    WayCard(way: way, chosen: way.id == model.planner.chosen, units: model.settings.units) {
                        Task { await model.choose(way) }
                    }
                }
            }
        }
        .scrollIndicators(.hidden)
    }
}

private struct WayCard: View {
    let way: Way
    let chosen: Bool
    let units: Units
    let choose: () -> Void

    var body: some View {
        Button(action: choose) {
            VStack(alignment: .leading, spacing: 3) {
                Text(way.reason?.text ?? L("reason_other")).font(.subheadline.weight(.semibold))
                Text(Shown.duration(way.choice.timeS)).font(.title3.bold()).monospacedDigit()
                Text(facts).font(.footnote).foregroundStyle(.secondary)
            }
            .padding(12)
            .frame(minWidth: 130, alignment: .leading)
            .background(.primary.opacity(0.06), in: .rect(cornerRadius: 14))
            .overlay {
                if chosen { RoundedRectangle(cornerRadius: 14).strokeBorder(.tint, lineWidth: 2.5) }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(chosen ? .isSelected : [])
    }

    private var facts: String {
        var facts = [Shown.distance(way.choice.lengthM, units)]
        if way.choice.hasToll { facts.append(L("toll_ahead")) }
        if let via = way.choice.via { facts.append(via) }
        return facts.joined(separator: " · ")
    }
}

extension ChoiceReason {
    var text: String {
        switch self {
        case .noFerry: L("reason_no_ferry")
        case .noToll: L("reason_no_toll")
        case .widest: L("reason_widest")
        case .fastest: L("reason_fastest")
        case .shortest: L("reason_shortest")
        case .straightest: L("reason_straightest")
        case .fewestUnlit: L("reason_fewest_unlit")
        case .fewestTurns: L("reason_fewest_turns")
        case .noHighway: L("reason_no_highway")
        case .curviest: L("reason_curviest")
        }
    }
}
