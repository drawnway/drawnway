import AVFoundation
import Foundation
import os

/// A sound that can be played.
@MainActor protocol Clip: AnyObject {
    func play() -> Bool
    func stop()
}

extension AVAudioPlayer: Clip {}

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
        let sentence: Sentence
        var players: [any Clip] = []
        var spoken: AVSpeechUtterance?
    }

    private let engine = AVSpeechSynthesizer()
    private var waiting: [Sentence] = []
    private var saying: Saying?
    private var beeper: AVAudioPlayer?
    private var waiters: [CheckedContinuation<Void, Never>] = []
    /// The voice of the phone the driver chose.
    var chosen: String?
    /// The microphone is on, and the sound of the phone is its own.
    var listens = false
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
        session(active: true)
        let voice = voice(for: sentence.language)
        if let recorded = sentence.recorded, recorded.whole || voice == nil, play(recorded.files, of: sentence) {
            return
        }
        let spoken = AVSpeechUtterance(string: sentence.text)
        spoken.voice = voice
        saying = Saying(sentence: sentence, spoken: spoken)
        engine.speak(spoken)
    }

    /// The one chosen, where it speaks the language of the sentence.
    private func voice(for language: String) -> AVSpeechSynthesisVoice? {
        let own = chosen.flatMap(AVSpeechSynthesisVoice.init(identifier:))
        if let own, primaryLanguage(own.language) == primaryLanguage(language) { return own }
        return AVSpeechSynthesisVoice(language: language)
    }

    /// All the files are opened first: a sentence that stops halfway is worse than another voice.
    private func play(_ files: [URL], of sentence: Sentence) -> Bool {
        let players = files.compactMap { try? open($0) }
        guard let first = players.first, players.count == files.count else {
            Self.log.error("A recorded voice could not be opened")
            return false
        }
        saying = Saying(sentence: sentence, players: players)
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
