import AVFoundation
import DrawnwayCore
import Foundation
import Observation
import os

/// What takes the sound of a clip.
@MainActor
protocol Recording: AnyObject {
    /// Until `stop`, or for as long as a clip may be. Nothing when it could not.
    func record() async -> [Int16]?
    func stop()
}

/// Records the driver's own voice, clip by clip. What was recorded stays on this phone, in a folder for each
/// language, so that it can be left and taken up again.
@MainActor @Observable
final class VoiceStudio {
    private(set) var clips: [VoiceClip] = []
    private(set) var at = 0
    private(set) var recorded: Set<String> = []
    private(set) var recording = false
    /// The last recording gave nothing that could be kept.
    private(set) var failed = false
    let language: String
    /// What is being recorded was left halfway.
    @ObservationIgnored private var abandoned = false
    @ObservationIgnored private let folder: URL
    @ObservationIgnored private let microphone: any Recording

    private static let log = Logger(subsystem: "app.drawnway", category: "studio")

    init(language: String, units: Units, folder: URL, microphone: any Recording) {
        self.language = language
        self.folder = folder.appending(path: "voice-drafts").appending(path: primaryLanguage(language))
        self.microphone = microphone
        do {
            clips = try coreLanguage(language).map { try voiceClips(language: $0, units: units) } ?? []
        } catch {
            Self.log.error("The list of clips could not be read")
        }
        recorded = Set(clips.map(\.id).filter { FileManager.default.fileExists(atPath: draft($0).path()) })
        at = clips.firstIndex { !recorded.contains($0.id) } ?? 0
    }

    var clip: VoiceClip? { clips.indices.contains(at) ? clips[at] : nil }
    var done: Bool { clip.map { recorded.contains($0.id) } ?? false }
    /// The recording of the clip on the screen.
    var file: URL? { done ? clip.map { draft($0.id) } : nil }
    /// All that was recorded, in the order it is read.
    var files: [URL] { clips.filter { recorded.contains($0.id) }.map { draft($0.id) } }

    func move(by steps: Int) {
        abandon()
        at = min(max(at + steps, 0), max(clips.count - 1, 0))
        failed = false
    }

    /// Records the clip on the screen, in place of what was recorded of it before.
    func record() async {
        guard let clip, !recording else { return }
        (recording, failed, abandoned) = (true, false, false)
        let samples = WaveAudio.trimmed(await microphone.record() ?? [])
        recording = false
        // Half a sentence does not take the place of a whole one.
        guard !abandoned else { return }
        guard !samples.isEmpty else {
            failed = true
            return
        }
        do {
            try RouteShelf.make(folder)
            try WaveAudio.file(samples).write(to: draft(clip.id), options: .atomic)
            recorded.insert(clip.id)
        } catch {
            Self.log.error("A recording could not be written")
            failed = true
        }
    }

    func stop() { if recording { microphone.stop() } }

    /// Ends without keeping it.
    func abandon() {
        guard recording else { return }
        abandoned = true
        microphone.stop()
    }

    private func draft(_ id: String) -> URL { folder.appending(path: "\(id).wav") }
}

/// The microphone of the phone.
@MainActor
final class PhoneRecorder: NSObject, Recording {
    private var recorder: AVAudioRecorder?
    private var ended: CheckedContinuation<Bool, Never>?

    /// The longest sentence takes less.
    private static let mostS = 6.0
    private static let log = Logger(subsystem: "app.drawnway", category: "studio")

    static func allowed() async -> Bool { await AVAudioApplication.requestRecordPermission() }

    override init() {
        super.init()
        #if os(iOS)
            NotificationCenter.default.addObserver(
                self, selector: #selector(interrupted), name: AVAudioSession.interruptionNotification, object: nil)
        #endif
    }

    /// A phone call took the microphone. The recorder does not tell of its end then.
    @objc nonisolated private func interrupted(_ notice: Notification) {
        #if os(iOS)
            let kind = notice.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            guard kind == AVAudioSession.InterruptionType.began.rawValue else { return }
            Task { @MainActor in
                recorder?.stop()
                finish(false)
            }
        #endif
    }

    func record() async -> [Int16]? {
        guard recorder == nil else { return nil }
        let file = URL.temporaryDirectory.appending(path: "\(UUID().uuidString).wav")
        defer {
            recorder = nil
            try? FileManager.default.removeItem(at: file)
            release()
        }
        do {
            #if os(iOS)
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(.record, mode: .default)
                try session.setActive(true)
            #endif
            let made = try AVAudioRecorder(
                url: file,
                settings: [
                    AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: WaveAudio.rate, AVNumberOfChannelsKey: 1,
                    AVLinearPCMBitDepthKey: 16, AVLinearPCMIsFloatKey: false, AVLinearPCMIsBigEndianKey: false,
                ])
            made.delegate = self
            recorder = made
            let whole = await withCheckedContinuation { waiting in
                ended = waiting
                if !made.record(forDuration: Self.mostS) { finish(false) }
            }
            return whole ? try Self.samples(of: file) : nil
        } catch {
            Self.log.error("The microphone could not record: \(error.localizedDescription, privacy: .public)")
            return nil
        }
    }

    func stop() { recorder?.stop() }

    private func finish(_ whole: Bool) {
        ended?.resume(returning: whole)
        ended = nil
    }

    private func release() {
        #if os(iOS)
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        #endif
    }

    private static func samples(of file: URL) throws -> [Int16] {
        let sound = try AVAudioFile(forReading: file, commonFormat: .pcmFormatInt16, interleaved: true)
        guard sound.length > 0,
            let buffer = AVAudioPCMBuffer(
                pcmFormat: sound.processingFormat, frameCapacity: AVAudioFrameCount(sound.length))
        else { return [] }
        try sound.read(into: buffer)
        guard let samples = buffer.int16ChannelData?[0] else { return [] }
        return Array(UnsafeBufferPointer(start: samples, count: Int(buffer.frameLength)))
    }
}

extension PhoneRecorder: AVAudioRecorderDelegate {
    nonisolated func audioRecorderDidFinishRecording(_ recorder: AVAudioRecorder, successfully whole: Bool) {
        let ending = ObjectIdentifier(recorder)
        // Told late, it is not the end of the next one.
        Task { @MainActor in if self.recorder.map(ObjectIdentifier.init) == ending { finish(whole) } }
    }
}
