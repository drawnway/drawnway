import DrawnwayCore
import SwiftUI

/// The places that answer to what is typed: to go to, to stop at or to save.
struct PlacesSheet: View {
    let model: DriveModel
    @Bindable var planner: Planner
    var purpose = PlacePurpose.go
    @Environment(\.dismiss) private var dismiss
    @State private var open = true

    var body: some View {
        NavigationStack {
            List(Array((planner.found ?? []).enumerated()), id: \.offset) { _, place in
                HStack {
                    Button {
                        pick(place)
                    } label: {
                        PlaceLine(place: place, units: model.settings.units)
                    }
                    .buttonStyle(.plain)
                    if purpose == .go { saving(place) }
                }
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
            .navigationTitle(purpose.title)
            .toolbar { Button(L("close")) { dismiss() } }
            .onChange(of: planner.problem) { _, problem in
                if let problem { AccessibilityNotification.Announcement(problem).post() }
            }
            .safeAreaInset(edge: .bottom) {
                VStack(spacing: 0) {
                    if let problem = planner.problem {
                        Text(problem).padding().frame(maxWidth: .infinity).background(.bar)
                    }
                    VoiceSearch(listening: model.listening) { text in
                        planner.text = text
                        Task { await model.search() }
                    }
                }
            }
        }
        .problems(model)
    }

    private func pick(_ place: FoundPlace) {
        switch purpose {
        case .go: Task { await model.routes(to: place) }
        case .stop: Task { await model.addStop(place) }
        case .save(let mark): guard model.save(place, as: mark) else { return }
        }
        dismiss()
    }

    /// Saving keeps the search open: the star and the houses tell it was done.
    private func saving(_ place: FoundPlace) -> some View {
        Menu {
            Button(L("save"), systemImage: "star") { model.save(place) }
            Button(L("place_set_home"), systemImage: "house") { model.save(place, as: .home) }
            Button(L("place_set_work"), systemImage: "briefcase") { model.save(place, as: .work) }
            OtherMapButtons(point: place.point)
            // Also the way there for who cannot press and hold the map.
            Button(L("refused_list_never_here"), systemImage: "nosign", role: .destructive) {
                dismiss()
                Task { await model.avoid(spot: place.point) }
            }
        } label: {
            if let kept = model.saved.all.first(where: { $0.point == place.point }) {
                Image(systemName: kept.mark?.symbol ?? "star.fill").font(.title3).frame(width: 44, height: 48)
                    .contentShape(.rect)
            } else {
                MoreMark()
            }
        }
        .accessibilityLabel(L("place_more_of", place.name))
    }
}

struct PlaceLine: View {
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
        if model.planner.looking {
            HStack(spacing: 10) {
                ProgressView()
                Text(L("light_looking")).font(.footnote).foregroundStyle(.secondary)
            }
            .accessibilityElement(children: .combine)
        }
        ScrollView(.horizontal) {
            HStack(spacing: 10) {
                let costs = model.wayCosts
                let cheapest = WayCost.cheapest(costs)
                ForEach(Array(model.planner.ways.enumerated()), id: \.element.id) { at, way in
                    WayCard(
                        way: way, cost: costs.indices.contains(at) ? costs[at] : nil, cheapest: at == cheapest,
                        chosen: way.id == model.planner.chosen, units: model.settings.units
                    ) {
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
    let cost: WayCost?
    let cheapest: Bool
    let chosen: Bool
    let units: Units
    let choose: () -> Void

    var body: some View {
        Button(action: choose) {
            VStack(alignment: .leading, spacing: 3) {
                Text([way.why, cheapest ? L("reason_cheapest") : nil].compactMap(\.self).joined(separator: " · "))
                    .font(.subheadline.weight(.semibold))
                Text(Shown.duration(way.choice.timeS)).font(.title3.bold()).monospacedDigit()
                Text(facts).font(.footnote).foregroundStyle(.secondary)
                if let unlit = way.unlit {
                    Text(unlit == 0 ? L("road_all_lit") : counted("road_unlit", unlit))
                        .font(.footnote).foregroundStyle(.secondary)
                }
                if let street = way.avoidedPlace {
                    Label(L("blocked_ways_through", street), systemImage: "exclamationmark.triangle.fill")
                        .font(.footnote)
                }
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
        if let cost { facts.append(cost.text) } else if way.choice.hasToll { facts.append(L("toll_ahead")) }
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
