import CryptoKit
import DrawnwayCore
import Foundation
import OSLog

#if os(iOS)
    import UIKit
#endif

/// Saves everything to a file or to the driver's own server, and brings it back.
@MainActor @Observable
final class Backups {
    /// What the last save or restore came to.
    enum News: Equatable {
        case saved(whole: Bool)
        case restored(whole: Bool)
        case deleted
        case failed(ServerTrouble)

        var text: String {
            switch self {
            case .saved(let whole): whole ? L("backup_saved") : L("backup_saved_partly")
            case .restored(let whole): whole ? L("backup_restored") : L("backup_restored_partly")
            case .deleted: L("cloud_deleted")
            case .failed(let trouble): trouble.text
            }
        }
    }

    /// What is kept of the driver's own server. Only the password is secret, and it is in the Keychain.
    private struct Kept: Codable {
        var server: URL
        var user: String
        var phone: String
        var sentAt: Date?
        var auto = false
        /// When one was last sent by itself, or tried.
        var triedAt: Date?
        /// What the backup last sent or restored adds up to.
        var print: String?
        /// What the server said of that file.
        var mark: String?
    }

    private static let password = "backup"
    /// As the privacy page says.
    private static let between: TimeInterval = 15 * 60
    private static let log = Logger(subsystem: "app.drawnway", category: "backup")

    private(set) var busy = false
    private(set) var news: News?
    /// An encrypted backup that waits for its recovery code.
    private(set) var sealed: Data?
    private var kept: Kept?

    @ObservationIgnored private unowned let model: DriveModel
    @ObservationIgnored private let file: PrivateFile
    @ObservationIgnored private let secrets: Secrets
    @ObservationIgnored private let ask: AskServer
    @ObservationIgnored var clock: () -> Date = { Date() }
    /// The mark of the sealed file, when it came from the server.
    @ObservationIgnored private var sealedMark: String??

    init(model: DriveModel, folder: URL, secrets: Secrets = .phone, ask: @escaping AskServer = OwnServer.ask) {
        self.model = model
        self.secrets = secrets
        self.ask = ask
        file = PrivateFile(folder: folder, name: "server.json")
        if case .read(let kept) = file.read(as: { try JSONDecoder().decode(Kept.self, from: $0) }) { self.kept = kept }
    }

    var server: String? { kept?.server.absoluteString }
    var sentAt: Date? { kept?.sentAt }
    var auto: Bool { kept?.auto == true }

    // MARK: A file

    /// The backup for a file the driver picks. `wrote` is called once they did.
    func make() async -> MadeBackup? {
        await run { [model] () throws(ServerTrouble) in (try await Self.make(model), nil) }
    }

    func wrote(_ made: MadeBackup?, written: Bool) {
        news = made.map { written ? .saved(whole: $0.whole) : .failed(.backup) }
    }

    func restore(_ file: URL) async {
        await run { () throws(ServerTrouble) in
            guard let bytes = try? await DriveModel.read(file, most: Int(maxBackupBytes())) else { throw .backup }
            return try await take(bytes, mark: nil)
        }
    }

    /// Opens the encrypted backup that waits. What is wrong with the code is told, for it to be typed again.
    func open(code: String) async throws(BackupSeal.Trouble) {
        guard let sealed else { return }
        let opened = await Task.detached { () -> Result<Data, BackupSeal.Trouble> in
            do throws(BackupSeal.Trouble) {
                return .success(try BackupSeal.open(sealed, code: code))
            } catch {
                return .failure(error)
            }
        }.value
        let plain = try opened.get()
        let mark = sealedMark
        putAway()
        await run { () throws(ServerTrouble) in try await take(plain, mark: mark) }
    }

    func putAway() { (sealed, sealedMark) = (nil, nil) }

    // MARK: The driver's own server

    /// Tries an address, a user and a password, and keeps them when they open the folder.
    func connect(_ address: String, _ user: String, _ password: String) async {
        await run { () throws(ServerTrouble) -> (Void, News?) in
            guard let url = serverAddress(address), user.count <= 256, password.count <= 256 else { throw .badAddress }
            let phone = "-" + UUID().uuidString.prefix(8).lowercased()
            let folder = ServerFolder(address: url, user: user, password: password, phone: phone)
            try await BackupFolder(folder: folder, ask: ask).check()
            guard secrets.write(password, Self.password), keep(Kept(server: url, user: user, phone: phone)) else {
                secrets.delete(Self.password)
                throw .storage
            }
            return ((), nil)
        }
    }

    func send() async {
        await run { [model] () throws(ServerTrouble) in
            let folder = try folder()
            let made = try await Self.make(model)
            try await folder.put(made.bytes)
            await sent(made.bytes, to: folder)
            return ((), .saved(whole: made.whole))
        }
    }

    func bringBack() async {
        await run { () throws(ServerTrouble) in
            let (bytes, mark) = try await folder().get()
            return try await take(bytes, mark: .some(mark))
        }
    }

    /// Deletes the backup there. What is on the phone stays.
    func delete() async {
        await run { () throws(ServerTrouble) in
            try await folder().delete()
            // Or it would be back with the next change.
            change {
                ($0.sentAt, $0.mark, $0.print) = (nil, nil, nil)
                $0.auto = false
            }
            return ((), .deleted)
        }
    }

    /// Wipes the address, the user and the password from the phone. The backup stays there.
    func forget() {
        secrets.delete(Self.password)
        do {
            try file.delete()
            kept = nil
            news = nil
        } catch {
            news = .failed(.storage)
        }
    }

    func set(auto: Bool) async {
        change { ($0.auto, $0.triedAt) = (auto, nil) }
        if auto { await sendChanges() }
    }

    /// Sends the backup by itself if it changed since the last one, when the driver asked for that. A file there
    /// that is not the one this phone knows is left alone, and they are told.
    func sendChanges() async {
        let now = clock()
        guard let kept, kept.auto, !busy, now.timeIntervalSince(kept.triedAt ?? .distantPast) >= Self.between,
            let made = try? await Self.make(model), Self.print(of: made.bytes) != kept.print, !busy
        else { return }
        change { $0.triedAt = now }
        busy = true
        defer { busy = false }
        do throws(ServerTrouble) {
            let folder = try folder()
            try await folder.put(made.bytes, over: kept.mark)
            await sent(made.bytes, to: folder)
            if case .failed = news { news = nil }
        } catch {
            Self.log.error("The backup was not sent: \(error.rawValue)")
            news = .failed(error)
        }
    }

    // MARK: -

    /// One thing at a time, and what it came to. The names of files and places are not written to the log.
    @discardableResult
    private func run<Made>(
        _ work: () async throws(ServerTrouble) -> (Made, News?)
    ) async -> Made? {
        guard !busy else { return nil }
        busy = true
        news = nil
        defer { busy = false }
        do throws(ServerTrouble) {
            let (made, news) = try await work()
            self.news = news
            return made
        } catch {
            Self.log.error("A backup failed: \(error.rawValue)")
            news = .failed(error)
            return nil
        }
    }

    private static func make(_ model: DriveModel) async throws(ServerTrouble) -> MadeBackup {
        do { return try await model.backup() } catch { throw .backup }
    }

    /// Restores a backup, or asks for its code. `mark` is there for one from the server.
    private func take(_ bytes: Data, mark: String??) async throws(ServerTrouble) -> (Void, News?) {
        do {
            let whole = try await model.restore(bytes)
            if let mark {
                // The file there is the one known here now, and the next change may take its place.
                change { ($0.mark, $0.print) = (mark, nil) }
            }
            return ((), .restored(whole: whole))
        } catch BackupTrouble.sealed {
            (sealed, sealedMark) = (bytes, mark)
            return ((), nil)
        } catch {
            throw .backup
        }
    }

    private func folder() throws(ServerTrouble) -> BackupFolder {
        guard let kept, let password = secrets.read(Self.password) else { throw .storage }
        return BackupFolder(
            folder: ServerFolder(address: kept.server, user: kept.user, password: password, phone: kept.phone), ask: ask
        )
    }

    private func sent(_ bytes: Data, to folder: BackupFolder) async {
        var mark: String?
        if case .file(let there)? = try? await folder.look() { mark = there }
        change {
            $0.sentAt = clock()
            $0.mark = mark
            $0.print = Self.print(of: bytes)
        }
    }

    /// The same content is written to the same bytes.
    private static func print(of bytes: Data) -> String { Data(SHA256.hash(data: bytes)).base64EncodedString() }

    private func change(_ change: (inout Kept) -> Void) {
        guard var kept else { return }
        change(&kept)
        _ = keep(kept)
    }

    private func keep(_ changed: Kept) -> Bool {
        do {
            try file.write(JSONEncoder().encode(changed))
        } catch {
            return false
        }
        kept = changed
        return true
    }
}

extension DriveModel {
    /// The app is leaving the screen: what changed while it was open goes now, in the time the system gives.
    func sendChanges() {
        guard backups.auto else { return }
        #if os(iOS)
            TimeToSend().run { [backups] in await backups.sendChanges() }
        #else
            Task { await backups.sendChanges() }
        #endif
    }
}

#if os(iOS)
    /// The time the system gives an app that leaves the screen to end what it began.
    @MainActor
    private final class TimeToSend {
        private var id = UIBackgroundTaskIdentifier.invalid
        private var sending: Task<Void, Never>?

        func run(_ work: @escaping @MainActor () async -> Void) {
            id = UIApplication.shared.beginBackgroundTask {
                self.sending?.cancel()
                self.end()
            }
            sending = Task {
                await work()
                end()
            }
        }

        private func end() {
            if id != .invalid { UIApplication.shared.endBackgroundTask(id) }
            id = .invalid
        }
    }
#endif
