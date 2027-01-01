import Foundation

/// The folder a route is in, and which stage of a journey it is there. A folder exists while a route is in it.
struct InFolder: Codable, Hashable, Sendable {
    var name: String
    var stage: Int?
}

/// One line of the list on the screen.
enum ListRow: Identifiable, Equatable {
    case folder(name: String, routes: [KeptRoute], open: Bool)
    case route(KeptRoute)

    var id: String {
        switch self {
        case .folder(let name, _, _): "folder \(name)"
        case .route(let kept): kept.id.uuidString
        }
    }
}

/// What is done with the folders. Each gives the list as it becomes, and leaves the files alone.
extension [KeptRoute] {
    private static var longestName: Int { 80 }

    static func cleanName(_ name: String) -> String? {
        let words = name.split(whereSeparator: { $0.isWhitespace || $0.isNewline }).joined(separator: " ")
        return words.isEmpty ? nil : String(words.prefix(longestName))
    }

    func inFolder(_ name: String) -> [KeptRoute] { filter { $0.folder?.name == name } }

    /// The folder of this name whatever its case, or a new one. Nothing for a name of blanks.
    func folderNamed(_ name: String) -> String? {
        guard let clean = Self.cleanName(name) else { return nil }
        return lazy.compactMap { $0.folder?.name }.first { Self.same($0, clean) } ?? clean
    }

    /// In a journey the route becomes the last stage.
    func put(_ id: UUID, in folder: String?) -> [KeptRoute] {
        let name = folder.flatMap(folderNamed)
        guard let at = firstIndex(where: { $0.id == id }), self[at].folder?.name != name else { return self }
        var routes = self
        routes[at].folder = name.map { to in
            InFolder(name: to, stage: inFolder(to).compactMap { $0.folder?.stage }.max().map { $0 + 1 })
        }
        return routes
    }

    /// A folder that gets the name of another one goes into it.
    func renamed(_ folder: String, to name: String) -> [KeptRoute] {
        guard let clean = Self.cleanName(name) else { return self }
        let isTaken = contains { route in
            route.folder.map { $0.name != folder && Self.same($0.name, clean) } ?? false
        }
        if isTaken { return inFolder(folder).stagesFirst.reduce(self) { $0.put($1.id, in: clean) } }
        return changing(folder) { InFolder(name: clean, stage: $0.stage) }
    }

    /// Makes the routes of a folder the stages of one journey, in the order of `ids`.
    func inStages(_ folder: String, _ ids: [UUID]) -> [KeptRoute] {
        let places = Dictionary(ids.enumerated().map { ($1, $0) }, uniquingKeysWith: { first, _ in first })
        let inside = inFolder(folder).enumerated().sorted { one, other in
            (places[one.element.id] ?? ids.count, one.offset) < (places[other.element.id] ?? ids.count, other.offset)
        }
        let stages = Dictionary(uniqueKeysWithValues: inside.enumerated().map { ($1.element.id, $0 + 1) })
        return map { route in
            guard let stage = stages[route.id] else { return route }
            var route = route
            route.folder = InFolder(name: folder, stage: stage)
            return route
        }
    }

    func withoutStages(_ folder: String) -> [KeptRoute] { changing(folder) { InFolder(name: $0.name) } }

    /// The routes stay in the list, in no folder.
    func withoutFolder(_ folder: String) -> [KeptRoute] { changing(folder) { _ in nil } }

    /// The first and the last stage stay where they would leave.
    func stageMoved(_ id: UUID, by places: Int) -> [KeptRoute] {
        guard let folder = first(where: { $0.id == id })?.folder, folder.stage != nil else { return self }
        var order = inFolder(folder.name).stagesFirst.map(\.id)
        guard let from = order.firstIndex(of: id) else { return self }
        let to = Swift.min(Swift.max(from + places, 0), order.count - 1)
        order.insert(order.remove(at: from), at: to)
        return inStages(folder.name, order)
    }

    /// The stage after a route in its journey. Nothing at its end, or for a route of none.
    func nextStage(after id: UUID) -> KeptRoute? {
        guard let folder = first(where: { $0.id == id })?.folder, let stage = folder.stage else { return nil }
        return inFolder(folder.name).stagesFirst.first { ($0.folder?.stage ?? 0) > stage }
    }

    /// Those with no stage keep their order, after the others.
    var stagesFirst: [KeptRoute] {
        enumerated().sorted { one, other in
            (one.element.folder?.stage ?? .max, one.offset) < (other.element.folder?.stage ?? .max, other.offset)
        }.map(\.element)
    }

    var folders: [String] {
        Set(compactMap { $0.folder?.name }).sorted { $0.localizedStandardCompare($1) == .orderedAscending }
    }

    /// The folders by name, those in `open` followed by their routes, then the routes in none.
    func rows(open: Set<String>) -> [ListRow] {
        let inside = Dictionary(grouping: filter { $0.folder != nil }) { $0.folder?.name ?? "" }
        let shown = folders.flatMap { name -> [ListRow] in
            let routes = (inside[name] ?? []).stagesFirst
            let isOpen = open.contains(name)
            return [.folder(name: name, routes: routes, open: isOpen)] + (isOpen ? routes.map(ListRow.route) : [])
        }
        return shown + filter { $0.folder == nil }.map(ListRow.route)
    }

    private static func same(_ one: String, _ other: String) -> Bool {
        one.caseInsensitiveCompare(other) == .orderedSame
    }

    private func changing(_ folder: String, _ change: (InFolder) -> InFolder?) -> [KeptRoute] {
        map { route in
            guard let now = route.folder, now.name == folder else { return route }
            var route = route
            route.folder = change(now)
            return route
        }
    }
}

extension DriveModel {
    /// Changes what folders the routes are in. The list on the screen stays when it cannot be written.
    func arrange(_ change: @escaping @Sendable ([KeptRoute]) -> [KeptRoute]) async {
        do {
            try await shelf.arrange(change)
        } catch {
            problem = L("error_library")
        }
        await refresh()
    }

    /// The stage to offer at the arrival. A route driven from its end to its start goes the other way.
    var nextStage: KeptRoute? {
        guard let route, !route.reversed, let kept = route.kept else { return nil }
        return routes.nextStage(after: kept.id)
    }
}
