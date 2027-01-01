import DrawnwayCore
import Foundation
import SwiftUI
import os

/// The weather met along a line by who leaves now, from a free forecast and from the agencies that warn of it.
/// Only rough places of the line are told to anyone.
actor RouteWeather {
    /// An answer is as good as new for this long.
    private static let keptFor: TimeInterval = 10 * 60
    /// The answers of the agencies are large, and few are of use at the same time.
    private static let mostKept = 16
    private static let log = Logger(subsystem: "app.drawnway", category: "weather")

    private let service: RoadService
    private let now: @Sendable () -> Date
    /// Asked for once by all who need the same at about the same time.
    private var answers: [String: (at: Date, body: Task<Data?, Never>)] = [:]

    init(service: RoadService, now: @escaping @Sendable () -> Date = { Date() }) {
        self.service = service
        self.now = now
    }

    /// Nothing when there is no answer.
    func forecast(_ line: [Point], seconds: TimeInterval?) async -> Forecast? {
        guard let form = try? weatherRequest(line: line) else { return nil }
        guard let body = await answer(form, { [service] in try await service.forecast(form) }) else { return nil }
        do {
            return try weatherAlong(answer: body, line: line, leavesUnix: unix, seconds: seconds)
        } catch {
            Self.log.error("A forecast cannot be read")
            answers[form] = nil
            return nil
        }
    }

    /// The official warnings. Nothing where no agency is known, or with no `places`, where none gives all of its
    /// warnings at once: those learn no place.
    func warnings(_ line: [Point], seconds: TimeInterval?, places: Bool) async -> Warnings? {
        let all = (try? warningQuestions(line: line)) ?? []
        let questions = all.filter { places || $0.place == nil }
        guard !questions.isEmpty else { return nil }
        var replies: [WarningReply] = []
        for question in questions {
            // Nobody waits for it, or the driver took back their yes: no more places are told.
            guard !Task.isCancelled else { return nil }
            let body = await answer(question.address) { [service] in try await service.warnings(question.address) }
            if let body { replies.append(WarningReply(question: question, bytes: body)) }
        }
        do {
            let found = try warningsAlong(replies: replies, line: line, leavesUnix: unix, seconds: seconds)
            for at in found.unread where replies.indices.contains(Int(at)) {
                answers[replies[Int(at)].question.address] = nil
            }
            return found
        } catch {
            Self.log.error("The warnings cannot be read")
            return nil
        }
    }

    private var unix: Int64 { Int64(now().timeIntervalSince1970) }

    private func answer(_ question: String, _ ask: @escaping @Sendable () async throws -> Data) async -> Data? {
        let time = now()
        // A clock set back makes an answer look like one of the future, which is not trusted.
        answers = answers.filter { (0..<Self.keptFor).contains(time.timeIntervalSince($0.value.at)) }
        if let kept = answers[question] { return await kept.body.value }
        if answers.count >= Self.mostKept, let oldest = answers.min(by: { $0.value.at < $1.value.at }) {
            answers[oldest.key] = nil
        }
        let body = Task { try? await ask() }
        answers[question] = (time, body)
        let found = await body.value
        // No answer is not kept: it is asked for anew.
        if found == nil, answers[question]?.body == body { answers[question] = nil }
        return found
    }
}

extension WarningQuestion {
    /// Where the agency answers. Only one that is asked about a place learns one, a rough one.
    var address: String {
        switch source {
        case .nws: "https://api.weather.gov/alerts/active?point=\(place ?? "")"
        case .inmet: "https://apiprevmet3.inmet.gov.br/avisos/ativos"
        }
    }
}

extension WarningSource {
    /// The names of the agencies are not translated.
    var agency: String {
        switch self {
        case .nws: "National Weather Service"
        case .inmet: "INMET, Instituto Nacional de Meteorologia"
        }
    }

    var site: String {
        switch self {
        case .nws: "https://www.weather.gov/alerts"
        case .inmet: "https://avisos.inmet.gov.br/"
        }
    }
}

extension WeatherKind {
    var text: String {
        switch self {
        case .rain: L("weather_rain")
        case .heavyRain: L("weather_heavy_rain")
        case .ice: L("weather_ice")
        case .snow: L("weather_snow")
        case .storm: L("weather_storm")
        case .fog: L("weather_fog")
        case .strongWind: L("weather_wind")
        }
    }
}

extension WarningLevel {
    fileprivate var text: String {
        switch self {
        case .moderate: L("warning_moderate")
        case .severe: L("warning_severe")
        case .extreme: L("warning_extreme")
        }
    }
}

/// The part of a route whose weather is of use, and how much of the route lies behind it.
struct PartAhead: Equatable {
    /// The forecast is of a dozen places. Over a longer line they lie too far apart to say where rain begins.
    static let mostM = 150_000.0

    let line: [Point]
    let seconds: TimeInterval?
    let lengthM: Double
    let behindM: Double

    init(_ route: RouteInfo, seconds: TimeInterval?, remainingM: Double) {
        let behind = min(max(route.lengthM - remainingM, 0), route.lengthM)
        let end = min(route.lengthM, behind + Self.mostM)
        line = route.line(from: behind, to: end)
        lengthM = end - behind
        behindM = behind
        // What is left of the time is for what is left of the way.
        self.seconds = seconds.map { remainingM > 0 ? $0 * (end - behind) / remainingM : 0 }
    }
}

extension RouteInfo {
    /// The line from one distance along it to another.
    func line(from: Double, to: Double) -> [Point] {
        guard geometry.count == geometryAlongM.count, geometry.count > 1, from < to else { return [] }
        let between = zip(geometry, geometryAlongM).filter { $0.1 > from && $0.1 < to }.map(\.0)
        return [point(at: from)] + between + [point(at: to)]
    }

    private func point(at meters: Double) -> Point {
        guard let after = geometryAlongM.firstIndex(where: { $0 >= meters }) else {
            return geometry[geometry.count - 1]
        }
        guard after > 0 else { return geometry[0] }
        let (a, b) = (geometry[after - 1], geometry[after])
        let span = geometryAlongM[after] - geometryAlongM[after - 1]
        let share = span > 0 ? (meters - geometryAlongM[after - 1]) / span : 0
        // The short way round, for a line over the 180th meridian.
        let east = (b.lng - a.lng).remainder(dividingBy: 360)
        return Point(lat: a.lat + (b.lat - a.lat) * share, lng: (a.lng + east * share).remainder(dividingBy: 360))
    }
}

/// The weather on the way, asked for only at a tap: rough places of the route are told for it.
struct WeatherRows: View {
    let model: DriveModel
    let route: RouteInfo
    @State private var stage = Stage.notYet

    private enum Stage: Equatable {
        case notYet, asking
        case known(Forecast?, Warnings?)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            switch stage {
            case .notYet:
                Button {
                    stage = .asking
                } label: {
                    Label(L("weather_ask"), systemImage: "cloud.sun").frame(minHeight: 44)
                }
            case .asking: ProgressView(L("weather_asking")).frame(minHeight: 44)
            case .known(let forecast, let warnings):
                // What an agency warns of comes before what a forecast expects.
                if let warnings { warned(warnings) }
                // One that does not reach past the start tells nothing.
                if let forecast, forecast.knownToM != 0 { ahead(forecast) } else { Text(L("weather_none")) }
            }
        }
        .font(.subheadline)
        .task(id: stage == .asking) {
            guard stage == .asking else { return }
            let seconds = route.timeS
            async let forecast = model.weather.forecast(route.geometry, seconds: seconds)
            async let warnings = model.weather.warnings(route.geometry, seconds: seconds, places: true)
            let found = Stage.known(await forecast, await warnings)
            if !Task.isCancelled { stage = found }
        }
        .onChange(of: route.load) { stage = .notYet }
    }

    @ViewBuilder private func ahead(_ forecast: Forecast) -> some View {
        if let known = forecast.knownToM { Text(L("weather_known_to", Shown.distance(known, model.settings.units))) }
        if forecast.ahead.isEmpty { Text(L("weather_clear")) }
        ForEach(forecast.ahead, id: \.self) { Text(text(of: $0)) }
        // The licence of the forecast asks for its name and a link beside it.
        SourceLink(name: L("weather_credit"), site: SourceLink.forecast)
    }

    @ViewBuilder private func warned(_ warnings: Warnings) -> some View {
        ForEach(warnings.ahead, id: \.self) { Text(text(of: $0)).fontWeight(.semibold) }
        if !warnings.complete {
            Text(L("warnings_incomplete"))
        } else if warnings.ahead.isEmpty {
            Text(L("warnings_none"))
        }
        ForEach(warnings.ahead.map(\.source).uniqued(), id: \.self) { SourceLink(name: $0.agency, site: $0.site) }
    }

    private func text(of ahead: WeatherAhead) -> String {
        guard ahead.fromM > 0 else { return L("weather_from_start", ahead.kind.text) }
        return L(
            "weather_from", ahead.kind.text, Shown.distance(ahead.fromM, model.settings.units),
            Shown.clock(Date(timeIntervalSince1970: TimeInterval(ahead.atUnix))))
    }

    private func text(of warning: OfficialWarning) -> String {
        let until = Date(timeIntervalSince1970: TimeInterval(warning.untilUnix))
            .formatted(.dateTime.day().month(.abbreviated).hour().minute())
        guard warning.fromM > 0 else {
            return L("warning_from_start", warning.title, warning.level.text, until)
        }
        return L(
            "warning_from", warning.title, warning.level.text, Shown.distance(warning.fromM, model.settings.units),
            until)
    }
}

/// The name of who gave the data, which opens their page.
struct SourceLink: View {
    static let forecast = "https://open-meteo.com/"

    let name: String
    let site: String

    var body: some View {
        if let url = URL(string: site) { Link(name, destination: url).font(.footnote).underline() } else { Text(name) }
    }
}

extension Sequence where Element: Hashable {
    /// Each once, in the order they came.
    func uniqued() -> [Element] {
        var seen: Set<Element> = []
        return filter { seen.insert($0).inserted }
    }
}
