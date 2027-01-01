import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

private func at(_ lat: Double, _ lng: Double = 2.35) -> Point { Point(lat: lat, lng: lng) }

struct DrawingTests {
    private let road: [Point] = [at(48.85), at(48.855, 2.351), at(48.86)]

    /// Three points, with the two roads between them found.
    private var drawn: Drawing {
        var drawing = Drawing()
        for lat in [48.85, 48.86, 48.87] { drawing.add(at(lat)) }
        drawing.solved(0, .road(road, seconds: 60))
        drawing.solved(1, .road([at(48.86), at(48.865, 2.351), at(48.87)], seconds: 60))
        return drawing
    }

    @Test func eachPointAsksForOneRoadAndKeepsTheOthers() {
        var drawing = Drawing()
        drawing.add(at(48.85))
        #expect(drawing.pending == nil && !drawing.whole)
        drawing.add(at(48.86))
        #expect(drawing.pending == LegRequest(id: 0, from: at(48.85), to: at(48.86)))
        drawing.solved(0, .road(road, seconds: 60))
        drawing.add(at(48.87))
        #expect(drawing.pending?.id == 1)
        #expect(drawing.trace.lines[0] == road)
        #expect(drawing.trace.line.count == 4)
    }

    @Test func movingAPointChangesOnlyTheLegsThatTouchIt() {
        var drawing = drawn
        drawing.move(2, to: at(48.88))
        #expect(drawing.trace.lines[0] == road)
        #expect(drawing.trace.legs.map(\.isWaiting) == [false, true])
        drawing.move(1, to: at(48.861))
        #expect(drawing.trace.legs.map(\.isWaiting) == [true, true])
    }

    @Test(arguments: [(0, 1), (1, 1), (2, 1)])
    func aPointTakenAwayLeavesOneLeg(_ index: Int, _ legs: Int) {
        var drawing = drawn
        drawing.remove(index)
        #expect(drawing.trace.spots.count == 2 && drawing.trace.legs.count == legs)
        // Only the one in the middle leaves a road to find.
        #expect(drawing.waiting == (index == 1))
        drawing.remove(0)
        drawing.remove(0)
        #expect(drawing.trace == Trace())
    }

    @Test func anAnswerReachesALegThatWasUndone() {
        var drawing = Drawing()
        drawing.add(at(48.85))
        drawing.add(at(48.86))
        drawing.undo()
        drawing.solved(0, .road(road, seconds: nil))
        drawing.redo()
        #expect(!drawing.waiting && drawing.trace.line == road)
        drawing.undo()
        drawing.undo()
        #expect(!drawing.canUndo && drawing.trace == Trace())
    }

    @Test func aLockedLegHoldsItsEnds() {
        var drawing = drawn
        drawing.toggleLock(0)
        let before = drawing
        drawing.move(0, to: at(48.8))
        drawing.move(1, to: at(48.8))
        drawing.remove(1)
        drawing.insert(on: 0, at: at(48.8))
        #expect(drawing == before)
        #expect(drawing.isFree(2))
    }

    @Test func aLegBeforeALockedOneJoinsTheWayItRuns() {
        var drawing = Drawing()
        drawing.add(at(48.84))
        drawing.add(at(48.85))
        drawing.addByHand([at(48.851), at(48.852)])
        #expect(drawing.pending?.onto == [at(48.85), at(48.851), at(48.852)])
        var locked = drawn
        locked.toggleLock(1)
        locked.insert(on: 0, at: at(48.855, 2.36))
        #expect(locked.pending?.onto.isEmpty == true)
        locked.solved(locked.pending?.id ?? -1, .noRoad)
        #expect(locked.pending?.onto == [at(48.86), at(48.865, 2.351), at(48.87)])
    }

    @Test func aLineDrawnByHandIsKeptAsItIs() {
        var drawing = Drawing()
        drawing.addByHand([at(48.85), at(48.85), at(48.851, 2.352), at(48.86)])
        #expect(drawing.whole && drawing.trace.line == [at(48.85), at(48.851, 2.352), at(48.86)])
        drawing.addByHand([at(48.861), at(48.87)])
        #expect(drawing.trace.lines[1] == [at(48.86), at(48.861), at(48.87)])
        let before = drawing
        drawing.addByHand([])
        drawing.addByHand([at(48.87)])
        #expect(drawing == before)
    }

    @Test func aRoadThatIsNotThereIsToldApartFromNoAnswer() {
        var drawing = Drawing()
        drawing.add(at(48.85))
        drawing.add(at(48.86))
        drawing.solved(0, .nobody)
        #expect(drawing.unanswered && !drawing.roadMissed && drawing.whole)
        drawing.askAgain()
        #expect(drawing.pending?.id == 0)
        drawing.solved(0, .noRoad)
        #expect(!drawing.unanswered && drawing.roadMissed)
    }

    @Test func noMoreThanTheMostPointsAndStops() {
        var drawing = Drawing()
        drawing.followRoads = false
        for index in 0...Drawing.mostPoints { drawing.add(at(48 + Double(index) * 0.001)) }
        #expect(drawing.trace.spots.count == Drawing.mostPoints && !drawing.canAdd)
        let before = drawing.trace
        drawing.insert(on: 0, at: at(47))
        drawing.addByHand([at(47), at(46)])
        #expect(drawing.trace == before)
        for index in 1...9 { drawing.toggleStop(index) }
        #expect(drawing.trace.spots.count(where: \.stop) == Trace.mostStops)
        drawing.toggleStop(1)
        #expect(drawing.trace.takesStops)
    }

    /// Its end was marked too, and becomes one more stop on the way when the route goes on.
    @Test(arguments: [false, true])
    func aLongerRouteHasNoMoreStopsThanTheMost(_ byHand: Bool) {
        var drawing = Drawing()
        for index in 0..<10 { drawing.add(at(48.85 + Double(index) * 0.001)) }
        drawing.toggleStop(9)
        for index in 1...8 { drawing.toggleStop(index) }
        if byHand { drawing.addByHand([at(48.86), at(48.87)]) } else { drawing.add(at(48.87)) }
        #expect(drawing.trace.spots.dropFirst().dropLast().count(where: \.stop) == Trace.mostStops)
        #expect(drawing.trace.spots.map(\.stop) == [false] + Array(repeating: true, count: 8) + [false, false])
    }

    @Test func aRouteBegunFromElsewhereKeepsTheStopsOfBefore() {
        var drawing = Drawing()
        for index in 0..<10 { drawing.add(at(48.85 + Double(index) * 0.001)) }
        for index in 0...8 { drawing.toggleStop(index) }
        drawing.leave(from: Spot(at: at(48.84)), joining: nil)
        // The old start is the one that is a stop no more.
        #expect(drawing.trace.spots.map(\.stop) == [false, false] + Array(repeating: true, count: 8) + [false])
        // Also when one of the stops is where the route began.
        var round = Drawing()
        for index in 0..<8 { round.add(at(48.85 + Double(index) * 0.001)) }
        for lat in [48.85, 48.87] { round.add(at(lat)) }
        for index in 0...8 { round.toggleStop(index) }
        round.leave(from: Spot(at: at(48.84)), joining: nil)
        #expect(round.trace.spots.map(\.stop) == [false, false] + Array(repeating: true, count: 8) + [false])
    }

    @Test func stepsGoRoundThePoints() {
        var drawing = drawn
        drawing.selectNext(by: -1)
        #expect(drawing.selected == 2)
        drawing.selectNext(by: 1)
        #expect(drawing.selected == 0)
        var empty = Drawing()
        empty.selectNext(by: 1)
        #expect(empty.selected == nil)
    }

    @Test func whatIsWrittenIsReadBackTheSame() throws {
        var drawing = drawn
        drawing.toggleStop(1)
        drawing.toggleLock(0)
        drawing.addByHand([at(48.871), at(48.872)])
        drawing.followRoads = false
        drawing.add(at(48.88))
        let file = try plannedRouteFile(plan: drawing.plan(named: "Home & back"), before: nil)
        let plan = try #require(readPlannedRoute(bytes: file))
        #expect(plan.name == "Home & back")
        let again = Drawing(plan).trace
        #expect(
            again.legs.map(\.way) == drawing.trace.legs.map(\.way)
                && again.legs.map(\.locked) == [true, false, false, false])
        #expect(again.spots == drawing.trace.spots)
    }
}

@MainActor
struct DrawerTests {
    private let corner = Corner()

    private func model(_ service: RoadService? = nil) throws -> DriveModel {
        try corner.model(service: service ?? Services().service)
    }

    private func draw(_ model: DriveModel) async throws -> Drawer {
        await model.startDrawing()
        let drawer = try #require(model.drawer)
        model.touch(at(48.85))
        model.touch(at(48.87))
        await drawer.solved()
        return drawer
    }

    @Test func aDrawnRouteIsKeptAndOpened() async throws {
        let model = try model()
        let drawer = try await draw(model)
        #expect(drawer.drawing.whole)
        await model.saveDrawing(as: "  Museum  ")
        #expect(model.drawer == nil)
        #expect(model.route?.name == "Museum" && model.routes.map(\.name) == ["Museum"])
        #expect(model.route?.calculated == false)
        #expect(await model.shelf.draft() == nil)
    }

    @Test func aRouteDrawnHereIsChangedInItsPlace() async throws {
        let model = try model()
        _ = try await draw(model)
        await model.saveDrawing(as: "")
        let first = try #require(model.routes.first)
        #expect(first.name == L("draw_unnamed"))
        await model.change(first)
        let drawer = try #require(model.drawer)
        #expect(drawer.drawing.whole && !drawer.losesWork && drawer.name == first.name)
        drawer.byHand = true
        model.drew(.drawn([at(48.871), at(48.88)]))
        await model.saveDrawing(as: "Longer")
        #expect(model.routes.map(\.id) == [first.id] && model.routes.map(\.name) == ["Longer"])
        #expect(model.routes[0].lengthM > first.lengthM + 500)
        #expect(model.route?.kept == model.routes[0])
    }

    /// The line somebody else made stays as it came, and what is drawn on it is another route.
    @Test func aRouteThatWasBroughtStaysAndAnotherIsKept() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        let brought = try #require(model.routes.first)
        let line = model.route?.info.geometry
        await model.change(brought)
        let drawer = try #require(model.drawer)
        #expect(drawer.drawing.trace.line == line)
        #expect(!drawer.drawing.isFree(0) && !drawer.drawing.isFree(1))
        drawer.edit { $0.addByHand([at(48.86), at(48.87)]) }
        await model.saveDrawing(as: "Mine")
        #expect(model.routes.map(\.name) == ["Mine", brought.name])
        #expect(model.route?.name == "Mine")
        await model.open(brought)
        #expect(model.route?.info.geometry == line)
    }

    /// A model of a driver at this place, with a route brought from 48.85 north. No road is found for them.
    private func away(at here: Point, meters: Int = 400) async throws -> DriveModel {
        let positions = NoPositions()
        positions.place = here
        let model = try corner.model(positions: positions)
        await model.start()
        await model.open(file: try corner.file(meters: meters))
        return model
    }

    @Test(arguments: [false, true])
    func theWayToARouteIsPutBeforeItAndItsLineStays(_ reversed: Bool) async throws {
        let here = at(48.84)
        let model = try await away(at: here)
        if reversed { await model.turnAround() }
        let line = try #require(model.route?.info.geometry)
        let brought = try #require(model.routes.first)
        #expect(model.startsAway)
        let joining = try #require(await model.joining())
        #expect(abs(joining.startM - here.meters(to: line[0])) < 1)
        await model.join(joining, near: false)
        let drawer = try #require(model.drawer)
        await drawer.solved()
        #expect(drawer.drawing.trace.line == [here] + line)
        #expect(drawer.drawing.trace.legs.map(\.locked) == [false, true] && drawer.losesWork)
        await model.saveDrawing(as: drawer.name)
        // The one that was brought is still there, as it came.
        #expect(model.routes.count == 2 && Set(model.routes.map(\.name)).count == 2)
        #expect(!model.startsAway)
        await model.open(brought, reversed: reversed)
        #expect(model.route?.info.geometry == line)
    }

    @Test func aRouteIsJoinedAtItsNearestPoint() async throws {
        let here = at(48.859, 2.36)
        let model = try await away(at: here, meters: 2000)
        let end = model.route?.info.geometry.last
        let joining = try #require(await model.joining())
        #expect(abs((joining.near?.skippedM ?? 0) - 1000) < 5)
        await model.join(joining, near: true)
        let trace = try #require(model.drawer?.drawing.trace)
        #expect(trace.points.first == here && trace.points.last == end)
        #expect(abs(trace.points[1].lat - here.lat) < 0.0001 && trace.legs.count == 2)
    }

    @Test func aDriverAtTheStartHasNoWayToIt() async throws {
        #expect(try await !away(at: at(48.851)).startsAway)
    }

    /// The one corrected is the line of that direction only.
    @Test(arguments: [true, false])
    func aCorrectedRouteIsJoinedOnTheLineOfItsDirection(_ reversed: Bool) async throws {
        let model = try await away(at: at(48.84))
        let kept = try #require(model.routes.first)
        let detour = [at(48.8536), at(48.852, 2.353), at(48.85)]
        let line = detour.map { "<trkpt lat=\"\($0.lat)\" lon=\"\($0.lng)\"/>" }.joined()
        let fixed = Data("<gpx version=\"1.1\"><trk><trkseg>\(line)</trkseg></trk></gpx>".utf8)
        var beside = await model.shelf.beside(kept.id, reversed: true)
        beside.corrected = .init(gpx: fixed, chosen: true)
        await model.shelf.keep(beside: beside, of: kept.id, reversed: true)
        await model.open(kept, reversed: reversed)
        let shown = try #require(model.route?.info.geometry)
        #expect((shown == detour) == reversed)
        await model.join(try #require(await model.joining()), near: false)
        let drawer = try #require(model.drawer)
        await drawer.solved()
        #expect(drawer.drawing.trace.line == [at(48.84)] + shown)
    }

    /// Nobody answered for the road yet, and the app is closed.
    @Test func aRouteJustJoinedIsKeptBeforeItsRoadIsFound() async throws {
        let services = Services()
        let positions = NoPositions()
        positions.place = at(48.84)
        let model = try corner.model(positions: positions, service: services.service)
        await model.start()
        await model.open(file: try corner.file())
        let joining = try #require(await model.joining())
        await services.before { _ in try await Task.sleep(for: .seconds(60)) }
        await model.join(joining, near: false)
        let drawer = try #require(model.drawer)
        await drawer.drafted()
        #expect(await model.shelf.draft() != nil && drawer.drawing.waiting)
        await drawer.end()
    }

    /// The system can close the app before the longer route is kept.
    @Test func theRouteJoinedStaysWhenTheDrawingComesBack() async throws {
        let model = try await away(at: at(48.84))
        let drawn = try await draw(model)
        await drawn.solved()
        await model.saveDrawing(as: "Mine")
        let mine = try #require(model.routes.first { $0.name == "Mine" })
        if model.route?.kept != mine { await model.open(mine) }
        let joining = try #require(await model.joining())
        await model.join(joining, near: false)
        let drawer = try #require(model.drawer)
        await drawer.solved()
        await drawer.drafted()
        let again = try corner.model()
        await again.start()
        await again.restoreDrawing()
        #expect(again.drawer?.source?.id == mine.id)
        await again.saveDrawing(as: "Longer")
        #expect(Set(again.routes.map(\.name)).isSuperset(of: ["Mine", "Longer"]))
    }

    @Test func whatNobodyAnsweredForIsStillKnownAfterTheAppWasClosed() async throws {
        let services = Services()
        await services.before { _ in throw URLError(.notConnectedToInternet) }
        let drawer = try await draw(try model(services.service))
        #expect(drawer.drawing.unanswered)
        await drawer.drafted()
        let again = try model()
        await again.restoreDrawing()
        let back = try #require(again.drawer)
        #expect(back.drawing.unanswered)
        back.edit { $0.askAgain() }
        await back.solved()
        #expect(!back.drawing.unanswered && back.drawing.whole)
    }

    @Test func aLegIsRunAlongAnotherOfItsWays() async throws {
        let drawer = try await draw(try model())
        let straight = drawer.drawing.trace
        drawer.compareWays(at: 0)
        #expect(drawer.drawing.ways(at: 0)?.found == .asking)
        await drawer.compared()
        let offered = try #require(drawer.drawing.ways(at: 0))
        guard case .ways(let ways) = offered.found else { throw CancellationError() }
        #expect(ways.count == 2 && offered.chosen == 0)
        drawer.edit { $0.takeWay(1, at: 0) }
        #expect(drawer.drawing.trace.line == ways[1].line && drawer.lengthM > straight.lengthM + 500)
        // They are still offered, to compare them.
        #expect(drawer.drawing.ways(at: 0)?.chosen == 1)
        drawer.edit { $0.undo() }
        #expect(drawer.drawing.trace == straight && drawer.drawing.ways(at: 0) == nil)
        drawer.edit { $0.toggleLock(0) }
        #expect(!drawer.drawing.hasRoad(at: 0))
    }

    @Test func aLegWithNoOtherWayIsNotOneNobodyAnsweredFor() async throws {
        let services = Services()
        let drawer = try await draw(try model(services.service))
        await services.before { _ in throw URLError(.notConnectedToInternet) }
        drawer.compareWays(at: 0)
        await drawer.compared()
        #expect(drawer.drawing.ways(at: 0)?.found == .nobody)
        await services.before(nil)
        await services.send(Services.elsewhere)
        drawer.compareWays(at: 0)
        await drawer.compared()
        // The only way is not the one drawn: it can be taken.
        guard case .ways(let ways) = drawer.drawing.ways(at: 0)?.found else { throw CancellationError() }
        #expect(ways.count == 1 && drawer.drawing.ways(at: 0)?.chosen == nil)
        drawer.edit { $0.takeWay(0, at: 0) }
        drawer.compareWays(at: 0)
        await drawer.compared()
        #expect(drawer.drawing.ways(at: 0)?.found == .ways([]))
        // What cannot be read says nothing of the ways there are.
        await services.send("{}")
        drawer.compareWays(at: 0)
        await drawer.compared()
        #expect(drawer.drawing.ways(at: 0)?.found == .nobody)
    }

    @Test func aDrawingTakenBackDoesNotComeBack() async throws {
        let model = try model()
        let drawer = try await draw(model)
        await drawer.drafted()
        #expect(await model.shelf.draft() != nil)
        drawer.edit { $0.undo() }
        await drawer.drafted()
        #expect(await model.shelf.draft() == nil)
    }

    /// The touches of the map are those of the drawing.
    @Test func nothingIsMarkedOverADrawing() async throws {
        let model = try model()
        _ = try await draw(model)
        model.mark(.stretch)
        #expect(model.marker == nil && model.drawer != nil)
    }

    @Test func aFullRouteMakesRoomForTheWayToIt() {
        var drawing = Drawing()
        for index in 0..<Drawing.mostPoints { drawing.add(at(48.85 + Double(index) * 0.001)) }
        for leg in 0..<Drawing.mostPoints { drawing.solved(leg, .noRoad) }
        let line = drawing.trace.line
        drawing.leave(from: Spot(at: at(48.8)), joining: nil)
        #expect(drawing.trace.spots.count == Drawing.mostPoints && drawing.trace.line == [at(48.8)] + line)
    }

    @Test func whatIsBeingDrawnComesBackAfterTheAppWasClosed() async throws {
        let model = try model()
        let drawer = try await draw(model)
        await drawer.drafted()
        // Nobody closed it: the system did.
        let services = Services()
        let again = try self.model(services.service)
        await again.restoreDrawing()
        let back = try #require(again.drawer)
        #expect(back.restored && back.losesWork && back.drawing.trace.line == drawer.drawing.trace.line)
        await back.solved()
        // A road already found is not asked for again.
        #expect(await services.asked.isEmpty)
        await again.closeDrawing()
        let later = try self.model()
        await later.restoreDrawing()
        #expect(later.drawer == nil)
    }

    @Test func aRoadNobodyAnsweredForIsAskedForAgain() async throws {
        let town = Town(.none)
        let model = try model(town.service)
        let drawer = try await draw(model)
        #expect(drawer.drawing.roadMissed && !drawer.drawing.unanswered)
        let services = Services()
        await services.before { _ in throw URLError(.notConnectedToInternet) }
        let offline = try self.model(services.service)
        let other = try await draw(offline)
        #expect(other.drawing.unanswered && other.drawing.whole)
        let asked = await services.asked.count
        await services.before(nil)
        other.edit { $0.askAgain() }
        await other.solved()
        #expect(!other.drawing.unanswered && !other.drawing.roadMissed)
        #expect(await services.asked.count > asked)
    }

    /// The car's screen can open another route while the drawn one is being kept.
    @Test func aDrawingLeftForAnotherRouteIsNotLost() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        let drawer = try await draw(model)
        let saving = Task { await model.saveDrawing(as: "Mine") }
        while !model.loading { await Task.yield() }
        model.leaveRequest()
        await saving.value
        #expect(model.drawer === drawer && drawer.saveFailed)
        await model.saveDrawing(as: "Mine")
        #expect(model.drawer == nil && model.route?.name == "Mine")
        #expect(model.routes.count == 2)
    }

    @Test func aDraftThatWasNotShownYetIsNotWrittenOver() async throws {
        let model = try model()
        let drawer = try await draw(model)
        await drawer.drafted()
        let again = try self.model()
        await again.startDrawing()
        #expect(again.drawer?.drawing.trace.line == drawer.drawing.trace.line)
        await again.closeDrawing()
        await again.startDrawing()
        #expect(again.drawer?.drawing.trace.spots.isEmpty == true)
    }

    @Test func theCarDoesNotShowWhatThePhoneDraws() async throws {
        let model = try model()
        await model.open(file: try corner.file())
        let drawer = try await draw(model)
        drawer.edit { $0.toggleLock(0) }
        let phone = MapScene(model: model, night: false)
        #expect(phone.route == nil && phone.drawn?.lockedLegs == drawer.drawing.trace.lines)
        let car = MapScene(model: model, night: false, inCar: true)
        #expect(car.drawn == nil && car.route == model.route?.info && car.dots.isEmpty)
    }

    @Test func whatIsAvoidedIsKeptOffALeg() async throws {
        let town = Town()
        let model = try model(town.service)
        try model.avoided.add(.spot(point: at(48.86)), name: nil)
        _ = try await draw(model)
        #expect(await town.last.contains("exclude_locations"))
    }

    @Test func aFingerTakesHoldOfTheLegUnderIt() async throws {
        let model = try model()
        let drawer = try await draw(model)
        let scene = DrawnScene(drawer)
        #expect(scene.leg(near: at(48.86, 2.3501), withinM: 20) == 0)
        #expect(scene.leg(near: at(48.86, 2.36), withinM: 20) == nil)
        model.drew(.insert(0, at: at(48.86, 2.36)))
        #expect(drawer.drawing.trace.spots.count == 3 && drawer.drawing.selected == 1)
        await drawer.solved()
        // The system does not measure the same line to the last millimeter each time.
        #expect(abs(drawer.lengthM - drawer.drawing.trace.lengthM) < 1 && drawer.lengthM > 3000)
        drawer.edit { $0.toggleStop(1) }
        #expect(DrawnScene(drawer).stops == [at(48.86, 2.36)])
    }
}
