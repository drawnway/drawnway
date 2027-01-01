import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

/// A map library that answers as a test tells it to.
@MainActor
final class FakeStore: MapStore {
    enum Answer {
        case whole(bytes: UInt64)
        case stuck, refused
    }

    var source = "day"
    var answers: [Answer] = []
    var unreadable = false
    private(set) var asked: [MapArea] = []
    private(set) var notes: [Int: Data] = [:]
    private var next = 1

    func put(_ note: Data) {
        notes[next] = note
        next += 1
    }
    func parts() async throws -> [(id: Int, note: Data)] {
        if unreadable { throw URLError(.cannotOpenFile) }
        return notes.sorted { $0.key < $1.key }.map { ($0.key, $0.value) }
    }

    func make(_ area: MapArea, note: Data, progress: @escaping @MainActor (Int, MapProgress) -> Void) async throws {
        let id = next
        put(note)
        asked.append(area)
        progress(id, MapProgress(done: 1, expected: 10, tiles: 1, bytes: 1))
        switch answers.isEmpty ? .whole(bytes: 1 << 20) : answers.removeFirst() {
        case .whole(let bytes):
            progress(id, MapProgress(done: 10, expected: 10, tiles: 10, bytes: bytes))
            try Task.checkCancellation()
        case .stuck: try await Task.sleep(for: .seconds(60))
        case .refused: throw URLError(.notConnectedToInternet)
        }
    }
    func write(_ note: Data, on id: Int) async throws { notes[id] = note }
    func remove(_ id: Int) async throws { notes[id] = nil }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct OfflineMapsTests {
    private final class Clock { var now = Date(timeIntervalSince1970: 1_000_000) }

    private let store = FakeStore()
    private let clock = Clock()
    private let defaults = UserDefaults(suiteName: UUID().uuidString) ?? .standard
    private let route = UUID()
    /// About 110 km north from Paris: more than one part.
    private let line = (0...100).map { Point(lat: 48.85 + Double($0) * 0.01, lng: 2.35) }
    private let paris = MapArea(south: 48.85, west: 2.34, north: 48.87, east: 2.36)

    private func maps(patience: Duration = .seconds(45)) -> OfflineMaps {
        OfflineMaps(store: store, defaults: defaults, clock: { [clock] in clock.now }, patience: patience)
    }

    @Test func theMapAlongARouteIsKeptInParts() async throws {
        let maps = maps()
        #expect(try await maps.keep(line, name: "North", of: route))
        #expect(store.asked.count > 1 && maps.kept.count == store.asked.count)
        #expect(store.asked.allSatisfy { areaTiles(area: $0, minZoom: 0, maxZoom: 14) <= OfflineMaps.partTiles })
        #expect(maps.covered(line, of: route) > 110_000)
        #expect(maps.share == nil && maps.route == nil)

        // Again: there is nothing left to ask for.
        let asked = store.asked.count
        clock.now += 60
        #expect(try await maps.keep(line, name: "North", of: route))
        #expect(store.asked.count == asked)
    }

    @Test func oneDownloadAtATimeAndAPauseAfterIt() async throws {
        let maps = maps()
        store.answers = [.stuck]
        maps.visible = paris
        let first = Task { try await maps.keepVisible(name: "Paris") }
        while store.asked.isEmpty { await Task.yield() }
        await #expect(throws: OfflineMaps.Trouble.wait) { try await maps.keepVisible(name: "Paris") }
        await maps.cancel()
        try await first.value
        #expect(store.notes.isEmpty)
        clock.now += 29
        // Also for an app that was closed meanwhile.
        await #expect(throws: OfflineMaps.Trouble.wait) { try await self.maps().keepVisible(name: "Paris") }
        clock.now += 2
        try await maps.keepVisible(name: "Paris")
        #expect(maps.kept.map(\.part.name) == ["Paris"])
    }

    @Test func theAllowanceIsForTheWholeTap() async throws {
        let maps = maps()
        store.answers = [.whole(bytes: 30 << 20), .whole(bytes: 30 << 20)]
        // The second went past what was left of it, and goes. The first stays.
        #expect(try await !maps.keep(line, name: "North", of: route))
        #expect(maps.kept.count == 1 && store.asked.count == 2)
        // The next tap goes on from there.
        clock.now += 60
        _ = try await maps.keep(line, name: "North", of: route)
        #expect(store.asked[2] == store.asked[1])
    }

    @Test func aPartTooHeavyIsPassedOver() async throws {
        let maps = maps()
        store.answers = [.whole(bytes: 45 << 20)]
        await #expect(throws: OfflineMaps.Trouble.tooLarge) { try await maps.keep(line, name: "North", of: route) }
        #expect(store.notes.isEmpty)
        clock.now += 60
        #expect(try await !maps.keep(line, name: "North", of: route))
        #expect(!store.asked.dropFirst().contains(store.asked[0]))
    }

    @Test func anAreaOfACountryIsRefusedBeforeAnythingIsAsked() async throws {
        let maps = maps()
        maps.visible = MapArea(south: 42, west: -4, north: 51, east: 8)
        await #expect(throws: OfflineMaps.Trouble.tooLarge) { try await maps.keepVisible(name: "France") }
        #expect(store.asked.isEmpty)
    }

    @Test func aDownloadThatBringsNothingIsGivenUp() async throws {
        let maps = maps(patience: .milliseconds(20))
        store.answers = [.stuck]
        maps.visible = paris
        await #expect(throws: OfflineMaps.Trouble.failed) { try await maps.keepVisible(name: "Paris") }
        #expect(store.notes.isEmpty && maps.share == nil)
    }

    @Test func withNoNetworkNothingHalfMadeStays() async throws {
        let maps = maps()
        store.answers = [.whole(bytes: 1), .refused]
        await #expect(throws: OfflineMaps.Trouble.failed) { try await maps.keep(line, name: "North", of: route) }
        #expect(maps.kept.count == 1 && store.notes.count == 1)
    }

    @Test func whatAClosedAppLeftHalfMadeGoes() async throws {
        store.put(try JSONEncoder().encode(MapPart(name: "Half", area: paris, source: "day")))
        store.put(Data("of another".utf8))
        let maps = maps()
        await maps.load()
        #expect(maps.kept.isEmpty && store.notes.isEmpty)
    }

    @Test func aPartOfAnotherMapDoesNotCount() async throws {
        let maps = maps()
        _ = try await maps.keep(line, name: "North", of: route)
        store.source = "another server"
        #expect(maps.covered(line, of: route) == 0)
        #expect(maps.kept.allSatisfy { !maps.isCurrent($0) })
    }

    @Test func anOlderMapServesUntilTheNewOneIsHere() async throws {
        let maps = maps()
        _ = try await maps.keep(line, name: "North", of: route)
        let old = maps.kept
        store.source = "another server"
        clock.now += 60
        store.answers = [.refused]
        await #expect(throws: OfflineMaps.Trouble.failed) { try await maps.again(old) }
        #expect(maps.kept == old)
        clock.now += 60
        try await maps.again(old)
        #expect(maps.kept.count == old.count && maps.kept.allSatisfy(maps.isCurrent))
        #expect(maps.covered(line, of: route) > 110_000)
    }

    @Test func aDriverKeepsTheMapOfTheOpenRouteAndLosesItWithTheRoute() async throws {
        let corner = Corner()
        let maps = maps()
        let model = try corner.model(maps: maps)
        await model.open(file: try corner.file(meters: 60_000))
        let open = try #require(model.route)
        #expect(model.keptMap(of: open) == .none)
        store.answers = [.whole(bytes: 45 << 20)]
        await model.keepMap(of: open)
        #expect(model.problem == L("error_map_too_large"))
        model.problem = nil
        await model.keepMap(of: open)
        #expect(model.problem == L("error_map_wait"))

        clock.now += 60
        await model.keepMap(of: open)
        #expect(model.keptMap(of: open) != .none)
        await model.delete(try #require(open.kept))
        #expect(maps.kept.isEmpty)
    }

    @Test func aRouteDrivenTheOtherWayHasTheSameMap() async throws {
        let corner = Corner()
        let model = try corner.model(maps: maps())
        await model.open(file: try corner.file(meters: 60_000))
        let there = try #require(model.route)
        await model.keepMap(of: there)
        let asked = store.asked.count
        #expect(asked > 0 && model.keptMap(of: there) == .whole)
        await model.turnAround()
        let back = try #require(model.route)
        #expect(back.reversed && model.keptMap(of: back) == .whole)
        clock.now += 60
        await model.keepMap(of: back)
        #expect(store.asked.count == asked)
    }

    @Test func theMapOfARouteGoesWithIt() async throws {
        let maps = maps()
        _ = try await maps.keep(line, name: "North", of: route)
        clock.now += 60
        maps.visible = paris
        try await maps.keepVisible(name: "Paris")
        await maps.forget(route)
        #expect(maps.kept.map(\.part.name) == ["Paris"])
    }

    /// Some 800 km of it is more tiles than one tap may ask for, however light they are.
    @Test func theTilesOfOneTapAreCountedOverAllItsParts() async throws {
        let maps = maps()
        store.answers = Array(repeating: .whole(bytes: 1), count: 500)
        let far = (0...900).map { Point(lat: 45 + Double($0) * 0.01, lng: 2.35 + Double($0) * 0.01) }
        #expect(try await !maps.keep(far, name: "Far", of: route))
        let asked = store.asked.reduce(0) { $0 + areaTiles(area: $1, minZoom: 0, maxZoom: 14) }
        #expect(asked > OfflineMaps.mostTiles / 2 && asked <= OfflineMaps.mostTiles)
    }

    @Test func cancelWorksWhileTheRouteIsStillBeingCut() async throws {
        let maps = maps()
        let keeping = Task { try await maps.keep(line, name: "North", of: route) }
        while maps.share == nil { await Task.yield() }
        await maps.cancel()
        #expect(try await !keeping.value)
        #expect(store.asked.isEmpty && maps.share == nil)
        // Nothing was asked for, so there is nothing to wait for.
        #expect(try await maps.keep(line, name: "North", of: route))
    }

    @Test func aRouteDeletedWhileItIsCutLeavesNoMap() async throws {
        let maps = maps()
        let keeping = Task { try await maps.keep(line, name: "North", of: route) }
        while maps.share == nil { await Task.yield() }
        await maps.forget(route)
        _ = try await keeping.value
        #expect(store.notes.isEmpty && maps.kept.isEmpty)
    }

    @Test func anOlderMapTooBigForOneTapIsRenewedOverMoreOfThem() async throws {
        let maps = maps()
        _ = try await maps.keep(line, name: "North", of: route)
        let old = maps.kept
        store.source = "another server"
        clock.now += 60
        store.answers = [.whole(bytes: 30 << 20), .whole(bytes: 30 << 20)]
        try await maps.again(old)
        // One area is new, and nothing is there twice.
        #expect(maps.kept.count == old.count && maps.kept.count(where: maps.isCurrent) == 1)
        let asked = store.asked.count
        clock.now += 60
        try await maps.again(maps.kept)
        #expect(store.asked.count == asked + old.count - 1)
        #expect(maps.kept.count == old.count && maps.kept.allSatisfy(maps.isCurrent))
    }

    @Test func aRouteDeletedBeforeTheListWasReadTakesItsMapAlong() async throws {
        _ = try await maps().keep(line, name: "North", of: route)
        let maps = maps()
        await maps.forget(route)
        #expect(store.notes.isEmpty)
    }

    @Test func aListThatCannotBeReadIsNotNoMaps() async throws {
        let maps = maps()
        store.unreadable = true
        await maps.load()
        #expect(maps.listing == .failed)
        await #expect(throws: OfflineMaps.Trouble.failed) { try await maps.keep(line, name: "North", of: route) }
        #expect(store.asked.isEmpty)
        store.unreadable = false
        #expect(try await maps.keep(line, name: "North", of: route))
    }
}
