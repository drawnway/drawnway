import AVFoundation
import DrawnwayCore
import Foundation
import Observation
import os

/// "pt" of "pt-BR".
func primaryLanguage(_ tag: String) -> String {
    tag.split(whereSeparator: { $0 == "-" || $0 == "_" }).first?.lowercased() ?? ""
}

/// The language of the core, where it speaks the one of the tag.
func coreLanguage(_ tag: String) -> Language? {
    switch primaryLanguage(tag) {
    case "en": .english
    case "pt": .portugueseBrazil
    case "es": .spanish
    case "zh": .chineseSimplified
    default: nil
    }
}

/// What a recorded voice has of a sentence. Not `whole`: only the first of its two instructions, to be heard
/// when the phone has no voice that can say them both.
struct Recorded: Equatable {
    let files: [URL]
    var whole = true
}

/// A recorded voice kept on this phone.
struct RecordedVoice: Identifiable, Equatable, Sendable {
    let id: String
    let manifest: PackManifest
    /// By the id of the clip.
    let clips: [String: URL]

    /// Says "then" between two instructions. Packs from before it was asked for have none.
    private static let then = "announce-then-between"
    private static let sampleClips = 3

    /// What to say a sentence made of `ids` with. Nothing when not even its first instruction is here: it is
    /// then said by the phone, so that one sentence never has two voices.
    func recorded(for ids: [String]) -> Recorded? {
        if let all = files(for: ids) { return Recorded(files: all) }
        guard let first = ids.firstIndex(of: Self.then) else { return nil }
        return all(Array(ids[..<first])).map { Recorded(files: $0, whole: false) }
    }

    /// To try the voice: the first of the sentences it can say, or a few of its clips.
    func sample(of sentences: [[String]]) -> Recorded {
        let sentence = sentences.lazy.compactMap { files(for: $0) }.first
        return Recorded(
            files: sentence ?? clips.sorted { $0.key < $1.key }.prefix(Self.sampleClips).map(\.value))
    }

    /// As a file another person can bring in.
    func archive() throws -> Data {
        try writeVoicePack(
            pack: VoicePack(
                manifest: manifest,
                clips: clips.values.map { PackClip(file: $0.lastPathComponent, audio: try Data(contentsOf: $0)) }))
    }

    /// Two instructions are clear without the word between them, so that one may be missing.
    private func files(for ids: [String]) -> [URL]? {
        all(ids) ?? (ids.contains(Self.then) ? all(ids.filter { $0 != Self.then }) : nil)
    }

    private func all(_ ids: [String]) -> [URL]? {
        let files = ids.compactMap { clips[$0] }
        return files.isEmpty || files.count != ids.count ? nil : files
    }
}

extension PackProblem {
    /// What the core or the file system threw.
    init(_ error: any Error) { self = error as? PackProblem ?? .Failed }

    var text: String {
        switch self {
        case .TooLarge: L("voice_problem_too_large")
        case .NotAPack: L("voice_problem_not_pack")
        case .BadEntry: L("voice_problem_entry")
        case .NoManifest: L("voice_problem_no_manifest")
        case .BadManifest: L("voice_problem_manifest")
        case .UnsupportedLanguage: L("voice_problem_language")
        case .NoClips: L("voice_problem_no_clips")
        case .Failed: L("voice_problem_failed")
        }
    }
}

/// The recorded voices, made here or by others. They stay on this phone.
@MainActor @Observable
final class VoicePacks {
    private(set) var all: [RecordedVoice] = []
    /// How many are being read or written.
    private var running = 0
    /// How often a voice came or went.
    @ObservationIgnored private var changes = 0
    @ObservationIgnored private let folder: URL
    /// One thing at a time: reading the list throws away what is half written. The files also keep the
    /// thread waiting, which the threads of the tasks must not.
    @ObservationIgnored private let files = DispatchQueue(label: "app.drawnway.voices", qos: .userInitiated)

    /// The largest archive that is read. The core refuses it too, but only once it is in memory.
    nonisolated private static let mostBytes = 30 * 1024 * 1024
    private static let log = Logger(subsystem: "app.drawnway", category: "voices")

    init(folder: URL) { self.folder = folder.appending(path: "voices") }

    var busy: Bool { running > 0 }

    subscript(id: String?) -> RecordedVoice? { all.first { $0.id == id } }

    func load() async {
        let store = PackStore(folder: folder)
        var before: Int
        // Read again when a voice came or went meanwhile: the list read would not know of it.
        repeat {
            before = changes
            all = await onFiles { store.list() }
        } while before != changes
    }

    /// Takes the pack of a file the driver picked.
    func bring(_ file: URL) async throws(PackProblem) -> RecordedVoice {
        try await work { store in
            let open = file.startAccessingSecurityScopedResource()
            defer { if open { file.stopAccessingSecurityScopedResource() } }
            let handle = try FileHandle(forReadingFrom: file)
            defer { try? handle.close() }
            let archive = try handle.read(upToCount: Self.mostBytes + 1) ?? Data()
            return try store.keep(readVoicePack(archive: archive))
        }
    }

    /// Makes a voice of what was recorded here.
    func make(_ manifest: PackManifest, of clips: [URL]) async throws(PackProblem) -> RecordedVoice {
        try await work { store in
            let manifest = try checkedManifest(manifest: manifest)
            let clips = try clips.map { PackClip(file: $0.lastPathComponent, audio: try Data(contentsOf: $0)) }
            let pack = VoicePack(manifest: manifest, clips: clips)
            // A voice that could not be handed on is told of now, with its recordings still there.
            _ = try writeVoicePack(pack: pack)
            return try store.keep(pack)
        }
    }

    /// Brings back a voice of a backup. One that is here already stays.
    func restore(_ archive: Data, id: String) async -> Bool {
        let id = UUID(uuidString: id)?.uuidString ?? UUID().uuidString
        if self[id] != nil { return true }
        return (try? await work { try $0.keep(readVoicePack(archive: archive), id: id) }) != nil
    }

    func delete(_ id: String) throws(PackProblem) {
        do { try PackStore(folder: folder).delete(id) } catch { throw PackProblem(error) }
        changes += 1
        all.removeAll { $0.id == id }
    }

    private func onFiles<Found: Sendable>(_ task: @escaping @Sendable () -> Found) async -> Found {
        await withCheckedContinuation { done in
            files.async { done.resume(returning: task()) }
        }
    }

    private func work(
        _ task: @escaping @Sendable (PackStore) throws -> RecordedVoice
    ) async throws(PackProblem) -> RecordedVoice {
        running += 1
        defer { running -= 1 }
        let store = PackStore(folder: folder)
        let result = await onFiles { () -> Result<RecordedVoice, PackProblem> in
            do { return .success(try task(store)) } catch { return .failure(PackProblem(error)) }
        }
        let voice = try result.get()
        changes += 1
        all = (all.filter { $0.id != voice.id } + [voice]).sorted(by: PackStore.before)
        return voice
    }
}

/// The voices as files: a folder for each, with its clips and what it says of itself.
struct PackStore: Sendable {
    let folder: URL

    private static let manifest = "voice.json"
    /// A voice still being written. One left by an app that was closed is thrown away.
    private static let unfinished = "new-"

    private struct Kept: Codable {
        let name: String
        let language: String
        let author: String
        let license: String
        let url: String?
    }

    static func before(_ one: RecordedVoice, _ other: RecordedVoice) -> Bool {
        (one.manifest.name.lowercased(), one.id) < (other.manifest.name.lowercased(), other.id)
    }

    func list() -> [RecordedVoice] {
        let found = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
        for left in found where left.lastPathComponent.hasPrefix(Self.unfinished) {
            try? FileManager.default.removeItem(at: left)
        }
        return found.filter { !$0.lastPathComponent.hasPrefix(Self.unfinished) }.compactMap(read).sorted(
            by: Self.before)
    }

    /// Keeps what of a pack this phone can play. All of it or nothing.
    func keep(_ pack: VoicePack, id: String = UUID().uuidString) throws -> RecordedVoice {
        let new = folder.appending(path: Self.unfinished + id)
        defer { try? FileManager.default.removeItem(at: new) }
        try RouteShelf.make(new)
        let said = pack.manifest
        let kept = Kept(
            name: said.name, language: said.language, author: said.author, license: said.license, url: said.url)
        try JSONEncoder().encode(kept).write(to: new.appending(path: Self.manifest), options: Self.writing)
        var any = false
        for clip in pack.clips {
            let file = new.appending(path: clip.file)
            try clip.audio.write(to: file, options: Self.writing)
            // Not every version of the system opens every format.
            if (try? AVAudioFile(forReading: file)) != nil {
                any = true
            } else {
                try FileManager.default.removeItem(at: file)
            }
        }
        guard any else { throw PackProblem.NoClips }
        let home = folder.appending(path: id)
        try FileManager.default.moveItem(at: new, to: home)
        guard let voice = read(home) else { throw PackProblem.Failed }
        return voice
    }

    func delete(_ id: String) throws { try FileManager.default.removeItem(at: folder.appending(path: id)) }

    /// Guidance goes on with the phone locked.
    private static let writing: Data.WritingOptions = [.atomic, .completeFileProtectionUntilFirstUserAuthentication]

    private func read(_ home: URL) -> RecordedVoice? {
        guard let bytes = try? Data(contentsOf: home.appending(path: Self.manifest)),
            let kept = try? JSONDecoder().decode(Kept.self, from: bytes),
            let files = try? FileManager.default.contentsOfDirectory(at: home, includingPropertiesForKeys: nil)
        else { return nil }
        let clips = files.filter { ["wav", "ogg"].contains($0.pathExtension) }
            .map { ($0.deletingPathExtension().lastPathComponent, $0) }
        guard !clips.isEmpty else { return nil }
        return RecordedVoice(
            id: home.lastPathComponent,
            manifest: PackManifest(
                name: kept.name, language: kept.language, author: kept.author, license: kept.license, url: kept.url),
            clips: Dictionary(clips) { first, _ in first })
    }
}
