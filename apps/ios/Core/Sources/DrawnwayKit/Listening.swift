import AVFoundation
import Foundation
import Observation
import Speech
import SwiftUI
import os

enum HearingTrouble: Equatable, Sendable {
    case noMatch, noLanguage, refused, failed

    var text: String {
        switch self {
        case .noMatch: L("voice_search_no_match")
        case .noLanguage: L("voice_search_no_language")
        case .refused: L("voice_record_refused")
        case .failed: L("voice_search_failed")
        }
    }
}

enum Heard: Equatable, Sendable {
    /// What was understood until now. It may still change.
    case some(String)
    case all(String)
    case nothing(HearingTrouble)
}

/// What turns speech into text.
@MainActor
protocol Hearing: AnyObject {
    /// Asks the driver if it must. Nothing when it can begin.
    func ready() async -> HearingTrouble?
    /// Ends by itself after `.all` or `.nothing`.
    func words() -> AsyncStream<Heard>
    /// Takes no more sound. What was understood of it still comes.
    func end()
    func cancel()
}

/// One turn of listening after the other. It ends by itself when the driver has said what they wanted.
@MainActor @Observable
final class Listening {
    enum Stage: Equatable {
        case idle, listening
        case failed(HearingTrouble)
    }

    private(set) var stage = Stage.idle
    /// What was understood until now.
    private(set) var said = ""
    /// Told when the microphone goes on and off.
    @ObservationIgnored var changed: (_ on: Bool) -> Void = { _ in }
    /// Whether the app is saying something, which the microphone would hear, and the wait for its end.
    @ObservationIgnored var talking: () -> Bool = { false }
    @ObservationIgnored var silent: () async -> Void = {}
    @ObservationIgnored private let ear: any Hearing
    @ObservationIgnored private let second: Duration
    @ObservationIgnored private var quiet: Task<Void, Never>?
    @ObservationIgnored private var turn = 0
    /// The microphone is on, and the driver has not ended it.
    @ObservationIgnored private var live = false
    /// Ended before the microphone was on.
    @ObservationIgnored private var ended = false

    /// How long is waited for a first word, and after the last one.
    private static let firstWordS = 7.0
    private static let lastWordS = 1.5
    private static let mostS = 20.0
    /// How long what was said may still take to be understood.
    private static let answerS = 3.0

    init(ear: any Hearing, second: Duration = .seconds(1)) {
        self.ear = ear
        self.second = second
    }

    var on: Bool { stage == .listening }

    /// What was said. Nothing when it was called off or not understood, which `stage` then tells.
    func listen() async -> String? {
        guard !on else { return nil }
        turn += 1
        let mine = turn
        stage = .listening
        said = ""
        ended = false
        let trouble = await ear.ready()
        guard mine == turn else { return nil }
        if let trouble { return over(trouble) }
        // Nothing may come between the last look and the microphone.
        while talking() { await silent() }
        guard mine == turn else { return nil }
        guard !ended, !Task.isCancelled else {
            stage = .idle
            return nil
        }
        live = true
        changed(true)
        var (text, problem) = (String?.none, HearingTrouble.noMatch)
        let words = ear.words()
        let most = Task { [second] in
            do { try await Task.sleep(for: second * Self.mostS) } catch { return }
            ear.end()
        }
        defer { most.cancel() }
        endAfter(Self.firstWordS)
        loop: for await heard in words {
            guard mine == turn else { return nil }
            switch heard {
            case .some(let part):
                said = part
                endAfter(Self.lastWordS)
            case .all(let whole):
                text = whole
                break loop
            case .nothing(let why):
                problem = why
                break loop
            }
        }
        guard mine == turn else { return nil }
        release()
        // The last answer can be empty although words were understood before it.
        let whole =
            [text ?? "", said].map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .first { !$0.isEmpty } ?? ""
        if Task.isCancelled {
            stage = .idle
            return nil
        }
        guard !whole.isEmpty else { return over(problem) }
        stage = .idle
        return whole
    }

    /// The driver has said it all.
    func end() {
        guard on else { return }
        if live { endAfter(0) } else { ended = true }
    }

    /// The app has something to say, and it does not wait: the microphone is off when this returns. What was
    /// understood until now still counts.
    func giveWay() { release() }

    /// Nobody waits for it any more.
    func cancel() {
        turn += 1
        release()
        stage = .idle
    }

    private func release() {
        guard live else { return }
        live = false
        quiet?.cancel()
        ear.cancel()
        changed(false)
    }

    private func over(_ trouble: HearingTrouble) -> String? {
        stage = .failed(trouble)
        AccessibilityNotification.Announcement(trouble.text).post()
        return nil
    }

    private func endAfter(_ seconds: Double) {
        quiet?.cancel()
        quiet = Task { [second, ear] in
            do {
                if seconds > 0 { try await Task.sleep(for: second * seconds) }
                ear.end()
                try await Task.sleep(for: second * Self.answerS)
            } catch { return }
            ear.cancel()
        }
    }
}

/// The recognizer of the phone, used only where it works without sending the sound anywhere.
@MainActor
final class PhoneHearing: Hearing {
    private let language: String
    private var engine: AVAudioEngine?
    private var recognizer: SFSpeechRecognizer?
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private var out: AsyncStream<Heard>.Continuation?

    private static let log = Logger(subsystem: "app.drawnway", category: "hearing")
    private static let regions = ["en": "US", "pt": "BR", "es": "ES", "zh": "CN"]

    init(language: String) { self.language = language }

    func ready() async -> HearingTrouble? {
        guard await AVAudioApplication.requestRecordPermission(), await Self.allowed() else { return .refused }
        // Known only after the yes.
        guard let found = onPhone() else { return .noLanguage }
        recognizer = found
        return nil
    }

    /// Off the main actor, where the system answers.
    nonisolated private static func allowed() async -> Bool {
        await withCheckedContinuation { asked in
            SFSpeechRecognizer.requestAuthorization { asked.resume(returning: $0 == .authorized) }
        }
    }

    /// In the way the language is spoken where the phone is from, or else in the one most use.
    private func onPhone() -> SFSpeechRecognizer? {
        let primary = primaryLanguage(language)
        let regions = [Locale.current.region?.identifier, Self.regions[primary]]
        let known = SFSpeechRecognizer.supportedLocales().filter { primaryLanguage($0.identifier) == primary }
        let rank = { (locale: Locale) in regions.firstIndex(of: locale.region?.identifier) ?? regions.count }
        return known.sorted { (rank($0), $0.identifier) < (rank($1), $1.identifier) }.lazy
            .compactMap(SFSpeechRecognizer.init(locale:))
            .first { $0.supportsOnDeviceRecognition && $0.isAvailable }
    }

    func words() -> AsyncStream<Heard> {
        let (words, out) = AsyncStream.makeStream(of: Heard.self, bufferingPolicy: .bufferingNewest(8))
        self.out = out
        do {
            #if os(iOS)
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(
                    .playAndRecord, mode: .measurement,
                    options: [.duckOthers, .defaultToSpeaker, .allowBluetoothHFP, .allowBluetoothA2DP])
                try session.setActive(true, options: .notifyOthersOnDeactivation)
            #endif
            let engine = AVAudioEngine()
            self.engine = engine
            // Without a microphone the system would stop the app.
            guard let recognizer, engine.inputNode.outputFormat(forBus: 0).sampleRate > 0 else {
                throw CocoaError(.featureUnsupported)
            }
            let request = SFSpeechAudioBufferRecognitionRequest()
            request.requiresOnDeviceRecognition = true
            request.shouldReportPartialResults = true
            self.request = request
            Self.feed(engine.inputNode, to: request)
            task = Self.recognize(request, with: recognizer, into: out)
            engine.prepare()
            try engine.start()
        } catch {
            Self.log.error("The microphone could not be used: \(error.localizedDescription, privacy: .public)")
            out.yield(.nothing(.failed))
            out.finish()
        }
        return words
    }

    /// Off the main actor: the system hands the sound over on a thread of its own.
    nonisolated private static func feed(
        _ microphone: AVAudioInputNode, to request: SFSpeechAudioBufferRecognitionRequest
    ) {
        microphone.installTap(onBus: 0, bufferSize: 4096, format: nil) { sound, _ in request.append(sound) }
    }

    nonisolated private static func recognize(
        _ request: SFSpeechAudioBufferRecognitionRequest, with recognizer: SFSpeechRecognizer,
        into out: AsyncStream<Heard>.Continuation
    ) -> SFSpeechRecognitionTask {
        recognizer.recognitionTask(with: request) { result, error in
            if let result {
                let text = result.bestTranscription.formattedString
                out.yield(result.isFinal ? .all(text) : .some(text))
                if result.isFinal { out.finish() }
            } else if error != nil {
                // Silence is an error to the system too. What was understood before it still counts.
                out.yield(.nothing(.noMatch))
                out.finish()
            }
        }
    }

    func end() {
        engine?.inputNode.removeTap(onBus: 0)
        engine?.stop()
        request?.endAudio()
    }

    func cancel() {
        guard out != nil else { return }
        end()
        task?.cancel()
        out?.finish()
        (engine, request, task, out) = (nil, nil, nil, nil)
        #if os(iOS)
            do {
                try AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
            } catch {
                Self.log.error("The sound was not given back: \(error.localizedDescription, privacy: .public)")
            }
        #endif
    }
}

extension DriveModel {
    /// What a screen test says, in the place of a microphone. Nothing outside of one.
    static var ear: (any Hearing)? {
        #if DEBUG
            ProcessInfo.processInfo.environment["DW_SAID"].map {
                ScriptedHearing($0.components(separatedBy: "\n"))
            }
        #else
            nil
        #endif
    }
}

#if DEBUG
    /// Hears what a screen test wrote: a simulator has neither voice nor recognizer. Each line once.
    @MainActor
    final class ScriptedHearing: Hearing {
        private var lines: [String]

        init(_ lines: [String]) { self.lines = lines }

        func ready() async -> HearingTrouble? { nil }

        func words() -> AsyncStream<Heard> {
            let heard: Heard = lines.isEmpty ? .nothing(.noMatch) : .all(lines.removeFirst())
            return AsyncStream { out in
                out.yield(heard)
                out.finish()
            }
        }

        func end() {}
        func cancel() {}
    }
#endif
