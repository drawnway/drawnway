import DrawnwayCore
import Foundation
import Observation
import os

/// A route that is open, drawn on the map and ready to be driven.
public struct OpenRoute: Equatable, Sendable {
    /// Absent when the route could not be kept: it can still be driven.
    public var kept: KeptRoute?
    public let name: String
    public let reversed: Bool
    public let info: RouteInfo
}

/// The app from the outside: what is open, where the trip is, and everything the driver can do.
/// The decisions are the core's. This hands it positions and carries out what it answers.
@MainActor @Observable
public final class DriveModel {
    public private(set) var route: OpenRoute?
    public private(set) var drive: DriveState?
    public private(set) var marks: RoadMarks?
    /// The trip is a simulation of the open route.
    private(set) var simulated = false
    public private(set) var driving = false
    private(set) var loading = false
    private(set) var paused = false
    private(set) var signalLost = false
    private(set) var arrived: TripTotals?
    private(set) var routes: [KeptRoute] = []
    /// A trip the system closed the app on.
    private(set) var unfinished: KeptRoute?
    var problem: String?
    /// Where the phone is can be shown on the map.
    private(set) var locationAllowed = false
    private(set) var hereAsked = 0
    /// The location is refused or only approximate, which only the settings of the phone change.
    var needsSettings = false

    public let settings: Settings

    @ObservationIgnored private let core: Core
    @ObservationIgnored private let shelf: RouteShelf
    @ObservationIgnored private let roadside: Roadside
    @ObservationIgnored private let positions = Positions()
    @ObservationIgnored private let voice = VoiceOut()
    @ObservationIgnored private let now: () -> UInt64
    /// How long a second of a simulation takes.
    @ObservationIgnored private let second: Duration
    @ObservationIgnored private var wake: Task<Void, Never>?
    @ObservationIgnored private var rehearsing: Task<Void, Never>?
    @ObservationIgnored private var marking: Task<Void, Never>?
    /// Which opening of a route is the last one: an older one that ends later changes nothing.
    @ObservationIgnored private var opening = 0

    private static let log = Logger(subsystem: "app.drawnway", category: "drive")
    private static let simulatedMps = 14.0
    /// The server of the road files is asked again this often while one is missing.
    private static let marksAgain: Duration = .seconds(60)
    private static let marksTries = 45

    public convenience init(settings: Settings) throws {
        let support = URL.applicationSupportDirectory.appending(path: "Drawnway")
        let caches = URL.cachesDirectory.appending(path: "roadside")
        try self.init(settings: settings, shelf: RouteShelf(folder: support), roadside: Roadside(folder: caches))
    }

    init(
        settings: Settings,
        shelf: RouteShelf,
        roadside: Roadside,
        language: String = shownLanguage,
        now: @escaping () -> UInt64 = TripClock.nowMs,
        second: Duration = .seconds(1)
    ) throws {
        self.settings = settings
        self.shelf = shelf
        self.roadside = roadside
        self.now = now
        self.second = second
        core = try Core(languageTag: language)
        voice.finished = { [weak self] id, said in
            guard let self else { return }
            take(core.speechFinished(id: id, succeeded: said, nowMs: self.now()))
        }
        settings.changed = { [weak self] in self?.applySettings() }
        applySettings()
    }

    // MARK: Routes

    public func start() async {
        locationAllowed = positions.access == .allowed || positions.access == .approximate
        await refresh()
        if let id = settings.underway { unfinished = routes.first { $0.id == id } }
        if unfinished == nil { settings.underway = nil }
    }

    /// Opens a file the driver picked or another app handed over.
    public func open(file: URL) async {
        guard !driving else { return }
        let ours = file.startAccessingSecurityScopedResource()
        defer { if ours { file.stopAccessingSecurityScopedResource() } }
        do {
            let bytes = try await Self.read(file)
            await open(bytes, name: file.deletingPathExtension().lastPathComponent, kept: nil)
        } catch let error as CoreError {
            problem = error.text
        } catch {
            problem = L("error_bad_file")
        }
    }

    func open(_ kept: KeptRoute, reversed: Bool = false) async {
        do {
            await open(try await shelf.file(of: kept.id), name: kept.name, kept: kept, reversed: reversed)
        } catch {
            problem = L("error_library")
        }
    }

    /// The route on the screen turned around, or back to how it was drawn.
    func turnAround() async {
        guard let route, let kept = route.kept else { return }
        await open(kept, reversed: !route.reversed)
    }

    func openSample() async {
        guard let file = SharedFiles.sample("paris"), let bytes = try? Data(contentsOf: file) else { return }
        await open(bytes, name: L("sample_trip"), kept: nil, keeps: false)
    }

    private func open(
        _ bytes: Data, name: String, kept: KeptRoute?, reversed: Bool = false, keeps: Bool = true
    ) async {
        opening += 1
        let mine = opening
        loading = true
        defer { if mine == opening { loading = false } }
        do {
            let info = try await Self.load(core, bytes, reversed: reversed)
            guard mine == opening, !driving else { return }
            let called = info.name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let title = kept?.name ?? (called.isEmpty ? name : called)
            var entry = kept
            if keeps, entry == nil {
                entry = try? await shelf.keep(bytes, name: title.isEmpty ? L("unnamed_route") : title, info: info)
                if entry == nil { problem = L("error_route_not_kept") }
                await refresh()
            }
            guard mine == opening, !driving else { return }
            arrived = nil
            route = OpenRoute(kept: entry, name: entry?.name ?? title, reversed: reversed, info: info)
            findMarks(info.load)
        } catch let error as CoreError {
            if mine == opening { problem = error.text }
        } catch {
            if mine == opening { problem = L("error_generic") }
        }
    }

    func closeRoute() {
        guard !driving else { return }
        opening += 1
        marking?.cancel()
        route = nil
        marks = nil
        arrived = nil
    }

    /// Whether the name could be used.
    func rename(_ kept: KeptRoute, to name: String) async -> Bool {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return false }
        do {
            try await shelf.rename(kept.id, to: name)
            await refresh()
            return true
        } catch ShelfError.nameTaken {
            problem = L("error_name_taken")
        } catch {
            problem = L("error_library")
        }
        return false
    }

    func delete(_ kept: KeptRoute) async {
        do {
            try await shelf.delete(kept.id)
            if route?.kept?.id == kept.id { closeRoute() }
        } catch {
            problem = L("error_library")
        }
        await refresh()
    }

    /// The route as GPX, whatever file it came from.
    func gpx(of kept: KeptRoute) async throws -> Data {
        try routeAsGpx(bytes: try await shelf.file(of: kept.id))
    }

    private func refresh() async {
        do {
            routes = try await shelf.routes()
        } catch {
            problem = L("error_library")
        }
    }

    // MARK: The trip

    /// Starts following the open route with the position of the phone.
    func go(takingUp: Bool = false) async {
        guard !driving, !loading, let route else { return }
        guard await mayLocate() else { return }
        // The question can stay open long enough for something else to happen.
        guard !driving, self.route == route else { return }
        do {
            let first = takingUp ? try core.takeUpTrip(nowMs: now()) : try core.startTrip(nowMs: now())
            begin(first, simulated: false)
            settings.underway = route.kept?.id
            positions.start { [weak self] in self?.took($0) }
        } catch {
            problem = L("error_navigation_start")
        }
    }

    /// Shows on the map where the phone is. An approximate place is enough for that.
    func findMe() async {
        let access = await positions.ask()
        locationAllowed = access == .allowed || access == .approximate
        if locationAllowed { hereAsked += 1 } else { refuse(L("location_blocked")) }
    }

    private func mayLocate() async -> Bool {
        switch await positions.ask() {
        case .allowed:
            locationAllowed = true
            return true
        case .approximate: refuse(L("location_approximate"))
        case .refused, .notAsked: refuse(L("location_blocked"))
        }
        return false
    }

    private func refuse(_ text: String) {
        problem = text
        needsSettings = true
    }

    func simulate() {
        guard !driving, !loading, let route else { return }
        do {
            begin(try core.startTrip(nowMs: now()), simulated: true)
            let drive = Rehearsal(
                line: route.info.geometry, along: route.info.geometryAlongM, speedMps: Self.simulatedMps)
            rehearsing = Task { [weak self] in
                var run = 0
                while !Task.isCancelled, let self, driving, let fix = drive.fix(second: run, nowMs: now()) {
                    if !paused {
                        took(fix)
                        run += 1
                    }
                    do { try await Task.sleep(for: self.second) } catch { return }
                }
            }
        } catch {
            problem = L("error_navigation_start")
        }
    }

    func goOn() async {
        guard let kept = unfinished else { return }
        unfinished = nil
        await open(kept)
        await go(takingUp: true)
    }

    func letUnfinishedGo() {
        unfinished = nil
        settings.underway = nil
    }

    func stop() {
        guard driving else { return }
        take(core.stopTrip(nowMs: now()))
        end()
    }

    func pause() { take(core.pauseTrip(nowMs: now())) }
    func resume() { take(core.resumeTrip(nowMs: now())) }
    func sayAgain() { take(core.repeatPrompt(nowMs: now())) }
    func sayWhatFollows() { take(core.sayWhatFollows(nowMs: now())) }
    func closeArrival() { arrived = nil }

    private func begin(_ update: Update, simulated: Bool) {
        arrived = nil
        signalLost = false
        drive = nil
        self.simulated = simulated
        driving = true
        let zone = TimeZone.current.secondsFromGMT() / 60
        take(
            core.setClock(
                unixMs: Int64(Date().timeIntervalSince1970 * 1000), utcOffsetMin: Int16(zone), nowMs: now()))
        take(update)
    }

    private func end() {
        driving = false
        drive = nil
        paused = false
        signalLost = false
        settings.underway = nil
        wake?.cancel()
        rehearsing?.cancel()
        positions.stop()
    }

    private func took(_ fix: LocationFix) {
        guard driving else { return }
        take(core.location(fix: fix, nowMs: now()))
    }

    private func applySettings() {
        for update in settings.apply(to: core, nowMs: now()) { take(update) }
    }

    /// Carries out an answer of the core.
    private func take(_ update: Update) {
        for effect in update.effects {
            switch effect {
            case .speak(let id, let text, let language, _): voice.say(text, language: language, id: id)
            case .stopSpeaking(let id): voice.stop(id: id)
            }
        }
        guard driving else { return }
        drive = update.drive
        paused = update.paused
        wait(until: update.wakeAtMs)
        for event in update.events {
            switch event {
            case .signalLost: signalLost = true
            case .signalBack: signalLost = false
            case .recovered: Self.log.error("The core failed on an input and started over")
            case .arrived:
                arrived = core.tripTotals()
                // What is left to say is said: the voice does not need the trip.
                end()
                return
            default: break
            }
        }
    }

    private func wait(until wakeAtMs: UInt64?) {
        wake?.cancel()
        guard let wakeAtMs else { return }
        let current = now()
        let left = wakeAtMs > current ? wakeAtMs - current : 0
        wake = Task { [weak self] in
            do { try await Task.sleep(for: .milliseconds(left)) } catch { return }
            guard let self, driving else { return }
            take(core.tick(nowMs: now()))
        }
    }

    // MARK: What stands beside the route

    private func findMarks(_ load: UInt64) {
        marking?.cancel()
        marks = nil
        guard settings.lookups == true else { return }
        let tiles = core.roadTiles()
        marking = Task { [weak self] in
            for _ in 0..<Self.marksTries {
                guard let (files, complete) = await self?.roadside.files(tiles), !Task.isCancelled else { return }
                if let self, !files.isEmpty {
                    marks = try? core.setRoadTiles(load: load, files: files, nowMs: now())
                }
                if complete { return }
                do { try await Task.sleep(for: Self.marksAgain) } catch { return }
            }
        }
    }

    /// The answer to whether road details may be looked up online.
    func allowLookups(_ allowed: Bool) {
        settings.lookups = allowed
        if let route { findMarks(route.info.load) }
    }

    // MARK: Off the main thread

    nonisolated private static func read(_ file: URL) async throws -> Data {
        try await Task.detached {
            let size = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
            if size > RouteShelf.mostBytes {
                throw CoreError.BadRouteFile(problem: .tooLarge, reason: "\(size) bytes")
            }
            return try Data(contentsOf: file)
        }.value
    }

    nonisolated private static func load(_ core: Core, _ bytes: Data, reversed: Bool) async throws -> RouteInfo {
        try await Task.detached { try core.loadRoute(bytes: bytes, reversed: reversed) }.value
    }
}
