import DrawnwayCore
import DrawnwayKit
import MapLibre
import SwiftUI

/// The map on the screen. What it shows is a `MapScene`, and it decides nothing else.
struct MapView: UIViewRepresentable {
    let scene: MapScene
    @Binding var following: Bool
    /// Takes the place a finger was held on.
    var pressed: @MainActor (DrawnwayCore.Point) -> Void = { _ in }
    /// Takes a place touched shortly.
    var touched: @MainActor (DrawnwayCore.Point) -> Void = { _ in }
    /// Takes what a finger did to the line being drawn.
    var drew: @MainActor (DrawTouch) -> Void = { _ in }
    /// Told what part of the map is on the screen when it stands still.
    var shown: @MainActor (MapArea) -> Void = { _ in }
    /// Told the middle of what the cards leave of the map, while something is marked on it.
    var aimed: @MainActor (DrawnwayCore.Point) -> Void = { _ in }

    func makeUIView(context: Context) -> MapBox { MapBox(night: scene.night) }

    func updateUIView(_ box: MapBox, context: Context) {
        box.letGo = { following = false }
        box.pressed = pressed
        box.touched = touched
        box.drew = drew
        box.shown = shown
        box.aimed = aimed
        box.show(scene, following: following)
    }
}

/// The map with the vehicle over it. While it follows, the vehicle stands still on the screen and
/// the map moves beneath it. When a finger moved the map, the vehicle is drawn on the map.
final class MapBox: UIView {
    private enum Name {
        static let route = "dw-route"
        static let casing = "dw-route-casing"
        static let line = "dw-route-line"
        static let places = "dw-places"
        static let others = "dw-others"
        static let back = "dw-back"
        static let backCasing = "dw-back-casing"
        static let problems = "dw-problems"
        static let marks = "dw-marks"
        static let areas = "dw-areas"
        static let dots = "dw-dots"
        static let flooded = "dw-flooded"
        static let floodedRoads = "dw-flooded-roads"
        static let floodSigns = "dw-flood-signs"
        static let ownMarks = "dw-own-marks"
        static let locked = "dw-locked"
        static let stops = "dw-stops"
        static let pinned = "dw-pinned"
        static let vehicle = "dw-vehicle"
    }

    private static let vehicleSize = 56.0
    private static let slowest = 30.0
    private static let fastest = 100.0

    private let map: MLNMapView
    private let vehicle = UIImageView(image: MapBox.arrow)
    private var scene = MapScene()
    private var following = true
    private var night: Bool
    private var framed: UInt64?
    /// What was free of the system's own bars. In a car the cards of a trip change it.
    private var framedIn = CGRect.zero
    private var lastFix: Date?
    /// What the finger on the map has hold of, while a route is drawn.
    private var hold: Hold?
    /// Where the finger that draws came down.
    private var grip = CGPoint.zero
    private var showsHere = false
    private var wantsHere = false
    var letGo: () -> Void = {}
    var pressed: @MainActor (DrawnwayCore.Point) -> Void = { _ in }
    var touched: @MainActor (DrawnwayCore.Point) -> Void = { _ in }
    var drew: @MainActor (DrawTouch) -> Void = { _ in }
    var shown: @MainActor (MapArea) -> Void = { _ in }
    var aimed: @MainActor (DrawnwayCore.Point) -> Void = { _ in }

    init(night: Bool) {
        self.night = night
        map = MLNMapView(frame: .zero, styleURL: SharedFiles.style(night: night))
        super.init(frame: .zero)
        map.delegate = self
        map.compassView.isHidden = true
        map.logoView.isHidden = true
        // The credit is the text beside the map, always readable.
        map.attributionButton.isHidden = true
        map.maximumZoomLevel = 19
        map.zoomLevel = 2
        map.addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(held)))
        let tap = UITapGestureRecognizer(target: self, action: #selector(tapped))
        // Two taps go nearer, and mark nothing.
        for other in map.gestureRecognizers ?? [] {
            if let twice = other as? UITapGestureRecognizer, twice.numberOfTapsRequired > 1 {
                tap.require(toFail: twice)
            }
        }
        map.addGestureRecognizer(tap)
        let drag = UIPanGestureRecognizer(target: self, action: #selector(dragged))
        // With two fingers the map moves, also while one of them would draw.
        drag.maximumNumberOfTouches = 1
        drag.delegate = self
        map.addGestureRecognizer(drag)
        addSubview(map)
        vehicle.isHidden = true
        addSubview(vehicle)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { nil }

    @objc private func held(_ press: UILongPressGestureRecognizer) {
        if scene.drawn != nil {
            if press.state == .began { grip = press.location(in: map) }
            draw(with: press)
        } else if press.state == .began {
            pressed(place(under: press))
        }
    }

    // MARK: Drawing

    /// A finger that holds a point moves it, one that rests on the line pulls it, and the pen draws.
    private enum Hold {
        case point(Int)
        case leg(Int)
        case pen([DrawnwayCore.Point])
    }

    /// Half of the smallest target a finger can be asked to hit.
    private static let reach = 24.0
    /// A pen that hardly moved since its last point draws none.
    private static let penStep = 4.0
    /// A finger that rests on a point trembles this much without moving it.
    private static let leastMove = 6.0

    @objc private func dragged(_ drag: UIPanGestureRecognizer) {
        draw(with: drag)
    }

    private func draw(with finger: UIGestureRecognizer) {
        guard let drawn = scene.drawn else {
            hold = nil
            return
        }
        let now = finger.location(in: map)
        switch finger.state {
        case .began:
            hold = taken(at: grip, of: drawn, resting: finger is UILongPressGestureRecognizer)
            if finger is UILongPressGestureRecognizer, hold != nil {
                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            }
            preview(drawn, at: now)
        case .changed: preview(drawn, at: now)
        case .ended:
            let at = place(at: now)
            switch hold {
            case .point(let index):
                let moved = hypot(now.x - grip.x, now.y - grip.y) >= Self.leastMove
                drew(moved ? .move(index, to: at) : .select(index))
            case .leg(let index): drew(.insert(index, at: at))
            case .pen(let line): if line.count > 1 { drew(.drawn(line)) }
            case nil: break
            }
            hold = nil
            restoreDrawn()
        default:
            hold = nil
            restoreDrawn()
        }
    }

    /// What changes nothing leaves the line as it was.
    private func restoreDrawn() {
        drawRoute()
        drawMarked()
    }

    private func taken(at start: CGPoint, of drawn: DrawnScene, resting: Bool) -> Hold? {
        if drawn.byHand { return .pen([place(at: start)]) }
        if let index = point(near: start, of: drawn) { return .point(index) }
        guard resting else { return nil }
        let within = map.metersPerPoint(atLatitude: place(at: start).lat) * Self.reach
        return drawn.leg(near: place(at: start), withinM: within).map { .leg($0) }
    }

    private func point(near finger: CGPoint, of drawn: DrawnScene) -> Int? {
        drawn.points.enumerated()
            .map { index, point -> (index: Int, away: CGFloat) in
                let at = map.convert(point.coordinate, toPointTo: map)
                return (index: index, away: hypot(at.x - finger.x, at.y - finger.y))
            }
            .filter { $0.away <= Self.reach }
            .min { $0.away < $1.away }?
            .index
    }

    /// The line follows the finger, and the drawing changes when the finger lets go.
    private func preview(_ drawn: DrawnScene, at finger: CGPoint) {
        let at = place(at: finger)
        switch hold {
        case .point(let index):
            // Another finger may have taken the point away.
            guard drawn.points.indices.contains(index), drawn.isFree(index) else { return }
            var points = drawn.points
            points[index] = at
            source(Name.places)?.shape = Self.features(points)
            source(Name.dots)?.shape = Self.features([at])
        case .leg(let index):
            guard drawn.legs.indices.contains(index) else { return }
            var points = drawn.points
            points.insert(at, at: index + 1)
            source(Name.places)?.shape = Self.features(points)
            source(Name.dots)?.shape = Self.features([at])
        case .pen(let line):
            guard line.count < DrawnScene.mostByHand, let last = line.last else { return }
            let before = map.convert(last.coordinate, toPointTo: map)
            guard hypot(before.x - finger.x, before.y - finger.y) >= Self.penStep else { return }
            hold = .pen(line + [at])
            source(Name.route)?.shape = Self.line(drawn.line + line + [at])
        case nil: break
        }
    }

    @objc private func tapped(_ tap: UITapGestureRecognizer) {
        guard tap.state == .ended else { return }
        if let drawn = scene.drawn {
            if let index = point(near: tap.location(in: map), of: drawn) {
                drew(.select(index))
            } else if !drawn.byHand {
                touched(place(under: tap))
            }
        } else if scene.marking {
            touched(place(under: tap))
        }
    }

    private func aim() {
        guard scene.marking || scene.drawn != nil, bounds.height > 0 else { return }
        let free = bounds.inset(
            by: UIEdgeInsets(
                top: safeAreaInsets.top, left: leading, bottom: scene.coveredBottom + safeAreaInsets.bottom, right: 0))
        aimed(place(at: CGPoint(x: free.midX, y: free.midY)))
    }

    private func place(under finger: UIGestureRecognizer) -> DrawnwayCore.Point { place(at: finger.location(in: map)) }

    private func place(at point: CGPoint) -> DrawnwayCore.Point {
        let place = map.convert(point, toCoordinateFrom: map)
        return DrawnwayCore.Point(lat: place.latitude, lng: place.longitude)
    }

    override func safeAreaInsetsDidChange() {
        super.safeAreaInsetsDidChange()
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        map.frame = bounds
        frameRoute()
        follow(glide: false)
    }

    func show(_ scene: MapScene, following: Bool) {
        // The place looked at is elsewhere.
        let following = following && scene.pinned.isEmpty
        let old = self.scene
        let was = self.following
        self.scene = scene
        self.following = following
        if scene.night != night {
            night = scene.night
            map.styleURL = SharedFiles.style(night: night)
        }
        if old.others != scene.others { drawOthers() }
        if old.problems != scene.problems { drawProblems() }
        aim()
        if old.areas != scene.areas || old.dots != scene.dots { drawMarked() }
        if old.wayBack != scene.wayBack { drawWayBack() }
        if old.floodAreas != scene.floodAreas || old.floodRoads != scene.floodRoads
            || old.floodSigns != scene.floodSigns
        {
            drawFloods()
        }
        if old.ownMarks != scene.ownMarks { drawOwnMarks() }
        if old.pinned != scene.pinned {
            drawPinned()
            if scene.pinned.isEmpty { framed = nil }
        }
        if old.pinned != scene.pinned || (scene.drive == nil && old.coveredBottom != scene.coveredBottom) {
            lookAtPinned()
        }
        if old.route != scene.route || old.marks != scene.marks || old.drawn != scene.drawn { drawRoute() }
        // Once more when the cards have their size, and not under the finger that draws.
        if let drawn = scene.drawn,
            old.drawn?.id != drawn.id || (drawn.untouched && old.coveredBottom != scene.coveredBottom)
        {
            fit(drawn.line)
        }
        if old.drive != scene.drive { drawDriven() }
        if scene.showsHere, !showsHere {
            showsHere = true
            map.showsUserLocation = true
        }
        // A first position that comes late does not move the map under the finger that draws.
        if scene.drawn?.untouched == false { wantsHere = false }
        if old.hereAsked != scene.hereAsked {
            wantsHere = true
            center(on: map.userLocation)
        }
        if scene.drive == nil {
            vehicle.isHidden = true
            drawVehicle()
            if old.drive != nil || old.route?.load != scene.route?.load || old.coveredBottom != scene.coveredBottom {
                framed = nil
            }
            frameRoute()
        } else if old != scene || was != following {
            // Back from a look around, or from the first position, the map is there at once.
            follow(glide: was && following && old.drive != nil)
        }
    }

    // MARK: Camera

    private var leading: Double { scene.coveredLeading > 0 ? scene.coveredLeading + safeAreaInsets.left + 12 : 0 }

    /// The whole route between what covers the map.
    private func frameRoute() {
        // The map stays where it is under the finger that marks on it.
        guard scene.drive == nil, !scene.marking, scene.pinned.isEmpty, let route = scene.route,
            route.geometry.count > 1, bounds.height > 0
        else { return }
        let free = bounds.inset(by: safeAreaInsets)
        guard framed != route.load || framedIn != free else { return }
        framed = route.load
        framedIn = free
        fit(route.geometry + scene.others.flatMap(\.self))
    }

    private func fit(_ line: [DrawnwayCore.Point]) {
        guard line.count > 1, bounds.height > 0 else { return }
        var points = line.map(\.coordinate)
        let edges = UIEdgeInsets(
            top: safeAreaInsets.top + 32, left: leading + 32, bottom: scene.coveredBottom + safeAreaInsets.bottom + 72,
            right: 32)
        // The last trip may have left it tilted.
        let flat = map.camera
        flat.pitch = 0
        map.camera = flat
        map.setVisibleCoordinates(
            &points, count: UInt(points.count), edgePadding: edges, direction: 0, duration: 0,
            animationTimingFunction: nil, completionHandler: nil)
    }

    /// The place picked from a list between what covers the map, and where the driver walks to from it.
    private func lookAtPinned() {
        guard let first = scene.pinned.first, bounds.height > 0 else { return }
        let edges = UIEdgeInsets(
            top: safeAreaInsets.top + scene.coveredTop + 48, left: leading + 48,
            bottom: scene.coveredBottom + safeAreaInsets.bottom + 88, right: 48)
        // Seen from above, and never nearer than the streets around it.
        let half = 0.0012
        var corners =
            (scene.pinned + [
                Point(lat: first.lat - half, lng: first.lng - half),
                Point(lat: first.lat + half, lng: first.lng + half),
            ]).map(\.coordinate)
        let flat = map.camera
        flat.pitch = 0
        map.camera = flat
        map.setVisibleCoordinates(
            &corners, count: UInt(corners.count), edgePadding: edges, direction: 0, duration: 0,
            animationTimingFunction: nil, completionHandler: nil)
    }

    private func follow(glide: Bool) {
        guard let drive = scene.drive else { return }
        vehicle.isHidden = !following
        drawVehicle()
        guard following, bounds.height > 0 else { return }

        let covered = scene.coveredTop + scene.coveredBottom + safeAreaInsets.top + safeAreaInsets.bottom
        // However large the cards are, the vehicle stays in sight.
        let free = max(bounds.height - covered, Self.vehicleSize)
        // Most of the free map is for what comes ahead.
        let y = safeAreaInsets.top + scene.coveredTop + free * (scene.northUp ? 0.5 : 0.72)
        let down = 2 * y - bounds.height
        let edges = UIEdgeInsets(top: max(0, down), left: leading, bottom: max(0, -down), right: 0)
        let bearing = drive.ahead?.bearingDeg ?? drive.bearingDeg
        vehicle.bounds.size = CGSize(width: Self.vehicleSize, height: Self.vehicleSize)
        vehicle.center = CGPoint(x: (bounds.width + leading) / 2, y: y)
        vehicle.transform = CGAffineTransform(rotationAngle: scene.northUp ? bearing * .pi / 180 : 0)

        let pace = min(max((drive.speedKph - Self.slowest) / (Self.fastest - Self.slowest), 0), 1)
        let zoom = 17.5 - 2 * pace
        let pitch = scene.northUp ? 0 : 50 + 10 * pace
        let target = (drive.ahead?.position ?? drive.position).coordinate
        let camera = MLNMapCamera(
            lookingAtCenter: target,
            altitude: MLNAltitudeForZoomLevel(zoom, pitch, target.latitude, bounds.size),
            pitch: pitch, heading: scene.northUp ? 0 : bearing)
        // As long as the last reading took to come, so the map arrives when the next one does.
        let since = lastFix.map { Date().timeIntervalSince($0) } ?? 1
        lastFix = Date()
        map.setCamera(
            camera, withDuration: glide ? min(max(since, 0.3), 2) : 0,
            animationTimingFunction: CAMediaTimingFunction(name: .linear), edgePadding: edges, completionHandler: nil)
    }

    private func center(on user: MLNUserLocation?) {
        guard scene.drive == nil, let here = user?.location else { return }
        wantsHere = false
        map.setCenter(here.coordinate, zoomLevel: 15, animated: true)
    }

    // MARK: What is drawn on the map

    private func addLayers(to style: MLNStyle) {
        let names = style.layers.first { $0 is MLNSymbolStyleLayer }
        func add(_ layer: MLNStyleLayer, underNames: Bool) {
            if underNames, let names { style.insertLayer(layer, below: names) } else { style.addLayer(layer) }
        }

        let areas = MLNShapeSource(identifier: Name.areas, shape: nil)
        style.addSource(areas)
        let fill = MLNFillStyleLayer(identifier: Name.areas, source: areas)
        fill.fillColor = NSExpression(forConstantValue: UIColor(Palette.red))
        fill.fillOpacity = NSExpression(forConstantValue: 0.25)
        fill.fillOutlineColor = NSExpression(forConstantValue: UIColor(Palette.red))
        add(fill, underNames: true)

        let blue = NSExpression(forConstantValue: UIColor(Palette.flood))
        let flooded = MLNShapeSource(identifier: Name.flooded, shape: nil)
        style.addSource(flooded)
        let water = MLNFillStyleLayer(identifier: Name.flooded, source: flooded)
        water.fillColor = blue
        water.fillOpacity = NSExpression(forConstantValue: 0.35)
        water.fillOutlineColor = blue
        add(water, underNames: true)
        let floodedRoads = MLNShapeSource(identifier: Name.floodedRoads, shape: nil)
        style.addSource(floodedRoads)
        let stream = MLNLineStyleLayer(identifier: Name.floodedRoads, source: floodedRoads)
        stream.lineCap = NSExpression(forConstantValue: "round")
        stream.lineColor = blue
        stream.lineOpacity = NSExpression(forConstantValue: 0.6)
        stream.lineWidth = NSExpression(forConstantValue: 14)
        add(stream, underNames: true)

        let others = MLNShapeSource(identifier: Name.others, shape: nil)
        style.addSource(others)
        let beside = MLNLineStyleLayer(identifier: Name.others, source: others)
        beside.lineCap = NSExpression(forConstantValue: "round")
        beside.lineJoin = NSExpression(forConstantValue: "round")
        beside.lineColor = NSExpression(forConstantValue: UIColor(Palette.driven))
        beside.lineWidth = NSExpression(forConstantValue: 5)
        add(beside, underNames: true)

        let route = MLNShapeSource(identifier: Name.route, shape: nil, options: [.lineDistanceMetrics: true])
        style.addSource(route)
        for (name, widths) in [
            (Name.casing, [12: 8, 15: 13, 17: 18, 19: 24]), (Name.line, [12: 5, 15: 9, 17: 13, 19: 18]),
        ] {
            let layer = MLNLineStyleLayer(identifier: name, source: route)
            layer.lineCap = NSExpression(forConstantValue: "round")
            layer.lineJoin = NSExpression(forConstantValue: "round")
            layer.lineWidth = NSExpression(
                format: "mgl_interpolate:withCurveType:parameters:stops:($zoomLevel, 'linear', nil, %@)", widths)
            add(layer, underNames: true)
        }

        // A second line inside the route marks what no change may touch.
        let kept = MLNShapeSource(identifier: Name.locked, shape: nil)
        style.addSource(kept)
        let locked = MLNLineStyleLayer(identifier: Name.locked, source: kept)
        locked.lineColor = NSExpression(forConstantValue: UIColor(Palette.route(night: night).casing))
        locked.lineWidth = NSExpression(forConstantValue: 3)
        add(locked, underNames: true)

        // Dashes over the line: seen without telling red from green.
        let wrong = MLNShapeSource(identifier: Name.problems, shape: nil)
        style.addSource(wrong)
        let dashes = MLNLineStyleLayer(identifier: Name.problems, source: wrong)
        dashes.lineColor = NSExpression(forConstantValue: UIColor(Palette.red))
        dashes.lineWidth = NSExpression(forConstantValue: 8)
        dashes.lineDashPattern = NSExpression(forConstantValue: [1.5, 1])
        add(dashes, underNames: true)

        let back = MLNShapeSource(identifier: Name.back, shape: nil)
        style.addSource(back)
        for (name, color, width) in [
            (Name.backCasing, UIColor.white, 11.0), (Name.back, UIColor(Palette.wayBack), 6.0),
        ] {
            let layer = MLNLineStyleLayer(identifier: name, source: back)
            layer.lineJoin = NSExpression(forConstantValue: "round")
            layer.lineColor = NSExpression(forConstantValue: color)
            layer.lineWidth = NSExpression(forConstantValue: width)
            if name == Name.back { layer.lineDashPattern = NSExpression(forConstantValue: [2, 1]) }
            add(layer, underNames: true)
        }

        let marks = MLNShapeSource(identifier: Name.marks, shape: nil)
        style.addSource(marks)
        for (kind, symbol, color) in Self.markLooks { style.setImage(Self.mark(symbol, color), forName: kind) }
        let signs = MLNSymbolStyleLayer(identifier: Name.marks, source: marks)
        signs.iconImageName = NSExpression(forKeyPath: "kind")
        signs.minimumZoomLevel = 13
        add(signs, underNames: false)

        // Seen from farther away than a camera: there are few of them, and a flood changes the plan.
        for (name, closest) in [(Name.ownMarks, 13), (Name.floodSigns, 9)] as [(String, Float)] {
            let found = MLNShapeSource(identifier: name, shape: nil)
            style.addSource(found)
            let sign = MLNSymbolStyleLayer(identifier: name, source: found)
            sign.iconImageName = NSExpression(forKeyPath: "kind")
            sign.iconAllowsOverlap = NSExpression(forConstantValue: true)
            sign.minimumZoomLevel = closest
            add(sign, underNames: false)
        }

        let places = MLNShapeSource(identifier: Name.places, shape: nil)
        style.addSource(places)
        let dots = MLNCircleStyleLayer(identifier: Name.places, source: places)
        dots.circleRadius = NSExpression(forConstantValue: 6)
        dots.circleColor = NSExpression(forConstantValue: UIColor.white)
        dots.circleStrokeColor = NSExpression(forConstantValue: UIColor(Palette.navy))
        dots.circleStrokeWidth = NSExpression(forConstantValue: 3)
        add(dots, underNames: false)

        let halts = MLNShapeSource(identifier: Name.stops, shape: nil)
        style.addSource(halts)
        let stops = MLNCircleStyleLayer(identifier: Name.stops, source: halts)
        stops.circleRadius = NSExpression(forConstantValue: 9)
        stops.circleColor = NSExpression(forConstantValue: UIColor(Palette.navy))
        stops.circleStrokeColor = NSExpression(forConstantValue: UIColor.white)
        stops.circleStrokeWidth = NSExpression(forConstantValue: 3)
        add(stops, underNames: false)

        let touched = MLNShapeSource(identifier: Name.dots, shape: nil)
        style.addSource(touched)
        let spots = MLNCircleStyleLayer(identifier: Name.dots, source: touched)
        spots.circleRadius = NSExpression(forConstantValue: 7)
        spots.circleColor = NSExpression(forConstantValue: UIColor(Palette.red))
        spots.circleStrokeColor = NSExpression(forConstantValue: UIColor.white)
        spots.circleStrokeWidth = NSExpression(forConstantValue: 3)
        add(spots, underNames: false)

        let picked = MLNShapeSource(identifier: Name.pinned, shape: nil)
        style.addSource(picked)
        let pin = MLNCircleStyleLayer(identifier: Name.pinned, source: picked)
        pin.circleRadius = NSExpression(forConstantValue: 11)
        pin.circleColor = NSExpression(forConstantValue: UIColor(Palette.navy))
        pin.circleStrokeColor = NSExpression(forConstantValue: UIColor.white)
        pin.circleStrokeWidth = NSExpression(forConstantValue: 4)
        add(pin, underNames: false)

        let here = MLNShapeSource(identifier: Name.vehicle, shape: nil)
        style.addSource(here)
        style.setImage(Self.arrow, forName: Name.vehicle)
        let arrow = MLNSymbolStyleLayer(identifier: Name.vehicle, source: here)
        arrow.iconImageName = NSExpression(forConstantValue: Name.vehicle)
        arrow.iconRotation = NSExpression(forKeyPath: "bearing")
        arrow.iconRotationAlignment = NSExpression(forConstantValue: "map")
        // Seen from above on a tilted map too, and never squashed.
        arrow.iconPitchAlignment = NSExpression(forConstantValue: "viewport")
        arrow.iconAllowsOverlap = NSExpression(forConstantValue: true)
        add(arrow, underNames: false)
    }

    private func source(_ name: String) -> MLNShapeSource? {
        map.style?.source(withIdentifier: name) as? MLNShapeSource
    }

    private func drawOthers() {
        source(Name.others)?.shape = MLNShapeCollectionFeature(shapes: scene.others.compactMap(Self.line))
    }

    private func drawProblems() {
        source(Name.problems)?.shape = MLNShapeCollectionFeature(shapes: scene.problems.compactMap(Self.line))
    }

    private func drawMarked() {
        source(Name.areas)?.shape = MLNShapeCollectionFeature(
            shapes: scene.areas.compactMap(Self.area))
        source(Name.dots)?.shape = Self.features(scene.dots)
    }

    private static func area(_ corners: [DrawnwayCore.Point]) -> MLNPolygonFeature? {
        guard corners.count > 2 else { return nil }
        var ring = (corners + corners.prefix(1)).map(\.coordinate)
        return MLNPolygonFeature(coordinates: &ring, count: UInt(ring.count))
    }

    private func drawFloods() {
        source(Name.flooded)?.shape = MLNShapeCollectionFeature(shapes: scene.floodAreas.compactMap(Self.area))
        source(Name.floodedRoads)?.shape = MLNShapeCollectionFeature(shapes: scene.floodRoads.compactMap(Self.line))
        map.style?.setImage(Self.mark("drop.fill", UIColor(Palette.flood)), forName: Name.floodSigns)
        source(Name.floodSigns)?.shape = MLNShapeCollectionFeature(
            shapes: Self.points(scene.floodSigns, kind: Name.floodSigns))
    }

    private func drawOwnMarks() {
        // The navy of the app tells them from what the map knows.
        for symbol in scene.ownMarks.keys {
            map.style?.setImage(Self.mark(symbol, UIColor(Palette.navy)), forName: "own-\(symbol)")
        }
        source(Name.ownMarks)?.shape = MLNShapeCollectionFeature(
            shapes: scene.ownMarks.flatMap { symbol, points in Self.points(points, kind: "own-\(symbol)") })
    }

    private func drawPinned() { source(Name.pinned)?.shape = Self.features(Array(scene.pinned.prefix(1))) }

    private func drawWayBack() {
        source(Name.back)?.shape = Self.line(scene.wayBack)
    }

    /// MapLibre ends the app for a line with no point in it.
    private static func line(_ points: [Point]) -> MLNPolylineFeature? {
        guard points.count > 1 else { return nil }
        var places = points.map(\.coordinate)
        return MLNPolylineFeature(coordinates: &places, count: UInt(places.count))
    }

    private func drawRoute() {
        source(Name.locked)?.shape = MLNShapeCollectionFeature(
            shapes: (scene.drawn?.lockedLegs ?? []).compactMap(Self.line))
        source(Name.stops)?.shape = Self.features(scene.drawn?.stops ?? [])
        if let drawn = scene.drawn {
            source(Name.route)?.shape = Self.line(drawn.line)
            source(Name.places)?.shape = Self.features(drawn.points)
            source(Name.marks)?.shape = nil
            return drawDriven()
        }
        guard let route = scene.route, route.geometry.count > 1 else {
            for name in [Name.route, Name.places] { source(name)?.shape = nil }
            // On a drive with no route, what is around the vehicle.
            source(Name.marks)?.shape = marksShape()
            return
        }
        source(Name.route)?.shape = Self.line(route.geometry)
        let ends = [route.geometry.first, route.geometry.last].compactMap { $0 }
        source(Name.places)?.shape = Self.features(ends + route.stops + route.places.map(\.position))
        source(Name.marks)?.shape = marksShape()
        drawDriven()
    }

    /// The line in its color, and gray as far as it was driven.
    private func drawDriven() {
        guard let style = map.style else { return }
        let colors = Palette.route(night: night)
        var share = 0.0
        if let drive = scene.drive, let route = scene.route, route.lengthM > 0 {
            share = min(max(1 - drive.remainingM / route.lengthM, 0), 1)
        }
        for (name, color) in [(Name.line, colors.line), (Name.casing, colors.casing)] {
            guard let layer = style.layer(withIdentifier: name) as? MLNLineStyleLayer else { continue }
            let driven = UIColor(name == Name.line ? Palette.driven : colors.casing)
            let stops = [0: share > 0 ? driven : UIColor(color), max(share, 0.000_001): UIColor(color)]
            layer.lineGradient = NSExpression(
                format: "mgl_step:from:stops:($lineProgress, %@, %@)", driven, stops as NSDictionary)
        }
    }

    private func drawVehicle() {
        guard let drive = scene.drive, !following else {
            source(Name.vehicle)?.shape = nil
            return
        }
        let here = MLNPointFeature()
        here.coordinate = drive.position.coordinate
        here.attributes = ["bearing": drive.bearingDeg]
        source(Name.vehicle)?.shape = here
    }

    private func marksShape() -> MLNShape? {
        guard let marks = scene.marks else { return nil }
        let kinds = [
            ("camera", marks.cameras + marks.zones), ("red", marks.redLights), ("signal", marks.signals),
            ("bump", marks.bumps), ("crossing", marks.crossings),
        ]
        return MLNShapeCollectionFeature(shapes: kinds.flatMap { kind, points in Self.points(points, kind: kind) })
    }

    private static func features(_ points: [DrawnwayCore.Point]) -> MLNShape {
        MLNShapeCollectionFeature(shapes: self.points(points, kind: ""))
    }

    private static func points(_ points: [DrawnwayCore.Point], kind: String) -> [MLNPointFeature] {
        points.map { point in
            let feature = MLNPointFeature()
            feature.coordinate = point.coordinate
            feature.attributes = ["kind": kind]
            return feature
        }
    }

    // MARK: Pictures

    private static let markLooks: [(String, String, UIColor)] = [
        ("camera", "camera.fill", .systemRed), ("red", "camera.metering.spot", .systemRed),
        ("signal", "light.beacon.max.fill", .systemGreen), ("bump", "triangle.fill", .systemOrange),
        ("crossing", "tram.fill", .systemOrange),
    ]

    private static func mark(_ symbol: String, _ color: UIColor) -> UIImage {
        let size = CGSize(width: 24, height: 24)
        return UIGraphicsImageRenderer(size: size).image { _ in
            UIColor.white.setFill()
            UIBezierPath(ovalIn: CGRect(origin: .zero, size: size)).fill()
            color.setFill()
            UIBezierPath(ovalIn: CGRect(origin: .zero, size: size).insetBy(dx: 1.5, dy: 1.5)).fill()
            let look = UIImage.SymbolConfiguration(pointSize: 10, weight: .bold)
            guard let picture = UIImage(systemName: symbol, withConfiguration: look)?.withTintColor(.white) else {
                return
            }
            picture.draw(
                at: CGPoint(x: (size.width - picture.size.width) / 2, y: (size.height - picture.size.height) / 2))
        }
    }

    /// The arrow of the brand, white inside a dark outline, pointing up.
    private static let arrow: UIImage = {
        let size = CGSize(width: vehicleSize, height: vehicleSize)
        return UIGraphicsImageRenderer(size: size).image { context in
            let path = UIBezierPath()
            path.move(to: CGPoint(x: 28, y: 5))
            path.addLine(to: CGPoint(x: 48, y: 50))
            path.addLine(to: CGPoint(x: 28, y: 40))
            path.addLine(to: CGPoint(x: 8, y: 50))
            path.close()
            path.lineJoinStyle = .round
            path.lineWidth = 6
            context.cgContext.setShadow(
                offset: CGSize(width: 0, height: 2), blur: 4, color: UIColor.black.withAlphaComponent(0.4).cgColor)
            UIColor(Palette.navy).setStroke()
            path.stroke()
            context.cgContext.setShadow(offset: .zero, blur: 0, color: nil)
            UIColor.white.setFill()
            path.fill()
        }
    }()
}

extension MapBox: UIGestureRecognizerDelegate {
    /// Only a touch on a point, or any while the pen draws, is not the map's.
    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        guard let drawn = scene.drawn else { return false }
        let at = touch.location(in: map)
        guard drawn.byHand || point(near: at, of: drawn) != nil else { return false }
        // Where the finger came down. When the drag is told of, it is already some way off.
        if gestureRecognizer.numberOfTouches == 0 { grip = at }
        return true
    }

    func gestureRecognizer(
        _ gestureRecognizer: UIGestureRecognizer, shouldBeRequiredToFailBy other: UIGestureRecognizer
    ) -> Bool { other is UIPanGestureRecognizer }
}

// The library calls its delegate on the main thread and does not say so in its types. This makes a
// call from any other thread stop the app instead of passing unseen.
extension MapBox: @preconcurrency MLNMapViewDelegate {
    func mapView(_ mapView: MLNMapView, didFinishLoading style: MLNStyle) {
        addLayers(to: style)
        drawOthers()
        drawRoute()
        drawProblems()
        drawMarked()
        drawPinned()
        drawWayBack()
        drawFloods()
        drawOwnMarks()
        drawVehicle()
    }

    func mapView(_ mapView: MLNMapView, regionWillChangeWith reason: MLNCameraChangeReason, animated: Bool) {
        let byHand: MLNCameraChangeReason = [
            .gesturePan, .gesturePinch, .gestureRotate, .gestureZoomIn, .gestureZoomOut, .gestureOneFingerZoom,
            .gestureTilt,
        ]
        if scene.drive != nil, following, !reason.isDisjoint(with: byHand) { letGo() }
    }

    func mapView(_ mapView: MLNMapView, regionDidChangeAnimated animated: Bool) {
        let bounds = mapView.visibleCoordinateBounds
        shown(
            MapArea(
                south: bounds.sw.latitude, west: bounds.sw.longitude, north: bounds.ne.latitude,
                east: bounds.ne.longitude))
        aim()
    }

    /// The first position found shows where the driver is, unless a route is open.
    func mapView(_ mapView: MLNMapView, didUpdate userLocation: MLNUserLocation?) {
        if wantsHere || (mapView.zoomLevel < 10 && scene.route == nil && scene.drawn == nil) {
            center(on: userLocation)
        }
    }
}

extension DrawnwayCore.Point {
    fileprivate var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: lat, longitude: lng) }
}
