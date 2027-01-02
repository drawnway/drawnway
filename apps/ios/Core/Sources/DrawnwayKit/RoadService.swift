import DrawnwayCore
import Foundation

/// Why a public service gave nothing.
enum RoadProblem: Error, Equatable {
    /// No network, or no answer.
    case unreachable
    /// It refused the app, or was asked too often. It is left alone for a while.
    case refused
    case noWay, noRoad, tooFar, nothing
    /// There is a way, and only through what the driver avoids.
    case noWayAround

    /// What the router calls each trouble, by the number it gives.
    init(routerCode: Int?) {
        self =
            switch routerCode {
            case 442: .noWay
            case 170, 171: .noRoad
            case 154: .tooFar
            default: .nothing
            }
    }

    var text: String {
        switch self {
        case .unreachable, .refused, .nothing: L("error_road_service")
        case .noWay, .noRoad: L("error_no_road")
        case .tooFar: L("error_too_far")
        case .noWayAround: L("error_no_road_around")
        }
    }
}

/// Asks the free public services for places and routes. They are shared by everyone and promise
/// nothing: each is asked once a second at most, only when the driver asked, and is left alone for
/// a minute after it refuses.
actor RoadService {
    typealias Ask = @Sendable (URLRequest) async throws -> (Data, Int)

    /// Times of a clock that only goes forward: the phone's own can be set back, and a wait for it would not end.
    private struct Lane {
        var askedAt: ContinuousClock.Instant?
        var nextAt: ContinuousClock.Instant?
        var refusedUntil: ContinuousClock.Instant?

        func refused(at now: ContinuousClock.Instant = .now) -> Bool { refusedUntil.map { now < $0 } ?? false }
        /// How many times in a row it failed.
        var failures = 0
        /// The last question did not leave the phone.
        var offline = false
    }

    private struct Refusal: Decodable {
        let code: Int?
        enum CodingKeys: String, CodingKey { case code = "error_code" }
    }

    private enum Service: Hashable {
        case search, route, forecast, warnings
        /// One of the map services that tell what is on and beside the roads.
        case roads(Int)
    }

    private static let between: TimeInterval = 1.1
    private static let refusedFor: TimeInterval = 60
    private static let roadServices = [
        "https://overpass.private.coffee/api/interpreter", "https://overpass.openstreetmap.fr/api/interpreter",
    ]
    private static let restedFor: TimeInterval = 5 * 60
    private static let longestRestDoublings = 6
    private static let mostBytes = 4 * 1024 * 1024
    private static let placesAsked = 40
    /// The languages the place search answers in. Any other gets names as they are written locally.
    private static let searchLanguages: Set = ["en", "de", "fr"]

    private let ask: Ask
    private let between: TimeInterval
    private var lanes: [Service: Lane] = [:]

    init(between: TimeInterval = RoadService.between, ask: @escaping Ask = RoadService.online) {
        self.between = between
        self.ask = ask
    }

    /// Places by name. The service is told only roughly where `near` is: it needs the region, not the driver.
    func places(_ text: String, near: Point?, language: String) async throws -> Data {
        let code = Locale(identifier: language).language.languageCode?.identifier ?? ""
        let items = [
            URLQueryItem(name: "q", value: text),
            URLQueryItem(name: "limit", value: String(Self.placesAsked)),
            URLQueryItem(name: "lang", value: Self.searchLanguages.contains(code) ? code : "default"),
        ]
        return try await search(items, near: near)
    }

    private func search(_ asked: [URLQueryItem], near: Point?) async throws -> Data {
        var items = asked
        if let near {
            items.append(URLQueryItem(name: "lat", value: Self.rough(near.lat)))
            items.append(URLQueryItem(name: "lon", value: Self.rough(near.lng)))
            items.append(URLQueryItem(name: "location_bias_scale", value: "0.1"))
        }
        guard var url = URLComponents(string: "https://photon.komoot.io/api/") else { throw RoadProblem.nothing }
        url.queryItems = items
        // A plus typed by the driver would be read as a space.
        url.percentEncodedQuery = url.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let url = url.url else { throw RoadProblem.nothing }
        return try await answer(.search, URLRequest(url: url))
    }

    /// The car parks the place search knows around a place.
    func parking(around place: Point) async throws -> Data {
        guard var url = URLComponents(string: "https://photon.komoot.io/reverse") else { throw RoadProblem.nothing }
        let here = [place.lat, place.lng].map { String(format: "%.5f", locale: Locale(identifier: "en_US_POSIX"), $0) }
        url.queryItems = [
            URLQueryItem(name: "lat", value: here[0]), URLQueryItem(name: "lon", value: here[1]),
            URLQueryItem(name: "lang", value: "default"), URLQueryItem(name: "osm_tag", value: "amenity:parking"),
            URLQueryItem(name: "radius", value: "1"), URLQueryItem(name: "limit", value: String(Self.placesAsked)),
        ]
        guard let url = url.url else { throw RoadProblem.nothing }
        return try await answer(.search, URLRequest(url: url))
    }

    /// The streets of a name, all over, the ones near first.
    func streets(_ name: String, near: Point?) async throws -> Data {
        try await streets(name, near: near, limit: 20, more: [])
    }

    /// Every stretch of one street around a point of it.
    func stretches(_ name: String, around: Point) async throws -> Data {
        let half = 0.135
        let corners = [around.lng - half, around.lat - half, around.lng + half, around.lat + half]
        let box = corners.map { String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), $0) }
        return try await streets(
            name, near: around, limit: 50,
            more: [
                URLQueryItem(name: "dedupe", value: "0"),
                URLQueryItem(name: "bbox", value: box.joined(separator: ",")),
            ])
    }

    private func streets(_ name: String, near: Point?, limit: Int, more: [URLQueryItem]) async throws -> Data {
        try await search(
            [
                URLQueryItem(name: "q", value: name),
                URLQueryItem(name: "limit", value: String(limit)),
                URLQueryItem(name: "lang", value: "default"),
                URLQueryItem(name: "osm_tag", value: "highway"),
                URLQueryItem(name: "layer", value: "street"),
            ] + more, near: near)
    }

    /// Calculates a route from a request the core wrote. The stops can be put in the order that makes the trip shortest.
    /// It is for a car that leaves now: a street that is closed at this hour is gone around.
    func route(_ body: String, bestOrder: Bool = false) async throws -> Data {
        let leaving = requestLeavingAt(request: body, localTime: LocalTime.minute.string(from: Date()))
        return try await router(bestOrder ? "optimized_route" : "route", leaving)
    }

    /// The roads under a line, with what is known of them.
    func match(_ body: String) async throws -> Data { try await router("trace_attributes", body) }

    /// The tolls along a line, with what the driver paid before, and the answer they are from.
    nonisolated func tolls(along line: [Point], own: [OwnToll]) async -> (answer: Data, tolls: Tolls)? {
        guard let query = await Task.detached(operation: { try? tollsQuery(line: line) }).value else { return nil }
        return try? await roads(query) { answer in
            await Task.detached { (try? tollsAlong(line: line, answer: answer, own: own)).map { (answer, $0) } }.value
        }
    }

    /// The crossings and turns without a light along a route.
    nonisolated func unlitCrossings(of file: Data) async -> Int? {
        guard let request = await Task.detached(operation: { roadCrossingsRequest(gpx: [file]) }).value,
            let answer = try? await match(request)
        else { return nil }
        return await Task.detached { roadUnlitCrossings(answer: answer, gpx: [file]).first.flatMap { $0 }?.spots.count }
            .value
    }

    /// How high the ground is along a line. Nothing when the service does not tell.
    nonisolated func heights(along line: [Point]) async -> RouteHeights? {
        guard let request = await Task.detached(operation: { try? heightsRequest(line: line) }).value,
            let answer = try? await router("height", request)
        else { return nil }
        return await Task.detached { try? routeHeights(answer: answer) }.value
    }

    /// Asks a map service what is on the roads of a route: one question for the whole of it. One that fails,
    /// or whose answer `reading` makes nothing of, is rested, longer each time, and the next one is asked.
    func roads<Found: Sendable>(
        _ query: String, reading: @Sendable (Data) async -> Found?
    ) async throws -> Found {
        var form = URLComponents()
        form.queryItems = [URLQueryItem(name: "data", value: query)]
        let body = form.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B") ?? ""
        for (at, address) in Self.roadServices.enumerated() {
            guard let url = URL(string: address) else { continue }
            var request = URLRequest(url: url)
            request.httpMethod = "POST"
            request.httpBody = Data(body.utf8)
            request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
            let lane = Service.roads(at)
            guard !lanes[lane, default: Lane()].refused() else { continue }
            let asked = lanes[lane, default: Lane()].askedAt
            do {
                // One that is down may say so in an answer that looks good.
                if let found = await reading(try await answer(lane, request, within: 40)) {
                    lanes[lane, default: Lane()].failures = 0
                    return found
                }
                try Task.checkCancellation()
            } catch let trouble as RoadProblem {
                // Another question found it down while this one waited, and this one was not sent.
                if trouble == .refused, lanes[lane, default: Lane()].askedAt == asked { continue }
                // With no network it is not the service that failed.
                if lanes[lane, default: Lane()].offline { throw trouble }
            }
            let failures = lanes[lane, default: Lane()].failures
            let rest = Self.restedFor * Double(1 << min(failures, Self.longestRestDoublings))
            lanes[lane, default: Lane()].refusedUntil = .now + .seconds(rest)
            lanes[lane, default: Lane()].failures = failures + 1
        }
        throw RoadProblem.unreachable
    }

    /// The weather at the rough places of a form the core wrote.
    func forecast(_ form: String) async throws -> Data {
        guard let url = URL(string: "https://api.open-meteo.com/v1/forecast") else { throw RoadProblem.nothing }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = Data(form.utf8)
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        return try await answer(.forecast, request)
    }

    /// The official warnings of the weather at an address of `WarningQuestion`.
    func warnings(_ address: String) async throws -> Data {
        guard let url = URL(string: address) else { throw RoadProblem.nothing }
        return try await answer(.warnings, URLRequest(url: url))
    }

    private static let offline: Set<URLError.Code> = [
        .notConnectedToInternet, .dataNotAllowed, .internationalRoamingOff,
    ]

    private func router(_ question: String, _ body: String) async throws -> Data {
        guard let url = URL(string: "https://valhalla1.openstreetmap.de/\(question)") else { throw RoadProblem.nothing }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = Data(body.utf8)
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        return try await answer(.route, request)
    }

    private func answer(
        _ service: Service, _ request: URLRequest, within seconds: TimeInterval = 12
    ) async throws -> Data {
        var lane = lanes[service] ?? Lane()
        let now = ContinuousClock.now
        if lane.refused(at: now) { throw RoadProblem.refused }
        // The turn is taken before the wait, so that two questions at once do not take the same.
        let mine = max(now, lane.nextAt ?? now)
        lane.nextAt = mine + .seconds(between)
        lanes[service] = lane
        // Looked at again after each wait: a phone that slept wakes several of them at once.
        while case let turn = lanes[service]?.askedAt.map({ max(mine, $0 + .seconds(between)) }) ?? mine, turn > .now {
            try await Task.sleep(until: turn, clock: .continuous)
        }
        // One before may have been refused meanwhile.
        if lanes[service, default: Lane()].refused() { throw RoadProblem.refused }
        lanes[service, default: Lane()].askedAt = .now

        var request = request
        request.timeoutInterval = seconds
        request.setValue(Self.agent, forHTTPHeaderField: "User-Agent")
        let (body, status): (Data, Int)
        do {
            (body, status) = try await ask(request)
            lanes[service, default: Lane()].offline = false
        } catch {
            try Task.checkCancellation()
            lanes[service, default: Lane()].offline =
                (error as? URLError).map { Self.offline.contains($0.code) } ?? false
            throw RoadProblem.unreachable
        }
        switch status {
        case 200:
            guard body.count <= Self.mostBytes else { throw RoadProblem.nothing }
            return body
        case 403, 429:
            lanes[service, default: Lane()].refusedUntil = .now + .seconds(Self.refusedFor)
            throw RoadProblem.refused
        default:
            let code = (try? JSONDecoder().decode(Refusal.self, from: body))?.code
            throw RoadProblem(routerCode: code)
        }
    }

    private static func rough(_ degrees: Double) -> String {
        degrees.formatted(
            .number.precision(.fractionLength(2)).grouping(.never).locale(Locale(identifier: "en_US_POSIX")))
    }

    /// Says which app is asking, as the services require.
    static let agent: String = {
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0"
        return "Drawnway/\(version) (app.drawnway; iOS)"
    }()

    private static func online(_ request: URLRequest) async throws -> (Data, Int) {
        // Nothing of a search or a route is left in the phone's network cache.
        let (body, answer) = try await session.data(for: request)
        return (body, (answer as? HTTPURLResponse)?.statusCode ?? 0)
    }

    private static let session: URLSession = {
        let settings = URLSessionConfiguration.ephemeral
        // For the whole answer: one that only trickles in would hold back the next question.
        settings.timeoutIntervalForResource = 45
        return URLSession(configuration: settings)
    }()
}

extension RoadService {
    /// Answers recorded before, from the folder a screen test names: it must not depend on the
    /// network, nor ask a free service on every run. Never in the app people install.
    static var recorded: RoadService? {
        #if DEBUG
            guard let folder = ProcessInfo.processInfo.environment["DW_ANSWERS"] else { return nil }
            return RoadService(between: 0) { request in
                let asksStreets = request.url?.query()?.contains("osm_tag=highway") == true
                let name =
                    request.httpMethod == "POST"
                    ? "\(request.url?.lastPathComponent ?? "").json" : asksStreets ? "streets.json" : "places.json"
                let answer = try Data(contentsOf: URL(filePath: folder).appending(path: name))
                guard name == "forecast.json" else { return (answer, 200) }
                // The hours of a forecast are told from now on.
                let hour = Int(Date().timeIntervalSince1970) / 3600 * 3600
                let hours = (0..<4).map { "\(hour + $0 * 3600)" }.joined(separator: ",")
                return (Data(String(decoding: answer, as: UTF8.self).replacing("HOURS", with: hours).utf8), 200)
            }
        #else
            return nil
        #endif
    }
}
