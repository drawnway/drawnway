import Combine
import DrawnwayCore
import DrawnwayWidget
import SwiftUI
import UniformTypeIdentifiers

/// Everything the map draws. The map itself belongs to the app, so that the rest runs without it.
public struct MapScene: Equatable {
    public var route: RouteInfo?
    public var drive: DriveState?
    public var marks: RoadMarks?
    /// The other routes offered to the same place.
    public var others: [[DrawnwayCore.Point]] = []
    /// The stretches of the route with something wrong.
    public var problems: [[DrawnwayCore.Point]] = []
    /// The path back to the route, while it is followed.
    public var wayBack: [DrawnwayCore.Point] = []
    /// While something is marked on the map: what was touched, and the areas avoided, the new one last.
    public var marking = false
    public var dots: [DrawnwayCore.Point] = []
    public var areas: [[DrawnwayCore.Point]] = []
    /// The areas and the roads that flood, while it rains hard there, and where the route enters them.
    public var floodAreas: [[DrawnwayCore.Point]] = []
    public var floodRoads: [[DrawnwayCore.Point]] = []
    public var floodSigns: [DrawnwayCore.Point] = []
    /// The places the driver marked, by the symbol of what is there.
    public var ownMarks: [String: [DrawnwayCore.Point]] = [:]
    /// The route being drawn.
    public var drawn: DrawnScene?
    /// The place looked at, and what it is near to.
    public var pinned: [DrawnwayCore.Point] = []
    public var night = false
    public var northUp = false
    /// Where the phone is can be shown: the driver allowed it.
    public var showsHere = false
    /// Goes up each time the driver asks to see where they are.
    public var hereAsked = 0
    /// What of the map is under the cards at its edges, in points.
    public var coveredTop = 0.0
    public var coveredBottom = 0.0
    public var coveredLeading = 0.0

    public init() {}

    /// What is the same on every screen.
    /// In the car nobody marks or draws: what the phone does meanwhile is not shown there.
    @MainActor init(model: DriveModel, night: Bool, inCar: Bool = false) {
        self.night = night
        route = model.route?.info
        drive = model.drive
        marks = model.marks
        if !model.driving {
            others = model.planner.ways.filter { $0.id != model.planner.chosen }.map(\.choice.line)
        }
        if model.drive?.wayBack == true { wayBack = model.wayBack.path }
        problems = model.problems.map(\.stretch)
        if let marker = model.marker, !model.driving, !inCar {
            marking = true
            dots = marker.marking.dots
            let outline = marker.marking.outline
            areas =
                model.avoided.inForce(lifting: model.plan?.lifted ?? []).areas
                + (outline.count >= Marking.fewestCorners ? [outline] : [])
            // Dashed as what is wrong on a route: the part that would be avoided, or the sides so far.
            problems = [marker.part?.line ?? (marker.marking.kind == .corners ? outline : [])]
        }
        if model.settings.ownAlerts { ownMarks = model.ownAlerts.marks }
        if let floods = model.weatherWatch.shown?.floods {
            floodAreas = floods.places.filter(\.isArea).map(\.points)
            floodRoads = floods.places.filter { !$0.isArea }.map(\.points)
            floodSigns = floods.entered
        }
        pinned = model.pinned
        // With nothing else on the map, where the car was left.
        if model.route == nil, inCar || model.marker == nil, !model.driving, let parked = model.trips.parked {
            dots = [parked]
        }
        if let drawer = model.drawer, !model.driving, !inCar {
            drawn = DrawnScene(drawer)
            // The open route waits under it.
            (route, marks) = (nil, nil)
            (others, problems, pinned) = ([], [], [])
            (floodAreas, floodRoads, floodSigns, ownMarks) = ([], [], [], [:])
            dots = drawer.drawing.selected.map { [drawer.drawing.trace.spots[$0].at] } ?? []
        }
        if let two = model.comparing, !model.driving, !inCar {
            route = two.first.info
            others = [two.second.info.geometry]
            (marks, drawn) = (nil, nil)
            (problems, pinned, dots) = ([], [], [])
            (floodAreas, floodRoads, floodSigns, ownMarks) = ([], [], [], [:])
        }
        showsHere = model.locationAllowed
        hereAsked = model.hereAsked
        northUp = model.settings.northUp
    }
}

extension View {
    /// For a round button over the map.
    fileprivate func floats() -> some View {
        background(.regularMaterial, in: .circle).shadow(color: .black.opacity(0.2), radius: 5, y: 2)
    }
}

extension DriveModel {
    /// By daylight: dark when it is night where the vehicle or the route is. Nothing open: as the phone.
    var chosenScheme: ColorScheme? {
        switch settings.look {
        case .light: .light
        case .dark: .dark
        case .daylight:
            (drive?.position ?? route?.info.geometry.first).map { place in
                let now = Int64(Date().timeIntervalSince1970 * 1000)
                return isNight(lat: place.lat, lng: place.lng, unixMs: now) ? .dark : .light
            }
        }
    }
}

/// The one screen of the app: the map, and over it what there is to do now.
public struct RootView<Map: View>: View {
    private let model: DriveModel
    private let map: (MapScene, Binding<Bool>) -> Map
    @Environment(\.colorScheme) private var systemScheme
    @Environment(\.verticalSizeClass) private var height
    @Environment(\.scenePhase) private var phase
    /// A file handed over before the Terms were agreed to.
    @State private var waiting: URL?
    /// What waits would take the place of the route on the screen, or of how the trip went.
    @State private var asksToReplace = false
    @State private var following = true
    @State private var picking = false
    @State private var looking: PlacePurpose?
    @State private var showsPlaces = false
    @State private var showsRoutes = false
    @State private var showsSettings = false
    @State private var showsNearby = false
    @State private var showsAvoided = false
    @State private var avoiding: SpokenStreet?
    @State private var showsDetails = false
    @State private var joining: DriveModel.Joining?
    /// What the driver chose at the end of the tour seen from the settings.
    @State private var toured = TourEnd.home
    @State private var top = 0.0
    @State private var tall = 0.0
    @State private var bottom = 0.0
    /// How tall the panel is with nothing of it out of sight.
    @State private var whole = 0.0
    @Environment(\.dynamicTypeSize) private var textSize

    /// `map` draws a scene. The binding says whether it follows the vehicle: a finger on the map ends it.
    public init(model: DriveModel, @ViewBuilder map: @escaping (MapScene, Binding<Bool>) -> Map) {
        self.model = model
        self.map = map
    }

    public var body: some View {
        content
            .preferredColorScheme(model.chosenScheme)
            .tint(Palette.tint(model.chosenScheme ?? systemScheme))
            .task { await model.start() }
            .onOpenURL { file in
                // Nor does it take the place of a trip or of what is being drawn.
                // A touch of the widget is for now: after the trip or the drawing nobody waits for it.
                if QuickLink(file) != nil, model.driving || model.drawer != nil { return }
                waiting = file
                openWaiting()
            }
            .onChange(of: model.due, initial: true) { openWaiting() }
            .onReceive(timeChanges) { _ in model.tellTime() }
            // The driver may be back from allowing the notices.
            .onChange(of: phase) {
                if phase == .active {
                    Task { await model.planned.remindAgain() }
                    if model.backups.cutShort { Task { await model.backups.sendChanges() } }
                }
                if phase == .background { model.sendChanges() }
            }
    }

    @ViewBuilder private var content: some View {
        // Before the yes nothing is asked of any server, and the map asks for its tiles.
        if !model.settings.hasAgreed {
            FirstRun { model.settings.agree() }
        } else if !model.settings.toured {
            Tour(required: true, done: begin)
        } else {
            main
        }
    }

    /// What was brought meanwhile comes first, and then what the driver chose at the end of the tour.
    private func begin(_ end: TourEnd) {
        model.settings.toured = true
        Task {
            await model.restoreDrawing()
            guard waiting == nil, model.due == nil, model.drawer == nil else { return openWaiting() }
            go(on: end)
        }
    }

    private func goOn() {
        // What is being drawn is not hidden under it, nor does it hide what was asked for.
        guard model.drawer == nil, !model.driving else { return }
        go(on: toured)
        toured = .home
    }

    private func go(on end: TourEnd) {
        switch end {
        case .home: break
        case .openRoute: picking = true
        case .sample: Task { await model.openSample() }
        }
    }

    private func openWaiting() {
        guard waiting != nil || model.due != nil else { return }
        guard model.settings.hasAgreed, model.settings.toured, model.drawer == nil, !model.driving else { return }
        // Opened under another screen it would not be seen. This is called again when that one is gone.
        guard model.tracks == nil, !model.takingTrack else { return }
        guard !covered else {
            (looking, showsPlaces, showsRoutes, showsSettings, showsNearby) = (nil, false, false, false, false)
            (showsAvoided, avoiding) = (false, nil)
            model.commands.close()
            (showsDetails, joining) = (false, nil)
            return
        }
        // The widget names what the driver wants: there is nothing to ask.
        let isQuick = waiting.flatMap(QuickLink.init) != nil
        if !isQuick, model.route != nil || model.arrived != nil { asksToReplace = true } else { takeWaiting() }
    }

    private func takeWaiting() {
        if let waiting {
            self.waiting = nil
            if let quick = QuickLink(waiting) { return go(by: quick) }
            Task {
                if RouteLinks.isOne(waiting) {
                    await model.open(link: waiting)
                } else {
                    await model.open(file: waiting)
                }
                // A drive can have become due beside it.
                openWaiting()
            }
        } else if let due = model.due {
            model.dueID = nil
            Task { await model.open(due) }
        }
    }

    /// The app may have been closed until now: the places are read first.
    private func go(by quick: QuickLink) {
        Task {
            await model.start()
            // The start may have brought a drawing back.
            guard !model.driving, model.drawer == nil, !covered else { return }
            let mark: PlaceMark? =
                switch quick {
                case .search: nil
                case .home: .home
                case .work: .work
                }
            if let mark, let place = model.saved[mark] {
                await model.routes(to: place.found)
            } else {
                looking = mark.map(PlacePurpose.save) ?? .go
            }
        }
    }

    private var timeChanges: some Publisher<Notification, Never> {
        let center = NotificationCenter.default
        return center.publisher(for: .NSSystemClockDidChange)
            .merge(with: center.publisher(for: .NSSystemTimeZoneDidChange))
            .receive(on: RunLoop.main)
    }

    /// A phone on its side: the cards go beside the map, which has no height to give.
    private var beside: Bool { height == .compact }
    private let besideWidth = 340.0

    private var main: some View {
        ZStack {
            map(scene, $following).ignoresSafeArea()
            if beside { cardsBeside } else { cardsOver }
        }
        .onGeometryChange(for: Double.self) {
            $0.size.height
        } action: {
            tall = $0
        }
        .modifier(DrawQuestions(model: model))
        .onChange(of: model.tracks == nil && !model.takingTrack) { openWaiting() }
        .sheet(isPresented: $showsRoutes, onDismiss: openWaiting) { RoutesSheet(model: model) }
        .sheet(item: $looking, onDismiss: searched) {
            PlacesSheet(model: model, planner: model.planner, purpose: $0)
        }
        .sheet(isPresented: $showsPlaces, onDismiss: openWaiting) { SavedPlacesSheet(model: model) }
        .sheet(isPresented: $showsNearby, onDismiss: openWaiting) { NearbySheet(model: model) }
        .modifier(
            CommandSheets(
                model: model, avoided: $showsAvoided, street: $avoiding, over: openWaiting, carryOut: carryOut)
        )
        .modifier(RouteSheets(model: model, showsDetails: $showsDetails, joining: $joining, closed: openWaiting))
        // What was drawn and saved, or is driven, is not to give way to what was asked for before it.
        .onChange(of: model.route?.info.load) { if model.drawer != nil { toured = .home } }
        .onChange(of: model.driving) { _, driving in if driving { toured = .home } }
        .onChange(of: model.drawer == nil && !model.driving) {
            if waiting != nil || model.due != nil { toured = .home }
            openWaiting()
            if !showsSettings { goOn() }
        }
        .onChange(of: model.pinned) { _, pinned in if !pinned.isEmpty { following = false } }
        // Back at the vehicle the place is not looked at any more.
        .onChange(of: following) { _, back in if back, model.driving { model.nearby.unpin() } }
        .modifier(PressedPlace(model: model))
        // Nothing else opens while the sheet is still closing.
        .sheet(isPresented: $showsSettings, onDismiss: leftSettings) {
            SettingsSheet(model: model, settings: model.settings) { toured = $0 }
        }
        .fileImporter(
            isPresented: $picking, allowedContentTypes: Self.fileTypes, allowsMultipleSelection: true
        ) { picked in
            if case .success(let files) = picked { Task { await model.open(files: files) } }
        }
        .alert(L("received_route_title"), isPresented: $asksToReplace) {
            Button(L("open_received"), action: takeWaiting)
            Button(L("cancel"), role: .cancel) { (waiting, model.dueID) = (nil, nil) }
        } message: {
            Text(L("received_route_text"))
        }
        .alert(L("lookups_title"), isPresented: .constant(asksLookups)) {
            Button(L("lookups_allow")) { model.allowLookups(true) }
            Button(L("lookups_not_now"), role: .cancel) { model.allowLookups(false) }
        } message: {
            Text(L("lookups_body"))
        }
        .problems(model, covered: covered)
        .bringsIn(model, covered: covered)
        .onChange(of: model.driving, initial: true) { _, driving in
            following = true
            #if os(iOS)
                UIApplication.shared.isIdleTimerDisabled = driving
            #endif
        }
    }

    private func searched() {
        model.planner.forgetSearch()
        openWaiting()
    }

    private func leftSettings() {
        if waiting != nil || model.due != nil { toured = .home }
        openWaiting()
        goOn()
    }

    /// Under another screen nothing more can be shown.
    private var covered: Bool {
        looking != nil || showsPlaces || showsRoutes || showsSettings || showsNearby || showsDetails || joining != nil
            || showsAvoided || avoiding != nil || model.commands.shown
    }

    private var cardsOver: some View {
        VStack(spacing: 10) {
            if model.driving { above }
            // With the largest letters too there is map left to draw on.
            Spacer(minLength: model.drawer == nil || model.driving ? 0 : tall * 0.2)
            besideMap
            panel
        }
        .padding(.horizontal, 12)
        .padding(.bottom, 8)
        .frame(maxWidth: 560)
    }

    private var cardsBeside: some View {
        HStack(alignment: .bottom, spacing: 10) {
            VStack(spacing: 10) {
                if model.driving { above }
                Spacer(minLength: 0)
                panel
            }
            .frame(width: besideWidth)
            besideMap
        }
        .padding(.vertical, 8)
        .padding(.horizontal, 12)
    }

    private var above: some View {
        VStack(spacing: 8) {
            TurnCard(
                drive: model.drive, signalLost: model.signalLost, freely: model.freely, units: model.settings.units,
                sayAgain: model.sayAgain, sayWhatFollows: model.sayWhatFollows)
            if model.drive?.wayBackOffered == true { WayBackOffer(wayBack: model.wayBack) }
            if let drive = model.drive { WarningPill(drive: drive, units: model.settings.units) }
        }
        .onGeometryChange(for: Double.self) {
            $0.size.height
        } action: {
            top = $0
        }
    }

    private var besideMap: some View {
        VStack(spacing: 10) {
            if !model.driving, model.drawer == nil, let place = model.trips.parkHere {
                ParkHereRow(model: model, place: place)
                    .padding(8).background(.regularMaterial, in: .rect(cornerRadius: 20))
            }
            if !model.driving, model.drawer == nil, model.drivenWay != nil {
                KeepDrivenRow(model: model)
                    .padding(8).background(.regularMaterial, in: .rect(cornerRadius: 20))
            }
            if model.driving { MarkAlert(alerts: model.ownAlerts) }
            if let notice = model.notice {
                NoticePill(text: notice, lasts: model.driving ? 12 : 5) { model.notice = nil }
            }
            if model.driving, let pin = model.shownNearby?.pin {
                PinnedPill(model: model, place: pin) { following = true }
            }
            onMap
        }
    }

    private func carryOut(_ command: VoiceCommand) {
        switch command {
        case .useRoute(let route): Task { await model.use(route) }
        case .avoidStreet(let name): avoiding = SpokenStreet(name: name)
        case .plain(let action): carryOut(action)
        }
    }

    private func carryOut(_ action: SpokenAction) {
        switch action {
        case .pause: model.pause()
        case .resume: model.resume()
        case .stop: model.stop()
        case .mute, .unmute: model.settings.muted = action == .mute
        case .fuel: showNearby(.fuel)
        case .parking: showNearby(.parking)
        case .charging: showNearby(.charging)
        case .food: showNearby(.food)
        case .menu: showsSettings = true
        case .avoidedPlaces: showsAvoided = true
        case .search: looking = .go
        case .yes, .no: break
        }
    }

    private func showNearby(_ target: NearbyTarget?) {
        if let target {
            model.lookNearby(for: target)
        } else if model.shownNearby?.stage != .asking {
            // A list still on its way is shown again, and not asked for twice.
            model.offerNearby()
        }
        showsNearby = true
    }

    private var onMap: some View {
        HStack(alignment: .bottom) {
            MapCredit()
            Spacer()
            if model.driving {
                VStack(spacing: 10) {
                    microphone
                    if !model.freely.on {
                        floating(L("nearby_along"), "magnifyingglass") { showNearby(nil) }
                        if model.mayCloseRoad { RoadClosedButton(model: model).floats() }
                    }
                    if model.marksAlerts {
                        floating(L("own_alert_mark"), "exclamationmark.bubble.fill") { model.markAlert() }
                    }
                    if !following { floating(L("follow_again"), "location.north.fill") { following = true } }
                }
            } else if !model.driving {
                VStack(spacing: 10) {
                    // A drawing needs the room, and its panel all that is done to it.
                    if model.drawer == nil {
                        microphone
                        floating(L("settings_more"), "gearshape.fill") { showsSettings = true }
                    }
                    floating(L("where_am_i"), "location.fill") { Task { await model.findMe() } }
                }
            }
        }
    }

    private var microphone: some View {
        floating(L("command_say"), "mic.fill") { Task { await model.commands.listen() } }
    }

    private func floating(_ text: String, _ symbol: String, _ action: @escaping () -> Void) -> some View {
        RoundButton(text: text, symbol: symbol, action: action).floats()
    }

    /// What is on the map matters while a route is looked at: its panel leaves it room, and scrolls.
    private var mostOfPanel: Double {
        let looksAtMap = model.route != nil && !model.driving && model.drawer == nil
        guard looksAtMap, !beside, tall >= 480, !textSize.isAccessibilitySize else { return .infinity }
        return tall * 0.55
    }

    private var panel: some View {
        // With large letters the panel can be taller than the room there is: then it scrolls.
        // One and the same view either way, so what was chosen or opened in it stays.
        ScrollView {
            now.onGeometryChange(for: Double.self) {
                $0.size.height
            } action: {
                whole = $0
            }
        }
        .scrollBounceBehavior(.basedOnSize)
        .frame(maxHeight: min(whole, mostOfPanel))
        .layoutPriority(1)
        .overlay {
            if model.busy, !model.driving, model.bringing == nil {
                ProgressView(model.loading ? L("loading_route") : L("road_finding")).padding().background(
                    .regularMaterial, in: .capsule)
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity)
        .background(.background, in: .rect(cornerRadius: 26))
        .shadow(color: .black.opacity(0.2), radius: 10, y: 2)
        .onGeometryChange(for: Double.self) {
            $0.size.height
        } action: {
            bottom = $0
        }
    }

    @ViewBuilder private var now: some View {
        if model.driving {
            DrivePanel(model: model) { showsSettings = true }
        } else if let drawer = model.drawer {
            DrawPanel(model: model, drawer: drawer).id(drawer.id)
        } else if let marker = model.marker {
            MarkingPanel(model: model, marker: marker)
        } else if let two = model.comparing {
            ComparePanel(model: model, two: two)
        } else if let totals = model.arrived {
            ArrivalPanel(
                electric: model.electric, totals: totals, units: model.settings.units, next: model.nextStage
            ) { next in
                Task { await model.open(next) }
            } close: {
                model.closeArrival()
            }
        } else if let pin = model.shownNearby?.pin {
            PinnedPanel(model: model, place: pin) {
                model.nearby.unpin()
                showsNearby = true
            }
        } else if let route = model.route {
            RoutePanel(
                model: model, route: route, addStop: { looking = .stop }, showNearby: showNearby,
                showDetails: { showsDetails = true }, joining: $joining)
        } else {
            HomePanel(
                model: model, whereTo: { looking = .go }, openFile: { picking = true },
                showRoutes: { showsRoutes = true }, setPlace: { looking = .save($0) },
                showPlaces: { showsPlaces = true })
        }
    }

    private var scene: MapScene {
        var scene = MapScene(model: model, night: (model.chosenScheme ?? systemScheme) == .dark)
        scene.coveredTop = model.driving && !beside ? top : 0
        scene.coveredBottom = beside ? 0 : bottom
        scene.coveredLeading = beside ? besideWidth : 0
        return scene
    }

    private var asksLookups: Bool {
        // With no route it is the drive itself that they serve.
        (model.freely.on || model.route != nil && model.drawer == nil && !model.driving)
            && model.settings.lookups == nil && model.problem == nil
    }

    /// What the core reads. The phone knows no name for most of them, so they go by the ending.
    private static var fileTypes: [UTType] {
        ["gpx", "kml", "kmz", "tcx", "geojson", "itn"].compactMap { UTType(filenameExtension: $0) } + [
            .json, .xml, .data,
        ]
    }
}

/// A street the driver named aloud, to be looked for.
struct SpokenStreet: Identifiable {
    let name: String
    var id: String { name }
}

/// The command that is listened for, and the screens that only a command opens over the map.
private struct CommandSheets: ViewModifier {
    let model: DriveModel
    @Binding var avoided: Bool
    @Binding var street: SpokenStreet?
    /// Called when one of those screens is gone.
    let over: () -> Void
    let carryOut: (VoiceCommand) -> Void
    @State private var addsStreet = false
    /// The screen that listens has come up, and tells when it is gone.
    @State private var listens = false

    func body(content: Content) -> some View {
        @Bindable var commands = model.commands
        content
            // Only when it is gone: a screen does not open over one that closes.
            .sheet(isPresented: $commands.shown, onDismiss: done) {
                CommandSheet(commands: commands).onAppear { listens = true }
            }
            // Understood before the screen came up: nothing closes then, and nobody would carry it out.
            .onChange(of: commands.due) { _, due in
                if due != nil, !listens { done() }
            }
            .sheet(item: $street, onDismiss: over) { StreetSheet(model: model, named: $0.name) }
            .sheet(isPresented: $avoided, onDismiss: over) {
                NavigationStack {
                    AvoidedPage(model: model) {
                        addsStreet = true
                    } mark: {
                        model.mark($0)
                        if model.marker != nil { avoided = false }
                    }
                    .toolbar { Button(L("close")) { avoided = false } }
                }
                .sheet(isPresented: $addsStreet) { StreetSheet(model: model) }
                .problems(model, covered: addsStreet)
            }
    }

    private func done() {
        listens = false
        // Also when it was swiped away.
        model.commands.close()
        if let command = model.commands.taken() { carryOut(command) } else { over() }
    }
}

/// Who made the map. Its licence asks for it on every screen that shows it.
struct MapCredit: View {
    var body: some View {
        Text(L("map_credit"))
            .font(.caption2)
            .foregroundStyle(Palette.navy)
            .padding(.horizontal, 5)
            .padding(.vertical, 2)
            .background(.white.opacity(0.75), in: .rect(cornerRadius: 4))
    }
}

/// What can be done with a place pressed on the map.
private struct PressedPlace: ViewModifier {
    @Bindable var model: DriveModel

    func body(content: Content) -> some View {
        content.confirmationDialog(
            L("refused_list_ask_title"), isPresented: .present($model.pressed), titleVisibility: .visible,
            presenting: model.pressed
        ) { spot in
            let place = FoundPlace(
                name: spot.text, detail: "", point: spot, awayM: nil, isStreet: false, approximate: false)
            Button(L("place_drive")) { Task { await model.routes(to: place) } }
            if model.plan?.takesStops == true {
                Button(L("stop_add_here")) { Task { await model.addStop(place) } }
            }
            Button(L("save")) { save(place, nil) }
            Button(L("place_set_home")) { save(place, .home) }
            Button(L("place_set_work")) { save(place, .work) }
            OtherMapButtons(point: spot)
            Button(L("refused_list_never_here"), role: .destructive) { Task { await model.avoid(spot: spot) } }
            Button(L("refused_list_stretch_here"), role: .destructive) { model.mark(.stretch, at: spot) }
            Button(L("refused_list_area_here"), role: .destructive) { model.mark(.circle, at: spot) }
            Button(L("cancel"), role: .cancel) {}
        } message: {
            Text($0.text)
        }
    }

    private func save(_ place: FoundPlace, _ mark: PlaceMark?) {
        if model.save(place, as: mark) { model.notice = "\(mark?.text ?? L("saved_places")): \(place.name)" }
    }
}

/// What was done, or has to be known. It goes by itself, or at a touch.
private struct NoticePill: View {
    let text: String
    let lasts: Int
    let close: () -> Void

    var body: some View {
        Button(action: close) {
            Label(text, systemImage: "info.circle.fill")
                .font(.headline)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .frame(minHeight: 44)
                .foregroundStyle(.white)
                .background(Palette.navy, in: .rect(cornerRadius: 22))
                .shadow(color: .black.opacity(0.2), radius: 5, y: 2)
        }
        .buttonStyle(.plain)
        .accessibilityHint(L("close"))
        .task(id: text) {
            AccessibilityNotification.Announcement(text).post()
            do { try await Task.sleep(for: .seconds(lasts)) } catch { return }
            close()
        }
    }
}
