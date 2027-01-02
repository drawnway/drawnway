import DrawnwayCore
import Foundation

/// One trip that ended, as the history shows it.
struct TripEntry: Codable, Identifiable, Equatable, Sendable {
    let id: UUID
    let endedAt: Date
    let distanceM: Double
    let durationS: Double
    let arrived: Bool
    /// The name of the route driven, if there was one.
    let name: String?
    /// How long they drove over the speed they are warned above.
    var overLimitS: Double?
    /// What a kilometer cost on the day of the trip, in millionths.
    var costPerKmMicros: Int64?
    /// The money of that price. The phone may be set to another country since.
    var currency: String?
}

/// What was driven in a stretch of time.
struct TripSum: Equatable {
    let days: Int
    let trips: Int
    let meters: Double
    let seconds: Double
}

/// The trips driven, newest first, and where the car was left. Both are kept on this phone only.
@MainActor @Observable
final class TripLog {
    static let most = 200
    /// Shorter than this is a start by mistake, not a trip worth keeping.
    static let shortestM = 200.0
    /// Driven this far, the car is no longer where it was left.
    static let leftAfterM = 300.0
    /// A trip to a place this near to the parked car was made to it, and without it. The road can end that far off.
    private static let sameSpotM = 150.0
    private static let summedDays = [7, 30]

    private(set) var trips: [TripEntry] = []
    private(set) var parked: Point?
    /// Where the car may stand after a trip stopped on the way. Stopping can also mean driving on with no guide.
    private(set) var parkHere: Point?

    @ObservationIgnored private let file: PrivateFile
    @ObservationIgnored private let parkedFile: PrivateFile

    private struct Spot: Codable {
        let lat: Double
        let lng: Double
    }

    init(folder: URL) {
        file = PrivateFile(folder: folder, name: "trips.json")
        parkedFile = PrivateFile(folder: folder, name: "parked.json")
    }

    /// False when what was kept cannot be read. It is put aside, and not written over.
    func load() -> Bool {
        var whole = true
        switch parkedFile.read(as: { try JSONDecoder().decode(Spot.self, from: $0) }) {
        case .read(let spot): parked = Point(lat: spot.lat, lng: spot.lng)
        case .none: break
        case .damaged: whole = false
        }
        switch file.read(as: { try JSONDecoder().decode([TripEntry].self, from: $0) }) {
        case .read(let kept): trips = kept
        case .none: break
        case .damaged: whole = false
        }
        return whole
    }

    /// A trip ended, on its way to a place, with the car last seen at another.
    func ended(
        _ totals: TripTotals, on name: String?, to goal: Point?, lastSeen: Point?, costPerKm: Int64? = nil,
        at date: Date = Date()
    ) throws {
        // Neither the trip nor where the car is waits for the other to be written.
        let written = Result {
            guard totals.distanceM >= Self.shortestM else { return }
            let entry = TripEntry(
                id: UUID(), endedAt: date, distanceM: totals.distanceM, durationS: totals.durationS,
                arrived: totals.arrived, name: name,
                overLimitS: totals.overLimitS, costPerKmMicros: costPerKm,
                currency: costPerKm.flatMap { _ in Costs.currency })
            try write(Array(([entry] + trips).prefix(Self.most)))
        }
        parkHere = nil
        try left(totals, to: goal, lastSeen: lastSeen)
        try written.get()
    }

    /// Where the car is after a trip.
    private func left(_ totals: TripTotals, to goal: Point?, lastSeen: Point?) throws {
        if totals.arrived {
            try park(at: totals.arrivedAt ?? lastSeen)
        } else if totals.distanceM >= Self.leftAfterM {
            let toTheCar = parked.flatMap { car in goal.map { car.meters(to: $0) < Self.sameSpotM } } ?? false
            if !toTheCar {
                // It moved, and nobody knows where it stands now.
                defer { parkHere = lastSeen }
                try park(at: nil)
            }
        }
    }

    /// Remembers where the car is, or forgets it.
    func park(at place: Point?) throws {
        if let place {
            try parkedFile.write(JSONEncoder().encode(Spot(lat: place.lat, lng: place.lng)))
        } else {
            try parkedFile.delete()
        }
        parked = place
        // Asked about until it is written: the driver can try again.
        parkHere = nil
    }

    func leaveOffer() { parkHere = nil }

    func remove(_ id: UUID) throws { try write(trips.filter { $0.id != id }) }

    func clear() throws {
        try file.delete()
        trips = []
    }

    /// Adds the trips of a backup to those here, which are known by when they ended.
    func restore(_ more: [TripEntry]) -> Restored {
        func moment(_ trip: TripEntry) -> Int64 { Int64(trip.endedAt.timeIntervalSince1970 * 1000) }
        var known = Set(trips.map(moment))
        let new = more.filter { known.insert(moment($0)).inserted }
        // The oldest go when there are more than are kept, as they do after any trip.
        let all = (trips + new).sorted { $0.endedAt > $1.endedAt }.prefix(Self.most)
        return (try? write(Array(all))) == nil ? .none : .all
    }

    private func write(_ entries: [TripEntry]) throws {
        try file.write(JSONEncoder().encode(entries))
        trips = entries
    }

    /// The sums worth a line each: a stretch with no trip says nothing, and neither does a longer one that
    /// holds the same trips as the one before it. A trip from the future, after the clock was set back, counts.
    func sums(now: Date = Date()) -> [TripSum] {
        Self.summedDays.reduce(into: []) { sums, days in
            let recent = trips.filter { $0.endedAt >= now.addingTimeInterval(-Double(days) * 86_400) }
            guard !recent.isEmpty, recent.count != sums.last?.trips else { return }
            sums.append(
                TripSum(
                    days: days, trips: recent.count, meters: recent.reduce(0) { $0 + $1.distanceM },
                    seconds: recent.reduce(0) { $0 + $1.durationS }))
        }
    }

    /// The trips as a table a spreadsheet opens, in units and number forms that do not depend on the language.
    nonisolated static func table(_ trips: [TripEntry], in zone: TimeZone = .current) -> String {
        let format = Date.ISO8601FormatStyle(timeZone: zone)
        let plain = Locale(identifier: "en_US_POSIX")
        let rows = trips.map { trip in
            [
                trip.endedAt.formatted(format),
                String(format: "%.2f", locale: plain, trip.distanceM / 1000),
                String(format: "%.1f", locale: plain, trip.durationS / 60),
                trip.arrived ? "yes" : "no",
                field(trip.name ?? ""),
                trip.cost.map(Costs.plain) ?? "",
                trip.spent?.currency ?? "",
            ].joined(separator: ",") + "\n"
        }
        return "ended,distance_km,duration_min,arrived,route,cost,currency\n" + rows.joined()
    }

    /// A text as one field: quoted, and never read as a formula by a spreadsheet.
    private nonisolated static func field(_ text: String) -> String {
        let plain = text.unicodeScalars.first.map { "=+-@\t\r".unicodeScalars.contains($0) } == true ? "'\(text)" : text
        return "\"\(plain.replacingOccurrences(of: "\"", with: "\"\""))\""
    }
}

extension DriveModel {
    /// Back to where the car was left.
    func goToParked() async {
        guard let place = trips.parked else { return }
        await routes(
            to: FoundPlace(
                name: L("parked_name"), detail: "", point: place, awayM: nil, isStreet: false, approximate: false))
    }

    /// What the driver changes in the history has to be told when it is not written.
    func changeTrips(_ change: (TripLog) throws -> Void) {
        do { try change(trips) } catch { problem = L("error_generic") }
    }
}
