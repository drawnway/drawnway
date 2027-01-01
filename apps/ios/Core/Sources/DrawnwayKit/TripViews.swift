import CoreTransferable
import DrawnwayCore
import SwiftUI
import UniformTypeIdentifiers

/// How many trips were driven and how far in all, then each of them.
struct TripsPage: View {
    let model: DriveModel
    @State private var clearing = false
    /// The trip to delete, once the driver says so.
    @State private var leaving: TripEntry?

    private var trips: [TripEntry] { model.trips.trips }
    private var units: Units { model.settings.units }

    var body: some View {
        List {
            if trips.isEmpty {
                Text(L("trips_none")).foregroundStyle(.secondary)
            } else {
                // A trip leaves the week it is summed in as the minutes pass.
                TimelineView(.everyMinute) { time in sums(time.date) }
                Section {
                    ForEach(TripMonth.of(trips), id: \.month) { month in
                        LabeledContent(month.month.formatted(.dateTime.year().month(.wide))) { Text(summed(month)) }
                    }
                    KilometerCost(settings: model.settings)
                }
                Section {
                    ForEach(trips) { trip in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(trip.name ?? day(trip)).lineLimit(2)
                            Text(detail(trip)).font(.subheadline).foregroundStyle(.secondary)
                        }
                        .accessibilityElement(children: .combine)
                        .swipeActions(allowsFullSwipe: false) {
                            // Not marked as destructive: the row would go before the answer.
                            Button(L("delete")) { leaving = trip }.tint(Palette.red)
                        }
                    }
                }
                Section {
                    ShareLink(item: TripsTable(trips: trips), preview: SharePreview(L("trips"))) {
                        Label(L("trips_export"), systemImage: "square.and.arrow.up")
                    }
                    Button(L("trips_clear"), role: .destructive) { clearing = true }
                }
            }
        }
        .navigationTitle(L("trips"))
        .alert(
            L("trip_delete_title"),
            isPresented: .init {
                leaving != nil
            } set: {
                if !$0 { leaving = nil }
            }
        ) {
            if let leaving {
                Button(L("delete"), role: .destructive) { model.changeTrips { try $0.remove(leaving.id) } }
            }
            Button(L("cancel"), role: .cancel) {}
        } message: {
            if let leaving { Text("\(leaving.name ?? day(leaving))\n\(detail(leaving))") }
        }
        .alert(L("trips_clear_title"), isPresented: $clearing) {
            Button(L("trips_clear"), role: .destructive) { model.changeTrips { try $0.clear() } }
            Button(L("cancel"), role: .cancel) {}
        }
    }

    private func sums(_ now: Date) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(all)
                .font(.headline)
            ForEach(model.trips.sums(now: now), id: \.days) { sum in
                Text(summed(sum)).foregroundStyle(.secondary)
            }
            let over = trips.reduce(0) { $0 + ($1.overLimitS ?? 0) }
            if over >= 1 { Text(L("trip_over_speed", Shown.duration(over))) }
            if let cost = Spent.written(TripEntry.costs(of: trips)) { Text(L("trip_cost_total", cost)) }
        }
    }

    private var all: String {
        let driven = Shown.distance(trips.reduce(0) { $0 + $1.distanceM }, units)
        return counted("trips_total", trips.count, with: trips.count, driven)
    }

    private func summed(_ month: TripMonth) -> String {
        [
            counted("trips_total", month.trips, with: month.trips, Shown.distance(month.meters, units)),
            Shown.duration(month.seconds), Spent.written(month.costs).map { L("trip_cost_total", $0) },
        ]
        .compactMap(\.self).joined(separator: " · ")
    }

    private func summed(_ sum: TripSum) -> String {
        let driven = "\(Shown.distance(sum.meters, units)) · \(Shown.duration(sum.seconds))"
        return counted("trips_in_days", sum.trips, with: sum.days, sum.trips, driven)
    }

    private func day(_ trip: TripEntry) -> String { trip.endedAt.formatted(date: .abbreviated, time: .shortened) }

    private func detail(_ trip: TripEntry) -> String {
        let day = trip.name == nil ? "" : "\(day(trip)) · "
        let cost = trip.spent.map { " · \(Costs.shown($0.amount, in: $0.currency))" } ?? ""
        return "\(day)\(Shown.distance(trip.distanceM, units)) · \(Shown.duration(trip.durationS))\(cost)"
    }
}

private struct TripsTable: Transferable {
    let trips: [TripEntry]

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .commaSeparatedText) { Data(TripLog.table($0.trips).utf8) }
            .suggestedFileName("drawnway-trips.csv")
    }
}

/// The way back to the car, and to forget where it is.
struct ParkedRow: View {
    let model: DriveModel

    var body: some View {
        // With the largest letters one under the other, and no word is broken.
        ViewThatFits(in: .horizontal) {
            HStack {
                go
                Spacer(minLength: 8)
                forget
            }
            VStack(alignment: .leading) {
                go
                forget
            }
        }
    }

    private var go: some View {
        Button {
            Task { await model.goToParked() }
        } label: {
            Label(L("parked_go"), systemImage: "car.fill").frame(minHeight: 44).contentShape(.rect)
        }
    }

    private var forget: some View {
        Button {
            model.changeTrips { try $0.park(at: nil) }
        } label: {
            Text(L("parked_forget")).frame(minHeight: 44).contentShape(.rect)
        }
    }
}

/// After a trip stopped on the way: only the driver knows whether the car stays there.
struct ParkHereRow: View {
    let model: DriveModel
    let place: Point

    var body: some View {
        HStack {
            Button {
                model.changeTrips { try $0.park(at: place) }
            } label: {
                Label(L("parked_here"), systemImage: "car.fill").frame(maxWidth: .infinity)
            }
            .buttonStyle(SideButton())
            RoundButton(text: L("close"), symbol: "xmark") { model.trips.leaveOffer() }
        }
    }
}
