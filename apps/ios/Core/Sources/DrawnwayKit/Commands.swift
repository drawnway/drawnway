import DrawnwayCore
import Foundation
import Observation

/// What a command depends on.
struct CommandSetting {
    let routes: [NamedRoute]
    let driving: Bool
    let hasRoute: Bool
    /// Another number for each trip begun.
    var trip = 0
}

/// What the driver says to the app, and what it answers. The core understands it, and what changes a trip is
/// repeated and waits for a yes, by a tap or by voice.
@MainActor @Observable
final class Commands {
    var shown = false
    private(set) var answer: CommandAnswer?
    /// Understood and agreed to, for when what asked is gone from the screen.
    private(set) var due: VoiceCommand?
    /// The trip the question, or what was agreed to, is about. The car's screen can begin another meanwhile.
    @ObservationIgnored private var about = 0
    let listening: Listening
    @ObservationIgnored private let language: Language
    @ObservationIgnored private let second: Duration
    @ObservationIgnored var setting = { CommandSetting(routes: [], driving: false, hasRoute: false) }
    /// Says an answer aloud.
    @ObservationIgnored var say: (String) -> Void = { _ in }
    @ObservationIgnored private var closing: Task<Void, Never>?

    /// Long enough to read a line and look back at the road.
    private static let refusalS = 6.0

    init(listening: Listening, language: Language, second: Duration = .seconds(1)) {
        self.listening = listening
        self.language = language
        self.second = second
    }

    /// Ends when what was said was answered.
    func listen() async {
        closing?.cancel()
        // The question stays up while its answer is listened for.
        if asked == nil { answer = nil }
        shown = true
        let began = setting()
        guard let text = await listening.listen(), shown else { return }
        let now = setting()
        // It was said of the trip under way, which another followed, or none.
        guard now.trip == began.trip, now.driving || !began.driving, asked == nil || began.trip == about else {
            return close()
        }
        settle(
            heardCommand(
                text: text, language: language, routes: now.routes, asked: asked, driving: now.driving,
                hasRoute: now.hasRoute))
    }

    func agree() {
        guard let asked else { return }
        listening.cancel()
        let now = setting()
        guard now.trip == about else { return close() }
        settle(agreedCommand(asked: asked, driving: now.driving, hasRoute: now.hasRoute))
    }

    /// One of the routes that go by the name said.
    func pick(_ route: NamedRoute) {
        listening.cancel()
        settle(.ask(command: .useRoute(route: route)))
    }

    func close() {
        closing?.cancel()
        listening.cancel()
        answer = nil
        shown = false
    }

    func taken() -> VoiceCommand? {
        defer { due = nil }
        return setting().trip == about ? due : nil
    }

    private var asked: VoiceCommand? { if case .ask(let command) = answer { command } else { nil } }

    private func settle(_ next: CommandAnswer) {
        about = setting().trip
        switch next {
        case .do(let command):
            due = command
            close()
        case .drop: close()
        case .ask, .which, .refuse:
            answer = next
            if let text { say(text) }
            guard case .refuse = next else { return }
            closing = Task { [weak self, second] in
                do { try await Task.sleep(for: second * Self.refusalS) } catch { return }
                self?.close()
            }
        }
    }

    /// The answer as it is shown and said.
    var text: String? {
        switch answer {
        case nil, .do, .drop: nil
        case .which: L("command_which")
        case .refuse(let why): why.text
        case .ask(.useRoute(let route)):
            // Said before the yes: the trip under way ends with it.
            setting().driving ? L("command_use_ends", route.name) : L("command_use", route.name)
        case .ask: L("end_trip_title")
        }
    }
}

extension CommandRefusal {
    fileprivate var text: String {
        switch self {
        case .notUnderstood: L("command_unknown")
        case .noSuchRoute: L("command_no_route")
        case .onlyOnTrip: L("command_on_trip")
        case .onlyOffTrip: L("command_off_trip")
        case .needsRoute: L("command_needs_route")
        }
    }
}
