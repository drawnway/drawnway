import AVFoundation
import Foundation
import os

/// A sound that can be played.
@MainActor protocol Clip: AnyObject {
    func play() -> Bool
    func stop()
}

extension AVAudioPlayer: Clip {}

/// The voices of the phone. The system can take seconds to tell of them, and holds the thread meanwhile.
enum PhoneVoices {
    private static let one = DispatchQueue(label: "app.drawnway.phone-voice", qos: .userInitiated)
    private static let every = DispatchQueue(label: "app.drawnway.phone-voices", qos: .userInitiated)

    /// The one chosen, where it speaks the language, or the usual one of it.
    static func find(_ chosen: String?, _ language: String) async -> AVSpeechSynthesisVoice? {
        await read(on: one) {
            let own = chosen.flatMap(AVSpeechSynthesisVoice.init(identifier:))
            if let own, primaryLanguage(own.language) == primaryLanguage(language) { return own }
            return AVSpeechSynthesisVoice(language: language)
        }
    }

    private static func read<Found: Sendable>(
        on queue: DispatchQueue, _ task: @escaping @Sendable () -> Found
    ) async -> Found {
        await withCheckedContinuation { done in
            queue.async { done.resume(returning: task()) }
        }
    }

    /// Those that speak the language: the usual one first, and then those of its country.
    static func speaking(_ language: String) async -> (usual: String?, all: [AVSpeechSynthesisVoice]) {
        // Guidance does not wait behind a page that lists them.
        await read(on: every) {
            let usual = AVSpeechSynthesisVoice(language: language)
            func rank(_ voice: AVSpeechSynthesisVoice) -> Int {
                if voice.identifier == usual?.identifier { return 0 }
                return voice.language == usual?.language ? 1 : 2
            }
            let all = AVSpeechSynthesisVoice.speechVoices()
                .filter {
                    primaryLanguage($0.language) == primaryLanguage(language)
                        && !$0.voiceTraits.contains(.isNoveltyVoice)
                }
                .sorted { (rank($0), $0.language, $0.name) < (rank($1), $1.language, $1.name) }
            return (usual?.identifier, all)
        }
    }
}

/// Says what the core asks with a recorded voice or with that of the phone, over the music, which goes quiet
/// meanwhile. One sentence after the other, and never one of them in two voices.
@MainActor
final class VoiceOut: NSObject {
    private struct Sentence {
        /// Nothing for what the core did not ask for.
        let id: UInt64?
        let text: String
        let language: String
        let recorded: Recorded?
    }

    private struct Saying {
        let number: Int
        let sentence: Sentence
        var players: [any Clip] = []
        var spoken: AVSpeechUtterance?
    }

    private let engine = AVSpeechSynthesizer()
    private var waiting: [Sentence] = []
    private var saying: Saying?
    private var begun = 0
    private var beeper: AVAudioPlayer?
    private var waiters: [CheckedContinuation<Void, Never>] = []
    /// The voice of the phone the driver chose.
    var chosen: String?
    /// The microphone is on, and the sound of the phone is its own.
    var listens = false
    /// Finds the voice of the phone.
    var find: @Sendable (_ chosen: String?, _ language: String) async -> AVSpeechSynthesisVoice? = PhoneVoices.find
    /// Those found, by what was chosen and the language.
    private var found: [[String?]: AVSpeechSynthesisVoice] = [:]
    /// Those looked for now, each only once.
    private var looked: [[String?]: Task<AVSpeechSynthesisVoice?, Never>] = [:]
    /// A turn told late is of no use. Without its voice the synthesizer looks for one by itself, and holds the
    /// screen while it does: such a sentence is left out.
    var patience = Duration.seconds(2)
    /// Opens a recording. `played` is then told of its end.
    lazy var open: (URL) throws -> any Clip = { [weak self] file in
        let player = try AVAudioPlayer(contentsOf: file)
        player.delegate = self
        player.prepareToPlay()
        return player
    }
    /// Called before anything is said.
    var begins: () -> Void = {}
    /// Called when a sentence ended, said whole or not.
    var finished: (_ id: UInt64, _ said: Bool) -> Void = { _, _ in }

    private static let log = Logger(subsystem: "app.drawnway", category: "voice")

    override init() {
        super.init()
        engine.delegate = self
        #if os(iOS)
            NotificationCenter.default.addObserver(
                self, selector: #selector(interrupted), name: AVAudioSession.interruptionNotification, object: nil)
        #endif
    }

    /// A phone call took the sound. What was being said would wait for ever, and all after it too.
    @objc nonisolated private func interrupted(_ notice: Notification) {
        #if os(iOS)
            let kind = notice.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            guard kind == AVAudioSession.InterruptionType.began.rawValue else { return }
            Task { @MainActor in
                silence()
            }
        #endif
    }

    func say(_ text: String, language: String, id: UInt64? = nil, recorded: Recorded? = nil) {
        waiting.append(Sentence(id: id, text: text, language: language, recorded: recorded))
        if saying == nil { next() }
    }

    /// In place of what else is tried out, but never of what the core says.
    func sample(_ text: String, language: String, recorded: Recorded? = nil) {
        waiting.removeAll { $0.id == nil }
        if let saying, saying.sentence.id == nil { drop() }
        say(text, language: language, recorded: recorded)
    }

    func stop(id: UInt64) {
        if saying?.sentence.id == id || waiting.contains(where: { $0.id == id }) { silence() }
    }

    /// Ends what is only tried out or answered.
    func hush() {
        waiting.removeAll { $0.id == nil }
        if let saying, saying.sentence.id == nil {
            drop()
            next()
        }
    }

    var talking: Bool { saying != nil }

    /// Waits for the end of what guides the driver. What is only tried out ends here.
    func silent() async {
        hush()
        guard talking else { return }
        await withCheckedContinuation { waiters.append($0) }
    }

    /// The sound that says the speed went over the limit.
    func beep() {
        do {
            let player = try beeper ?? AVAudioPlayer(data: WaveAudio.beep)
            player.delegate = self
            beeper = player
            session(active: true)
            if !player.play() { release() }
        } catch {
            Self.log.error("The speed warning could not sound: \(error.localizedDescription, privacy: .public)")
        }
    }

    /// Ends what is said and all that waits. One never ended would keep the music quiet.
    private func silence() {
        let ids = ([saying?.sentence.id] + waiting.map(\.id)).compactMap(\.self)
        waiting = []
        drop()
        release()
        for id in ids { finished(id, false) }
    }

    private func drop() {
        let last = saying
        // First, so that what the system tells of its end is of nothing any more.
        saying = nil
        for player in last?.players ?? [] { player.stop() }
        if last?.spoken != nil { engine.stopSpeaking(at: .immediate) }
    }

    private func next() {
        guard !waiting.isEmpty else { return release() }
        begins()
        let sentence = waiting.removeFirst()
        if let recorded = sentence.recorded, recorded.whole, play(recorded.files, of: sentence) { return }
        let number = begin(sentence)
        if let voice = found[[chosen, sentence.language]] { return speak(sentence, number, with: voice) }
        Task { speak(sentence, number, with: await voice(for: sentence.language)) }
        Task {
            try? await Task.sleep(for: patience)
            leaveOut(sentence, number)
        }
    }

    /// Finds the voice before it is needed.
    func prepare(language: String) {
        guard found[[chosen, language]] == nil else { return }
        Task { _ = await voice(for: language) }
    }

    private func voice(for language: String) async -> AVSpeechSynthesisVoice? {
        let key = [chosen, language]
        if let under = looked[key] { return await under.value }
        let task = Task { [find, chosen] in await find(chosen, language) }
        looked[key] = task
        let voice = await task.value
        looked[key] = nil
        found[key] = voice
        return voice
    }

    /// Its voice did not come in time. What is recorded of it is still said.
    private func leaveOut(_ sentence: Sentence, _ number: Int) {
        guard saying?.number == number else { return }
        if let recorded = sentence.recorded, !recorded.whole, play(recorded.files, of: sentence) { return }
        Self.log.error("The voice of the phone was not found in time")
        begin(sentence)
        ended(said: false)
    }

    /// Nothing when the sentence was stopped, or is said already.
    private func speak(_ sentence: Sentence, _ number: Int, with voice: AVSpeechSynthesisVoice?) {
        guard saying?.number == number else { return }
        if voice == nil, let recorded = sentence.recorded, !recorded.whole, play(recorded.files, of: sentence) {
            return
        }
        let spoken = AVSpeechUtterance(string: sentence.text)
        spoken.voice = voice
        begin(sentence, spoken: spoken)
        session(active: true)
        engine.speak(spoken)
    }

    @discardableResult private func begin(
        _ sentence: Sentence, players: [any Clip] = [], spoken: AVSpeechUtterance? = nil
    ) -> Int {
        begun += 1
        saying = Saying(number: begun, sentence: sentence, players: players, spoken: spoken)
        return begun
    }

    /// All the files are opened first: a sentence that stops halfway is worse than another voice.
    private func play(_ files: [URL], of sentence: Sentence) -> Bool {
        // First: a player that is made ready takes the sound as it is set, and would stop the music.
        session(active: true)
        let players = files.compactMap { try? open($0) }
        guard let first = players.first, players.count == files.count else {
            Self.log.error("A recorded voice could not be opened")
            return false
        }
        begin(sentence, players: players)
        if first.play() { return true }
        saying = nil
        return false
    }

    func played(_ player: ObjectIdentifier, whole: Bool) {
        if let beeper, ObjectIdentifier(beeper) == player { return release() }
        guard let first = saying?.players.first, ObjectIdentifier(first) == player else { return }
        saying?.players.removeFirst()
        guard whole, let following = saying?.players.first else { return ended(said: whole) }
        if !following.play() { ended(said: false) }
    }

    private func spoke(_ sentence: ObjectIdentifier, said: Bool) {
        guard let spoken = saying?.spoken, ObjectIdentifier(spoken) == sentence else { return }
        ended(said: said)
    }

    private func ended(said: Bool) {
        let id = saying?.sentence.id
        saying = nil
        if let id { finished(id, said) }
        // What was told may already have begun another.
        if saying == nil { next() }
    }

    private func release() {
        guard saying == nil else { return }
        if beeper?.isPlaying != true { session(active: false) }
        let done = waiters
        waiters = []
        for waiter in done { waiter.resume() }
    }

    /// Held only while something is said, so that the music comes back right after.
    private func session(active: Bool) {
        #if os(iOS)
            guard !listens else { return }
            do {
                let session = AVAudioSession.sharedInstance()
                if active {
                    try session.setCategory(.playback, mode: .voicePrompt, options: [.duckOthers])
                }
                try session.setActive(active, options: active ? [] : .notifyOthersOnDeactivation)
            } catch {
                Self.log.error("The sound could not be prepared: \(error.localizedDescription, privacy: .public)")
            }
        #endif
    }
}

extension VoiceOut: AVSpeechSynthesizerDelegate {
    nonisolated func speechSynthesizer(_ voice: AVSpeechSynthesizer, didFinish sentence: AVSpeechUtterance) {
        let one = ObjectIdentifier(sentence)
        Task { @MainActor in spoke(one, said: true) }
    }

    nonisolated func speechSynthesizer(_ voice: AVSpeechSynthesizer, didCancel sentence: AVSpeechUtterance) {
        let one = ObjectIdentifier(sentence)
        Task { @MainActor in spoke(one, said: false) }
    }
}

extension VoiceOut: AVAudioPlayerDelegate {
    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully whole: Bool) {
        let one = ObjectIdentifier(player)
        Task { @MainActor in played(one, whole: whole) }
    }

    nonisolated func audioPlayerDecodeErrorDidOccur(_ player: AVAudioPlayer, error: (any Error)?) {
        let one = ObjectIdentifier(player)
        Task { @MainActor in played(one, whole: false) }
    }
}
