import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// The clock of the trips of a test. A second takes a thousandth of one, and on a busy computer far more: while
/// positions are given one by one it waits for the next, so a slow run is the same trip.
final class TestClock: Sendable {
    private struct State {
        /// What it is behind the real one.
        var behind: UInt64 = 0
        /// The moment of the last position given, where it waits.
        var held: UInt64?
    }
    private let state = OSAllocatedUnfairLock(initialState: State())

    private static var real: UInt64 { clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW) / 1000 }

    var nowMs: UInt64 { state.withLock { $0.held ?? Self.real - $0.behind } }

    /// The moment of one more position, a second after the last.
    func step() -> UInt64 {
        state.withLock {
            let next = ($0.held ?? Self.real - $0.behind) + 1000
            $0.held = next
            return next
        }
    }

    /// Goes on by itself, from where it is.
    func run() {
        state.withLock {
            guard let held = $0.held else { return }
            $0.behind = Self.real - held
            $0.held = nil
        }
    }
}

/// Where a test keeps its files and its settings, apart from every other test.
struct Corner {
    let clock = TestClock()
    let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)

    @MainActor var settings: Settings {
        let store = UserDefaults(suiteName: folder.lastPathComponent) ?? .standard
        let settings = Settings(store: store, locale: Locale(identifier: "pt_BR"))
        // Nobody wants a test that talks.
        settings.muted = true
        return settings
    }

    /// A line north through Paris, as a file. `name` is the one written inside it.
    func file(_ title: String = "drive", name: String = "", meters: Int = 400) throws -> URL {
        let points = (0...meters / 100).map { "<trkpt lat=\"\(48.85 + Double($0) * 0.0009)\" lon=\"2.35\"/>" }
        let gpx = "<gpx version=\"1.1\"><trk><name>\(name)</name><trkseg>\(points.joined())</trkseg></trk></gpx>"
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appending(path: "\(title).gpx")
        try Data(gpx.utf8).write(to: file)
        return file
    }

    @MainActor func model(
        _ settings: Settings? = nil, positions: (any PositionSource)? = nil,
        service: RoadService = RoadService { _ in throw URLError(.notConnectedToInternet) },
        roads: @escaping @Sendable (URL) async throws -> Data? = { _ in Data() },
        maps: OfflineMaps? = nil, reminders: any Reminding = NoReminders(), ear: (any Hearing)? = nil
    ) throws -> DriveModel {
        try DriveModel(
            settings: settings ?? self.settings,
            shelf: RouteShelf(folder: folder.appending(path: "shelf")),
            roadside: Roadside(folder: folder.appending(path: "roads"), fetch: roads),
            language: "en",
            now: { [clock] in clock.nowMs },
            second: .milliseconds(1),
            positions: positions ?? NoPositions(),
            service: service,
            maps: maps,
            reminders: reminders,
            ear: ear,
            lists: folder.appending(path: "lists")
        )
    }
}

/// The notices asked for, which no phone shows.
@MainActor
final class NoReminders: Reminding {
    var opened: (UUID) -> Void = { _ in }
    private(set) var pending: [UUID: TimeInterval] = [:]
    var allowed = true

    func ask() async -> Bool { allowed }
    func isAllowed() async -> Bool { allowed }
    func set(_ plan: PlannedDrive, now: Date) { pending[plan.id] = plan.noticeIn(from: now) }
    func cancel(_ id: UUID) { pending[id] = nil }
}

/// Positions that come only when a test gives one.
@MainActor
final class NoPositions: PositionSource {
    let access: LocationAccess
    private(set) var stopped = false
    var place: Point?
    private var onFix: ((LocationFix) -> Void)?

    init(_ access: LocationAccess = .allowed) { self.access = access }

    /// What happens while the question is on the screen.
    var asked: () async -> Void = {}

    func ask() async -> LocationAccess {
        await asked()
        return access
    }
    func start(_ onFix: @escaping (LocationFix) -> Void) { self.onFix = onFix }
    func stop() { stopped = true }
    var last: Point? { place }
    /// What happens while the place is being found.
    var finding: () async -> Void = {}
    func here() async -> Point? {
        await finding()
        return place
    }

    func give(_ place: Point, speedMps: Double = 10, bearingDeg: Double = 0, at now: UInt64) {
        onFix?(
            LocationFix(
                lat: place.lat, lng: place.lng, accuracyM: 5, speedMps: speedMps, bearingDeg: bearingDeg, timeMs: now))
    }
}

@MainActor
struct DriveModelTests {
    private let corner = Corner()

    @Test func aFileIsOpenedKeptAndFoundAgain() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("To work"))
        #expect(model.route?.name == "To work")
        #expect(abs((model.route?.info.lengthM ?? 0) - 400) < 5)

        let later = try corner.model()
        await later.start()
        #expect(later.routes.map(\.name) == ["To work"])
    }

    @Test func theNameInsideTheFileComesFirst() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("export-123", name: "Along the river"))
        #expect(model.route?.name == "Along the river")
    }

    @Test func theSameFileIsKeptOnce() async throws {
        let model = try corner.model()
        let file = try corner.file()
        await model.open(file: file)
        await model.open(file: file)
        #expect(model.routes.count == 1)
    }

    @Test func aFileThatIsNoRouteIsToldAndChangesNothing() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("good"))
        let bad = corner.folder.appending(path: "bad.gpx")
        try Data("hello".utf8).write(to: bad)
        await model.open(file: bad)
        #expect(model.problem == L("error_bad_file"))
        #expect(model.route?.name == "good")
        #expect(!model.loading)
    }

    @Test func aRouteIsTurnedAroundAndBack() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file())
        let start = model.route?.info.geometry.first
        await model.turnAround()
        #expect(model.route?.reversed == true)
        #expect(model.route?.info.geometry.last == start)
        await model.turnAround()
        #expect(model.route?.info.geometry.first == start)
    }

    @Test func aNameIsNotGivenTwice() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("one"))
        await model.open(file: try corner.file("two", meters: 800))
        let two = try #require(model.routes.first { $0.name == "two" })
        #expect(await model.rename(two, to: " ONE ") == false)
        #expect(model.problem == L("error_name_taken"))
        #expect(await model.rename(two, to: "  ") == false)
        #expect(await model.rename(two, to: "three"))
        #expect(model.routes.map(\.name).sorted() == ["one", "three"])
    }

    @Test func aDeletedRouteLeavesTheScreen() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file())
        await model.delete(try #require(model.routes.first))
        #expect(model.routes.isEmpty)
        #expect(model.route == nil)
    }

    @Test func theSampleIsNotKept() async throws {
        let model = try corner.model()
        await model.openSample()
        #expect(model.route != nil)
        #expect(model.routes.isEmpty)
    }

    /// It is there to be seen, by whoever opens the app for the first time. Asked about a part where no car
    /// may go, they could only fail to go around it: the way around is kept beside a kept route.
    @Test func theSampleIsNotCheckedAndOnlySimulated() async throws {
        let settings = corner.settings
        settings.lookups = true
        let model = try corner.model(settings, positions: NoPositions(.allowed))
        await model.openSample()
        #expect(model.checking == nil && !model.mayStart)
        await model.go()
        #expect(model.driving && model.simulated)
        model.stop()
    }

    @Test func aSimulationStartsStopsAndLeavesTheRouteOpen() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file())
        model.simulate()
        #expect(model.driving && model.simulated)
        model.pause()
        #expect(model.paused)
        model.resume()
        #expect(!model.paused)
        model.stop()
        #expect(!model.driving)
        #expect(model.drive == nil)
        #expect(model.route != nil)
    }

    @Test(.timeLimit(.minutes(1))) func aSimulationArrivesAndSaysHowItWent() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file())
        model.simulate()
        while model.driving { try await Task.sleep(for: .milliseconds(5)) }
        #expect(abs((model.arrived?.distanceM ?? 0) - 400) < 40)
        model.closeArrival()
        #expect(model.route != nil)
    }

    @Test func nothingIsLookedUpBeforeAYes() async throws {
        let asked = Counter()
        let model = try corner.model { _ in
            await asked.add()
            return Data()
        }
        await model.open(file: try corner.file())
        try await Task.sleep(for: .milliseconds(50))
        #expect(await asked.count == 0)
        model.allowLookups(true)
        while await asked.count == 0 { try await Task.sleep(for: .milliseconds(5)) }
        model.allowLookups(false)
        #expect(model.marks == nil)
    }

    private actor Counter {
        private(set) var count = 0
        func add() { count += 1 }
    }

    @Test func aRouteIsNotChangedUnderATrip() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("one"))
        model.simulate()
        await model.open(file: try corner.file("two", meters: 800))
        model.closeRoute()
        #expect(model.route?.name == "one")
        model.stop()
    }

    @Test func aTripTheSystemClosedIsOffered() async throws {
        let settings = corner.settings
        let model = try corner.model(settings)
        await model.open(file: try corner.file())
        settings.underway = Underway(route: try #require(model.route?.kept?.id), reversed: true)

        let later = try corner.model(settings)
        await later.start()
        #expect(later.unfinished?.name == "drive")
        later.letUnfinishedGo()
        #expect(settings.underway == nil)
    }

    @Test func aTripGoneOnWithKeepsItsDirection() async throws {
        let settings = corner.settings
        let model = try corner.model(settings)
        await model.open(file: try corner.file())
        await model.turnAround()
        await model.go()
        #expect(model.driving)
        // The system closes the app here: nothing is told to it.

        let later = try corner.model(settings)
        await later.start()
        await later.goOn()
        #expect(later.driving)
        #expect(later.route?.reversed == true)
    }

    @Test func aSimulationDoesNotLoseTheUnfinishedTrip() async throws {
        let settings = corner.settings
        let model = try corner.model(settings)
        await model.open(file: try corner.file())
        settings.underway = Underway(route: try #require(model.route?.kept?.id), reversed: false)
        model.simulate()
        model.stop()
        #expect(settings.underway != nil)
    }

    @Test(.timeLimit(.minutes(1))) func routesOpenedTogetherLeaveTheCoreWithTheOneShown() async throws {
        let model = try corner.model()
        // The first takes far longer to read than the second.
        let large = try corner.file("large", meters: 2_000_000)
        let small = try corner.file("small")
        async let first: Void = model.open(file: large)
        while !model.loading { await Task.yield() }
        async let second: Void = model.open(file: small)
        _ = await (first, second)
        let shown = try #require(model.route)
        #expect(shown.name == "small")
        model.simulate()
        while model.drive == nil { try await Task.sleep(for: .milliseconds(1)) }
        let left = try #require(model.drive?.remainingM)
        #expect(left <= shown.info.lengthM + 1 && left > shown.info.lengthM - 2000)
        model.stop()
    }

    @Test(.timeLimit(.minutes(1))) func aTripWithNoMorePositionsSaysSo() async throws {
        let positions = NoPositions()
        let model = try corner.model(positions: positions)
        await model.open(file: try corner.file())
        await model.go()
        positions.give(Point(lat: 48.85, lng: 2.35), at: corner.clock.nowMs)
        while !model.signalLost { try await Task.sleep(for: .milliseconds(5)) }
        #expect(model.driving)
        model.stop()
        #expect(positions.stopped)
    }

    @Test func aRefusedLocationStartsNoTrip() async throws {
        let model = try corner.model(positions: NoPositions(.refused))
        await model.open(file: try corner.file())
        await model.go()
        #expect(!model.driving && model.needsSettings)
        #expect(model.problem == L("location_blocked"))
    }

    @Test func anUnfinishedTripIsStillOfferedWhenTheLocationIsRefused() async throws {
        let settings = corner.settings
        let model = try corner.model(settings)
        await model.open(file: try corner.file())
        settings.underway = Underway(route: try #require(model.route?.kept?.id), reversed: false)

        let later = try corner.model(settings, positions: NoPositions(.refused))
        await later.start()
        await later.goOn()
        #expect(!later.driving)
        #expect(later.unfinished != nil)
    }

    @Test func aFileOfTheDriverIsNeverTakenForACopyOfOurs() {
        let ours = URL.documentsDirectory.appending(path: "Inbox/route.gpx")
        #expect(DriveModel.isOurCopy(ours))
        #expect(!DriveModel.isOurCopy(URL(filePath: "/Users/someone/iCloud/Inbox/route.gpx")))
        #expect(!DriveModel.isOurCopy(URL.documentsDirectory.appending(path: "route.gpx")))
    }

    @Test(.timeLimit(.minutes(1))) func aRoadFileThatCannotBeReadIsAskedForAgain() async throws {
        let asked = Counter()
        let settings = corner.settings
        settings.lookups = true
        let model = try corner.model(settings) { _ in
            await asked.add()
            return await asked.count == 1 ? Data([0xFF, 0xFE, 0x00]) : Data()
        }
        await model.open(file: try corner.file())
        while model.marks == nil { try await Task.sleep(for: .milliseconds(5)) }
        #expect(await asked.count > 1)
    }
}

@MainActor
struct SettingsTests {
    private let corner = Corner()

    @Test func whatWasChosenIsKept() {
        let settings = corner.settings
        #expect(!settings.hasAgreed && !settings.imperial && settings.isOn(.cameras))
        settings.agree()
        settings.imperial = true
        settings.set(.cameras, on: false)
        let later = corner.settings
        #expect(later.hasAgreed && later.imperial && !later.isOn(.cameras))
        #expect(later.isOn(.bumps))
    }
}

struct RehearsalTests {
    private let line = [
        Point(lat: 48.85, lng: 2.35), Point(lat: 48.8509, lng: 2.35), Point(lat: 48.8509, lng: 2.3514),
    ]

    @Test func itRunsFromTheStartToTheEndAndNoFurther() throws {
        let drive = Rehearsal(line: line, along: [0, 100, 200], speedMps: 30)
        let fixes = (0...20).compactMap { drive.fix(second: $0, nowMs: 0) }
        #expect(fixes.count == 8)
        #expect(fixes.first?.lat == 48.85 && fixes.first?.bearingDeg == 0)
        let last = try #require(fixes.last)
        #expect(last.lng == 2.3514)
        #expect(abs((last.bearingDeg ?? 0) - 90) < 0.1)
    }

    @Test func itCrossesTheDateLineTheShortWay() throws {
        let fiji = [Point(lat: -17, lng: 179.999), Point(lat: -17, lng: -179.999)]
        let drive = Rehearsal(line: fiji, along: [0, 200], speedMps: 50)
        let places = (0...4).compactMap { drive.fix(second: $0, nowMs: 0)?.lng }
        #expect(places.count == 5)
        #expect(places.allSatisfy { abs($0) > 179.99 })
    }

    @Test func aLineOfOnePointHasNoDrive() {
        #expect(Rehearsal(line: [line[0]], along: [0], speedMps: 10).fix(second: 0, nowMs: 0) == nil)
    }
}

struct RoadsideTests {
    @Test func aFileThatIsMissingIsAskedForAgainAndAKeptOneIsNot() async {
        let corner = Corner()
        let asked = Asked()
        let roads = Roadside(folder: corner.folder) { _ in await asked.next() }
        let tile = [RoadTile(x: 64, y: 44)]
        #expect(await roads.files(tile).complete == false)
        #expect(await roads.files(tile).complete)
        #expect(await roads.files(tile).files == [Data("x".utf8)])
        #expect(await asked.times == 2)
    }

    private actor Asked {
        private(set) var times = 0
        func next() -> Data? {
            times += 1
            return times == 1 ? nil : Data("x".utf8)
        }
    }
}

struct TextTests {
    @Test(arguments: ["en", "pt-BR", "es", "zh-Hans"])
    func everyLanguageHasEveryText(_ language: String) throws {
        let folder = try #require(Bundle.module(language))
        let english = try #require(Bundle.module("en"))
        let texts = try #require(NSDictionary(contentsOf: folder.appending(path: "Localizable.strings")))
        let all = try #require(NSDictionary(contentsOf: english.appending(path: "Localizable.strings")))
        #expect(texts.count == all.count)
        #expect(texts.allValues.allSatisfy { ($0 as? String)?.isEmpty == false })
    }

    @Test func distancesAreWrittenAsThePhoneWritesNumbers() {
        let brazil = Locale(identifier: "pt_BR")
        #expect(Shown.distance(1540, .metric, locale: brazil) == "1,5\u{a0}km")
        #expect(Shown.distance(80, .metric, locale: brazil) == "80\u{a0}m")
        #expect(Shown.speed(100, .imperial) == 62)
    }
}
