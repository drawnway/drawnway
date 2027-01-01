import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// What a trip costs: a price for each kilometer, the tolls on the way and how it is split.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct CostTests {
    private let corner = Corner()

    @Test(arguments: [
        ("0.85", Units.metric, Int64(850_000)), ("0,85", .metric, 850_000), (" 1 ", .metric, 1_000_000),
        ("1000", .metric, 1_000_000_000), ("1.609344", .imperial, 1_000_000),
    ])
    func aPriceOfADistanceIsReadAsItIsTyped(_ typed: String, _ units: Units, _ micros: Int64) {
        #expect(Costs.perKm(typed, units) == micros)
    }

    @Test(arguments: ["", ".", "0", "-1", "1e3", "1.2.3", "1000.01", "99999999999999999999", "abc", "0.0000001"])
    func whatIsNoPriceIsRefused(_ typed: String) { #expect(Costs.perKm(typed, .metric) == nil) }

    @Test func numbersAreReadInTheDigitsOfAnyKeyboard() {
        #expect(Costs.typed("\u{664}\u{66B}\u{665}") == Decimal(string: "4.5"))
        #expect(Int("\u{663}\u{660}".withPlainDigits) == 30)
        // A sign that stands for a number and is no digit stays what it is.
        #expect("\u{4E07}½a1".withPlainDigits == "\u{4E07}½a1")
    }

    @Test func aPricePerMileIsShownAsItWasTyped() throws {
        let micros = try #require(Costs.perKm("0.67", .imperial))
        #expect(Costs.text(perKm: micros, .imperial) == "0.67")
        #expect(Costs.text(perKm: micros, .metric) == "0.42")
    }

    @Test func theUseOfFuelMakesACostInEveryWayItIsTold() {
        #expect(FuelUse.litersPer100Km.perKm(use: 8, price: 6) == 480_000)
        #expect(FuelUse.kmPerLiter.perKm(use: 12, price: 6) == 500_000)
        #expect(FuelUse.kwhPer100Km.perKm(use: 15, price: 1) == 150_000)
        #expect(FuelUse.mpgUs.perKm(use: 30, price: 3) == 62_137)
        #expect(FuelUse.mpgUk.perKm(use: 40, price: 1.4) == 98_868)
        #expect(FuelUse.kmPerLiter.perKm(use: 0, price: 6) == nil)
        #expect(FuelUse.usual(electric: false, country: "BR") == .kmPerLiter)
        #expect(FuelUse.usual(electric: true, country: "US") == .kwhPer100Km)
        #expect(FuelUse.usual(electric: false, country: nil) == .litersPer100Km)
    }

    @Test func aSplitLosesNoCent() {
        #expect(Costs.shares(of: 10, people: 3) == [Decimal(334) / 100, Decimal(333) / 100, Decimal(333) / 100])
        for people in 2...9 {
            #expect(Costs.shares(of: Decimal(12_345) / 100, people: people).reduce(0, +) == Decimal(12_345) / 100)
        }
    }

    @Test func aPricePaidAgainAtAPlazaTakesThePlaceOfTheOneBefore() {
        var tolls = PaidTolls()
        let plaza = Point(lat: 48.86, lng: 2.35)
        tolls.pay(TollSum(amount: 5, currency: "EUR"), at: plaza)
        tolls.pay(TollSum(amount: 7, currency: "EUR"), at: Point(lat: 48.861, lng: 2.35))
        #expect(tolls.all.map(\.price.amount) == [7])
        tolls.pay(TollSum(amount: 2, currency: "EUR"), at: Point(lat: 48.9, lng: 2.35))
        #expect(tolls.all.count == 2)
        tolls.pay(nil, at: plaza)
        #expect(tolls.all.map(\.price.amount) == [2])
        for at in 0..<PaidTolls.most + 5 {
            tolls.pay(TollSum(amount: Double(at), currency: "EUR"), at: Point(lat: 0, lng: Double(at) / 10))
        }
        #expect(tolls.all.count == PaidTolls.most && tolls.all.last?.price.amount == Double(PaidTolls.most + 4))
    }

    @Test func onlyAWayWithNoTollIsSurelyTheCheapest() {
        func way(_ meters: Double, toll: Bool) -> WayCost {
            let choice = RoadChoice(
                gpx: Data(), line: [], timeS: 60, lengthM: meters, hasToll: toll, hasHighway: false, stillAlong: [])
            return WayCost(choice, perKm: 1_000_000, currency: "EUR")
        }
        #expect(WayCost.cheapest([way(5000, toll: false), way(4000, toll: false)]) == 1)
        #expect(WayCost.cheapest([way(5000, toll: false), way(4000, toll: true)]) == nil)
        #expect(WayCost.cheapest([way(4000, toll: false), way(4000, toll: false)]) == nil)
        #expect(WayCost.cheapest([way(4000, toll: false)]) == nil)
    }

    @Test func theTripsOfAMonthAreSummedWithTheirCost() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        func trip(_ month: Int, _ day: Int, perKm: Int64?, in money: String = "EUR") throws -> TripEntry {
            let at = try #require(calendar.date(from: DateComponents(year: 2026, month: month, day: day)))
            return TripEntry(
                id: UUID(), endedAt: at, distanceM: 10_000, durationS: 600, arrived: true, name: nil,
                costPerKmMicros: perKm, currency: money)
        }
        let trips = [
            try trip(7, 20, perKm: 500_000), try trip(7, 1, perKm: nil), try trip(6, 30, perKm: nil),
            try trip(5, 1, perKm: 1_000_000), try trip(4, 1, perKm: 1_000_000),
        ]
        let months = TripMonth.of(trips, calendar: calendar)
        #expect(months.map(\.trips) == [2, 1, 1])
        #expect(
            months.map(\.costs) == [
                [Spent(amount: 5, currency: "EUR")], [], [Spent(amount: 10, currency: "EUR")],
            ])
        // Two moneys make no sum.
        let abroad = [trips[0], try trip(7, 2, perKm: 100_000, in: "BRL"), trips[0]]
        #expect(
            TripEntry.costs(of: abroad) == [Spent(amount: 10, currency: "EUR"), Spent(amount: 1, currency: "BRL")])
        #expect(months.first?.meters == 20_000)
    }

    @Test func aTripIsKeptWithThePriceOfItsDay() async throws {
        let settings = corner.settings
        settings.costPerKmMicros = 500_000
        let positions = NoPositions()
        let model = try corner.model(settings, positions: positions)
        await model.open(file: try corner.file(meters: 2000))
        await model.go()
        for step in 0..<40 {
            positions.give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), at: corner.clock.step())
            try await Task.sleep(for: .milliseconds(1))
        }
        model.stop()
        #expect(model.trips.trips.first?.costPerKmMicros == 500_000)
        #expect(
            TripLog.table(model.trips.trips).hasPrefix("ended,distance_km,duration_min,arrived,route,cost,currency\n"))
    }

    /// Two booths on the way, one of them with a price.
    private nonisolated static let booths = """
        {"elements":[{"type":"node","id":1,"lat":48.855,"lon":2.35,"tags":{"barrier":"toll_booth","charge":"4.50 EUR"}},
        {"type":"node","id":2,"lat":48.862,"lon":2.35,"tags":{"barrier":"toll_booth"}}]}
        """

    @Test func theTollsOfARouteAreToldAndAPricePaidGoesFirst() async throws {
        let settings = corner.settings
        settings.costPerKmMicros = 1_000_000
        let service = RoadService(between: 0) { request in
            request.url?.lastPathComponent == "interpreter" ? (Data(Self.booths.utf8), 200) : (Data(), 500)
        }
        let model = try corner.model(settings, service: service)
        await model.open(file: try corner.file(meters: 2000))
        #expect(model.tolls == nil && model.costLines.contains(L("cost_tolls_unknown")))
        model.askTolls()
        await model.rules.ended()
        #expect(model.tolls?.points == 2 && model.tolls?.priced == 1)
        #expect(model.cost?.unpriced == 1 && model.wholeCost == nil)
        let second = try #require(model.tolls?.plazas.last)
        model.paid(TollSum(amount: 3, currency: "EUR"), at: second.at)
        await model.rules.ended()
        #expect(model.tolls?.priced == 2 && model.tolls?.plazas.last?.own == true)
        // The tolls alone are not what the route costs.
        settings.costPerKmMicros = nil
        #expect(model.cost?.sums.count == 1 && model.wholeCost == nil)
        // Kept for the next time.
        let store = UserDefaults(suiteName: corner.folder.lastPathComponent) ?? .standard
        #expect(Settings(store: store).paidTolls.all.count == 1)
    }

    @Test func whatOnlyTheServicesKnowIsComparedOnceAskedFor() async throws {
        let settings = corner.settings
        settings.unlitCounts = false
        settings.lookups = true
        let highUp = OSAllocatedUnfairLock(initialState: false)
        let service = RoadService(between: 0) { request in
            switch request.url?.lastPathComponent {
            case "interpreter": (Data(Self.booths.utf8), 200)
            case "height" where highUp.withLock({ $0 }):
                (Data(#"{"range_height":[[0,100],[500,140],[1000,120]]}"#.utf8), 200)
            default: (Data(), 500)
            }
        }
        let model = try corner.model(settings, service: service)
        await model.open(file: try corner.file("near", meters: 1000))
        await model.open(file: try corner.file("far", meters: 2000))
        await model.compare(model.routes[0], with: model.routes[1])
        #expect(model.comparing?.rows.map(\.measure) == [.length])
        await model.lookUpCompared()
        // One service did not answer: what the other told is there, and it can be asked again.
        #expect(model.comparing?.asked == .failed && model.comparing?.rows.map(\.measure) == [.length, .tolls])
        #expect(model.comparing?.rows.last?.better == .second)
        highUp.withLock { $0 = true }
        await model.lookUpCompared()
        #expect(model.comparing?.asked == .no && model.comparing?.first.looked.climbM == 40)
        #expect(model.comparing?.isMissing(crossings: false) == false)
        // The roads are only asked for with a yes.
        settings.lookups = false
        await model.compare(model.routes[0], with: model.routes[1])
        await model.lookUpCompared()
        #expect(model.comparing?.rows.map(\.measure) == [.length])
    }

    @Test func whatWasLookedUpForOneComparisonIsNotOfTheNext() async throws {
        let held = Gate()
        let settings = corner.settings
        (settings.unlitCounts, settings.lookups) = (false, true)
        let service = RoadService(between: 0) { _ in
            await held.pass()
            return (Data(Self.booths.utf8), 200)
        }
        let model = try corner.model(settings, service: service)
        await model.open(file: try corner.file("near", meters: 1000))
        await model.open(file: try corner.file("far", meters: 2000))
        // What is asked of an open route is not what is waited for.
        await model.rules.ended()
        await held.close()
        await model.compare(model.routes[0], with: model.routes[1])
        let late = Task { await model.lookUpCompared() }
        try await held.waited(1)
        await model.endComparing()
        await model.compare(model.routes[0], with: model.routes[1])
        await held.open()
        await late.value
        #expect(model.comparing?.asked == .no && model.comparing?.rows.map(\.measure) == [.length])
    }

    @Test func theTollsOfOneRouteAreNotToldOfAnother() async throws {
        let held = Gate()
        await held.close()
        let service = RoadService(between: 0) { request in
            await held.pass()
            return request.url?.lastPathComponent == "interpreter" ? (Data(Self.booths.utf8), 200) : (Data(), 500)
        }
        let model = try corner.model(corner.settings, service: service)
        await model.open(file: try corner.file(meters: 2000))
        model.askTolls()
        try await held.waited(1)
        await model.open(file: try corner.file("other", meters: 300))
        #expect(model.rules.asked == .no)
        await held.open()
        await model.rules.ended()
        #expect(model.rules.asked == .no && (model.tolls?.points ?? 0) == 0)
    }

    @Test func aPriceSetRightWhileTheTollsAreAskedForIsKept() async throws {
        let held = Gate()
        await held.close()
        let service = RoadService(between: 0) { request in
            await held.pass()
            return request.url?.lastPathComponent == "interpreter" ? (Data(Self.booths.utf8), 200) : (Data(), 500)
        }
        let model = try corner.model(corner.settings, service: service)
        await model.open(file: try corner.file(meters: 2000))
        model.askTolls()
        try await held.waited(1)
        // The second plaza of the answer.
        model.paid(TollSum(amount: 3, currency: "EUR"), at: Point(lat: 48.862, lng: 2.35))
        await held.open()
        await model.rules.ended()
        await model.rules.ended()
        #expect(model.tolls?.priced == 2)
        // The price set last is the one that stays.
        for price in [4.0, 5, 6, 7] {
            model.paid(TollSum(amount: price, currency: "EUR"), at: Point(lat: 48.862, lng: 2.35))
        }
        await model.rules.ended()
        #expect(model.tolls?.plazas.last?.price?.amount == 7)
    }

    @Test func aCostWorkedOutIsKeptWhole() {
        #expect(Costs.text(perKm: 62_137, .metric) == "0.06")
        #expect(Costs.perKm("0.06", .metric, worked: 62_137) == 62_137)
        #expect(Costs.perKm("0.07", .metric, worked: 62_137) == 70_000)
        #expect(Costs.perKm("0.00", .metric, worked: 4_000) == 4_000)
        #expect(Costs.perKm("", .metric, worked: 62_137) == nil)
    }

    @Test func aTollThatCannotBeLookedUpSaysSo() async throws {
        let model = try corner.model(corner.settings, service: RoadService(between: 0) { _ in (Data(), 504) })
        await model.open(file: try corner.file(meters: 2000))
        model.askTolls()
        await model.rules.ended()
        #expect(model.rules.asked == .failed && model.tolls == nil)
    }
}
