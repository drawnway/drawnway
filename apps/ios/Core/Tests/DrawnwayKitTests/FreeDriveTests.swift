import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct FreeDriveTests {
    private let corner = Corner()
    private let positions = NoPositions()

    private func drive(_ steps: ClosedRange<Int>) {
        for step in steps {
            positions.give(
                Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35), speedMps: 11, bearingDeg: 0,
                at: corner.clock.step())
        }
    }

    @Test func theWayDrivenIsOfferedAndKept() async throws {
        let settings = corner.settings
        settings.agree()
        let model = try corner.model(settings, positions: positions)
        await model.driveFreely()
        #expect(model.driving && model.freely == .justDrive && model.route == nil)
        #expect(model.carFace.trip?.left == nil && model.carFace.trip?.name == L("just_drive"))
        drive(0...60)
        model.stop()
        #expect(!model.driving && !model.freely.on && model.routes.isEmpty)
        // It went under no route, and the car stands somewhere.
        #expect(model.trips.trips.map(\.name) == [nil] && model.trips.parkHere != nil)
        await model.keepDrivenWay()
        #expect(model.drivenWay == nil && model.routes.count == 1)
        #expect((model.route?.info.lengthM ?? 0) > 500)
    }

    @Test func aRecordedDriveBecomesARoute() async throws {
        let model = try corner.model(positions: positions)
        await model.driveFreely(recording: true)
        drive(0...60)
        model.stop()
        await model.recorded()
        #expect(model.drivenWay == nil && model.drawer == nil)
        let name = try #require(model.route?.name)
        #expect(model.routes.map(\.name) == [name] && name == model.trips.trips.first?.name)
        #expect(await model.shelf.draft() == nil)
    }

    @Test func aDriveWithAStretchNobodySawIsShownToBeCompleted() async throws {
        let model = try corner.model(positions: positions)
        await model.driveFreely(recording: true)
        drive(0...60)
        for _ in 0..<60 { _ = corner.clock.step() }
        drive(200...260)
        model.stop()
        await model.recorded()
        let drawer = try #require(model.drawer)
        #expect(drawer.incomplete && drawer.losesWork && model.routes.isEmpty)
        #expect(drawer.drawing.trace.legs.count == 3)
    }

    @Test func aDriveTooShortMakesNoRoute() async throws {
        let model = try corner.model(positions: positions)
        await model.driveFreely(recording: true)
        model.stop()
        await model.recorded()
        #expect(model.problem == L("record_nothing") && model.route == nil && model.drawer == nil)
    }

    /// The system closed the app in the middle of it.
    @Test func whatWasRecordedSoFarComesBack() async throws {
        let model = try corner.model(positions: positions)
        await model.driveFreely(recording: true)
        drive(0...60)
        while await model.shelf.draft() == nil { try await Task.sleep(for: .milliseconds(2)) }
        let again = try corner.model()
        await again.restoreDrawing()
        #expect((again.drawer?.lengthM ?? 0) > 500)
    }

    /// Another route is opened the moment the drive ends: nothing of it may be lost.
    @Test func aRecordedDriveWaitsWhenSomethingElseIsOpen() async throws {
        let model = try corner.model(positions: positions)
        let other = try corner.file()
        await model.driveFreely(recording: true)
        drive(0...60)
        model.stop()
        await model.open(file: other)
        await model.recorded()
        #expect(model.route?.name == "drive" && model.drawer == nil)
        #expect(model.routes.count == 2 && model.notice == L("driven_kept"))
    }

    @Test func aDriveToBeCompletedComesUpWhenTheScreenIsFree() async throws {
        let model = try corner.model(positions: positions)
        let other = try corner.file()
        await model.driveFreely(recording: true)
        drive(0...60)
        for _ in 0..<60 { _ = corner.clock.step() }
        drive(200...260)
        model.stop()
        await model.open(file: other)
        await model.recorded()
        #expect(model.route?.name == "drive" && model.drawer == nil)
        model.closeRoute()
        while model.drawer == nil { try await Task.sleep(for: .milliseconds(2)) }
        #expect(model.drawer?.incomplete == true && (model.drawer?.lengthM ?? 0) > 1000)
    }

    /// The driver went on at once without a route, while the end of the recorded one was still written.
    @Test func aDriveToBeCompletedComesUpAfterAnotherWithNoRoute() async throws {
        let model = try corner.model(positions: positions)
        await model.driveFreely(recording: true)
        drive(0...60)
        for _ in 0..<60 { _ = corner.clock.step() }
        drive(200...260)
        model.stop()
        await model.driveFreely()
        await model.recorded()
        #expect(model.driving && model.drawer == nil)
        model.stop()
        for _ in 0..<1000 where model.drawer == nil { try await Task.sleep(for: .milliseconds(2)) }
        #expect(model.drawer?.incomplete == true)
    }

    /// The core gives up a way in very many pieces. What it still has of it is shown.
    @Test func aDriveInVeryManyPiecesIsNotThrownAway() async throws {
        let model = try corner.model(positions: positions)
        await model.driveFreely(recording: true)
        for piece in 0..<45 {
            drive((piece * 60)...(piece * 60 + 20))
            for _ in 0..<60 { _ = corner.clock.step() }
        }
        model.stop()
        await model.recorded()
        #expect(model.problem == nil && model.drawer?.incomplete == true)
        // As many pieces as the core keeps, from the first to the last.
        #expect(model.drawer?.drawing.trace.spots.count == 80)
        let line = try #require(model.drawer?.drawing.trace.line)
        for (place, step) in [(line.first, 0), (line.last, 44 * 60 + 20)] {
            let driven = Point(lat: 48.85 + Double(step) * 0.0001, lng: 2.35)
            #expect(try #require(place).meters(to: driven) < 15)
        }
    }

    /// A drawing begun the moment the drive ends does not take the place of the one on its way.
    @Test func aDrawingBegunAtOnceIsTheRecordedOne() async throws {
        let model = try corner.model(positions: positions)
        await model.driveFreely(recording: true)
        drive(0...60)
        for _ in 0..<60 { _ = corner.clock.step() }
        drive(200...260)
        model.stop()
        await model.startDrawing()
        #expect(model.drawer?.incomplete == true)
    }

    @Test func aWayThatCannotBeKeptIsStillOffered() async throws {
        let model = try corner.model(positions: positions)
        await model.driveFreely()
        drive(0...60)
        model.stop()
        // A file where the folder of the routes should be.
        try FileManager.default.removeItem(at: corner.folder)
        try Data().write(to: corner.folder)
        await model.keepDrivenWay()
        #expect(model.drivenWay != nil && model.problem != nil)
        try FileManager.default.removeItem(at: corner.folder)
        await model.keepDrivenWay()
        #expect(model.drivenWay == nil && model.route?.kept != nil)
    }

    @Test func aTripLeftUnfinishedStaysOffered() async throws {
        let model = try corner.model(positions: positions)
        await model.open(file: try corner.file())
        await model.go()
        let again = try corner.model(positions: positions)
        await again.start()
        #expect(again.unfinished != nil)
        await again.driveFreely()
        again.stop()
        #expect(again.unfinished != nil && again.settings.underway != nil)
    }

    @Test func whatIsAroundIsLookedUpOnlyWhenAllowed() async throws {
        let asked = Asked()
        let settings = corner.settings
        settings.lookups = false
        let model = try corner.model(settings, positions: positions, roads: { await asked.take($0) })
        await model.driveFreely()
        drive(0...5)
        await model.surroundings.looked()
        #expect(await asked.urls.isEmpty)
        model.allowLookups(true)
        drive(6...8)
        await model.surroundings.looked()
        let urls = await asked.urls
        #expect(urls.contains { $0.hasSuffix(".csv") } && urls.contains { $0.hasSuffix(".json") })
        // A place that could not be had is not asked for at each position.
        drive(9...20)
        await model.surroundings.looked()
        #expect(await asked.urls == urls)
    }
}

private actor Asked {
    private(set) var urls: [String] = []
    func take(_ url: URL) -> Data? {
        urls.append(url.absoluteString)
        return nil
    }
}

extension CarFace {
    fileprivate var trip: CarTrip? { if case .driving(let trip) = self { trip } else { nil } }
}
