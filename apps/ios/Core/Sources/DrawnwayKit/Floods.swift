import DrawnwayCore
import Foundation
import SwiftUI
import os

/// The published files of the places that flood, one for each part of the map that has any. They stay on the
/// phone, and which road is asked about is told to nobody.
actor FloodFiles {
    private static let address = "https://drawnway.github.io/roadside-data/v1/flood/"
    /// The parts that have a file at all. In every other there is nothing to tell.
    private static let list = "tiles.txt"
    /// The files are written again every week.
    private static let freshFor: TimeInterval = 7 * 24 * 60 * 60
    private static let mostBytes = 8 * 1024 * 1024

    private let folder: URL
    private let fetch: @Sendable (URL) async throws -> Data?

    init(folder: URL, fetch: @escaping @Sendable (URL) async throws -> Data?) {
        self.folder = folder
        self.fetch = fetch
    }

    /// All there are of these tiles. Nothing when one of them cannot be had.
    func of(_ tiles: [RoadTile]) async -> [Data]? {
        guard let listed = await file(Self.list, as: Self.list) else { return nil }
        let names = String(decoding: listed, as: UTF8.self).split(whereSeparator: \.isNewline).map(String.init)
        var files: [Data] = []
        for tile in tiles {
            // Several files may be of one tile, each with who tells of it before the numbers: `osm/47/72`.
            for name in names where name.hasSuffix("/\(tile.x)/\(tile.y)") {
                let kept = "\(name.replacing("/", with: "-")).json"
                guard let file = await file("\(name).json", as: kept) else { return nil }
                files.append(file)
            }
        }
        return files
    }

    /// Files that cannot be read are asked for anew.
    func forget(_ tiles: [RoadTile]) {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: folder.path())) ?? []
        for name in names where tiles.contains(where: { name.hasSuffix("-\($0.x)-\($0.y).json") }) {
            try? FileManager.default.removeItem(at: folder.appending(path: name))
        }
    }

    private func file(_ path: String, as name: String) async -> Data? {
        let kept = folder.appending(path: name)
        let old = try? Data(contentsOf: kept)
        let written = try? kept.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
        if let old, let written, abs(written.timeIntervalSinceNow) < Self.freshFor { return old }
        // With no connection an old file is better than none.
        guard let url = URL(string: Self.address + path), let new = try? await fetch(url),
            Self.isPublished(new, name)
        else { return old }
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try? new.write(to: kept, options: .atomic)
        return new
    }

    /// Whether it is what is published, and not the page of a network that wants a login.
    private static func isPublished(_ file: Data, _ name: String) -> Bool {
        guard !file.isEmpty, file.count <= mostBytes else { return false }
        guard name == list else { return !String(decoding: file.prefix(64), as: UTF8.self).hasPrefix("<") }
        let tile = /[a-z0-9]{1,20}\/\d{1,3}\/\d{1,3}/
        return String(decoding: file, as: UTF8.self).split(whereSeparator: \.isNewline)
            .allSatisfy { $0.wholeMatch(of: tile) != nil }
    }
}

/// A way to look for places that flood on, by who leaves now.
struct FloodWay: Equatable, Sendable {
    let line: [Point]
    let seconds: TimeInterval?
    let lengthM: Double
}

/// What floods on a way where it rains hard now, and who told of the rain.
struct WayFloods: Equatable, Sendable {
    var floods: Floods
    /// The forecast was asked, and not only the official warnings.
    let byForecast: Bool
    let agencies: [WarningSource]
    /// It rains hard or a warning holds somewhere on it, whether or not a place there floods.
    let wet: Bool
    /// What floods around the vehicle on a drive with no route, and not on a way.
    var around = false
}

/// Finds the places that flood on a way, only where it rains hard or an official warning of flooding holds.
/// With neither, nothing of such places is asked for or shown.
struct FloodFinder: Sendable {
    let weather: RouteWeather
    let files: FloodFiles

    private static let log = Logger(subsystem: "app.drawnway", category: "floods")

    /// For each of `ways`, all between the same places. Nothing when it is not known. A rough place of the way
    /// is told to a service only with `places`.
    func on(_ ways: [FloodWay], places: Bool) async -> [WayFloods]? {
        guard let first = ways.first else { return nil }
        let forecast = places ? await weather.forecast(first.line, seconds: first.seconds) : nil
        let warned = await weather.warnings(first.line, seconds: first.seconds, places: places)
        guard forecast != nil || warned != nil, !Task.isCancelled else { return nil }
        var warnings: [[OfficialWarning]] = []
        for way in ways {
            warnings.append(way == first ? warned?.ahead ?? [] : await warningsOn(way, beside: first, warned))
        }
        let wet = zip(ways, warnings).map { way, told in
            wetStretches(weather: forecast?.ahead ?? [], scale: way.lengthM / first.lengthM, warnings: told)
        }
        // Dry by an answer that is missing or lacks a place is not known to be dry.
        let partial = places && (forecast == nil || forecast?.knownToM != nil) || warned?.complete == false
        if partial, wet.allSatisfy(\.isEmpty) { return nil }
        guard let floods = await floods(on: ways, wet) else { return nil }
        return ways.indices.map { at in
            WayFloods(
                floods: floods[at], byForecast: forecast != nil,
                agencies: warnings[at].filter(\.floods).map(\.source).uniqued(), wet: !wet[at].isEmpty)
        }
    }

    /// Asked of the agencies that learn no place. Those that do were asked about the first way, which tells
    /// enough of one beside it.
    private func warningsOn(_ way: FloodWay, beside first: FloodWay, _ known: Warnings?) async -> [OfficialWarning] {
        // With an answer that cannot be read there is no use in asking again for each way.
        if known?.unread.isEmpty != false,
            let own = await weather.warnings(way.line, seconds: way.seconds, places: false)
        {
            return own.ahead
        }
        let scale = way.lengthM / first.lengthM
        return (known?.ahead ?? []).map { warning in
            var warning = warning
            warning.fromM *= scale
            warning.toM *= scale
            return warning
        }
    }

    private func floods(on ways: [FloodWay], _ wet: [[FloodStretch]]) async -> [Floods]? {
        do {
            let tiles = try zip(ways, wet).flatMap { try floodTiles(line: $0.line, wet: $1) }.uniqued()
            guard !tiles.isEmpty else {
                return ways.map { _ in Floods(ahead: [], floodedM: 0, entered: [], places: [], sources: []) }
            }
            guard let found = await files.of(tiles) else { return nil }
            do {
                return try await Task.detached {
                    try zip(ways, wet).map { try floodsAlong(files: found, line: $0.line, wet: $1) }
                }.value
            } catch {
                await files.forget(tiles)
                throw error
            }
        } catch {
            Self.log.error("What floods on a way cannot be read")
            return nil
        }
    }
}

/// Keeps what the weather does to the way shown or driven up to date, and has the core tell of it on a trip.
@MainActor @Observable
final class WeatherWatch {
    /// A forecast goes stale on a long trip.
    static let every = 30 * 60
    /// With no answer, as in a garage at the start of a trip.
    static let again = 3 * 60
    /// A trip this short is everywhere now.
    private static let atOnce: TimeInterval = 1

    /// What is watched, to tell whether a change is one.
    private struct Watched: Equatable {
        /// Nothing on a drive with no route.
        let load: UInt64?
        let driving: Bool
        let weather: Bool
        let floods: Bool
        let places: Bool
    }

    private(set) var floods: WayFloods?
    /// It owns this, and a question under way does not keep it.
    @ObservationIgnored private weak var model: DriveModel?
    @ObservationIgnored private let second: Duration
    @ObservationIgnored private let finder: FloodFinder
    @ObservationIgnored private var watched: Watched?
    @ObservationIgnored private var work: [Task<Void, Never>] = []

    init(model: DriveModel, finder: FloodFinder) {
        self.model = model
        second = model.second
        self.finder = finder
    }

    /// What floods on the way shown or around, or nothing while nothing is to be shown of it.
    var shown: WayFloods? {
        floods.flatMap { ($0.around ? $0.floods.places.isEmpty : $0.floods.ahead.isEmpty) ? nil : $0 }
    }

    /// Called when the route, the trip or a switch changed.
    func look() {
        let next = wanted
        guard next != watched else { return }
        let before = watched
        watched = next
        for task in work { task.cancel() }
        work = []
        // Of another way, or seen with another switch.
        if next?.load == nil || next?.load != before?.load || next?.floods != true { floods = nil }
        if before?.driving == true, model?.driving == true { forget(next) }
        guard let next else { return }
        if next.weather { work.append(Task { [weak self] in await self?.tellWeather() }) }
        if next.floods {
            work.append(
                Task { [weak self] in
                    if next.load == nil { await self?.watchAround() } else { await self?.watchWay(next) }
                })
        }
    }

    /// For the tests: ends when what is watched for was ended.
    func ended() async { for one in work { await one.value } }

    private var wanted: Watched? {
        guard let model, !model.simulated || !model.driving, model.settings.lookups == true else { return nil }
        let settings = model.settings
        let (driving, load) = (model.driving, model.freely.on ? nil : model.route?.info.load)
        guard driving || load != nil else { return nil }
        let floods = settings.isOn(.floods)
        let weather = settings.weatherAhead && driving && load != nil
        guard floods || weather else { return nil }
        return Watched(load: load, driving: driving, weather: weather, floods: floods, places: settings.weatherAhead)
    }

    /// What the core holds of what is not watched any more would still be said. It carries what it knows to a new
    /// route by itself.
    private func forget(_ next: Watched?) {
        if next?.floods != true {
            model?.tell(of: [FloodStretch]())
            model?.tell(around: [], at: nil)
        }
        if next?.weather != true { model?.tell(of: [WeatherAhead]()) }
    }

    private func rest(_ known: Bool) async throws {
        try await Task.sleep(for: second * (known ? Self.every : Self.again))
    }

    // MARK: The weather

    private func tellWeather() async {
        while !Task.isCancelled {
            do { try await rest(try await tellOnce()) } catch { return }
        }
    }

    /// Whether there was an answer. A failure is silent: it is asked again soon.
    private func tellOnce() async throws -> Bool {
        let part = try await partAhead()
        guard part.line.count > 1 else { return true }
        let found = await finder.weather.forecast(part.line, seconds: part.seconds)
        try Task.checkCancellation()
        guard let found else { return false }
        model?.tell(
            of: found.ahead.map { ahead in
                var ahead = ahead
                ahead.fromM += part.behindM
                ahead.certainM += part.behindM
                ahead.toM += part.behindM
                return ahead
            })
        return true
    }

    /// Of the route under way, once the core knows where on it the vehicle is.
    private func partAhead() async throws -> PartAhead {
        while true {
            // Nobody waits for it once the app is gone.
            guard let model else { throw CancellationError() }
            // Before the first position everything still lies ahead, also of a trip taken up again.
            if let drive = model.drive, drive.confident, let route = model.route?.info {
                return PartAhead(route, seconds: drive.timeLeftS, remainingM: drive.remainingM)
            }
            try await Task.sleep(for: second)
        }
    }

    // MARK: The places that flood

    private func watchWay(_ watched: Watched) async {
        while !Task.isCancelled {
            do {
                let known = watched.driving ? try await lookAhead(watched) : try await lookAtWay(watched)
                try await rest(known)
            } catch { return }
        }
    }

    private func lookAtWay(_ watched: Watched) async throws -> Bool {
        guard let route = model?.route?.info else { return true }
        let way = FloodWay(line: route.geometry, seconds: route.timeS, lengthM: route.lengthM)
        let found = await finder.on([way], places: watched.places)?.first
        try Task.checkCancellation()
        if let found { floods = found }
        return found != nil
    }

    private func lookAhead(_ watched: Watched) async throws -> Bool {
        let part = try await partAhead()
        guard part.line.count > 1 else { return true }
        let way = FloodWay(line: part.line, seconds: part.seconds, lengthM: part.lengthM)
        guard var found = await finder.on([way], places: watched.places)?.first else { return false }
        try Task.checkCancellation()
        found.floods.ahead = found.floods.ahead.map {
            FloodStretch(fromM: $0.fromM + part.behindM, toM: $0.toM + part.behindM)
        }
        floods = found
        model?.tell(of: found.floods.ahead)
        return true
    }

    private func watchAround() async {
        var asked: ContinuousClock.Instant?
        var known = false
        while !Task.isCancelled {
            // Farther on there are other places, and where the vehicle stands the rain may begin or end.
            let wait = second * (known ? Self.every : Self.again)
            let isTime = asked.map { $0.duration(to: .now) >= wait } ?? true
            let due = model?.core.floodsDue()
            if let here = model?.drive?.position, asked == nil ? due != nil : isTime || (known && due != nil) {
                known = await lookAround(due ?? here, places: model?.settings.weatherAhead == true)
                asked = .now
            }
            do { try await Task.sleep(for: second) } catch { return }
        }
    }

    private func lookAround(_ here: Point, places: Bool) async -> Bool {
        guard let line = try? lineAround(at: here) else { return true }
        let way = FloodWay(line: line, seconds: Self.atOnce, lengthM: 1)
        guard var found = await finder.on([way], places: places)?.first, !Task.isCancelled else { return false }
        found.around = true
        floods = found
        model?.tell(around: found.floods.places, at: here)
        return true
    }
}

/// Says that the way shown or the area around floods while it rains hard, and who told of it.
struct FloodRow: View {
    let shown: WayFloods

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Label(
                shown.around ? L("floods_around") : counted("floods_on_way", shown.floods.ahead.count),
                systemImage: "water.waves"
            )
            .font(.subheadline.weight(.semibold))
            // The licences of the places, of the warnings and of the forecast ask for their names.
            ForEach(shown.floods.sources, id: \.self) { SourceLink(name: "\($0.name), \($0.date)", site: $0.site) }
            ForEach(shown.agencies, id: \.self) { SourceLink(name: $0.agency, site: $0.site) }
            if shown.byForecast { SourceLink(name: L("weather_credit"), site: SourceLink.forecast) }
        }
    }
}
