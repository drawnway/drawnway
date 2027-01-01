import DrawnwayCore
import Foundation
import Observation

/// One of the routes offered to a place.
struct Way: Identifiable, Equatable {
    let id: Int
    let choice: RoadChoice
    let reason: ChoiceReason?
}

/// Finds places by name, and the routes to one of them. It offers, and the driver chooses.
@MainActor @Observable
final class Planner {
    var text = ""
    private(set) var found: [FoundPlace]?
    private(set) var searching = false
    /// The routes to the place chosen, the most comfortable first.
    private(set) var ways: [Way] = []
    private(set) var chosen: Int?
    private(set) var calculating = false
    var problem: String?

    @ObservationIgnored private let service: RoadService
    @ObservationIgnored private let language: String
    @ObservationIgnored private var work: Task<Void, Never>?
    /// The work is a search, and not the routes to a place.
    @ObservationIgnored private var worksOnSearch = false

    init(service: RoadService, language: String = shownLanguage) {
        self.service = service
        self.language = language
    }

    /// Looks for what was typed. `here` ranks the nearest first, and is told to the service only roughly.
    func search(near here: Point?) async {
        let asked = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !asked.isEmpty else { return }
        problem = nil
        await alone(search: true) { planner in
            planner.searching = true
            defer { planner.searching = false }
            do {
                let places = try await planner.places(asked, here)
                try Task.checkCancellation()
                planner.found = places
            } catch let trouble as RoadProblem {
                // Nobody waits for the answer to a question that was ended.
                if !Task.isCancelled { planner.problem = trouble.text }
            } catch is CancellationError {
                return
            } catch {
                if !Task.isCancelled { planner.problem = L("error_generic") }
            }
        }
    }

    /// The routes from `here` to a place. Nothing is chosen for good: the first is the one shown.
    func routes(from here: Point, to place: FoundPlace, options: RouteOptions) async {
        clearWays()
        problem = nil
        await alone { planner in
            planner.calculating = true
            defer { planner.calculating = false }
            do {
                let ways = try await planner.ways(from: here, to: place.point, name: place.name, options: options)
                try Task.checkCancellation()
                planner.ways = ways
                planner.chosen = planner.ways.first?.id
            } catch let trouble as RoadProblem {
                // Nobody waits for the answer to a question that was ended.
                if !Task.isCancelled { planner.problem = trouble.text }
            } catch is CancellationError {
                return
            } catch {
                if !Task.isCancelled { planner.problem = L("error_no_road") }
            }
        }
    }

    /// The routes between two points, the one to offer first at the front. `heading` is for a driver on the move.
    func ways(
        from: Point, heading: Double? = nil, to: Point, name: String, options: RouteOptions
    ) async throws -> [Way] {
        let request = try roadRouteRequest(
            from: from, headingDeg: heading, stops: [], to: to, options: options, avoided: [], streets: [])
        let answer = try await service.route(request)
        let choices = try await Task.detached {
            try roadChoices(answer: answer, name: name, stops: [], streets: [], options: options)
        }.value
        return Self.ordered(choices)
    }

    func choose(_ way: Way) { chosen = way.id }

    func clearWays() {
        work?.cancel()
        ways = []
        chosen = nil
    }

    func stopCalculating() {
        if calculating { work?.cancel() }
    }

    /// Closing the search ends it, and not the routes to what was just picked there.
    func forgetSearch() {
        if worksOnSearch { work?.cancel() }
        found = nil
        text = ""
        problem = nil
    }

    var way: Way? { ways.first { $0.id == chosen } }

    /// One question at a time: a new one ends the one before.
    private func alone(search: Bool = false, _ ask: @escaping @MainActor (Planner) async -> Void) async {
        work?.cancel()
        let before = work
        worksOnSearch = search
        let mine = Task {
            await before?.value
            if !Task.isCancelled { await ask(self) }
        }
        work = mine
        await mine.value
    }

    /// Asked in both spellings of a name that has two: Luis is Luiz as often as not.
    private func places(_ text: String, _ here: Point?) async throws -> [FoundPlace] {
        let answer = try await service.places(text, near: here, language: language)
        var answers = [answer]
        if let other = otherSpelling(text: text),
            let more = try? await service.places(other, near: here, language: language)
        {
            answers.append(more)
        }
        let first = try rankedPlaces(answers: answers, text: text, around: here, here: here)
        if first.allSaid { return first.places }
        do {
            return try await onStreet(text, here) ?? first.places
        } catch let trouble as RoadProblem {
            // What was found already is worth more than an error.
            if first.places.isEmpty { throw trouble }
            return first.places
        }
    }

    /// The address typed on the street it names, for a house the map does not have. It says it is only about there.
    private func onStreet(_ text: String, _ here: Point?) async throws -> [FoundPlace]? {
        guard let typed = typedAddress(text: text) else { return nil }
        let answer = try await service.places(typed.street, near: here, language: language)
        let streets = try rankedPlaces(answers: [answer], text: typed.street, around: here, here: here)
            .places.filter(\.isStreet)
        guard !streets.isEmpty else { return nil }
        return streets.map { street in
            var house = street
            house.name = "\(street.name), \(typed.number)"
            house.approximate = true
            return house
        }
    }

    static func ordered(_ choices: [RoadChoice]) -> [Way] {
        let facts = choices.map { choice in
            ChoiceFacts(
                timeS: choice.timeS, lengthM: choice.lengthM, turns: choice.turns, hasHighway: choice.hasHighway,
                hasToll: choice.hasToll, hasFerry: choice.hasFerry, unlit: nil, bendsM: choice.bendsM, lanes: nil,
                straight: choice.straight)
        }
        let order = comfortOrder(choices: facts).map(Int.init).filter(choices.indices.contains)
        let reasons = choiceReasons(choices: order.map { facts[$0] })
        return zip(order, reasons).enumerated().map { place, one in
            Way(id: place, choice: choices[one.0], reason: one.1)
        }
    }
}
