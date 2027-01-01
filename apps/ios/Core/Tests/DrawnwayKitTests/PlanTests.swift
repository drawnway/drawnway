import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// A town with a High Street straight to the museum, and a way around it.
actor Town {
    enum Roads {
        case aroundWhenTold, aroundWhenToldTwice, onlyHighStreet, closedWhenTold, none, twoStreets, twoCarriageways
    }

    private(set) var routes: [(path: String, body: String)] = []
    private let roads: Roads

    init(_ roads: Roads = .aroundWhenTold) { self.roads = roads }

    nonisolated var service: RoadService { RoadService(between: 0) { await self.answer($0) } }
    var last: String { routes.last?.body ?? "" }

    func answer(_ request: URLRequest) -> (Data, Int) {
        guard request.httpMethod == "POST" else { return (Data(Self.street.utf8), 200) }
        let body = String(decoding: request.httpBody ?? Data(), as: UTF8.self)
        routes.append((request.url?.lastPathComponent ?? "", body))
        let told = body.contains("exclude_locations") || body.contains("exclude_polygons")
        let noWay = (Data(#"{"error_code":442}"#.utf8), 400)
        switch roads {
        case .none: return noWay
        // Only a point on the far carriageway closes it, and then there is the way around.
        case .twoCarriageways:
            return (Data((body.contains("2.350200") || body.contains("2.3502}") ? Self.around : Self.far).utf8), 200)
        case .twoStreets: return (Data(Self.both.utf8), 200)
        case .closedWhenTold: return told ? noWay : (Data(Self.straight.utf8), 200)
        case .onlyHighStreet: return (Data(Self.straight.utf8), 200)
        case .aroundWhenTold: return (Data((told ? Self.around : Self.straight).utf8), 200)
        case .aroundWhenToldTwice:
            return (Data((routes.count > 1 ? Self.around : Self.straight).utf8), 200)
        }
    }

    private static let street = """
        {"type":"FeatureCollection","features":[{"type":"Feature",
        "geometry":{"type":"Point","coordinates":[2.35,48.86]},"properties":{"name":"High Street",
        "osm_key":"highway","osm_value":"residential","type":"street","city":"Paris"}}]}
        """
    private static let straight = trip([(48.85, 2.35), (48.87, 2.35)], on: "High Street", time: 300)
    private static let around = trip(
        [(48.85, 2.35), (48.85, 2.36), (48.87, 2.36), (48.87, 2.35)], on: "Side Street", time: 420)

    /// The High Street some 15 m to the east, where the cars that go north drive.
    private static let far = trip([(48.85, 2.3502), (48.87, 2.3502)], on: "High Street", time: 300)

    /// The plain way is the High Street, and the service offers a street beside it first.
    private static let both =
        trip([(48.85, 2.352), (48.86, 2.353), (48.87, 2.352)], on: "Side Street", time: 290).dropLast()
        + #","alternates":[\#(straight)]}"#

    private static func trip(_ line: [(Double, Double)], on street: String, time: Int) -> String {
        """
        {"trip":{"legs":[{"shape":"\(Services.shape(line))","summary":{"time":\(time),"length":3},
        "maneuvers":[{"type":1,"street_names":["\(street)"],"begin_shape_index":0,
        "end_shape_index":\(line.count - 1),"length":3,"time":\(time)}]}],"summary":{"time":\(time),"length":3}}}
        """
    }
}

@MainActor
struct PlanTests {
    private let corner = Corner()
    private let museum = FoundPlace(
        name: "Museum", detail: "", point: Point(lat: 48.87, lng: 2.35), awayM: nil, isStreet: false, approximate: false
    )

    private func place(_ name: String, _ lat: Double) -> FoundPlace {
        var place = museum
        place.name = name
        place.point = Point(lat: lat, lng: 2.351)
        return place
    }

    private func model(_ service: RoadService) throws -> DriveModel {
        let positions = NoPositions()
        positions.place = Point(lat: 48.85, lng: 2.35)
        return try corner.model(positions: positions, service: service)
    }

    private func avoidHighStreet(_ model: DriveModel) async throws {
        let street = try #require(try await model.streets("High Street").first)
        if await model.keepOff(street: street) { await model.offerAgain(avoidsMore: true) }
        #expect(model.avoided.entries.map(\.title) == ["High Street"])
    }

    // MARK: Saved places

    @Test func savedPlacesAreThereAgainAndThereIsOneHome() async throws {
        let model = try model(Town().service)
        #expect(model.save(place("Old house", 48.86), as: .home))
        #expect(model.save(place("New house", 48.865), as: .home))
        #expect(model.save(museum) && model.save(museum))
        let again = try self.model(Town().service)
        await again.start()
        #expect(again.saved[.home]?.name == "New house")
        // The one of before stays among the others.
        #expect(again.saved.others.map(\.name) == ["Museum", "Old house"])
        #expect(again.saved[.work] == nil)
        again.forget(try #require(again.saved[.home]))
        #expect(again.saved[.home] == nil)
    }

    @Test func aDamagedListIsToldOfAndNotWrittenOver() async throws {
        let folder = corner.folder.appending(path: "shelf")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        for name in ["places.json", "avoided.list"] { try Data("?".utf8).write(to: folder.appending(path: name)) }
        let model = try model(Town().service)
        await model.start()
        #expect(model.problem != nil)
        #expect(model.save(museum))
        for name in ["places.json.damaged", "avoided.list.damaged"] {
            #expect(try Data(contentsOf: folder.appending(path: name)) == Data("?".utf8))
        }
    }

    // MARK: Streets to avoid

    @Test func aRouteStaysOffAnAvoidedStreet() async throws {
        let town = Town()
        let model = try model(town.service)
        await model.routes(to: museum)
        #expect(model.route?.info.geometry.count == 2)
        // The route on offer is calculated again at once.
        try await avoidHighStreet(model)
        #expect(model.route?.info.geometry.count == 4)
        #expect(model.planner.way?.choice.stillAlong.isEmpty == true)
    }

    @Test func aStretchTheStreetWasNotKnownByIsToldAtTheSecondAsk() async throws {
        let town = Town(.aroundWhenToldTwice)
        let model = try model(town.service)
        try await avoidHighStreet(model)
        await model.routes(to: museum)
        #expect(model.route?.info.geometry.count == 4)
        let asked = await town.routes.map(\.body)
        #expect(asked.count == 2 && asked[0] != asked[1])
    }

    @Test func theDriverIsToldWhenNoRouteIsClearOfTheStreet() async throws {
        let town = Town(.onlyHighStreet)
        let model = try model(town.service)
        try await avoidHighStreet(model)
        await model.routes(to: museum)
        #expect(model.planner.way?.choice.stillAlong.first?.street == "High Street")
        #expect(await town.routes.count <= 3)
    }

    /// The router keeps off some points of it, and can use the rest.
    @Test(arguments: ["High Street", nil])
    func thePartOfAStreetARouteUsesIsTold(_ name: String?) async throws {
        let model = try model(Town(.onlyHighStreet).service)
        let part = [Point(lat: 48.858, lng: 2.35), Point(lat: 48.862, lng: 2.35)]
        try model.avoided.add(.street(points: [], stretch: part, oneWay: false), name: name)
        await model.routes(to: museum)
        #expect(model.planner.way?.enters == [name ?? L("avoided_unnamed_street")])
        // It is near the way also when the route found does not use it, to be let through.
        let way = [Point(lat: 48.85, lng: 2.35), museum.point]
        #expect(model.avoided.near(way, lifted: [], met: []).count == 1)
    }

    @Test(arguments: [(Town.Roads.closedWhenTold, "error_no_road_around"), (.none, "error_no_road")])
    func theListIsBlamedOnlyWhenItIsToBlame(_ roads: Town.Roads, _ text: String) async throws {
        let model = try model(Town(roads).service)
        try await avoidHighStreet(model)
        await model.routes(to: museum)
        #expect(model.problem == L(text))
        #expect(model.route == nil)
    }

    @Test func aStreetSwitchedOffIsNotAvoidedAndIsKept() async throws {
        let town = Town()
        let model = try model(town.service)
        try await avoidHighStreet(model)
        await model.setAvoided(model.avoided.entries[0], on: false)
        let again = try self.model(town.service)
        await again.start()
        #expect(again.avoided.entries.map(\.enabled) == [false])
        await again.routes(to: museum)
        #expect(again.route?.info.geometry.count == 2)
        // Asked for again, it is switched back on and not there twice.
        try await avoidHighStreet(again)
        #expect(again.avoided.entries.map(\.enabled) == [true])
        try await avoidHighStreet(again)
        #expect(again.problem == L("refused_list_already"))
    }

    /// Friday 1 January 2027, at this hour where the phone is.
    private func friday(_ hour: Int) -> Date {
        var parts = DateComponents(year: 2027, month: 1, day: 1, hour: hour)
        parts.timeZone = .current
        return Calendar(identifier: .gregorian).date(from: parts) ?? .distantPast
    }

    @Test(arguments: [(12, 2), (23, 4), (4, 2)])
    func aStreetIsAvoidedOnlyInItsHours(_ hour: Int, _ points: Int) async throws {
        let model = try model(Town().service)
        try await avoidHighStreet(model)
        // From ten on Friday night to five on Saturday.
        let hours = RefusedHours(days: 1 << 4, from: 1320, until: 300)
        await model.setAvoided(model.avoided.entries[0], hours: hours)
        let at = friday(hour)
        model.clock = { at }
        await model.routes(to: museum)
        #expect(model.route?.info.geometry.count == points)
        let again = try self.model(Town().service)
        await again.start()
        #expect(again.avoided.entries.map(\.hours) == [hours])
    }

    @Test func aStreetWhoseHoursBeganSinceIsGoneAroundBeforeTheTripStarts() async throws {
        let model = try model(Town().service)
        try await avoidHighStreet(model)
        await model.setAvoided(model.avoided.entries[0], hours: RefusedHours(days: 1 << 4, from: 1320, until: 300))
        let (noon, night) = (friday(12), friday(23))
        model.clock = { noon }
        await model.routes(to: museum)
        #expect(model.route?.info.geometry.count == 2)
        model.clock = { night }
        await model.go()
        #expect(!model.driving && model.route?.info.geometry.count == 4)
        await model.go()
        #expect(model.driving)
        model.stop()
    }

    /// The route stays open after the arrival, and can be driven again.
    @Test func aStreetWhoseHoursBeganDuringTheTripIsGoneAroundOnTheNext() async throws {
        let positions = NoPositions()
        positions.place = Point(lat: 48.85, lng: 2.35)
        let model = try corner.model(positions: positions, service: Town().service)
        try await avoidHighStreet(model)
        await model.setAvoided(model.avoided.entries[0], hours: RefusedHours(days: 1 << 4, from: 1320, until: 300))
        let (noon, night) = (friday(12), friday(23))
        model.clock = { noon }
        await model.routes(to: museum)
        await model.go()
        for step in 0...225 where model.driving {
            let at = Point(lat: min(48.85 + Double(step) * 0.00009, 48.87), lng: 2.35)
            positions.give(at, speedMps: 10, bearingDeg: 0, at: corner.clock.step())
            try await Task.sleep(for: .milliseconds(1))
        }
        #expect(model.arrived != nil && model.planner.ways.isEmpty)
        model.clock = { night }
        await model.go()
        #expect(!model.driving && model.route?.info.geometry.count == 4)
    }

    /// The core gives the number of a street taken off the list to the next one.
    @Test func whatIsAddedAfterALiftedStreetWasDeletedIsAvoided() async throws {
        let model = try model(Town().service)
        try await avoidHighStreet(model)
        await model.routes(to: museum)
        let street = try #require(model.avoidedHere.first)
        await model.lift(street, true)
        await model.removeAvoided(street)
        try await avoidHighStreet(model)
        #expect(model.avoided.entries.map(\.id) == [street.id])
        #expect(model.route?.info.geometry.count == 4)
    }

    /// The line on the map is made simpler, and leaves out a bend of a few meters.
    @Test func aSpotIsFoundOnTheRoadAndNotOnTheLineOfTheMap() async throws {
        let road = [(48.85, 2.35), (48.85995, 2.35), (48.86, 2.350123), (48.86005, 2.35), (48.87, 2.35)]
        let answer = """
            {"trip":{"legs":[{"shape":"\(Services.shape(road))","summary":{"time":300,"length":2.2}}],
            "summary":{"time":300,"length":2.2}}}
            """
        let options = RouteOptions(style: .shortest, avoidHighways: false, avoidTolls: false, vehicleKind: .car)
        let choice = try #require(
            try roadChoices(answer: Data(answer.utf8), name: "", stops: [], streets: [], options: options).first)
        #expect(choice.line.count == 2)
        let model = try model(Town().service)
        // 18 m from the bend, and 27 m from the line.
        await model.avoid(spot: Point(lat: 48.86, lng: 2.350369))
        #expect(await Avoided.entered(by: choice, of: model.avoided.entries).count == 1)
    }

    @Test func aStreetIsLetThroughOnOneTripOnly() async throws {
        let model = try model(Town().service)
        try await avoidHighStreet(model)
        await model.routes(to: museum)
        let street = try #require(model.avoidedHere.first)
        await model.lift(street, true)
        #expect(model.route?.info.geometry.count == 2)
        #expect(model.planner.way?.avoidedPlace == nil)
        // It stays in sight, to be avoided again.
        #expect(model.avoidedHere == [street] && model.avoided.entries.map(\.enabled) == [true])
        await model.lift(street, false)
        #expect(model.route?.info.geometry.count == 4)
        await model.lift(street, true)
        model.closeRoute()
        await model.routes(to: museum)
        #expect(model.route?.info.geometry.count == 4)
    }

    @Test func whatIsFarFromTheTripIsNotNamedOnIt() async throws {
        let model = try model(Town().service)
        await model.avoid(spot: Point(lat: 40.0, lng: -3.0))
        await model.routes(to: museum)
        #expect(model.avoidedHere.isEmpty)
    }

    @Test func aSpotIsAvoidedToo() async throws {
        let town = Town()
        let model = try model(town.service)
        await model.avoid(spot: Point(lat: 48.86, lng: 2.35))
        await model.routes(to: museum)
        #expect(await town.last.contains("48.86"))
        #expect(model.route?.info.geometry.count == 4)
    }

    @Test func aSpotOnAnAvenueIsKeptOffOnBothCarriageways() async throws {
        let town = Town(.twoCarriageways)
        let model = try model(town.service)
        await model.avoid(spot: Point(lat: 48.86, lng: 2.35))
        await model.routes(to: museum)
        #expect(await town.routes.count == 2)
        #expect(model.route?.info.geometry.count == 4)
        #expect(model.planner.way?.avoidedPlaces == [])
    }

    // MARK: Stops

    @Test func stopsAreAddedMovedAndRemoved() async throws {
        let town = Town()
        let model = try model(town.service)
        await model.routes(to: museum)
        await model.addStop(place("Bakery", 48.855))
        await model.addStop(place("Bank", 48.865))
        #expect(model.planner.plan?.stops.map(\.name) == ["Bakery", "Bank"])
        #expect(await town.last.contains("48.855"))
        await model.moveStop(try #require(model.planner.plan?.stops.last?.id), by: -1)
        #expect(model.planner.plan?.stops.map(\.name) == ["Bank", "Bakery"])
        let asked = await town.routes.count
        // There is nothing before the first.
        await model.moveStop(try #require(model.planner.plan?.stops.first?.id), by: -1)
        #expect(await town.routes.count == asked)
        await model.removeStop(try #require(model.planner.plan?.stops.first?.id))
        #expect(model.planner.plan?.stops.map(\.name) == ["Bakery"])
        await model.putStopsInBestOrder()
        #expect(await town.routes.last?.path == "optimized_route")
        #expect(model.planner.plan?.stops.map(\.name) == ["Bakery"])
    }

    @Test func aStopWithNoRoadLeavesTheRouteAsItWas() async throws {
        let services = Services()
        let model = try model(services.service)
        await model.routes(to: museum)
        let before = model.route
        await services.send(#"{"trip":{}}"#)
        await model.addStop(place("Island", 48.9))
        #expect(model.problem != nil)
        #expect(model.planner.plan?.stops.isEmpty == true)
        #expect(model.planner.ways.count == 2 && model.route == before)
    }

    // MARK: While something else is calculated

    /// Answers that wait for the test to let them go.
    private func held(_ services: Services) async -> () -> Void {
        let (opens, open) = AsyncStream.makeStream(of: Void.self)
        let gate = Task { for await _ in opens { break } }
        await services.before { request in if request.httpMethod == "POST" { await gate.value } }
        return { open.yield() }
    }

    private func asked(_ services: Services, _ count: Int) async throws {
        while await services.asked.count < count { try await Task.sleep(for: .milliseconds(1)) }
    }

    private func bodies(_ services: Services) async -> [String] {
        await services.asked.compactMap(\.httpBody).map { String(decoding: $0, as: UTF8.self) }
    }

    @Test(.timeLimit(.minutes(1))) func aTripDoesNotStartWithoutTheStopJustAdded() async throws {
        let services = Services()
        let model = try model(services.service)
        await model.routes(to: museum)
        let letGo = await held(services)
        let adding = Task { await model.addStop(place("Bakery", 48.855)) }
        try await asked(services, 2)
        await model.go()
        model.simulate()
        #expect(!model.driving)
        letGo()
        await adding.value
        #expect(!model.busy)
        await model.go()
        #expect(model.driving)
        model.stop()
    }

    @Test(.timeLimit(.minutes(1))) func aSecondStopDoesNotDropTheFirst() async throws {
        let services = Services()
        let model = try model(services.service)
        await model.routes(to: museum)
        let letGo = await held(services)
        let first = Task { await model.addStop(place("Bakery", 48.855)) }
        try await asked(services, 2)
        let second = Task { await model.addStop(place("Bank", 48.865)) }
        while model.plan?.stops.count != 2 { try await Task.sleep(for: .milliseconds(1)) }
        letGo()
        await first.value
        await second.value
        #expect(model.planner.plan?.stops.map(\.name) == ["Bakery", "Bank"])
    }

    @Test(.timeLimit(.minutes(1))) func aSearchDoesNotCallOffAStop() async throws {
        let services = Services()
        let model = try model(services.service)
        await model.routes(to: museum)
        let letGo = await held(services)
        let adding = Task { await model.addStop(place("Bakery", 48.855)) }
        try await asked(services, 2)
        model.planner.text = "museum"
        await model.search()
        letGo()
        await adding.value
        #expect(model.planner.plan?.stops.map(\.name) == ["Bakery"])
    }

    @Test(.timeLimit(.minutes(1))) func aSpotAvoidedDuringTheFirstCalculationCounts() async throws {
        let services = Services()
        let model = try model(services.service)
        let letGo = await held(services)
        let going = Task { await model.routes(to: museum) }
        try await asked(services, 1)
        let avoiding = Task { await model.avoid(spot: Point(lat: 48.86, lng: 2.35)) }
        while model.avoided.entries.isEmpty { try await Task.sleep(for: .milliseconds(1)) }
        letGo()
        await going.value
        await avoiding.value
        #expect(await bodies(services).last?.contains("48.86") == true)
        #expect(model.route != nil && !model.busy)
    }

    @Test func aRouteThatCannotStayOffANewSpotIsNotOfferedAnyMore() async throws {
        let model = try model(Town(.closedWhenTold).service)
        await model.routes(to: museum)
        #expect(model.route != nil)
        await model.avoid(spot: Point(lat: 48.86, lng: 2.35))
        #expect(model.problem == L("error_no_road_around"))
        #expect(model.route == nil && model.planner.ways.isEmpty)
    }

    @Test(.timeLimit(.minutes(1))) func aTripDoesNotStartWhileTheStreetToAvoidIsLookedUp() async throws {
        let services = Services()
        let model = try model(services.service)
        await model.routes(to: museum)
        let (opens, open) = AsyncStream.makeStream(of: Void.self)
        let gate = Task { for await _ in opens { break } }
        await services.before { _ in await gate.value }
        var street = place("High Street", 48.86)
        street.isStreet = true
        let keeping = Task { [street] in await model.keepOff(street: street) }
        try await asked(services, 2)
        await model.go()
        #expect(!model.driving)
        open.yield()
        #expect(await keeping.value)
        // The routes are still those of before.
        await model.go()
        #expect(!model.driving)
        await model.offerAgain(avoidsMore: true)
        #expect(!model.busy)
    }

    @Test func aRouteThroughANewSpotIsNotOfferedWhenThePhoneLostItsPlace() async throws {
        let positions = NoPositions()
        positions.place = Point(lat: 48.85, lng: 2.35)
        let model = try corner.model(positions: positions, service: Town().service)
        await model.routes(to: museum)
        #expect(model.route != nil)
        positions.place = nil
        await model.avoid(spot: Point(lat: 48.86, lng: 2.35))
        #expect(model.problem == L("error_no_position"))
        #expect(model.route == nil)
    }

    /// The last change may be another one: the route still goes through the spot.
    @Test(.timeLimit(.minutes(1))) func aRouteThroughANewSpotIsNotOfferedAfterAnotherChangeFails() async throws {
        let services = Services()
        let model = try model(services.service)
        await model.avoid(spot: Point(lat: 48.9, lng: 2.4))
        let other = try #require(model.avoided.entries.first)
        await model.routes(to: museum)
        let letGo = await held(services)
        let avoiding = Task { await model.avoid(spot: Point(lat: 48.86, lng: 2.35)) }
        try await asked(services, 2)
        let changing = Task { await model.setAvoided(other, on: false) }
        while model.avoided.entries.contains(where: { $0.id == other.id && $0.enabled }) {
            try await Task.sleep(for: .milliseconds(1))
        }
        await services.send("?")
        letGo()
        await avoiding.value
        await changing.value
        #expect(model.route == nil)
    }

    @Test(.timeLimit(.minutes(1))) func aRouteClosedWhileItOpensStaysClosed() async throws {
        let model = try model(Town().service)
        let file = try corner.file()
        let opening = Task { await model.open(file: file) }
        while !model.loading { await Task.yield() }
        model.closeRoute()
        await opening.value
        #expect(model.route == nil)
    }

    @Test func aStreetWhosePointsComeInAnotherOrderIsTheSame() throws {
        let model = try model(Town().service)
        let (one, other) = (Point(lat: 48.85, lng: 2.35), Point(lat: 48.86, lng: 2.35))
        try model.avoided.add(.street(points: [one, other], stretch: nil, oneWay: false), name: "High Street")
        #expect(throws: AvoidTrouble.already) {
            try model.avoided.add(.street(points: [other, one], stretch: nil, oneWay: false), name: "High Street")
        }
    }

    @Test func aPlaceWithALongNameIsSavedOnce() throws {
        let model = try model(Town().service)
        let long = place(String(repeating: "a", count: 100), 48.86)
        #expect(model.save(long) && model.save(long))
        #expect(model.saved.others.count == 1)
    }

    @Test func aListThatCannotBeReadIsNotWrittenOver() async throws {
        // A folder in its place: it is there, and no file.
        let file = corner.folder.appending(path: "shelf/places.json")
        try FileManager.default.createDirectory(at: file, withIntermediateDirectories: true)
        let model = try model(Town().service)
        await model.start()
        #expect(model.problem == L("saved_places_lost"))
        #expect(!model.save(museum))
        #expect(model.saved.all.isEmpty)
    }

    // MARK: Marked on the map

    private func marking(
        _ kind: Marking.Kind, _ service: RoadService, _ places: [(Double, Double)]
    ) async throws -> DriveModel {
        let model = try model(service)
        model.mark(kind)
        for (lat, lng) in places { model.touch(Point(lat: lat, lng: lng)) }
        await model.marker?.ended()
        return model
    }

    @Test func aStretchMarkedOnTheMapIsKeptWithTheNameOfItsRoad() async throws {
        let town = Town()
        let model = try await marking(.stretch, town.service, [(48.85, 2.35), (48.87, 2.35)])
        // The router answers with names only when it is asked for the turns.
        #expect(await town.last.contains("\"directions_type\":\"maneuvers\""))
        #expect(model.marker?.part?.line.count ?? 0 > 1)
        await model.keepMarked()
        #expect(model.marker == nil && model.notice == L("refused_list_saved"))
        let entry = try #require(model.avoided.entries.first)
        guard case .street(_, .some, false) = entry.place else {
            Issue.record("not a stretch: \(entry)")
            return
        }
        #expect(entry.title == "High Street")
    }

    @Test func aRouteIsAskedOffAMarkedStretch() async throws {
        let town = Town()
        let model = try await marking(.stretch, town.service, [(48.855, 2.35), (48.865, 2.35)])
        await model.keepMarked()
        await model.routes(to: museum)
        #expect(await town.last.contains("exclude_locations"))
        #expect(model.planner.ways.map(\.choice.timeS) == [420])
    }

    @Test func aThirdTouchBeginsAnotherStretchAndTheOneOfBeforeIsNotKept() async throws {
        let model = try await marking(.stretch, Town().service, [(48.85, 2.35), (48.87, 2.35)])
        #expect(model.marker?.marked != nil)
        model.touch(Point(lat: 48.88, lng: 2.35))
        #expect(model.marker?.marked == nil && model.marker?.marking.points.count == 1)
        #expect(model.marker?.news == L("refused_list_tap_end"))
    }

    @Test func nobodyAnswersForAStretchAndItCanBeAskedAgain() async throws {
        let silent = RoadService(between: 0) { _ in throw URLError(.notConnectedToInternet) }
        let model = try await marking(.stretch, silent, [(48.85, 2.35), (48.87, 2.35)])
        #expect(model.marker?.trouble == .unreachable && model.marker?.marked == nil)
    }

    /// Of one direction alone it could be another street, round the block.
    @Test func aStretchIsNotKeptWhenOnlyOneDirectionWasAnswered() async throws {
        let count = OSAllocatedUnfairLock(initialState: 0)
        let town = Town()
        let service = RoadService(between: 0) { request in
            if count.withLock({
                $0 += 1
                return $0
            }) > 1 {
                throw URLError(.timedOut)
            }
            return await town.answer(request)
        }
        let model = try await marking(.stretch, service, [(48.85, 2.35), (48.87, 2.35)])
        #expect(model.marker?.trouble == .unreachable && model.marker?.marked == nil)
    }

    @Test func aStretchTakesTheNameOfItsOwnRoadOnly() async throws {
        let model = try await marking(
            .stretch, Town(.twoStreets).service, [(48.85, 2.35), (48.87, 2.35)])
        #expect(model.marker?.part?.name == "High Street")
    }

    @Test func noRoadJoinsTheTwoPlaces() async throws {
        let model = try await marking(.stretch, Town(.none).service, [(48.85, 2.35), (48.87, 2.35)])
        #expect(model.marker?.trouble == .notOneRoad)
    }

    @Test func aRouteIsAskedOffACircleAndGoesAroundIt() async throws {
        let town = Town(.aroundWhenTold)
        let model = try await marking(.circle, town.service, [(48.86, 2.35)])
        await model.keepMarked()
        #expect(model.avoided.inForce().areas.first?.count == 24)
        await model.routes(to: museum)
        #expect(await town.last.contains("exclude_polygons"))
    }

    @Test func aRouteThatStillEntersAnAreaSaysSo() async throws {
        let model = try await marking(.circle, Town(.onlyHighStreet).service, [(48.86, 2.35)])
        await model.keepMarked()
        await model.routes(to: museum)
        #expect(model.planner.way?.avoidedPlace == L("avoided_unnamed_area"))
    }

    @Test func noWayAroundAnAreaIsSaid() async throws {
        let town = Town(.closedWhenTold)
        let model = try await marking(.circle, town.service, [(48.86, 2.35)])
        await model.keepMarked()
        await model.routes(to: museum)
        #expect(model.problem == L("error_no_road_around"))
    }

    @Test(arguments: [
        ([(48.85, 2.35), (48.86, 2.36), (48.86, 2.35), (48.85, 2.36)], MarkTrouble.crosses, false),
        ([(48.85, 2.35), (48.86, 2.36)], nil, false),
        ([(48.85, 2.35), (48.851, 2.35), (48.851, 2.351)], nil, true),
        ([(48.0, 2.0), (48.3, 2.0), (48.3, 2.3)], .onlyTold, true),
        ([(40.0, 2.0), (48.3, 2.0), (48.3, 12.3)], .tooLarge, false),
    ]) func theCornersAreAnAreaOrItIsSaidWhyNot(
        _ corners: [(Double, Double)], _ trouble: MarkTrouble?, _ kept: Bool
    ) async throws {
        let model = try await marking(.corners, Town().service, corners)
        #expect(model.marker?.trouble == trouble)
        #expect((model.marker?.marked != nil) == kept)
    }

    @Test func aTouchMarksNothingWhenNothingIsMarked() throws {
        let model = try model(Town().service)
        model.touch(Point(lat: 48.86, lng: 2.35))
        #expect(model.marker == nil && model.avoided.entries.isEmpty)
    }

    @Test func theListSaysWhenItHasNoRoomForAnotherArea() async throws {
        let model = try model(Town().service)
        for at in 0..<20 {
            model.mark(.circle, at: Point(lat: 40 + Double(at), lng: 2.35))
            await model.keepMarked()
        }
        model.mark(.circle)
        #expect(model.marker == nil)
        #expect(model.problem == L("refused_list_full_areas", 20))
    }

    @Test func aCircleAcrossTheDateLineGoesOnFromTheOtherSide() {
        let outline = Marking(.circle, at: Point(lat: 0, lng: 180)).outline
        #expect(outline.allSatisfy { abs($0.lng) <= 180 && abs($0.lng) > 179.9 })
        #expect(outline.contains { $0.lng < 0 } && outline.contains { $0.lng > 0 })
    }
}
