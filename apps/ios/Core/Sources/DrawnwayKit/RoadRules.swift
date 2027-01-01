import DrawnwayCore
import Foundation
import Observation
import os

/// The limits of some hours, the low emission zones, the schools and the tolls along the open route. A map
/// service is asked once for a route, and its answer is kept with it.
@MainActor @Observable
final class RoadRules {
    /// What the driver did about the tolls of the open route.
    enum Asked: Equatable {
        case no, asking, failed
    }
    /// Hours and zones change seldom.
    private nonisolated static let freshFor: TimeInterval = 30 * 24 * 60 * 60
    private nonisolated static let log = Logger(subsystem: "app.drawnway", category: "rules")

    @ObservationIgnored private let core: Core
    @ObservationIgnored private let service: RoadService
    @ObservationIgnored private let folder: URL
    @ObservationIgnored private let now: () -> UInt64
    /// What the driver paid at tolls: it goes before the prices of the map.
    @ObservationIgnored private let paid: () -> [OwnToll]
    /// The tolls of a route, by what is read of every route or asked for at a tap, and the answer they are of.
    private var found: (load: UInt64, answer: Data, tolls: Tolls)?
    private var passes: (load: UInt64, line: [Point], answer: Data, tolls: Tolls)?
    private(set) var asked = Asked.no
    @ObservationIgnored private var tap: Task<Void, Never>?
    /// The prices worked out again.
    @ObservationIgnored private var pricing: Task<Void, Never>?
    /// The route whose rules the core holds, and the one they are being looked for.
    @ObservationIgnored private var known: UInt64?
    /// The answer about that route while it is not kept: a calculated route is kept only when it is driven.
    @ObservationIgnored private var unkept: Data?
    @ObservationIgnored private var key: String?
    @ObservationIgnored private var looking: UInt64?
    @ObservationIgnored private var work: Task<Void, Never>?

    init(
        core: Core, service: RoadService, folder: URL, paid: @escaping () -> [OwnToll], now: @escaping () -> UInt64
    ) {
        (self.core, self.service, self.folder, self.paid, self.now) = (core, service, folder, paid, now)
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
    func ended() async {
        await work?.value
        await tap?.value
        await pricing?.value
    }

    // MARK: Tolls

    /// The ones asked for at a tap tell the motorway passes too.
    func tolls(of load: UInt64) -> Tolls? {
        passes?.load == load ? passes?.tolls : found?.load == load ? found?.tolls : nil
    }

    func knowsPasses(of load: UInt64?) -> Bool { load != nil && passes?.load == load }

    /// The driver asks for the tolls of a route.
    func askTolls(_ route: RouteInfo) {
        guard asked != .asking else { return }
        asked = .asking
        let (line, own, service) = (route.geometry, paid(), service)
        tap = Task { [weak self] in
            let answer = await service.tolls(along: line, own: own)
            guard let self, !Task.isCancelled else { return }
            asked = answer == nil ? .failed : .no
            guard let (answer, tolls) = answer else { return }
            passes = (route.load, line, answer, tolls)
            // A price was set right while the answer was on its way.
            if paid() != own { price(route.load) }
        }
    }

    /// Another route is on the screen: nobody waits for the tolls of the one before.
    func routeChanged() {
        tap?.cancel()
        asked = .no
    }

    /// The prices again, after the driver set one right.
    func price(_ load: UInt64) {
        let own = paid()
        let (found, passes, before) = (found, passes, pricing)
        before?.cancel()
        pricing = Task { [weak self] in
            // One after the other: the prices set last are the ones the core is to end with.
            await before?.value
            guard !Task.isCancelled else { return }
            if let found, found.load == load { await self?.priceAgain(found) }
            guard !Task.isCancelled, let passes, passes.load == load else { return }
            let tolls = await Task.detached {
                try? tollsAlong(line: passes.line, answer: passes.answer, own: own)
            }.value
            guard let self, !Task.isCancelled, let tolls, self.passes?.load == load else { return }
            self.passes = (load, passes.line, passes.answer, tolls)
        }
    }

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
        let (core, own, now) = (core, paid(), now())
        let read = try? await service.roads(query) { answer in
            await Task.detached {
                (try? core.setRoadRules(load: load, answer: answer, own: own, nowMs: now)).map { (answer, $0.tolls) }
            }.value
        }
        if let (fresh, tolls) = read {
            if !Task.isCancelled { found = (load, fresh, tolls) }
            if !Task.isCancelled { if let file { keep(fresh, in: file) } else { unkept = fresh } }
            if !Task.isCancelled, paid() != own { _ = await take(load, fresh) }
            return true
        }
        // Old rules are better than none, and are asked for again later.
        if let old, !Task.isCancelled { _ = await take(load, old.answer) }
        return false
    }

    private func priceAgain(_ old: (load: UInt64, answer: Data, tolls: Tolls)) async {
        guard let tolls = await tellCore(old.load, old.answer), !Task.isCancelled, found?.load == old.load else {
            // Another route was looked up meanwhile: what is known of it stays.
            return
        }
        found = (old.load, old.answer, tolls)
    }

    private func take(_ load: UInt64, _ answer: Data) async -> Bool {
        guard let tolls = await tellCore(load, answer) else { return false }
        if !Task.isCancelled { found = (load, answer, tolls) }
        return true
    }

    private func tellCore(_ load: UInt64, _ answer: Data) async -> Tolls? {
        let (core, own, now) = (core, paid(), now())
        return await Task.detached {
            try? core.setRoadRules(load: load, answer: answer, own: own, nowMs: now).tolls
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
            settings.roadLimits || settings.isOn(.schools) || settings.isOn(.lowEmission) || settings.isOn(.tolls)
        else { return rules.stop() }
        let key = route.corrected ? nil : route.sameKept.map { RoadRules.key($0.id, reversed: route.reversed) }
        // Whether the line may be driven at all comes first.
        rules.find(route.info.load, key: key) { [weak self] in await self?.looked() }
    }
}
