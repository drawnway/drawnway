import DrawnwayCore
import Foundation

/// The cameras, bumps and crossings beside a route, in the files this project publishes. The file
/// of a square of the map is asked for, never the route.
actor Roadside {
    private enum Source: String {
        case marks = "https://drawnway.github.io/roadside-data/v1/7/"
        case closed = "https://drawnway.github.io/roadside-data/v1/closed/"

        var ending: String { self == .marks ? "csv" : "json" }
    }

    /// How long a file is used before it is asked for again.
    private static let freshSeconds: TimeInterval = 7 * 24 * 60 * 60
    private static let mostBytes = 8 * 1024 * 1024

    private let folder: URL
    private let source: Source
    private let fetch: @Sendable (URL) async throws -> Data?

    init(folder: URL, fetch: @escaping @Sendable (URL) async throws -> Data? = Roadside.download) {
        self.init(folder: folder, source: .marks, fetch: fetch)
    }

    private init(folder: URL, source: Source, fetch: @escaping @Sendable (URL) async throws -> Data?) {
        self.folder = folder
        self.source = source
        self.fetch = fetch
    }

    /// The roads that close to cars at some hours, had in the same way.
    nonisolated var closedRoads: Roadside {
        Roadside(folder: folder.appending(path: "closed"), source: .closed, fetch: fetch)
    }

    /// The places that flood, had from the same publisher.
    nonisolated var floods: FloodFiles { FloodFiles(folder: folder.appending(path: "floods"), fetch: fetch) }

    /// The files that could be had, from the phone or from the network, and whether that is all.
    func files(_ tiles: [RoadTile]) async -> (files: [Data], complete: Bool) {
        var files: [Data] = []
        var complete = true
        for tile in tiles {
            if let file = await file(tile) { files.append(file) } else { complete = false }
        }
        return (files, complete)
    }

    /// The files on the phone, of any age, and whether that is all. Nothing is asked for.
    func kept(_ tiles: [RoadTile]) -> (files: [Data], complete: Bool) {
        let files = tiles.compactMap { try? Data(contentsOf: path($0)) }
        return (files, files.count == tiles.count)
    }

    /// Lets go of files the core could not read, for them to be asked for again.
    func forget(_ tiles: [RoadTile]) {
        for tile in tiles { try? FileManager.default.removeItem(at: path(tile)) }
    }

    private func path(_ tile: RoadTile) -> URL { folder.appending(path: "\(tile.x)-\(tile.y).\(source.ending)") }

    private func file(_ tile: RoadTile) async -> Data? {
        let kept = path(tile)
        let old = try? Data(contentsOf: kept)
        if let old, isFresh(kept) { return old }
        // With no connection an old file is better than none.
        guard let url = URL(string: "\(source.rawValue)\(tile.x)/\(tile.y).\(source.ending)"),
            let new = try? await fetch(url), new.count <= Self.mostBytes
        else { return old }
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try? new.write(to: kept, options: .atomic)
        return new
    }

    private func isFresh(_ file: URL) -> Bool {
        let written = try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
        guard let written else { return false }
        return abs(written.timeIntervalSinceNow) < Self.freshSeconds
    }

    /// Empty for a square with nothing in it, which has no file there.
    private static func download(_ url: URL) async throws -> Data? {
        #if DEBUG
            // What floods in a screen test, as with the answers of the other services.
            if let folder = ProcessInfo.processInfo.environment["DW_ANSWERS"], url.path().contains("/flood/") {
                if url.lastPathComponent == "tiles.txt" { return Data("city/64/44\n".utf8) }
                return try Data(contentsOf: URL(filePath: folder).appending(path: "flood.json"))
            }
        #endif
        let (body, answer) = try await URLSession.shared.data(from: url)
        return switch (answer as? HTTPURLResponse)?.statusCode {
        case 200: body
        case 404: Data()
        default: nil
        }
    }
}
