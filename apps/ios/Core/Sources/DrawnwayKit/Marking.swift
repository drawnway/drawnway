import DrawnwayCore
import Foundation

/// What the driver marks on the map to avoid it: a stretch between two places, or an area.
struct Marking: Equatable {
    enum Kind { case stretch, corners, circle }

    static let fewestCorners = 3
    static let mostCorners = 50
    static let radii = [50, 100, 250, 500, 1000]
    private static let circleCorners = 24
    private static let metersPerDegree = 111_320.0
    /// Keeps a circle near a pole from going around the whole globe.
    private static let leastCosine = 0.01

    var kind: Kind
    /// The corners of an area, or the two ends of a stretch.
    private(set) var points: [Point] = []
    private(set) var center: Point?
    var radiusM = 100
    var oneWay = false

    /// Starts at a place pressed on the map, when there is one.
    init(_ kind: Kind, at place: Point? = nil) {
        self.kind = kind
        guard let place else { return }
        tap(place)
    }

    var full: Bool { kind == .corners && points.count >= Self.mostCorners }

    mutating func tap(_ place: Point) {
        switch kind {
        case .circle: center = place
        case .corners: if !full { points.append(place) }
        // A third tap starts again.
        case .stretch: points = points.count == 1 ? points + [place] : [place]
        }
    }

    mutating func undo() { _ = points.popLast() }

    /// The ends of the stretch, once both are marked.
    var ends: (from: Point, to: Point)? {
        kind == .stretch && points.count == 2 ? (points[0], points[1]) : nil
    }

    /// The corners of the area as it would be kept. A circle has corners too.
    var outline: [Point] {
        switch kind {
        case .stretch: []
        case .corners: points
        case .circle: center.map { Self.circle(around: $0, radiusM: Double(radiusM)) } ?? []
        }
    }

    /// What to show as touched.
    var dots: [Point] { kind == .circle ? center.map { [$0] } ?? [] : points }

    private static func circle(around center: Point, radiusM: Double) -> [Point] {
        let up = radiusM / metersPerDegree
        let across = up / max(cos(center.lat * .pi / 180), leastCosine)
        return (0..<circleCorners).map { corner in
            let angle = 2 * Double.pi * Double(corner) / Double(circleCorners)
            // Where east meets west the longitude goes on from the other side.
            let lng = (center.lng + across * cos(angle) + 540).truncatingRemainder(dividingBy: 360) - 180
            return Point(lat: min(max(center.lat + up * sin(angle), -90), 90), lng: lng)
        }
    }
}

/// What is wrong with what was marked, or has to be known of it.
enum MarkTrouble: Error, Equatable {
    case crosses, tooLarge, badArea
    /// Kept all the same: no way around it can be asked for.
    case onlyTold
    case notOneRoad, unreachable

    var keeps: Bool { self == .onlyTold }

    var text: String {
        switch self {
        case .crosses: L("refused_list_crosses")
        case .tooLarge: L("refused_list_too_large")
        case .badArea: L("refused_list_bad_area")
        case .onlyTold: L("refused_list_only_told")
        case .notOneRoad: L("refused_list_not_one_road")
        case .unreachable: L("refused_list_stretch_unreachable")
        }
    }
}

/// A stretch of a road as it goes on the list.
struct MarkedPart: Equatable, Sendable {
    let place: RefusedPlace
    /// Nothing for a road with no name, or more than one: it is known by where it lies.
    let name: String?

    var line: [Point] { if case .street(_, let stretch?, _) = place { stretch } else { [] } }
}

/// The marking under way: what was marked, and what came of it.
@MainActor @Observable
final class Marker {
    private(set) var marking: Marking
    private(set) var part: MarkedPart?
    private(set) var trouble: MarkTrouble?
    private(set) var busy = false

    @ObservationIgnored private let measure: (Point, Point, Bool) async throws(MarkTrouble) -> MarkedPart
    @ObservationIgnored private var work: Task<Void, Never>?

    init(_ marking: Marking, measure: @escaping (Point, Point, Bool) async throws(MarkTrouble) -> MarkedPart) {
        self.marking = marking
        self.measure = measure
        look()
    }

    func change(_ change: (inout Marking) -> Void) {
        let before = marking
        change(&marking)
        if marking != before { look() }
    }

    /// Asks once more, after nobody answered.
    func look() {
        // The answer to the marks of before would be kept as the part between these.
        work?.cancel()
        (part, trouble, busy) = (nil, nil, false)
        if marking.kind != .stretch {
            trouble = areaTrouble
        } else if let (from, to) = marking.ends {
            busy = true
            let oneWay = marking.oneWay
            work = Task { [weak self, measure] in
                let found: Result<MarkedPart, MarkTrouble>
                do throws(MarkTrouble) { found = .success(try await measure(from, to, oneWay)) } catch {
                    found = .failure(error)
                }
                guard !Task.isCancelled, let self else { return }
                busy = false
                switch found {
                case .success(let part): self.part = part
                case .failure(let trouble): self.trouble = trouble
                }
            }
        }
    }

    func ended() async { await work?.value }

    func end() { work?.cancel() }

    /// What would be kept. Nothing until there is enough, and it can be.
    var marked: MarkedPart? {
        if marking.kind == .stretch { return part }
        let corners = marking.outline
        guard corners.count >= Marking.fewestCorners, trouble?.keeps != false else { return nil }
        return MarkedPart(place: .area(corners: corners), name: nil)
    }

    private var areaTrouble: MarkTrouble? {
        let corners = marking.outline
        guard corners.count >= Marking.fewestCorners else { return nil }
        do {
            return try checkArea(corners: corners) ? nil : .onlyTold
        } catch RefusedError.CrossesItself {
            return .crosses
        } catch RefusedError.AreaTooLarge {
            return .tooLarge
        } catch {
            return .badArea
        }
    }

    /// What to do next, or what is wrong. There is always something to say.
    var news: String {
        if let trouble { return trouble.text }
        if marking.full { return L("refused_list_full_corners", Marking.mostCorners) }
        switch marking.kind {
        case .circle: return L("refused_list_tap_center")
        case .corners: return L("refused_list_tap_corners", Marking.fewestCorners)
        case .stretch:
            if busy { return L("road_finding") }
            if part != nil { return L(marking.oneWay ? "refused_list_part_drawn" : "refused_list_part_both") }
            return L(marking.points.isEmpty ? "refused_list_tap_start" : "refused_list_tap_end")
        }
    }
}

extension DriveModel {
    /// Begins to mark something on the map, unless the list has no room for it.
    func mark(_ kind: Marking.Kind, at place: Point? = nil) {
        guard !driving, changing({ () throws(AvoidTrouble) in try avoided.room(forArea: kind != .stretch) }) else {
            return
        }
        marker = Marker(Marking(kind, at: place)) { [planner] from, to, oneWay throws(MarkTrouble) in
            try await planner.part(from: from, to: to, oneWay: oneWay)
        }
    }

    /// A touch of the map. It means something only while marking.
    public func touch(_ place: Point) {
        if let marker, !driving { marker.change { $0.tap(place) } }
    }

    /// Marks the middle of the map, for those who cannot point at it.
    func touchMiddle() {
        guard let shown = maps?.visible else { return }
        touch(Point(lat: (shown.south + shown.north) / 2, lng: middle(shown.west, shown.east)))
    }

    private func middle(_ west: Double, _ east: Double) -> Double {
        let lng = (west + (east < west ? east + 360 : east)) / 2
        return lng > 180 ? lng - 360 : lng
    }

    func stopMarking() {
        marker?.end()
        marker = nil
    }

    func keepMarked() async {
        guard let marked = marker?.marked,
            changing({ () throws(AvoidTrouble) in try avoided.add(marked.place, name: marked.name) })
        else { return }
        stopMarking()
        notice = L("refused_list_saved")
        await offerAgain(avoidsMore: true)
    }
}
