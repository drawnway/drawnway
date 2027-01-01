import DrawnwayCore
import Foundation

public struct KeptRoute: Codable, Identifiable, Hashable, Sendable {
    public let id: UUID
    public var name: String
    public let keptAt: Date
    public let lengthM: Double
    public let turns: Int
    /// Calculated to a place searched for, not brought. Absent in lists written before there was a search.
    public var searched: Bool?
}

enum ShelfError: Error {
    case nameTaken
}

/// The routes kept on the phone: each file exactly as it was brought, and a list of what they are.
actor RouteShelf {
    /// What the core reads at most, checked before a file is brought into memory.
    static let mostBytes = 16 * 1024 * 1024

    private let folder: URL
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
    /// A search for a place replaces the one before to the same place: the list holds the last of them.
    func keep(_ bytes: Data, name: String, info: RouteInfo, searched: Bool = false) throws -> KeptRoute {
        var routes = try routes()
        if let same = routes.first(where: { (try? Data(contentsOf: path($0.id))) == bytes }) { return same }
        let older = searched ? routes.filter { $0.searched == true && $0.name == name } : []
        routes.removeAll { older.contains($0) }
        let route = KeptRoute(
            id: UUID(),
            name: Self.free(name, among: routes.map(\.name)),
            keptAt: Date(),
            lengthM: info.lengthM,
            turns: Int(info.turns),
            searched: searched ? true : nil
        )
        try makeFolder()
        try bytes.write(to: path(route.id), options: .atomic)
        routes.insert(route, at: 0)
        try write(routes)
        for one in older { try? FileManager.default.removeItem(at: path(one.id)) }
        return route
    }

    func rename(_ id: UUID, to name: String) throws {
        var routes = try routes()
        let taken = routes.contains { $0.id != id && $0.name.localizedCaseInsensitiveCompare(name) == .orderedSame }
        if taken { throw ShelfError.nameTaken }
        guard let at = routes.firstIndex(where: { $0.id == id }) else { return }
        routes[at].name = name
        try write(routes)
    }

    /// The list goes first: a file with no route is waste, a route with no file is an error.
    func delete(_ id: UUID) throws {
        try write(routes().filter { $0.id != id })
        try FileManager.default.removeItem(at: path(id))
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

    /// The routes show where somebody lives, so they stay out of the backup of the phone.
    private func makeFolder() throws {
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
