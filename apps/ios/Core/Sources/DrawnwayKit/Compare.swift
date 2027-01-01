import DrawnwayCore
import Foundation

/// Two kept routes looked at together. Neither is changed, nor opened.
struct Comparison: Equatable {
    struct Side: Equatable {
        let kept: KeptRoute
        let file: Data
        var info: RouteInfo
        var looked = Looked()
    }

    /// What the services told of a route. Nothing where they did not, which is not zero.
    struct Looked: Equatable {
        var crossings: Int?
        var tolls: Tolls?
        var climbM: Double?

        func isMissing(crossings counted: Bool) -> Bool {
            tolls == nil || climbM == nil || (counted && crossings == nil)
        }

        /// What an earlier try told stays where this one had no answer.
        fileprivate func or(_ before: Looked) -> Looked {
            Looked(
                crossings: crossings ?? before.crossings, tolls: tolls ?? before.tolls, climbM: climbM ?? before.climbM)
        }
    }

    enum Asked: Equatable {
        case no, asking, failed
    }

    var first: Side
    var second: Side
    var asked = Asked.no

    func isMissing(crossings counted: Bool) -> Bool {
        first.looked.isMissing(crossings: counted) || second.looked.isMissing(crossings: counted)
    }

    var rows: [CompareRow] {
        [
            CompareRow(.time, first.info.timeS, second.info.timeS),
            CompareRow(.length, first.info.lengthM, second.info.lengthM),
            CompareRow(.crossings, first.looked.crossings.map(Double.init), second.looked.crossings.map(Double.init)),
            CompareRow(
                .tolls, (first.looked.tolls?.points).map(Double.init), (second.looked.tolls?.points).map(Double.init)),
            CompareRow(.climb, first.looked.climbM, second.looked.climbM),
        ].filter { $0.first != nil || $0.second != nil }
    }
}

enum Measure: Hashable {
    case time, length, crossings, tolls, climb

    /// A difference no larger than this is none worth telling.
    fileprivate var tie: Double {
        switch self {
        case .time: 60
        case .length: 100
        case .crossings, .tolls: 0
        case .climb: 10
        }
    }

    var text: String {
        switch self {
        case .time: L("compare_time")
        case .length: L("compare_length")
        case .crossings: L("compare_crossings")
        case .tolls: L("compare_tolls")
        case .climb: L("compare_climb")
        }
    }
}

struct CompareRow: Equatable {
    enum Better { case first, second, neither }

    let measure: Measure
    let first: Double?
    let second: Double?

    init(_ measure: Measure, _ first: Double?, _ second: Double?) {
        (self.measure, self.first, self.second) = (measure, first, second)
    }

    /// Less is better in all of them. What is not known is never beaten and never wins.
    var better: Better {
        guard let first, let second, abs(first - second) > measure.tie else { return .neither }
        return first < second ? .first : .second
    }
}

extension DriveModel {
    /// The routes looked at, the newest first, for one calculated between the same two ends.
    private static let twinCandidates = 30

    func compare(_ first: KeptRoute, with second: KeptRoute) async {
        guard !driving, !busy else { return }
        let mine = leaveRequest()
        do {
            var (one, other) = try await (side(first), side(second))
            guard mine == request, !driving else { return }
            // The core numbers what it follows, from one up. The map frames a line when its number changes.
            one.info.load = .max - UInt64(mine)
            other.info.load = one.info.load
            comparing = Comparison(first: one, second: other)
        } catch {
            guard mine == request else { return }
            problem = L("tool_unreadable")
        }
    }

    private func side(_ kept: KeptRoute) async throws -> Comparison.Side {
        let bytes = try await inUse(kept)
        return Comparison.Side(
            kept: kept, file: bytes, info: try await Task.detached { try routeInfo(bytes: bytes) }.value)
    }

    /// What only the services know of the two is asked for at a tap, for it sends the lines out.
    func lookUpCompared() async {
        guard let two = comparing, two.asked != .asking, settings.lookups == true else { return }
        comparing?.asked = .asking
        // One at a time: the services are asked for little at once.
        let first = await looked(up: two.first)
        let second = await looked(up: two.second)
        // The number tells one comparison of two routes from the next: a route can be changed in between.
        guard var now = comparing, now.first.info.load == two.first.info.load
        else { return }
        (now.first.looked, now.second.looked) = (first.or(now.first.looked), second.or(now.second.looked))
        now.asked = now.isMissing(crossings: settings.unlitCounts) ? .failed : .no
        comparing = now
    }

    private func looked(up side: Comparison.Side) async -> Comparison.Looked {
        Comparison.Looked(
            crossings: settings.unlitCounts ? await service.unlitCrossings(of: side.file) : nil,
            tolls: await service.tolls(along: side.info.geometry, own: settings.paidTolls.all)?.tolls,
            climbM: await service.heights(along: side.info.geometry)?.upM)
    }

    /// Opens one of the two, or neither.
    func endComparing(opening kept: KeptRoute? = nil) async {
        comparing = nil
        if let kept { await open(kept) }
    }

    /// A kept route calculated between the ends of this one, to compare it with.
    func calculatedTwin(of kept: KeptRoute) async -> KeptRoute? {
        guard let own = try? await shelf.file(of: kept.id) else { return nil }
        let others = routes.filter { $0.id != kept.id }.sorted { $0.keptAt > $1.keptAt }.prefix(Self.twinCandidates)
        for other in others {
            guard !Task.isCancelled else { return nil }
            guard let bytes = try? await shelf.file(of: other.id) else { continue }
            let isTwin = await Task.detached {
                isRoadRouteFile(bytes: bytes) && ((try? routesShareEnds(first: own, second: bytes)) ?? false)
            }.value
            if isTwin { return other }
        }
        return nil
    }
}
