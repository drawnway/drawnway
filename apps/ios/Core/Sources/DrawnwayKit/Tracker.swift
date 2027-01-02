import DrawnwayCore
import Foundation

/// Why the tracker gave nothing.
enum TrackerTrouble: Error {
    case badAddress, badToken, unreachable, refused, badAnswer, noDevices, noPosition, storage

    var text: String {
        switch self {
        case .badAddress: L("tracker_bad_address")
        case .badToken: L("tracker_bad_token")
        case .unreachable: L("tracker_unreachable")
        case .refused: L("tracker_refused")
        case .badAnswer: L("tracker_bad_answer")
        case .noDevices: L("tracker_no_devices")
        case .noPosition: L("tracker_no_position")
        case .storage: L("tracker_storage")
        }
    }
}

/// Where the tracker last said the vehicle was.
struct Sighting: Equatable {
    let point: Point
    /// By the clock of the tracker.
    let seenAt: Date
    /// Not kept: it was of that moment.
    var speedKph: Double?

    /// How long ago that was. A tracker clock ahead of the phone's reads as now.
    func age(at now: Date) -> String {
        let minutes = Int(min(max(now.timeIntervalSince(seenAt) / 60, 0), 1e8))
        return switch minutes {
        case 0: L("tracker_seen_now")
        case ..<60: counted("tracker_seen_minutes", minutes)
        case ..<Self.day: counted("tracker_seen_hours", minutes / 60)
        default: counted("tracker_seen_days", minutes / Self.day)
        }
    }

    /// A day or more: the vehicle may be anywhere by now.
    func isOld(at now: Date) -> Bool { now.timeIntervalSince(seenAt) >= Double(Self.day) * 60 }

    /// Slower than this, a tracker is standing: its position wanders a little.
    var movingKph: Double? { speedKph.flatMap { $0 >= 5 ? $0 : nil } }

    private static let day = 24 * 60
}

/// The driver's own Traccar server. It is asked when the driver asks, and while the vehicle found is on the screen.
@MainActor @Observable
final class Tracker {
    /// What is kept. Only the token is secret, and it is in the Keychain.
    private struct Kept: Codable {
        struct Car: Codable {
            let lat: Double
            let lng: Double
            let seenAt: Date
        }

        let server: URL
        var device: Int64?
        var deviceName: String?
        var car: Car?
    }

    private static let token = "tracker"
    private static let longestToken = 4_096

    private var kept: Kept?
    /// What a check listed, to pick from.
    private(set) var devices: [TrackedDevice] = []
    private(set) var busy = false
    private(set) var trouble: TrackerTrouble?
    private(set) var car: Sighting?

    /// Goes up when what an answer was asked for does not hold any more.
    @ObservationIgnored private var turn = 0
    @ObservationIgnored private var asking = false
    @ObservationIgnored private let file: PrivateFile
    @ObservationIgnored private let secrets: Secrets
    @ObservationIgnored private let ask: AskServer

    /// The core refuses a larger answer.
    init(folder: URL, secrets: Secrets = .phone, ask: @escaping AskServer = OwnServer.asks(most: 1 << 20, within: 15)) {
        self.secrets = secrets
        self.ask = ask
        file = PrivateFile(folder: folder, name: "tracker.json")
        guard case .read(let kept) = file.read(as: { try JSONDecoder().decode(Kept.self, from: $0) }) else { return }
        self.kept = kept
        car = kept.car.map { Sighting(point: Point(lat: $0.lat, lng: $0.lng), seenAt: $0.seenAt) }
    }

    var server: String? { kept?.server.absoluteString }
    var ready: Bool { kept?.device != nil }
    /// Those to pick from. After a restart only the one picked is known.
    var offered: [TrackedDevice] { devices.isEmpty ? picked.map { [$0] } ?? [] : devices }

    var picked: TrackedDevice? {
        kept?.device.map { TrackedDevice(id: $0, name: kept?.deviceName ?? String($0)) }
    }

    /// Tries an address and a token, and lists the vehicles when they pass.
    func check(_ address: String, _ typed: String) async {
        guard !busy else { return }
        guard let server = serverAddress(address) else {
            trouble = .badAddress
            return
        }
        // Checked here, so that no error ever quotes it.
        let token = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...Self.longestToken).contains(token.utf8.count), token.utf8.allSatisfy({ (0x21...0x7E).contains($0) })
        else {
            trouble = .badToken
            return
        }
        await run { mine in try await self.list(server, token, mine) }
    }

    /// The same with what is kept.
    func listAgain() async {
        await run { mine in
            let (server, token) = try self.opened()
            try await self.list(server, token, mine)
        }
    }

    func pick(_ device: TrackedDevice) {
        turn += 1
        busy = false
        // Another vehicle is somewhere else.
        (trouble, car) = (nil, nil)
        keep {
            ($0.device, $0.deviceName) = (device.id, device.name)
            $0.car = nil
        }
    }

    func locate() async {
        await run { mine in
            let found = try await self.position()
            guard mine == self.turn else { return }
            guard let found else { throw TrackerTrouble.noPosition }
            self.see(found)
        }
    }

    /// Looks again while the vehicle is on the screen, and says nothing when that fails.
    func refresh() async {
        guard car != nil, !busy, !asking else { return }
        asking = true
        defer { asking = false }
        let mine = turn
        guard let found = try? await position(), mine == turn, !busy, car != nil else { return }
        see(found)
    }

    /// Takes the vehicle off the map.
    func putAway() {
        turn += 1
        (car, trouble, busy) = (nil, nil, false)
        keep { $0.car = nil }
    }

    /// Wipes the address, the token and all that was read with them.
    func forget() {
        turn += 1
        secrets.delete(Self.token)
        (devices, car, trouble, busy) = ([], nil, nil, false)
        do {
            try file.delete()
            kept = nil
        } catch {
            trouble = .storage
        }
    }

    // MARK: -

    private func run(_ work: (_ mine: Int) async throws -> Void) async {
        guard !busy else { return }
        turn += 1
        let mine = turn
        (busy, trouble) = (true, nil)
        var failed: TrackerTrouble?
        do { try await work(mine) } catch { failed = error as? TrackerTrouble ?? .unreachable }
        guard mine == turn else { return }
        (busy, trouble) = (false, failed)
    }

    private func list(_ server: URL, _ token: String, _ mine: Int) async throws {
        let answer = try await answer(server.appending(path: "api/devices"), token)
        guard let found = try? trackedDevices(answer: answer) else { throw TrackerTrouble.badAnswer }
        guard mine == turn else { return }
        guard !found.isEmpty else { throw TrackerTrouble.noDevices }
        // What was picked and seen belongs to the account before it.
        (kept, car) = (nil, nil)
        guard secrets.write(token, Self.token), write(Kept(server: server)) else {
            secrets.delete(Self.token)
            try? file.delete()
            throw TrackerTrouble.storage
        }
        devices = found
        // With one there is nothing to choose.
        if found.count == 1, let only = found.first { keep { ($0.device, $0.deviceName) = (only.id, only.name) } }
    }

    private func opened() throws -> (URL, String) {
        guard let kept, let token = secrets.read(Self.token) else { throw TrackerTrouble.storage }
        return (kept.server, token)
    }

    /// With no time range the server answers with the last position only.
    private func position() async throws -> TrackedPosition? {
        let (server, token) = try opened()
        guard let device = kept?.device else { return nil }
        let asked = server.appending(path: "api/positions")
            .appending(queryItems: [URLQueryItem(name: "deviceId", value: String(device))])
        let answer = try await answer(asked, token)
        do { return try trackedPosition(answer: answer) } catch { throw TrackerTrouble.badAnswer }
    }

    private func answer(_ url: URL, _ token: String) async throws -> Data {
        var request = URLRequest(url: url)
        request.cachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue(RoadService.agent, forHTTPHeaderField: "User-Agent")
        let (bytes, response): (Data, HTTPURLResponse)
        do {
            (bytes, response) = try await ask(request, nil)
        } catch let error as URLError where error.code == .dataLengthExceedsMaximum {
            throw TrackerTrouble.badAnswer
        }
        switch response.statusCode {
        case 200..<300: return bytes
        case 401, 403: throw TrackerTrouble.refused
        default: throw TrackerTrouble.badAnswer
        }
    }

    private func see(_ found: TrackedPosition) {
        let seenAt = Date(timeIntervalSince1970: Double(found.fixTimeMs) / 1000)
        car = Sighting(point: found.point, seenAt: seenAt, speedKph: found.speedKph)
        keep { $0.car = Kept.Car(lat: found.point.lat, lng: found.point.lng, seenAt: seenAt) }
    }

    private func keep(_ change: (inout Kept) -> Void) {
        guard var kept else { return }
        change(&kept)
        // Not written, it still holds until the app is closed.
        if !write(kept) { self.kept = kept }
    }

    private func write(_ changed: Kept) -> Bool {
        do { try file.write(JSONEncoder().encode(changed)) } catch { return false }
        kept = changed
        return true
    }
}
