import CoreLocation
import DrawnwayCore
import Foundation

public struct KeptRoute: Codable, Identifiable, Hashable, Sendable {
    public let id: UUID
    public var name: String
    public let keptAt: Date
    public let lengthM: Double
    public let turns: Int
    /// The place it was calculated to. Nothing for a route that was brought, or that the driver named.
    var searched: Searched?
    /// The place the driver walks to, when that is a car park near it.
    var parksFor: Searched?
    var folder: InFolder?
}

/// A place searched for: its name as it was found, and where it is.
struct Searched: Codable, Hashable, Sendable {
    let name: String
    let lat: Double
    let lng: Double

    /// Two places of one name in two cities are not the same.
    func isSame(as other: Searched) -> Bool {
        name == other.name
            && CLLocation(latitude: lat, longitude: lng)
                .distance(from: CLLocation(latitude: other.lat, longitude: other.lng)) < Self.sameWithinM
    }

    private static let sameWithinM = 1000.0

    var point: Point { Point(lat: lat, lng: lng) }
}

extension Searched {
    init(_ place: FoundPlace) { self.init(name: place.name, lat: place.point.lat, lng: place.point.lng) }
}

enum ShelfError: Error {
    case nameTaken, gone
}

/// The routes kept on the phone: each file exactly as it was brought, and a list of what they are.
actor RouteShelf {
    /// What the core reads at most, checked before a file is brought into memory.
    static let mostBytes = 16 * 1024 * 1024

    nonisolated let folder: URL
    private var list: URL { folder.appending(path: "routes.json") }

    init(folder: URL) {
        self.folder = folder
    }

    func routes() throws -> [KeptRoute] {
        guard FileManager.default.fileExists(atPath: list.path) else { return [] }
        return try JSONDecoder().decode([KeptRoute].self, from: Data(contentsOf: list))
    }

    func file(of id: UUID) throws -> Data { try Data(contentsOf: path(id)) }

    /// Keeps a file the core has read. The same file brought again is the route already kept.
    func keep(_ bytes: Data, name: String, info: RouteInfo) throws -> KeptRoute {
        try keep(bytes, name: name, info: info, searched: nil, sparing: nil)
    }

    /// The same, and whether it is new here.
    func bring(_ bytes: Data, name: String, info: RouteInfo) throws -> (KeptRoute, isNew: Bool) {
        let before = try routes().count
        let kept = try keep(bytes, name: name, info: info)
        return (kept, try routes().count > before)
    }

    /// Changes the folders of the routes, in the list as it is by then.
    func arrange(_ change: @Sendable ([KeptRoute]) -> [KeptRoute]) throws {
        let before = try routes()
        let after = change(before)
        if after != before { try write(after) }
    }

    /// Keeps a route calculated to a place, instead of the one before to the same place.
    /// `place` is the one it was searched for, when the route takes over from a kept one.
    /// `sparing` is never let go: a trip may still have to go on with it.
    func keepSearched(
        _ bytes: Data, name: String, info: RouteInfo, place: Searched? = nil, parksFor: Searched? = nil,
        sparing: UUID?
    ) throws -> KeptRoute {
        let searched = place ?? info.geometry.last.map { Searched(name: name, lat: $0.lat, lng: $0.lng) }
        return try keep(bytes, name: name, info: info, searched: searched, parksFor: parksFor, sparing: sparing)
    }

    private func keep(
        _ bytes: Data, name: String, info: RouteInfo, searched: Searched?, parksFor: Searched? = nil, sparing: UUID?
    ) throws -> KeptRoute {
        var routes = try routes()
        // Two places can share a car park, and the way to it is then the same.
        let same = routes.first { one in
            (searched == nil || one.parksFor == parksFor) && holds(one.id, bytes)
        }
        if let same { return same }
        let older = routes.filter { one in
            guard let searched, let before = one.searched else { return false }
            return one.id != sparing && before.isSame(as: searched) && one.parksFor == parksFor
        }
        routes.removeAll { older.contains($0) }
        let route = KeptRoute(
            id: UUID(),
            name: Self.free(name, among: routes.map(\.name)),
            keptAt: Date(),
            lengthM: info.lengthM,
            turns: Int(info.turns),
            searched: searched,
            parksFor: parksFor,
            folder: older.first?.folder
        )
        try Self.make(folder)
        try bytes.write(to: path(route.id), options: .atomic)
        routes.insert(route, at: 0)
        try write(routes)
        for one in older {
            try? FileManager.default.removeItem(at: path(one.id))
            forgetBeside(of: one.id)
        }
        return route
    }

    /// The size tells most files apart, and reading every one for each that comes in would take long.
    private func holds(_ id: UUID, _ bytes: Data) -> Bool {
        let size = try? path(id).resourceValues(forKeys: [.fileSizeKey]).fileSize
        return size == bytes.count && (try? Data(contentsOf: path(id))) == bytes
    }

    /// Puts a changed file in the place of a kept one. What was found along the line of before goes.
    func replace(_ id: UUID, with bytes: Data, name: String, info: RouteInfo) throws -> KeptRoute {
        var routes = try routes()
        guard let at = routes.firstIndex(where: { $0.id == id }) else { throw ShelfError.gone }
        // Whatever fails for want of room fails before the route of before is touched.
        let fresh = folder.appending(path: "\(id.uuidString).new")
        defer { try? FileManager.default.removeItem(at: fresh) }
        try bytes.write(to: fresh)
        let before = routes
        routes[at] = KeptRoute(
            id: id, name: Self.free(name, among: routes.filter { $0.id != id }.map(\.name)), keptAt: routes[at].keptAt,
            lengthM: info.lengthM, turns: Int(info.turns), folder: routes[at].folder)
        try write(routes)
        do {
            _ = try FileManager.default.replaceItemAt(path(id), withItemAt: fresh)
        } catch {
            try? write(before)
            throw error
        }
        forgetBeside(of: id)
        return routes[at]
    }

    // MARK: The drawing under way

    private var draftPath: URL { folder.appending(path: "drawing.json") }

    func keepDraft(_ draft: Draft) throws {
        try Self.make(folder)
        try JSONEncoder().encode(draft).write(to: draftPath, options: .atomic)
    }

    func draft() -> Draft? {
        (try? Data(contentsOf: draftPath)).flatMap { try? JSONDecoder().decode(Draft.self, from: $0) }
    }

    func forgetDraft() { try? FileManager.default.removeItem(at: draftPath) }

    func rename(_ id: UUID, to name: String) throws {
        var routes = try routes()
        let taken = routes.contains { $0.id != id && $0.name.localizedCaseInsensitiveCompare(name) == .orderedSame }
        if taken { throw ShelfError.nameTaken }
        guard let at = routes.firstIndex(where: { $0.id == id }) else { return }
        routes[at].name = name
        routes[at].searched = nil
        routes[at].parksFor = nil
        try write(routes)
    }

    /// The list goes first: a file with no route is waste, a route with no file is an error.
    func delete(_ id: UUID) throws {
        try write(routes().filter { $0.id != id })
        try FileManager.default.removeItem(at: path(id))
        forgetBeside(of: id)
    }

    /// What is known of the roads under a route. Driven backwards it has its limits the other way round.
    /// So has the line with the ways around in it.
    func limits(of id: UUID, reversed: Bool, corrected: Bool = false) -> Data? {
        try? Data(contentsOf: limitsPath(id, reversed, corrected))
    }

    /// Losing them costs only another question to the service.
    func keep(limits: Data, under line: Data, of id: UUID, reversed: Bool, corrected: Bool = false) {
        guard isStill(line, id, reversed, corrected) else { return }
        try? limits.write(to: limitsPath(id, reversed, corrected), options: .atomic)
    }

    /// The route may have been deleted or changed while the service answered about its `line`.
    private func isStill(_ line: Data, _ id: UUID, _ reversed: Bool, _ corrected: Bool) -> Bool {
        line == (corrected ? beside(id, reversed: reversed).corrected?.gpx : try? file(of: id))
    }

    /// The banned turns along a route, as the core wrote them.
    func rules(of id: UUID, reversed: Bool, corrected: Bool) -> String? {
        try? String(contentsOf: rulesPath(id, reversed, corrected), encoding: .utf8)
    }

    /// Losing them costs only another question to the service.
    func keep(rules: String, under line: Data, of id: UUID, reversed: Bool, corrected: Bool) {
        guard isStill(line, id, reversed, corrected) else { return }
        try? Data(rules.utf8).write(to: rulesPath(id, reversed, corrected), options: .atomic)
    }

    /// What was made of a route driven one way. Nothing for what cannot be read: the driver is asked again.
    func beside(_ id: UUID, reversed: Bool) -> Beside {
        guard let kept = try? Data(contentsOf: besidePath(id, reversed)) else { return Beside() }
        return (try? JSONDecoder().decode(Beside.self, from: kept)) ?? Beside()
    }

    /// Returns whether it was written.
    @discardableResult
    func keep(beside: Beside, of id: UUID, reversed: Bool) -> Bool {
        // The route may have been deleted meanwhile.
        guard FileManager.default.fileExists(atPath: path(id).path) else { return false }
        // The roads of another corrected line are not those of this one.
        if self.beside(id, reversed: reversed).corrected?.gpx != beside.corrected?.gpx {
            try? FileManager.default.removeItem(at: limitsPath(id, reversed, true))
            try? FileManager.default.removeItem(at: rulesPath(id, reversed, true))
        }
        do {
            try JSONEncoder().encode(beside).write(to: besidePath(id, reversed), options: .atomic)
            return true
        } catch {
            return false
        }
    }

    private func forgetBeside(of id: UUID) {
        for reversed in [false, true] {
            for path in [
                limitsPath(id, reversed, false), limitsPath(id, reversed, true), besidePath(id, reversed),
                rulesPath(id, reversed, false), rulesPath(id, reversed, true),
            ] {
                try? FileManager.default.removeItem(at: path)
            }
        }
    }

    private func limitsPath(_ id: UUID, _ reversed: Bool, _ corrected: Bool) -> URL {
        folder.appending(path: "\(id.uuidString)\(reversed ? "-back" : "")\(corrected ? "-fixed" : "").limits")
    }

    private func rulesPath(_ id: UUID, _ reversed: Bool, _ corrected: Bool) -> URL {
        folder.appending(path: "\(id.uuidString)\(reversed ? "-back" : "")\(corrected ? "-fixed" : "").rules")
    }

    private func besidePath(_ id: UUID, _ reversed: Bool) -> URL {
        folder.appending(path: "\(id.uuidString)\(reversed ? "-back" : "").beside")
    }

    /// A name of its own: "Work", then "Work (2)".
    static func free(_ name: String, among taken: [String]) -> String {
        let used = Set(taken.map { $0.lowercased() })
        guard used.contains(name.lowercased()) else { return name }
        var number = 2
        while used.contains("\(name) (\(number))".lowercased()) { number += 1 }
        return "\(name) (\(number))"
    }

    private func path(_ id: UUID) -> URL { folder.appending(path: "\(id.uuidString).route") }

    /// What is kept shows where somebody lives, so it stays out of the backup of the phone.
    static func make(_ folder: URL) throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        var kept = URLResourceValues()
        kept.isExcludedFromBackup = true
        var folder = folder
        try folder.setResourceValues(kept)
    }

    private func write(_ routes: [KeptRoute]) throws {
        try JSONEncoder().encode(routes).write(to: list, options: .atomic)
    }
}
