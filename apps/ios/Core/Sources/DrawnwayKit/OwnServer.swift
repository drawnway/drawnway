import DrawnwayCore
import Foundation
import Security
import os

/// Why a backup did not go to the driver's own server, or did not come from it.
enum ServerTrouble: String, Error, Codable {
    case badAddress, unreachable
    /// Locked, restarting or asked too often: another try may do.
    case busy
    case refused, noFolder, noBackup, badAnswer
    /// The phone could not keep the password.
    case storage
    /// The backup itself could not be written or read.
    case backup
    case tooLarge
    /// The file there is not the one this phone knows, so it was not written over.
    case changed

    var text: String {
        switch self {
        case .badAddress: L("cloud_bad_address")
        case .unreachable: L("cloud_unreachable")
        case .busy: L("cloud_server_busy")
        case .refused: L("cloud_refused")
        case .noFolder: L("cloud_no_folder")
        case .noBackup: L("cloud_no_backup")
        case .badAnswer: L("cloud_bad_answer")
        case .storage: L("cloud_storage")
        case .backup: L("error_backup")
        case .tooLarge: L("backup_too_large_iphone")
        case .changed: L("cloud_changed")
        }
    }
}

/// An address of the driver's own server, as they typed it. Only https, and with no password in it.
func serverAddress(_ typed: String) -> URL? {
    let text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !text.isEmpty, text.count <= 256,
        let parts = URLComponents(string: text.contains("://") ? text : "https://\(text)"),
        parts.scheme?.lowercased() == "https", parts.host?.isEmpty == false,
        parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil
    else { return nil }
    return parts.url
}

/// Sends a request to the driver's own server. `body` is what goes with it.
typealias AskServer = @Sendable (_ request: URLRequest, _ body: Data?) async throws -> (Data, HTTPURLResponse)

enum OwnServer {
    static let ask = asks(most: maxBackupBytes(), within: 30 * 60)

    /// Asks with no answer larger than `most`, nor any that takes longer than `within`.
    static func asks(most: UInt64, within: TimeInterval) -> AskServer {
        let settings = URLSessionConfiguration.ephemeral
        settings.timeoutIntervalForRequest = min(60, within)
        settings.timeoutIntervalForResource = within
        settings.httpShouldSetCookies = false
        settings.urlCredentialStorage = nil
        let session = URLSession(configuration: settings)
        return { request, body in
            let stays = Stays(most: Int64(most))
            do {
                if let body {
                    let (answer, response) = try await session.upload(for: request, from: body, delegate: stays)
                    return (answer, try http(response))
                }
                // To a file first: how long an answer is may not be what it says.
                let (file, response) = try await session.download(for: request, delegate: stays)
                defer { try? FileManager.default.removeItem(at: file) }
                let size = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                if UInt64(size) > most { throw URLError(.dataLengthExceedsMaximum) }
                return (try Data(contentsOf: file), try http(response))
            } catch  where stays.isTooLong {
                throw URLError(.dataLengthExceedsMaximum)
            }
        }
    }

    private static func http(_ response: URLResponse) throws -> HTTPURLResponse {
        guard let response = response as? HTTPURLResponse else { throw URLError(.badServerResponse) }
        return response
    }

    /// A redirect is not followed: the password goes to the server the driver typed and nowhere else.
    /// Nor is an answer larger than `most` heard to its end: it would fill the phone.
    private final class Stays: NSObject, URLSessionTaskDelegate {
        private let most: Int64
        private let heard = OSAllocatedUnfairLock<NSKeyValueObservation?>(uncheckedState: nil)
        private let passed = OSAllocatedUnfairLock(initialState: false)

        init(most: Int64) { self.most = most }

        /// Whether the task was stopped for its size.
        var isTooLong: Bool { passed.withLock { $0 } }

        func urlSession(_ session: URLSession, didCreateTask task: URLSessionTask) {
            // What a download writes is not told to the delegate of a task that is waited for.
            let count = task.observe(\.countOfBytesReceived) { [most, passed] task, _ in
                guard task.countOfBytesReceived > most else { return }
                passed.withLock { $0 = true }
                task.cancel()
            }
            heard.withLockUnchecked { $0 = count }
        }

        func urlSession(
            _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
            newRequest request: URLRequest
        ) async -> URLRequest? { nil }
    }
}

/// A folder on the driver's own server, and who opens it.
struct ServerFolder: Equatable, Sendable {
    let address: URL
    let user: String
    let password: String
    /// Tells what this phone is sending from what another sends to the same folder.
    let phone: String
}

/// Keeps one backup in a WebDAV folder, as Nextcloud and many other servers have. The file has the name the
/// Android app gives it.
struct BackupFolder: Sendable {
    /// What is at the place of the backup.
    enum There: Equatable {
        case missing
        /// The mark changes when the file does. Nothing when the server gives none.
        case file(mark: String?)
    }

    private static let file = "drawnway-backup.zip"
    /// Answers of a server that is locked, asked too often, restarting or behind one that is.
    private static let passing: Set = [408, 423, 429, 500, 502, 503, 504]

    let folder: ServerFolder
    var ask: AskServer = OwnServer.ask

    /// Whether the folder is there and opens.
    func check() async throws(ServerTrouble) {
        var request = request("")
        request.httpMethod = "PROPFIND"
        request.setValue("0", forHTTPHeaderField: "Depth")
        _ = try await send(request, missing: .noFolder)
    }

    /// Sent under another name and then renamed, so a transfer cut short leaves the backup before it whole.
    func put(_ backup: Data) async throws(ServerTrouble) {
        try await upload(backup)
        try await place(over: nil)
    }

    /// The same, only while there is no file or it is still the one marked `known`. Looked at again after the
    /// sending, which takes long, and by the server as it renames. A file with no mark may be of another phone.
    /// `placing` is asked right before the file takes its place, and can still stop it.
    func put(
        _ backup: Data, over known: String?, placing: @MainActor () throws(ServerTrouble) -> Void = {}
    ) async throws(ServerTrouble) {
        func stillOurs() async throws(ServerTrouble) -> There {
            let there = try await look()
            if case .file(let mark) = there, mark == nil || mark != known { throw .changed }
            return there
        }
        _ = try await stillOurs()
        try await upload(backup)
        let there = try await stillOurs()
        try await placing()
        try await place(over: there)
    }

    func look() async throws(ServerTrouble) -> There {
        var request = request(Self.file)
        request.httpMethod = "HEAD"
        do {
            return .file(mark: Self.mark(try await send(request, missing: .noBackup).1))
        } catch .noBackup {
            return .missing
        }
    }

    /// How the file there ends, and its mark. A backup ends with sums of all that is in it, so that no two are alike.
    func end() async throws(ServerTrouble) -> (Data, mark: String?) {
        var request = request(Self.file)
        request.setValue("bytes=-\(Self.endBytes)", forHTTPHeaderField: "Range")
        // One that sends the whole file whatever is asked is heard out.
        let (bytes, answer) = try await send(request, missing: .noBackup)
        return (Self.end(of: bytes), Self.mark(answer))
    }

    private static let endBytes = 1024
    static func end(of bytes: Data) -> Data { Data(bytes.suffix(endBytes)) }

    func get() async throws(ServerTrouble) -> (Data, mark: String?) {
        let (bytes, answer) = try await send(request(Self.file), missing: .noBackup)
        return (bytes, Self.mark(answer))
    }

    func delete() async throws(ServerTrouble) {
        var request = request(Self.file)
        request.httpMethod = "DELETE"
        _ = try await send(request, missing: .noBackup)
    }

    private var part: String { "drawnway-backup\(folder.phone).zip.part" }

    private func upload(_ backup: Data) async throws(ServerTrouble) {
        var request = request(part)
        request.httpMethod = "PUT"
        request.setValue("application/zip", forHTTPHeaderField: "Content-Type")
        // What a folder that is not there answers to a file.
        _ = try await send(request, backup, missing: .noFolder, conflict: .noFolder)
    }

    /// Puts the file sent in the place of the one that is there. Nothing takes any place.
    private func place(over there: There?) async throws(ServerTrouble) {
        let target = folder.address.appending(path: Self.file).absoluteString
        var request = request(part)
        request.httpMethod = "MOVE"
        request.setValue(target, forHTTPHeaderField: "Destination")
        request.setValue(there == .missing ? "F" : "T", forHTTPHeaderField: "Overwrite")
        // Only a mark that says the file is the same to the byte can be compared there.
        if case .file(let mark?) = there, mark.hasPrefix("\"") {
            request.setValue("<\(target)> ([\(mark)])", forHTTPHeaderField: "If")
        }
        _ = try await send(request, missing: .badAnswer)
    }

    private func request(_ name: String) -> URLRequest {
        var request = URLRequest(url: name.isEmpty ? folder.address : folder.address.appending(path: name))
        request.cachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        let who = Data("\(folder.user):\(folder.password)".utf8).base64EncodedString()
        request.setValue("Basic \(who)", forHTTPHeaderField: "Authorization")
        request.setValue(RoadService.agent, forHTTPHeaderField: "User-Agent")
        return request
    }

    private static func mark(_ answer: HTTPURLResponse) -> String? {
        answer.value(forHTTPHeaderField: "ETag") ?? answer.value(forHTTPHeaderField: "Last-Modified")
    }

    private func send(
        _ request: URLRequest, _ body: Data? = nil, missing: ServerTrouble, conflict: ServerTrouble = .badAnswer
    ) async throws(ServerTrouble) -> (Data, HTTPURLResponse) {
        let answer: (Data, HTTPURLResponse)
        do {
            answer = try await ask(request, body)
        } catch let error as URLError where error.code == .dataLengthExceedsMaximum {
            throw .tooLarge
        } catch {
            throw .unreachable
        }
        switch answer.1.statusCode {
        case 200..<300: return answer
        case 401, 403: throw .refused
        case 404: throw missing
        case 409: throw conflict
        case 412: throw .changed
        case let code where Self.passing.contains(code): throw .busy
        default: throw .badAnswer
        }
    }
}

/// Where a password or a token is kept: the Keychain of the phone, and only on this phone.
struct Secrets: Sendable {
    var read: @Sendable (String) -> String?
    /// False when it could not be kept.
    var write: @Sendable (_ secret: String, _ name: String) -> Bool
    var delete: @Sendable (String) -> Void

    static let phone = Secrets(
        read: { name in
            var found: CFTypeRef?
            let query = item(name).merging([kSecReturnData: true, kSecMatchLimit: kSecMatchLimitOne]) { $1 }
            guard SecItemCopyMatching(query as CFDictionary, &found) == errSecSuccess, let bytes = found as? Data
            else { return nil }
            return String(data: bytes, encoding: .utf8)
        },
        write: { secret, name in
            SecItemDelete(item(name) as CFDictionary)
            let kept: [CFString: Any] = [
                kSecValueData: Data(secret.utf8),
                // Sending goes on with the phone locked, and no backup of the phone takes it along.
                kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
            ]
            return SecItemAdd(item(name).merging(kept) { $1 } as CFDictionary, nil) == errSecSuccess
        },
        delete: { SecItemDelete(item($0) as CFDictionary) })

    private static func item(_ name: String) -> [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: "app.drawnway", kSecAttrAccount: name]
    }
}
