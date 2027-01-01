import DrawnwayCore
import Foundation
import os

/// The limits of some hours, the low emission zones, the schools and the tolls along the open route. A map
/// service is asked once for a route, and its answer is kept with it.
@MainActor
final class RoadRules {
    /// Hours and zones change seldom.
    private nonisolated static let freshFor: TimeInterval = 30 * 24 * 60 * 60
    private nonisolated static let log = Logger(subsystem: "app.drawnway", category: "rules")

    private let core: Core
    private let service: RoadService
    private let folder: URL
    private let now: () -> UInt64
    /// The route whose rules the core holds, and the one they are being looked for.
    private var known: UInt64?
    /// The answer about that route while it is not kept: a calculated route is kept only when it is driven.
    private var unkept: Data?
    private var key: String?
    private var looking: UInt64?
    private var work: Task<Void, Never>?

    init(core: Core, service: RoadService, folder: URL, now: @escaping () -> UInt64) {
        (self.core, self.service, self.folder, self.now) = (core, service, folder, now)
    }

    /// Called again, it asks only where there was no answer yet. What comes `first` has the map service before it.
    func find(_ load: UInt64, key: String?, first: @escaping () async -> Void) {
        self.key = key
        guard known != load, looking != load else { return keepLate() }
        unkept = nil
        work?.cancel()
        looking = load
        work = Task { [weak self] in
            let found = await self?.look(load, key, first) ?? false
            guard let self, !Task.isCancelled else { return }
            looking = nil
            if found { known = load }
            keepLate()
        }
    }

    private func keepLate() {
        guard looking == nil, let unkept, let key else { return }
        keep(unkept, in: folder.appending(path: key))
        self.unkept = nil
    }

    func stop() {
        work?.cancel()
        looking = nil
    }

    /// For the tests.
    func ended() async { await work?.value }

    func forget(_ id: UUID) {
        for key in [Self.key(id, reversed: false), Self.key(id, reversed: true)] {
            try? FileManager.default.removeItem(at: folder.appending(path: key))
        }
    }

    static func key(_ id: UUID, reversed: Bool) -> String { "\(id.uuidString)\(reversed ? "-back" : "").json" }

    private func look(_ load: UInt64, _ key: String?, _ first: () async -> Void) async -> Bool {
        let file = key.map { folder.appending(path: $0) }
        let old = file.flatMap(Self.kept)
        if let old, old.fresh, await take(load, old.answer) { return true }
        await first()
        guard !Task.isCancelled, let query = core.roadRulesQuery(load: load) else { return false }
        let (core, now) = (core, now())
        let fresh = try? await service.roads(query) { answer in
            await Task.detached {
                (try? core.setRoadRules(load: load, answer: answer, own: [], nowMs: now)).map { _ in answer }
            }.value
        }
        if let fresh {
            if !Task.isCancelled { if let file { keep(fresh, in: file) } else { unkept = fresh } }
            return true
        }
        // Old rules are better than none, and are asked for again later.
        if let old, !Task.isCancelled { _ = await take(load, old.answer) }
        return false
    }

    private func take(_ load: UInt64, _ answer: Data) async -> Bool {
        let (core, now) = (core, now())
        return await Task.detached {
            (try? core.setRoadRules(load: load, answer: answer, own: [], nowMs: now)) != nil
        }.value
    }

    private static func kept(_ file: URL) -> (answer: Data, fresh: Bool)? {
        guard let answer = try? Data(contentsOf: file) else { return nil }
        let written = try? file.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
        return (answer, written.map { abs($0.timeIntervalSinceNow) < freshFor } ?? false)
    }

    private func keep(_ answer: Data, in file: URL) {
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try answer.write(to: file, options: .atomic)
        } catch {
            Self.log.error("The rules of a route cannot be kept")
        }
    }
}

extension DriveModel {
    /// Asks for the rules of the open route, when the driver lets the app look things up and wants to hear of them.
    func findRules() {
        guard let route, settings.lookups == true,
            settings.roadLimits || settings.isOn(.schools) || settings.isOn(.lowEmission)
        else { return rules.stop() }
        let key = route.corrected ? nil : route.sameKept.map { RoadRules.key($0.id, reversed: route.reversed) }
        // Whether the line may be driven at all comes first.
        rules.find(route.info.load, key: key) { [weak self] in await self?.looked() }
    }
}
