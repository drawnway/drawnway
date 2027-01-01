import DrawnwayCore
import Foundation
import Observation
import os

/// A part of the map kept on the phone, as it is written beside it in the store of the map library.
struct MapPart: Codable, Equatable, Sendable {
    /// The route it was made for.
    struct Along: Codable, Equatable, Sendable {
        let route: UUID
        /// Whether the parts reach the end of the route.
        let whole: Bool
    }

    var name: String
    let south: Double
    let west: Double
    let north: Double
    let east: Double
    /// The addresses the style read when it was made. A part of others no longer serves the map.
    let source: String
    var along: Along?
    /// Not before every piece of it is here.
    var done = false
    /// What it took to download.
    var bytes: UInt64 = 0

    init(name: String, area: MapArea, source: String, along: Along? = nil) {
        self.name = String(name.prefix(80))
        (south, west, north, east) = (area.south, area.west, area.north, area.east)
        self.source = source
        self.along = along
    }

    var area: MapArea { MapArea(south: south, west: west, north: north, east: east) }
}

/// How far the making of a part got.
public struct MapProgress: Equatable, Sendable {
    public let done: UInt64
    public let expected: UInt64
    public let tiles: UInt64
    public let bytes: UInt64

    public init(done: UInt64, expected: UInt64, tiles: UInt64, bytes: UInt64) {
        (self.done, self.expected, self.tiles, self.bytes) = (done, expected, tiles, bytes)
    }
}

/// Where the map library keeps parts of the map. The note is the app's own, and comes back as it was given.
@MainActor
public protocol MapStore: AnyObject {
    /// The addresses the style of the map reads from.
    var source: String { get }
    func parts() async throws -> [(id: Int, note: Data)]
    /// Makes a part and tells how far it got. Ends when all of it is here, and stops when cancelled. What
    /// was begun stays, for the caller to remove.
    func make(_ area: MapArea, note: Data, progress: @escaping @MainActor (Int, MapProgress) -> Void) async throws
    func write(_ note: Data, on id: Int) async throws
    func remove(_ id: Int) async throws
}

/// Parts of the map on the phone, so that a route has its streets with no network. Each download is at
/// the tap of the driver, alone, and within what the free map server allows.
@MainActor
@Observable
public final class OfflineMaps {
    struct Kept: Identifiable, Equatable {
        let id: Int
        let part: MapPart
    }

    enum Trouble: Error, Equatable {
        case wait, tooLarge, failed

        var text: String {
            switch self {
            case .wait: L("error_map_wait")
            case .tooLarge: L("error_map_too_large")
            case .failed: L("error_map_download")
            }
        }
    }

    /// The terms of the map server, for one download.
    static let mostTiles: UInt64 = 3_000
    static let mostBytes: UInt64 = 50 << 20
    /// The library says what it brought after the fact. So it is stopped this far before the limit.
    static let onTheirWay: UInt64 = 10 << 20
    /// A part of a route is far smaller: in a dense city the bytes run out first.
    nonisolated static let partTiles: UInt64 = 100
    static let pause: TimeInterval = 30
    nonisolated private static let steps = 9
    nonisolated private static let margin = 500.0
    nonisolated private static let zooms: (least: UInt8, most: UInt8) = (0, 14)

    /// What is known of the list of what is here.
    enum Listing { case unread, read, failed }

    private(set) var kept: [Kept] = []
    private(set) var listing = Listing.unread
    /// From 0 to 1 while there is a download.
    private(set) var share: Double?
    /// The route it is for.
    private(set) var route: UUID?
    /// The part of the map on the screen.
    @ObservationIgnored public var visible: MapArea?

    @ObservationIgnored private let store: any MapStore
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let clock: () -> Date
    /// A download that brought nothing for this long is given up.
    @ObservationIgnored private let patience: Duration
    @ObservationIgnored private var work: Task<Bool, any Error>?
    @ObservationIgnored private var watch: Task<Void, Never>?
    @ObservationIgnored private var making: Int?
    /// Parts too heavy for one download. The next tap goes on to the one after.
    @ObservationIgnored private var heavy: [MapArea] = []

    public init(
        store: any MapStore, defaults: UserDefaults = .standard, clock: @escaping () -> Date = { Date() },
        patience: Duration = .seconds(45)
    ) {
        self.store = store
        self.defaults = defaults
        self.clock = clock
        self.patience = patience
    }

    private static let lastKey = "lastMapDownload"

    private var mayDownload: Bool {
        guard work == nil else { return false }
        guard let last = defaults.object(forKey: Self.lastKey) as? Date else { return true }
        // A time ahead means that the clock was set back.
        return !(0..<Self.pause).contains(clock().timeIntervalSince(last))
    }

    // MARK: What is here

    /// Reads the list again, and removes what a closed app left half made.
    func load() async {
        let found: [(id: Int, note: Data)]
        do { found = try await store.parts() } catch {
            Logger(subsystem: "app.drawnway", category: "maps").error("the list of kept maps: \(error)")
            listing = .failed
            return
        }
        var whole: [Kept] = []
        for (id, note) in found {
            guard let part = try? JSONDecoder().decode(MapPart.self, from: note), part.done else {
                if id != making, work == nil { try? await store.remove(id) }
                continue
            }
            whole.append(Kept(id: id, part: part))
        }
        kept = whole
        listing = .read
    }

    /// With no list, what is here would be downloaded again.
    private func known() async throws(Trouble) {
        if listing != .read { await load() }
        guard listing == .read else { throw .failed }
    }

    func isCurrent(_ one: Kept) -> Bool { one.part.source == store.source }

    private func areas(of route: UUID) -> [MapArea] {
        kept.filter { $0.part.along?.route == route && isCurrent($0) }.map(\.part.area)
    }

    /// How much of the line has its map here, in meters.
    func covered(_ line: [Point], of route: UUID) -> Double { coveredMeters(line: line, areas: areas(of: route)) }

    // MARK: Downloads

    /// The part of the map on the screen.
    func keepVisible(name: String) async throws(Trouble) {
        try await known()
        guard mayDownload else { throw .wait }
        guard let visible else { throw .failed }
        let part = MapPart(name: name, area: visible, source: store.source)
        _ = try await bring(for: nil) { [self] in try await make([part]) }
    }

    /// What is missing of the map along a route. Returns whether all of it is here now.
    func keep(_ line: [Point], name: String, of id: UUID) async throws(Trouble) -> Bool {
        try await known()
        guard mayDownload else { throw .wait }
        let source = store.source
        let here = areas(of: id)
        let heavy = heavy
        return try await bring(for: id) { [self] in
            // A long route takes a while to cut.
            let (parts, whole) = await Task.detached {
                let cut = routeAreas(
                    line: line, marginM: Self.margin, minZoom: Self.zooms.least, maxZoom: Self.zooms.most,
                    maxTiles: Self.partTiles)
                let missing = cut.areas.filter { !here.contains($0) && !heavy.contains($0) }
                return (
                    missing.map { area in
                        MapPart(name: name, area: area, source: source, along: .init(route: id, whole: cut.complete))
                    }, cut.complete && missing.count + here.count(where: cut.areas.contains) == cut.areas.count
                )
            }.value
            try Task.checkCancellation()
            guard !parts.isEmpty else {
                if here.isEmpty { throw heavy.isEmpty ? Trouble.failed : .tooLarge }
                return whole
            }
            return try await make(parts) && whole
        }
    }

    /// Carries out the one download there may be. Returns whether all of it was made: the parts made before
    /// the allowance ran out stay.
    private func bring(
        for id: UUID?, _ job: @escaping @MainActor () async throws -> Bool
    ) async throws(Trouble) -> Bool {
        route = id
        share = 0
        let work = Task { try await job() }
        self.work = work
        let result = await work.result
        self.work = nil
        over()
        await load()
        switch result {
        case .success(let all): return all
        case .failure(let trouble as Trouble): throw trouble
        // Called off by the driver: there is nothing to tell.
        case .failure(is CancellationError): return false
        case .failure: throw .failed
        }
    }

    private func over() {
        share = nil
        route = nil
    }

    /// Makes the parts one after the other, under one allowance.
    private func make(_ parts: [MapPart]) async throws -> Bool {
        // At the start too: an app closed under a download has no later moment to note.
        defaults.set(clock(), forKey: Self.lastKey)
        defer { defaults.set(clock(), forKey: Self.lastKey) }
        var spent: UInt64 = 0
        var tiles: UInt64 = 0
        for (index, part) in parts.enumerated() {
            // The library takes no box across the 180th meridian.
            let more = areaTiles(area: part.area, minZoom: Self.zooms.least, maxZoom: Self.zooms.most)
            guard part.west <= part.east, more <= Self.mostTiles else { throw Trouble.tooLarge }
            tiles += more
            guard spent < Self.mostBytes - Self.onTheirWay, tiles <= Self.mostTiles else { return false }
            let before = spent
            do {
                spent += try await make(part, index, of: parts.count, left: Self.mostBytes - Self.onTheirWay - before)
            } catch Trouble.tooLarge {
                // What came before is good news.
                if index > 0 { return false }
                if part.along != nil { heavy.append(part.area) }
                throw Trouble.tooLarge
            }
        }
        return true
    }

    /// One part. Returns the bytes it took. Half a part is not kept.
    private func make(_ part: MapPart, _ index: Int, of count: Int, left: UInt64) async throws -> UInt64 {
        var last = MapProgress(done: 0, expected: 0, tiles: 0, bytes: 0)
        var ended: Trouble?
        let one = Task {
            try await store.make(part.area, note: JSONEncoder().encode(part)) { [self] id, progress in
                making = id
                if progress.done > last.done { waitNoLonger() }
                last = progress
                if progress.bytes > left || progress.tiles > Self.mostTiles {
                    ended = .tooLarge
                    stop()
                }
                let here = progress.expected > 0 ? min(Double(progress.done) / Double(progress.expected), 1) : 0
                share = (Double(index) + here) / Double(count)
            }
        }
        stopping = { one.cancel() }
        giveUp = { ended = .failed }
        waitNoLonger()
        defer {
            watch?.cancel()
            stopping = {}
            making = nil
        }
        do {
            try await withTaskCancellationHandler {
                try await one.value
            } onCancel: {
                one.cancel()
            }
            guard ended == nil, let id = making else { throw ended ?? .failed }
            var whole = part
            whole.done = true
            whole.bytes = last.bytes
            try await store.write(JSONEncoder().encode(whole), on: id)
            return last.bytes
        } catch {
            if let id = making { try? await store.remove(id) }
            throw ended ?? error
        }
    }

    @ObservationIgnored private var stopping: () -> Void = {}
    @ObservationIgnored private var giveUp: () -> Void = {}

    private func stop() { stopping() }

    /// The library tries again for as long as it is let, under a bar that does not move.
    private func waitNoLonger() {
        watch?.cancel()
        watch = Task { [weak self, patience] in
            // In short steps: the time the app was put to sleep counts for no more than one of them.
            for _ in 0..<Self.steps {
                do { try await Task.sleep(for: patience / Self.steps) } catch { return }
            }
            self?.giveUp()
            self?.stop()
        }
    }

    /// Stops the download. The parts made before the one under way stay.
    func cancel() async {
        work?.cancel()
        _ = await work?.result
    }

    /// Makes parts of an older map anew. An old one serves until the new one of its area is here, so the
    /// next tap goes on from where the allowance ran out.
    func again(_ old: [Kept]) async throws(Trouble) {
        try await known()
        guard mayDownload else { throw .wait }
        let outdated = old.filter { !isCurrent($0) }
        let waiting = outdated.filter { !isRenewed($0) }
        let parts = waiting.filter { !heavy.contains($0.part.area) }.map {
            MapPart(name: $0.part.name, area: $0.part.area, source: store.source, along: $0.part.along)
        }
        guard !parts.isEmpty || waiting.isEmpty else { throw .tooLarge }
        var trouble: Trouble?
        if !parts.isEmpty {
            do {
                _ = try await bring(for: old.first?.part.along?.route) { [self] in try await make(parts) }
            } catch { trouble = error }
        }
        try await remove(outdated.filter(isRenewed).map(\.id))
        if let trouble { throw trouble }
    }

    /// Whether the same area is here from the map of today.
    private func isRenewed(_ old: Kept) -> Bool {
        kept.contains {
            isCurrent($0) && $0.part.area == old.part.area && $0.part.along?.route == old.part.along?.route
        }
    }

    // MARK: Letting go

    func remove(_ ids: [Int]) async throws(Trouble) {
        do {
            for id in ids { try await store.remove(id) }
        } catch {
            await load()
            throw .failed
        }
        await load()
    }

    /// Another route to the same place takes over: what of the map is along it serves it too.
    func handOver(from gone: Set<UUID>, to id: UUID) async {
        if let route, gone.contains(route) { await cancel() }
        await load()
        for one in kept {
            guard let along = one.part.along, gone.contains(along.route) else { continue }
            var part = one.part
            part.along = .init(route: id, whole: along.whole)
            // One that cannot be written stays in the list of maps, where it can be deleted.
            guard let note = try? JSONEncoder().encode(part) else { continue }
            try? await store.write(note, on: one.id)
        }
        await load()
    }

    /// The route is gone, and so is the map that was for it.
    func forget(_ id: UUID) async {
        if route == id { await cancel() }
        // The list may not have been read yet, or not since the last part was made.
        await load()
        try? await remove(kept.filter { $0.part.along?.route == id }.map(\.id))
    }
}
