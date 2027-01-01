import DrawnwayCore
import Foundation

/// Two kept routes looked at together. Neither is changed, nor opened.
struct Comparison: Equatable {
    struct Side: Equatable {
        let kept: KeptRoute
        var info: RouteInfo
    }

    let first: Side
    let second: Side

    var rows: [CompareRow] {
        [
            CompareRow(.time, first.info.timeS, second.info.timeS),
            CompareRow(.length, first.info.lengthM, second.info.lengthM),
        ].filter { $0.first != nil || $0.second != nil }
    }
}

enum Measure: Hashable {
    case time, length

    /// A difference no larger than this is none worth telling.
    fileprivate var tie: Double {
        switch self {
        case .time: 60
        case .length: 100
        }
    }

    var text: String {
        switch self {
        case .time: L("compare_time")
        case .length: L("compare_length")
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
        return Comparison.Side(kept: kept, info: try await Task.detached { try routeInfo(bytes: bytes) }.value)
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
