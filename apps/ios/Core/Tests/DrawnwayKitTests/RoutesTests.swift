import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

private func kept(_ name: String, in folder: String? = nil, stage: Int? = nil) -> KeptRoute {
    KeptRoute(
        id: UUID(), name: name, keptAt: Date(timeIntervalSince1970: 0), lengthM: 1000, turns: 2,
        folder: folder.map { InFolder(name: $0, stage: stage) })
}

extension [KeptRoute] {
    fileprivate func places(_ folder: String) -> [String] {
        inFolder(folder).stagesFirst.map { "\($0.name)\($0.folder?.stage.map(String.init) ?? "")" }
    }
}

struct FolderTests {
    @Test func aFolderIsThereWhileARouteIsInIt() {
        let routes = [kept("a"), kept("b")]
        let inside = routes.put(routes[0].id, in: "  Trip   south ")
        #expect(inside.folders == ["Trip south"])
        #expect(inside.put(routes[1].id, in: "TRIP SOUTH").places("Trip south") == ["a", "b"])
        #expect(inside.put(routes[0].id, in: nil).folders.isEmpty)
        #expect(routes.put(routes[0].id, in: "  ") == routes)
    }

    @Test func aRoutePutInAJourneyIsItsLastStage() {
        let routes = [kept("a", in: "J", stage: 1), kept("b", in: "J", stage: 2), kept("c")]
        #expect(routes.put(routes[2].id, in: "j").places("J") == ["a1", "b2", "c3"])
    }

    @Test func aFolderNamedAsAnotherGoesIntoIt() {
        let routes = [kept("a", in: "One"), kept("b", in: "Two")]
        #expect(routes.renamed("One", to: "two").places("Two") == ["a", "b"])
        #expect(routes.renamed("One", to: "ONE").folders == ["ONE", "Two"])
        #expect(routes.renamed("One", to: " ") == routes)
    }

    @Test func stagesAreMovedAndStayWithinTheJourney() {
        let routes = [kept("a", in: "J"), kept("b", in: "J"), kept("c", in: "J"), kept("d")]
        let journey = routes.inStages("J", [routes[2].id, routes[0].id, routes[1].id])
        #expect(journey.places("J") == ["c1", "a2", "b3"])
        #expect(journey.stageMoved(routes[1].id, by: -1).places("J") == ["c1", "b2", "a3"])
        #expect(journey.stageMoved(routes[2].id, by: -1) == journey)
        #expect(journey.stageMoved(routes[1].id, by: 1) == journey)
        #expect(journey.stageMoved(routes[3].id, by: 1) == journey)
        #expect(journey.withoutStages("J").places("J") == ["a", "b", "c"])
        #expect(journey.withoutFolder("J").folders.isEmpty)
    }

    @Test func theNextStageFollowsTheOneDriven() {
        let routes = [
            kept("a", in: "J", stage: 1), kept("b", in: "J", stage: 3), kept("c", in: "K", stage: 2), kept("d"),
        ]
        #expect(routes.nextStage(after: routes[0].id)?.name == "b")
        #expect(routes.nextStage(after: routes[1].id) == nil)
        #expect(routes.nextStage(after: routes[3].id) == nil)
    }

    @Test func theListShowsFoldersFirstAndOnlyTheOpenOnesWhole() {
        let routes = [kept("loose"), kept("b", in: "Z"), kept("a", in: "A", stage: 2), kept("c", in: "A", stage: 1)]
        let rows = routes.rows(open: ["A"])
        #expect(
            rows.map(\.id) == [
                "folder A", routes[3].id.uuidString, routes[2].id.uuidString, "folder Z", routes[0].id.uuidString,
            ])
    }
}

@MainActor
struct RoutesTests {
    private let corner = Corner()

    private func several(_ names: [String]) throws -> URL {
        let lines = names.enumerated().map { index, name in
            let points = (0...4).map {
                "<trkpt lat=\"\(48.85 + Double($0) * 0.0009)\" lon=\"\(2.35 + Double(index) * 0.02)\"/>"
            }
            return "<trk>\(name.isEmpty ? "" : "<name>\(name)</name>")<trkseg>\(points.joined())</trkseg></trk>"
        }
        try FileManager.default.createDirectory(at: corner.folder, withIntermediateDirectories: true)
        let file = corner.folder.appending(path: "several.gpx")
        try Data("<gpx version=\"1.1\">\(lines.joined())</gpx>".utf8).write(to: file)
        return file
    }

    private func broken(_ name: String) throws -> URL {
        let file = corner.folder.appending(path: name)
        try Data("no route".utf8).write(to: file)
        return file
    }

    @Test func aListOfBeforeFoldersIsStillRead() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("A"))
        let list = corner.folder.appending(path: "shelf/routes.json")
        #expect(try !String(contentsOf: list, encoding: .utf8).contains("folder"))
        #expect(model.routes.first?.folder == nil)
    }

    @Test func foldersAreKeptOnThePhone() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("A"))
        let id = try #require(model.routes.first?.id)
        await model.arrange { $0.put(id, in: "Trips") }
        let again = try corner.model()
        await again.start()
        #expect(again.routes.folders == ["Trips"])
        // A changed line stays where it was.
        let other = try Data(contentsOf: corner.file("B", meters: 900))
        #expect(await again.openChanged(other, name: "A", insteadOf: id))
        #expect(again.routes.first?.folder?.name == "Trips")
    }

    @Test func severalFilesAreKeptAndNoneIsOpened() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("known", meters: 300))
        model.closeRoute()
        await model.open(files: [
            try corner.file("known", meters: 300), try corner.file("new", meters: 500), try broken("bad.gpx"),
        ])
        #expect(model.route == nil && model.bringing == nil && !model.busy)
        #expect(model.brought == RoutesBrought(added: 2, known: 1, refused: 1, failed: ["bad.gpx"]))
        #expect(Set(model.routes.map(\.name)) == ["known", "new"])
    }

    @Test func oneFileIsOpenedAtOnce() async throws {
        let model = try corner.model()
        await model.open(files: [try corner.file("A")])
        #expect(model.route?.name == "A" && model.brought == nil)
    }

    @Test func moreFilesThanAreTakenAreTold() async throws {
        let model = try corner.model()
        let file = try corner.file("A")
        await model.bring(Array(repeating: file, count: DriveModel.mostFiles + 3))
        #expect(model.brought?.left == 3 && model.routes.count == 1)
        #expect(model.brought?.text.contains(String(DriveModel.mostFiles)) == true)
    }

    @Test func bringingStopsAfterTheFileUnderWay() async throws {
        let model = try corner.model()
        let files = try (1...6).map { try corner.file("r\($0)", meters: 300 + $0 * 100) }
        let work = Task { await model.bring(files) }
        for _ in 0..<1000 where model.bringing == nil { await Task.yield() }
        #expect(model.busy)
        model.stopBringing()
        await work.value
        #expect(model.bringing == nil && model.routes.map(\.name) == ["r1"])
    }

    @Test func aFolderGoesIntoTheOneOfItsName() async throws {
        let place = corner.folder.appending(path: "Trips")
        try FileManager.default.createDirectory(at: place.appending(path: "deeper"), withIntermediateDirectories: true)
        for (name, meters) in [("10", 400), ("9", 500)] {
            try FileManager.default.moveItem(
                at: corner.file(name, meters: meters), to: place.appending(path: "\(name).gpx"))
        }
        let picked = try #require(await DriveModel.folder(at: place))
        #expect(picked.name == "Trips" && picked.files.map(\.lastPathComponent) == ["9.gpx", "10.gpx"])
        let model = try corner.model()
        await model.open(file: try corner.file("before", meters: 800))
        let id = try #require(model.routes.first?.id)
        await model.arrange { $0.put(id, in: "TRIPS") }
        await model.bring(picked, into: picked.name)
        #expect(model.routes.folders == ["TRIPS"] && model.routes.inFolder("TRIPS").count == 3)
        #expect(await DriveModel.folder(at: corner.folder.appending(path: "gone")) == nil)
    }

    @Test func aFileOfSeveralLinesAsksWhich() async throws {
        let model = try corner.model()
        let file = try several(["North", ""])
        await model.open(file: file)
        let question = try #require(model.tracks)
        #expect(model.route == nil && model.routes.isEmpty)
        #expect(question.name(of: 0) == "North" && question.name(of: 1) == L("tracks_unnamed", 2))

        await model.open(track: 1, of: question)
        #expect(model.tracks == nil && model.route?.name == L("tracks_unnamed", 2))
        #expect(abs((model.route?.info.lengthM ?? 0) - 400) < 5)

        await model.open(track: nil, of: question)
        #expect((model.route?.info.lengthM ?? 0) > 1000)

        await model.openEach(of: question)
        #expect(model.brought == RoutesBrought(added: 2, known: 1))
        #expect(model.routes.contains { $0.name == "North" })
    }

    @Test func theQuestionIsGoneWhenTheDriverWentOn() async throws {
        let model = try corner.model()
        await model.open(file: try several(["North", "South"]))
        let question = try #require(model.tracks)
        await model.open(file: try corner.file("other"))
        #expect(model.tracks == nil)
        // An answer that comes late, while another route is asked for.
        let late = Task { await model.open(track: 0, of: question) }
        await Task.yield()
        model.leaveRequest()
        await late.value
        #expect(model.route?.name == "other")
    }

    @Test func aRouteGoesInALinkAndComesBack() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("To work"))
        let kept = try #require(model.routes.first)
        let shared = try #require(await model.link(to: kept, asCode: true))
        let link = try #require(URL(string: shared.link))
        #expect(RouteLinks.isOne(link) && (shared.code?.side ?? 0) > 0)

        let other = try Corner().model()
        await other.open(link: link)
        #expect(other.route?.name == "To work" && other.routes.count == 1)
        #expect(abs((other.route?.info.lengthM ?? 0) - 400) < 5)
    }

    @Test(arguments: ["drawnway://route", "drawnway://route?d=broken", "drawnway://route#x"])
    func aBrokenLinkIsTold(_ text: String) async throws {
        let model = try corner.model()
        let link = try #require(URL(string: text))
        #expect(RouteLinks.isOne(link))
        await model.open(link: link)
        #expect(model.route == nil && model.problem != nil)
    }

    @Test func aRouteOpenedAfterALinkIsTheOneThatStays() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("To work"))
        let shared = try #require(await model.link(to: model.routes[0], asCode: false))
        let link = try #require(URL(string: shared.link))
        await model.open(file: try corner.file("other", meters: 900))
        let other = try #require(model.routes.first { $0.name == "other" })
        // The link is read off the main thread, and the driver picks a route meanwhile.
        let late = Task { await model.open(link: link) }
        await Task.yield()
        await model.open(other)
        await late.value
        #expect(model.route?.name == "other")
    }

    @Test func aFileWithMoreLinesThanAreReadSaysSo() async throws {
        let model = try corner.model()
        let lines = (0...50).map { at in
            "<trk><name>\(at)</name><trkseg><trkpt lat=\"\(at)\" lon=\"0\"/><trkpt lat=\"\(at)\" lon=\"0.01\"/></trkseg></trk>"
        }
        let file = corner.folder.appending(path: "many.gpx")
        try FileManager.default.createDirectory(at: corner.folder, withIntermediateDirectories: true)
        try Data("<gpx version=\"1.1\">\(lines.joined())</gpx>".utf8).write(to: file)
        await model.bring([file])
        #expect(model.brought == RoutesBrought(added: 50, known: 0, refused: 1, failed: ["many.gpx"]))
    }

    @Test func aFileIsNoLink() throws {
        #expect(!RouteLinks.isOne(URL(filePath: "/route")))
        #expect(!RouteLinks.isOne(try #require(URL(string: "drawnway://else"))))
    }

    @Test func twoRoutesAreComparedAndOneIsOpened() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("short", meters: 400))
        await model.open(file: try corner.file("long", meters: 900))
        let (long, short) = (model.routes[0], model.routes[1])
        await model.compare(long, with: short)
        let two = try #require(model.comparing)
        // A line that was brought does not say how long it takes.
        #expect(two.rows.map(\.measure) == [.length] && two.rows.first?.better == .second)
        let scene = MapScene(model: model, night: false)
        #expect(scene.route == two.first.info && scene.others == [two.second.info.geometry])
        // The core still follows the one that was open.
        #expect(model.route?.name == "long" && two.first.info.load != model.route?.info.load)
        await model.endComparing(opening: short)
        #expect(model.comparing == nil && model.route?.name == "short")
    }

    @Test func aTripEndsTheComparison() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("a", meters: 400))
        await model.open(file: try corner.file("b", meters: 900))
        await model.compare(model.routes[0], with: model.routes[1])
        await model.go()
        #expect(model.driving && model.comparing == nil)
        model.stop()
    }

    @Test func aDeletedRouteIsNotComparedAnyMore() async throws {
        let model = try corner.model()
        await model.open(file: try corner.file("a", meters: 400))
        await model.open(file: try corner.file("b", meters: 900))
        await model.compare(model.routes[0], with: model.routes[1])
        await model.delete(model.routes[1])
        #expect(model.comparing == nil)
    }

    @Test(arguments: [
        (100.0 as Double?, 161.0 as Double?, CompareRow.Better.first), (161, 100, .second), (100, 160, .neither),
        (nil, 5, .neither),
    ])
    func lessIsBetterUnlessItIsNoDifference(_ first: Double?, _ second: Double?, _ better: CompareRow.Better) {
        #expect(CompareRow(.time, first, second).better == better)
    }
}

@MainActor
struct PlannedTests {
    private let corner = Corner()
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private let reminders = NoReminders()

    private func plans() -> PlannedDrives {
        let plans = PlannedDrives(folder: corner.folder, reminders: reminders)
        plans.clock = { now }
        #expect(plans.load())
        return plans
    }

    private func plan(
        in seconds: TimeInterval, arrives: Bool = false, driveS: TimeInterval = 0,
        goal: PlannedDrive.Goal = .place(lat: 48.85, lng: 2.35)
    ) -> PlannedDrive {
        PlannedDrive(
            id: UUID(), title: "Museum", goal: goal, time: now.addingTimeInterval(seconds), arrives: arrives,
            driveS: driveS)
    }

    @Test func aTimeToArriveIsToldBeforeTheTimeToLeave() throws {
        let plans = plans()
        let plan = plan(in: 7200, arrives: true, driveS: 3600)
        try plans.add(plan)
        #expect(plan.leaveAt == now.addingTimeInterval(3600))
        #expect(reminders.pending == [plan.id: 3000])
        #expect(self.plans().all == [plan])
        try plans.delete(plan.id)
        #expect(reminders.pending.isEmpty && self.plans().all.isEmpty)
    }

    @Test func aNoticeThatIsLateComesAtOnce() throws {
        let plan = plan(in: 60)
        try plans().add(plan)
        #expect(reminders.pending == [plan.id: 1])
    }

    /// Those asked for while the phone did not allow them are not lost.
    @Test func theNoticesToComeAreSetAgain() throws {
        let plans = plans()
        let (soon, later) = (plan(in: 60), plan(in: 7200))
        try plans.add(soon)
        try plans.add(later)
        reminders.cancel(soon.id)
        reminders.cancel(later.id)
        let again = self.plans()
        #expect(reminders.pending == [later.id: 6600])
        // What was told once is not told at each start.
        #expect(again.all.count == 2)
    }

    /// Allowed when the time of the notice has come already, and not yet the time to leave.
    @Test func aPlanNobodyCouldTellOfIsToldOnceItIsAllowed() async throws {
        let plans = plans()
        let (silent, heard) = (plan(in: 300), plan(in: 400))
        reminders.allowed = false
        try plans.add(silent, told: false)
        try plans.add(heard)
        reminders.cancel(silent.id)
        reminders.cancel(heard.id)
        await plans.remindAgain()
        #expect(reminders.pending.isEmpty)
        reminders.allowed = true
        await plans.remindAgain()
        #expect(Array(reminders.pending.keys) == [silent.id])
        // And only once.
        reminders.cancel(silent.id)
        await plans.remindAgain()
        #expect(reminders.pending.isEmpty)
    }

    @Test func withNoLocationTheTimeIsTypedAndNothingIsSaid() async throws {
        let model = try corner.model(positions: NoPositions(.refused), reminders: reminders)
        let target = PlanTarget(id: "a", title: "Museum", goal: .place(lat: 48.85, lng: 2.35), driveS: nil)
        #expect(await model.driveTime(to: target) == nil)
        #expect(model.problem == nil && !model.needsSettings)
    }

    @Test func aTimeThatHasPassedIsRefused() {
        #expect(throws: PlanTrouble.passed) { try plans().add(plan(in: 0)) }
        #expect(throws: PlanTrouble.passed) { try plans().add(plan(in: 3600, arrives: true, driveS: 3600)) }
    }

    @Test func noMoreAreKeptThanFit() throws {
        let plans = plans()
        for at in 1...PlannedDrives.most { try plans.add(plan(in: Double(at) * 1000)) }
        #expect(throws: PlanTrouble.notKept) { try plans.add(plan(in: 5)) }
        #expect(plans.all.count == PlannedDrives.most)
    }

    @Test func aPlanIsForgottenADayAfterItsTime() {
        let day = 24.0 * 60 * 60
        let (old, last, next) = (plan(in: -day - 1), plan(in: -day), plan(in: 5))
        #expect(PlannedDrive.current([next, old, last], now: now) == [last, next])
    }

    @Test func thePlansOfADeletedRouteGoWithIt() async throws {
        let model = try corner.model(reminders: reminders)
        await model.start()
        await model.open(file: try corner.file("To work"))
        let kept = try #require(model.routes.first)
        let target = try #require(model.planTargets.first)
        #expect(target.goal == .route(kept.id) && (target.driveS ?? 0) > 0)
        let plan = PlannedDrive(
            id: UUID(), title: target.title, goal: target.goal, time: Date(timeIntervalSinceNow: 9000), arrives: false,
            driveS: 0)
        try model.planned.add(plan)
        model.closeRoute()

        // Touched on the notice.
        reminders.opened(plan.id)
        #expect(model.due == plan)
        await model.open(plan)
        #expect(model.route?.name == "To work")
        await model.delete(kept)
        #expect(model.planned.all.isEmpty && reminders.pending.isEmpty && model.due == nil)
    }
}
