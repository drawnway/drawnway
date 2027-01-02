import DrawnwayCore
import Foundation
import Observation
import os

/// A route that is open, drawn on the map and ready to be driven.
public struct OpenRoute: Equatable, Sendable {
    /// Absent when the route could not be kept: it can still be driven.
    public var kept: KeptRoute?
    public let name: String
    public let reversed: Bool
    public internal(set) var info: RouteInfo
    /// What the core read.
    let file: Data
    /// Calculated to a place here, and not kept before it is driven.
    var calculated = false
    /// The one of the app, to be shown how a trip goes. It is no road for anyone, and only simulated.
    var sample = false
    /// Calculated again during the trip, and the kept file is still the one before.
    var replaced = false

    /// The line with the ways around in it, and not the one that was brought.
    var corrected = false

    /// What the core reads, and whether from its end. A corrected line is written as it is driven.
    var driven: (file: Data, reversed: Bool) { (file, reversed && !corrected) }

    /// The kept route, when it is this very line.
    var sameKept: KeptRoute? { replaced ? nil : kept }
}

/// The app from the outside: what is open, where the trip is, and everything the driver can do.
/// The decisions are the core's. This hands it positions and carries out what it answers.
@MainActor @Observable
public final class DriveModel {
    public private(set) var route: OpenRoute? {
        // What was found beside another line is not beside this one.
        didSet {
            guard route?.info.load != oldValue?.info.load else { return }
            nearby.close()
            weatherWatch.look()
            rules.routeChanged()
            electric.routeChanged()
        }
    }
    public private(set) var drive: DriveState?
    public var marks: RoadMarks?
    /// The trip is a simulation of the open route.
    private(set) var simulated = false
    public private(set) var driving = false
    /// How many routes are being opened or wait for their turn.
    private var opens = 0
    /// The routes being calculated are of this.
    var wanted: Plan?
    /// Counts what was asked for, to tell whether an answer is still wanted.
    @ObservationIgnored private(set) var request = 0
    /// What was asked for when the route being opened was.
    @ObservationIgnored private var opening = 0
    var loading: Bool { opens > 0 }
    var calculating: Bool { wanted != nil }
    var busy: Bool {
        loading || calculating || correction == .asking || owed || edits > 0 || locating || bringing != nil
    }
    /// Several files on their way in, and how that ended until the driver has read it.
    var bringing: BringProgress?
    var brought: RoutesBrought?
    /// A file with more than one line in it, until the driver says which.
    var tracks: TrackQuestion?
    /// The line chosen of that file is being taken out of it, and opens next.
    var takingTrack = false
    /// Two routes looked at together, until the driver goes on to something else.
    var comparing: Comparison?
    let planned: PlannedDrives
    /// The planned drive whose notice was touched, or that was picked in the list, until it is opened.
    var dueID: UUID?
    var due: PlannedDrive? { planned.all.first { $0.id == dueID } }
    /// A street was put on the list, and the routes are still to be calculated again.
    var owed = false
    /// Where the driver is was asked for, to lead them to the route.
    var locating = false
    var edits = 0
    /// The route on the screen was calculated before the last thing to avoid was put on the list.
    @ObservationIgnored var unmet = false
    /// The last calculated route being put in the list.
    @ObservationIgnored private var keeping: Task<KeptRoute, any Error>?
    private(set) var paused = false
    private(set) var signalLost = false
    private(set) var arrived: TripTotals?
    private(set) var routes: [KeptRoute] = []
    /// A trip the system closed the app on.
    private(set) var unfinished: KeptRoute?
    var problem: String?
    /// Something that was done or has to be known, shown for a moment.
    var notice: String?
    /// Where the phone is can be shown on the map.
    private(set) var locationAllowed = false
    private(set) var hereAsked = 0
    /// The location is refused or only approximate, which only the settings of the phone change.
    var needsSettings = false

    /// What was found wrong on the open route, and what was made of it.
    var checked: CheckedRoute?
    var correction = Correction.none
    /// What the last way around was asked for.
    @ObservationIgnored var tried: [Told] = []
    var beside = Beside()
    var around: WentAround?
    /// The look at the open route: first with what the phone has, then with what had to be asked for.
    @ObservationIgnored var looking: Task<Void, Never>?
    @ObservationIgnored var checking: Task<Void, Never>?
    @ObservationIgnored var minutes: Task<Void, Never>?
    @ObservationIgnored var minute = Duration.seconds(60)
    /// The files of the roads that close at some hours along the route of a load.
    @ObservationIgnored var closings: Closings?
    @ObservationIgnored var turns: TurnRules?
    /// The question about the turns that is under way.
    @ObservationIgnored var asking: (load: UInt64, task: Task<Void, Never>)?
    /// The time of day, by which roads close.
    @ObservationIgnored var clock: () -> Date = { Date() }

    public let settings: Settings
    let planner: Planner
    let saved: SavedPlaces
    let avoided: Avoided
    /// A place pressed on the map, to choose what to do with it.
    var pressed: Point?
    /// A stretch or an area being marked on the map, to avoid it.
    var marker: Marker?
    /// The route being drawn.
    var drawer: Drawer?
    /// Whether a drawing of before the app was closed may still be kept, and was not shown again.
    @ObservationIgnored var draftWaits = true
    /// The middle of what the cards leave of the map, while something is marked on it.
    @ObservationIgnored public var middle: Point?
    let wayBack: WayBack

    /// The road ahead was marked as closed, and a way around it is being looked for.
    var closing = false
    /// Which trip this is, to tell what was asked for on one from the next on the same route.
    @ObservationIgnored private(set) var trip = 0
    let ownAlerts: OwnAlerts
    @ObservationIgnored let weather: RouteWeather
    @ObservationIgnored private let finder: FloodFinder
    /// What the weather does to the way on the screen.
    @ObservationIgnored private(set) lazy var weatherWatch = WeatherWatch(model: self, finder: finder)
    /// The battery of an electric car.
    @ObservationIgnored private(set) lazy var electric = ElectricDrive(model: self)

    @ObservationIgnored let core: Core
    @ObservationIgnored let shelf: RouteShelf
    @ObservationIgnored let service: RoadService
    /// The fuel, chargers, car parks and food beside the route.
    let nearby: Nearby
    let trips: TripLog
    /// Whether the drive under way has no route.
    var freely = Freely.no
    /// The way of a drive with no route that just ended, until the driver keeps it or not.
    var drivenWay: Data?
    @ObservationIgnored var recorder: Task<Void, Never>?
    /// What may be looked for besides the routes offered, as last told.
    @ObservationIgnored private var further: Further?
    /// A recorded drive has to be completed, and something else was on the screen at its end.
    @ObservationIgnored var recordedWaits = false
    @ObservationIgnored let surroundings: Surroundings
    /// Where the trip under way goes.
    @ObservationIgnored private var goal: Point?
    @ObservationIgnored private let roadside: Roadside
    @ObservationIgnored let closedRoads: Roadside
    @ObservationIgnored private let limits: RoadLimits
    @ObservationIgnored let rules: RoadRules
    @ObservationIgnored private var limitsWork: Task<Void, Never>?
    /// The route whose limits are being looked up.
    @ObservationIgnored private var limiting: UInt64?
    /// The limits the core holds, and of which route.
    @ObservationIgnored private var known: (load: UInt64, limits: Data)?
    @ObservationIgnored let positions: any PositionSource
    /// Nothing where there is no map library, as in a test.
    public let maps: OfflineMaps?
    @ObservationIgnored let voice = VoiceOut()
    @ObservationIgnored var calendars = Calendars.phone
    let tracker: Tracker
    @ObservationIgnored private(set) lazy var backups = Backups(model: self, folder: shelf.folder)
    let packs: VoicePacks
    let listening: Listening
    let commands: Commands
    /// The language the core was last told that a recorded voice speaks.
    @ObservationIgnored private var clipLanguage: Language?
    /// What the texts are in, and the phone speaks.
    @ObservationIgnored let language: String
    @ObservationIgnored let now: () -> UInt64
    /// How long a second of the clock takes: one, except in a test.
    @ObservationIgnored let second: Duration
    @ObservationIgnored private var wake: Task<Void, Never>?
    @ObservationIgnored private var rehearsing: Task<Void, Never>?
    @ObservationIgnored private var marking: Task<Void, Never>?
    @ObservationIgnored private var starting: Task<Void, Never>?
    @ObservationIgnored private var lastOpen: Task<Void, Never>?

    private static let log = Logger(subsystem: "app.drawnway", category: "drive")
    private static let simulatedMps = 14.0
    /// The server of the road files is asked again this often while one is missing.
    private static let marksAgainS = 60
    private static let marksTries = 45

    /// `store` is where the map library keeps parts of the map.
    public convenience init(settings: Settings, store: any MapStore) throws {
        var support = URL.applicationSupportDirectory.appending(path: "Drawnway")
        #if DEBUG
            // A screen test begins with nothing kept by the one before.
            if ProcessInfo.processInfo.environment["DW_FRESH"] != nil {
                support = .temporaryDirectory.appending(path: UUID().uuidString)
            }
        #endif
        let caches = URL.cachesDirectory.appending(path: "roadside")
        try self.init(
            settings: settings, shelf: RouteShelf(folder: support), roadside: Roadside(folder: caches),
            service: RoadService.recorded ?? RoadService(), maps: OfflineMaps(store: store),
            reminders: PhoneReminders(), ear: Self.ear)
    }

    init(
        settings: Settings,
        shelf: RouteShelf,
        roadside: Roadside,
        language: String = shownLanguage,
        now: @escaping @Sendable () -> UInt64 = TripClock.nowMs,
        second: Duration = .seconds(1),
        positions: (any PositionSource)? = nil,
        service: RoadService = RoadService(),
        maps: OfflineMaps? = nil,
        reminders: any Reminding,
        tracker: Tracker? = nil,
        ear: (any Hearing)? = nil,
        lists: URL = URL.cachesDirectory.appending(path: "nearby")
    ) throws {
        self.maps = maps
        self.settings = settings
        self.language = language
        packs = VoicePacks(folder: shelf.folder)
        let listening = Listening(ear: ear ?? PhoneHearing(language: language), second: second)
        self.listening = listening
        let commands = Commands(listening: listening, language: coreLanguage(language) ?? .english, second: second)
        self.commands = commands
        self.shelf = shelf
        self.roadside = roadside
        closedRoads = roadside.closedRoads
        self.now = now
        self.second = second
        self.positions = positions ?? Positions()
        saved = SavedPlaces(folder: shelf.folder)
        trips = TripLog(folder: shelf.folder)
        self.tracker = tracker ?? Tracker(folder: shelf.folder)
        planned = PlannedDrives(folder: shelf.folder, reminders: reminders)
        let avoided = Avoided(folder: shelf.folder)
        self.avoided = avoided
        self.service = service
        let weather = RouteWeather(service: service)
        self.weather = weather
        finder = FloodFinder(weather: weather, files: roadside.floods)
        ownAlerts = OwnAlerts(folder: shelf.folder)
        ownAlerts.second = second
        let planner = Planner(service: service, avoided: avoided, finder: finder, language: language)
        planner.apart = { settings.apart }
        self.planner = planner
        core = try Core(languageTag: language)
        surroundings = Surroundings(core: core, marks: roadside, closed: closedRoads, now: now)
        wayBack = WayBack(core: core, service: service, now: now) {
            settings.routeOptions
        } off: {
            let held = avoided.inForce(lifting: planner.plan?.lifted ?? [])
            return KeptOff(points: held.closed + held.spots, streets: held.streets)
        } closed: {
            avoided.closed.reversed()
        } avoided: {
            avoided.inForce(lifting: planner.plan?.lifted ?? []).entries
        } keepOff: {
            avoided.inForce(lifting: planner.plan?.lifted ?? []).off($0)
        }
        nearby = Nearby(core: core, service: service, folder: lists)
        rules = RoadRules(
            core: core, service: service, folder: lists.appending(path: "rules"), paid: { settings.paidTolls.all },
            now: now)
        limits = RoadLimits(core: core, service: service, shelf: shelf, now: now)
        avoided.clock = { [weak self] in self?.clock() ?? Date() }
        wayBack.handOn = { [weak self] in self?.take($0) }
        wayBack.enters = { [weak self] places in
            self?.notice = places.map { L("route_still_enters", $0) }.joined(separator: "\n")
        }
        wayBack.reroutes = { [weak self] in
            guard let self else { return false }
            return drive?.reroutes == true && !electric.detouring
        }
        wayBack.detours = { [weak self] in self?.electric.detouring == true }
        wayBack.instead = { [weak self] in self?.towardCharger(insteadOf: $0) }
        wayBack.calculateAgain = { [weak self] in await self?.calculateAgain() }
        voice.finished = { [weak self] id, said in
            guard let self else { return }
            take(core.speechFinished(id: id, succeeded: said, nowMs: self.now()))
        }
        commands.setting = { [weak self] in
            self?.commandSetting ?? CommandSetting(routes: [], driving: false, hasRoute: false)
        }
        commands.say = { [weak self] in self?.say(answer: $0) }
        // What guides the driver does not wait for what they say.
        voice.begins = { [weak listening] in listening?.giveWay() }
        listening.changed = { [weak self] in self?.voice.listens = $0 }
        listening.talking = { [weak self] in self?.voice.talking == true }
        listening.silent = { [weak self] in await self?.voice.silent() }
        settings.changed = { [weak self] in self?.applySettings() }
        ownAlerts.changed = { [weak self] in self?.tellOwnAlerts() }
        planned.clock = { [weak self] in self?.clock() ?? Date() }
        reminders.opened = { [weak self] in self?.dueID = $0 }
        applySettings()
    }

    // MARK: Routes

    /// Called by each screen that opens. Only the first has something to find.
    public func start() async {
        let task = starting ?? Task { await load() }
        starting = task
        await task.value
    }

    private func load() async {
        locationAllowed = positions.access == .allowed || positions.access == .approximate
        if !saved.load() { tell(L("saved_places_lost")) }
        if !avoided.load() { tell(L("refused_list_lost")) }
        if !ownAlerts.load() { Self.log.error("The marked alerts could not be read") }
        // A lost history stops nobody from driving.
        if !trips.load() { Self.log.error("The trip history could not be read") }
        await refresh()
        await packs.load()
        chooseVoice()
        await maps?.load()
        if let trip = settings.underway { unfinished = routes.first { $0.id == trip.route } }
        if unfinished == nil { settings.underway = nil }
        // Before the yes to the Terms no road is asked for.
        if settings.hasAgreed { await restoreDrawing() }
        // After the rest, which a plan touched before the app had started must find in place.
        if !planned.load() { Self.log.error("The planned drives could not be read") }
    }

    /// Opens a file the driver picked or another app handed over.
    public func open(file: URL) async {
        leaveRequest()
        await inTurn { model in
            do {
                let brought = try await Self.read(file)
                let name = file.deletingPathExtension().lastPathComponent
                // A line that was brought is followed as it is, also one the app once calculated.
                let (bytes, tracks) = try await Task.detached {
                    (broughtInRoute(bytes: brought) ?? brought, try routeTracks(bytes: brought))
                }.value
                guard tracks.isEmpty else {
                    if model.opening == model.request {
                        model.tracks = TrackQuestion(bytes: brought, name: name, tracks: tracks)
                    }
                    return
                }
                await model.load(bytes, name: name)
            } catch let error as CoreError {
                model.problem = error.text
            } catch {
                model.problem = L("error_bad_file")
            }
        }
    }

    /// Opens a route that came some other way than as a file of its own.
    func open(bytes: Data, name: String) async {
        leaveRequest()
        await inTurn { await $0.load(bytes, name: name) }
    }

    func open(_ kept: KeptRoute, reversed: Bool = false) async {
        leaveRequest()
        await inTurn { model in
            do {
                let beside = await model.shelf.beside(kept.id, reversed: reversed)
                if let fixed = model.goodToday(beside), fixed.chosen {
                    await model.load(
                        fixed.gpx, name: kept.name, kept: kept, reversed: reversed, corrected: true, beside: beside)
                } else {
                    let bytes = try await model.shelf.file(of: kept.id)
                    await model.load(bytes, name: kept.name, kept: kept, reversed: reversed, beside: beside)
                }
            } catch {
                model.problem = L("error_library")
            }
        }
    }

    /// Opens a route that was just drawn. Returns whether it is kept and on the screen.
    func openDrawn(_ bytes: Data, name: String) async -> Bool {
        let asked = leaveRequest()
        let before = route?.info.load
        await inTurn { await $0.load(bytes, name: name) }
        // Left for another one meanwhile, the route on the screen is not this one.
        return asked == request && route?.kept != nil && route?.info.load != before
    }

    /// Puts a route that was changed in the place of the kept one, and opens it. Returns whether it is kept.
    func openChanged(_ bytes: Data, name: String, insteadOf id: UUID) async -> Bool {
        let asked = leaveRequest()
        var changed: KeptRoute?
        await inTurn { model in
            guard let info = try? await Task.detached(operation: { try routeInfo(bytes: bytes) }).value else { return }
            changed = try? await model.shelf.replace(id, with: bytes, name: name, info: info)
            guard changed != nil else { return }
            // What was kept for the line of before is not for this one.
            await model.maps?.forget(id)
            model.nearby.forget(id)
            model.rules.forget(id)
            if model.unfinished?.id == id { model.letUnfinishedGo() }
            await model.refresh()
        }
        guard let changed else { return false }
        if asked == request { await open(changed) }
        return true
    }

    /// The route on the screen turned around, or back to how it was drawn.
    func turnAround() async {
        guard let route, let kept = route.kept else { return }
        await open(kept, reversed: !route.reversed)
    }

    func openSample() async {
        guard let file = SharedFiles.sample("paris"), let bytes = try? Data(contentsOf: file) else { return }
        leaveRequest()
        await inTurn { await $0.load(bytes, name: L("sample_trip"), keeps: false, sample: true) }
    }

    /// The driver went on to something else: an answer still on its way must not take its place.
    @discardableResult
    func leaveRequest() -> Int {
        request += 1
        wanted = nil
        comparing = nil
        tracks = nil
        if correction == .asking { correction = .none }
        planner.stopCalculating()
        return request
    }

    /// Shows one of the calculated routes. It is kept when it is driven, not when it is looked at.
    func show(_ way: Way) async {
        await inTurn { await $0.load(way.choice.gpx, name: L("unnamed_route"), keeps: false, calculated: true) }
    }

    /// Routes are opened one after the other, each to its end. The core holds the route it read last,
    /// so that has to be the one on the screen: a trip on another line would be the worst of errors.
    private func inTurn(_ work: @escaping @MainActor (DriveModel) async -> Void) async {
        guard !driving else { return }
        let mine = request
        await queued { model in
            model.opening = mine
            await work(model)
        }
    }

    /// Ends when nothing is being opened.
    func opened() async {
        while loading {
            await lastOpen?.value
            // Whoever asked for it may still have to be told.
            await Task.yield()
        }
    }

    private func queued(_ work: @escaping @MainActor (DriveModel) async -> Void) async {
        opens += 1
        defer { opens -= 1 }
        let before = lastOpen
        let mine = Task {
            await before?.value
            await work(self)
        }
        lastOpen = mine
        await mine.value
    }

    private func load(
        _ bytes: Data, name: String, kept: KeptRoute? = nil, reversed: Bool = false, keeps: Bool = true,
        calculated: Bool = false, sample: Bool = false, corrected: Bool = false, beside: Beside = Beside()
    ) async {
        do {
            let info = try await Self.load(core, bytes, reversed: reversed && !corrected)
            // Closed meanwhile, or another one was opened. The core goes back to what is on the screen.
            guard opening == request else { return await loadAgain() }
            let called = info.name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let title = kept?.name ?? (called.isEmpty ? name : called)
            var entry = kept
            if keeps, entry == nil {
                entry = try? await shelf.keep(bytes, name: title.isEmpty ? L("unnamed_route") : title, info: info)
                if entry == nil { problem = L("error_route_not_kept") }
                await refresh()
            }
            var beside = beside
            if kept == nil, let entry {
                // The same file again is the route that was kept, with what was made of it.
                beside = await shelf.beside(entry.id, reversed: false)
                if let fixed = goodToday(beside), fixed.chosen {
                    return await load(fixed.gpx, name: entry.name, kept: entry, corrected: true, beside: beside)
                }
            }
            guard opening == request else { return await loadAgain() }
            arrived = nil
            // With the route and never before it: what is beside one is not of another.
            self.beside = beside
            checked = nil
            correction = .none
            if !calculated { planner.clearWays() }
            route = OpenRoute(
                kept: entry, name: entry?.name ?? title, reversed: reversed, info: info, file: bytes,
                calculated: calculated, sample: sample, corrected: corrected)
            findMarks(info.load)
            findLimits()
            findRules()
            lookAtRoute()
            lookEachMinute()
        } catch let error as CoreError {
            problem = error.text
        } catch {
            problem = L("error_generic")
        }
    }

    func closeRoute() {
        guard !driving else { return }
        leaveRequest()
        planner.clearWays()
        marking?.cancel()
        limitsWork?.cancel()
        rules.stop()
        limiting = nil
        route = nil
        unmet = false
        marks = nil
        arrived = nil
        checking?.cancel()
        stopAsking()
        if recordedWaits { Task { await showRecorded() } }
        minutes?.cancel()
        closings = nil
        checked = nil
        beside = Beside()
        correction = .none
    }

    /// Whether the name could be used.
    func rename(_ kept: KeptRoute, to name: String) async -> Bool {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return false }
        do {
            try await shelf.rename(kept.id, to: name)
            await refresh()
            return true
        } catch ShelfError.nameTaken {
            problem = L("error_name_taken")
        } catch {
            problem = L("error_library")
        }
        return false
    }

    func delete(_ kept: KeptRoute) async {
        do {
            try await shelf.delete(kept.id)
            await maps?.forget(kept.id)
            nearby.forget(kept.id)
            rules.forget(kept.id)
            try? planned.forget(route: kept.id)
            if comparing?.first.kept.id == kept.id || comparing?.second.kept.id == kept.id { comparing = nil }
            if route?.kept?.id == kept.id { closeRoute() }
            if unfinished?.id == kept.id { letUnfinishedGo() }
        } catch {
            problem = L("error_library")
        }
        await refresh()
    }

    /// The route as GPX, whatever file it came from.
    func gpx(of kept: KeptRoute) async throws -> Data {
        let bytes = try await shelf.file(of: kept.id)
        return try await Task.detached { try routeAsGpx(bytes: bytes) }.value
    }

    func refresh() async {
        do {
            routes = try await shelf.routes()
        } catch {
            tell(L("error_library"))
        }
    }

    /// Adds to what is being told, and does not take its place.
    private func tell(_ text: String) {
        guard let problem, problem != text else {
            problem = text
            return
        }
        self.problem = "\(problem)\n\(text)"
    }

    // MARK: The trip

    /// Starts following the open route with the position of the phone.
    func go(takingUp: Bool = false) async {
        if route?.sample == true { return simulate() }
        // A stop or a street to avoid on its way would be left out.
        guard !driving, !busy, let asked = route?.info.load else { return }
        // It goes through what was let through for the trip before, and only for that one, or through what is
        // avoided since an hour that came after it was calculated.
        if !takingUp, plan != nil, unmet || planner.avoidsMoreNow { return await offerAgain(avoidsMore: true) }
        // What the driver starts with is not changed any more.
        planner.stopLooking()
        // A trip that goes on was let go when it began.
        if !takingUp { guard await stillGood(asked) else { return } }
        guard takingUp || mayStart else {
            problem = forbidden.text
            return
        }
        guard await mayLocate(), route?.info.load == asked else { return }
        // A street may have closed while the question was open.
        if !takingUp { guard await stillGood(asked) else { return } }
        await keepWay()
        // Only the route the driver pressed Start on.
        guard let route, route.info.load == asked else { return }
        // The question can stay open long enough for something else to happen.
        guard !driving, !busy else { return }
        guard takingUp || mayStart else {
            problem = forbidden.text
            return
        }
        do {
            stopMarking()
            let first = takingUp ? try core.takeUpTrip(nowMs: now()) : try core.startTrip(nowMs: now())
            begin(first, simulated: false)
            unfinished = nil
            settings.underway = route.kept.map {
                Underway(route: $0.id, reversed: route.reversed, closed: avoided.closed)
            }
            followPositions()
            // It may have been opened with no network.
            findLimits()
            findRules()
        } catch {
            problem = L("error_navigation_start")
        }
    }

    /// Holds the line the driver starts with against what the phone knows now. A line that went around what
    /// was closed on another day gives way to the one that was brought, and is started by another tap.
    private func stillGood(_ asked: UInt64) async -> Bool {
        if let route, route.corrected, fixed == nil, let kept = route.kept {
            await open(kept, reversed: route.reversed)
            return false
        }
        lookAtRoute()
        await seen()
        return !driving && !busy && route?.info.load == asked
    }

    /// A calculated route about to be driven is kept, to go on with it if the system closes the app.
    private func keepWay() async {
        guard let route, route.calculated, route.kept == nil else { return }
        let entry = try? await keepSearched(
            route.file, name: route.name, info: route.info, place: nil,
            parksFor: planner.plan?.parksFor.map(Searched.init), sparing: settings.underway?.route)
        guard let entry else {
            problem = L("error_route_not_kept")
            return
        }
        guard self.route == route else { return await refresh() }
        self.route?.kept = entry
        await keepLimits()
        await refresh()
    }

    /// The map that was kept for a route whose place this one takes is now of this one.
    private func keepSearched(
        _ bytes: Data, name: String, info: RouteInfo, place: Searched?, parksFor: Searched?, sparing: UUID?
    ) async throws -> KeptRoute {
        // One at a time: the map goes from route to route, and would be lost on one already replaced.
        let last = keeping
        let task = Task {
            _ = await last?.result
            let before = try await shelf.routes().map(\.id)
            let entry = try await shelf.keepSearched(
                bytes, name: name, info: info, place: place, parksFor: parksFor, sparing: sparing)
            let gone = Set(before).subtracting(try await shelf.routes().map(\.id))
            for id in gone {
                nearby.forget(id)
                rules.forget(id)
            }
            if !gone.isEmpty { await maps?.handOver(from: gone, to: entry.id) }
            return entry
        }
        keeping = task
        return try await task.value
    }

    /// The driver left a calculated route: another one is put under the trip, to the same place.
    /// Returns why not. The core asks for it only then, and never for a line that was drawn or brought.
    /// One that still goes through a road seen closed is no way around it: `offClosures` says it was asked for that.
    func calculateAgain(offClosures: Bool = false) async -> WayBack.Problem? {
        guard driving, let before = route, let here = drive?.position, let end = before.info.geometry.last else {
            return .noWay
        }
        let trip = trip
        do {
            // Through the stops still ahead, and not those already made.
            let stops = before.info.stops.suffix(Int(drive?.stopsLeft ?? 0))
                .map { Stop(id: UUID(), name: "", point: $0) }
            let met = planner.toKeepOff(settings)
            func ways(off places: [FloodPlace]) async throws -> Planner.Found? {
                let found = try await planner.ways(
                    from: here, heading: core.offRouteHeading(), through: stops, to: end, name: before.name,
                    options: settings.routeOptions, lifting: plan?.lifted ?? [], evenThrough: places.isEmpty,
                    offPlaces: places)
                guard offClosures else { return found }
                let closures = avoided.closures
                return await found.only { await Avoided.entered(by: $0.choice, of: closures).isEmpty }
            }
            let (found, inZone) = try await staying(out: met, ways)
            // Stopped, and perhaps started again: that trip did not ask.
            guard !Task.isCancelled, let found, let way = found.first else { return .noWay }
            var done = false
            await queued { done = await $0.follow(way, insteadOf: before, on: trip) }
            if done {
                let through = way.avoidedPlace.map { L("blocked_ways_through", $0) } ?? L("blocked_ways")
                // Who started into a zone was told before.
                let told = [
                    found.throughAvoided ? through : nil, inZone && !met.inZone ? ZoneTrouble.noWay.text : nil,
                ].compactMap(\.self)
                if !told.isEmpty { notice = told.joined(separator: "\n") }
            }
            return done ? nil : .noWay
        } catch let trouble as RoadProblem {
            return WayBack.Problem(trouble)
        } catch {
            return .noWay
        }
    }

    /// The ways off the places known before the trip, for the driver has nobody to wait for. Into one of them is
    /// better than no way. With whether the first goes into a low emission zone.
    private func staying(
        out met: Met, _ ways: ([FloodPlace]) async throws -> Planner.Found?
    ) async throws -> (Planner.Found?, inZone: Bool) {
        func entered(_ route: Counted) async -> [FloodPlace] {
            await Met.places(of: met.zones, on: route.choice.line, lengthM: route.choice.lengthM)
        }
        func clear(_ found: Planner.Found) async -> Planner.Found? {
            met.zones.isEmpty ? found : await found.only { await entered($0).isEmpty }
        }
        var places = met.zonePlaces + (met.floods ?? [])
        var into: Planner.Found?
        // A way off one street of a zone may take the next one: it is asked for once more.
        for _ in 0..<2 where !places.isEmpty {
            do {
                guard let found = try await ways(places), !found.throughAvoided else { break }
                if let clear = await clear(found) { return (clear, false) }
                into = found
                for route in found.routes { places = await entered(route) + places }
            } catch let trouble as RoadProblem where [.noWay, .noRoad, .noWayAround].contains(trouble) {
                break
            }
        }
        if let into { return (into, true) }
        guard let found = try await ways([]) else { return (nil, false) }
        if let clear = await clear(found) { return (clear, false) }
        return (found, true)
    }

    /// Puts a route under the trip, unless the trip ended meanwhile.
    private func follow(_ way: Way, insteadOf before: OpenRoute, on trip: Int) async -> Bool {
        func isUnderWay() -> Bool { driving && trip == self.trip && route?.info.load == before.info.load }
        guard isUnderWay(), let info = try? await Self.load(core, way.choice.gpx, reversed: false) else { return false }
        guard isUnderWay(), let update = try? core.followLoadedRoute(nowMs: now(), rerouted: true) else {
            await loadAgain()
            return false
        }
        planner.dropWays()
        route = OpenRoute(
            kept: before.kept, name: before.name, reversed: false, info: info, file: way.choice.gpx,
            calculated: before.kept == nil, replaced: before.kept != nil)
        // What was found and made of the line before is not of this one.
        beside = Beside()
        correction = .none
        lookAtRoute()
        take(update)
        findMarks(info.load)
        await keepRerouted(way.choice.gpx, info)
        findLimits()
        findRules()
        return true
    }

    /// The trip goes on with the new route if the system closes the app. A route the driver gave a
    /// name to stays as it is.
    private func keepRerouted(_ bytes: Data, _ info: RouteInfo) async {
        // A simulation is not a trip that waits to be taken up again.
        guard !simulated, let route, let place = route.kept?.searched else { return }
        guard
            let entry = try? await keepSearched(
                bytes, name: route.name, info: info, place: place, parksFor: route.kept?.parksFor, sparing: nil)
        else {
            return
        }
        if self.route?.info.load == info.load {
            self.route?.kept = entry
            self.route?.replaced = false
            await keepLimits()
            if driving {
                settings.underway = Underway(route: entry.id, reversed: false, closed: avoided.closed)
            }
        }
        await refresh()
    }

    /// The core read another route than the one on the screen: it reads that one again.
    private func loadAgain() async {
        guard let route else { return }
        do {
            let info = try await Self.load(core, route.file, reversed: route.driven.reversed)
            self.route?.info = info
            lookAtRoute()
            findMarks(info.load)
            findLimits()
            findRules()
        } catch {
            problem = L("error_generic")
        }
    }

    /// Shows on the map where the phone is. An approximate place is enough for that.
    func findMe() async {
        let access = await positions.ask()
        locationAllowed = access == .allowed || access == .approximate
        if locationAllowed { hereAsked += 1 } else { refuse(L("location_blocked")) }
    }

    func mayLocate() async -> Bool {
        switch await positions.ask() {
        case .allowed:
            locationAllowed = true
            return true
        case .approximate: refuse(L("location_approximate"))
        case .refused, .notAsked: refuse(L("location_blocked"))
        }
        return false
    }

    private func refuse(_ text: String) {
        problem = text
        needsSettings = true
    }

    func simulate() {
        guard !driving, !busy, let route else { return }
        do {
            begin(try core.startTrip(nowMs: now()), simulated: true)
            let drive = Rehearsal(
                line: route.info.geometry, along: route.info.geometryAlongM, speedMps: Self.simulatedMps)
            rehearsing = Task { [weak self] in
                var run = 0
                while !Task.isCancelled, let self, driving, let fix = drive.fix(second: run, nowMs: now()) {
                    if !paused {
                        took(fix)
                        run += 1
                    }
                    do { try await Task.sleep(for: self.second) } catch { return }
                }
            }
        } catch {
            problem = L("error_navigation_start")
        }
    }

    func goOn() async {
        guard let kept = unfinished, let trip = settings.underway else { return }
        await open(kept, reversed: trip.reversed)
        guard route?.kept?.id == kept.id else { return }
        avoided.setClosed(trip.closed)
        await go(takingUp: true)
        if !driving { avoided.setClosed([]) }
    }

    func letUnfinishedGo() {
        unfinished = nil
        settings.underway = nil
    }

    func stop() {
        guard driving else { return }
        let (lastSeen, free) = (drive?.position, freely)
        let seen = free.on ? core.drivenSoFar() : []
        take(core.stopTrip(nowMs: now()))
        record(core.tripTotals(), lastSeen: lastSeen)
        end()
        if free.on { endFreely(free, seen: seen) }
        if recordedWaits { Task { await showRecorded() } }
    }

    func pause() { take(core.pauseTrip(nowMs: now())) }
    func resume() { take(core.resumeTrip(nowMs: now())) }
    func sayAgain() { take(core.repeatPrompt(nowMs: now())) }
    func sayWhatFollows() { take(core.sayWhatFollows(nowMs: now())) }
    func closeArrival() { arrived = nil }

    /// A simulation drives nobody, and leaves no car.
    private func record(_ totals: TripTotals?, lastSeen: Point?) {
        guard !simulated, let totals else { return }
        let name: String? = if case .recording(let name) = freely { name } else { route?.name }
        do {
            try trips.ended(totals, on: name, to: goal, lastSeen: lastSeen, costPerKm: settings.costPerKmMicros)
        } catch {
            // The trip itself is not affected: only its line in the history is missing.
            Self.log.error("A trip was not written in the history")
        }
    }

    /// The place a route was searched for. Where a line that was drawn or brought ends says nothing of it.
    private static func place(of route: OpenRoute) -> Point? {
        guard !route.reversed else { return nil }
        return route.kept?.parksFor?.point ?? route.kept?.searched?.point
    }

    func begin(_ update: Update, simulated: Bool) {
        trips.leaveOffer()
        planner.stopLooking()
        drivenWay = nil
        comparing = nil
        goal = freely.on ? nil : plan?.place.point ?? route.flatMap(Self.place)
        nearby.close()
        arrived = nil
        signalLost = false
        drive = nil
        self.simulated = simulated
        trip += 1
        closing = false
        driving = true
        tellTime()
        take(update)
        weatherWatch.look()
    }

    /// Tells the core the time of day, by which roads close. Also when the phone changes it.
    func tellTime() {
        let zone = TimeZone.current.secondsFromGMT() / 60
        take(
            core.setClock(
                unixMs: Int64(Date().timeIntervalSince1970 * 1000), utcOffsetMin: Int16(zone), nowMs: now()))
    }

    private func end() {
        nearby.close()
        // A simulation is not the trip that was left unfinished.
        if !simulated, !freely.on { settings.underway = nil }
        // The route can go through it: it is calculated anew if it is driven again.
        if !simulated, planner.endLifts() { unmet = true }
        if freely.on {
            surroundings.end()
            marks = nil
            freely = .no
        }
        driving = false
        drive = nil
        paused = false
        signalLost = false
        wayBack.end()
        wake?.cancel()
        rehearsing?.cancel()
        positions.stop()
        avoided.setClosed([])
        ownAlerts.end()
        weatherWatch.look()
        electric.end(arrived: arrived != nil)
    }

    private func took(_ fix: LocationFix) {
        guard driving else { return }
        take(core.location(fix: fix, nowMs: now()))
        if let drive { electric.step(drive) }
        lookAround()
    }

    func followPositions() { positions.start { [weak self] in self?.took($0) } }

    private func applySettings() {
        for update in settings.apply(to: core, nowMs: now()) { take(update) }
        chooseVoice()
        tellOwnAlerts()
        weatherWatch.look()
        electric.carChanged()
        findLimits()
        findRules()
        lookAtRoute()
        // Also when the yes comes with the routes already shown, or is taken back.
        if settings.further != further {
            further = settings.further
            lookFurther()
        }
    }

    /// Takes the voice of the settings into use.
    func chooseVoice() {
        let pack = packs[settings.voice]
        voice.chosen = pack == nil ? settings.voice : nil
        if !settings.muted { voice.prepare(language: language) }
        let speaks = pack.flatMap { coreLanguage($0.manifest.language) }
        guard speaks != clipLanguage else { return }
        clipLanguage = speaks
        take(core.setVoicePackLanguage(language: speaks, nowMs: now()))
    }

    private func tellOwnAlerts() {
        take(core.setOwnAlerts(alerts: settings.ownAlerts ? ownAlerts.all : [], nowMs: now()))
    }

    /// What of the route under way floods.
    func tell(of floods: [FloodStretch]) { take(core.setFloodsAhead(ahead: floods, nowMs: now())) }

    /// Whether the driver heads for a charger: leaving the line is not told then.
    func setChargerStop(_ on: Bool) { take(core.setChargerStop(on: on, nowMs: now())) }

    func sayChargeShort() { take(core.sayChargeShort(nowMs: now())) }

    func tell(of weather: [WeatherAhead]) { take(core.setWeatherAhead(ahead: weather, nowMs: now())) }

    /// What floods around a vehicle on no route.
    func tell(around floods: [FloodPlace], at place: Point?) {
        do { try core.setFloodsAround(found: floods, at: place, nowMs: now()) } catch {
            Self.log.error("What floods around was refused by the core")
        }
    }

    /// Carries out an answer of the core.
    private func take(_ update: Update) {
        for effect in update.effects {
            switch effect {
            case .speak(let id, let text, let language, let clips):
                voice.say(text, language: language, id: id, recorded: packs[settings.voice]?.recorded(for: clips))
            case .stopSpeaking(let id): voice.stop(id: id)
            }
        }
        guard driving else { return }
        drive = update.drive
        paused = update.paused
        wait(until: update.wakeAtMs)
        if update.drive?.wayBackDue == true { wayBack.askByItself() }
        for event in update.events {
            switch event {
            case .signalLost: signalLost = true
            case .signalBack: signalLost = false
            // Mute means no sound of the app at all. The speed still turns red.
            case .speeding: if settings.speedIsHeard { voice.beep() }
            case .recovered: Self.log.error("The core failed on an input and started over")
            case .arrived:
                arrived = core.tripTotals()
                record(arrived, lastSeen: drive?.position)
                // There is nothing left to offer a route to. The plan stays: driven again, the route may have to be
                // calculated anew, for what was let through or for the hours of what is avoided.
                planner.dropWays()
                // What is left to say is said: the voice does not need the trip.
                end()
                return
            default: break
            }
        }
    }

    private func wait(until wakeAtMs: UInt64?) {
        wake?.cancel()
        guard let wakeAtMs else { return }
        let current = now()
        let left = wakeAtMs > current ? wakeAtMs - current : 0
        let pause = second * (Double(left) / 1000)
        wake = Task { [weak self] in
            do { try await Task.sleep(for: pause) } catch { return }
            guard let self, driving else { return }
            take(core.tick(nowMs: now()))
        }
    }

    // MARK: What stands beside the route

    /// Ends when the limits of the open route are known, or cannot be had.
    func limitsFound() async { await limitsWork?.value }

    /// Asks once for a route, and again only when that gave nothing: on Start, or after a change of settings.
    private func findLimits() {
        guard settings.wantsRoads, let route else {
            limitsWork?.cancel()
            limiting = nil
            return
        }
        let load = route.info.load
        guard known?.load != load, limiting != load else { return }
        limitsWork?.cancel()
        limiting = load
        limitsWork = Task { [weak self, limits] in
            let found = await limits.find(
                load, kept: route.sameKept, reversed: route.reversed, corrected: route.corrected)
            guard let self, !Task.isCancelled else { return }
            limiting = nil
            guard let found else { return }
            known = (load, found)
            // Slow roads take less of a battery.
            electric.replan()
            await keepLimits()
            lookAtRoute()
        }
    }

    /// Kept with the route, which may have become a kept one only after they were found.
    private func keepLimits() async {
        guard let known, let route, known.load == route.info.load, let id = route.sameKept?.id else { return }
        await shelf.keep(
            limits: known.limits, under: route.file, of: id, reversed: route.reversed, corrected: route.corrected)
    }

    /// What is known of the roads under the route of a load.
    func knownLimits(of load: UInt64) -> Data? { known?.load == load ? known?.limits : nil }

    /// The limits the phone has for the open route, before anything is asked for.
    func keptLimits() async -> Data? {
        guard let route else { return nil }
        if let known = knownLimits(of: route.info.load) { return known }
        guard let id = route.sameKept?.id else { return nil }
        return await shelf.limits(of: id, reversed: route.reversed, corrected: route.corrected)
    }

    /// Returns whether it could be kept.
    @discardableResult
    func keepBeside() async -> Bool {
        guard let route, let id = route.kept?.id else { return false }
        return await shelf.keep(beside: beside, of: id, reversed: route.reversed)
    }

    /// The core says these before they are reached.
    func warn(_ load: UInt64, _ stretches: [WarnedStretch]) {
        core.setWarnedStretches(load: load, stretches: stretches, nowMs: now())
    }

    private func findMarks(_ load: UInt64) {
        marking?.cancel()
        marks = nil
        guard settings.lookups == true else { return }
        let tiles = core.roadTiles()
        marking = Task { [weak self] in
            for _ in 0..<Self.marksTries {
                guard let (files, complete) = await self?.roadside.files(tiles), !Task.isCancelled else { return }
                var readable = true
                if !files.isEmpty {
                    do {
                        guard let core = self?.core, let at = self?.now() else { return }
                        let found = try await Self.mark(core, load, files, at)
                        guard let self, !Task.isCancelled, route?.info.load == load else { return }
                        marks = found
                    } catch CoreError.BadRouteFile {
                        Self.log.error("A file of the roads could not be read")
                        await self?.roadside.forget(tiles)
                        readable = false
                    } catch {
                        // Another route was loaded since: it looks for its own.
                        return
                    }
                }
                if complete, readable { return }
                guard let pause = self.map({ $0.second * Self.marksAgainS }) else { return }
                do { try await Task.sleep(for: pause) } catch { return }
            }
        }
    }

    /// The answer to whether road details may be looked up online.
    func allowLookups(_ allowed: Bool) {
        settings.lookups = allowed
        if let route { findMarks(route.info.load) }
        findLimits()
        findRules()
    }

    // MARK: Off the main thread

    /// Reads a file that may be another app's, or still in the cloud. Waiting for it blocks a thread,
    /// so it has one of its own. A copy the system made for this app alone is removed afterwards.
    nonisolated static func read(_ file: URL, most: Int = RouteShelf.mostBytes) async throws -> Data {
        try await withCheckedThrowingContinuation { answer in
            DispatchQueue.global(qos: .userInitiated).async {
                let lent = file.startAccessingSecurityScopedResource()
                defer { if lent { file.stopAccessingSecurityScopedResource() } }
                var refused: NSError?
                var read: Result<Data, any Error> = .failure(CocoaError(.fileReadUnknown))
                NSFileCoordinator().coordinate(readingItemAt: file, options: [], error: &refused) { place in
                    read = Result { try whole(place, most: most) }
                }
                if let refused { read = .failure(refused) }
                if case .success = read, isOurCopy(file) { try? FileManager.default.removeItem(at: file) }
                answer.resume(with: read)
            }
        }
    }

    /// Whether the system put the file in the inbox of this app. Any other belongs to the driver,
    /// also one in a folder of the same name.
    nonisolated static func isOurCopy(_ file: URL) -> Bool {
        let inbox = URL.documentsDirectory.appending(path: "Inbox").resolvingSymlinksInPath()
        return file.deletingLastPathComponent().resolvingSymlinksInPath().path == inbox.path
    }

    nonisolated private static func whole(_ file: URL, most: Int) throws -> Data {
        let size = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
        if size > most {
            throw CoreError.BadRouteFile(problem: .tooLarge, reason: "\(size) bytes")
        }
        return try Data(contentsOf: file)
    }

    nonisolated private static func mark(
        _ core: Core, _ load: UInt64, _ files: [Data], _ nowMs: UInt64
    ) async throws -> RoadMarks {
        try await Task.detached { try core.setRoadTiles(load: load, files: files, nowMs: nowMs) }.value
    }

    nonisolated private static func load(_ core: Core, _ bytes: Data, reversed: Bool) async throws -> RouteInfo {
        try await Task.detached { try core.loadRoute(bytes: bytes, reversed: reversed) }.value
    }
}
