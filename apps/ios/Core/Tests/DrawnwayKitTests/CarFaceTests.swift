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
        positions.give(place)
        // A second of the trip: two positions of one moment are one.
        try await Task.sleep(for: .milliseconds(1))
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

        await model.carStart()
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
        #expect(moving.left.amount < 400)

        model.carStop()
        #expect(!model.driving)
        model.carClose()
        #expect(model.carFace == .home)
    }

    @Test func leavingTheLineIsSaidBeforeTheNextTurn() async throws {
        let model = try corner.model(ready(), positions: positions)
        await model.open(file: try corner.file())
        await model.carStart()
        for step in 0...2 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35)) }
        for step in 3...14 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.354)) }
        guard case .driving(let trip) = model.carFace else {
            Issue.record("Not driving: \(model.carFace)")
            return
        }
        #expect(model.drive?.offRoute == true)
        #expect(trip.step.text == L("off_route"))
        model.carStop()
    }

    @Test func aProblemIsToldOnce() async throws {
        let model = try corner.model(ready(), positions: positions)
        let bad = try corner.file("bad")
        try Data("nothing".utf8).write(to: bad)
        await model.open(file: bad)
        #expect(model.carProblem() != nil)
        #expect(model.carProblem() == nil && model.problem == nil)
    }
}
