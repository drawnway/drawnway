import AVFoundation
import Foundation
import os

/// Says what the core asks with the voice of the phone, over the music, which goes quiet meanwhile.
@MainActor
final class VoiceOut: NSObject {
    private let voice = AVSpeechSynthesizer()
    private var saying: [ObjectIdentifier: UInt64] = [:]
    /// Called when a sentence ended, said whole or not.
    var finished: (_ id: UInt64, _ said: Bool) -> Void = { _, _ in }

    private static let log = Logger(subsystem: "app.drawnway", category: "voice")

    override init() {
        super.init()
        voice.delegate = self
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

    func say(_ text: String, language: String, id: UInt64) {
        let sentence = AVSpeechUtterance(string: text)
        sentence.voice = AVSpeechSynthesisVoice(language: language)
        saying[ObjectIdentifier(sentence)] = id
        session(active: true)
        voice.speak(sentence)
    }

    func stop(id: UInt64) {
        if saying.values.contains(id) { silence() }
    }

    /// Ends what is said and all that waits. The system tells nothing of a sentence not yet begun, and
    /// one never ended would keep the music quiet.
    private func silence() {
        voice.stopSpeaking(at: .immediate)
        for sentence in Array(saying.keys) { ended(sentence, said: false) }
    }

    private func ended(_ sentence: ObjectIdentifier, said: Bool) {
        guard let id = saying.removeValue(forKey: sentence) else { return }
        finished(id, said)
        if saying.isEmpty { session(active: false) }
    }

    /// Held only while something is said, so that the music comes back right after.
    private func session(active: Bool) {
        #if os(iOS)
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
        Task { @MainActor in ended(one, said: true) }
    }

    nonisolated func speechSynthesizer(_ voice: AVSpeechSynthesizer, didCancel sentence: AVSpeechUtterance) {
        let one = ObjectIdentifier(sentence)
        Task { @MainActor in ended(one, said: false) }
    }
}
