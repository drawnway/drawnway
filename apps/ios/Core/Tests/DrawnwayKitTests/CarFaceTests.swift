import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

/// What a driver reads on the screen of the car, from the first time to the arrival.
@MainActor @Suite(.timeLimit(.minutes(1)))
struct CarFaceTests {
    private let corner = Corner()
    private let positions = NoPositions()

    private func ready() -> Settings {
        let settings = corner.settings
        settings.agree()
        return settings
    }

    private func give(_ place: Point) async throws {
        positions.give(place, at: corner.clock.step())
        try await Task.sleep(for: .milliseconds(1))
    }

    private func start(_ model: DriveModel) async throws {
        guard case .offer(let offer) = model.carFace else { throw CocoaError(.featureUnsupported) }
        await model.carStart(offer.chosen, of: offer)
    }

    @Test func nothingIsOfferedBeforeTheYesToTheTerms() throws {
        let settings = corner.settings
        let model = try corner.model(settings)
        #expect(model.carFace == .setup(title: L("car_setup_title"), text: L("car_setup_text")))
        settings.agree()
        #expect(model.carFace == .home)
    }

    @Test func aKeptRouteIsOpenedDrivenAndStopped() async throws {
        let model = try corner.model(ready(), positions: positions)
        await model.open(file: try corner.file(name: "To the sea"))
        model.closeRoute()
        await model.carOpen(try #require(model.carRoutes.first).id)
        guard case .offer(let offer) = model.carFace else {
            Issue.record("Not offered: \(model.carFace)")
            return
        }
        #expect(offer.name == "To the sea" && offer.options.count == 1)
        #expect(offer.length.measurement == Measurement(value: 400, unit: .meters))

        try await start(model)
        guard case .driving(let waiting) = model.carFace else {
            Issue.record("Not driving: \(model.carFace)")
            return
        }
        #expect(waiting.step.text == L("waiting_for_gps") && waiting.step.away == nil)
        for step in 0...5 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35)) }
        guard case .driving(let moving) = model.carFace else {
            Issue.record("Not driving: \(model.carFace)")
            return
        }
        #expect(moving.step.text != L("waiting_for_gps") && moving.step.away != nil)
        #expect(try #require(moving.left).amount < 400)

        await model.carStop()
        #expect(!model.driving)
        await model.carClose()
        #expect(model.carFace == .home)
    }

    @Test func leavingTheLineIsSaidBeforeTheNextTurn() async throws {
        let model = try corner.model(ready(), positions: positions)
        await model.open(file: try corner.file())
        try await start(model)
        for step in 0...2 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35)) }
        for step in 3...14 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.354)) }
        guard case .driving(let trip) = model.carFace else {
            Issue.record("Not driving: \(model.carFace)")
            return
        }
        #expect(model.drive?.offRoute == true)
        #expect(trip.step.text == L("off_route"))
        await model.carStop()
    }

    @Test func theWayTheCarShowsIsTheOneDriven() async throws {
        let services = Services()
        let model = try corner.model(ready(), positions: positions, service: services.service)
        positions.place = Point(lat: 48.85, lng: 2.35)
        model.planner.text = "museum"
        await model.search()
        await model.routes(to: try #require(model.planner.found?.first))
        guard case .offer(let offer) = model.carFace else {
            Issue.record("Not offered: \(model.carFace)")
            return
        }
        let other = try #require(offer.options.first { $0.id != offer.chosen })
        // Start is pressed while the one picked is still being read.
        let choosing = Task { await model.carChoose(other.id) }
        await model.carStart(other.id, of: offer)
        await choosing.value
        #expect(model.driving && model.planner.chosen == other.id)
        #expect(model.route?.info.geometry.count == 4)
        model.stop()
    }

    @Test func anotherRouteOpenedOnThePhoneIsNotStartedFromTheCar() async throws {
        let model = try corner.model(ready(), positions: positions)
        await model.open(file: try corner.file("first", name: "To the sea"))
        guard case .offer(let offer) = model.carFace else {
            Issue.record("Not offered: \(model.carFace)")
            return
        }
        let other = try corner.file("second", name: "To the hills", meters: 900)
        let opening = Task { await model.open(file: other) }
        while !model.loading { await Task.yield() }
        await model.carStart(offer.chosen, of: offer)
        await opening.value
        #expect(!model.driving && model.route?.name == "To the hills")
    }

    @Test func startWhileTheSameRouteIsReadAgainStillStarts() async throws {
        let model = try corner.model(ready(), positions: positions)
        await model.open(file: try corner.file())
        guard case .offer(let offer) = model.carFace else {
            Issue.record("Not offered: \(model.carFace)")
            return
        }
        let kept = try #require(model.carRoutes.first)
        let opening = Task { await model.carOpen(kept.id) }
        while !model.loading { await Task.yield() }
        await model.carStart(offer.chosen, of: offer)
        await opening.value
        #expect(model.driving)
        await model.carStop()
    }

    @Test func aRouteTurnedAroundOnThePhoneIsNotStartedFromTheCar() async throws {
        let model = try corner.model(ready(), positions: positions)
        await model.open(file: try corner.file())
        guard case .offer(let offer) = model.carFace else {
            Issue.record("Not offered: \(model.carFace)")
            return
        }
        let turning = Task { await model.turnAround() }
        while !model.loading { await Task.yield() }
        await model.carStart(offer.chosen, of: offer)
        await turning.value
        #expect(!model.driving && model.route?.reversed == true)
    }

    @Test func aWayToAnotherPlaceOfTheSameNameIsNotTheOneOffered() {
        func offer(_ end: Point, more: Int = 0) -> CarOffer {
            CarOffer(
                kept: nil, reversed: false, name: "Museum", end: end,
                options: (0...more).map { .init(id: $0, summary: "", facts: "5 min") }, chosen: 0,
                length: CarLength(2000, .metric))
        }
        let (here, elsewhere) = (Point(lat: 48.87, lng: 2.35), Point(lat: 49.2, lng: 2.35))
        #expect(offer(here, more: 1).still(has: 0, of: offer(here)))
        #expect(!offer(elsewhere).still(has: 0, of: offer(here)))
    }

    @Test func aClosedOfferStaysClosedWhenAWayWasStillBeingRead() async throws {
        let model = try corner.model(ready(), positions: positions)
        await model.open(file: try corner.file())
        let kept = try #require(model.carRoutes.first)
        let opening = Task { await model.carOpen(kept.id) }
        while !model.loading { await Task.yield() }
        await model.carClose()
        await opening.value
        #expect(model.carFace == .home)
    }

    @Test func theExitOfARoundaboutIsToldWithItsStreet() {
        var next = NextTurn(
            sign: .roundabout, roundaboutExit: nil, street: nil, distanceM: 100, then: nil, tricky: nil,
            exitNumber: nil,
            toward: nil, after: [], lanes: [])
        next.roundaboutExit = 3
        next.street = "Rue de Rivoli"
        #expect(next.leadsTo(wayBack: false) == "\(L("banner_roundabout_exit", 3)) · Rue de Rivoli")
        next.street = nil
        next.roundaboutExit = nil
        #expect(next.leadsTo(wayBack: false) == nil)
        #expect(next.leadsTo(wayBack: true) == L("back_to_route"))
    }

    @Test func aWayBackThatIsNotThereIsToldInTheCar() async throws {
        let services = Services(routes: ("{\"error_code\":442}", 400))
        let settings = ready()
        settings.leftRoute = .ask
        let model = try corner.model(settings, positions: positions, service: services.service)
        await model.open(file: try corner.file())
        try await start(model)
        for step in 0...2 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35)) }
        for step in 3...30 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.354)) }
        await model.carWayBack()
        #expect(model.carProblem() == L("way_back_none"))
        #expect(model.carProblem() == nil)
        await model.carStop()
    }

    @Test func aProblemIsToldOnce() async throws {
        let model = try corner.model(ready(), positions: positions)
        let bad = try corner.file("bad")
        try Data("nothing".utf8).write(to: bad)
        await model.open(file: bad)
        #expect(model.carProblem() != nil)
        model.needsSettings = true
        #expect(model.carProblem() == nil && model.problem == nil)
        #expect(!model.needsSettings)
    }
}
