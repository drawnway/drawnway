import DrawnwayCore
import SwiftUI

/// The ways to drive one leg of a drawing. They are of the leg `leg` and of no other.
struct LegWays: Equatable, Sendable {
    struct Way: Equatable, Sendable {
        let line: [Point]
        let seconds: Double?
    }

    enum Found: Equatable, Sendable {
        case asking
        /// None when there is no other way than the one drawn.
        case ways([Way])
        /// Nobody answered, which says nothing of the ways there are.
        case nobody
    }

    fileprivate(set) var leg: Int
    fileprivate(set) var found = Found.asking
    /// The one the line runs along, when it is one of these.
    fileprivate(set) var chosen: Int?
}

extension Drawing {
    /// The line of the leg that starts at a point, when it is a road that can be changed for another.
    private func road(at index: Int) -> (id: Int, line: [Point])? {
        guard trace.legs.indices.contains(index), !trace.legs[index].locked,
            case .road(let line, _) = trace.legs[index].way
        else { return nil }
        return (trace.legs[index].id, line)
    }

    func hasRoad(at index: Int) -> Bool { road(at: index) != nil }

    /// The ways of the leg that starts at a point.
    func ways(at index: Int) -> LegWays? { ways.flatMap { $0.leg == road(at: index)?.id ? $0 : nil } }

    /// Nothing is asked for a leg that is no road.
    mutating func askWays(at index: Int) -> LegRequest? {
        guard let (id, _) = road(at: index) else { return nil }
        ways = LegWays(leg: id)
        return LegRequest(id: id, from: trace.spots[index].at, to: trace.spots[index + 1].at)
    }

    /// An answer for a leg nobody asks about any more changes nothing.
    mutating func take(_ found: [LegWays.Way]?, for id: Int) {
        guard ways?.leg == id, let index = trace.legs.firstIndex(where: { $0.id == id }) else { return }
        guard let found else {
            ways?.found = .nobody
            return
        }
        // One way alone is the one already drawn, or the only one there is.
        let drawn = road(at: index)?.line ?? []
        // One alone is most often the one already drawn.
        let offered = found.count == 1 && Self.isSame(found[0].line, drawn) ? [] : found
        ways?.found = .ways(offered)
        ways?.chosen = offered.firstIndex { Self.isSame($0.line, drawn) }
    }

    /// A line read back from its file differs in the last digits.
    private static func isSame(_ one: [Point], _ other: [Point]) -> Bool {
        one.count == other.count
            && zip(one, other).allSatisfy { abs($0.lat - $1.lat) < 1e-5 && abs($0.lng - $1.lng) < 1e-5 }
    }

    /// Runs the leg along one of its ways. No other leg is touched, and it can be undone.
    mutating func takeWay(_ choice: Int, at index: Int) {
        guard let offered = ways(at: index), case .ways(let all) = offered.found, all.indices.contains(choice),
            offered.chosen != choice
        else { return }
        change(select: selected) { trace, leg in
            var other = leg()
            other.way = .road(all[choice].line, seconds: all[choice].seconds)
            trace.legs[index] = other
        }
        ways?.leg = trace.legs[index].id
        ways?.chosen = choice
    }
}

extension Planner {
    /// The ways to drive one leg, off all the driver refuses. Nothing when nobody answered.
    func ways(of leg: LegRequest, options: RouteOptions) async -> [LegWays.Way]? {
        let way = [leg.from, leg.to]
        let held = avoided.inForce()
        do {
            let request = try roadLegWaysRequest(
                from: leg.from, to: leg.to, options: options,
                avoided: spotsToAvoid(own: [], kept: held.spots, way: way), streets: held.streets(near: way))
            let answer = try await held.route(held.off(request), by: service)
            let found = try await Task.detached { try roadLegWays(answer: answer) }.value
            return found.map { LegWays.Way(line: $0.line, seconds: $0.timeS) }
        } catch let trouble as RoadProblem {
            // No way around what is refused is an answer too.
            return [.noWay, .noRoad, .tooFar].contains(trouble) ? [] : nil
        } catch {
            return nil
        }
    }
}

/// The ways to drive one leg, told apart by length and time. The one picked is on the map at once.
struct LegWayRows: View {
    let offered: LegWays
    let units: Units
    let retry: () -> Void
    let pick: (Int) -> Void

    var body: some View {
        switch offered.found {
        case .asking: said(L("draw_ways_finding"))
        case .nobody:
            said(L("error_road_service"))
            Button(L("nearby_retry"), action: retry).frame(minHeight: 44)
        case .ways(let ways) where ways.isEmpty: said(L("draw_ways_none"))
        case .ways(let ways):
            ForEach(ways.indices, id: \.self) { index in
                let isChosen = offered.chosen == index
                Button {
                    pick(index)
                } label: {
                    Label(
                        L("draw_way", index + 1, about(ways[index])),
                        systemImage: isChosen ? "largecircle.fill.circle" : "circle"
                    )
                    .font(.subheadline).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
                .accessibilityAddTraits(isChosen ? .isSelected : [])
            }
        }
    }

    private func about(_ way: LegWays.Way) -> String {
        let meters = zip(way.line, way.line.dropFirst()).reduce(0) { $0 + $1.0.meters(to: $1.1) }
        return [Shown.distance(meters, units), way.seconds.map { Shown.duration($0) }].compactMap(\.self)
            .joined(separator: " · ")
    }

    private func said(_ text: String) -> some View {
        Text(text).font(.subheadline)
            .onChange(of: text, initial: true) { AccessibilityNotification.Announcement(text).post() }
    }
}
