import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// The map services and the place search, as a list needs them.
private final class Listed: Sendable {
    struct State {
        var asked: [String] = []
        var down = false
        var noRoutes = false
        /// What happens while the map services look.
        var meanwhile: (@Sendable () async -> Void)?
        var places = #"{"amenity":"fuel","name":"Blue Pump","opening_hours":"24/7"}"#
    }
    let state = OSAllocatedUnfairLock(initialState: State())

    var asked: [String] { state.withLock(\.asked) }
    func fails(_ down: Bool) { state.withLock { $0.down = down } }

    /// What stands 20 m beside the line, 200 m and 300 m along it.
    private func places(_ tags: String) -> String {
        let nodes = [48.8518, 48.8527].enumerated().map { at, lat in
            #"{"type":"node","id":\#(at + 1),"lat":\#(lat),"lon":2.3503,"tags":\#(tags)}"#
        }
        return #"{"version":0.6,"elements":[\#(nodes.joined(separator: ","))]}"#
    }

    var service: RoadService {
        RoadService(between: 0) { [self] request in
            let question = request.url?.lastPathComponent ?? ""
            let (down, noRoutes, tags) = state.withLock { state in
                state.asked.append(question)
                return (state.down, state.noRoutes, state.places)
            }
            if question == "interpreter" { await state.withLock(\.meanwhile)?() }
            switch question {
            case "interpreter": return down ? (Data(), 504) : (Data(places(tags).utf8), 200)
            case "reverse":
                return (
                    Data(
                        """
                        {"features":[{"type":"Feature","geometry":{"type":"Point","coordinates":[2.3505,48.869]},
                        "properties":{"osm_key":"amenity","osm_value":"parking","name":"Museum Garage"}}]}
                        """.utf8), 200
                )
            case "route", "optimized_route":
                return noRoutes ? (Data(#"{"error_code":442}"#.utf8), 400) : (Data(Services.twoWays.utf8), 200)
            default: return (Data(#"{"features":[]}"#.utf8), 200)
            }
        }
    }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct NearbyTests {
    private let corner = Corner()
    private let listed = Listed()
    private let museum = FoundPlace(
        name: "Museum", detail: "", point: Point(lat: 48.8702, lng: 2.3503), awayM: nil, isStreet: false,
        approximate: false)

    private func model() throws -> DriveModel {
        let settings = corner.settings
        settings.lookups = false
        let positions = NoPositions()
        positions.place = Point(lat: 48.85, lng: 2.35)
        return try corner.model(settings, positions: positions, service: listed.service)
    }

    private func look(_ model: DriveModel, for target: NearbyTarget) async -> [NearbyPlace]? {
        model.lookNearby(for: target)
        await model.nearby.ended()
        guard case .found(let found) = model.nearby.stage else { return nil }
        return found.places
    }

    @Test func theFuelAlongARouteIsListedInItsOrderAndKept() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        #expect(model.nearbyTargets == [.fuel, .charging, .parking, .food, .rest])
        let places = try #require(await look(model, for: .fuel))
        #expect(places.map { Int(($0.distanceM / 100).rounded()) } == [2, 3])
        guard case .found(let found) = model.nearby.stage else { throw CancellationError() }
        #expect(found.open[places[0].position] == true)
        #expect(listed.asked.count(where: { $0 == "interpreter" }) == 1)

        // With no network it is still there, and a week later it is not.
        listed.fails(true)
        let again = try self.model()
        await again.start()
        await again.open(try #require(again.routes.first))
        #expect(await look(again, for: .fuel) == places)
        again.clock = { Date() + 8 * 86_400 }
        again.nearby.close()
        #expect(await look(again, for: .fuel) == nil)
        #expect(again.nearby.stage == .failed)
    }

    @Test func onlyChargersTheCarCanUseAreListed() async throws {
        listed.state.withLock { $0.places = #"{"amenity":"charging_station","socket:chademo":"1"}"# }
        let model = try model()
        await model.open(file: try corner.file())
        #expect(await look(model, for: .charging)?.count == 2)
        model.settings.electricCar.on = true
        model.settings.electricCar.plugs = [.ccs2]
        model.nearby.close()
        #expect(await look(model, for: .charging) == [])
        // A car whose plugs were not said can use any.
        model.settings.electricCar.plugs = []
        model.nearby.close()
        #expect(await look(model, for: .charging)?.count == 2)
    }

    @Test func aListOfChargersFollowsTheCar() async throws {
        listed.state.withLock { $0.places = #"{"amenity":"charging_station","socket:chademo":"1"}"# }
        let model = try model()
        model.settings.electricCar.on = true
        model.settings.electricCar.plugs = [.chademo]
        await model.open(file: try corner.file())
        model.lookNearby(for: .charging)
        model.settings.electricCar.plugs = [.ccs2]
        while model.nearby.needs != model.settings.electricCar.needs { try await Task.sleep(for: .milliseconds(1)) }
        await model.nearby.ended()
        guard case .found(let found) = model.nearby.stage else { throw CancellationError() }
        #expect(found.places.isEmpty)
    }

    @Test func aListIsNeverOfAnotherRoute() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        let places = try #require(await look(model, for: .fuel))
        model.nearby.show(places[0])
        #expect(model.pinned == [places[0].position])
        await model.open(file: try corner.file("other", meters: 500))
        #expect(model.pinned.isEmpty && model.shownNearby == nil)
    }

    /// The route was changed while its list was on the way: the list is of the line of before.
    @Test func aListOfALineThatChangedIsNotKept() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        let id = try #require(model.routes.first?.id)
        listed.state.withLock { $0.meanwhile = { await model.nearby.forget(id) } }
        _ = await look(model, for: .fuel)
        listed.state.withLock { $0.meanwhile = nil }
        model.nearby.close()
        _ = await look(model, for: .fuel)
        #expect(listed.asked.count(where: { $0 == "interpreter" }) == 2)
    }

    @Test func aListIsGoneWithItsRoute() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        model.offerNearby()
        #expect(model.shownNearby != nil)
        model.closeRoute()
        #expect(model.shownNearby == nil)
    }

    @Test func aTripEndsAtTheCarParkAndStaysForThePlace() async throws {
        listed.fails(true)
        let model = try model()
        await model.routes(to: museum)
        #expect(model.nearbyTargets.contains(.destination) && !model.nearbyTargets.contains(.parking))
        // No map service answers, so the place search does.
        let lots = try #require(await look(model, for: .destination))
        #expect(lots.map(\.name) == ["Museum Garage"])
        model.nearby.show(lots[0])
        #expect(model.pinned == [lots[0].position, museum.point])
        await model.park(at: lots[0])
        #expect(model.plan?.destination.name == "Museum Garage" && model.plan?.parksFor == museum)
        #expect(model.pinned.isEmpty)
        // The next list is around the museum too, and not around the car park.
        let others = try #require(await look(model, for: .destination))
        model.nearby.show(others[0])
        #expect(model.pinned.last == museum.point)

        // So it is for the trip, and once the route is opened again.
        await model.go()
        #expect(model.driving && model.pinned.isEmpty)
        let along = try #require(await look(model, for: .destination))
        model.nearby.show(along[0])
        model.stop()
        #expect(model.pinned.isEmpty)
        let kept = try #require(model.routes.first)
        model.closeRoute()
        await model.open(kept)
        let later = try #require(await look(model, for: .destination))
        model.nearby.show(later[0])
        #expect(model.pinned.last == museum.point)
    }

    @Test func withNoWayToTheCarParkTheRouteStaysAsItWas() async throws {
        let model = try model()
        await model.routes(to: museum)
        listed.fails(true)
        let lots = try #require(await look(model, for: .destination))
        model.nearby.show(lots[0])
        let (plan, ways) = (model.plan, model.planner.ways.count)
        listed.state.withLock { $0.noRoutes = true }
        await model.park(at: lots[0])
        #expect(model.problem != nil)
        #expect(model.plan == plan && model.planner.ways.count == ways)
        #expect(model.mayPark && model.pinned.first == lots[0].position)
    }

    /// One way and back are two routes, and the line driven from its end has other places ahead.
    @Test func aListIsKeptForItsOwnDirectionAndFromWhereItWasAsked() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        _ = await look(model, for: .fuel)
        await model.turnAround()
        #expect(model.nearby.target == nil)
        let back = try #require(await look(model, for: .fuel))
        #expect(back.map { Int(($0.distanceM / 100).rounded()) } == [1, 2])
        #expect(listed.asked.count(where: { $0 == "interpreter" }) == 2)
        let kept = try #require(model.routes.first)
        await model.delete(kept)
        let lists = try FileManager.default.contentsOfDirectory(atPath: corner.folder.appending(path: "lists").path)
        #expect(lists.isEmpty)
    }

    @Test func aListAskedForTwiceIsAskedOfTheServiceOnce() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        model.lookNearby(for: .fuel)
        model.lookNearby(for: .fuel)
        await model.nearby.ended()
        #expect(listed.asked.count(where: { $0 == "interpreter" }) == 1)
    }

    @Test func aPlaceOnTheWayBecomesAStop() async throws {
        let model = try model()
        await model.routes(to: museum)
        let places = try #require(await look(model, for: .fuel))
        await model.stop(at: places[0])
        #expect(model.plan?.stops.map(\.name) == ["Blue Pump"])
        #expect(model.nearby.target == nil)
    }

    @Test func aRouteThatWasBroughtKeepsItsEnd() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        listed.state.withLock { $0.places = #"{"amenity":"parking"}"# }
        let places = try #require(await look(model, for: .parking))
        #expect(!places.isEmpty && !model.mayPark)
        await model.park(at: places[0])
        #expect(model.plan == nil && model.route?.calculated == false)
    }
}
