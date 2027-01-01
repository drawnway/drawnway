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

    var spots: [Point] {
        entries.filter(\.enabled).compactMap { if case .spot(let point) = $0.place { point } else { nil } }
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

    fileprivate init(_ error: RefusedError) {
        self =
            switch error {
            case .TooManyStreets(let most): .fullStreets(most)
            case .TooManySpots(let most): .fullSpots(most)
            default: .notKept
            }
    }

    var text: String {
        switch self {
        case .already: L("refused_list_already")
        case .notKept: L("refused_list_not_saved")
        case .fullStreets(let most): L("refused_list_full_streets", Int(most))
        case .fullSpots(let most): L("refused_list_full_spots", Int(most))
        }
    }
}

extension Point {
    /// For a place with no name.
    var text: String { String(format: "%.5f, %.5f", locale: Locale(identifier: "en_US_POSIX"), lat, lng) }
}
