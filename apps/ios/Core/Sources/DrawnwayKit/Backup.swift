import DrawnwayCore
import Foundation
import OSLog

/// How much of a part of a backup was put back.
enum Restored {
    case none, some, all
}

enum BackupTrouble: Error, Equatable {
    /// It cannot be read, holds nothing, or was made by a newer version.
    case unusable
    /// It is encrypted, and the recovery code opens it.
    case sealed
    /// It holds more than this phone can have in memory at once.
    case tooLarge
}

/// What came of a backup that was put back.
struct RestoredBackup: Equatable {
    /// Whether everything that matters to the driver came back.
    let whole: Bool
    /// Whether nothing would be lost if this phone wrote its own backup over this one.
    let replaceable: Bool
}

/// The names of the parts of a backup. They are the ones of the Android app, which passes over those it does not
/// know.
private enum Part {
    static let settings = "settings.tsv"
    static let marks = "marks.tsv"
    static let places = "places.tsv"
    static let refused = "refused.txt"
    static let trips = "trips.tsv"
    static let ownAlerts = "own-alerts.gpx"
    static let names = "routes.tsv"
    static let folders = "folders.tsv"
    static let plans = "plans.tsv"
    /// Of the iPhone only: the ways around made for a route, and what is driven as it was drawn.
    static let beside = "beside.json"
    /// Of the Android app only, and not read here: what it was answered about its routes.
    static let answers = "answers.tsv"
    static let routes = "routes/"
    static let voices = "voices/"

    static let mostRoutes = 500
    static let mostVoices = 50
    /// Kept free for the tables. The ways around of the routes take their room as the routes do.
    static let tablesBytes = 4 * 1024 * 1024
    /// The Android app reads no part it does not know that is larger than a route may be.
    static let besideBytes = RouteShelf.mostBytes
}

/// What is kept beside a route of a backup, which calls the route by its number.
private struct BesideRoute: Codable {
    let route: Int
    let reversed: Bool
    let beside: Beside
}

struct MadeBackup: Sendable {
    let bytes: Data
    /// Whether all the routes and voices found room.
    let whole: Bool
}

extension DriveModel {
    private static let backupLog = Logger(subsystem: "app.drawnway", category: "backup")

    /// Everything the driver chose, saved and brought, in one file the Android app opens too.
    func backup() async throws -> MadeBackup {
        var parts = [BackupPart(name: Part.settings, bytes: BackupTable.written(settings.backup))]
        parts += lists
        // Oldest first: restored in this order, the newest is on top again.
        let kept = Array(routes.prefix(Part.mostRoutes).reversed())
        parts.append(
            BackupPart(
                name: Part.names,
                bytes: BackupTable.written(kept.enumerated().map { ("\($0.offset)", $0.element.name) })))
        let folders = kept.enumerated().compactMap { number, route in
            route.folder.map { ("\(number)", "\($0.stage.map(String.init) ?? "")\t\(BackupTable.clean($0.name))") }
        }
        if !folders.isEmpty { parts.append(BackupPart(name: Part.folders, bytes: BackupTable.written(folders))) }

        var room = Int(maxBackupBytes()) - Part.tablesBytes
        var numbers: [UUID: Int] = [:]
        var besides: [Data] = []
        var besidesRoom = Part.besideBytes - 2
        let writer = JSONEncoder()
        // The same content gives the same bytes, or an unchanged backup would be sent again.
        writer.outputFormatting = .sortedKeys
        for (number, route) in kept.enumerated() {
            try Task.checkCancellation()
            // A file that is gone or has no room is left out, and the driver is told.
            guard let bytes = try? await shelf.file(of: route.id), bytes.count <= room else { continue }
            parts.append(BackupPart(name: "\(Part.routes)\(number)", bytes: bytes))
            room -= bytes.count
            numbers[route.id] = number
            for reversed in [false, true] {
                let beside = await shelf.beside(route.id, reversed: reversed)
                // Losing one costs the driver another question, and no route.
                guard beside != Beside(),
                    let written = try? writer.encode(BesideRoute(route: number, reversed: reversed, beside: beside)),
                    written.count + 1 <= min(room, besidesRoom)
                else { continue }
                besides.append(written)
                room -= written.count + 1
                besidesRoom -= written.count + 1
            }
        }
        if let plans = plans(numbers) { parts.append(BackupPart(name: Part.plans, bytes: plans)) }
        if !besides.isEmpty {
            parts.append(
                BackupPart(
                    name: Part.beside,
                    bytes: Data("[".utf8) + besides.joined(separator: Data(",".utf8)) + Data("]".utf8)))
        }

        var voices = 0
        for pack in packs.all.prefix(Part.mostVoices) {
            try Task.checkCancellation()
            guard let bytes = try? await Task.detached(operation: { try pack.archive() }).value, bytes.count <= room
            else { continue }
            // The Android app takes names in small letters only.
            parts.append(BackupPart(name: "\(Part.voices)\(pack.id.lowercased())", bytes: bytes))
            room -= bytes.count
            voices += 1
        }
        let (all, whole) = (parts, numbers.count == routes.count && voices == packs.all.count)
        return MadeBackup(bytes: try await Task.detached { try writeBackup(parts: all) }.value, whole: whole)
    }

    /// The places, what is never driven through, the trips and the driver's own alerts.
    private var lists: [BackupPart] {
        var parts: [BackupPart] = []
        func add(_ name: String, _ bytes: Data) { parts.append(BackupPart(name: name, bytes: bytes)) }
        if !saved.all.isEmpty {
            let marks = saved.all.compactMap { place in place.mark.map { ($0.rawValue, place.id.uuidString) } }
            if !marks.isEmpty { add(Part.marks, BackupTable.written(marks)) }
            let places = saved.all.map { place in
                "\(place.id.uuidString)\t\(place.lat)\t\(place.lng)\t\(BackupTable.clean(place.name))"
            }
            add(Part.places, Data(places.joined(separator: "\n").utf8))
        }
        if !avoided.entries.isEmpty, let list = try? writeRefused(entries: avoided.entries) { add(Part.refused, list) }
        if !trips.trips.isEmpty {
            add(Part.trips, Data(trips.trips.map { "\($0.line)\n" }.joined().utf8))
        }
        if !ownAlerts.all.isEmpty { add(Part.ownAlerts, ownAlerts.gpx) }
        return parts
    }

    /// The drives planned, with the number of a route in the place of its id.
    private func plans(_ numbers: [UUID: Int]) -> Data? {
        let lines = planned.all.compactMap { plan -> String? in
            let goal: String
            switch plan.goal {
            case .place(let lat, let lng): goal = "\(lat)\t\(lng)\t"
            case .route(let id):
                guard let number = numbers[id] else { return nil }
                goal = "\t\t\(number)"
            }
            return [
                plan.id.uuidString, "\(Int64(plan.time.timeIntervalSince1970 * 1000))", "\(plan.arrives)",
                "\(Int(plan.driveS))", goal, BackupTable.clean(plan.title),
            ].joined(separator: "\t") + "\n"
        }
        return lines.isEmpty ? nil : Data(lines.joined().utf8)
    }

    /// Brings back what a backup holds, and returns whether that was all of it. What is here stays: the routes and
    /// the places of the backup are added to it, and only the choices are taken over.
    @discardableResult
    func restore(_ archive: Data) async throws -> RestoredBackup {
        if BackupSeal.isSealed(archive) { throw BackupTrouble.sealed }
        // Read to its end before anything changes: of a damaged file nothing is restored.
        let parts: [BackupPart]
        do {
            parts = try await Task.detached { try readBackup(archive: archive) }.value
        } catch BackupProblem.TooLarge {
            throw BackupTrouble.tooLarge
        } catch {
            throw BackupTrouble.unusable
        }
        let found = Dictionary(parts.map { ($0.name, $0.bytes) }) { first, _ in first }
        let choices = found[Part.settings].map(BackupTable.read)
        if let choices, !Settings.canRestore(choices) { throw BackupTrouble.unusable }

        var outcomes: [Restored] = []
        if let choices {
            settings.restore(choices)
            outcomes.append(.all)
        }
        outcomes += restoreLists(found)
        let (routes, numbers) = await restoreRoutes(found)
        outcomes += routes
        if let plans = found[Part.plans] { outcomes += await restorePlans(plans, numbers) }
        if let beside = found[Part.beside] { await restoreBeside(beside, numbers, of: found[Part.refused]) }
        for part in parts where part.name.hasPrefix(Part.voices) {
            let id = String(part.name.dropFirst(Part.voices.count))
            outcomes.append(await packs.restore(part.bytes, id: id) ? .all : .none)
        }
        await refresh()
        guard outcomes.contains(where: { $0 != .none }) else { throw BackupTrouble.unusable }
        let whole = outcomes.allSatisfy { $0 == .all }
        return RestoredBackup(whole: whole, replaceable: whole && found[Part.answers] == nil)
    }

    private func restoreLists(_ found: [String: Data]) -> [Restored] {
        var outcomes: [Restored] = []
        if let places = found[Part.places] {
            let marks = found[Part.marks].map(BackupTable.read) ?? [:]
            outcomes.append(saved.restore(SavedPlace.read(places, marks: marks)))
        }
        if let refused = found[Part.refused] {
            outcomes.append((try? readRefused(kept: refused)).map(avoided.restore) ?? .none)
        }
        if let lines = found[Part.trips] {
            outcomes.append(trips.restore(BackupTable.lines(lines).compactMap(TripEntry.init(line:))))
        }
        if let marks = found[Part.ownAlerts] { outcomes.append(ownAlerts.add(from: marks) ? .all : .none) }
        return outcomes
    }

    /// Adds the routes, and tells which one here each number of the backup stands for.
    private func restoreRoutes(_ found: [String: Data]) async -> ([Restored], [Int: UUID]) {
        let names = found[Part.names].map(BackupTable.read) ?? [:]
        let folders = found[Part.folders].map(BackupTable.read) ?? [:]
        var outcomes: [Restored] = []
        var ids: [Int: UUID] = [:]
        for number in 0..<Part.mostRoutes {
            guard let bytes = found["\(Part.routes)\(number)"] else { continue }
            do {
                // Looked at, not loaded: the route the driver has open stays.
                let info = try await Task.detached { try routeInfo(bytes: bytes) }.value
                let name = names["\(number)"].flatMap([KeptRoute].cleanName) ?? L("unnamed_route")
                let (kept, isNew) = try await shelf.bring(bytes, name: name, info: info)
                ids[number] = kept.id
                if isNew, let folder = folders["\(number)"].flatMap(InFolder.init(backup:)) {
                    try await shelf.arrange { routes in
                        routes.map { route in
                            var route = route
                            if route.id == kept.id { route.folder = folder }
                            return route
                        }
                    }
                }
                outcomes.append(.all)
            } catch {
                Self.backupLog.error("A route of the backup was not kept")
                outcomes.append(.none)
            }
        }
        return (outcomes, ids)
    }

    private func restorePlans(_ bytes: Data, _ ids: [Int: UUID]) async -> [Restored] {
        let told = await planned.reminders.isAllowed()
        return BackupTable.lines(bytes).compactMap { PlannedDrive(line: $0, routes: ids) }
            // One whose time has passed is no part that failed, nor one that is here already.
            .filter { plan in plan.leaveAt > planned.clock() && !planned.all.contains { $0.id == plan.id } }
            .map { plan in
                do {
                    try planned.add(plan, told: told)
                    return .all
                } catch {
                    return .none
                }
            }
    }

    /// Losing any of this costs the driver one more question, so that nothing is said of it.
    private func restoreBeside(_ bytes: Data, _ ids: [Int: UUID], of refused: Data?) async {
        guard let besides = try? JSONDecoder().decode([BesideRoute].self, from: bytes) else { return }
        // The list of avoided places may have other numbers here.
        let before = refused.flatMap { try? readRefused(kept: $0) } ?? []
        let numbers = before.reduce(into: [UInt32: UInt32]()) { numbers, entry in
            numbers[entry.id] = avoided.entries.first { $0.place == entry.place }?.id
        }
        for one in besides {
            guard let id = ids[one.route], await shelf.beside(id, reversed: one.reversed) == Beside() else { continue }
            await shelf.keep(beside: one.beside.renumbered(numbers), of: id, reversed: one.reversed)
        }
    }
}

extension InFolder {
    /// As a backup writes it: the stage, if it has one, a tab and the name.
    fileprivate init?(backup text: String) {
        let fields = text.split(separator: "\t", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
        guard fields.count == 2, let name = [KeptRoute].cleanName(fields[1]) else { return nil }
        self.init(name: name, stage: Int(fields[0]))
    }
}

extension SavedPlace {
    /// The places of a backup. A line that is no place on Earth is left out.
    fileprivate static func read(_ bytes: Data, marks: [String: String]) -> [SavedPlace] {
        BackupTable.lines(bytes).compactMap { line in
            let fields = line.split(separator: "\t", maxSplits: 3, omittingEmptySubsequences: false).map(String.init)
            guard fields.count == 4, let point = Point(north: fields[1], east: fields[2]) else { return nil }
            return SavedPlace(
                id: UUID(uuidString: fields[0]) ?? UUID(),
                name: fields[3].isEmpty ? point.text : String(fields[3].prefix(SavedPlaces.longestName)),
                lat: point.lat, lng: point.lng, mark: PlaceMark.allCases.first { marks[$0.rawValue] == fields[0] })
        }
    }
}

extension Point {
    fileprivate init?(north: String, east: String) {
        guard let lat = Double(north), let lng = Double(east), (-90...90).contains(lat), (-180...180).contains(lng)
        else { return nil }
        self.init(lat: lat, lng: lng)
    }
}

extension TripEntry {
    private static let longestName = 80

    /// The two figures that came later stand after the name, and only when there are any.
    fileprivate var line: String {
        let later =
            overLimitS == nil && costPerKmMicros == nil
            ? [] : [overLimitS.map { "\($0)" } ?? "", costPerKmMicros.map { "\($0)" } ?? ""]
        let fields = [
            "\(Int64(endedAt.timeIntervalSince1970 * 1000))", "\(distanceM)", "\(durationS)", "\(arrived)",
            BackupTable.clean(String((name ?? "").prefix(Self.longestName))),
        ]
        return (fields + later).joined(separator: "\t")
    }

    fileprivate init?(line: String) {
        let fields = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
        guard fields.count == 5 || fields.count == 7, let ended = Int64(fields[0]),
            let meters = Double(fields[1]), meters.isFinite, meters >= 0,
            let seconds = Double(fields[2]), seconds.isFinite, seconds >= 0
        else { return nil }
        let cost = fields.count == 7 ? Int64(fields[6]).flatMap { Costs.perKmMicros.contains($0) ? $0 : nil } : nil
        self.init(
            id: UUID(), endedAt: Date(timeIntervalSince1970: Double(ended) / 1000), distanceM: meters,
            durationS: seconds, arrived: fields[3] == "true",
            name: fields[4].isEmpty ? nil : String(fields[4].prefix(Self.longestName)),
            overLimitS: fields.count == 7 ? Double(fields[5]).flatMap { $0.isFinite && $0 >= 0 ? $0 : nil } : nil,
            costPerKmMicros: cost)
    }
}

extension PlannedDrive {
    /// A plan of a route that did not come back is left out.
    fileprivate init?(line: String, routes: [Int: UUID]) {
        let fields = line.split(separator: "\t", omittingEmptySubsequences: false).map(String.init)
        guard fields.count == 8, let time = Int64(fields[1]), let drive = Int64(fields[3]),
            (0...Int64(Self.longestDrive)).contains(drive)
        else { return nil }
        let goal: Goal
        if let point = Point(north: fields[4], east: fields[5]) {
            goal = .place(lat: point.lat, lng: point.lng)
        } else if let id = Int(fields[6]).flatMap({ routes[$0] }) {
            goal = .route(id)
        } else {
            return nil
        }
        self.init(
            id: UUID(uuidString: fields[0]) ?? UUID(), title: fields[7], goal: goal,
            time: Date(timeIntervalSince1970: Double(time) / 1000), arrives: fields[2] == "true",
            driveS: TimeInterval(drive))
    }
}

extension Beside {
    /// With the numbers the avoided places have here. What was said of one that is not here is forgotten.
    fileprivate func renumbered(_ numbers: [UInt32: UInt32]) -> Beside {
        func here(_ told: [Told]) -> [Told] {
            told.compactMap { one in
                guard let refused = one.refused else { return one }
                var one = one
                one.refused = numbers[refused]
                return one.refused == nil ? nil : one
            }
        }
        var beside = self
        beside.asDrawn = here(asDrawn)
        beside.corrected?.entries = corrected?.entries.compactMap { numbers[$0] } ?? []
        beside.corrected?.left = corrected?.left.map(here)
        beside.corrected?.asDrawn = here(corrected?.asDrawn ?? [])
        return beside
    }
}
