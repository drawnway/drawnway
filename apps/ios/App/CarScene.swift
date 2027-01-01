import CarPlay
import DrawnwayKit
import MapKit
import SwiftUI

/// The app on the screen of a car. The car opens it, with or without the phone in use.
final class CarScene: UIResponder, CPTemplateApplicationSceneDelegate {
    private var screen: CarScreen?

    func templateApplicationScene(
        _ scene: CPTemplateApplicationScene, didConnect controller: CPInterfaceController, to window: CPWindow
    ) {
        screen = CarScreen(model: DrawnwayApp.model, controller: controller, window: window)
    }

    func templateApplicationScene(
        _ scene: CPTemplateApplicationScene, didDisconnect controller: CPInterfaceController, from window: CPWindow
    ) {
        // The trip goes on, on the phone.
        screen?.leave()
        screen = nil
    }
}

/// Puts what the model tells in the templates of the car.
@MainActor
final class CarScreen: NSObject {
    private let model: DriveModel
    private let controller: CPInterfaceController
    private let map = CPMapTemplate()
    private var shown: CarFace?
    /// What keeps showing until the face changes, and not a problem told over it.
    private var notice: CPAlertTemplate?
    private var list: CPListTemplate?
    private var listed: [CarRoute] = []
    /// The first route on the list now. The car takes only so many at a time.
    private var listFrom = 0
    private var barShown = ""
    private var offered: CarOffer?
    /// The way chosen on the car's own list.
    private var picked: Int?
    private var trip: CPTrip?
    private var session: CPNavigationSession?
    private var watching = true

    init(model: DriveModel, controller: CPInterfaceController, window: CPWindow) {
        self.model = model
        self.controller = controller
        super.init()
        window.rootViewController = UIHostingController(
            rootView: CarMap(model: model) { MapView(scene: $0, following: $1) })
        map.mapDelegate = self
        map.automaticallyHidesNavigationBar = false
        controller.setRootTemplate(map, animated: false, completion: nil)
        watch()
        Task { await model.start() }
    }

    func leave() {
        watching = false
        session?.finishTrip()
        session = nil
    }

    /// Shows the model as it is, and again each time something of it changes.
    private func watch() {
        guard watching else { return }
        withObservationTracking {
            show(model.carFace, unfinished: model.carUnfinished)
            fillList(model.carRoutes)
            _ = model.hasCarNotice
        } onChange: { [weak self] in
            Task { @MainActor in self?.watch() }
        }
        if let notice = model.carNotice() { tell(notice) }
    }

    private func show(_ face: CarFace, unfinished: Bool) {
        if face == .home { homeBar(unfinished: unfinished) }
        guard face != shown else { return }
        let before = shown
        shown = face
        switch before {
        case .setup, .arrived: endNotice()
        case .driving: if !face.isDriving { endSession() }
        case .offer:
            if !face.isOffer {
                map.hideTripPreviews()
                // A drive that is not of this offer has another name.
                if !face.isDriving { trip = nil }
                offered = nil
                picked = nil
            }
        case .home, .busy, nil: break
        }

        switch face {
        case .setup(let title, let text):
            bar("setup", [], [])
            notice = alert(["\(title). \(text)", title]) { [weak self] in
                self?.controller.dismissTemplate(animated: true) { _, _ in }
            }
        case .home: break
        case .busy: bar("busy", [], [])
        case .offer(let offer):
            bar("offer", [button(CarWords.close) { [weak self] in self?.tellAfter { await $0.carClose() } }], [])
            show(offer)
        case .driving(let now):
            // The phone may have started it while the routes were open here.
            if before?.isDriving != true, list != nil { closeList() }
            bar(
                "driving \(now.muted) \(now.offersWayBack)",
                [button(CarWords.stop) { [weak self] in self?.tellAfter { await $0.carStop() } }],
                [
                    voiceButton(muted: now.muted),
                    now.offersWayBack ? button(CarWords.wayBack) { [weak self] in self?.askWayBack() } : nil,
                ].compactMap(\.self))
            show(now)
        case .arrived(let title, let text):
            bar("arrived", [], [])
            notice = alert(["\(title) · \(text)", title]) { [weak self] in
                self?.tellAfter { await $0.carClose() }
            }
        }
    }

    // MARK: Before the trip

    private func homeBar(unfinished: Bool) {
        bar(
            "home \(unfinished)",
            [button(CarWords.routes) { [weak self] in self?.showRoutes() }],
            unfinished ? [button(CarWords.goOn) { [weak self] in self?.tellAfter { await $0.carGoOn() } }] : [])
    }

    private func showRoutes() {
        let list = CPListTemplate(title: CarWords.routes, sections: [])
        list.emptyViewTitleVariants = [CarWords.noRoutes]
        self.list = list
        listed = []
        listFrom = 0
        fillList(model.carRoutes)
        controller.pushTemplate(list, animated: true) { _, _ in }
    }

    /// The routes may still be read from the phone when the list opens.
    private func fillList(_ routes: [CarRoute]) {
        guard let list, routes != listed else { return }
        listed = routes
        fillList(list, routes)
    }

    private func fillList(_ list: CPListTemplate, _ routes: [CarRoute]) {
        let most = max(Int(CPListTemplate.maximumItemCount), 2)
        // The last place leads to the next ones, and from the last ones back to the first.
        let size = routes.count > most ? most - 1 : most
        if routes.count <= most || listFrom >= routes.count { listFrom = 0 }
        var items = routes.dropFirst(listFrom).prefix(size).map { route in
            let item = CPListItem(text: route.name, detailText: route.facts)
            item.handler = { [weak self] _, done in
                done()
                self?.closeList()
                self?.tellAfter { await $0.carOpen(route.id) }
            }
            return item
        }
        if routes.count > most {
            let next = listFrom + size < routes.count ? listFrom + size : 0
            let item = CPListItem(
                text: "\(next + 1) – \(min(next + size, routes.count)) / \(routes.count)", detailText: nil,
                image: UIImage(systemName: next > 0 ? "chevron.down" : "chevron.up"))
            item.handler = { [weak self, weak list] _, done in
                done()
                guard let self, let list else { return }
                listFrom = next
                fillList(list, listed)
            }
            items.append(item)
        }
        list.updateSections([CPListSection(items: items)])
    }

    private func closeList() {
        list = nil
        controller.popToRootTemplate(animated: true) { _, _ in }
    }

    private func show(_ offer: CarOffer) {
        // Choosing another way here must not put the list back at its first one.
        let same = offered?.isSame(as: offer) == true
        guard !same || offer.chosen != picked else { return }
        offered = offer
        picked = offer.chosen
        // The car marks the first one as chosen.
        let ordered = offer.options.filter { $0.id == offer.chosen } + offer.options.filter { $0.id != offer.chosen }
        let choices = ordered.map { option in
            let choice = CPRouteChoice(
                summaryVariants: [option.summary], additionalInformationVariants: [option.facts],
                selectionSummaryVariants: [option.facts])
            choice.userInfo = option.id
            return choice
        }
        let trip = trip(to: offer.name, choices: choices)
        self.trip = trip
        let words = CPTripPreviewTextConfiguration(
            startButtonTitle: CarWords.start, additionalRoutesButtonTitle: CarWords.otherRoutes,
            overviewButtonTitle: nil)
        map.showTripPreviews([trip], selectedTrip: trip, textConfiguration: words)
    }

    private func trip(to name: String, choices: [CPRouteChoice]) -> CPTrip {
        let end = MKMapItem(placemark: MKPlacemark(coordinate: CLLocationCoordinate2D()))
        end.name = name
        return CPTrip(origin: .forCurrentLocation(), destination: end, routeChoices: choices)
    }

    // MARK: The trip

    private func show(_ now: CarTrip) {
        // Started on the phone there was no offer here.
        let trip = trip ?? trip(to: now.name, choices: [])
        self.trip = trip
        let session = session ?? map.startNavigationSession(for: trip)
        self.session = session

        let maneuver: CPManeuver
        if let current = session.upcomingManeuvers.first, current.userInfo as? String == now.step.key {
            maneuver = current
        } else {
            maneuver = CPManeuver()
            maneuver.instructionVariants = [now.step.text]
            maneuver.symbolImage = sign(now.step.symbol)
            maneuver.initialTravelEstimates = now.step.away.map(estimates)
            maneuver.userInfo = now.step.key
            session.upcomingManeuvers = [maneuver]
        }
        if let away = now.step.away {
            session.updateEstimates(estimates(away), for: maneuver)
        }
        map.updateEstimates(
            CPTravelEstimates(
                distanceRemaining: now.left?.measurement ?? Self.unknownLength, timeRemaining: now.secondsLeft ?? -1),
            for: trip)
    }

    private func estimates(_ away: CarLength) -> CPTravelEstimates {
        CPTravelEstimates(distanceRemaining: away.measurement, timeRemaining: -1)
    }

    /// Drawn at the scale of the car's screen. At the phone's it comes out larger, and the car
    /// leaves out the words to make room for it.
    private func sign(_ name: String) -> UIImage? {
        let bold = UIImage.SymbolConfiguration(pointSize: 34, weight: .bold)
        guard let symbol = UIImage(systemName: name, withConfiguration: bold) else { return nil }
        let side = Self.signSide
        let format = UIGraphicsImageRendererFormat()
        format.scale = max(controller.carTraitCollection.displayScale, 1)
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            let fits = min(1, side / max(symbol.size.width, symbol.size.height))
            let size = CGSize(width: symbol.size.width * fits, height: symbol.size.height * fits)
            let corner = CGPoint(x: (side - size.width) / 2, y: (side - size.height) / 2)
            symbol.withTintColor(.white, renderingMode: .alwaysOriginal).draw(in: CGRect(origin: corner, size: size))
        }
    }

    /// Apple gives a sign beside its words 50 points.
    private static let signSide = 44.0
    /// The car shows dashes for it.
    private static let unknownLength = Measurement(value: -1, unit: UnitLength.meters)

    private func endSession() {
        session?.finishTrip()
        session = nil
        trip = nil
    }

    // MARK: Pieces

    /// Set only when `what` they are for changes: a new button under a finger takes its tap away.
    private func bar(_ what: String, _ leading: [CPBarButton], _ trailing: [CPBarButton]) {
        guard what != barShown else { return }
        barShown = what
        map.leadingNavigationBarButtons = leading
        map.trailingNavigationBarButtons = trailing
    }

    private func button(_ title: String, _ action: @escaping @MainActor () -> Void) -> CPBarButton {
        CPBarButton(title: title) { _ in action() }
    }

    private func voiceButton(muted: Bool) -> CPBarButton? {
        UIImage(systemName: muted ? "speaker.slash.fill" : "speaker.wave.2.fill").map { image in
            CPBarButton(image: image) { [weak self] _ in self?.model.carMute() }
        }
    }

    private func askWayBack() { tellAfter { await $0.carWayBack() } }

    /// Does something asked for here, and says here what went wrong.
    private func tellAfter(_ work: @escaping @MainActor (DriveModel) async -> Void) {
        Task {
            await work(model)
            // Without the car it is for the phone to tell.
            guard watching, let problem = model.carProblem() else { return }
            tell(problem)
        }
    }

    private func tell(_ problem: String) {
        alert([problem]) { [weak self] in self?.controller.dismissTemplate(animated: true) { _, _ in } }
    }

    /// The car takes one at a time: a second one waits until the first is gone.
    @discardableResult
    private func alert(_ titles: [String], close: @escaping @MainActor () -> Void) -> CPAlertTemplate {
        let action = CPAlertAction(title: CarWords.close, style: .default) { _ in close() }
        let alert = CPAlertTemplate(titleVariants: titles, actions: [action])
        if controller.presentedTemplate == nil {
            controller.presentTemplate(alert, animated: true) { _, _ in }
        } else {
            controller.dismissTemplate(animated: false) { [weak self] _, _ in
                self?.controller.presentTemplate(alert, animated: true) { _, _ in }
            }
        }
        return alert
    }

    private func endNotice() {
        if let notice, controller.presentedTemplate === notice {
            controller.dismissTemplate(animated: true) { _, _ in }
        }
        notice = nil
    }
}

extension CarScreen: CPMapTemplateDelegate {
    func mapTemplate(_ map: CPMapTemplate, selectedPreviewFor trip: CPTrip, using choice: CPRouteChoice) {
        guard let id = choice.userInfo as? Int else { return }
        picked = id
        Task { await model.carChoose(id) }
    }

    func mapTemplate(_ map: CPMapTemplate, startedTrip trip: CPTrip, using choice: CPRouteChoice) {
        guard let offered else { return }
        let id = choice.userInfo as? Int ?? picked ?? offered.chosen
        // The question of the phone waits there, and nothing would happen here.
        if !model.carMayLocate { tell(CarWords.noLocation) }
        tellAfter { await $0.carStart(id, of: offered) }
    }

    /// The car's own guidance began: two voices at once help nobody.
    func mapTemplateDidCancelNavigation(_ map: CPMapTemplate) { tellAfter { await $0.carStop() } }
}

extension CarFace {
    fileprivate var isDriving: Bool { if case .driving = self { true } else { false } }
    fileprivate var isOffer: Bool { if case .offer = self { true } else { false } }
}

extension CarStep {
    /// The same step while only its distance changes.
    fileprivate var key: String { symbol + text }
}
