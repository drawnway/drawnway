import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// The weather services, the published files of what floods and the map service, as a route through Paris
/// needs them.
private final class Sky: Sendable {
    struct State {
        var asked: [URL] = []
        /// What the route service was asked, the last one at the end.
        var bodies: [String] = []
        /// The code of a forecast: 65 is heavy rain.
        var code = 0
        var forecast: Data?
        var routes = Services.twoWays
        var map: String? = #"{"elements":[]}"#
        var floods = ""
    }
    let state = OSAllocatedUnfairLock(initialState: State())
    /// Holds the answers about ways and the weather.
    let held = Gate()
    /// Holds the answers about the roads.
    let map = Gate()

    func count(_ part: String) -> Int {
        state.withLock { $0.asked.count { $0.absoluteString.contains(part) } }
    }

    var service: RoadService {
        RoadService(between: 0) { [self] request in
            let now = state.withLock { state in
                if let url = request.url { state.asked.append(url) }
                return state
            }
            let body = String(decoding: request.httpBody ?? Data(), as: UTF8.self)
            if ["route", "forecast"].contains(request.url?.lastPathComponent) { await held.pass() }
            if request.url?.lastPathComponent == "interpreter" { await map.pass() }
            if request.url?.lastPathComponent == "route" { state.withLock { $0.bodies.append(body) } }
            switch request.url?.lastPathComponent {
            case "forecast": return (now.forecast ?? Self.forecast(now.code, for: body), 200)
            case "interpreter": return now.map.map { (Data($0.utf8), 200) } ?? (Data(), 504)
            case "route": return (Data(now.routes.utf8), 200)
            default: return (Data(Services.found.utf8), 200)
            }
        }
    }

    /// The files of the publisher: one tile floods.
    func files(_ url: URL) async throws -> Data? {
        let floods = state.withLock { state in
            state.asked.append(url)
            return state.floods
        }
        guard url.path().contains("/flood/") else { return Data() }
        guard
            let line = try floodTiles(
                line: [Point(lat: 48.85, lng: 2.35), Point(lat: 48.87, lng: 2.35)], wet: Self.wet
            )
            .first
        else { return nil }
        if url.lastPathComponent == "tiles.txt" { return Data("city/\(line.x)/\(line.y)\n".utf8) }
        return Data(floods.utf8)
    }

    private static let wet = [FloodStretch(fromM: 0, toM: 2_200)]

    private static func forecast(_ code: Int, for form: String) -> Data {
        let places = form.split(separator: "&").first?.split(separator: ",").count ?? 1
        let hour = Int(Date().timeIntervalSince1970) / 3600 * 3600
        let hours = (0..<4).map { hour + $0 * 3600 }
        func four(_ value: Int) -> String { "[\(value),\(value),\(value),\(value)]" }
        let one =
            "{\"hourly\":{\"time\":\(hours),\"weather_code\":\(four(code)),\"wind_gusts_10m\":\(four(10)),"
            + "\"visibility\":\(four(24_000))}}"
        return Data("[\(Array(repeating: one, count: places).joined(separator: ","))]".utf8)
    }
}

/// What is ahead of a driver besides the turns: the weather, what floods, zones, closed roads and the
/// places they marked.
@MainActor
@Suite(.timeLimit(.minutes(1)))
struct AheadTests {
    private let corner = Corner()
    private let positions = NoPositions()
    private let sky = Sky()

    /// A square across the street straight north, between the start and the museum, as ring of latitude and longitude.
    private nonisolated static let square = [(48.859, 2.349), (48.859, 2.351), (48.861, 2.351), (48.861, 2.349)]

    private func settings(weather: Bool = true) -> Settings {
        let settings = corner.settings
        settings.agree()
        settings.lookups = true
        settings.unlitCounts = false
        settings.weatherAhead = weather
        return settings
    }

    private func model(_ settings: Settings) throws -> DriveModel {
        positions.place = Point(lat: 48.85, lng: 2.35)
        let ring = Self.square.map { "[\($0.0),\($0.1)]" }.joined(separator: ",")
        sky.state.withLock {
            $0.floods =
                "{\"name\":\"City\",\"site\":\"https://city.example\",\"date\":\"2026-11-27\",\"areas\":[[\(ring)]]}"
        }
        return try corner.model(settings, positions: positions, service: sky.service, roads: sky.files)
    }

    private func toTheMuseum(_ model: DriveModel) async throws {
        model.planner.text = "museum"
        await model.search()
        await model.routes(to: try #require(model.planner.found?.first))
    }

    private func give(_ meters: Double, lng: Double = 2.35) async throws {
        positions.give(Point(lat: 48.85 + meters / 111_195, lng: lng), at: corner.clock.step())
        try await Task.sleep(for: .milliseconds(1))
    }

    private func until(_ done: () -> Bool) async throws {
        while !done() { try await Task.sleep(for: .milliseconds(2)) }
    }

    // MARK: Weather

    @Test func aForecastIsAskedForOnceAndOneThatCannotBeReadAgain() async {
        let weather = RouteWeather(service: sky.service)
        let line = [Point(lat: 48.85, lng: 2.35), Point(lat: 48.87, lng: 2.35)]
        sky.state.withLock { $0.forecast = Data("<html>".utf8) }
        #expect(await weather.forecast(line, seconds: 300) == nil)
        sky.state.withLock {
            $0.forecast = nil
            $0.code = 65
        }
        #expect(await weather.forecast(line, seconds: 300)?.ahead.map(\.kind) == [.heavyRain])
        #expect(await weather.forecast(line, seconds: 300)?.ahead.count == 1)
        #expect(sky.count("open-meteo") == 2)
    }

    @Test func aForecastIsAskedForAnewOnceItIsOld() async {
        let time = OSAllocatedUnfairLock(initialState: Date())
        let weather = RouteWeather(service: sky.service) { time.withLock(\.self) }
        let line = [Point(lat: 48.85, lng: 2.35), Point(lat: 48.87, lng: 2.35)]
        _ = await weather.forecast(line, seconds: 300)
        time.withLock { $0 += 9 * 60 }
        _ = await weather.forecast(line, seconds: 300)
        #expect(sky.count("open-meteo") == 1)
        time.withLock { $0 += 2 * 60 }
        _ = await weather.forecast(line, seconds: 300)
        #expect(sky.count("open-meteo") == 2)
    }

    @Test func thePartAheadIsCutAtTheVehicleAndHasItsShareOfTheTime() async throws {
        let model = try model(settings())
        await model.open(file: try corner.file(meters: 2000))
        let route = try #require(model.route?.info)
        let part = PartAhead(route, seconds: 100, remainingM: route.lengthM - 550)
        #expect(abs(part.behindM - 550) < 1 && abs(part.lengthM - (route.lengthM - 550)) < 1)
        #expect(part.seconds == 100)
        #expect(abs((part.line.first?.lat ?? 0) - (48.85 + 550 / 111_195)) < 0.000_02)
        #expect(part.line.last == route.geometry.last)
        #expect(PartAhead(route, seconds: nil, remainingM: 0).line.isEmpty)
    }

    @Test func whoTakesTheirYesBackTellsNoMorePlaces() async throws {
        // In Brazil, where an agency warns.
        let way = FloodWay(
            line: [Point(lat: -23.55, lng: -46.64), Point(lat: -23.57, lng: -46.64)], seconds: 300, lengthM: 2_200)
        let finder = FloodFinder(
            weather: RouteWeather(service: sky.service),
            files: FloodFiles(folder: corner.folder, fetch: sky.files))
        await sky.held.close()
        let looking = Task { await finder.on([way], places: true) }
        try await sky.held.waited(1)
        looking.cancel()
        await sky.held.open()
        #expect(await looking.value == nil && sky.count("avisos") == 0)
        _ = await finder.on([way], places: true)
        #expect(sky.count("avisos") == 1)
    }

    // MARK: Floods

    @Test func aFileOfFloodsThatCannotBeReadIsAskedForAgain() async throws {
        let model = try model(settings())
        let good = sky.state.withLock { state in
            state.code = 65
            defer { state.floods = "{" }
            return state.floods
        }
        await model.open(file: try corner.file(meters: 2000))
        try await until { sky.state.withLock { $0.asked.contains { $0.path().contains("/flood/city") } } }
        model.closeRoute()
        sky.state.withLock { $0.floods = good }
        await model.open(file: try corner.file("longer", meters: 2100))
        try await until { model.weatherWatch.shown != nil }
        #expect(model.weatherWatch.shown?.floods.sources.map(\.name) == ["City"])
    }

    @Test func whatFloodsIsShownOnlyInHeavyRain() async throws {
        let model = try model(settings())
        await model.open(file: try corner.file(meters: 2000))
        try await until { model.weatherWatch.floods != nil }
        #expect(model.weatherWatch.shown == nil && sky.count("/flood/") == 0)
        model.closeRoute()

        sky.state.withLock { $0.code = 65 }
        // The next question is for the same places, and its answer is still kept: another route it is.
        await model.open(file: try corner.file("longer", meters: 20_000))
        try await until { model.weatherWatch.shown != nil }
        #expect(model.weatherWatch.shown?.floods.sources.map(\.name) == ["City"])
        let scene = MapScene(model: model, night: false)
        #expect(scene.floodAreas.count == 1 && scene.floodSigns.count == 1 && scene.floodRoads.isEmpty)
        model.settings.set(.floods, on: false)
        #expect(model.weatherWatch.shown == nil)
    }

    @Test func withoutTheSwitchNoPlaceIsToldToAWeatherService() async throws {
        sky.state.withLock { $0.code = 65 }
        let model = try model(settings(weather: false))
        try await toTheMuseum(model)
        await model.go()
        for step in 0..<10 { try await give(Double(step) * 10) }
        #expect(sky.count("open-meteo") == 0 && sky.count("weather.gov") == 0)
        // The same drive asks as soon as it may.
        model.settings.weatherAhead = true
        model.weatherWatch.look()
        try await until { sky.count("open-meteo") > 0 }
        model.stop()
    }

    @Test func whatFloodsIsStillToldOnANewRouteWithNoSignal() async throws {
        sky.state.withLock { $0.code = 65 }
        let settings = settings()
        settings.avoidFloods = false
        let model = try model(settings)
        try await toTheMuseum(model)
        await model.go()
        try await give(0)
        try await give(10)
        try await until { model.weatherWatch.shown != nil }
        sky.state.withLock {
            $0.forecast = Data("<html>".utf8)
            $0.routes = Self.straight
        }
        for step in 1..<6 { try await give(10, lng: 2.35 + Double(step) * 0.0001) }
        #expect(await model.calculateAgain() == nil)
        for step in 2..<90 where model.drive?.hazard?.kind != .flood { try await give(Double(step) * 10) }
        #expect(model.drive?.hazard?.kind == .flood)
        model.stop()
    }

    @Test func aWayThatFloodsGivesItsPlaceToADryOne() async throws {
        sky.state.withLock { $0.code = 65 }
        let model = try model(settings())
        try await toTheMuseum(model)
        #expect(model.planner.ways.count == 2)
        #expect(model.planner.way?.choice.line.contains { $0.lng > 2.355 } == true)
        #expect(model.planner.ways.map(\.drier) == [true, false])
        #expect(model.planner.way?.why.hasPrefix(L("reason_drier")) == true)
        // The one that floods can still be had, and says so.
        await model.show(model.planner.ways[1])
        try await until { model.weatherWatch.shown != nil }

        let dry = corner.settings
        dry.avoidFloods = false
        let other = try self.model(dry)
        try await toTheMuseum(other)
        #expect(other.planner.way?.choice.line.contains { $0.lng > 2.355 } == false)
    }

    @Test func theDriverIsToldBeforeAPlaceThatFloods() async throws {
        sky.state.withLock { $0.code = 65 }
        let model = try model(settings())
        await model.open(file: try corner.file(meters: 2000))
        try await until { model.mayStart && !model.busy }
        await model.go()
        try await give(0)
        try await give(10)
        try await until { model.weatherWatch.shown != nil }
        for step in 2..<90 where model.drive?.hazard?.kind != .flood { try await give(Double(step) * 10) }
        #expect(model.drive?.hazard?.kind == .flood)
        model.stop()
    }

    // MARK: Zones

    private nonisolated static let zone = """
        {"elements":[{"type":"way","id":1,"tags":{"boundary":"low_emission_zone","name":"Centre"},"geometry":[
        \((square + square.prefix(1)).map { "{\"lat\":\($0.0),\"lon\":\($0.1)}" }.joined(separator: ","))]}]}
        """

    /// Who lives in one zone still keeps out of the next.
    @Test func aZoneTheTripBeginsInDoesNotHideAnother() async throws {
        let home = [(48.849, 2.345), (48.849, 2.365), (48.851, 2.365), (48.851, 2.345), (48.849, 2.345)]
        let ring = home.map { "{\"lat\":\($0.0),\"lon\":\($0.1)}" }.joined(separator: ",")
        sky.state.withLock {
            $0.map = Self.zone.replacing(
                "{\"elements\":[",
                with: "{\"elements\":[{\"type\":\"way\",\"id\":2,\"tags\":{\"boundary\":\"low_emission_zone\","
                    + "\"name\":\"Home\"},\"geometry\":[\(ring)]},")
        }
        let settings = settings(weather: false)
        settings.avoidLowEmission = true
        let model = try model(settings)
        try await toTheMuseum(model)
        #expect(model.planner.zoneTrouble == .endsInside && model.planner.ways.count == 1)
        #expect(model.planner.way?.choice.line.contains { $0.lng > 2.355 } == true)
    }

    @Test func aWayThroughAZoneIsNotOfferedToWhoAvoidsThem() async throws {
        sky.state.withLock { $0.map = Self.zone }
        let settings = settings(weather: false)
        settings.avoidLowEmission = true
        let model = try model(settings)
        try await toTheMuseum(model)
        #expect(model.planner.ways.count == 1 && model.planner.zoneTrouble == nil)
        #expect(model.planner.way?.choice.line.contains { $0.lng > 2.355 } == true)
    }

    @Test func aNewRouteOnTheWayStaysOutOfAZoneToo() async throws {
        sky.state.withLock { $0.map = Self.zone }
        let settings = settings(weather: false)
        settings.avoidLowEmission = true
        let model = try model(settings)
        try await toTheMuseum(model)
        await model.go()
        for step in 0..<5 { try await give(0, lng: 2.35 + Double(step) * 0.0001) }
        let (first, asked) = (model.route?.info.load, sky.count("interpreter"))
        #expect(await model.calculateAgain() == nil)
        #expect(model.route?.info.load != first && model.notice == nil)
        #expect(model.route?.info.geometry.contains { $0.lng > 2.355 } == true)
        // The zone was known from before.
        #expect(sky.state.withLock(\.bodies).last?.contains("exclude_polygons") == true)

        // With no way around it, one into it is better than none, and is told.
        sky.state.withLock { $0.routes = Self.straight }
        try await give(0, lng: 2.3505)
        #expect(await model.calculateAgain() == nil)
        #expect(model.notice == L("low_emission_no_way"))
        #expect(sky.count("interpreter") - asked <= 2)
        model.stop()
    }

    @Test func aNewRouteOnTheWayKeepsOffWhatFloods() async throws {
        sky.state.withLock { $0.code = 65 }
        let model = try model(settings())
        try await toTheMuseum(model)
        await model.go()
        for step in 0..<5 { try await give(0, lng: 2.35 + Double(step) * 0.0001) }
        #expect(await model.calculateAgain() == nil)
        #expect(sky.state.withLock(\.bodies).last?.contains("exclude_polygons") == true)
        // The driver does not mind them any more.
        model.settings.avoidFloods = false
        try await give(0, lng: 2.3505)
        #expect(await model.calculateAgain() == nil)
        #expect(sky.state.withLock(\.bodies).last?.contains("exclude_polygons") == false)
        model.stop()
    }

    @Test func withAStopAWayAroundAZoneIsAskedForToo() async throws {
        @Sendable nonisolated func leg(_ from: Double, _ to: Double) -> String {
            #"{"shape":"\#(Services.shape([(from, 2.35), (to, 2.35)]))","summary":{"time":150,"length":1.1}}"#
        }
        sky.state.withLock { $0.map = Self.zone }
        let settings = settings(weather: false)
        settings.avoidLowEmission = true
        let model = try model(settings)
        try await toTheMuseum(model)
        sky.state.withLock {
            $0.routes =
                #"{"trip":{"legs":[\#(leg(48.85, 48.855)),\#(leg(48.855, 48.87))],"#
                + #""summary":{"time":300,"length":2.2}}}"#
            $0.bodies = []
        }
        var stop = try #require(model.planner.plan?.destination)
        stop.point = Point(lat: 48.855, lng: 2.35)
        await model.addStop(stop)
        #expect(model.planner.plan?.stops.count == 1 && model.planner.zoneTrouble == .noWay)
        #expect(sky.state.withLock(\.bodies).contains { $0.contains("exclude_polygons") })
    }

    @Test func whoAvoidsZonesIsToldThatNothingIsLookedUp() async throws {
        let settings = settings(weather: false)
        settings.avoidLowEmission = true
        settings.lookups = false
        let model = try model(settings)
        try await toTheMuseum(model)
        #expect(model.planner.zoneTrouble == .unknown && sky.count("interpreter") == 0)
    }

    /// The zone is still looked up when the lookups are turned off: nothing more is told of the route.
    @Test func whoTurnsTheLookupsOffWhileARouteIsPlannedTellsNoMore() async throws {
        sky.state.withLock { ($0.map, $0.code) = (Self.zone, 65) }
        let settings = settings()
        settings.avoidLowEmission = true
        let model = try model(settings)
        await sky.map.close()
        let planning = Task { try await toTheMuseum(model) }
        try await sky.map.waited(1)
        let asked = sky.count("forecast")
        settings.lookups = false
        await sky.map.open()
        _ = try? await planning.value
        #expect(sky.count("forecast") == asked && sky.count("interpreter") == 1)
    }

    /// Straight up the street, and no other way.
    private nonisolated static let straight =
        #"{"trip":{"legs":[{"shape":"\#(Services.shape([(48.85, 2.35), (48.87, 2.35)]))","#
        + #""summary":{"time":300,"length":2.2}}],"summary":{"time":300,"length":2.2}}}"#

    @Test func whoAvoidsZonesIsToldWhenTheyCouldNotBeLookedUp() async throws {
        sky.state.withLock { $0.map = nil }
        let settings = settings(weather: false)
        settings.avoidLowEmission = true
        let model = try model(settings)
        try await toTheMuseum(model)
        #expect(model.planner.ways.count == 2 && model.planner.zoneTrouble == .unknown)
    }

    @Test func aZoneOnTheRouteIsToldOnTheWayAndAskedForOnce() async throws {
        sky.state.withLock { $0.map = Self.zone }
        let model = try model(settings(weather: false))
        await model.open(file: try corner.file(meters: 2000))
        await model.rules.ended()
        try await until { model.mayStart && !model.busy }
        await model.go()
        for step in 0..<110 where model.drive?.lowEmission == nil { try await give(Double(step) * 10) }
        #expect(model.drive?.lowEmission?.name == "Centre")
        model.stop()
        let asked = sky.count("interpreter")
        await model.open(try #require(model.routes.first))
        await model.rules.ended()
        #expect(sky.count("interpreter") == asked)
    }

    /// It is kept only when it is driven, and what was looked up before is kept with it then.
    @Test func theRulesOfACalculatedRouteAreKeptOnceItIsDriven() async throws {
        sky.state.withLock { $0.map = Self.zone }
        let model = try model(settings(weather: false))
        try await toTheMuseum(model)
        await model.rules.ended()
        let asked = sky.count("interpreter")
        await model.go()
        model.stop()
        model.closeRoute()
        await model.open(try #require(model.routes.first))
        await model.rules.ended()
        #expect(asked > 0 && sky.count("interpreter") == asked)
    }

    // MARK: Closed roads

    @Test func noRoadIsClosedInASimulation() async throws {
        let settings = corner.settings
        let model = try model(settings)
        try await toTheMuseum(model)
        let load = model.route?.info.load
        model.simulate()
        try await until { model.drive != nil }
        #expect(!model.mayCloseRoad)
        await model.closeRoadAhead()
        #expect(model.route?.info.load == load && model.avoided.closed.isEmpty && settings.underway == nil)
        model.stop()
    }

    @Test func aClosedRoadLeavesALineThatWasBroughtAsItIs() async throws {
        let settings = corner.settings
        let model = try model(settings)
        await model.open(file: try corner.file(meters: 2000))
        await model.go()
        for step in 0..<10 { try await give(Double(step) * 10) }
        let line = model.route?.info.geometry
        await model.closeRoadAhead()
        #expect(model.notice == L("closed_kept") && model.route?.info.geometry == line)
        #expect(model.avoided.closed.count == 1 && settings.underway?.closed == model.avoided.closed)
        // It is not on the list of the driver, and is over with the trip.
        #expect(model.avoided.entries.isEmpty)
        model.stop()
        #expect(model.avoided.closed.isEmpty)
    }

    @Test func aTripTakenUpAgainStillKeepsOffItsClosedRoads() async throws {
        let settings = corner.settings
        let first = try model(settings)
        await first.open(file: try corner.file(meters: 2000))
        await first.go()
        for step in 0..<10 { try await give(Double(step) * 10) }
        await first.closeRoadAhead()
        let closed = first.avoided.closed

        let store = UserDefaults(suiteName: corner.folder.lastPathComponent) ?? .standard
        let again = Settings(store: store)
        #expect(again.underway?.closed == closed && closed.count == 1)
        let second = try model(again)
        await second.start()
        await second.goOn()
        #expect(second.driving && second.avoided.closed == closed)
        second.stop()
    }

    @Test func aCalculatedRouteGoesAroundAClosedRoad() async throws {
        let model = try model(corner.settings)
        try await toTheMuseum(model)
        await model.go()
        for step in 0..<10 { try await give(Double(step) * 10) }
        let first = model.route?.info.load
        // Every way goes through it, and through the places tried further on.
        sky.state.withLock { $0.routes = Self.straight }
        let asked = sky.count("/route")
        await model.closeRoadAhead()
        #expect(model.problem == L("closed_no_way") && model.route?.info.load == first)
        #expect(sky.count("/route") - asked >= 3)
        // Only the place that was marked is kept off.
        #expect(model.avoided.closed.count == 1)
        let around = Services.shape([(48.8508, 2.35), (48.8508, 2.36), (48.87, 2.36), (48.87, 2.35)])
        sky.state.withLock {
            $0.routes =
                #"{"trip":{"legs":[{"shape":"\#(around)","summary":{"time":420,"length":3.7}}],"#
                + #""summary":{"time":420,"length":3.7}}}"#
        }
        await model.closeRoadAhead()
        #expect(model.route?.info.load != first)
        #expect(model.notice == L("closed_around"))
        model.stop()
    }

    @Test func aRoadClosedOnOneTripIsNotOfTheNext() async throws {
        let settings = corner.settings
        let model = try model(settings)
        try await toTheMuseum(model)
        await model.go()
        for step in 0..<10 { try await give(Double(step) * 10) }
        let load = model.route?.info.load
        await sky.held.close()
        let late = Task { await model.closeRoadAhead() }
        try await sky.held.waited(1)
        // Kept before the answer comes: the system can close the app meanwhile.
        #expect(model.avoided.closed.count == 1 && settings.underway?.closed == model.avoided.closed)
        model.stop()
        await model.go()
        for step in 0..<10 { try await give(Double(step) * 10) }
        #expect(model.driving && !model.closing && model.avoided.closed.isEmpty)
        await sky.held.open()
        await late.value
        #expect(model.avoided.closed.isEmpty && settings.underway?.closed.isEmpty != false)
        #expect(model.problem == nil && model.notice == nil && model.route?.info.load == load)
        model.stop()
    }

    // MARK: Places the driver marked

    private func drives(_ model: DriveModel) async throws {
        await model.open(file: try corner.file(meters: 2000))
        await model.go()
        for step in 0..<10 { try await give(Double(step) * 10) }
    }

    @Test func aMarkWithNoChoiceIsAHoleAndCanBeTakenBack() async throws {
        let model = try model(corner.settings)
        try await drives(model)
        model.markAlert()
        #expect(model.ownAlerts.choosing)
        try await until { !model.ownAlerts.choosing }
        #expect(model.ownAlerts.all.map(\.kind) == [.hole] && model.ownAlerts.all.first?.madeDay != nil)
        // The time to take it back is short in a test.
        model.ownAlerts.second = .seconds(60)
        model.markAlert()
        model.ownAlerts.choose(.camera)
        #expect(model.ownAlerts.all.count == 2)
        model.ownAlerts.undo()
        #expect(model.ownAlerts.all.map(\.kind) == [.hole] && model.ownAlerts.fresh == nil)
        // The same one is not there twice.
        model.markAlert()
        model.ownAlerts.choose(.hole)
        #expect(model.ownAlerts.all.count == 1)
        model.stop()
    }

    @Test func aMarkIsToldTheNextTimeAndNotWithTheSwitchOff() async throws {
        let model = try model(corner.settings)
        #expect(
            model.ownAlerts.add(
                from: AlertFile.written([
                    OwnAlert(
                        id: 1, kind: .bump, lat: 48.855, lng: 2.35, courseDeg: 0, street: "A & B <C>", madeDay: 20_000)
                ])))
        try await drives(model)
        for step in 10..<50 where model.drive?.own == nil { try await give(Double(step) * 10) }
        #expect(model.drive?.own?.kind == .bump)
        model.settings.ownAlerts = false
        try await give(500)
        #expect(model.drive?.own == nil && !model.marksAlerts)
        model.stop()

        let later = OwnAlerts(folder: corner.folder.appending(path: "shelf"))
        #expect(later.load() && later.all == model.ownAlerts.all)
        #expect(later.all.first?.street == "A & B <C>" && later.all.first?.madeDay == 20_000)
    }

    @Test func noMarkIsMadeInASimulation() async throws {
        let model = try model(corner.settings)
        await model.open(file: try corner.file(meters: 2000))
        model.simulate()
        model.markAlert()
        #expect(!model.ownAlerts.choosing && !model.marksAlerts)
        model.stop()
    }

    @Test(arguments: [
        "", "no file", "<gpx/>",
        "<!DOCTYPE gpx><gpx xmlns:dw=\"https://github.com/drawnway/drawnway/gpx\"><wpt lat=\"1\" lon=\"1\"><name>hole</name><extensions><dw:course>1</dw:course></extensions></wpt></gpx>",
        "<gpx><wpt lat=\"1\" lon=\"1\"><name>Home</name></wpt></gpx>",
        "<gpx xmlns:dw=\"https://github.com/drawnway/drawnway/gpx\"><wpt lat=\"91\" lon=\"1\"><name>hole</name><extensions><dw:course>1</dw:course></extensions></wpt></gpx>",
    ])
    func aFileOfAnythingElseIsRefused(_ text: String) {
        #expect(AlertFile.read(Data(text.utf8)) == nil)
    }

    @Test func aFileOfTheAndroidAppIsRead() throws {
        let file = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="Drawnway" xmlns="http://www.topografix.com/GPX/1/1" xmlns:dw="https://github.com/drawnway/drawnway/gpx">
            <wpt lat="48.85" lon="2.35"><name>camera</name><extensions><dw:course>90.0</dw:course><dw:day>20000</dw:day><dw:street>Rue &amp; Co</dw:street></extensions></wpt>
            </gpx>
            """
        let mark = try #require(AlertFile.read(Data(file.utf8))?.first)
        #expect(mark.kind == .camera && mark.courseDeg == 90 && mark.street == "Rue & Co" && mark.madeDay == 20_000)
    }

    @Test func aFileThatHidesADocumentTypeIsNotRead() throws {
        let file =
            "<gpx version=\"1.1\"><wpt lat=\"48.85\" lon=\"2.35\"><type>hole</type></wpt></gpx>"
        let typed = "<?xml version=\"1.0\"?><!DOCTYPE gpx [<!ENTITY a \"hole\">]>" + file
        #expect(AlertFile.read(Data(typed.utf8)) == nil)
        #expect(AlertFile.read(try #require(typed.data(using: .utf16))) == nil)
        #expect(AlertFile.read(Data("<?xml version=\"1.0\" encoding=\"UTF-7\"?>\(file)".utf8)) == nil)
    }

    @Test func theOldestMarksGoWhenThereAreTooMany() {
        let marks = (0..<OwnAlerts.most + 3).map { at in
            OwnAlert(
                id: 0, kind: .hole, lat: Double(at) / 1000, lng: 2, courseDeg: 0, street: nil, madeDay: nil)
        }
        let kept = OwnAlerts.added([], marks)
        #expect(kept.count == OwnAlerts.most && kept.first?.lat == 0.003)
        #expect(Set(kept.map(\.id)).count == kept.count)
    }

    // MARK: Rest stops

    @Test func restStopsAheadAreListedAndShown() async throws {
        sky.state.withLock {
            $0.map = """
                {"elements":[{"type":"node","id":1,"lat":48.855,"lon":2.3503,"tags":{"highway":"rest_area"}},
                {"type":"node","id":2,"lat":48.858,"lon":2.3503,"tags":{"amenity":"toilets","opening_hours":"24/7"}}]}
                """
        }
        let model = try model(corner.settings)
        await model.open(file: try corner.file(meters: 2000))
        #expect(model.nearbyTargets.contains(.rest))
        model.lookNearby(for: .rest)
        await model.nearby.ended()
        guard case .found(let found) = model.nearby.stage else { return #expect(Bool(false)) }
        #expect(found.places.map(\.shownName) == [L("rest_area"), L("rest_toilets")])
        #expect(found.open == [found.places[1].position: true])
    }
}
