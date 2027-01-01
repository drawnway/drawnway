import DrawnwayCore
import Foundation
import Observation

/// One of the routes offered to a place.
struct Way: Identifiable, Equatable {
    let id: Int
    let choice: RoadChoice
    let reason: ChoiceReason?
}

/// A place to pass on the way.
struct Stop: Identifiable, Equatable, Sendable {
    let id: UUID
    let name: String
    let point: Point
}

/// Where to, and through where, in the order it is driven.
struct Plan: Equatable {
    /// The core asks the route service for no more.
    static let mostStops = 8

    let destination: FoundPlace
    var stops: [Stop] = []

    var takesStops: Bool { stops.count < Self.mostStops }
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
    /// What the routes offered are of.
    private(set) var plan: Plan?
    private(set) var calculating = false
    var problem: String?

    private static let rounds = 3

    @ObservationIgnored private let service: RoadService
    @ObservationIgnored private let avoided: Avoided
    @ObservationIgnored private let language: String
    @ObservationIgnored private var work: Task<Void, Never>?
    /// The work is a search, and not the routes to a place.
    @ObservationIgnored private var worksOnSearch = false

    init(service: RoadService, avoided: Avoided, language: String = shownLanguage) {
        self.service = service
        self.avoided = avoided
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

    /// The routes of a plan. Nothing is chosen for good: the first is the one shown. A plan that only
    /// changed keeps its routes until there are new ones, and as it was when there are none.
    func routes(of plan: Plan, from here: Point, options: RouteOptions, bestOrder: Bool = false) async {
        if plan.destination != self.plan?.destination { clearWays() }
        problem = nil
        await alone { planner in
            planner.calculating = true
            defer { planner.calculating = false }
            do {
                let answer = try await planner.ways(
                    from: here, through: plan.stops, to: plan.destination.point, name: plan.destination.name,
                    options: options, bestOrder: bestOrder)
                try Task.checkCancellation()
                planner.plan = Plan(destination: plan.destination, stops: answer.stops)
                planner.ways = answer.ways
                planner.chosen = answer.ways.first?.id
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

    /// The routes between two points, the one to offer first at the front, and the stops in the order
    /// they are driven. `heading` is for a driver on the move.
    func ways(
        from: Point, heading: Double? = nil, through stops: [Stop] = [], to: Point, name: String,
        options: RouteOptions, bestOrder: Bool = false
    ) async throws -> (ways: [Way], stops: [Stop]) {
        let all = [from] + stops.map(\.point) + [to]
        let spots = spotsToAvoid(own: [], kept: avoided.spots, way: all)
        var streets = avoided.streets(near: all)
        var asked = ""
        var best: (choices: [RoadChoice], stops: [Stop])?
        // A street is known by points on it. Where a route still runs along one tells what they missed.
        for _ in 0..<Self.rounds {
            let request = try roadRouteRequest(
                from: from, headingDeg: heading, stops: stops.map(\.point), to: to, options: options, avoided: spots,
                streets: streets)
            if request == asked { break }
            asked = request
            let answer: Data
            do {
                answer = try await service.route(request, bestOrder: bestOrder)
            } catch let trouble as RoadProblem
                where best == nil && (trouble == .noWay || trouble == .noRoad) && !(spots.isEmpty && streets.isEmpty)
            {
                // What the driver avoids is to blame only when there is a way without avoiding it.
                let bare = try roadRouteRequest(
                    from: from, headingDeg: heading, stops: stops.map(\.point), to: to, options: options, avoided: [],
                    streets: [])
                _ = try await service.route(bare)
                throw RoadProblem.noWayAround
            } catch let trouble as RoadProblem {
                guard best != nil else { throw trouble }
                try Task.checkCancellation()
                break
            }
            let order = bestOrder ? roadStopOrder(answer: answer, stops: UInt32(stops.count)).map(Int.init) : []
            let ordered = order.sorted() == Array(stops.indices) ? order.map { stops[$0] } : stops
            let along = streets
            let choices = try await Task.detached {
                try roadChoices(
                    answer: answer, name: name, stops: ordered.map { Place(name: $0.name, position: $0.point) },
                    streets: along, options: options)
            }.value
            let clear = choices.filter(\.stillAlong.isEmpty)
            if !clear.isEmpty { return (Self.ordered(clear), ordered) }
            best = (choices, ordered)
            streets = streets.map { street in
                var street = street
                for met in choices.flatMap(\.stillAlong)
                where met.street == street.name && !street.missed.contains(met.at) {
                    street.missed.append(met.at)
                }
                return street
            }
        }
        // No way is clear of them: the driver is told on the route.
        guard let best else { throw RoadProblem.noWay }
        return (Self.ordered(best.choices), best.stops)
    }

    /// The streets called `name`, the nearest first. Asked around here at first: a name many towns have
    /// fills the wide answer with those of other towns.
    func streets(_ name: String, near here: Point?) async throws -> [FoundPlace] {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if let here {
            let near = try foundStreets(answer: try await service.stretches(name, around: here), text: name, near: here)
            if near.contains(where: { $0.name.localizedStandardContains(name) }) { return near }
        }
        return try foundStreets(answer: try await service.streets(name, near: here), text: name, near: here)
    }

    /// The whole street, by a point on each of its stretches. With no list of them, the one found is a start.
    func whole(_ street: FoundPlace) async -> RefusedPlace {
        let answer = try? await service.stretches(street.name, around: street.point)
        let points = answer.flatMap { try? streetPoints(answer: $0, name: street.name, near: street.point) } ?? []
        return .street(points: points.isEmpty ? [street.point] : points, stretch: nil, oneWay: false)
    }

    func choose(_ way: Way) { chosen = way.id }

    func clearWays() {
        work?.cancel()
        ways = []
        chosen = nil
        plan = nil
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
