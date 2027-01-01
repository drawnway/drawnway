import DrawnwayCore
import DrawnwayKit
import Foundation
import MapLibre

/// The parts of the map the map library keeps, and the downloading of one.
final class MapLibrary: NSObject, MapStore {
    private struct Making {
        let id: Int
        let pack: MLNOfflinePack
        let progress: (Int, MapProgress) -> Void
        let end: CheckedContinuation<Void, any Error>
    }

    /// The day look. The night one reads the same tiles and letters, and its colors are in the app.
    private let style: Data
    let source: String
    private let storage = MLNOfflineStorage.shared
    private var packs: [Int: MLNOfflinePack] = [:]
    private var next = 1
    private var making: Making?

    /// The library reads a style for a download from the web alone. It finds this one in its store, where it is
    /// put first, so nothing is asked of the address.
    private static let address = "https://drawnway.github.io/style/day.json"
    private static let tenYears: TimeInterval = 10 * 365 * 24 * 3600
    private static let zooms = (least: 0.0, most: 14.0)

    /// What a style reads from the web.
    private struct Sources: Decodable {
        struct Source: Decodable { let url: String? }
        let glyphs: String?
        let sources: [String: Source]
    }

    override init() {
        // Without its own style there is no map at all, which shows at the first look at the app.
        style = SharedFiles.style(night: false).flatMap { try? Data(contentsOf: $0) } ?? Data()
        let read = try? JSONDecoder().decode(Sources.self, from: style)
        source = ([read?.glyphs] + (read?.sources.values.map(\.url) ?? [])).compactMap(\.self).sorted()
            .joined(separator: " ")
        super.init()
        NotificationCenter.default.addObserver(
            self, selector: #selector(progressed), name: .MLNOfflinePackProgressChanged, object: nil)
    }

    func parts() async throws -> [(id: Int, note: Data)] {
        // The library reads its list after it starts, and has none until then.
        for _ in 0..<100 where storage.packs == nil { try await Task.sleep(for: .milliseconds(100)) }
        guard let found = storage.packs else { throw CocoaError(.fileReadUnknown) }
        return found.map { (number($0), $0.context) }
    }

    /// The number a part is known by while the app runs.
    private func number(_ pack: MLNOfflinePack) -> Int {
        if let known = packs.first(where: { $0.value === pack }) { return known.key }
        defer { next += 1 }
        packs[next] = pack
        return next
    }

    func make(
        _ area: MapArea, note: Data, progress: @escaping @MainActor (Int, MapProgress) -> Void
    ) async throws {
        guard let address = URL(string: Self.address), making == nil else { throw CocoaError(.featureUnsupported) }
        // Before the part is made: the store takes both in the order they are given.
        storage.preload(
            style, for: address, modifiedOn: nil, expiresOn: Date(timeIntervalSinceNow: Self.tenYears), eTag: nil,
            mustRevalidate: false)
        let bounds = MLNCoordinateBounds(
            sw: CLLocationCoordinate2D(latitude: area.south, longitude: area.west),
            ne: CLLocationCoordinate2D(latitude: area.north, longitude: area.east))
        let region = MLNTilePyramidOfflineRegion(
            styleURL: address, bounds: bounds, fromZoomLevel: Self.zooms.least, toZoomLevel: Self.zooms.most)
        let before = Set((storage.packs ?? []).map(ObjectIdentifier.init))
        try await withCheckedThrowingContinuation { (added: CheckedContinuation<Void, any Error>) in
            storage.addPack(for: region, withContext: note) { @Sendable _, error in
                if let error { added.resume(throwing: error) } else { added.resume() }
            }
        }
        // It is in the list before the library says so.
        guard let pack = storage.packs?.last(where: { !before.contains(ObjectIdentifier($0)) && $0.context == note })
        else { throw CocoaError(.fileWriteUnknown) }
        let id = number(pack)
        progress(id, MapProgress(done: 0, expected: 0, tiles: 0, bytes: 0))

        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (end: CheckedContinuation<Void, any Error>) in
                guard !Task.isCancelled else { return end.resume(throwing: CancellationError()) }
                making = Making(id: id, pack: pack, progress: progress, end: end)
                pack.resume()
            }
        } onCancel: {
            Task { @MainActor in self.finish(id, CancellationError()) }
        }
    }

    /// Of the library, on the main thread.
    @objc private func progressed(_ told: Notification) {
        guard let making, told.object as? MLNOfflinePack === making.pack else { return }
        let now = making.pack.progress
        making.progress(
            making.id,
            MapProgress(
                done: now.countOfResourcesCompleted, expected: now.countOfResourcesExpected,
                tiles: now.countOfTilesCompleted, bytes: now.countOfBytesCompleted))
        if making.pack.state == .complete { finish(making.id, nil) }
    }

    private func finish(_ id: Int, _ error: (any Error)?) {
        guard let ended = making, ended.id == id else { return }
        making = nil
        if let error {
            ended.pack.suspend()
            ended.end.resume(throwing: error)
        } else {
            ended.end.resume()
        }
    }

    func write(_ note: Data, on id: Int) async throws {
        guard let pack = packs[id] else { throw CocoaError(.fileNoSuchFile) }
        try await withCheckedThrowingContinuation { (written: CheckedContinuation<Void, any Error>) in
            pack.setContext(note) { @Sendable error in
                if let error { written.resume(throwing: error) } else { written.resume() }
            }
        }
    }

    func remove(_ id: Int) async throws {
        // A pack that was removed stops the app when it is touched again.
        guard let pack = packs.removeValue(forKey: id) else { return }
        try await withCheckedThrowingContinuation { (removed: CheckedContinuation<Void, any Error>) in
            storage.removePack(pack) { @Sendable error in
                if let error { removed.resume(throwing: error) } else { removed.resume() }
            }
        }
    }
}
