import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// A street due north for a route of 400 m, whose middle the map tells something of, and a way around it.
actor Streets {
    enum Ways { case around, none, noAnswer }

    static let wrongWay = #"{"use":"road","traversability":"forward","forward":false,"names":["One Way"]}"#
    static let fine = #"{"use":"road","traversability":"both","forward":true,"names":["Main Street"]}"#

    private(set) var ways: [String] = []
    private(set) var looks = 0
    /// What the map services were asked of the turns, and what they say.
    private(set) var turnsAsked: [String] = []
    private var turns: String? = #"{"elements":[]}"#
    private var middle: String
    private var answers: Ways

    init(middle: String = Streets.wrongWay, _ answers: Ways = .around) {
        self.middle = middle
        self.answers = answers
    }

    func now(_ answers: Ways) { self.answers = answers }
    /// Nothing: no service answers.
    func now(turns: String?) { self.turns = turns }
    /// Whether the map services keep the driver waiting, or cannot be reached at all.
    private var held = false
    private var offline = false
    func hold(_ held: Bool) { self.held = held }
    func cut(_ offline: Bool) { self.offline = offline }

    /// Nobody may go straight on in the middle of the street.
    static let noStraightOn = ban(#""restriction":"no_straight_on""#)

    static func ban(_ tags: String) -> String {
        """
        {"elements":[{"type":"relation","id":1,"tags":{"type":"restriction",\(tags)},"members":[
        {"type":"way","ref":10,"role":"from","geometry":[{"lat":48.85,"lon":2.35},{"lat":48.8518,"lon":2.35}]},
        {"type":"node","ref":11,"role":"via","lat":48.8518,"lon":2.35},
        {"type":"way","ref":12,"role":"to","geometry":[{"lat":48.8518,"lon":2.35},{"lat":48.8536,"lon":2.35}]}]}]}
        """
    }

    nonisolated var service: RoadService { RoadService(between: 0) { try await self.answer($0) } }

    private func answer(_ request: URLRequest) async throws -> (Data, Int) {
        let body = request.httpBody ?? Data()
        if request.url?.lastPathComponent == "trace_attributes" {
            looks += 1
            return (Data(try roads(body).utf8), 200)
        }
        if request.url?.lastPathComponent == "interpreter" {
            // The rules of the road are another question, which these tests say nothing of.
            if String(decoding: body, as: UTF8.self).contains("low_emission_zone") {
                if offline { throw URLError(.notConnectedToInternet) }
                return (Data(#"{"elements":[]}"#.utf8), 200)
            }
            turnsAsked.append(request.url?.host() ?? "")
            if offline { throw URLError(.notConnectedToInternet) }
            while held { await Task.yield() }
            guard let turns else { return (Data(), 504) }
            return (Data(turns.utf8), 200)
        }
        ways.append(String(decoding: body, as: UTF8.self))
        switch answers {
        case .noAnswer: throw URLError(.notConnectedToInternet)
        case .none: return (Data(#"{"error_code":442}"#.utf8), 400)
        case .around: break
        }
        struct Asked: Decodable {
            struct Place: Decodable { let lat, lon: Double }
            let locations: [Place]
        }
        let places = try JSONDecoder().decode(Asked.self, from: body).locations
        guard let first = places.first, let last = places.last else { throw URLError(.badURL) }
        // Each way around is another street.
        let aside = 2.35 + 0.003 * Double(ways.count)
        let line = [(first.lat, first.lon), (first.lat, aside), (last.lat, aside), (last.lat, last.lon)]
        return (
            Data(
                """
                {"trip":{"legs":[{"shape":"\(Services.shape(line))","summary":{"time":60,"length":0.6}}],
                "summary":{"time":60,"length":0.6}}}
                """.utf8), 200
        )
    }

    /// The middle of the street is between 48.8512 and 48.8524. A street beside it is a good one.
    private func roads(_ body: Data) throws -> String {
        struct Asked: Decodable {
            struct Place: Decodable { let lat, lon: Double }
            let shape: [Place]
        }
        let points = try JSONDecoder().decode(Asked.self, from: body).shape.map { place in
            let inside = (48.8512...48.8524).contains(place.lat) && place.lon < 2.3505
            return #"{"edge_index":\#(inside ? 1 : 0),"type":"matched"}"#
        }
        return #"{"edges":[\#(Self.fine),\#(middle)],"matched_points":[\#(points.joined(separator: ","))]}"#
    }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct RouteCheckTests {
    private let corner = Corner()
    private nonisolated static let closedOnSundays = """
        {"elements":[{"type":"way","id":1,"tags":{"name":"Main Street",
        "motor_vehicle:conditional":"no @ (Su 00:00-24:00)"},
        "geometry":[{"lat":48.8509,"lon":2.35},{"lat":48.8527,"lon":2.35}]}]}
        """
    /// Noon, far from any change of day.
    private nonisolated static let sunday: Date = {
        let noon = Date(timeIntervalSince1970: 20_814 * 86_400 + 43_200)
        return noon.addingTimeInterval(-Double(TimeZone.current.secondsFromGMT(for: noon)))
    }()

    private func model(
        _ streets: Streets, lookups: Bool = true, closed: String = "", _ positions: NoPositions = NoPositions()
    )
        throws -> DriveModel
    {
        let settings = corner.settings
        settings.lookups = lookups
        positions.place = Point(lat: 48.85, lng: 2.35)
        return try corner.model(
            settings, positions: positions, service: streets.service,
            roads: { $0.path().contains("/closed/") ? Data(closed.utf8) : Data() })
    }

    private func looked(_ model: DriveModel) async {
        await model.limitsFound()
        await model.looked()
    }

    private func open(_ model: DriveModel) async throws {
        await model.open(file: try corner.file())
        await looked(model)
    }

    @Test func aTripDoesNotStartAgainstTheTraffic() async throws {
        let model = try model(Streets())
        try await open(model)
        #expect(model.question.map(\.kind) == [.wrongWay])
        #expect(model.question.first?.text == L("ask_wrong_way", "One Way"))
        #expect(model.forbidden == .first && !model.mayStart)
        await model.go()
        #expect(!model.driving && model.problem == L("forbidden_first"))
        // It is not the driver's to keep.
        await model.keepAsDrawn()
        #expect(model.question.count == 1)
    }

    @Test func aWayAroundIsPutInTheLineAndKept() async throws {
        let streets = Streets()
        let model = try model(streets)
        try await open(model)
        let drawn = model.route?.info.geometry
        await model.goAround([])
        await looked(model)
        #expect(model.route?.corrected == true && model.route?.info.geometry != drawn)
        #expect(model.problems.isEmpty && model.mayStart)
        #expect(await streets.ways.count == 1)
        #expect(model.goneAround.map(\.kind) == [.wrongWay])
        // The line as drawn is still there, and cannot be driven.
        await model.show(corrected: false)
        await looked(model)
        #expect(model.route?.info.geometry == drawn)
        #expect(model.forbidden == .choose && model.question.isEmpty)
        #expect(model.goneAround.isEmpty)
        await model.show(corrected: true)

        // Another day, with no network.
        await streets.now(.noAnswer)
        let again = try self.model(streets)
        await again.start()
        await again.open(try #require(again.routes.first))
        await looked(again)
        #expect(again.route?.corrected == true && again.mayStart)
        await again.go()
        #expect(again.driving)
        again.stop()
    }

    @Test func withNoWayAroundTheDriverIsToldAndMayGo() async throws {
        let model = try model(Streets(.none))
        try await open(model)
        await model.goAround([])
        #expect(model.correction == .noneFound && model.forbidden == .remains)
        await model.go()
        #expect(model.driving)
        model.stop()
    }

    @Test func withNoAnswerTheDriverMayGoOrAskAgain() async throws {
        let streets = Streets(.noAnswer)
        let model = try model(streets)
        try await open(model)
        await model.goAround([])
        #expect(model.forbidden == .unsolved && model.mayStart && !model.busy)
        await streets.now(.around)
        model.askAgain()
        await model.goAround([])
        #expect(model.route?.corrected == true)
    }

    @Test func aStreetOfTheListIsOnlyAskedAbout() async throws {
        let streets = Streets(middle: Streets.fine)
        let model = try model(streets)
        try await open(model)
        #expect(model.question.isEmpty && model.mayStart)
        await model.avoid(spot: Point(lat: 48.8518, lng: 2.35))
        await model.looked()
        #expect(model.question.map(\.kind) == [.refusedSpot])
        // The line that was brought stays until the driver says so.
        #expect(model.route?.corrected == false && model.mayStart)
        #expect(await streets.ways.isEmpty)
        await model.keepAsDrawn()
        #expect(model.question.isEmpty && model.problems.count == 1)

        let again = try self.model(streets)
        await again.start()
        await again.open(try #require(again.routes.first))
        await looked(again)
        #expect(again.problems.count == 1 && again.question.isEmpty)
    }

    @Test func aSpotOfTheListIsGoneAroundAfterAYes() async throws {
        let model = try model(Streets(middle: Streets.fine))
        try await open(model)
        await model.avoid(spot: Point(lat: 48.8518, lng: 2.35))
        await model.looked()
        await model.goAround([])
        #expect(model.route?.corrected == false)
        await model.goAround(model.question)
        await looked(model)
        #expect(model.route?.corrected == true && model.problems.isEmpty)
    }

    @Test func aStreetClosedOnSundaysIsForbiddenThenOnly() async throws {
        let model = try model(Streets(middle: Streets.fine), closed: Self.closedOnSundays)
        model.clock = { Self.sunday }
        try await open(model)
        #expect(model.question.map(\.kind) == [.closedNow])
        #expect(!model.mayStart)
        await model.goAround([])
        await looked(model)
        #expect(model.route?.corrected == true)

        // On Monday the line is the one that was brought.
        model.clock = { Self.sunday + 86_400 }
        await model.open(try #require(model.routes.first))
        await looked(model)
        #expect(model.route?.corrected == false && model.problems.isEmpty && model.mayStart)
    }

    @Test func aCorrectedLineIsAskedAboutANewSpotAndChangedAgain() async throws {
        let streets = Streets()
        let model = try model(streets)
        try await open(model)
        await model.goAround([])
        await looked(model)
        let first = try #require(model.route?.info)
        await model.avoid(spot: Point(lat: 48.8518, lng: 2.353))
        await model.looked()
        #expect(model.question.map(\.kind) == [.refusedSpot] && model.mayStart)
        await model.goAround(model.question)
        #expect(model.correction == .none && model.route?.corrected == true)
        #expect(model.route?.info.load != first.load)
        #expect(await streets.ways.count == 2)
        // The line that was brought is as it was.
        await model.show(corrected: false)
        #expect(model.route?.info.geometry.allSatisfy { $0.lng == 2.35 } == true)
    }

    @Test func aWayAroundIsAskedForAtTheTimeOfLeaving() async throws {
        let streets = Streets()
        let model = try model(streets)
        try await open(model)
        await model.goAround([])
        #expect(await streets.ways.first?.contains("date_time") == true)
    }

    /// What the phone knows is looked at before the trip, also by a driver who taps Start at once.
    @Test func startWaitsForWhatThePhoneKnows() async throws {
        let streets = Streets()
        let model = try model(streets)
        try await open(model)
        let again = try self.model(streets, lookups: false)
        await again.start()
        await again.open(try #require(again.routes.first))
        await again.go()
        #expect(!again.driving && again.forbidden == .first)
    }

    @Test func aStreetThatClosesWhileTheRouteIsOpenIsFoundOnStart() async throws {
        let model = try model(Streets(middle: Streets.fine), closed: Self.closedOnSundays)
        model.clock = { Self.sunday - 86_400 }
        try await open(model)
        #expect(model.problems.isEmpty && model.mayStart)
        model.clock = { Self.sunday }
        await model.go()
        #expect(!model.driving && model.problems.map(\.kind) == [.closedNow])
    }

    @Test func aStreetThatClosesWhileTheLocationIsAskedForIsFoundToo() async throws {
        let positions = NoPositions()
        positions.place = Point(lat: 48.85, lng: 2.35)
        let model = try model(Streets(middle: Streets.fine), closed: Self.closedOnSundays, positions)
        model.clock = { Self.sunday - 86_400 }
        try await open(model)
        positions.asked = { model.clock = { Self.sunday } }
        await model.go()
        #expect(!model.driving && model.forbidden == .first && model.problem == L("forbidden_first"))
    }

    /// It went around what was closed on Sunday. The line that was brought is good again.
    @Test func aWayAroundOfAnotherDayIsNotDriven() async throws {
        let model = try model(Streets(middle: Streets.fine), closed: Self.closedOnSundays)
        model.clock = { Self.sunday }
        try await open(model)
        await model.goAround([])
        await looked(model)
        #expect(model.route?.corrected == true)
        model.clock = { Self.sunday + 86_400 }
        await model.go()
        #expect(!model.driving && model.route?.corrected == false)
        await looked(model)
        await model.go()
        #expect(model.driving)
        model.stop()
    }

    @Test func whatClosesAfterNoWayWasFoundIsAskedAboutAnew() async throws {
        let model = try model(Streets(.none), closed: Self.closedOnSundays)
        model.clock = { Self.sunday - 86_400 }
        try await open(model)
        await model.goAround([])
        model.lookAtRoute()
        await model.looked()
        // The same as before: the driver was told, and may go.
        #expect(model.correction == .noneFound && model.mayStart)
        model.clock = { Self.sunday }
        model.lookAtRoute()
        await model.looked()
        #expect(model.correction == .none && !model.mayStart)
        #expect(model.question.contains { $0.kind == .closedNow })
    }

    @Test func aNewSpotOnACorrectedLineIsAskedAboutWithNoLookups() async throws {
        let model = try model(Streets())
        try await open(model)
        await model.goAround([])
        model.settings.lookups = false
        await model.avoid(spot: Point(lat: 48.8518, lng: 2.353))
        await model.looked()
        #expect(model.route?.corrected == true && model.question.map(\.kind) == [.refusedSpot])
        await model.keepAsDrawn()
        #expect(model.question.isEmpty && model.problems.count == 1)
    }

    @Test func aNewSpotIsAskedAboutAfterNoWayWasFound() async throws {
        let model = try model(Streets(.none))
        try await open(model)
        await model.goAround([])
        #expect(model.correction == .noneFound && model.question.isEmpty)
        await model.avoid(spot: Point(lat: 48.8505, lng: 2.35))
        await model.looked()
        #expect(model.question.contains { $0.kind == .refusedSpot })
    }

    /// Nor that there was none: it was not looked for with what is on the list now.
    @Test(arguments: [Streets.Ways.around, .none, .noAnswer])
    func aWayAroundForAnOlderListIsNotTaken(ways: Streets.Ways) async throws {
        let model = try model(Streets(ways))
        try await open(model)
        let going = Task { await model.goAround([]) }
        while model.correction != .asking { await Task.yield() }
        try model.avoided.add(.spot(point: Point(lat: 48.8518, lng: 2.353)), name: nil)
        await going.value
        #expect(model.route?.corrected == false && model.correction == .none && !model.question.isEmpty)
    }

    @Test func startWaitsForALookThatTookThePlaceOfAnother() async throws {
        let model = try model(Streets())
        try await open(model)
        model.checked = nil
        let before = model.looking
        let going = Task { await model.go() }
        while model.looking == before { await Task.yield() }
        // The first look ends with nothing to say, long before the last of these.
        for _ in 0..<300 {
            model.lookAtRoute()
            await Task.yield()
        }
        await going.value
        #expect(!model.driving && model.problem == L("forbidden_first"))
    }

    @Test func aClosedStreetIsFoundOnceItsFileCanBeHad() async throws {
        let offline = OSAllocatedUnfairLock(initialState: true)
        let settings = corner.settings
        settings.lookups = true
        let model = try corner.model(
            settings, service: Streets(middle: Streets.fine).service,
            roads: { url in
                guard url.path().contains("/closed/") else { return Data() }
                if offline.withLock(\.self) { throw URLError(.notConnectedToInternet) }
                return Data(Self.closedOnSundays.utf8)
            })
        model.clock = { Self.sunday }
        model.minute = .milliseconds(5)
        try await open(model)
        #expect(model.problems.isEmpty)
        offline.withLock { $0 = false }
        while model.problems.isEmpty { try await Task.sleep(for: .milliseconds(5)) }
        #expect(model.problems.map(\.kind) == [.closedNow])
        model.closeRoute()
    }

    @Test func theSameFileAgainOpensWithItsWayAround() async throws {
        let model = try model(Streets())
        try await open(model)
        await model.goAround([])
        try await open(model)
        #expect(model.route?.corrected == true && model.routes.count == 1)
    }

    @Test func eachDirectionHasItsOwnWayAround() async throws {
        let model = try model(Streets())
        try await open(model)
        await model.goAround([])
        await looked(model)
        await model.turnAround()
        await looked(model)
        #expect(model.route?.reversed == true && model.route?.corrected == false)
        #expect(model.question.map(\.kind) == [.wrongWay])
        await model.turnAround()
        #expect(model.route?.corrected == true)
    }

    @Test func nothingIsAskedOfTheNetworkWithoutAYes() async throws {
        let streets = Streets()
        let model = try model(streets, lookups: false)
        try await open(model)
        #expect(await streets.looks == 0)
        #expect(model.checked?.found.roadsChecked == false)
        #expect(model.mayStart)
    }

    @Test func closingTheRouteCallsOffTheWayAround() async throws {
        let streets = Streets()
        let model = try model(streets)
        try await open(model)
        let going = Task { await model.goAround([]) }
        while model.correction != .asking { await Task.yield() }
        model.closeRoute()
        await going.value
        #expect(model.route == nil && model.correction == .none && !model.busy)
    }

    // MARK: Banned turns

    @Test func aTripDoesNotStartThroughABannedTurn() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.now(turns: Streets.noStraightOn)
        let model = try model(streets)
        try await open(model)
        #expect(model.question.map(\.kind) == [.bannedTurn])
        #expect(model.checked?.found.turnsChecked == true && !model.mayStart)
        #expect(await streets.turnsAsked.count == 1)
    }

    @Test func whatIsKnownOfTheTurnsIsKeptWithTheRoute() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.now(turns: Streets.noStraightOn)
        try await open(try model(streets))
        await streets.now(turns: nil)
        let again = try model(streets)
        try await open(again)
        #expect(again.problems.map(\.kind) == [.bannedTurn])
        #expect(await streets.turnsAsked.count == 1)
    }

    @Test func withNoMapServiceTheRouteStillStartsAndTheOtherOneWasAsked() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.now(turns: nil)
        let model = try model(streets)
        try await open(model)
        #expect(await streets.turnsAsked == ["overpass.private.coffee", "overpass.openstreetmap.fr"])
        #expect(model.checked?.found.turnsChecked == false && model.mayStart)
        // Both are left alone for a while.
        model.lookAtRoute()
        await model.looked()
        #expect(await streets.turnsAsked.count == 2)
    }

    @Test func noMapServiceIsAskedOfTheTurnsWithoutAYes() async throws {
        let streets = Streets(middle: Streets.fine)
        let model = try model(streets, lookups: false)
        try await open(model)
        #expect(await streets.turnsAsked.isEmpty)
    }

    @Test func aCalculatedRouteIsNotAskedAbout() async throws {
        let services = Services()
        let settings = corner.settings
        settings.lookups = true
        let positions = NoPositions()
        positions.place = Point(lat: 48.85, lng: 2.35)
        let model = try corner.model(settings, positions: positions, service: services.service)
        await model.routes(
            to: FoundPlace(
                name: "Museum", detail: "", point: Point(lat: 48.87, lng: 2.35), awayM: nil, isStreet: false,
                approximate: false))
        // Driven, it is kept. Opened from there it is a route like any other, but for who made it.
        await model.go()
        #expect(model.driving)
        model.stop()
        model.closeArrival()
        model.closeRoute()
        await model.open(try #require(model.routes.first))
        await looked(model)
        #expect(model.route?.kept?.searched != nil && model.route?.calculated == false)
        #expect(
            await !services.asked.contains {
                $0.url?.lastPathComponent == "interpreter"
                    && !String(decoding: $0.httpBody ?? Data(), as: UTF8.self).contains("low_emission_zone")
            })
    }

    /// A service that is overloaded says so in an answer that looks like any other.
    @Test func anAnswerThatSaysNothingIsNotAskedForAgainAndAgain() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.now(turns: #"{"remark":"runtime error: Query timed out","elements":[]}"#)
        let model = try model(streets)
        try await open(model)
        for _ in 0..<3 {
            model.lookAtRoute()
            await model.looked()
        }
        #expect(await streets.turnsAsked == ["overpass.private.coffee", "overpass.openstreetmap.fr"])
        #expect(model.checked?.found.turnsChecked == false)
    }

    @Test func aStreetClosedNowIsForbiddenWithoutTheFilesOfTheClosedRoads() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.now(turns: Self.closedOnSundays)
        let settings = corner.settings
        settings.lookups = true
        let model = try corner.model(
            settings, service: streets.service,
            roads: { url in
                guard url.path().contains("/closed/") else { return Data() }
                throw URLError(.timedOut)
            })
        model.clock = { Self.sunday }
        try await open(model)
        #expect(model.problems.map(\.kind) == [.closedNow] && !model.mayStart)
    }

    @Test func whileTheAnswerIsOnItsWayNothingIsAskedTwiceNorDuringTheTrip() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.hold(true)
        let model = try model(streets)
        await model.open(file: try corner.file())
        await model.limitsFound()
        while await streets.turnsAsked.isEmpty { await Task.yield() }
        model.lookAtRoute()
        await model.seen()
        await model.go()
        #expect(model.driving)
        model.lookAtRoute()
        await streets.hold(false)
        await model.looked()
        #expect(model.checked?.found.turnsChecked == true)
        #expect(await streets.turnsAsked.count == 1)
    }

    @Test func aTripAsksNothingOfTheTurns() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.cut(true)
        let model = try model(streets)
        try await open(model)
        await model.go()
        await model.looked()
        let asked = await streets.turnsAsked.count
        await streets.cut(false)
        model.lookAtRoute()
        await model.looked()
        #expect(await streets.turnsAsked.count == asked)
    }

    @Test func withTheNetworkBackTheTurnsAreAskedAtOnce() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.now(turns: Streets.noStraightOn)
        await streets.cut(true)
        let model = try model(streets)
        try await open(model)
        #expect(model.checked?.found.turnsChecked == false)
        await streets.cut(false)
        model.lookAtRoute()
        await model.looked()
        #expect(model.problems.map(\.kind) == [.bannedTurn])
    }

    @Test func rulesOfAnotherLineAreAskedForAgain() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.now(turns: Streets.noStraightOn)
        let first = try model(streets)
        try await open(first)
        let id = try #require(first.route?.kept?.id)
        await first.shelf.keep(
            rules: "of another line", under: try Data(contentsOf: corner.file()), of: id, reversed: false,
            corrected: false)
        let again = try model(streets)
        try await open(again)
        #expect(again.problems.map(\.kind) == [.bannedTurn])
        #expect(await streets.turnsAsked.count == 2)
    }

    @Test func aTurnThatIsBannedLaterIsToldWhenTheTimeComes() async throws {
        let streets = Streets(middle: Streets.fine)
        await streets.now(turns: Streets.ban(#""restriction:conditional":"no_straight_on @ (Su 12:30-17:00)""#))
        let model = try model(streets)
        model.clock = { Self.sunday }
        model.minute = .milliseconds(5)
        try await open(model)
        #expect(model.problems.isEmpty && model.checked?.found.turnsChecked == true)
        model.clock = { Self.sunday + 3_600 }
        while model.problems.isEmpty { try await Task.sleep(for: .milliseconds(5)) }
        #expect(model.problems.map(\.kind) == [.bannedTurn])
        model.closeRoute()
    }
}
