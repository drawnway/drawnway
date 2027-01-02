import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// A Traccar server with what it answers, and what it was asked.
private final class Traccar: Sendable {
    struct State {
        var devices = "[{\"id\":7,\"name\":\"Van\"},{\"id\":9,\"name\":\"Truck\"}]"
        var position = Traccar.at(48.9)
        var code = 200
        var asked: [URLRequest] = []
    }

    let state = OSAllocatedUnfairLock(initialState: State())
    /// Holds the answers about positions.
    let gate = Gate()

    static func at(_ lat: Double, kph knots: Double = 0) -> String {
        "[{\"latitude\":\(lat),\"longitude\":2.3,\"fixTime\":\"2027-01-01T10:00:00.000+00:00\",\"speed\":\(knots),"
            + "\"course\":0,\"valid\":true}]"
    }

    func ask(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let now = state.withLock { state in
            state.asked.append(request)
            return state
        }
        let url = try #require(request.url)
        let isPosition = url.lastPathComponent == "positions"
        if isPosition { await gate.pass() }
        let response = HTTPURLResponse(url: url, statusCode: now.code, httpVersion: nil, headerFields: nil)
        return (Data((isPosition ? now.position : now.devices).utf8), try #require(response))
    }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct TrackerTests {
    private let server = Traccar()
    private let corner = Corner()
    private let held = OSAllocatedUnfairLock(initialState: [String: String]())

    private func tracker(keeps: Bool = true) -> Tracker {
        Tracker(
            folder: corner.folder,
            secrets: Secrets(
                read: { [held] name in held.withLock { $0[name] } },
                write: { [held] secret, name in
                    if keeps { held.withLock { $0[name] = secret } }
                    return keeps
                },
                delete: { [held] name in held.withLock { $0[name] = nil } }),
            ask: { [server] request, _ in try await server.ask(request) })
    }

    private func ready() async -> Tracker {
        let tracker = tracker()
        await tracker.check("gps.example.org", " secret ")
        tracker.pick(TrackedDevice(id: 7, name: "Van"))
        return tracker
    }

    @Test func theVehicleIsFoundAndStaysAfterARestart() async throws {
        let first = tracker()
        await first.check("gps.example.org", " secret ")
        #expect(first.server == "https://gps.example.org" && first.trouble == nil && !first.ready)
        #expect(first.offered.map(\.name) == ["Van", "Truck"])
        first.pick(try #require(first.offered.last))
        await first.locate()
        #expect(first.car?.point == Point(lat: 48.9, lng: 2.3))
        let asked = try #require(server.state.withLock { $0.asked.last })
        #expect(asked.url?.absoluteString == "https://gps.example.org/api/positions?deviceId=9")
        #expect(asked.value(forHTTPHeaderField: "Authorization") == "Bearer secret")

        let second = tracker()
        #expect(second.picked == TrackedDevice(id: 9, name: "Truck") && second.car?.point == first.car?.point)
        // The token is in no file.
        for name in try FileManager.default.contentsOfDirectory(atPath: corner.folder.path) {
            let bytes = (try? Data(contentsOf: corner.folder.appending(path: name))) ?? Data()
            #expect(!String(decoding: bytes, as: UTF8.self).contains("secret"))
        }
        second.pick(TrackedDevice(id: 7, name: "Van"))
        #expect(second.car == nil)
        second.forget()
        #expect(second.server == nil && held.withLock(\.isEmpty) && tracker().server == nil)
    }

    @Test func aSingleVehicleNeedsNoChoice() async {
        server.state.withLock { $0.devices = "[{\"id\":7,\"name\":\"Van\"}]" }
        let tracker = tracker()
        await tracker.check("gps.example.org", "secret")
        #expect(tracker.ready && tracker.picked?.name == "Van")
    }

    @Test(arguments: [
        ("http://gps.example.org", "secret", TrackerTrouble.badAddress), ("gps.example.org", "", .badToken),
        ("gps.example.org", "two words", .badToken), ("gps.example.org", "sécret", .badToken),
        ("gps.example.org", String(repeating: "a", count: 4_097), .badToken),
    ])
    func whatCannotBeSentAsksNobody(_ address: String, _ token: String, _ trouble: TrackerTrouble) async {
        let tracker = tracker()
        await tracker.check(address, token)
        #expect(tracker.trouble == trouble && server.state.withLock { $0.asked.isEmpty })
    }

    @Test(arguments: [
        (401, "[]", TrackerTrouble.refused), (500, "[]", .badAnswer), (302, "[]", .badAnswer), (200, "{}", .badAnswer),
        (200, "[]", .noDevices),
    ])
    func whatTheServerAnswersIsTold(_ code: Int, _ devices: String, _ trouble: TrackerTrouble) async {
        server.state.withLock { ($0.code, $0.devices) = (code, devices) }
        let tracker = tracker()
        await tracker.check("gps.example.org", "secret")
        #expect(tracker.trouble == trouble && tracker.server == nil && !tracker.busy)
    }

    @Test func aTokenThatCannotBeKeptKeepsNothing() async {
        let tracker = tracker(keeps: false)
        await tracker.check("gps.example.org", "secret")
        #expect(tracker.trouble == .storage && tracker.server == nil && self.tracker().server == nil)
    }

    @Test func anAnswerOfTheVehicleBeforeIsNotShown() async throws {
        let tracker = await ready()
        await server.gate.close()
        let locating = Task { await tracker.locate() }
        try await server.gate.waited(1)
        tracker.pick(TrackedDevice(id: 9, name: "Truck"))
        await server.gate.open()
        await locating.value
        #expect(tracker.car == nil && !tracker.busy && tracker.picked?.id == 9)
    }

    @Test func aVehiclePutAwayIsNotBroughtBackByALook() async throws {
        let tracker = await ready()
        await tracker.refresh()
        #expect(tracker.car == nil)
        await tracker.locate()
        server.state.withLock { $0.position = Traccar.at(49) }
        await tracker.refresh()
        #expect(tracker.car?.point.lat == 49)
        // A look that fails says nothing, and keeps what was seen.
        server.state.withLock { $0.code = 500 }
        await tracker.refresh()
        #expect(tracker.car?.point.lat == 49 && tracker.trouble == nil)
        server.state.withLock { $0.code = 200 }
        await server.gate.close()
        let looking = Task { await tracker.refresh() }
        try await server.gate.waited(1)
        tracker.putAway()
        await server.gate.open()
        await looking.value
        #expect(tracker.car == nil)
    }

    @Test func aTrackerWithNoPositionYetSaysSo() async {
        let tracker = await ready()
        server.state.withLock { $0.position = "[]" }
        await tracker.locate()
        #expect(tracker.trouble == .noPosition && tracker.car == nil)
    }

    @Test(arguments: [(-60, 0, false), (59, 0, false), (60, 1, false), (86_399, 23, false), (86_400, 1, true)])
    func theAgeIsSaidInItsUnit(_ seconds: Double, _ count: Int, _ old: Bool) {
        let seen = Date(timeIntervalSince1970: 1_800_000_000)
        let car = Sighting(point: Point(lat: 1, lng: 1), seenAt: seen)
        let text = car.age(at: seen + seconds)
        #expect(count == 0 ? text == L("tracker_seen_now") : text.contains("\(count)"))
        #expect(car.isOld(at: seen + seconds) == old)
    }
}
