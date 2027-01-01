import DrawnwayCore
import Foundation
import Observation
import os

/// What a list is of.
enum NearbyTarget: String, CaseIterable, Identifiable, Sendable {
    case fuel, charging, parking, food
    /// Rest areas and toilets.
    case rest
    /// The car parks at the end of the route, not those along it.
    case destination

    var id: Self { self }

    /// What the core calls it. It asks for rest stops in a way of their own.
    fileprivate var kind: NearbyKind? {
        switch self {
        case .fuel: .fuel
        case .charging: .charging
        case .parking, .destination: .parking
        case .food: .food
        case .rest: nil
        }
    }

    var title: String {
        switch self {
        case .fuel: L("nearby_fuel")
        case .charging: L("nearby_charging")
        case .parking: L("nearby_parking")
        case .food: L("nearby_food")
        case .rest: L("rest_ahead")
        case .destination: L("nearby_destination")
        }
    }

    var symbol: String {
        switch self {
        case .fuel: "fuelpump.fill"
        case .charging: "bolt.car.fill"
        case .parking, .destination: "parkingsign"
        case .food: "fork.knife"
        case .rest: "cup.and.saucer.fill"
        }
    }
}

/// The places beside the open route, and the car parks at its end. A map service is asked only when the
/// driver asks, and its answer is kept for a week.
@MainActor @Observable
final class Nearby {
    struct Found: Equatable, Sendable {
        let places: [NearbyPlace]
        /// Whether those whose hours were understood are open. The others have no entry.
        let open: [Point: Bool]

        init(places: [NearbyPlace], open: [Point: Bool]) { (self.places, self.open) = (places, open) }

        init(rest stops: [RestStop]) {
            places = stops.map { stop in
                NearbyPlace(
                    name: stop.name ?? stop.kind.text, kind: .parking, position: stop.position,
                    distanceM: stop.distanceM, offM: 0, fee: nil, parking: nil, capacity: nil, charger: nil)
            }
            let known = stops.compactMap { stop in
                switch stop.open {
                case .open: (stop.position, true)
                case .closed: (stop.position, false)
                case .unknown: nil
                }
            }
            open = Dictionary(known) { first, _ in first }
        }
    }

    enum Stage: Equatable {
        case choosing, asking, failed
        case found(Found)
    }

    /// What a list is asked about.
    struct Ask: Sendable {
        let target: NearbyTarget
        let load: UInt64
        let lengthM: Double
        /// How far along the route the driver is.
        let fromM: Double
        /// Where the route leads to, when it leads to a place.
        let end: Point?
        /// What its answer is kept under. Nothing for a line that is not in the library.
        let key: String?
        /// What a charger must offer. Nothing with no electric car.
        var needs: ChargerNeeds?
    }

    /// The route all of this is about.
    private(set) var load: UInt64?
    private(set) var target: NearbyTarget?
    /// What a charger was to offer.
    @ObservationIgnored private(set) var needs: ChargerNeeds?
    private(set) var stage = Stage.choosing
    /// The place picked from the list, shown on the map.
    private(set) var pin: NearbyPlace?

    @ObservationIgnored private let core: Core
    @ObservationIgnored private let service: RoadService
    @ObservationIgnored private let folder: URL
    /// How often a route was let go: a list asked for before then may be of it.
    @ObservationIgnored private var forgotten = 0
    @ObservationIgnored private var work: Task<Void, Never>?

    private nonisolated static let freshFor: TimeInterval = 7 * 24 * 60 * 60
    private nonisolated static let log = Logger(subsystem: "app.drawnway", category: "nearby")

    init(core: Core, service: RoadService, folder: URL) {
        self.core = core
        self.service = service
        self.folder = folder
    }

    /// Offers what there is to look for.
    func offer(on load: UInt64) {
        close()
        self.load = load
    }

    func close() {
        work?.cancel()
        work = nil
        load = nil
        target = nil
        stage = .choosing
        pin = nil
    }

    func show(_ place: NearbyPlace) { pin = place }
    func unpin() { pin = nil }

    func look(for ask: Ask, at now: Date) {
        if stage == .asking, load == ask.load, target == ask.target, needs == ask.needs { return }
        offer(on: ask.load)
        (target, needs) = (ask.target, ask.needs)
        stage = .asking
        work = Task { [weak self] in
            let found = await self?.find(ask, now)
            guard !Task.isCancelled, let self else { return }
            stage = found.map(Stage.found) ?? .failed
        }
    }

    /// For the tests.
    func ended() async { await work?.value }

    /// Nothing when the list could not be had.
    private func find(_ ask: Ask, _ now: Date) async -> Found? {
        let gone = forgotten
        let file = ask.key.map { folder.appending(path: "\($0).\(ask.target.rawValue)") }
        if let file, let old = await Self.kept(file, now), ask.target == .destination || Self.serves(old.fromM, ask),
            let found = await Self.read(core, old.answer, ask, now)
        {
            return found
        }
        let core = core
        let query = await Task.detached {
            switch (ask.target, ask.target.kind) {
            case (.destination, _): ask.end.flatMap { parkingQuery(destination: $0) }
            case (_, let kind?): core.nearbyQuery(kind: kind, fromM: ask.fromM)
            case (_, nil): core.restQuery(fromM: ask.fromM)
            }
        }.value
        guard let query, !Task.isCancelled else { return nil }
        let told = try? await service.roads(query) { answer in
            await Self.read(core, answer, ask, now).map { (answer, $0) }
        }
        if let (answer, found) = told {
            if let file, gone == forgotten {
                await Self.keep(answer, from: ask.fromM, in: file, now)
                // The route can have been changed while it was written.
                if gone != forgotten { try? FileManager.default.removeItem(at: file) }
            }
            return found
        }
        // The place search knows fewer car parks, and not what they cost. So it is not kept.
        guard ask.target == .destination, let end = ask.end, !Task.isCancelled,
            let searched = try? await service.parking(around: end)
        else { return nil }
        return await Self.read(core, searched, ask, now)
    }

    private nonisolated static func serves(_ askedFromM: Double, _ ask: Ask) -> Bool {
        nearbyStillCovers(askedFromM: askedFromM, fromM: ask.fromM, lengthM: ask.lengthM)
    }

    private nonisolated static func read(_ core: Core, _ answer: Data, _ ask: Ask, _ now: Date) async -> Found? {
        await Task.detached {
            let here = Calendar(identifier: .gregorian).dateComponents([.weekday, .hour, .minute], from: now)
            // Opening hours count the days from Monday.
            let day = UInt8(((here.weekday ?? 1) + 5) % 7)
            let minute = UInt16((here.hour ?? 0) * 60 + (here.minute ?? 0))
            let places: [NearbyPlace]?
            if ask.target == .destination {
                places = ask.end.flatMap { try? parkingPlaces(answer: answer, destination: $0) }
            } else if let kind = ask.target.kind {
                places = (try? core.nearbyPlaces(answer: answer, kind: kind, fromM: ask.fromM)).map { all in
                    guard let needs = ask.needs else { return all }
                    return all.filter { $0.charger.map { chargerFits(charger: $0, needs: needs) } ?? true }
                }
            } else {
                return (try? core.restStops(answer: answer, fromM: ask.fromM, weekday: day, minute: minute))
                    .map(Found.init(rest:))
            }
            guard let places else { return nil }
            let hours = (try? placesOpen(answer: answer, weekday: day, minute: minute)) ?? []
            return Found(places: places, open: Dictionary(hours.map { ($0.position, $0.open) }) { first, _ in first })
        }.value
    }

    // MARK: On the phone

    /// The first line says where along the route it was asked from. The answer follows.
    private nonisolated static func kept(_ file: URL, _ now: Date) async -> (fromM: Double, answer: Data)? {
        await Task.detached {
            guard isFresh(file, now), let all = try? Data(contentsOf: file),
                let end = all.firstIndex(of: UInt8(ascii: "\n")),
                let from = Double(String(decoding: all[..<end], as: UTF8.self))
            else { return nil }
            return (from, Data(all[all.index(after: end)...]))
        }.value
    }

    private nonisolated static func keep(_ answer: Data, from: Double, in file: URL, _ now: Date) async {
        await Task.detached {
            let files = FileManager.default
            let folder = file.deletingLastPathComponent()
            do {
                try files.createDirectory(at: folder, withIntermediateDirectories: true)
                for old in try files.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
                where !isFresh(old, now) {
                    try files.removeItem(at: old)
                }
                try (Data("\(from)\n".utf8) + answer).write(to: file, options: .atomic)
                try files.setAttributes([.modificationDate: now], ofItemAtPath: file.path)
            } catch {
                log.error("A list cannot be kept: \(error)")
            }
        }.value
    }

    private nonisolated static func isFresh(_ file: URL, _ now: Date) -> Bool {
        let values = try? file.resourceValues(forKeys: [.contentModificationDateKey])
        return values?.contentModificationDate.map { now.timeIntervalSince($0) < freshFor } ?? false
    }

    /// The route is gone, and so is what was found beside it.
    func forget(_ id: UUID) {
        forgotten += 1
        for back in ["", "-back"] {
            for target in NearbyTarget.allCases {
                try? FileManager.default.removeItem(
                    at: folder.appending(path: "\(id.uuidString)\(back).\(target.rawValue)"))
            }
        }
    }
}

extension DriveModel {
    /// What is beside the open route, and never of another one.
    var shownNearby: Nearby? { route.flatMap { nearby.load == $0.info.load ? nearby : nil } }

    /// The place the route leads to. A line that was drawn or brought leads nowhere in particular.
    private var end: Point? {
        guard let route else { return nil }
        if route.calculated, let plan { return plan.place.point }
        guard let kept = route.kept, kept.searched != nil, !route.reversed else { return nil }
        return kept.parksFor?.point ?? route.info.geometry.last
    }

    /// Who looks for parking on the way to a place wants it there.
    var nearbyTargets: [NearbyTarget] { [.fuel, .charging, end == nil ? .parking : .destination, .food, .rest] }

    func offerNearby() {
        if let load = route?.info.load { nearby.offer(on: load) }
    }

    func lookNearby(for target: NearbyTarget) {
        guard let route else { return }
        let along = driving ? max(0, route.info.lengthM - (drive?.remainingM ?? route.info.lengthM)) : 0
        let key: String? =
            if target == .destination {
                end.map { String(format: "%.5f,%.5f", locale: Locale(identifier: "en_US_POSIX"), $0.lat, $0.lng) }
            } else if route.corrected || target == .rest {
                nil
            } else {
                route.sameKept.map { "\($0.id.uuidString)\(route.reversed ? "-back" : "")" }
            }
        nearby.look(
            for: Nearby.Ask(
                target: target, load: route.info.load, lengthM: route.info.lengthM, fromM: along, end: end, key: key,
                needs: target == .charging ? chargerNeeds : nil),
            at: clock())
    }

    private var chargerNeeds: ChargerNeeds? { settings.electricCar.on ? settings.electricCar.needs : nil }

    /// A list of chargers is of those the car can use.
    func chargersWantedChanged() {
        guard let shownNearby, shownNearby.target == .charging, shownNearby.stage != .choosing,
            shownNearby.needs != chargerNeeds
        else { return }
        lookNearby(for: .charging)
    }

    /// The place picked and, for a car park, where the driver walks to.
    var pinned: [Point] {
        guard let pin = shownNearby?.pin else {
            // With nothing else on the map, where the tracker saw the vehicle.
            return route == nil && !driving ? [tracker.car?.point].compactMap(\.self) : []
        }
        return [pin.position] + (nearby.target == .destination ? [end].compactMap(\.self) : [])
    }

    /// Whether the end of the trip can be moved. A line that was drawn or brought is never changed.
    var mayPark: Bool { !driving && route?.calculated == true && plan != nil }
}

extension RestKind {
    fileprivate var text: String {
        switch self {
        case .restArea: L("rest_area")
        case .toilets: L("rest_toilets")
        }
    }
}

extension NearbyPlace {
    func found(named name: String) -> FoundPlace {
        FoundPlace(name: name, detail: "", point: position, awayM: nil, isStreet: false, approximate: false)
    }
}
