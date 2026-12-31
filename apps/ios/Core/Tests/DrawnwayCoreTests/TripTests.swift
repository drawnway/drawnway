import DrawnwayCore
import Foundation
import Testing

/// A drawn route driven from Swift, one position a second, with no clock but the one given.
struct TripTests {
    /// 900 meters north along a meridian in the middle of Paris.
    private let line = (0...9).map { Point(lat: 48.85 + Double($0) * 0.0009, lng: 2.35) }

    private var file: Data {
        let points = line.map { "<trkpt lat=\"\($0.lat)\" lon=\"\($0.lng)\"/>" }.joined()
        return Data("<gpx version=\"1.1\"><trk><name>Meridian</name><trkseg>\(points)</trkseg></trk></gpx>".utf8)
    }

    /// Drives from the start to the end at 10 meters a second, `aside` degrees of longitude off the
    /// line between 300 and 600 meters. Returns what the core said on the way.
    private func drive(_ core: Core, aside: Double = 0) throws -> (
        events: [CoreEvent], spoken: [String], arrivedAt: UInt64?
    ) {
        var events: [CoreEvent] = []
        var spoken: [String] = []
        var arrivedAt: UInt64?
        func take(_ update: Update, at now: UInt64) {
            events += update.events
            if update.events.contains(.arrived) { arrivedAt = now }
            for case .speak(let id, let text, _, _) in update.effects {
                spoken.append(text)
                take(core.speechFinished(id: id, succeeded: true, nowMs: now), at: now)
            }
        }
        take(try core.startTrip(nowMs: 0), at: 0)
        for second in 1...95 {
            let along = min(Double(second) * 10, 900)
            let now = UInt64(second) * 1000
            let fix = LocationFix(
                lat: 48.85 + along / 100 * 0.0009,
                lng: 2.35 + ((300...600).contains(along) ? aside : 0),
                accuracyM: 5,
                speedMps: 10,
                bearingDeg: 0,
                timeMs: now
            )
            take(core.location(fix: fix, nowMs: now), at: now)
        }
        return (events, spoken, arrivedAt)
    }

    @Test func aDrawnRouteIsDrivenToItsEnd() throws {
        let core = try Core(languageTag: "en-US")
        let route = try core.loadRoute(bytes: file, reversed: false)
        #expect(route.name == "Meridian")
        #expect(abs(route.lengthM - 900) < 10)

        let trip = try drive(core)

        #expect(trip.events.filter { $0 == .arrived }.count == 1)
        // Within reach of the end, which is 90 seconds away, and not before.
        #expect((85_000...90_000).contains(try #require(trip.arrivedAt)))
        #expect(!trip.events.contains(.leftRoute))
        #expect(!trip.spoken.isEmpty)
    }

    @Test func leavingTheLineAndComingBackIsTold() throws {
        let core = try Core(languageTag: "pt-BR")
        _ = try core.loadRoute(bytes: file, reversed: false)

        let events = try drive(core, aside: 0.002).events

        let left = try #require(events.firstIndex(of: .leftRoute))
        let back = try #require(events.firstIndex(of: .backOnRoute))
        #expect(left < back)
        #expect(events.contains(.arrived))
    }

    @Test func anErrorOfTheCoreIsThrown() throws {
        let core = try Core(languageTag: "en-US")
        #expect(throws: CoreError.self) { try core.loadRoute(bytes: Data("no route".utf8), reversed: false) }
        #expect(throws: CoreError.self) { try core.startTrip(nowMs: 0) }
    }
}
