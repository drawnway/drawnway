import DrawnwayCore
import Foundation
import os

/// The speed limits, rough surfaces and junctions along a route. The service is asked once for a
/// route, and what the core made of its answer is kept, so the route has them with no network.
struct RoadLimits: Sendable {
    let core: Core
    let service: RoadService
    let shelf: RouteShelf
    let now: @Sendable () -> UInt64

    private static let log = Logger(subsystem: "app.drawnway", category: "limits")

    /// Gives the core the limits of the route of a `load`, and returns what to keep of them. Nothing
    /// when they could not be had.
    func find(_ load: UInt64, kept route: KeptRoute?, reversed: Bool, corrected: Bool) async -> Data? {
        if let route, let old = await shelf.limits(of: route.id, reversed: reversed, corrected: corrected),
            await restored(load, old)
        {
            return old
        }
        guard let answer = await answer(load), !Task.isCancelled else { return nil }
        do {
            return try await Task.detached { try core.takeRoadLimits(load: load, answer: answer, nowMs: now()) }.value
        } catch {
            Self.log.error("The limits cannot be read")
            return nil
        }
    }

    private func restored(_ load: UInt64, _ kept: Data) async -> Bool {
        let whole = try? await Task.detached { try core.restoreRoadLimits(load: load, kept: kept, nowMs: now()) }.value
        return whole == true
    }

    /// A long line is asked about in pieces. One with no answer is no answer about the line.
    private func answer(_ load: UInt64) async -> Data? {
        guard let requests = core.roadLimitsRequests(load: load), !requests.isEmpty else { return nil }
        var answers: [Data] = []
        for request in requests {
            guard let answer = try? await service.match(request) else { return nil }
            answers.append(answer)
        }
        if answers.count == 1 { return answers.first }
        let pieces = answers
        return try? await Task.detached { try joinedAnswers(answers: pieces) }.value
    }
}
