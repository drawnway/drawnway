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
    private var offered: CarOffer?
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
            show(model.carFace)
        } onChange: { [weak self] in
            Task { @MainActor in self?.watch() }
        }
    }

    private func show(_ face: CarFace) {
        guard face != shown else { return }
        let before = shown
        shown = face
        switch before {
        case .setup, .arrived: controller.dismissTemplate(animated: true, completion: nil)
        case .driving: if !face.isDriving { endSession() }
        case .offer:
            if !face.isOffer {
                map.hideTripPreviews()
                offered = nil
            }
        case .home, .busy, nil: break
        }

        switch face {
        case .setup(let title, let text): alert([title, text], actions: [])
        case .home:
            bar([button(CarWords.routes) { [weak self] in self?.showRoutes() }], [])
        case .busy: bar([], [])
        case .offer(let offer):
            bar([button(CarWords.close) { [weak self] in self?.model.carClose() }], [])
            show(offer)
        case .driving(let now):
            bar(
                [button(CarWords.stop) { [weak self] in self?.model.carStop() }],
                [
                    voiceButton(muted: now.muted),
                    now.offersWayBack ? button(CarWords.wayBack) { [weak self] in self?.model.carWayBack() } : nil,
                ].compactMap(\.self))
            show(now)
        case .arrived(let title, let text):
            bar([], [])
            alert(
                ["\(title) · \(text)", title],
                actions: [
                    CPAlertAction(title: CarWords.close, style: .default) { [weak self] _ in self?.model.carClose() }
                ])
        }
    }

    // MARK: Before the trip

    private func showRoutes() {
        let items = model.carRoutes.prefix(Int(CPListTemplate.maximumItemCount)).map { route in
            let item = CPListItem(text: route.name, detailText: route.facts)
            item.handler = { [weak self] _, done in
                done()
                self?.open(route)
            }
            return item
        }
        let list = CPListTemplate(title: CarWords.routes, sections: [CPListSection(items: Array(items))])
        list.emptyViewTitleVariants = [CarWords.noRoutes]
        controller.pushTemplate(list, animated: true, completion: nil)
    }

    private func open(_ route: CarRoute) {
        controller.popToRootTemplate(animated: true, completion: nil)
        Task {
            await model.carOpen(route.id)
            tellProblem()
        }
    }

    private func show(_ offer: CarOffer) {
        // Choosing another way here must not put the list back at its first one.
        guard offer.name != offered?.name || offer.options != offered?.options else { return }
        offered = offer
        let choices = offer.options.map { option in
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
            CPTravelEstimates(distanceRemaining: now.left.measurement, timeRemaining: now.secondsLeft ?? -1), for: trip)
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

    private func endSession() {
        session?.finishTrip()
        session = nil
        trip = nil
    }

    // MARK: Pieces

    private func bar(_ leading: [CPBarButton], _ trailing: [CPBarButton]) {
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

    private func alert(_ titles: [String], actions: [CPAlertAction]) {
        controller.presentTemplate(
            CPAlertTemplate(titleVariants: titles, actions: actions), animated: true, completion: nil)
    }

    private func tellProblem() {
        guard let problem = model.carProblem() else { return }
        alert(
            [problem],
            actions: [
                CPAlertAction(title: CarWords.close, style: .default) { [weak self] _ in
                    self?.controller.dismissTemplate(animated: true, completion: nil)
                }
            ])
    }
}

extension CarScreen: CPMapTemplateDelegate {
    func mapTemplate(_ map: CPMapTemplate, selectedPreviewFor trip: CPTrip, using choice: CPRouteChoice) {
        guard let id = choice.userInfo as? Int else { return }
        Task { await model.carChoose(id) }
    }

    func mapTemplate(_ map: CPMapTemplate, startedTrip trip: CPTrip, using choice: CPRouteChoice) {
        Task {
            await model.carStart()
            tellProblem()
        }
    }

    /// The car's own guidance began: two voices at once help nobody.
    func mapTemplateDidCancelNavigation(_ map: CPMapTemplate) { model.carStop() }
}

extension CarFace {
    fileprivate var isDriving: Bool { if case .driving = self { true } else { false } }
    fileprivate var isOffer: Bool { if case .offer = self { true } else { false } }
}

extension CarStep {
    /// The same step while only its distance changes.
    fileprivate var key: String { symbol + text }
}
