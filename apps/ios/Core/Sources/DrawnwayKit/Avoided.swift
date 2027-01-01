import DrawnwayCore
import Foundation
import Observation

/// The streets and spots the driver never wants to be led through, kept on this phone only. The
/// form of the list and its limits are the core's.
@MainActor @Observable
final class Avoided {
    private(set) var entries: [RefusedEntry] = []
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

    /// A request kept off the parts of streets and the areas as well, as far as the service takes it.
    func off(_ request: String) -> String {
        let list = entries.filter(\.enabled)
        // The answer is checked all the same.
        return list.isEmpty ? request : (try? keepOffRefused(body: request, refused: list)) ?? request
    }

    /// The names of the spots and areas a path goes through. A street needs the names of the roads under it.
    nonisolated static func entered(by path: [Point], of entries: [RefusedEntry]) async -> [String] {
        let here = entries.contains { entry in
            if case .street = entry.place { false } else { entry.enabled }
        }
        guard path.count > 1, here else { return [] }
        let found = await Task.detached {
            let points = path.map { "<trkpt lat=\"\($0.lat)\" lon=\"\($0.lng)\"/>" }.joined()
            let file = Data("<gpx version=\"1.1\"><trk><trkseg>\(points)</trkseg></trk></gpx>".utf8)
            return try? routeCheckKept(bytes: file, reversed: false, limits: nil, refused: entries).problems
        }.value
        var names: [String] = []
        for problem in found ?? [] where problem.refused != nil {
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

    var spots: [Point] {
        entries.filter(\.enabled).compactMap { if case .spot(let point) = $0.place { point } else { nil } }
    }

    var areas: [[Point]] {
        entries.filter(\.enabled).compactMap { if case .area(let corners) = $0.place { corners } else { nil } }
    }

    var streets: [AvoidedStreet] {
        entries.filter(\.enabled).compactMap { entry in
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
