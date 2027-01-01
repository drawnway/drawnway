import DrawnwayCore
import Foundation
import Testing
import os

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

    /// What happens while the driver is asked.
    var asked: () -> Void = {}

    func ready() async -> HearingTrouble? {
        asked()
        return trouble
    }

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
    var during: () -> Void = {}
    func record() async -> [Int16]? {
        during()
        return takes.isEmpty ? nil : takes.removeFirst()
    }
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

@MainActor struct TalkingAndListeningTests {
    private let corner = Corner()

    private func listening(_ model: DriveModel) -> Task<String?, Never> { Task { await model.listening.listen() } }

    /// Guidance that waits for the microphone would come after the turn.
    @Test func theMicrophoneIsOffBeforeAnythingIsSaid() async throws {
        let ear = Script([.some("find parking")])
        ear.open = true
        let model = try corner.model(ear: ear)
        let heard = listening(model)
        while model.listening.said.isEmpty { await Task.yield() }
        #expect(model.voice.listens && ear.cancels == 0)
        model.voice.say("Turn left", language: "en")
        #expect(!model.voice.listens && ear.cancels == 1)
        // What was understood until then is not lost, and the sound is not given back a second time.
        #expect(await heard.value == "find parking")
        #expect(ear.cancels == 1)
    }

    @Test func theAppDoesNotHearItself() async throws {
        let ear = Script([.all("yes")])
        let model = try corner.model(ear: ear)
        let clip = FakeClip()
        model.voice.open = { _ in clip }
        let sentence = Recorded(files: [URL(filePath: "/a")])
        model.voice.say("Turn left", language: "en", id: 900, recorded: sentence)
        let heard = listening(model)
        for _ in 0..<50 { await Task.yield() }
        #expect(ear.lines.count == 1 && !model.voice.listens)
        model.voice.played(ObjectIdentifier(clip), whole: true)
        #expect(await heard.value == "yes")
        // What only answers the driver ends at once.
        ear.lines = [[.all("no")]]
        model.voice.sample("Which route?", language: "en", recorded: sentence)
        #expect(await model.listening.listen() == "no")
        #expect(!model.voice.talking)
    }

    @Test func endedBeforeItBeganItHearsNothing() async {
        let ear = Script([.all("pause")])
        let listening = Listening(ear: ear)
        ear.asked = { listening.end() }
        #expect(await listening.listen() == nil)
        #expect(listening.stage == .idle && ear.lines.count == 1)
    }

    @Test func anEmptyEndDoesNotUndoWhatWasUnderstood() async {
        #expect(await Listening(ear: Script([.some("pause"), .all("")])).listen() == "pause")
    }

    @Test func theSpeedIsHeardOnlyWhenAskedForAndNeverMuted() {
        let settings = corner.settings
        #expect(!settings.speedIsHeard)
        (settings.speedSound, settings.muted) = (true, false)
        #expect(settings.speedIsHeard)
        settings.muted = true
        #expect(!settings.speedIsHeard)
    }
}

@MainActor private final class FakeClip: Clip {
    private(set) var plays = 0
    var works = true
    func play() -> Bool {
        plays += 1
        return works
    }
    func stop() {}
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
        let (commands, _) = commands([.all("use route Hom")], driving: false)
        await commands.listen()
        guard case .which(let found) = commands.answer else {
            Issue.record("Nothing to pick from")
            return
        }
        #expect(found.map(\.name).sorted() == ["Home", "Home by the river"])
        commands.pick(NamedRoute(id: "Home", name: "Home"))
        #expect(commands.text == L("command_use", "Home"))
        commands.agree()
        #expect(commands.taken() == .useRoute(route: NamedRoute(id: "Home", name: "Home")))
    }

    /// The car's screen ends one trip and begins another while the phone asks.
    @Test func aYesDoesNotEndAnotherTrip() async {
        let (commands, _) = commands([.all("use route Work")], [.all("use route Work")], [.all("yes")])
        var trip = 1
        commands.setting = {
            CommandSetting(routes: [NamedRoute(id: "Work", name: "Work")], driving: true, hasRoute: true, trip: trip)
        }
        await commands.listen()
        trip = 2
        commands.agree()
        #expect(!commands.shown && commands.taken() == nil)
        await commands.listen()
        trip = 3
        await commands.listen()
        #expect(!commands.shown && commands.taken() == nil)
    }

    @Test func whatIsSaidInOneTripIsNotDoneToTheNext() async {
        let (commands, _) = commands([.all("pause")])
        var trips = [1, 2]
        commands.setting = {
            CommandSetting(
                routes: [], driving: true, hasRoute: true, trip: trips.count > 1 ? trips.removeFirst() : trips[0])
        }
        await commands.listen()
        #expect(!commands.shown && commands.taken() == nil)
    }

    @Test func whatIsSaidInATripThatEndsIsDropped() async {
        let (commands, spoken) = commands([.all("pause")])
        var driving = [true, false]
        commands.setting = {
            CommandSetting(
                routes: [], driving: driving.count > 1 ? driving.removeFirst() : driving[0], hasRoute: true, trip: 1)
        }
        await commands.listen()
        #expect(!commands.shown && commands.taken() == nil && spoken().isEmpty)
    }

    @Test func whatWasAgreedToIsNotDoneToAnotherTrip() async {
        let (commands, _) = commands([.all("pause")])
        var trip = 1
        commands.setting = { CommandSetting(routes: [], driving: true, hasRoute: true, trip: trip) }
        await commands.listen()
        trip = 2
        #expect(commands.taken() == nil)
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

    @Test func aVoiceBroughtInWhileTheListIsReadStaysInIt() async throws {
        let file = try archive([("\(known(1)[0]).wav", WaveAudio.file(tone(500)))])
        let packs = VoicePacks(folder: folder)
        for _ in 0..<10 {
            async let read: Void = packs.load()
            let voice = try await packs.bring(file)
            await read
            #expect(packs.all.count { $0.id == voice.id } == 1)
        }
        #expect(packs.all.count == 10)
    }

    @Test func aVoiceDeletedWhileTheListIsReadStaysOutOfIt() async throws {
        let file = try archive([("\(known(1)[0]).wav", WaveAudio.file(tone(500)))])
        let packs = VoicePacks(folder: folder)
        let voice = try await packs.bring(file)
        let read = Task { await packs.load() }
        await Task.yield()
        // The list is read by now, and not taken yet.
        packs.files.sync {}
        try packs.delete(voice.id)
        await read.value
        #expect(packs.all.isEmpty)
    }

    /// Past what a pack may hold, it is refused before it is kept and not when it is handed on.
    @Test func aVoiceTooLargeToHandOnIsNotKept() async throws {
        let sound = WaveAudio.file([Int16](repeating: 0, count: 950_000))
        try FileManager.default.createDirectory(at: corner.folder, withIntermediateDirectories: true)
        let clips = try known(34).map { id in
            let file = corner.folder.appending(path: "\(id).wav")
            try sound.write(to: file)
            return file
        }
        let packs = VoicePacks(folder: folder)
        await #expect(throws: PackProblem.TooLarge) { try await packs.make(manifest, of: clips) }
        #expect(packs.all.isEmpty)
    }

    @Test func aFileThatIsNoVoiceLeavesNothingBehind() async throws {
        let packs = VoicePacks(folder: folder)
        let file = try corner.file()
        await #expect(throws: PackProblem.NotAPack) { try await packs.bring(file) }
        // A sound by its first bytes that the system cannot open.
        let broken = Data("OggS".utf8) + Data(count: 25) + Data("vorbis".utf8)
        let silent = try archive([("\(known(1)[0]).ogg", broken)])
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
    @Test func clipsArePlayedOneAfterTheOther() {
        let out = VoiceOut()
        let clips = [FakeClip(), FakeClip(), FakeClip()]
        var opened = 0
        out.open = { _ in
            defer { opened += 1 }
            return clips[opened]
        }
        var ended: [UInt64] = []
        out.finished = { if $1 { ended.append($0) } }
        let file = URL(filePath: "/a")
        out.say("", language: "en", id: 1, recorded: Recorded(files: [file, file]))
        out.say("", language: "en", id: 2, recorded: Recorded(files: [file]))
        #expect(clips.map(\.plays) == [1, 0, 0])
        out.played(ObjectIdentifier(clips[0]), whole: true)
        #expect(clips.map(\.plays) == [1, 1, 0] && ended.isEmpty)
        out.played(ObjectIdentifier(clips[1]), whole: true)
        #expect(clips.map(\.plays) == [1, 1, 1] && ended == [1])
        // Told of a sound that ended long ago it does nothing.
        out.played(ObjectIdentifier(clips[0]), whole: true)
        out.played(ObjectIdentifier(clips[2]), whole: true)
        #expect(ended == [1, 2] && !out.talking)
    }

    @Test func aClipThatDoesNotPlayEndsItsSentence() {
        let out = VoiceOut()
        let clips = [FakeClip(), FakeClip()]
        clips[1].works = false
        var opened = 0
        out.open = { _ in
            defer { opened += 1 }
            return clips[opened]
        }
        var ended: [Bool] = []
        out.finished = { ended.append($1) }
        out.say("", language: "en", id: 1, recorded: Recorded(files: [URL(filePath: "/a"), URL(filePath: "/b")]))
        out.played(ObjectIdentifier(clips[0]), whole: true)
        #expect(ended == [false] && !out.talking)
    }

    /// The system can take a minute to find its own voice, which no sentence of a recorded one may wait for.
    @Test func aRecordedSentenceDoesNotWaitForTheVoiceOfThePhone() async {
        let out = VoiceOut()
        let (clip, asked) = (FakeClip(), OSAllocatedUnfairLock(initialState: 0))
        out.open = { _ in clip }
        out.find = { _, _ in
            asked.withLock { $0 += 1 }
            return nil
        }
        out.say("", language: "en", id: 1, recorded: Recorded(files: [URL(filePath: "/a")]))
        #expect(clip.plays == 1 && asked.withLock { $0 } == 0)
        out.played(ObjectIdentifier(clip), whole: true)
        // Only a part of this one is recorded: the phone says it, if it has a voice that can.
        out.say("", language: "en", id: 2, recorded: Recorded(files: [URL(filePath: "/a")], whole: false))
        #expect(out.talking && clip.plays == 1)
        for _ in 0..<1_000 where clip.plays < 2 { await Task.yield() }
        #expect(clip.plays == 2 && asked.withLock { $0 } == 1)
    }

    /// Told after the turn it is of no use.
    @Test func aSentenceDoesNotWaitLongForTheVoiceOfThePhone() async throws {
        let out = VoiceOut()
        let (clip, held) = (FakeClip(), Gate())
        await held.close()
        out.patience = .milliseconds(20)
        out.open = { _ in clip }
        out.find = { _, _ in
            await held.pass()
            return nil
        }
        out.say("", language: "en", id: 1, recorded: Recorded(files: [URL(filePath: "/a")], whole: false))
        #expect(clip.plays == 0)
        for _ in 0..<100 where clip.plays == 0 { try await Task.sleep(for: .milliseconds(10)) }
        #expect(clip.plays == 1)
        // The voice that comes late says nothing a second time.
        await held.open()
        for _ in 0..<50 { await Task.yield() }
        #expect(clip.plays == 1 && out.talking)
    }

    /// The synthesizer would look for the voice by itself then, and hold the screen for as long.
    @Test func aSentenceWithNoVoiceInTimeIsLeftOut() async throws {
        let out = VoiceOut()
        let (held, asked) = (Gate(), OSAllocatedUnfairLock(initialState: 0))
        await held.close()
        out.patience = .milliseconds(20)
        out.find = { _, _ in
            asked.withLock { $0 += 1 }
            await held.pass()
            return nil
        }
        var ended: [UInt64: Bool] = [:]
        out.finished = { ended[$0] = $1 }
        out.say("", language: "en", id: 1)
        out.say("", language: "en", id: 2)
        for _ in 0..<100 where ended.count < 2 { try await Task.sleep(for: .milliseconds(10)) }
        #expect(ended == [1: false, 2: false] && !out.talking)
        #expect(asked.withLock { $0 } == 1)
        await held.open()
    }

    @Test func aSentenceStoppedWhileItsVoiceIsLookedForIsNotSaid() async throws {
        let out = VoiceOut()
        let (clip, held) = (FakeClip(), Gate())
        await held.close()
        out.open = { _ in clip }
        out.find = { _, _ in
            await held.pass()
            return nil
        }
        var ended: [Bool] = []
        out.finished = { ended.append($1) }
        out.say("", language: "en", id: 1, recorded: Recorded(files: [URL(filePath: "/a")], whole: false))
        try await held.waited(1)
        out.stop(id: 1)
        await held.open()
        for _ in 0..<50 { await Task.yield() }
        #expect(ended == [false] && clip.plays == 0 && !out.talking)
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

    @Test func halfASentenceIsNotKept() async throws {
        let tape = Tape(tone(3_000), tone(500))
        let one = studio(tape)
        await one.record()
        let file = try #require(one.file)
        tape.during = { one.move(by: 1) }
        await one.record()
        #expect(try Data(contentsOf: file) == WaveAudio.file(tone(3_000)))
        #expect(one.recorded.count == 1 && one.at == 1 && !one.failed && !one.recording)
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
        model.simulate()
        await model.use(first)
        #expect(!model.driving && model.route?.name == "First")
        await model.use(NamedRoute(id: "gone", name: "Gone"))
        #expect(model.problem == L("command_no_route"))
    }
}
