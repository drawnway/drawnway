import DrawnwayCore
import Foundation
import Testing
import os

@testable import DrawnwayKit

/// A WebDAV folder in memory, with one user.
private final class Shelf: Sendable {
    struct State {
        var files: [String: Data] = [:]
        var marks: [String: Int] = [:]
        var lastMark = 0
        var asked: [String] = []
        /// Answers this to everything.
        var code: Int?
        var gone = false
        /// What another phone writes once a file was sent here, before it is put in its place.
        var meanwhile: Data?
        /// The same, right after it was put in its place.
        var after: Data?
        /// Answers nothing more once the file is in its place.
        var silentAfter = false
        /// Waits here before it answers.
        var gate: Gate?
    }

    let state = OSAllocatedUnfairLock(initialState: State())
    static let user = "Basic " + Data("ana:se:cret".utf8).base64EncodedString()

    func put(_ bytes: Data) { state.withLock { Self.write(bytes, "drawnway-backup.zip", &$0) } }
    var backup: Data? { state.withLock { $0.files["drawnway-backup.zip"] } }
    func asked() -> [String] {
        state.withLock { state in
            defer { state.asked = [] }
            return state.asked
        }
    }

    private static func write(_ bytes: Data, _ name: String, _ state: inout State) {
        state.files[name] = bytes
        state.lastMark += 1
        state.marks[name] = state.lastMark
    }

    func ask(_ request: URLRequest, _ body: Data?) throws -> (Data, HTTPURLResponse) {
        let url = try #require(request.url)
        let method = request.httpMethod ?? "GET"
        return try state.withLock { state in
            state.asked.append(method)
            if state.gone { throw URLError(.cannotConnectToHost) }
            let name = url.lastPathComponent
            var (code, answer, headers) = (200, Data(), [String: String]())
            if let always = state.code {
                code = always
            } else if request.value(forHTTPHeaderField: "Authorization") != Self.user {
                code = 401
            } else if !url.path().hasPrefix("/dav/maps") {
                code = method == "PUT" ? 409 : 404
            } else {
                switch method {
                case "PROPFIND": code = 207
                case "PUT":
                    Self.write(body ?? Data(), name, &state)
                    if let other = state.meanwhile { Self.write(other, "drawnway-backup.zip", &state) }
                    code = 201
                case "MOVE":
                    let to = request.value(forHTTPHeaderField: "Destination").flatMap(URL.init)?.lastPathComponent ?? ""
                    let same = state.marks[to].map { "([\"\($0)\"])" }
                    let wanted = request.value(forHTTPHeaderField: "If").map {
                        $0.split(separator: " ").last.map(String.init)
                    }
                    if let wanted, wanted != same {
                        code = 412
                    } else if request.value(forHTTPHeaderField: "Overwrite") == "F", same != nil {
                        code = 412
                    } else if let bytes = state.files.removeValue(forKey: name) {
                        Self.write(bytes, to, &state)
                        if let other = state.after { Self.write(other, to, &state) }
                        if state.silentAfter { state.gone = true }
                        code = 201
                    } else {
                        code = 404
                    }
                default:
                    if let bytes = state.files[name] {
                        headers["ETag"] = state.marks[name].map { "\"\($0)\"" }
                        if method == "GET" { answer = bytes }
                        if method == "DELETE" { state.files[name] = nil }
                    } else {
                        code = 404
                    }
                }
            }
            let response = HTTPURLResponse(url: url, statusCode: code, httpVersion: nil, headerFields: headers)
            return (answer, try #require(response))
        }
    }
}

@MainActor
struct ServerTests {
    private let shelf = Shelf()
    private let address = "cloud.example.org/dav/maps"

    /// One phone, with what it kept of the server.
    @MainActor private final class Phone {
        let model: DriveModel
        let backups: Backups
        private let corner = Corner()
        private let held = Held()
        var now = Date(timeIntervalSince1970: 1_800_000_000)

        final class Held: Sendable { let secrets = OSAllocatedUnfairLock(initialState: [String: String]()) }

        init(_ shelf: Shelf, keeps: Bool = true) async throws {
            model = try corner.model()
            backups = Backups(
                model: model, folder: corner.folder,
                secrets: Secrets(
                    read: { [held] name in held.secrets.withLock { $0[name] } },
                    write: { [held] secret, name in
                        if keeps { held.secrets.withLock { $0[name] = secret } }
                        return keeps
                    },
                    delete: { [held] name in held.secrets.withLock { $0[name] = nil } }),
                ask: { request, body in
                    await shelf.state.withLock { $0.gate }?.pass()
                    return try shelf.ask(request, body)
                })
            backups.clock = { [unowned self] in now }
            await model.start()
        }

        var secrets: [String: String] { held.secrets.withLock { $0 } }
        func save(_ name: String) throws {
            try model.saved.keep(
                FoundPlace(
                    name: name, detail: "", point: Point(lat: 48.9, lng: 2.3), awayM: nil, isStreet: false,
                    approximate: false))
        }
    }

    @Test func aBackupGoesToTheServerAndComesBackOnAnotherPhone() async throws {
        let old = try await Phone(shelf)
        await old.backups.connect(address, "ana", "se:cret")
        #expect(old.backups.server == "https://cloud.example.org/dav/maps" && old.backups.news == nil)
        try old.save("Mill")
        await old.backups.send()
        #expect(old.backups.news == .saved(whole: true) && old.backups.sentAt == old.now)
        #expect(shelf.asked() == ["PROPFIND", "PUT", "MOVE", "GET"])
        // Nothing of the sending is left there.
        #expect(shelf.state.withLock { Array($0.files.keys) } == ["drawnway-backup.zip"])

        let new = try await Phone(shelf)
        await new.backups.connect(address, "ana", "se:cret")
        await new.backups.bringBack()
        #expect(new.backups.news == .restored(whole: true))
        #expect(new.model.saved.all.map(\.name) == ["Mill"])

        await new.backups.delete()
        #expect(new.backups.news == .deleted && shelf.backup == nil)
        await new.backups.bringBack()
        #expect(new.backups.news == .failed(.noBackup))
    }

    @Test func changesGoByThemselvesAndNeverOverAnotherPhone() async throws {
        let phone = try await Phone(shelf)
        await phone.backups.connect(address, "ana", "se:cret")
        await phone.backups.sendChanges()
        #expect(shelf.backup == nil)
        await phone.backups.set(auto: true)
        #expect(shelf.backup != nil)
        _ = shelf.asked()

        phone.now += 20 * 60
        await phone.backups.sendChanges()
        #expect(shelf.asked().isEmpty)

        try phone.save("Mill")
        let before = shelf.backup
        await phone.backups.sendChanges()
        #expect(shelf.backup != before)
        // Not more often than the privacy page says.
        try phone.save("Barn")
        phone.now += 14 * 60
        _ = shelf.asked()
        await phone.backups.sendChanges()
        #expect(shelf.asked().isEmpty)

        let theirs = Data("of another phone".utf8)
        shelf.put(theirs)
        phone.now += 60
        await phone.backups.sendChanges()
        #expect(shelf.backup == theirs && phone.backups.news == .failed(.changed))

        // By hand the driver says which one stays.
        await phone.backups.send()
        #expect(shelf.backup != theirs && phone.backups.news == .saved(whole: true))

        // Another phone sends while this one does.
        shelf.state.withLock { $0.meanwhile = theirs }
        try phone.save("Dam")
        phone.now += 15 * 60
        await phone.backups.sendChanges()
        #expect(shelf.backup == theirs && phone.backups.news == .failed(.changed))
    }

    private func sending() async throws -> Phone {
        let phone = try await Phone(shelf)
        await phone.backups.connect(address, "ana", "se:cret")
        await phone.backups.set(auto: true)
        phone.now += 15 * 60
        return phone
    }

    @Test func aBackupPutThereRightAfterIsOfTheOtherPhone() async throws {
        let phone = try await sending()
        let theirs = Data("of another phone".utf8)
        shelf.state.withLock { $0.after = theirs }
        try phone.save("Mill")
        await phone.backups.sendChanges()
        #expect(shelf.backup == theirs)
        shelf.state.withLock { $0.after = nil }
        try phone.save("Barn")
        phone.now += 15 * 60
        await phone.backups.sendChanges()
        #expect(shelf.backup == theirs && phone.backups.news == .failed(.changed))
    }

    @Test func aServerThatFellSilentAfterTheFileIsAskedAgain() async throws {
        let phone = try await sending()
        shelf.state.withLock { $0.silentAfter = true }
        try phone.save("Mill")
        await phone.backups.sendChanges()
        shelf.state.withLock { ($0.silentAfter, $0.gone) = (false, false) }
        let before = shelf.backup
        try phone.save("Barn")
        phone.now += 15 * 60
        await phone.backups.sendChanges()
        #expect(shelf.backup != before && phone.backups.news == nil)
    }

    @Test func whatCannotBePutBackWholeIsNotWrittenOver() async throws {
        let more = try writeBackup(parts: [
            BackupPart(name: "settings.tsv", bytes: Data("settings_version\t1\nmuted\ttrue".utf8)),
            BackupPart(name: "answers.tsv", bytes: Data("0\ttrue\tAA==".utf8)),
        ])
        let phone = try await sending()
        shelf.put(more)
        await phone.backups.bringBack()
        #expect(phone.backups.news == .restored(whole: true))
        try phone.save("Mill")
        await phone.backups.sendChanges()
        #expect(shelf.backup == more && phone.backups.news == .failed(.changed))
    }

    @Test func aTapDuringASendingIsNotLostAndOneTurnedOffIsNotSent() async throws {
        let phone = try await sending()
        let gate = Gate()
        await gate.close()
        shelf.state.withLock { $0.gate = gate }
        try phone.save("Mill")
        async let sent: Void = phone.backups.sendChanges()
        try await gate.waited(1)
        async let made = phone.backups.make()
        await phone.backups.set(auto: false)
        let before = shelf.backup
        await gate.open()
        await sent
        #expect(await made != nil)
        #expect(shelf.backup == before)
    }

    @Test func deletingWhatIsGoneTurnsTheSendingOff() async throws {
        let phone = try await sending()
        shelf.state.withLock { $0.files = [:] }
        await phone.backups.delete()
        #expect(phone.backups.news == .deleted && !phone.backups.auto)
    }

    @Test func anEncryptedBackupIsNeverReplacedByItself() async throws {
        let phone = try await sending()
        let file = try #require(
            Bundle.module.url(forResource: "android-backup", withExtension: "sealed", subdirectory: "Files"))
        let encrypted = try Data(contentsOf: file)
        shelf.put(encrypted)
        await phone.backups.bringBack()
        // The app is left, to copy the code.
        await phone.backups.sendChanges()
        #expect(phone.backups.sealed != nil)
        try await phone.backups.open(code: BackupTests.code)
        try phone.save("Mill")
        await phone.backups.sendChanges()
        #expect(shelf.backup == encrypted && phone.backups.news == .failed(.changed))
    }

    @Test(arguments: [
        (401, ServerTrouble.refused), (403, .refused), (404, .noFolder), (301, .badAnswer), (423, .busy), (503, .busy),
        (500, .busy), (418, .badAnswer),
    ])
    func whatTheServerAnswersIsTold(_ code: Int, _ trouble: ServerTrouble) async throws {
        let phone = try await Phone(shelf)
        shelf.state.withLock { $0.code = code }
        await phone.backups.connect(address, "ana", "se:cret")
        #expect(phone.backups.news == .failed(trouble))
        // Nothing is kept of a server that did not open.
        #expect(phone.backups.server == nil && phone.secrets.isEmpty)
    }

    @Test func aServerThatCannotBeUsedKeepsNothing() async throws {
        let phone = try await Phone(shelf)
        await phone.backups.connect(address, " ana ", "wrong")
        #expect(phone.backups.news == .failed(.refused))
        shelf.state.withLock { $0.gone = true }
        await phone.backups.connect(address, "ana", "se:cret")
        #expect(phone.backups.news == .failed(.unreachable))
        shelf.state.withLock { $0.gone = false }
        let locked = try await Phone(shelf, keeps: false)
        await locked.backups.connect(address, "ana", "se:cret")
        #expect(locked.backups.news == .failed(.storage) && locked.backups.server == nil)
    }

    @Test func forgettingTheServerWipesThePasswordAndLeavesTheBackup() async throws {
        let phone = try await Phone(shelf)
        await phone.backups.connect(address, "ana", "se:cret")
        await phone.backups.send()
        #expect(!phone.secrets.isEmpty)
        phone.backups.forget()
        #expect(phone.backups.server == nil && phone.secrets.isEmpty && shelf.backup != nil)
    }

    @Test func anEncryptedBackupOfTheServerAsksForItsCode() async throws {
        let file = try #require(
            Bundle.module.url(forResource: "android-backup", withExtension: "sealed", subdirectory: "Files"))
        shelf.put(try Data(contentsOf: file))
        let phone = try await Phone(shelf)
        await phone.backups.connect(address, "ana", "se:cret")
        await phone.backups.bringBack()
        #expect(phone.backups.sealed != nil && phone.backups.news == nil)
        await #expect(throws: BackupSeal.Trouble.mistyped) { try await phone.backups.open(code: "000G") }
        #expect(phone.backups.sealed != nil)
        try await phone.backups.open(code: BackupTests.code)
        #expect(phone.backups.sealed == nil && phone.backups.news == .restored(whole: true))
        #expect(phone.model.routes.count == 2)
    }

    @Test(
        arguments: [
            ("cloud.example.org/dav", "https://cloud.example.org/dav"),
            (" https://cloud.example.org:8443/a/ ", "https://cloud.example.org:8443/a/"),
            ("http://cloud.example.org", nil), ("https://ana:x@cloud.example.org", nil),
            ("https://cloud.example.org/?a=1", nil), ("https://cloud.example.org/#a", nil), ("", nil),
            ("https://", nil),
            ("ftp://cloud.example.org", nil), (String(repeating: "a", count: 257), nil),
        ] as [(String, String?)])
    func onlyAnAddressThatKeepsThePasswordSafeIsTaken(_ typed: String, _ address: String?) {
        #expect(serverAddress(typed)?.absoluteString == address)
    }
}
