import DrawnwayCore
import Foundation
import Testing

@testable import DrawnwayKit

/// Says what a test wants, one line for each time the app listens.
@MainActor final class Script: Hearing {
    var lines: [[Heard]]
    var trouble: HearingTrouble?
    /// Goes on after the line, until it is ended.
    var open = false
    private(set) var ends = 0
    private(set) var cancels = 0
    private var out: AsyncStream<Heard>.Continuation?

    init(_ lines: [Heard]...) { self.lines = lines }

    func ready() async -> HearingTrouble? { trouble }

    func words() -> AsyncStream<Heard> {
        let (words, out) = AsyncStream.makeStream(of: Heard.self)
        self.out = out
        for heard in lines.isEmpty ? [] : lines.removeFirst() { out.yield(heard) }
        if !open { out.finish() }
        return words
    }

    func end() { ends += 1 }

    func cancel() {
        cancels += 1
        out?.finish()
    }
}

/// Records what a test gives it.
@MainActor private final class Tape: Recording {
    var takes: [[Int16]?]
    init(_ takes: [Int16]?...) { self.takes = takes }
    func record() async -> [Int16]? { takes.isEmpty ? nil : takes.removeFirst() }
    func stop() {}
}

private func tone(_ count: Int, _ level: Int16 = 5_000) -> [Int16] { [Int16](repeating: level, count: count) }

@MainActor struct ListeningTests {
    @Test func whatWasSaidIsGiven() async {
        let listening = Listening(ear: Script([.some("use"), .all(" use route Home ")]), second: .milliseconds(1))
        var switched: [Bool] = []
        listening.changed = { switched.append($0) }
        #expect(await listening.listen() == "use route Home")
        #expect(listening.stage == .idle)
        #expect(switched == [true, false])
    }

    @Test func whatWasUnderstoodCountsWithoutAnEnd() async {
        let ear = Script([.some("find parking")])
        ear.open = true
        let listening = Listening(ear: ear, second: .milliseconds(1))
        #expect(await listening.listen() == "find parking")
        #expect(ear.ends > 0)
    }

    @Test func silenceEndsByItself() async {
        let ear = Script([])
        ear.open = true
        let listening = Listening(ear: ear, second: .milliseconds(1))
        #expect(await listening.listen() == nil)
        #expect(listening.stage == .failed(.noMatch))
    }

    @Test(arguments: [HearingTrouble.refused, .noLanguage])
    func whyItCannotListenIsTold(_ trouble: HearingTrouble) async {
        let ear = Script([.all("pause")])
        ear.trouble = trouble
        let listening = Listening(ear: ear)
        #expect(await listening.listen() == nil)
        #expect(listening.stage == .failed(trouble))
        #expect(ear.lines.count == 1)
    }

    @Test func calledOffItGivesNothing() async {
        let ear = Script([.some("stop")])
        ear.open = true
        let listening = Listening(ear: ear)
        let heard = Task { await listening.listen() }
        while listening.said.isEmpty { await Task.yield() }
        listening.cancel()
        #expect(await heard.value == nil)
        #expect(listening.stage == .idle)
        #expect(ear.cancels > 0)
    }
}

@MainActor struct CommandTests {
    private func commands(_ said: [Heard]..., driving: Bool = true) -> (Commands, () -> [String]) {
        let ear = Script()
        ear.lines = said
        let commands = Commands(listening: Listening(ear: ear), language: .english, second: .milliseconds(20))
        commands.setting = {
            CommandSetting(
                routes: ["Home", "Home by the river", "Work"].map { NamedRoute(id: $0, name: $0) }, driving: driving,
                hasRoute: driving)
        }
        var spoken: [String] = []
        commands.say = { spoken.append($0) }
        return (commands, { spoken })
    }

    @Test func aCommandThatChangesNothingIsCarriedOutAtOnce() async {
        let (commands, spoken) = commands([.all("pause")])
        await commands.listen()
        #expect(!commands.shown)
        #expect(commands.taken() == .plain(action: .pause))
        #expect(commands.taken() == nil)
        #expect(spoken().isEmpty)
    }

    @Test func anotherRouteWaitsForAYesByVoice() async {
        let (commands, spoken) = commands([.all("use route Work")], [.all("yes")])
        await commands.listen()
        #expect(commands.shown && commands.taken() == nil)
        #expect(spoken() == [L("command_use_ends", "Work")])
        await commands.listen()
        #expect(commands.taken() == .useRoute(route: NamedRoute(id: "Work", name: "Work")))
        #expect(!commands.shown)
    }

    @Test func aNoDropsIt() async {
        let (commands, _) = commands([.all("use route Work")], [.all("no")])
        await commands.listen()
        await commands.listen()
        #expect(!commands.shown && commands.taken() == nil)
    }

    @Test func oneOfSeveralRoutesIsPickedAndStillAsked() async throws {
        let (commands, _) = commands([.all("use route Home by")], driving: false)
        await commands.listen()
        commands.pick(NamedRoute(id: "Home", name: "Home"))
        #expect(commands.text == L("command_use", "Home"))
        commands.agree()
        #expect(commands.taken() == .useRoute(route: NamedRoute(id: "Home", name: "Home")))
    }

    @Test func aRefusalGoesByItself() async throws {
        let (commands, spoken) = commands([.all("sing a song")])
        await commands.listen()
        #expect(commands.text == L("command_unknown"))
        #expect(spoken() == [L("command_unknown")])
        for _ in 0..<200 where commands.shown { try await Task.sleep(for: .milliseconds(5)) }
        #expect(!commands.shown && commands.taken() == nil)
    }
}

@MainActor struct VoicePackTests {
    private let corner = Corner()
    private var folder: URL { corner.folder.appending(path: "packs") }
    private let manifest = PackManifest(name: "Ana", language: "en-US", author: "Ana", license: "CC0", url: nil)

    private func known(_ count: Int) throws -> [String] {
        try voiceClips(language: .english, units: .metric).prefix(count).map(\.id)
    }

    private func archive(_ clips: [(String, Data)]) throws -> URL {
        let bytes = try writeVoicePack(
            pack: VoicePack(manifest: manifest, clips: clips.map { PackClip(file: $0.0, audio: $0.1) }))
        try FileManager.default.createDirectory(at: corner.folder, withIntermediateDirectories: true)
        let file = corner.folder.appending(path: "voice.zip")
        try bytes.write(to: file)
        return file
    }

    @Test func aVoiceBroughtInIsKeptAndCanBeGivenOn() async throws {
        let ids = try known(2)
        let sound = WaveAudio.file(tone(500))
        let packs = VoicePacks(folder: folder)
        let voice = try await packs.bring(archive(ids.map { ("\($0).wav", sound) }))
        #expect(Set(voice.clips.keys) == Set(ids))
        let again = VoicePacks(folder: folder)
        await again.load()
        #expect(again.all.map(\.manifest) == [manifest])
        #expect(
            try Set(readVoicePack(archive: again.all[0].archive()).clips.map(\.file)) == Set(ids.map { "\($0).wav" }))
        try again.delete(voice.id)
        await packs.load()
        #expect(packs.all.isEmpty)
    }

    @Test func aFileThatIsNoVoiceLeavesNothingBehind() async throws {
        let packs = VoicePacks(folder: folder)
        let file = try corner.file()
        await #expect(throws: PackProblem.NotAPack) { try await packs.bring(file) }
        // A sound by its first bytes that the system cannot open.
        let broken = Data("RIFF\0\0\0\0WAVE".utf8)
        let silent = try archive([("\(known(1)[0]).wav", broken)])
        await #expect(throws: PackProblem.NoClips) { try await packs.bring(silent) }
        #expect(!packs.busy && packs.all.isEmpty)
        let left = (try? FileManager.default.contentsOfDirectory(atPath: folder.appending(path: "voices").path())) ?? []
        #expect(left.isEmpty)
    }

    private func voice(_ ids: String...) -> RecordedVoice {
        RecordedVoice(
            id: "one", manifest: manifest,
            clips: Dictionary(uniqueKeysWithValues: ids.map { ($0, URL(filePath: "/\($0).wav")) }))
    }

    private func files(_ recorded: Recorded?) -> [String]? {
        recorded?.files.map { $0.deletingPathExtension().lastPathComponent }
    }

    @Test func aSentenceIsSaidByOneVoiceOnly() {
        let then = "announce-then-between"
        #expect(files(voice("a", "b").recorded(for: ["a", "b"])) == ["a", "b"])
        #expect(voice("a").recorded(for: ["a", "b"]) == nil)
        #expect(voice("a").recorded(for: []) == nil)
        #expect(files(voice("a", "b").recorded(for: ["a", then, "b"])) == ["a", "b"])
        let first = voice("a", then).recorded(for: ["a", then, "b"])
        #expect(files(first) == ["a"] && first?.whole == false)
        #expect(voice("b", then).recorded(for: ["a", then, "b"]) == nil)
    }

    @Test func aVoiceIsTriedWithWhatItHas() {
        #expect(files(voice("a", "b").sample(of: [["a", "c"], ["b"]])) == ["b"])
        #expect(files(voice("d", "b", "c", "a").sample(of: [["x"]])) == ["a", "b", "c"])
    }

    @Test func theVoiceMadeIsTheOneHeardUntilItIsDeleted() async throws {
        let model = try corner.model()
        let voice = try await model.packs.bring(archive([("\(known(1)[0]).wav", WaveAudio.file(tone(500)))]))
        model.take(voice)
        #expect(model.settings.voice == voice.id && model.voice.chosen == nil)
        model.delete(voice)
        #expect(model.settings.voice == nil && model.packs.all.isEmpty)
        model.settings.voice = "a voice of the phone"
        #expect(model.voice.chosen == "a voice of the phone")
    }

    /// The core waits for the end of a sentence before it says the next one.
    @Test func clipsArePlayedOneAfterTheOther() async throws {
        let out = VoiceOut()
        try FileManager.default.createDirectory(at: corner.folder, withIntermediateDirectories: true)
        let clips = try ["a", "b"].map { name in
            let file = corner.folder.appending(path: "\(name).wav")
            try WaveAudio.file(tone(800, 1)).write(to: file)
            return file
        }
        var ended: [UInt64: Bool] = [:]
        out.finished = { ended[$0] = $1 }
        out.say("", language: "en", id: 1, recorded: Recorded(files: clips))
        out.say("", language: "en", id: 2, recorded: Recorded(files: [clips[0]]))
        for _ in 0..<400 where ended.count < 2 { try await Task.sleep(for: .milliseconds(10)) }
        // A machine with no sound to play on tells so, and then both still end.
        #expect(ended.count == 2)
    }

    @Test func whatIsStoppedIsToldOnce() {
        let out = VoiceOut()
        var ended: [UInt64] = []
        out.finished = { id, said in if !said { ended.append(id) } }
        out.say("one", language: "en", id: 1)
        out.say("two", language: "en", id: 2)
        out.stop(id: 1)
        #expect(ended == [1, 2])
    }
}

@MainActor struct StudioTests {
    private let corner = Corner()

    private func studio(_ tape: Tape) -> VoiceStudio {
        VoiceStudio(language: "en", units: .metric, folder: corner.folder, microphone: tape)
    }

    @Test func aClipIsKeptAndTakenUpAgain() async throws {
        let one = studio(Tape(tone(3_000), nil, tone(4_000, 20)))
        #expect(one.clips.count > 10 && one.at == 0 && one.file == nil)
        await one.record()
        let file = try #require(one.file)
        #expect(try Data(contentsOf: file) == WaveAudio.file(tone(3_000)))
        one.move(by: 1)
        await one.record()
        #expect(one.failed && !one.done)
        await one.record()
        #expect(one.failed && !one.done)
        let later = studio(Tape())
        #expect(later.at == 1 && later.files == [file])
        later.move(by: -5)
        #expect(later.at == 0)
        later.move(by: 10_000)
        #expect(later.at == later.clips.count - 1)
    }

    @Test func theSilenceAroundAVoiceIsCut() {
        let room = tone(20_000, 100)
        let margin = WaveAudio.rate * 12 / 100
        #expect(WaveAudio.trimmed(room + tone(1_000) + room).count == 1_000 + 2 * margin)
        #expect(WaveAudio.trimmed(tone(10)).count == 10)
        #expect(WaveAudio.trimmed(room).isEmpty)
        #expect(WaveAudio.trimmed([.min]).count == 1)
    }
}

@MainActor struct SpokenRouteTests {
    private let corner = Corner()

    @Test func aRouteAskedForInATripIsDrivenInPlaceOfTheOther() async throws {
        let model = try corner.model(positions: NoPositions(.allowed))
        await model.start()
        for name in ["First", "Second"] {
            await model.open(file: try corner.file(name, name: name))
        }
        let named = model.commandSetting.routes
        let (first, second) = (
            try #require(named.first { $0.name == "First" }), try #require(named.first { $0.name == "Second" })
        )
        await model.use(first)
        #expect(model.route?.name == "First" && !model.driving)
        await model.go()
        #expect(model.driving)
        await model.use(second)
        #expect(model.driving && model.route?.name == "Second" && model.arrived == nil)
        model.stop()
        await model.use(NamedRoute(id: "gone", name: "Gone"))
        #expect(model.problem == L("command_no_route"))
    }
}
