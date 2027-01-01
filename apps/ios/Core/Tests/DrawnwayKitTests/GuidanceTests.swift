import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// What the roads tell of a route under way, and the way back to it. Each test uses a route of 400 m
/// due north, and a street to the east of it.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct GuidanceTests {
    private let corner = Corner()
    private let positions = NoPositions()
    private let away = Point(lat: 48.8509, lng: 2.3530)

    private nonisolated static let back = """
        {"trip":{"legs":[{"shape":"\(Services.shape([(48.8509, 2.3530), (48.8527, 2.3530), (48.8527, 2.35)]))",
        "summary":{"time":60,"length":0.4}}],"summary":{"time":60,"length":0.4}}}
        """

    /// Leaves the route by the street to the east, and stops there.
    private func leave(_ model: DriveModel, to end: () -> Bool = { false }) async throws {
        if model.route == nil { await model.open(file: try corner.file()) }
        await model.go()
        for step in 0...5 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), heading: 0) }
        for step in 0...20 { try await give(Point(lat: away.lat, lng: 2.35 + Double(step) * 0.00015), heading: 90) }
        if end() { return }
        #expect(model.drive?.offRoute == true)
    }

    private func give(_ place: Point, heading: Double, speed: Double = 10) async throws {
        positions.give(place, speedMps: speed, bearingDeg: heading, at: corner.clock.step())
        try await Task.sleep(for: .milliseconds(1))
    }

    /// Stays at the end of the street until something is as expected, or the test runs out of time.
    private func wait(_ model: DriveModel, until done: () async -> Bool) async throws {
        corner.clock.run()
        while await !done() {
            positions.give(away, speedMps: 0, bearingDeg: 90, at: corner.clock.nowMs)
            try await Task.sleep(for: .milliseconds(5))
        }
    }

    @Test func aWayBackIsAskedForByItselfAndTheRouteStaysTheSame() async throws {
        let services = Services(routes: (Self.back, 200))
        let model = try corner.model(positions: positions, service: services.service)
        try await leave(model)
        let line = model.route?.info.geometry
        try await wait(model) { model.drive?.wayBack == true && !model.wayBack.path.isEmpty }
        #expect(model.wayBack.path.last?.lng == 2.35)
        #expect(model.route?.info.geometry == line)
        model.stop()
        #expect(model.wayBack.path.isEmpty)
    }

    @Test func nothingIsAskedOfADriverWhoWantsNoWayBack() async throws {
        let services = Services(routes: (Self.back, 200))
        let settings = corner.settings
        settings.leftRoute = .never
        let model = try corner.model(settings, positions: positions, service: services.service)
        try await leave(model)
        for _ in 0..<20 { try await give(away, heading: 90) }
        #expect(await services.asked.isEmpty)
        #expect(model.drive?.wayBack == false)
        model.stop()
    }

    @Test func onlyATapIsToldThatThereIsNoWayBack() async throws {
        let services = Services(routes: ("{\"error_code\":442}", 400))
        let settings = corner.settings
        settings.leftRoute = .ask
        let model = try corner.model(settings, positions: positions, service: services.service)
        try await leave(model)
        try await wait(model) { model.drive?.wayBackOffered == true }
        #expect(await services.asked.isEmpty)
        model.wayBack.ask()
        try await wait(model) { !model.wayBack.asking }
        #expect(model.wayBack.problem?.text == L("way_back_none"))
        model.stop()
        #expect(model.wayBack.problem == nil)
    }

    /// From where the driver stands off the route to where the museum is.
    private nonisolated static let again = """
        {"trip":{"legs":[{"shape":"\(Services.shape([(48.8509, 2.3530), (48.87, 2.3530), (48.87, 2.35)]))",
        "summary":{"time":200,"length":2.4}}],"summary":{"time":200,"length":2.4}}}
        """

    private func toTheMuseum(_ model: DriveModel) async throws {
        positions.place = Point(lat: 48.85, lng: 2.35)
        model.planner.text = "museum"
        await model.search()
        await model.routes(to: try #require(model.planner.found?.first))
    }

    @Test func aCalculatedRouteThatWasLeftIsCalculatedAgain() async throws {
        let services = Services()
        let settings = corner.settings
        let model = try corner.model(settings, positions: positions, service: services.service)
        try await toTheMuseum(model)
        let first = model.route?.info.load
        await services.send(Self.again)
        // The new route can be there before the last position is given.
        try await leave(model, to: { model.route?.info.load != first })
        try await wait(model) {
            model.route?.info.load != first && model.drive?.offRoute == false && !model.wayBack.asking
        }
        #expect(model.route?.info.geometry.first?.lng == 2.3530)
        #expect(model.driving && model.problem == nil)
        // It took the place of the one before, and is the one to go on with.
        #expect(model.routes.map(\.name) == ["Museum"])
        #expect(settings.underway?.route == model.routes.first?.id)
        model.stop()
    }

    /// What was let through for the trip, and the map kept for it, are of the new route too.
    @Test func theTripStaysTheSameOnARouteCalculatedAgain() async throws {
        let store = FakeStore()
        let services = Services()
        let maps = OfflineMaps(store: store, defaults: UserDefaults(suiteName: UUID().uuidString) ?? .standard)
        let model = try corner.model(positions: positions, service: services.service, maps: maps)
        await model.avoid(spot: Point(lat: 48.8527, lng: 2.35))
        try await toTheMuseum(model)
        let spot = try #require(model.avoided.entries.first)
        await model.lift(spot, true)
        await services.send(Self.again)
        let first = model.route?.info.load
        await model.go()
        let route = try #require(model.route)
        await model.keepMap(of: route)
        let parts = maps.kept.map(\.id)
        #expect(!parts.isEmpty)
        try await leave(model, to: { model.route?.info.load != first })
        try await wait(model) { model.route?.info.load != first && !model.wayBack.asking }
        #expect(model.plan?.lifted == [spot.id])
        let kept = try #require(model.route?.kept?.id)
        #expect(kept != route.kept?.id)
        #expect(maps.kept.map(\.id) == parts && maps.kept.allSatisfy { $0.part.along?.route == kept })
        model.stop()
        #expect(model.plan?.lifted.isEmpty == true)
        // The route goes through it: another is calculated before it is driven again.
        let (driven, asked) = (model.route?.info.load, await services.asked.count)
        await model.go()
        #expect(!model.driving && model.route?.info.load != driven)
        #expect(await services.asked.count > asked)
        await model.go()
        #expect(model.driving)
        model.stop()
    }

    /// Arriving ends the trip as Stop does, and with it what was let through.
    @Test func whatWasLetThroughEndsWithTheArrival() async throws {
        let model = try corner.model(positions: positions, service: Services().service)
        await model.avoid(spot: Point(lat: 48.86, lng: 2.35))
        try await toTheMuseum(model)
        await model.lift(try #require(model.avoided.entries.first), true)
        #expect(model.route?.info.geometry.count == 2)
        await model.go()
        for step in 0...225 where model.driving {
            try await give(Point(lat: min(48.85 + Double(step) * 0.00009, 48.87), lng: 2.35), heading: 0)
        }
        #expect(model.arrived != nil)
        await model.go()
        #expect(!model.driving && model.route?.info.geometry.count == 4)
    }

    /// The same when what cannot be had is the way to another place.
    @Test func aRouteOfAnExceptionThatEndedIsNotLeftUnderAnotherSearch() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        await model.avoid(spot: Point(lat: 48.86, lng: 2.35))
        try await toTheMuseum(model)
        await model.lift(try #require(model.avoided.entries.first), true)
        await model.go()
        model.stop()
        await services.before { _ in throw URLError(.notConnectedToInternet) }
        var other = try #require(model.plan?.destination)
        other.point = Point(lat: 48.88, lng: 2.36)
        await model.routes(to: other)
        #expect(model.route == nil)
    }

    /// With no network the route that goes through it is not left there, with a Start that does nothing.
    @Test func aRouteOfAnExceptionThatEndedIsClosedWhenNoOtherCanBeHad() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        await model.avoid(spot: Point(lat: 48.8527, lng: 2.35))
        try await toTheMuseum(model)
        await model.lift(try #require(model.avoided.entries.first), true)
        await services.send(Self.again)
        let first = model.route?.info.load
        await model.go()
        try await leave(model, to: { model.route?.info.load != first })
        try await wait(model) { model.route?.info.load != first && !model.wayBack.asking }
        model.stop()
        await services.before { _ in throw URLError(.notConnectedToInternet) }
        await model.go()
        #expect(!model.driving && model.route == nil && model.problem != nil)
    }

    @Test func aStopStillAheadIsKeptWhenTheRouteIsCalculatedAgain() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        try await toTheMuseum(model)
        // One part to the stop, and one from it.
        await services.send(
            """
            {"trip":{"legs":[{"shape":"\(Services.shape([(48.85, 2.35), (48.865, 2.35)]))",
            "summary":{"time":200,"length":1.7}},{"shape":"\(Services.shape([(48.865, 2.35), (48.87, 2.35)]))",
            "summary":{"time":100,"length":0.5}}],"summary":{"time":300,"length":2.2}}}
            """)
        await model.addStop(
            FoundPlace(
                name: "Bakery", detail: "", point: Point(lat: 48.865, lng: 2.35), awayM: nil, isStreet: false,
                approximate: false))
        #expect(model.route?.info.stops.count == 1)
        let asked = await services.asked.count
        try await leave(model, to: { true })
        try await wait(model) { await services.asked.count > asked }
        let body = String(decoding: await services.asked[asked].httpBody ?? Data(), as: UTF8.self)
        #expect(body.contains("48.865"))
        model.stop()
    }

    @Test func aDriverOnAnAvoidedStreetIsStillLedBack() async throws {
        // No way while anything is to be avoided.
        let model = try corner.model(
            positions: positions,
            service: RoadService(between: 0) { request in
                let body = String(decoding: request.httpBody ?? Data(), as: UTF8.self)
                return body.contains("exclude_locations")
                    ? (Data(#"{"error_code":442}"#.utf8), 400) : (Data(Self.back.utf8), 200)
            })
        await model.avoid(spot: away)
        try await leave(model)
        try await wait(model) { model.drive?.wayBack == true }
        #expect(!model.wayBack.path.isEmpty)
        model.stop()
    }

    /// The router is given points to keep off, and may come by between them.
    @Test func aWayBackOnAnAvoidedPlaceIsToldOnPhoneAndCar() async throws {
        let model = try corner.model(
            positions: positions, service: RoadService(between: 0) { _ in (Data(Self.back.utf8), 200) })
        await model.avoid(spot: Point(lat: 48.8527, lng: 2.3515))
        model.notice = nil
        try await leave(model)
        try await wait(model) { model.drive?.wayBack == true }
        #expect(model.hasCarNotice)
        #expect(model.carNotice()?.hasPrefix(L("route_still_enters", "")) == true)
        #expect(!model.hasCarNotice && model.carProblem() == nil)
        model.stop()
    }

    /// A street is told by its name. The service has no way that keeps off the first point, so it is asked again
    /// with nothing to keep off. The second is where the driver stands, which is never kept off.
    /// So is a part of one, along which the way back runs in the end.
    @Test(arguments: [
        RefusedPlace.street(points: [Point(lat: 48.9, lng: 2.4)], stretch: nil, oneWay: false),
        .street(points: [Point(lat: 48.8509, lng: 2.3530)], stretch: nil, oneWay: false),
        .street(
            points: [], stretch: [Point(lat: 48.8514, lng: 2.3530), Point(lat: 48.8523, lng: 2.3530)], oneWay: false),
    ])
    func aWayBackAlongAnAvoidedStreetIsTold(_ place: RefusedPlace) async throws {
        let model = try corner.model(
            positions: positions,
            service: RoadService(between: 0) { request in
                guard request.url?.lastPathComponent == "route" else { return (Data(#"{"features":[]}"#.utf8), 200) }
                let asked = String(decoding: request.httpBody ?? Data(), as: UTF8.self)
                if asked.contains("exclude_locations") { return (Data(#"{"error_code":442}"#.utf8), 400) }
                // As the service does: no names unless they are asked for.
                let names =
                    asked.contains(#""directions_type":"maneuvers""#)
                    ? #","maneuvers":[{"street_names":["Side Street"],"begin_shape_index":0,"end_shape_index":1}]"# : ""
                return (Data(Self.back.replacing("0.4}}]", with: "0.4}\(names)}]").utf8), 200)
            })
        try model.avoided.add(place, name: "Side Street")
        model.notice = nil
        try await leave(model)
        try await wait(model) { model.drive?.wayBack == true }
        #expect(model.notice == L("route_still_enters", "Side Street"))
        model.stop()
    }

    /// The first way comes to the line from behind, by a street far to the east. Only it has the spot.
    @Test func whatOnlyTheWayNotTakenGoesThroughIsNotTold() async throws {
        struct Asked: Decodable {
            struct Place: Decodable { let lat, lon: Double }
            let locations: [Place]
        }
        let first = OSAllocatedUnfairLock<Double?>(initialState: nil)
        let model = try corner.model(
            positions: positions,
            service: RoadService(between: 0) { request in
                let places = try JSONDecoder().decode(Asked.self, from: request.httpBody ?? Data()).locations
                guard let from = places.first, let to = places.last else { throw URLError(.badURL) }
                let (end, east) = (to.lat, from.lon)
                let loops = first.withLock { asked in
                    asked = asked ?? end
                    return asked == end
                }
                let line =
                    loops
                    ? [
                        (from.lat, east), (end + 0.001, east), (end + 0.001, 2.35), (end + 0.0025, 2.35),
                        (end + 0.0025, 2.357), (end - 0.001, 2.357), (end - 0.001, 2.35), (end, 2.35),
                    ] : [(from.lat, east), (end, east), (end, 2.35)]
                let shape = Services.shape(line)
                return (Data(#"{"trip":{"legs":[{"shape":"\#(shape)"}]}}"#.utf8), 200)
            })
        await model.open(file: try corner.file(meters: 2000))
        await model.avoid(spot: Point(lat: 48.853, lng: 2.357))
        model.notice = nil
        try await leave(model)
        try await wait(model) { model.drive?.wayBack == true }
        #expect(!model.wayBack.path.contains { $0.lng > 2.356 })
        #expect(model.notice == nil)
        model.stop()
    }

    @Test func aNewRouteThroughAnAvoidedPlaceIsBetterThanNoneAndIsTold() async throws {
        let model = try corner.model(
            positions: positions,
            service: RoadService(between: 0) { request in
                guard request.httpMethod == "POST" else { return (Data(Services.found.utf8), 200) }
                let body = String(decoding: request.httpBody ?? Data(), as: UTF8.self)
                if body.contains("exclude_locations") { return (Data(#"{"error_code":442}"#.utf8), 400) }
                return (Data((body.contains("2.353") ? Self.again : Services.twoWays).utf8), 200)
            })
        try await toTheMuseum(model)
        let first = model.route?.info.load
        // Put on the list on the way, where it changes no offer.
        await model.go()
        await model.avoid(spot: away)
        model.notice = nil
        try await leave(model, to: { model.route?.info.load != first })
        try await wait(model) { model.notice != nil }
        #expect(model.notice == L("blocked_ways"))
        #expect(model.route?.info.load != first && model.driving)
        model.stop()
    }

    @Test func aCalculatedRouteBroughtFromAFileIsNeverReplaced() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        try await toTheMuseum(model)
        let shared = try corner.file("shared")
        try #require(model.planner.way).choice.gpx.write(to: shared)
        await model.open(file: shared)
        let line = model.route?.info.geometry
        await services.send(Self.back)
        try await leave(model)
        try await wait(model) { model.drive?.wayBack == true }
        #expect(model.route?.info.geometry == line)
        model.stop()
    }

    @Test func aRequestMadeByItselfFailsInSilence() async throws {
        let services = Services(routes: ("", 500))
        let model = try corner.model(positions: positions, service: services.service)
        try await leave(model)
        try await wait(model) { await !services.asked.isEmpty && !model.wayBack.asking }
        #expect(model.wayBack.problem == nil && model.problem == nil)
        model.stop()
    }

    @Test func anAnswerAfterTheEndOfTheTripChangesNothing() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        try await toTheMuseum(model)
        let line = model.route?.info.geometry
        await services.send(Self.again)
        await services.before { _ in await model.stop() }
        try await leave(model, to: { !model.driving })
        await model.wayBack.ended()
        #expect(!model.driving && !model.wayBack.asking)
        #expect(model.route?.info.geometry == line)
    }

    /// Stopped a little later each time: before, during and after the reading.
    @Test(arguments: 0..<12) func aTripStoppedWhileTheNewRouteIsReadGoesOnWithTheOneShown(later: Int) async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        try await toTheMuseum(model)
        await model.go()
        model.stop()
        await model.open(try #require(model.routes.first))
        let line = model.route?.info.geometry
        await services.send(Self.again)
        // The answer waits until the test is looking.
        let (answers, answer) = AsyncStream.makeStream(of: Void.self)
        await services.before { _ in for await _ in answers { break } }
        try await leave(model)
        try await wait(model) { model.wayBack.asking }
        answer.yield()
        while !model.loading, model.wayBack.asking {
            try Task.checkCancellation()
            await Task.yield()
        }
        for _ in 0..<later { await Task.yield() }
        model.stop()
        await model.wayBack.ended()
        #expect(!model.loading)
        guard model.route?.info.geometry == line else {
            // The new one was already under the trip. Stopped at once, it never is.
            #expect(later > 0)
            return
        }

        // What is driven next is what the screen shows.
        await model.go()
        for step in 0...9 { try await give(Point(lat: 48.852 + Double(step) * 0.0001, lng: 2.35), heading: 0) }
        #expect(model.drive?.offRoute == false)
        #expect(abs((model.drive?.remainingM ?? 0) - 1900) < 60)
        model.stop()
    }

    @Test func aNewRouteThatWasNeverKeptIsKeptAtTheNextStart() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        try await toTheMuseum(model)
        // No folder can be made where a file is.
        let shelf = corner.folder.appending(path: "shelf")
        try FileManager.default.createDirectory(at: corner.folder, withIntermediateDirectories: true)
        try Data().write(to: shelf)
        let first = model.route?.info.load
        await services.send(Self.again)
        try await leave(model, to: { model.route?.info.load != first })
        try await wait(model) { model.route?.info.load != first && !model.wayBack.asking }
        #expect(model.route?.kept == nil)
        model.stop()

        try FileManager.default.removeItem(at: shelf)
        await model.go()
        #expect(model.route?.sameKept != nil && model.routes.count == 1)
        model.stop()
    }

    @Test func aNamedRouteKeepsItsOwnLimitsWhenAnotherIsPutUnderTheTrip() async throws {
        let services = Services()
        let settings = corner.settings
        settings.lookups = true
        let model = try corner.model(
            settings, positions: positions,
            service: RoadService(between: 0) { request in
                if request.url?.lastPathComponent == "trace_attributes" { return try await Self.fifty(request) }
                return try await services.answer(request)
            })
        try await toTheMuseum(model)
        await model.go()
        model.stop()
        #expect(await model.rename(try #require(model.routes.first), to: "Sunday"))
        let named = try #require(model.routes.first)
        await model.open(named)
        await model.limitsFound()
        let shelf = RouteShelf(folder: corner.folder.appending(path: "shelf"))
        let own = try #require(await shelf.limits(of: named.id, reversed: false))

        let first = model.route?.info.load
        await services.send(Self.again)
        try await leave(model, to: { model.route?.info.load != first })
        try await wait(model) { model.route?.info.load != first && !model.wayBack.asking }
        await model.limitsFound()
        #expect(await shelf.limits(of: named.id, reversed: false) == own)
        #expect(model.routes.map(\.name) == ["Sunday"])
        model.stop()
    }

    private func read(_ file: URL) async throws -> RouteInfo {
        try await Task.detached {
            try Core(languageTag: "en-US").loadRoute(bytes: Data(contentsOf: file), reversed: false)
        }.value
    }

    @Test func twoPlacesWithOneCarParkAreTwoTrips() async throws {
        let shelf = RouteShelf(folder: corner.folder.appending(path: "parks"))
        let info = try await read(corner.file())
        let way = Data("a".utf8)
        let (museum, theater) = (
            Searched(name: "Museum", lat: 48.87, lng: 2.35), Searched(name: "Theater", lat: 48.871, lng: 2.35)
        )
        let first = try await shelf.keepSearched(way, name: "Garage", info: info, parksFor: museum, sparing: nil)
        let second = try await shelf.keepSearched(way, name: "Garage", info: info, parksFor: theater, sparing: nil)
        #expect(second.parksFor == theater)
        let same = try await shelf.keepSearched(way, name: "Garage", info: info, parksFor: theater, sparing: nil)
        #expect(same == second)
        #expect(try await Set(shelf.routes().map(\.id)) == [first.id, second.id])
    }

    /// The list cannot be written: the route of before is whole, with what was found beside it.
    @Test func aChangeThatCannotBeKeptLeavesTheRouteAsItWas() async throws {
        let folder = corner.folder.appending(path: "full")
        let shelf = RouteShelf(folder: folder)
        let info = try await read(corner.file())
        let (old, new) = (Data("a".utf8), Data("b".utf8))
        let kept = try await shelf.keep(old, name: "Work", info: info)
        await shelf.keep(limits: old, under: old, of: kept.id, reversed: false)
        let list = folder.appending(path: "routes.json")
        // It can be read, and nothing can be put in its place.
        try FileManager.default.setAttributes([.immutable: true], ofItemAtPath: list.path)
        defer { try? FileManager.default.setAttributes([.immutable: false], ofItemAtPath: list.path) }
        await #expect(throws: (any Error).self) {
            try await shelf.replace(kept.id, with: new, name: "Work", info: info)
        }
        #expect(try await shelf.file(of: kept.id) == old)
        #expect(await shelf.limits(of: kept.id, reversed: false) == old)
    }

    @Test func whatIsLateIsNotKeptWithAChangedRoute() async throws {
        let shelf = RouteShelf(folder: corner.folder.appending(path: "late"))
        let info = try await read(corner.file())
        let (old, new) = (Data("a".utf8), Data("b".utf8))
        let id = try await shelf.keep(old, name: "Work", info: info).id
        #expect(try await shelf.replace(id, with: new, name: "Work", info: info).id == id)
        await shelf.keep(limits: old, under: old, of: id, reversed: false)
        await shelf.keep(rules: "old", under: old, of: id, reversed: false, corrected: false)
        #expect(await shelf.limits(of: id, reversed: false) == nil)
        #expect(await shelf.rules(of: id, reversed: false, corrected: false) == nil)
        await shelf.keep(limits: new, under: new, of: id, reversed: false)
        #expect(await shelf.limits(of: id, reversed: false) == new)
        #expect(try await shelf.file(of: id) == new)
    }

    @Test func aRouteCalculatedAgainKeepsItsNumberedName() async throws {
        let shelf = RouteShelf(folder: corner.folder.appending(path: "numbered"))
        let info = try await Task.detached { [corner] in
            try Core(languageTag: "en-US").loadRoute(bytes: Data(contentsOf: corner.file()), reversed: false)
        }.value
        let place = Searched(name: "Museum", lat: 48.87, lng: 2.35)
        _ = try await shelf.keep(Data("a".utf8), name: "Museum", info: info)
        let second = try await shelf.keepSearched(
            Data("b".utf8), name: "Museum", info: info, place: place, sparing: nil)
        let again = try await shelf.keepSearched(
            Data("c".utf8), name: second.name, info: info, place: second.searched, sparing: nil)
        #expect(again.name == second.name)
        #expect(try await shelf.routes().count == 2)
    }

    @Test func theLimitsOfACalculatedRouteAreKeptWithIt() async throws {
        let settings = corner.settings
        settings.lookups = true
        let online = try corner.model(
            settings, positions: positions,
            service: RoadService(between: 0) { request in
                switch request.url?.lastPathComponent {
                case "route": (Data(Services.twoWays.utf8), 200)
                case "trace_attributes": try await Self.fifty(request)
                default: (Data(Services.found.utf8), 200)
                }
            })
        try await toTheMuseum(online)
        await online.limitsFound()
        await online.go()
        online.stop()

        let offline = try corner.model(settings, positions: positions)
        await offline.start()
        await offline.open(try #require(offline.routes.first))
        await offline.limitsFound()
        await offline.go()
        for step in 0...5 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), heading: 0) }
        #expect(offline.drive?.roadLimit?.kph == 50)
        offline.stop()
    }

    @Test func theLimitOfTheRoadIsShownAndKeptForATripWithNoNetwork() async throws {
        let settings = corner.settings
        settings.lookups = true
        let online = try corner.model(
            settings, positions: positions, service: Self.fiftyEverywhere)
        try await drive(online)
        #expect(online.drive?.roadLimit?.kph == 50)
        online.stop()

        let offline = try corner.model(settings, positions: positions)
        try await drive(offline)
        #expect(offline.drive?.roadLimit?.kph == 50)
        offline.stop()
    }

    /// At 60 km/h, on a street of 50. Each choice changes the warning at once, with the trip under way.
    @Test func theDriverIsWarnedAboveTheSignOrASpeedOfTheirOwn() async throws {
        let settings = corner.settings
        settings.lookups = true
        let model = try corner.model(settings, positions: positions, service: Self.fiftyEverywhere)
        try await drive(model)
        var step = 5
        func isWarned() async throws -> Bool {
            for _ in 0..<3 {
                step += 1
                try await give(Point(lat: 48.85 + Double(step) * 0.00015, lng: 2.35), heading: 0, speed: 60 / 3.6)
            }
            return model.drive?.speeding == true
        }
        #expect(try await isWarned())
        settings.speedMargin = .speed(15)
        #expect(try await !isWarned())
        settings.speedMargin = .share(10)
        #expect(try await isWarned())
        settings.signWarning = false
        #expect(try await !isWarned())
        settings.speedAlert = 50
        #expect(try await isWarned())
        model.stop()
    }

    /// At 54 km/h on a street of 50, both choices allow it.
    @Test func changingHowTheMarginIsToldStartsNoWarning() async throws {
        let settings = corner.settings
        settings.lookups = true
        settings.speedMargin = .speed(15)
        let model = try corner.model(settings, positions: positions, service: Self.fiftyEverywhere)
        try await drive(model)
        var step = 5
        func isWarned() async throws -> Bool {
            step += 1
            try await give(Point(lat: 48.85 + Double(step) * 0.00015, lng: 2.35), heading: 0, speed: 54 / 3.6)
            return model.drive?.speeding == true
        }
        for _ in 0..<8 { #expect(try await !isWarned()) }
        settings.speedMargin = .share(10)
        #expect(try await !isWarned())
        settings.speedMargin = .speed(15)
        #expect(try await !isWarned())
        model.stop()
    }

    @Test func theSpeedToBeWarnedAboveGoesInRoundStepsAndIsKept() {
        let settings = corner.settings
        settings.speedAlert = Settings.firstAlert
        settings.stepAlert(up: true)
        #expect(settings.speedAlert == 90)
        settings.imperial = true
        settings.stepAlert(up: false)
        // 50 miles an hour.
        #expect(settings.speedAlert == 80)
        for _ in 0..<40 { settings.stepAlert(up: true) }
        #expect(settings.speedAlert == 200)
        settings.speedMargin = .share(10)
        let later = corner.settings
        #expect(later.speedAlert == 200 && later.speedMargin == .share(10))
    }

    /// Every point asked about is on one street, with a limit of 50.
    private static let fiftyEverywhere = RoadService(between: 0) { try await fifty($0) }

    @Sendable private nonisolated static func fifty(_ request: URLRequest) async throws -> (Data, Int) {
        let asked = String(decoding: request.httpBody ?? Data(), as: UTF8.self)
        let points = Array(repeating: "{\"edge_index\":0,\"type\":\"matched\"}", count: asked.count(of: "\"lat\""))
        let roads = """
            {"edges":[{"speed_limit":50,"surface":"paved_smooth","use":"road","begin_heading":0}],
            "matched_points":[\(points.joined(separator: ","))]}
            """
        return (Data(roads.utf8), 200)
    }

    private func drive(_ model: DriveModel) async throws {
        await model.open(file: try corner.file())
        await model.limitsFound()
        await model.go()
        for step in 0...5 { try await give(Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), heading: 0) }
    }

    @Test func noLineIsSentBeforeTheDriverAllowsIt() async throws {
        let services = Services()
        let model = try corner.model(positions: positions, service: services.service)
        try await drive(model)
        #expect(await services.asked.isEmpty)
        model.stop()
    }
}

extension String {
    fileprivate func count(of part: String) -> Int { components(separatedBy: part).count - 1 }
}
