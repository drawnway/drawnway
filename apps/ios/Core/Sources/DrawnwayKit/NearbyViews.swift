import DrawnwayCore
import SwiftUI

/// What to look for beside the route, and then the list of it.
struct NearbySheet: View {
    let model: DriveModel
    @Environment(\.dismiss) private var dismiss

    private var nearby: Nearby { model.nearby }

    var body: some View {
        NavigationStack {
            content
                .navigationTitle(nearby.target?.title ?? L("nearby_along"))
                .toolbarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        if nearby.target != nil {
                            Button(L("back"), systemImage: "chevron.backward") { model.offerNearby() }
                        }
                    }
                    ToolbarItem(placement: .confirmationAction) { Button(L("close")) { dismiss() } }
                }
        }
        .presentationDetents([.medium, .large])
        // The route it was about is not the open one any more.
        .onChange(of: model.shownNearby == nil) { _, gone in if gone { dismiss() } }
    }

    @ViewBuilder private var content: some View {
        switch nearby.stage {
        case .choosing:
            List(model.nearbyTargets) { target in
                Button {
                    model.lookNearby(for: target)
                } label: {
                    Label(target.title, systemImage: target.symbol).frame(minHeight: 44)
                }
            }
        case .asking:
            ProgressView(L("place_searching")).frame(maxWidth: .infinity, maxHeight: .infinity)
        case .failed:
            VStack(spacing: 16) {
                Text(L("nearby_failed"))
                Button(L("nearby_retry")) { if let target = nearby.target { model.lookNearby(for: target) } }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.large)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .found(let found):
            if found.places.isEmpty {
                Text(nearby.target == .rest ? L("rest_none") : L("nearby_none")).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                // A place can be there twice, with the same name.
                List(Array(found.places.enumerated()), id: \.offset) { _, place in
                    Button {
                        nearby.show(place)
                        dismiss()
                    } label: {
                        NearbyText(place: place, nearby: nearby, units: model.settings.units)
                            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                            .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }
}

/// The name of a place, and how far it is with what else is known of it.
private struct NearbyText: View {
    let place: NearbyPlace
    let nearby: Nearby
    let units: Units

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(place.shownName).font(.headline).lineLimit(2)
            Text(line).font(.subheadline).foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }

    private var line: String {
        var parts = [Shown.distance(place.distanceM, units)]
        if case .found(let found) = nearby.stage, let open = found.open[place.position] {
            parts.append(L(open ? "place_open" : "place_closed"))
        }
        if nearby.target == .destination {
            if let fee = place.fee { parts.append(L(fee ? "nearby_paid" : "nearby_free")) }
            if let built = place.parking { parts.append(built.text) }
            if let cars = place.capacity { parts.append(counted("nearby_capacity", Int(cars))) }
        } else if nearby.target != .rest {
            parts.append(L("nearby_off", Shown.distance(place.offM, units)))
        }
        if let charger = place.charger { parts += charger.texts }
        return parts.joined(separator: " · ")
    }
}

/// The place picked, over the map that shows it, and what can be done with it before a trip.
struct PinnedPanel: View {
    let model: DriveModel
    let place: NearbyPlace
    let showList: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top) {
                NearbyText(place: place, nearby: model.nearby, units: model.settings.units)
                Spacer(minLength: 8)
                RoundButton(text: L("close"), symbol: "xmark") { model.nearby.close() }
            }
            if model.nearby.target == .destination, model.mayPark {
                Button(L("parking_here")) { Task { await model.park(at: place) } }.buttonStyle(MainButton())
                    .disabled(model.busy)
            } else if model.nearby.target != .destination, model.mayPark, model.plan?.takesStops == true {
                Button(L("stop_add_here")) { Task { await model.stop(at: place) } }.buttonStyle(MainButton())
                    .disabled(model.busy)
            }
            Button(L("back"), action: showList).buttonStyle(SideButton()).disabled(model.busy)
        }
    }
}

/// The same during a trip, where it is only looked at.
struct PinnedPill: View {
    let model: DriveModel
    let place: NearbyPlace
    let close: () -> Void

    var body: some View {
        HStack(alignment: .top) {
            NearbyText(place: place, nearby: model.nearby, units: model.settings.units)
            Spacer(minLength: 8)
            RoundButton(text: L("close"), symbol: "xmark", action: close)
        }
        .padding(12)
        .background(.background, in: .rect(cornerRadius: 22))
        .shadow(color: .black.opacity(0.2), radius: 5, y: 2)
    }
}

extension NearbyPlace {
    /// Its name, or the word for what it is.
    var shownName: String {
        if let name { return name }
        return switch kind {
        case .fuel: L("nearby_a_fuel")
        case .charging: L("nearby_a_charging")
        case .parking: L("nearby_a_parking")
        case .food: L("nearby_a_food")
        }
    }
}

extension ParkingKind {
    fileprivate var text: String {
        switch self {
        case .surface: L("nearby_surface")
        case .multiStorey: L("nearby_multi_storey")
        case .underground: L("nearby_underground")
        }
    }
}

extension Charger {
    /// Its power, its plugs and who runs it, where the map has them.
    fileprivate var texts: [String] {
        let power = kw.map { L("electric_kw", Int($0.rounded())) } ?? L("electric_kw_unknown")
        let named = mapped ? plugs.map(\.plug.text) : [L("ev_plug_unknown")]
        return [power] + named + [`operator`].compactMap(\.self)
    }
}

extension Plug {
    /// The name a plug goes by everywhere.
    fileprivate var text: String {
        switch self {
        case .type1: "Type 1"
        case .type2: "Type 2"
        case .ccs1: "CCS 1"
        case .ccs2: "CCS 2"
        case .chademo: "CHAdeMO"
        case .nacs: "NACS (Tesla)"
        case .gbAc: "GB/T AC"
        case .gbDc: "GB/T DC"
        }
    }
}
