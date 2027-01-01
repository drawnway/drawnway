import SwiftUI

/// The colors of a picture of the tour. They follow the day and the night of the screen.
struct ArtColors {
    var card: Color
    // Solid, or the places where two lines meet would be darker.
    var ink: Color
    var faint: Color
    var route: Color
    var accent: Color
    var avoided = Palette.red

    init(_ scheme: ColorScheme) {
        let night = scheme == .dark
        card = night ? .black : .white
        ink = Color(rgb: night ? 0x9AA0A6 : 0x70757A)
        faint = Color(rgb: night ? 0x303134 : 0xDADCE0)
        route = Palette.route(night: night).line
        accent = Palette.tint(scheme)
    }

    /// Everything of the others is gray: the color of the route is for the one that is the driver's own.
    var others: ArtColors {
        var gray = self
        (gray.route, gray.accent) = (ink, ink)
        return gray
    }
}

/// A line of a picture, and the places along it.
struct ArtWay {
    let path: Path

    /// A smooth line through all the points.
    static func curve(_ points: [CGPoint]) -> ArtWay {
        ArtWay(
            path: Path { path in
                guard let first = points.first else { return }
                path.move(to: first)
                for index in points.indices.dropLast() {
                    let (from, to) = (points[index], points[index + 1])
                    let before = index > 0 ? points[index - 1] : from
                    let after = index + 2 < points.count ? points[index + 2] : to
                    path.addCurve(
                        to: to,
                        control1: CGPoint(x: from.x + (to.x - before.x) / 6, y: from.y + (to.y - before.y) / 6),
                        control2: CGPoint(x: to.x - (after.x - from.x) / 6, y: to.y - (after.y - from.y) / 6))
                }
            })
    }

    static func corners(_ points: [CGPoint]) -> ArtWay { ArtWay(path: Path { $0.addLines(points) }) }

    func up(to part: Double) -> Path { path.trimmedPath(from: 0, to: min(max(part, 0), 1)) }

    /// The place at a part of the line, and the way it runs there.
    func at(_ part: Double) -> (place: CGPoint, angle: Angle) {
        let step = 0.01
        let here = min(max(part, step), 1)
        let place = up(to: here).currentPoint ?? .zero
        let before = up(to: here - step).currentPoint ?? path.boundingRect.origin
        return (place, .radians(atan2(place.y - before.y, place.x - before.x)))
    }
}

/// How far a part of the play is between two moments of it.
func between(_ part: Double, _ from: Double, _ to: Double) -> Double { min(max((part - from) / (to - from), 0), 1) }

private func round(_ width: Double, dash: [CGFloat] = []) -> StrokeStyle {
    StrokeStyle(lineWidth: width, lineCap: .round, lineJoin: .round, dash: dash)
}

/// What the pictures are made of.
extension GraphicsContext {
    /// A line through places given as x and y in turn.
    func line(_ color: Color, _ width: Double, _ points: [CGPoint], dashed: Bool = false) {
        stroke(Path { $0.addLines(points) }, with: .color(color), style: round(width, dash: dashed ? [6, 8] : []))
    }

    func line(_ color: Color, _ width: Double, _ ax: Double, _ ay: Double, _ bx: Double, _ by: Double) {
        line(color, width, [CGPoint(x: ax, y: ay), CGPoint(x: bx, y: by)])
    }

    func dot(_ color: Color, _ radius: Double, _ place: CGPoint) {
        fill(Self.circle(radius, place), with: .color(color))
    }

    func ring(_ color: Color, _ radius: Double, _ place: CGPoint, width: Double) {
        stroke(Self.circle(radius, place), with: .color(color), lineWidth: width)
    }

    private static func circle(_ radius: Double, _ place: CGPoint) -> Path {
        Path(ellipseIn: CGRect(x: place.x - radius, y: place.y - radius, width: radius * 2, height: radius * 2))
    }

    func block(_ color: Color, _ box: CGRect, corner: Double = 8) {
        fill(Path(roundedRect: box, cornerRadius: corner), with: .color(color))
    }

    func frame(_ color: Color, _ box: CGRect, corner: Double = 5, width: Double = 1.5) {
        stroke(Path(roundedRect: box, cornerRadius: corner), with: .color(color), lineWidth: width)
    }

    /// A way that is not driven.
    func dashes(_ way: ArtWay, _ color: Color) { stroke(way.path, with: .color(color), style: round(3, dash: [4, 7])) }

    func route(_ way: ArtWay, up to: Double, _ colors: ArtColors, width: Double = 7) {
        stroke(way.up(to: to), with: .color(colors.route), style: round(width))
    }

    /// The arrow of the map, along the line and pointing as it runs.
    func vehicle(_ way: ArtWay, _ part: Double, _ colors: ArtColors) {
        let (place, angle) = way.at(part)
        var own = self
        own.translateBy(x: place.x, y: place.y)
        own.rotate(by: angle)
        let arrow = Path {
            $0.addLines([
                CGPoint(x: 11, y: 0), CGPoint(x: -8, y: -8), CGPoint(x: -4, y: 0), CGPoint(x: -8, y: 8),
            ])
            $0.closeSubpath()
        }
        own.stroke(arrow, with: .color(colors.card), style: round(5))
        own.fill(arrow, with: .color(colors.accent))
    }

    func follow(_ way: ArtWay, _ part: Double, _ colors: ArtColors) {
        route(way, up: 1, colors)
        dot(colors.accent, 7, way.at(1).place)
        vehicle(way, part, colors)
    }

    /// The sign that closes a street.
    func noEntry(_ colors: ArtColors, _ at: CGPoint) {
        line(colors.ink, 3, at.x, at.y, at.x, at.y + 22)
        dot(.white, 11, at)
        dot(colors.avoided, 9.5, at)
        line(.white, 3.5, at.x - 5, at.y, at.x + 5, at.y)
    }

    /// A cartoon thief who stands on the origin, 62 high, and watches a place, told from the eyes.
    func thief(lookingAt: CGPoint) {
        figure(grown: 3, only: .white)
        figure(grown: 0, only: nil)
        for y in [-25.0, -18, -11] { line(Thief.cloth, 3.5, -12, y, 12, y) }
        block(Thief.cloth, CGRect(x: -14, y: -45, width: 28, height: 10), corner: 5)
        let far = max(hypot(lookingAt.x, lookingAt.y), 1)
        for x in [-5.5, 5.5] {
            dot(.white, 3.6, CGPoint(x: x, y: -40))
            dot(Thief.cloth, 1.8, CGPoint(x: x + lookingAt.x / far * 1.6, y: -40 + lookingAt.y / far * 1.6))
        }
    }

    /// The shapes of the figure, larger on every side, each in its color or all in one.
    private func figure(grown: Double, only: Color?) {
        dot(only ?? Thief.sack, 13 + grown, CGPoint(x: 20, y: -20))
        line(only ?? Thief.tie, 5 + 2 * grown, 12, -31, 17, -34)
        for x in [-6.0, 6] { line(only ?? Thief.cloth, 7 + 2 * grown, x, -6, x, -1) }
        block(
            only ?? .white, CGRect(x: -13 - grown, y: -30 - grown, width: 26 + 2 * grown, height: 25 + 2 * grown),
            corner: 8 + grown)
        dot(only ?? Thief.face, 14 + grown, CGPoint(x: 0, y: -40))
        // The hat covers the head from the mask up, with a bobble.
        let hat = Path {
            $0.addArc(
                center: CGPoint(x: 0, y: -44), radius: 15 + grown, startAngle: .degrees(180), endAngle: .degrees(360),
                clockwise: false)
            $0.closeSubpath()
        }
        fill(hat, with: .color(only ?? Thief.cloth))
        dot(only ?? Thief.cloth, 3.5 + grown, CGPoint(x: 0, y: -58))
    }
}

/// A figure has its own colors, by day and by night.
private enum Thief {
    static let cloth = Color(rgb: 0x27303F)
    static let face = Color(rgb: 0xD8D3E6)
    static let sack = Color(rgb: 0xC79F63)
    static let tie = Color(rgb: 0x8A6A3A)
}

private func places(_ points: [(Double, Double)]) -> [CGPoint] { points.map { CGPoint(x: $0.0, y: $0.1) } }

/// One difference at a part of its play: what the others do, or what this app does.
struct DifferenceArt: View {
    static let size = CGSize(width: 100, height: 110)

    let difference: Difference
    let others: Bool
    let part: Double
    let colors: ArtColors

    /// The part of the play by which a line is drawn, and from which the vehicle follows it.
    private static let lineBy = 0.4
    /// Where on the line the other app changes its mind, and by when the faster way is there.
    private static let swapAt = 0.38
    private static let swapBy = 0.55

    private static let start = CGPoint(x: 22, y: 96)
    private static let end = CGPoint(x: 78, y: 16)
    private static let drawn = ArtWay.curve([start] + places([(20, 62), (52, 76), (46, 34)]) + [end])
    private static let decided = ArtWay.corners([start] + places([(22, 56), (78, 56)]) + [end])
    private static let faster: ArtWay = {
        let from = drawn.at(swapAt).place
        return ArtWay.corners([from, CGPoint(x: end.x, y: from.y), end])
    }()
    private static let through = ArtWay.corners(places([(12, 88), (88, 88)]))
    private static let around = ArtWay.corners(
        places([(12, 88), (22, 88), (22, 26), (78, 26), (78, 88), (88, 88)]))
    private static let zigzag = way([(22, 88), (50, 88), (50, 56), (78, 56)])
    private static let avenue = way([(22, 88), (8, 88), (8, 26), (78, 26)])
    private static let all = [
        way([(22, 56), (50, 56), (50, 26), (78, 26)]), way([(22, 88), (78, 88)]),
        way([(22, 88), (6, 88), (6, 5), (78, 5)]), way([(22, 26), (78, 26)]),
        way([(22, 88), (94, 88), (94, 26), (78, 26)]),
    ]

    private static func way(_ corners: [(Double, Double)]) -> ArtWay {
        ArtWay.corners([start] + places(corners) + [end])
    }

    var body: some View {
        Canvas { context, size in
            context.scaleBy(x: size.width / Self.size.width, y: size.width / Self.size.width)
            for y in [26.0, 56, 88] { context.line(colors.faint, 6, 0, y, 100, y) }
            for x in [22.0, 50, 78] { context.line(colors.faint, 6, x, 0, x, 110) }
            let seen = others ? colors.others : colors
            switch difference {
            case .way: others ? wayDecided(context, seen) : wayDrawn(context, seen)
            case .swap: others ? lineSwapped(context, seen) : lineKept(context, seen)
            case .wider: widerStreets(context, seen)
            case .moreWays: moreWays(context, seen)
            case .streets: dangerousStreet(context, seen)
            case .ads: others ? coveredMap(context, seen) : context.follow(Self.drawn, part, seen)
            }
        }
    }

    /// The way wanted is only a wish: another one is laid over it and driven.
    private func wayDecided(_ art: GraphicsContext, _ colors: ArtColors) {
        art.dashes(Self.drawn, colors.ink)
        // It comes all at once, as an answer does.
        guard part >= Self.lineBy / 2 else { return art.dot(colors.accent, 7, Self.end) }
        art.follow(Self.decided, between(part, Self.lineBy, 1), colors)
    }

    /// The line comes from a finger, and is then driven as it is.
    private func wayDrawn(_ art: GraphicsContext, _ colors: ArtColors) {
        guard part < Self.lineBy else { return art.follow(Self.drawn, between(part, Self.lineBy, 1), colors) }
        let so = part / Self.lineBy
        art.route(Self.drawn, up: so, colors)
        let finger = Self.drawn.at(so).place
        art.dot(colors.accent.opacity(0.25), 12, finger)
        art.ring(colors.accent, 6, finger, width: 3)
    }

    /// Half way the line is given up for a faster one. Until then it is the line the driver brought.
    private func lineSwapped(_ art: GraphicsContext, _ seen: ArtColors) {
        guard part >= Self.lineBy else { return art.follow(Self.drawn, part / Self.lineBy * Self.swapAt, colors) }
        art.dashes(Self.drawn, seen.avoided)
        art.route(Self.faster, up: between(part, Self.lineBy, Self.swapBy), seen)
        art.dot(seen.accent, 7, Self.end)
        art.vehicle(Self.faster, between(part, Self.swapBy, 1), seen)
    }

    /// The faster way comes up here too, and the line is followed past it.
    private func lineKept(_ art: GraphicsContext, _ colors: ArtColors) {
        if part >= Self.lineBy { art.dashes(Self.faster, colors.ink) }
        art.follow(Self.drawn, part, colors)
    }

    /// An avenue beside the small streets, on both sides: only the way taken differs.
    private func widerStreets(_ art: GraphicsContext, _ colors: ArtColors) {
        art.line(colors.faint, 16, places([(8, 110), (8, 26), (100, 26)]))
        let way = others ? Self.zigzag : Self.avenue
        guard part < Self.lineBy else { return art.follow(way, between(part, Self.lineBy, 1), colors) }
        art.route(way, up: part / Self.lineBy, colors)
        art.dot(colors.accent, 7, Self.end)
    }

    /// The ways offered before setting off, one after another. The first stays on top.
    private func moreWays(_ art: GraphicsContext, _ colors: ArtColors) {
        // Streets round the others, for ways that keep well apart, on both sides.
        art.line(colors.faint, 4, places([(6, 110), (6, 5), (94, 5), (94, 110)]))
        let ways = others ? Array(Self.all.prefix(2)) : Self.all
        func shown(_ index: Int) -> Double {
            let from = 0.05 + Double(index) * 0.15
            return between(part, from, from + 0.2)
        }
        for index in ways.indices.dropFirst().reversed() {
            art.stroke(
                ways[index].up(to: shown(index)), with: .color(colors.route.opacity(0.6)),
                style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
        }
        art.route(ways[0], up: shown(0), colors)
        art.dot(colors.accent, 7, Self.end)
        art.vehicle(ways[0], 0, colors)
    }

    private func dangerousStreet(_ art: GraphicsContext, _ colors: ArtColors) {
        if !others { art.line(colors.avoided, 4, places([(30, 88), (72, 88)]), dashed: true) }
        let way = others ? Self.through : Self.around
        art.route(way, up: 1, colors)
        art.dot(colors.accent, 7, CGPoint(x: 88, y: 88))
        let vehicle = way.at(part).place
        var figure = art
        figure.translateBy(x: 53, y: 92)
        figure.scaleBy(x: 0.7, y: 0.7)
        figure.thief(lookingAt: CGPoint(x: vehicle.x - 53, y: vehicle.y - 64))
        if !others {
            var sign = art
            sign.translateBy(x: 33, y: 88)
            sign.scaleBy(x: 0.7, y: 0.7)
            sign.noEntry(colors, .zero)
        }
        art.vehicle(way, part, colors)
    }

    /// The map goes under a banner, an offer and a form to sign up.
    private func coveredMap(_ art: GraphicsContext, _ colors: ArtColors) {
        art.follow(Self.decided, part * Self.swapAt, colors)
        risen(art, from: 0.15) { art in
            panel(art, CGRect(x: 6, y: 6, width: 88, height: 20))
            art.dot(colors.avoided, 5, CGPoint(x: 17, y: 16))
            art.line(colors.ink, 3, 28, 13, 74, 13)
            art.line(colors.faint, 3, 28, 19, 60, 19)
        }
        risen(art, from: 0.35) { art in
            panel(art, CGRect(x: 6, y: 78, width: 88, height: 26))
            art.block(colors.avoided, CGRect(x: 12, y: 84, width: 16, height: 14), corner: 3)
            art.line(colors.ink, 3, 36, 87, 82, 87)
            art.line(colors.faint, 3, 36, 95, 66, 95)
        }
        risen(art, from: 0.6) { art in
            panel(art, CGRect(x: 20, y: 30, width: 60, height: 44))
            art.dot(colors.ink, 5, CGPoint(x: 50, y: 39))
            for y in [48.0, 56] { art.frame(colors.ink, CGRect(x: 28, y: y, width: 44, height: 5), corner: 2) }
            art.block(colors.avoided, CGRect(x: 34, y: 65, width: 32, height: 6), corner: 3)
        }
    }

    private func panel(_ art: GraphicsContext, _ box: CGRect) {
        art.block(colors.card, box, corner: 5)
        art.frame(colors.ink, box)
    }

    /// What comes up from a little lower, and stays.
    private func risen(_ art: GraphicsContext, from: Double, _ draw: (GraphicsContext) -> Void) {
        guard part >= from else { return }
        let left = 1 - between(part, from, from + 0.1)
        var moved = art
        moved.translateBy(x: 0, y: left * left * Self.size.height / 4)
        draw(moved)
    }
}
