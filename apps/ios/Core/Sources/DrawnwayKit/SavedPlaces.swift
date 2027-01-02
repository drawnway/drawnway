import DrawnwayCore
import Foundation
import Observation

/// What a saved place is to the driver. There is one of each.
enum PlaceMark: String, Codable, CaseIterable {
    case home, work

    var text: String {
        switch self {
        case .home: L("place_home")
        case .work: L("place_work")
        }
    }

    var symbol: String {
        switch self {
        case .home: "house.fill"
        case .work: "briefcase.fill"
        }
    }
}

struct SavedPlace: Codable, Identifiable, Equatable {
    let id: UUID
    var name: String
    let lat: Double
    let lng: Double
    var mark: PlaceMark?

    var point: Point { Point(lat: lat, lng: lng) }
    /// "Home", or the name it was given.
    var title: String { mark?.text ?? name }
    /// As the search would have found it.
    var found: FoundPlace {
        FoundPlace(name: title, detail: "", point: point, awayM: nil, isStreet: false, approximate: false)
    }
}

/// The places the driver goes to, kept on this phone only.
@MainActor @Observable
final class SavedPlaces {
    static let most = 200
    nonisolated static let longestName = 80

    private(set) var all: [SavedPlace] = []
    @ObservationIgnored private let file: PrivateFile

    init(folder: URL) { file = PrivateFile(folder: folder, name: "places.json") }

    /// False when what was kept cannot be read. It is put aside, and not written over.
    func load() -> Bool {
        switch file.read(as: { try JSONDecoder().decode([SavedPlace].self, from: $0) }) {
        case .read(let places): all = places
        case .none: break
        case .damaged: return false
        }
        return true
    }

    subscript(mark: PlaceMark) -> SavedPlace? { all.first { $0.mark == mark } }
    var others: [SavedPlace] { all.filter { $0.mark == nil } }

    /// Saves a place. The one that had the same mark stays, without it.
    func keep(_ place: FoundPlace, as mark: PlaceMark? = nil) throws(PlaceTrouble) {
        var places = all
        let name = String(place.name.prefix(Self.longestName))
        if let mark {
            if let before = places.firstIndex(where: { $0.mark == mark }) { places[before].mark = nil }
            places.removeAll { $0.mark == nil && $0.point == place.point }
        } else if places.contains(where: { $0.mark == nil && $0.point == place.point && $0.name == name }) {
            return
        }
        guard places.count < Self.most else { throw .full }
        places.insert(SavedPlace(id: UUID(), name: name, lat: place.point.lat, lng: place.point.lng, mark: mark), at: 0)
        try write(places)
    }

    func rename(_ id: UUID, to name: String) throws(PlaceTrouble) {
        let name = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.longestName))
        guard !name.isEmpty, let at = all.firstIndex(where: { $0.id == id }) else { return }
        var places = all
        places[at].name = name
        try write(places)
    }

    func forget(_ id: UUID) throws(PlaceTrouble) { try write(all.filter { $0.id != id }) }

    /// Adds the places of a backup. Those here stay as they are, and keep their marks.
    func restore(_ more: [SavedPlace]) -> Restored {
        var places = all
        for var place in more {
            if let mark = place.mark, places.contains(where: { $0.mark == mark }) { place.mark = nil }
            if let here = places.firstIndex(where: {
                $0.id == place.id || ($0.point == place.point && $0.name == place.name)
            }) {
                if places[here].mark == nil { places[here].mark = place.mark }
            } else {
                places.append(place)
            }
        }
        let fits = places.count <= Self.most
        guard (try? write(Array(places.prefix(Self.most)))) != nil else { return .none }
        return fits ? .all : .some
    }

    private func write(_ places: [SavedPlace]) throws(PlaceTrouble) {
        do {
            try file.write(JSONEncoder().encode(places))
        } catch {
            throw .notKept
        }
        all = places
    }
}

enum PlaceTrouble: Error {
    case full, notKept

    var text: String {
        switch self {
        case .full: L("error_places_full")
        case .notKept: L("refused_list_not_saved")
        }
    }
}

/// A small file that tells where somebody lives: closed until the phone is unlocked once after it is
/// turned on, and left out of its backup.
@MainActor
final class PrivateFile {
    enum Kept<Content> {
        case none, damaged
        case read(Content)
    }

    private let folder: URL
    private let path: URL
    /// What is there could be neither read nor put aside: nothing is written over it.
    private var unread = false

    init(folder: URL, name: String) {
        self.folder = folder
        path = folder.appending(path: name)
    }

    /// What was kept. What makes no sense is put aside.
    func read<Content>(as content: (Data) throws -> Content) -> Kept<Content> {
        let bytes: Data
        do {
            bytes = try Data(contentsOf: path)
        } catch CocoaError.fileReadNoSuchFile {
            return .none
        } catch {
            unread = true
            return .damaged
        }
        if let content = try? content(bytes) { return .read(content) }
        unread = !putAside()
        return .damaged
    }

    func write(_ bytes: Data) throws {
        if unread { throw CocoaError(.fileWriteNoPermission) }
        try RouteShelf.make(folder)
        try bytes.write(to: path, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// Nothing of it stays, nor what was put aside.
    func delete() throws {
        if unread { throw CocoaError(.fileWriteNoPermission) }
        for file in [path, aside] {
            do { try FileManager.default.removeItem(at: file) } catch CocoaError.fileNoSuchFile {}
        }
    }

    private var aside: URL { path.appendingPathExtension("damaged") }

    private func putAside() -> Bool {
        try? FileManager.default.removeItem(at: aside)
        do {
            try FileManager.default.moveItem(at: path, to: aside)
            return true
        } catch {
            return false
        }
    }
}
