import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

@MainActor
struct TripTests {
    private let corner = Corner()
    private let here = Point(lat: 48.85, lng: 2.35)
    private let there = Point(lat: 48.87, lng: 2.35)

    private func totals(_ meters: Double, arrivedAt: Point? = nil) -> TripTotals {
        TripTotals(
            distanceM: meters, durationS: 600, averageKph: 30, topKph: 50, overLimitS: 0, arrived: arrivedAt != nil,
            arrivedAt: arrivedAt, wayDriven: false)
    }

    private func log() -> TripLog {
        let log = TripLog(folder: corner.folder)
        #expect(log.load())
        return log
    }

    @Test func aTripIsKeptAndTheCarIsWhereItArrived() throws {
        let log = log()
        try log.ended(totals(2000, arrivedAt: there), on: "Museum", to: there, lastSeen: here)
        let again = self.log()
        #expect(again.trips == log.trips && again.trips.map(\.name) == ["Museum"])
        #expect(again.parked == there && again.parkHere == nil)
        try again.clear()
        try again.park(at: nil)
        let empty = self.log()
        #expect(empty.trips.isEmpty && empty.parked == nil)
    }

    @Test func aTripStoppedOnTheWayAsksWhereTheCarIs() throws {
        let log = log()
        try log.park(at: here)
        try log.ended(totals(TripLog.leftAfterM - 1), on: "A", to: there, lastSeen: there)
        #expect(log.parked == here && log.parkHere == nil)
        try log.ended(totals(TripLog.leftAfterM), on: "A", to: there, lastSeen: there)
        #expect(log.parked == nil && log.parkHere == there)
        try log.park(at: log.parkHere)
        #expect(log.parked == there && log.parkHere == nil)
    }

    /// Nothing can be written where a folder stands.
    private func block(_ name: String) throws {
        let place = corner.folder.appending(path: name)
        try? FileManager.default.removeItem(at: place)
        try FileManager.default.createDirectory(
            at: place.appending(path: "in the way"), withIntermediateDirectories: true)
    }

    @Test func theCarIsWhereItArrivedAlsoWhenTheTripIsNotWritten() throws {
        let log = log()
        try log.park(at: here)
        try block("trips.json")
        #expect(throws: (any Error).self) {
            try log.ended(totals(2000, arrivedAt: there), on: "Museum", to: there, lastSeen: here)
        }
        #expect(log.parked == there && log.trips.isEmpty)
    }

    @Test func whereTheCarIsCanBeToldAgainWhenItWasNotWritten() throws {
        let log = log()
        try log.ended(totals(TripLog.leftAfterM), on: "A", to: there, lastSeen: here)
        try block("parked.json")
        #expect(throws: (any Error).self) { try log.park(at: log.parkHere) }
        #expect(log.parkHere == here && log.parked == nil)
    }

    /// The driver walks to the car, and it did not move.
    @Test func aTripToTheParkedCarLeavesItThere() throws {
        let log = log()
        try log.park(at: there)
        try log.ended(totals(900), on: "Parked car", to: there, lastSeen: here)
        #expect(log.parked == there && log.parkHere == nil)
    }

    /// A line that was brought can end at the parked car, and the car still goes along it.
    @Test func aRouteThatEndsAtTheParkedCarTakesItAway() async throws {
        let positions = NoPositions()
        let model = try corner.model(positions: positions)
        await model.open(file: try corner.file(meters: 1000))
        let end = try #require(model.route?.info.geometry.last)
        try model.trips.park(at: end)
        await model.go()
        for step in 0...40 {
            positions.give(
                Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), speedMps: 11, bearingDeg: 0,
                at: corner.clock.step())
        }
        model.stop()
        #expect(model.trips.parked == nil && model.trips.parkHere != nil)
    }

    @Test func theWayBackToTheCarLeavesItThere() async throws {
        let positions = NoPositions()
        positions.place = here
        let model = try corner.model(positions: positions, service: Services().service)
        try model.trips.park(at: there)
        await model.goToParked()
        await model.go()
        #expect(model.driving)
        for step in 0...40 {
            positions.give(
                Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), speedMps: 11, bearingDeg: 0,
                at: corner.clock.step())
        }
        model.stop()
        #expect(model.trips.trips.count == 1)
        #expect(model.trips.parked == there && model.trips.parkHere == nil)
    }

    @Test func aTripIsKeptWhenTheParkedPlaceCannotBe() throws {
        let place = corner.folder.appending(path: "parked.json")
        // What is in the way can neither be read nor written over.
        try FileManager.default.createDirectory(at: place, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(
            at: place.appendingPathExtension("damaged"), withIntermediateDirectories: true)
        let log = TripLog(folder: corner.folder)
        #expect(!log.load())
        #expect(throws: (any Error).self) {
            try log.ended(totals(2000, arrivedAt: there), on: "A", to: nil, lastSeen: nil)
        }
        #expect(log.trips.map(\.name) == ["A"])
    }

    @Test func nothingStaysOfAHistoryThatIsCleared() throws {
        try FileManager.default.createDirectory(at: corner.folder, withIntermediateDirectories: true)
        try Data("no".utf8).write(to: corner.folder.appending(path: "trips.json"))
        let log = TripLog(folder: corner.folder)
        #expect(!log.load())
        try log.clear()
        #expect(try FileManager.default.contentsOfDirectory(atPath: corner.folder.path).isEmpty)
    }

    @Test func aStartByMistakeIsNoTrip() throws {
        let log = log()
        try log.ended(totals(TripLog.shortestM - 1), on: "A", to: there, lastSeen: here)
        #expect(log.trips.isEmpty)
        for number in 0...TripLog.most {
            try log.ended(totals(TripLog.shortestM), on: "\(number)", to: nil, lastSeen: nil)
        }
        #expect(log.trips.count == TripLog.most && log.trips.first?.name == "\(TripLog.most)")
        try log.remove(log.trips[0].id)
        #expect(log.trips.first?.name == "\(TripLog.most - 1)")
    }

    @Test func aLongerStretchWithTheSameTripsIsNotSummedAgain() throws {
        let log = log()
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        #expect(log.sums(now: now).isEmpty)
        try log.ended(totals(1000), on: "A", to: nil, lastSeen: nil, at: now.addingTimeInterval(-6 * 86_400))
        #expect(log.sums(now: now).map(\.days) == [7])
        try log.ended(totals(2000), on: "B", to: nil, lastSeen: nil, at: now.addingTimeInterval(-29 * 86_400))
        #expect(log.sums(now: now).map(\.meters) == [1000, 3000])
    }

    @Test func theTableCannotCarryAFormula() throws {
        let trip = TripEntry(
            id: UUID(), endedAt: Date(timeIntervalSince1970: 0), distanceM: 1234, durationS: 90, arrived: true,
            name: "=\u{301}SUM(\"A1\")", costPerKmMicros: 500_000, currency: "EUR")
        let zone = try #require(TimeZone(identifier: "UTC"))
        #expect(
            TripLog.table([trip], in: zone) == """
                ended,distance_km,duration_min,arrived,route,cost,currency
                1970-01-01T00:00:00Z,1.23,1.5,yes,"'=\u{301}SUM(""A1"")",0.62,EUR

                """)
    }

    /// The words are those of the phone. They are looked at in English only.
    @Test(.enabled(if: shownLanguage == "en")) func theCountChoosesTheWords() {
        #expect(counted("trips_in_days", 1, with: 7, 1, "2 km") == "Last 7 days: 1 trip · 2 km")
        #expect(counted("trips_total", 3, with: 3, "9 km") == "3 trips · 9 km")
        #expect(counted("turns", 1) == "1 turn")
    }

    @Test func drivingWritesTheHistoryAndASimulationDoesNot() async throws {
        let positions = NoPositions()
        let model = try corner.model(positions: positions)
        await model.open(file: try corner.file(meters: 1000))
        func drive(_ steps: Int) async throws {
            for step in 0...steps {
                positions.give(
                    Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), speedMps: 11, bearingDeg: 0,
                    at: corner.clock.step())
                try await Task.sleep(for: .milliseconds(1))
            }
        }
        await model.go()
        try await drive(40)
        model.stop()
        #expect(model.trips.trips.map(\.arrived) == [false])
        #expect(model.trips.parkHere != nil)
        await model.go()
        #expect(model.trips.parkHere == nil)
        try await drive(100)
        #expect(model.arrived != nil)
        #expect(model.trips.trips.map(\.arrived) == [true, false])
        let parked = try #require(model.trips.parked)
        #expect(parked.meters(to: Point(lat: 48.859, lng: 2.35)) < 60)
        model.closeArrival()
        corner.clock.run()
        model.simulate()
        while model.driving { try await Task.sleep(for: .milliseconds(5)) }
        #expect(model.arrived != nil)
        #expect(model.trips.trips.count == 2 && model.trips.parked == parked)
    }
}
