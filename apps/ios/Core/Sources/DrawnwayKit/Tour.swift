import SwiftUI

/// The steps that say what this app does and others do not.
enum TourPage: Int, CaseIterable {
    case why, own, route, avoid, free

    var title: String {
        switch self {
        case .why: L("tour_why_title")
        case .own: L("tour_own_title")
        case .route: L("tour_route_title")
        case .avoid: L("tour_avoid_title")
        case .free: L("tour_free_title")
        }
    }

    var text: String {
        switch self {
        case .why: L("tour_why_text")
        case .own: L("tour_own_text")
        case .route: L("tour_route_text")
        case .avoid: L("tour_avoid_text")
        case .free: L("tour_free_text")
        }
    }

    /// Whether a tap on the picture changes it.
    var answers: Bool { self == .own || self == .avoid }
}

/// What the driver goes on to from the last step.
enum TourEnd { case home, openRoute, sample }

/// One step to a page. The first time every step is seen. Asked for from the settings, it is left at any.
struct Tour: View {
    let required: Bool
    let done: (TourEnd) -> Void
    @State private var page: TourPage? = .why
    @Environment(\.accessibilityReduceMotion) private var still

    private var current: TourPage { page ?? .why }
    private var last: Bool { current == TourPage.allCases.last }

    var body: some View {
        VStack(spacing: 12) {
            // Its room is kept while it is not there, so the pages do not jump when it comes.
            HStack {
                Spacer()
                ZStack(alignment: .trailing) {
                    Text(L("tour_done")).frame(minHeight: 44).hidden()
                    if mayLeave {
                        Button(last ? L("tour_done") : L("tour_skip")) { done(.home) }
                            .frame(minWidth: 44, minHeight: 44)
                    }
                }
            }
            .padding(.horizontal, 24)
            pages
            dots
            buttons.padding(.horizontal, 24)
        }
        .padding(.vertical, 12)
        .background(.background)
    }

    private var mayLeave: Bool { !required || last }

    private var pages: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 0) {
                ForEach(TourPage.allCases, id: \.self) { one in
                    TourStep(page: one, active: one == current)
                        .containerRelativeFrame(.horizontal)
                        .accessibilityHidden(one != current)
                }
            }
            .scrollTargetLayout()
        }
        .scrollTargetBehavior(.paging)
        .scrollPosition(id: $page)
        .scrollIndicators(.hidden)
    }

    /// The current dot is larger, so color is not the only sign.
    private var dots: some View {
        HStack(spacing: 8) {
            ForEach(TourPage.allCases, id: \.self) { one in
                Circle()
                    .fill(one == current ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
                    .frame(width: one == current ? 14 : 8, height: one == current ? 14 : 8)
            }
        }
        .frame(height: 24)
        .accessibilityElement()
        .accessibilityLabel(L("tour_step", current.rawValue + 1, TourPage.allCases.count, current.title))
    }

    private var buttons: some View {
        VStack(spacing: 10) {
            if last {
                Button(L("sample_trip")) { done(.sample) }.buttonStyle(MainButton())
                Button(L("open_route")) { done(.openRoute) }.buttonStyle(SideButton())
            } else {
                Button(L("tour_next")) { go(1) }.buttonStyle(MainButton())
                Button(L("back")) { go(-1) }.buttonStyle(SideButton()).disabled(current == .why)
            }
        }
        .frame(maxWidth: 480)
    }

    private func go(_ steps: Int) {
        guard let next = TourPage(rawValue: current.rawValue + steps) else { return }
        withAnimation(still ? nil : .snappy) { page = next }
        AccessibilityNotification.ScreenChanged().post()
    }
}

/// The picture over the words, or beside them on a phone on its side.
private struct TourStep: View {
    let page: TourPage
    let active: Bool
    @Environment(\.verticalSizeClass) private var height

    var body: some View {
        if height == .compact {
            HStack(alignment: .top, spacing: 24) {
                ScrollView { picture }
                ScrollView { VStack(alignment: .leading, spacing: 12) { words } }
            }
            .padding(.horizontal, 24)
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    if page == .why {
                        words
                        picture
                    } else {
                        picture
                        words
                    }
                }
                .frame(maxWidth: 520)
                .padding(.horizontal, 24)
                .frame(maxWidth: .infinity)
            }
        }
    }

    @ViewBuilder private var picture: some View {
        if page == .why { WhyStage(active: active) } else { TourPicture(page: page, active: active) }
    }

    @ViewBuilder private var words: some View {
        Text(page.title).font(.title.bold()).accessibilityAddTraits(.isHeader)
        Text(page.text)
        // The picture is not there for who hears the screen.
        if page.answers {
            Text(L("tour_tap")).font(.subheadline).foregroundStyle(.secondary).accessibilityHidden(true)
        }
    }
}

/// Gives a picture how far its play is, from 0 to 1. It plays once it is come to, and stays at its end, which is all
/// that is seen with less motion.
private struct Played<Scene: Hashable, Content: View>: View {
    let active: Bool
    let seconds: Double
    /// The play begins again when it changes.
    let scene: Scene
    @ViewBuilder let content: (Double) -> Content
    @State private var began: Date?
    @State private var over = false
    @Environment(\.accessibilityReduceMotion) private var still

    var body: some View {
        TimelineView(.animation(paused: began == nil || over)) { time in
            content(part(at: time.date))
        }
        .task(id: Turn(scene: scene, active: active)) {
            guard active, !still else {
                began = nil
                return
            }
            (began, over) = (Date(), false)
            do { try await Task.sleep(for: .seconds(seconds)) } catch { return }
            over = true
        }
    }

    private struct Turn: Hashable {
        let scene: Scene
        let active: Bool
    }

    private func part(at now: Date) -> Double {
        if still || over { return 1 }
        guard let began else { return 0 }
        return between(now.timeIntervalSince(began), 0, seconds)
    }
}

/// What many map apps do, and what this one does in its place. No other app is named.
enum Difference: Int, CaseIterable {
    case way, swap, wider, moreWays, streets, ads

    var others: String {
        switch self {
        case .way: L("why_way_others")
        case .swap: L("why_swap_others")
        case .wider: L("why_wider_others")
        case .moreWays: L("why_more_others")
        case .streets: L("why_streets_others")
        case .ads: L("why_ads_others")
        }
    }

    var here: String {
        switch self {
        case .way: L("why_way_here")
        case .swap: L("why_swap_here")
        case .wider: L("why_wider_here")
        case .moreWays: L("why_more_here")
        case .streets: L("why_streets_here")
        case .ads: L("why_ads_here")
        }
    }
}

/// The two side by side, on the same streets at the same time. The differences play one after the other, and a tap on
/// one plays it again.
private struct WhyStage: View {
    private static let playS = 3.6
    /// Time to read the end of a scene before the next one.
    private static let restS = 1.4

    let active: Bool
    @State private var turn = Turn(shown: .way, taps: 0)
    @Environment(\.accessibilityReduceMotion) private var still
    @Environment(\.colorScheme) private var scheme

    private struct Turn: Hashable {
        var shown: Difference
        /// Once the driver picks one, they do not go on by themselves.
        var taps: Int
        var active = false
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Played(active: active, seconds: Self.playS, scene: turn) { part in
                HStack(spacing: 12) {
                    side(L("why_others"), .secondary, .clear) {
                        DifferenceArt(difference: turn.shown, others: true, part: part, colors: ArtColors(scheme))
                    }
                    side(L("app_name"), Palette.tint(scheme), Palette.tint(scheme)) {
                        DifferenceArt(difference: turn.shown, others: false, part: part, colors: ArtColors(scheme))
                    }
                }
            }
            .contentShape(.rect)
            .onTapGesture { pick(turn.shown) }
            .accessibilityHidden(true)
            // Room for the longest, so the list does not jump from one to the next.
            ZStack(alignment: .topLeading) {
                ForEach(Difference.allCases, id: \.self) { one in
                    Label(one.others, systemImage: "xmark").opacity(one == turn.shown ? 1 : 0)
                }
            }
            .font(.subheadline)
            .foregroundStyle(.secondary)
            // Each row tells its own.
            .accessibilityHidden(true)
            ForEach(Difference.allCases, id: \.self) { row($0) }
        }
        .task(id: Turn(shown: turn.shown, taps: turn.taps, active: active)) {
            guard active, !still, turn.taps == 0, let next = Difference(rawValue: turn.shown.rawValue + 1) else {
                return
            }
            do { try await Task.sleep(for: .seconds(Self.playS + Self.restS)) } catch { return }
            turn.shown = next
        }
    }

    private func pick(_ difference: Difference) { turn = Turn(shown: difference, taps: turn.taps + 1) }

    private func side(_ name: String, _ color: Color, _ edge: Color, @ViewBuilder _ art: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(name).font(.subheadline.bold()).foregroundStyle(color)
            art()
                .aspectRatio(DifferenceArt.size.width / DifferenceArt.size.height, contentMode: .fit)
                .background(ArtColors(scheme).card)
                .clipShape(.rect(cornerRadius: 14))
                .overlay { RoundedRectangle(cornerRadius: 14).strokeBorder(edge, lineWidth: 2) }
        }
    }

    private func row(_ difference: Difference) -> some View {
        let on = difference == turn.shown
        return Button {
            pick(difference)
        } label: {
            Label {
                Text(difference.here).foregroundStyle(.primary)
            } icon: {
                Image(systemName: "checkmark").foregroundStyle(.tint)
            }
            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            .padding(.horizontal, 12)
            .background(on ? AnyShapeStyle(.tint.opacity(0.16)) : AnyShapeStyle(.clear), in: .rect(cornerRadius: 12))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .multilineTextAlignment(.leading)
        .accessibilityValue("\(L("why_others")): \(difference.others)")
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// The pictures of the other steps.
struct TourPicture: View {
    private static let size = CGSize(width: 200, height: 140)
    /// The part of the play in which the line is drawn. The vehicle follows it in the rest.
    private static let drawnBy = 0.45
    private static let ownStart = CGPoint(x: 20, y: 118)
    private static let ownEnd = CGPoint(x: 180, y: 24)

    let page: TourPage
    let active: Bool
    @State private var bends = [CGPoint(x: 48, y: 50), CGPoint(x: 118, y: 98)]
    @State private var avoided = true
    @State private var wide = 1.0
    @Environment(\.colorScheme) private var scheme

    private struct Scene: Hashable {
        let bends: [Double]
        let avoided: Bool
    }

    var body: some View {
        Played(active: active, seconds: 2.6, scene: Scene(bends: bends.flatMap { [$0.x, $0.y] }, avoided: avoided)) {
            part in
            Canvas { context, size in
                context.scaleBy(x: size.width / Self.size.width, y: size.width / Self.size.width)
                let colors = ArtColors(scheme)
                switch page {
                case .own: own(context, part, colors)
                case .avoid: avoid(context, part, colors)
                case .route: file(context, part, colors)
                case .free: phone(context, part, colors)
                case .why: break
                }
            }
        }
        .aspectRatio(Self.size.width / Self.size.height, contentMode: .fit)
        .background(ArtColors(scheme).card)
        .clipShape(.rect(cornerRadius: 14))
        .overlay { RoundedRectangle(cornerRadius: 14).strokeBorder(.tertiary) }
        .onGeometryChange(for: Double.self) {
            $0.size.width
        } action: {
            wide = $0
        }
        .onTapGesture { touched($0) }
        .frame(maxWidth: 420)
        .frame(maxWidth: .infinity)
        // The words say it all.
        .accessibilityHidden(true)
    }

    private func touched(_ place: CGPoint) {
        switch page {
        case .own:
            let scale = Self.size.width / max(wide, 1)
            // Clear of the edges, so that a line pulled there is still seen.
            bends = [
                CGPoint(
                    x: min(max(place.x * scale, 14), Self.size.width - 14),
                    y: min(max(place.y * scale, 14), Self.size.height - 14))
            ]
        case .avoid: avoided.toggle()
        default: break
        }
    }

    /// A line drawn by hand and then followed, past the shorter way beside it.
    private func own(_ art: GraphicsContext, _ part: Double, _ colors: ArtColors) {
        for y in [34.0, 72, 110] { art.line(colors.faint, 6, 0, y, 200, y) }
        for x in [36.0, 84, 132, 176] { art.line(colors.faint, 6, x, 0, x, 140) }
        art.line(colors.ink, 3, [Self.ownStart, Self.ownEnd], dashed: true)
        let way = ArtWay.curve([Self.ownStart] + bends + [Self.ownEnd])
        let drawn = min(part / Self.drawnBy, 1)
        art.route(way, up: drawn, colors)
        for bend in bends { art.dot(colors.card, 3, bend) }
        art.dot(colors.accent, 9, Self.ownEnd)
        if drawn < 1 {
            art.ring(colors.accent, 10, way.at(drawn).place, width: 3)
        } else {
            art.vehicle(way, between(part, Self.drawnBy, 1), colors)
        }
    }

    /// A street with a thief on it, and the route that goes around once the street is avoided.
    private func avoid(_ art: GraphicsContext, _ part: Double, _ colors: ArtColors) {
        for y in [28.0, 112] { art.line(colors.faint, 12, 0, y, 200, y) }
        for x in [40.0, 160] { art.line(colors.faint, 12, x, 0, x, 140) }
        if avoided { art.line(colors.avoided, 5, [CGPoint(x: 56, y: 112), CGPoint(x: 144, y: 112)], dashed: true) }
        let around = [(40, 112), (40, 28), (160, 28), (160, 112)].map { CGPoint(x: $0.0, y: $0.1) }
        let way = ArtWay.corners([CGPoint(x: 18, y: 112)] + (avoided ? around : []) + [CGPoint(x: 182, y: 112)])
        art.route(way, up: part, colors)
        art.dot(colors.accent, 9, CGPoint(x: 182, y: 112))
        let vehicle = way.at(part).place
        var figure = art
        figure.translateBy(x: 100, y: 114)
        figure.thief(lookingAt: CGPoint(x: vehicle.x - 100, y: vehicle.y - 74))
        if avoided { art.noEntry(colors, CGPoint(x: 62, y: 90)) }
        art.vehicle(way, part, colors)
    }

    /// A file, and the line it holds laid out on the map and followed.
    private func file(_ art: GraphicsContext, _ part: Double, _ colors: ArtColors) {
        func places(_ numbers: [(Double, Double)]) -> [CGPoint] { numbers.map { CGPoint(x: $0.0, y: $0.1) } }
        art.line(
            colors.ink, 3, places([(18, 42), (18, 34), (56, 34), (70, 48), (70, 104), (18, 104), (18, 42)]))
        art.line(colors.ink, 3, places([(56, 34), (56, 48), (70, 48)]))
        art.line(colors.route, 4, places([(29, 90), (39, 72), (49, 80), (59, 62)]))
        art.line(colors.ink, 3, 82, 70, 100, 70)
        art.line(colors.ink, 3, places([(94, 64), (100, 70), (94, 76)]))
        let line = places([(116, 112), (134, 80), (158, 90), (166, 52), (182, 30)])
        let way = ArtWay.corners(line)
        art.route(way, up: between(part, 0, Self.drawnBy), colors)
        art.dot(colors.ink, 7, line[0])
        art.dot(colors.accent, 9, line[4])
        art.vehicle(way, between(part, Self.drawnBy, 1), colors)
    }

    /// A phone that the map comes to, and that then needs nothing more to follow the way.
    private func phone(_ art: GraphicsContext, _ part: Double, _ colors: ArtColors) {
        art.block(colors.ink, CGRect(x: 62, y: 8, width: 76, height: 124))
        art.block(colors.card, CGRect(x: 66, y: 16, width: 68, height: 108))
        for y in [44.0, 72, 100] { art.line(colors.faint, 5, 71, y, 129, y) }
        for x in [84.0, 112] { art.line(colors.faint, 5, x, 24, x, 116) }
        let way = ArtWay.corners([(84, 114), (84, 72), (112, 72), (112, 32)].map { CGPoint(x: $0.0, y: $0.1) })
        art.route(way, up: 1, colors)
        art.dot(colors.accent, 8, CGPoint(x: 112, y: 32))
        art.vehicle(way, between(part, Self.drawnBy, 1), colors)
        let badge = CGPoint(x: 140, y: 112)
        let brought = between(part, 0, Self.drawnBy)
        if brought < 1 {
            art.dot(colors.card, 17, badge)
            art.ring(colors.faint, 15, badge, width: 4)
            let arc = Path {
                $0.addArc(
                    center: badge, radius: 15, startAngle: .degrees(-90), endAngle: .degrees(360 * brought - 90),
                    clockwise: false)
            }
            art.stroke(arc, with: .color(colors.accent), lineWidth: 4)
            art.line(colors.ink, 3, 140, 105, 140, 118)
            art.line(colors.ink, 3, [(135, 113), (140, 118), (145, 113)].map { CGPoint(x: $0.0, y: $0.1) })
        } else {
            art.dot(colors.accent, 17, badge)
            art.line(colors.card, 4, [(132, 112), (138, 118), (148, 106)].map { CGPoint(x: $0.0, y: $0.1) })
        }
    }
}
