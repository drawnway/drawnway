import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// The battery of an electric car on a route of 2 km straight north, with a charger 1 km along it.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct ElectricTests {
    private let corner = Corner()
    private let positions = NoPositions()
    private let asked = OSAllocatedUnfairLock(initialState: [String]())

    private nonisolated static let charger = """
        {"elements":[{"type":"node","id":1,"lat":48.859,"lon":2.3503,"tags":{"amenity":"charging_station",
        "name":"Blue Plug","socket:type2_combo":"2","socket:type2_combo:output":"50 kW"}}]}
        """
    private nonisolated static let way = """
        {"trip":{"legs":[{"shape":"\(Services.shape([(48.8518, 2.348), (48.859, 2.3503)]))",
        "summary":{"time":60,"length":0.8}}],"summary":{"time":60,"length":0.8}}}
        """

    /// A battery so small that it gets to the charger and not to the end. The use is the most that can be typed.
    private func settings(kwh: Double = 2, percent: Int = 80) -> Settings {
        let settings = corner.settings
        settings.electricCar.on = true
        settings.electricCar.measures = [.capacity: kwh, .consumption: 100, .power: 50]
        settings.chargePercent = percent
        return settings
    }

    private func model(_ settings: Settings, held: Gate? = nil, heights: String? = nil) throws -> DriveModel {
        try corner.model(
            settings, positions: positions,
            service: RoadService(between: 0) { [asked] request in
                let question = request.url?.lastPathComponent ?? ""
                let body = String(decoding: request.httpBody ?? Data(), as: UTF8.self)
                asked.withLock { $0.append("\(question) \(body)") }
                await held?.pass()
                switch question {
                case "interpreter": return (Data(Self.charger.utf8), 200)
                case "route": return (Data(Self.way.utf8), 200)
                case "height": return heights.map { (Data($0.utf8), 200) } ?? (Data(), 500)
                default: return (Data(), 500)
                }
            })
    }

    private func drive(_ model: DriveModel, to meters: Double = 200) async throws {
        await model.open(file: try corner.file(meters: 2000))
        await model.go()
        for at in stride(from: 0, through: meters, by: 10) {
            positions.give(Point(lat: 48.85 + at / 111_195, lng: 2.35), at: corner.clock.step())
            try await Task.sleep(for: .milliseconds(1))
            await model.electric.ended()
        }
    }

    @Test func aCarWithANumberMissingHasNoBattery() {
        var car = ElectricCar()
        car.on = true
        car.measures = [.capacity: 60, .consumption: 15]
        #expect(car.battery(80) == nil && car.missing == [.power])
        car.measures[.power] = 100
        #expect(car.battery(80)?.nowPercent == 80)
        car.on = false
        #expect(car.battery(80) == nil)
    }

    @Test func onlyTheLastTripsAreLearnedFrom() {
        var car = ElectricCar()
        for trip in 0..<15 { car.learn(Double(trip)) }
        #expect(car.learned == (5..<15).map(Double.init))
        #expect(car.isSameCar(as: ElectricCar()))
    }

    @Test func theCarIsKept() {
        let kept = settings()
        kept.electricCar.plugs = [.ccs2, .nacs]
        kept.electricCar.leastKw = 22
        let store = UserDefaults(suiteName: corner.folder.lastPathComponent) ?? .standard
        #expect(Settings(store: store).electricCar == kept.electricCar)
        #expect(Settings(store: store).electricCar.needs.plugs == [.ccs2, .nacs])
    }

    @Test func beforeLeavingTheDriverSeesWhetherTheBatteryLastsAndWhereToCharge() async throws {
        let model = try model(settings())
        await model.open(file: try corner.file(meters: 2000))
        await model.electric.ended()
        let plan = try #require(model.electric.plan)
        #expect(plan.arrivePercent == nil && plan.reachM > 0 && plan.reachM < 2000)
        #expect(!model.electric.knowsChargers)
        model.electric.findChargers()
        await model.electric.ended()
        await model.electric.ended()
        #expect(model.electric.knowsChargers && model.electric.plan?.stops.first?.place.name == "Blue Plug")
        // Without the stop it would not arrive, so the stop is told of first.
        #expect(model.electric.lines(.metric).first == L("electric_note_text", "Blue Plug"))
        // With more in it, it lasts.
        model.settings.electricCar.measures[.capacity] = 60
        await model.electric.ended()
        #expect((model.electric.plan?.arrivePercent ?? 0) > 40)
    }

    @Test func onTheWayTheDriverIsLedToAChargerAndTheLineStays() async throws {
        let model = try model(settings())
        try await drive(model)
        let line = model.route?.info.geometry
        #expect((model.electric.live?.nowPercent ?? 100) < 80)
        #expect(model.electric.live?.arrivePercent == nil || model.electric.live?.short == true)
        model.electric.go()
        await model.electric.ended()
        #expect(model.electric.target?.name == "Blue Plug" && model.electric.heading != .line)
        await model.wayBack.ended()
        // Still on the line: it goes by the charger, and nothing went wrong.
        #expect(model.wayBack.path.isEmpty && model.wayBack.problem == nil)
        for away in stride(from: 0, through: 150, by: 10) {
            positions.give(Point(lat: 48.8518, lng: 2.35 - Double(away) / 73_000), at: corner.clock.step())
            try await Task.sleep(for: .milliseconds(1))
            await model.wayBack.ended()
        }
        #expect(model.wayBack.path.last?.lng == 2.3503)
        #expect(model.route?.info.geometry == line)

        model.electric.set(80)
        #expect(model.electric.live?.nowPercent == 80 && model.electric.percent == 80)
        // It is broken, and there is no other.
        model.electric.taken()
        #expect(model.electric.none && model.electric.heading == .nowhere)
        // The way to it is not followed any more.
        #expect(model.drive?.wayBack == false)
        model.electric.back()
        #expect(model.electric.heading == .line)
        model.stop()
        #expect(model.electric.live == nil && model.electric.target == nil)
    }

    @Test func atTheEndTheUseOfTheCarIsLearned() async throws {
        let model = try model(settings(kwh: 20, percent: 80))
        try await drive(model, to: 2100)
        #expect(!model.driving)
        let estimate = try #require(model.electric.arrivedPercent)
        model.electric.learnt(estimate - 5)
        #expect(model.electric.percent == estimate - 5 && model.electric.arrivedPercent == nil)
        #expect(model.settings.electricCar.learned.count == 1 && (model.settings.electricCar.learned.first ?? 0) > 1)
    }

    @Test func aSimulationDrivesNoBatteryDown() async throws {
        let model = try model(settings())
        await model.open(file: try corner.file(meters: 2000))
        model.simulate()
        while model.driving, (model.electric.live?.nowPercent ?? 100) >= 80 {
            try await Task.sleep(for: .milliseconds(1))
        }
        #expect(model.driving && model.electric.percent == 80)
        model.stop()
        #expect(model.electric.percent == 80)
    }

    @Test func aWayAskedForAnewTakesThePlaceOfTheOneStillAskedFor() async throws {
        let held = Gate()
        let model = try model(settings(), held: held)
        try await drive(model)
        model.electric.go()
        await model.electric.ended()
        for away in stride(from: 0, through: 150, by: 10) {
            positions.give(Point(lat: 48.8518, lng: 2.35 - Double(away) / 73_000), at: corner.clock.step())
            try await Task.sleep(for: .milliseconds(1))
            await model.wayBack.ended()
        }
        await held.close()
        model.electric.back()
        try await held.waited(1)
        model.electric.go()
        try await held.waited(2)
        #expect(model.electric.target?.name == "Blue Plug" && model.wayBack.asking)
        await held.open()
        await model.wayBack.ended()
        #expect(asked.withLock { $0.last { $0.hasPrefix("route") } }?.contains("2.3503") == true)
        #expect(model.wayBack.path.last?.lng == 2.3503)
    }

    @Test func chargersFoundAfterLeavingAreKnownOnTheWay() async throws {
        let held = Gate()
        await held.close()
        let model = try model(settings(), held: held)
        await model.open(file: try corner.file(meters: 2000))
        model.electric.findChargers()
        try await held.waited(1)
        await model.go()
        for at in stride(from: 0.0, through: 200, by: 10) {
            positions.give(Point(lat: 48.85 + at / 111_195, lng: 2.35), at: corner.clock.step())
            try await Task.sleep(for: .milliseconds(1))
        }
        #expect(model.electric.live != nil && model.electric.live?.next == nil)
        await held.open()
        await model.electric.ended()
        #expect(model.electric.live?.next?.place.name == "Blue Plug")
        model.electric.go()
        #expect(model.electric.target?.name == "Blue Plug" && !model.electric.none)
    }

    @Test func aChargerGivenUpStaysSoWithAnotherMeter() async throws {
        let model = try model(settings())
        try await drive(model)
        model.electric.go()
        await model.electric.ended()
        model.electric.taken()
        #expect(model.electric.none)
        // Another reserve makes another meter.
        model.settings.electricCar.reservePercent = 5
        for at in stride(from: 210.0, through: 260, by: 10) {
            positions.give(Point(lat: 48.85 + at / 111_195, lng: 2.35), at: corner.clock.step())
            try await Task.sleep(for: .milliseconds(1))
            await model.electric.ended()
        }
        #expect(model.electric.live != nil && model.electric.live?.next == nil)
        model.stop()
    }

    /// The driver says what the car shows while the chargers are asked for.
    @Test func anAnswerOnItsWayDoesNotUndoWhatTheDriverSaid() async throws {
        let held = Gate()
        let model = try model(settings(kwh: 4), held: held)
        try await drive(model)
        await held.close()
        model.electric.go()
        try await held.waited(1)
        await held.open()
        for percent in [70, 60, 50, 40] {
            model.electric.set(percent)
            await Task.yield()
        }
        await model.electric.ended()
        #expect(model.electric.live?.nowPercent == 40 && model.electric.percent == 40)
        #expect(model.electric.target?.name == "Blue Plug")
        model.stop()
    }

    @Test func hillsCountedAfterLeavingAreOfTheTripToo() async throws {
        let held = Gate()
        await held.close()
        let model = try model(
            settings(kwh: 20), held: held, heights: #"{"range_height":[[0,0],[1000,200],[2000,400]]}"#)
        await model.open(file: try corner.file(meters: 2000))
        model.electric.countHills()
        try await held.waited(1)
        await model.go()
        func go(on meters: ClosedRange<Double>) async throws {
            for at in stride(from: meters.lowerBound, through: meters.upperBound, by: 10) {
                positions.give(Point(lat: 48.85 + at / 111_195, lng: 2.35), at: corner.clock.step())
                try await Task.sleep(for: .milliseconds(1))
            }
        }
        try await go(on: 0...200)
        let (flat, now) = (model.electric.live?.arrivePercent, model.electric.live?.nowPercent)
        await held.open()
        await model.electric.ended()
        try await go(on: 210...260)
        #expect(model.electric.countsHills)
        #expect((model.electric.live?.arrivePercent ?? 100) < (flat ?? 0) - 1)
        // What was used until then still is.
        #expect((model.electric.live?.nowPercent ?? 100) < (now ?? 0))
        model.stop()
    }

    @Test func aTripTakenUpHalfwayIsToldFromThere() async throws {
        let model = try model(settings())
        await model.open(file: try corner.file(meters: 2000))
        await model.go()
        positions.give(Point(lat: 48.85 + 1_500 / 111_195, lng: 2.35), at: corner.clock.step())
        await model.electric.ended()
        #expect((model.electric.live?.alongM ?? 0) > 1_400)
        model.stop()
    }

    @Test func whatIsAskedOfOneRouteIsNotToldOfTheNext() async throws {
        let held = Gate()
        await held.close()
        let model = try model(settings(), held: held)
        await model.open(file: try corner.file(meters: 2000))
        model.electric.countHills()
        model.electric.findChargers()
        try await held.waited(2)
        await model.open(file: try corner.file("other", meters: 300))
        await held.open()
        await model.electric.ended()
        #expect(!model.electric.knowsChargers && !model.electric.countsHills)
        #expect(model.electric.asked == .no && !model.electric.hillsFailed)
    }
}
