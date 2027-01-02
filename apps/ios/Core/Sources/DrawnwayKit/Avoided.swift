import DrawnwayCore
import Foundation
import Observation

/// The streets and spots the driver never wants to be led through, kept on this phone only. The
/// form of the list and its limits are the core's.
@MainActor @Observable
final class Avoided {
    private(set) var entries: [RefusedEntry] = []
    /// The roads the driver saw closed on the trip under way, the newest last. They are not on the list.
    private(set) var closed: [Point] = []
    /// As many as one trip keeps. The service takes only a few places, and the newest are the ones ahead.
    private static let mostClosed = 8
    @ObservationIgnored private let file: PrivateFile

    init(folder: URL) { file = PrivateFile(folder: folder, name: "avoided.list") }

    /// False when what was kept cannot be read. It is put aside, and not written over.
    func load() -> Bool {
        switch file.read(as: { try readRefused(kept: $0) }) {
        case .read(let read): entries = read
        case .none: break
        case .damaged: return false
        }
        return true
    }

    /// Keeps a road off for the rest of the trip, with those closed `before`.
    func close(_ place: Point, after before: [Point]) { closed = (before + [place]).suffix(Self.mostClosed) }

    /// Those of a trip that goes on, or none when it ends.
    func setClosed(_ places: [Point]) { closed = places.suffix(Self.mostClosed) }

    /// The closed roads as entries of the list, with numbers the kept ones never reach.
    var closures: [RefusedEntry] {
        closed.enumerated().map { at, place in
            RefusedEntry(id: .max - UInt32(at), name: nil, enabled: true, place: .spot(point: place), hours: nil)
        }
    }

    /// Adds a place, or switches the one that is there back on.
    func add(_ place: RefusedPlace, name: String?) throws(AvoidTrouble) {
        if let at = entries.firstIndex(where: { $0.isSame(place, name) }) {
            if entries[at].enabled { throw .already }
            return try set(entries[at].id, on: true)
        }
        try write(entries + [RefusedEntry(id: 0, name: name, enabled: true, place: place, hours: nil)])
    }

    func set(_ id: UInt32, on: Bool) throws(AvoidTrouble) {
        try write(
            entries.map { entry in
                var entry = entry
                if entry.id == id { entry.enabled = on }
                return entry
            })
    }

    /// No hours stand for always.
    func set(_ id: UInt32, hours: RefusedHours?) throws(AvoidTrouble) {
        try write(
            entries.map { entry in
                var entry = entry
                if entry.id == id { entry.hours = hours }
                return entry
            })
    }

    /// Whether one more fits, asked before the driver marks it.
    func room(forArea: Bool) throws(AvoidTrouble) {
        let count = entries.count { entry in
            switch entry.place {
            case .area: forArea
            case .street: !forArea
            case .spot: false
            }
        }
        if forArea, count >= Self.mostAreas { throw .fullAreas(UInt32(Self.mostAreas)) }
        if !forArea, count >= Self.mostStreets { throw .fullStreets(UInt32(Self.mostStreets)) }
    }

    /// The limits of the core, to tell of them in time. It has the last word.
    private static let mostStreets = 10
    private static let mostAreas = 20

    func remove(_ id: UInt32) throws(AvoidTrouble) { try write(entries.filter { $0.id != id }) }

    /// Adds the places of a backup. Those here stay as they are, and what has no room is left out.
    func restore(_ more: [RefusedEntry]) -> Restored {
        let new = more.filter { one in !entries.contains { $0.place == one.place } }.map { one in
            var one = one
            one.id = 0
            return one
        }
        if new.isEmpty { return .all }
        // The core has the limits. The list is short, so the most that fit are found by trying.
        for count in stride(from: new.count, to: 0, by: -1)
        where (try? write(entries + new.prefix(count))) != nil {
            return count == new.count ? .all : .some
        }
        return .none
    }

    private func write(_ changed: [RefusedEntry]) throws(AvoidTrouble) {
        do {
            let kept = try writeRefused(entries: changed)
            // Read back for the numbers the core gave.
            let read = try readRefused(kept: kept)
            try file.write(kept)
            entries = read
        } catch let error as RefusedError {
            throw AvoidTrouble(error)
        } catch {
            throw .notKept
        }
    }

    // MARK: What a route is asked to stay off

    /// Told as the one of the phone, except in a test.
    @ObservationIgnored var clock: () -> Date = { Date() }

    /// What holds now: switched on, within its hours, and not lifted for the trip.
    func inForce(lifting lifted: Set<UInt32> = []) -> InForce {
        let at = clock()
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        let now = calendar.dateComponents([.weekday, .hour, .minute], from: at)
        // The calendar counts from Sunday as one, and the core from Monday as zero.
        let weekday = UInt8(((now.weekday ?? 1) + 5) % 7)
        let minute = UInt16((now.hour ?? 0) * 60 + (now.minute ?? 0))
        return InForce(
            entries: entries.filter { entry in
                guard entry.enabled, !lifted.contains(entry.id) else { return false }
                // Hours the core does not take hold always: better a detour than a street refused.
                return entry.hours.map { (try? refusedHolds(hours: $0, weekday: weekday, minute: minute)) ?? true }
                    ?? true
            }, closures: closures)
    }

    /// Whether the list changes by itself as the time goes by.
    var changesWithTheHour: Bool { entries.contains { $0.enabled && $0.hours != nil } }

    /// Those a trip by these places may meet, the nearest first, and those already lifted for it.
    func near(_ way: [Point], lifted: Set<UInt32>, met: [String]) -> [RefusedEntry] {
        let listed = entries.filter(\.enabled)
        let away = awayFromWay(groups: listed.map(\.place.shape), way: way)
        return zip(listed, away).compactMap { entry, away -> (entry: RefusedEntry, away: Double)? in
            let isMet = lifted.contains(entry.id) || met.contains(entry.title)
            return (isMet ? 0 : away).map { (entry, $0) }
        }
        .sorted { $0.away < $1.away }
        .map(\.entry)
    }

    /// The names of what a calculated route goes through: spots, areas and parts of streets. The whole streets
    /// are told by where it is `stillAlong`.
    nonisolated static func entered(by choice: RoadChoice, of entries: [RefusedEntry]) async -> [String] {
        let parts = names(of: choice.refusedParts, in: entries)
        // The line for the map is made simpler, and can pass a spot by that the road goes through.
        return parts + (await entered(byFile: choice.gpx, of: entries)).filter { !parts.contains($0) }
    }

    /// The names of the spots and areas a path goes through. A street needs the names of the roads under it.
    nonisolated static func entered(by path: [Point], of entries: [RefusedEntry]) async -> [String] {
        guard path.count > 1 else { return [] }
        let points = path.map { "<trkpt lat=\"\($0.lat)\" lon=\"\($0.lng)\"/>" }.joined()
        let file = Data("<gpx version=\"1.1\"><trk><trkseg>\(points)</trkseg></trk></gpx>".utf8)
        return await entered(byFile: file, of: entries)
    }

    private nonisolated static func entered(byFile file: Data, of entries: [RefusedEntry]) async -> [String] {
        let here = entries.contains { entry in
            if case .street = entry.place { false } else { true }
        }
        guard here else { return [] }
        let found = await Task.detached {
            try? routeCheckKept(bytes: file, reversed: false, limits: nil, refused: entries).problems
        }.value
        return names(of: found ?? [], in: entries)
    }

    private nonisolated static func names(of problems: [RouteProblem], in entries: [RefusedEntry]) -> [String] {
        var names: [String] = []
        for problem in problems where problem.refused != nil {
            let name = entries.first { $0.id == problem.refused }?.name ?? problem.road ?? unnamed(problem.kind)
            if !names.contains(name) { names.append(name) }
        }
        return names
    }

    private nonisolated static func unnamed(_ kind: ProblemKind) -> String {
        switch kind {
        case .refusedStreet: L("avoided_unnamed_street")
        case .refusedArea: L("avoided_unnamed_area")
        default: L("avoided_unnamed_spot")
        }
    }

}

/// The part of the list a route is asked to stay off.
struct InForce {
    /// Those of the list, and then the roads seen closed.
    let entries: [RefusedEntry]
    /// The roads seen closed on this trip, the newest first. One is close to the vehicle, where a spot of the
    /// list is let through.
    let closed: [Point]
    private let listed: [RefusedEntry]

    init(entries: [RefusedEntry], closures: [RefusedEntry] = []) {
        listed = entries
        self.entries = entries + closures
        closed = closures.reversed().compactMap { if case .spot(let point) = $0.place { point } else { nil } }
    }

    /// A request kept off the parts of streets and the areas as well, as far as the service takes it.
    func off(_ request: String) -> String {
        // The answer is checked all the same.
        entries.isEmpty ? request : (try? keepOffRefused(body: request, refused: entries)) ?? request
    }

    /// The answer to a request kept off the list, asked again while a route goes past a spot on a road that
    /// is still open: the service closes only the road nearest a spot, and an avenue has two. A question
    /// that gives no way does not take the place of an answer that has one. `rounds` is the most
    /// requests one question makes for that.
    func route(
        _ request: String, bestOrder: Bool = false, rounds: Int = 3, by service: RoadService
    ) async throws -> Data {
        var request = request
        var answer = try await service.route(request, bestOrder: bestOrder)
        let spots = entries.filter { if case .spot = $0.place { true } else { false } }
        guard !spots.isEmpty else { return answer }
        for _ in 1..<rounds {
            let (asked, given) = (request, answer)
            let closer = await Task.detached {
                try? keepOffPassed(body: asked, answer: given, refused: spots)
            }.value
            guard let closer else { break }
            request = closer
            do {
                answer = try await service.route(request, bestOrder: bestOrder)
            } catch {
                // What the driver did next ends it. Otherwise the way there is stands, and says what it enters.
                try Task.checkCancellation()
                break
            }
        }
        return answer
    }

    var spots: [Point] { listed.compactMap { if case .spot(let point) = $0.place { point } else { nil } } }

    var areas: [[Point]] { entries.compactMap { if case .area(let corners) = $0.place { corners } else { nil } } }

    var streets: [AvoidedStreet] {
        entries.compactMap { entry in
            guard case .street(let points, nil, _) = entry.place else { return nil }
            return AvoidedStreet(name: entry.name ?? "", points: points, missed: [])
        }
    }

    /// Those a route through these points can come by.
    func streets(near way: [Point]) -> [AvoidedStreet] {
        let all = streets
        return zip(all, awayFromWay(groups: all.map(\.points), way: way)).filter { $0.1 != nil }.map(\.0)
    }
}

extension RefusedPlace {
    fileprivate var points: [Point] {
        switch self {
        case .spot(let point): [point]
        case .street(let points, _, _): points
        case .area(let corners): corners
        }
    }

    /// All of it that is known: of a part of a street, the line that was marked too.
    fileprivate var shape: [Point] {
        if case .street(let points, .some(let stretch), _) = self { points + stretch } else { points }
    }
}

extension RefusedEntry {
    /// One name can be a street in many towns.
    fileprivate func isSame(_ other: RefusedPlace, _ otherName: String?) -> Bool {
        switch (place, other) {
        case (.street(let mine, nil, _), .street(let its, nil, _)):
            // The map tells its points in any order, and may have found more of them since.
            name == otherName && !Set(mine).isDisjoint(with: its)
        default: place == other
        }
    }

    var title: String {
        if let name, !name.isEmpty { return name }
        return switch place {
        case .spot(let point): point.text
        case .street: L("avoided_unnamed_street")
        case .area: L("avoided_unnamed_area")
        }
    }
}

enum AvoidTrouble: Error, Equatable {
    case already, notKept
    case fullStreets(UInt32)
    case fullSpots(UInt32)
    case fullAreas(UInt32)

    fileprivate init(_ error: RefusedError) {
        self =
            switch error {
            case .TooManyStreets(let most): .fullStreets(most)
            case .TooManySpots(let most): .fullSpots(most)
            case .TooManyAreas(let most): .fullAreas(most)
            default: .notKept
            }
    }

    var text: String {
        switch self {
        case .already: L("refused_list_already")
        case .notKept: L("refused_list_not_saved")
        case .fullStreets(let most): L("refused_list_full_streets", Int(most))
        case .fullSpots(let most): L("refused_list_full_spots", Int(most))
        case .fullAreas(let most): L("refused_list_full_areas", Int(most))
        }
    }
}

extension Point {
    /// For a place with no name.
    var text: String { String(format: "%.5f, %.5f", locale: Locale(identifier: "en_US_POSIX"), lat, lng) }
}

extension [RefusedEntry] {
    /// Those that refuse only a part of a street, which an answer of the router is held against.
    var partsOfStreets: [RefusedEntry] {
        filter { if case .street(_, let stretch, _) = $0.place { $0.enabled && stretch != nil } else { false } }
    }
}
