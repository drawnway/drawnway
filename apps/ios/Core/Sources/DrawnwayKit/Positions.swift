import CoreLocation
import DrawnwayCore
import Foundation

/// Milliseconds that never go back and also pass while the phone sleeps.
enum TripClock {
    static func nowMs() -> UInt64 { clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW) / 1_000_000 }
}

enum LocationAccess {
    case notAsked, refused, approximate, allowed
}

/// Where positions come from: the phone, or a test.
@MainActor
protocol PositionSource: AnyObject {
    var access: LocationAccess { get }
    /// Asks for the location if it was never asked, and waits for the answer.
    func ask() async -> LocationAccess
    func start(_ onFix: @escaping (LocationFix) -> Void)
    func stop()
    /// Where the phone was last seen.
    var last: Point? { get }
    /// Where the phone is now, or nothing when it cannot tell in a while.
    func here() async -> Point?
}

/// Where the phone is, one reading a second, also with the screen locked.
@MainActor
final class Positions: NSObject, PositionSource {
    private let manager = CLLocationManager()
    private var onFix: ((LocationFix) -> Void)?
    private var answered: [CheckedContinuation<Void, Never>] = []

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBestForNavigation
        manager.activityType = .automotiveNavigation
        manager.pausesLocationUpdatesAutomatically = false
    }

    var access: LocationAccess {
        switch manager.authorizationStatus {
        case .notDetermined: .notAsked
        case .denied, .restricted: .refused
        default: manager.accuracyAuthorization == .fullAccuracy ? .allowed : .approximate
        }
    }

    func ask() async -> LocationAccess {
        if access == .notAsked {
            await withCheckedContinuation { answer in
                answered.append(answer)
                manager.requestWhenInUseAuthorization()
            }
        }
        return access
    }

    func start(_ onFix: @escaping (LocationFix) -> Void) {
        self.onFix = onFix
        #if os(iOS)
            // A trip started on the screen goes on with the phone locked. The system shows that it does.
            manager.allowsBackgroundLocationUpdates = true
            manager.showsBackgroundLocationIndicator = true
        #endif
        manager.startUpdatingLocation()
    }

    var last: Point? {
        manager.location.map { Point(lat: $0.coordinate.latitude, lng: $0.coordinate.longitude) }
    }

    func here() async -> Point? {
        if let last = manager.location, Self.isGood(last) { return self.last }
        manager.startUpdatingLocation()
        // A trip that began meanwhile needs the updates: only its end stops them.
        defer { if onFix == nil { manager.stopUpdatingLocation() } }
        for _ in 0..<Self.hereTries {
            do { try await Task.sleep(for: .milliseconds(250)) } catch { return nil }
            if let found = manager.location, Self.isGood(found) { return last }
        }
        return nil
    }

    /// Good enough to leave from: recent, and about the right street.
    private static func isGood(_ location: CLLocation) -> Bool {
        (0...100).contains(location.horizontalAccuracy) && abs(location.timestamp.timeIntervalSinceNow) < 30
    }

    /// Fifteen seconds in all.
    private static let hereTries = 60

    func stop() {
        onFix = nil
        manager.stopUpdatingLocation()
        #if os(iOS)
            manager.allowsBackgroundLocationUpdates = false
        #endif
    }

    private func answer() {
        guard access != .notAsked else { return }
        let waiting = answered
        answered = []
        for one in waiting { one.resume() }
    }

    private func take(_ locations: [CLLocation]) {
        for location in locations {
            onFix?(LocationFix(location, nowMs: TripClock.nowMs(), at: Date()))
        }
    }
}

// The manager was made on the main thread, which is where it then calls.
extension Positions: CLLocationManagerDelegate {
    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        MainActor.assumeIsolated { answer() }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        MainActor.assumeIsolated { take(locations) }
    }

    /// Passing trouble: the core itself tells the driver when no position comes for a while.
    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: any Error) {}
}

extension LocationFix {
    /// A reading of the phone, dated on the clock of the trip. What the phone does not know is negative.
    init(_ location: CLLocation, nowMs: UInt64, at now: Date) {
        let ageMs = UInt64(max(0, now.timeIntervalSince(location.timestamp)) * 1000)
        self.init(
            lat: location.coordinate.latitude,
            lng: location.coordinate.longitude,
            accuracyM: location.horizontalAccuracy < 0 ? .infinity : location.horizontalAccuracy,
            speedMps: location.speed < 0 ? nil : location.speed,
            bearingDeg: location.course < 0 ? nil : location.course,
            timeMs: nowMs > ageMs ? nowMs - ageMs : 0
        )
    }
}

/// A drive along the line of a route with nobody moving, one reading a second.
struct Rehearsal {
    let line: [Point]
    let along: [Double]
    let speedMps: Double

    /// Where the vehicle is after this many seconds. Nothing once the end was reached.
    func fix(second: Int, nowMs: UInt64) -> LocationFix? {
        guard let end = along.last, line.count == along.count, line.count > 1 else { return nil }
        let run = Double(second) * speedMps
        // One reading past the end, for the last one to stand on it.
        guard run < end + speedMps else { return nil }
        let at = min(run, end)
        let next = max(1, along.firstIndex { $0 >= at } ?? along.count - 1)
        let (a, b) = (line[next - 1], line[next])
        let length = along[next] - along[next - 1]
        let share = length > 0 ? (at - along[next - 1]) / length : 0
        // The short way, also across the line where 180 turns into -180.
        let east = (b.lng - a.lng).remainder(dividingBy: 360)
        return LocationFix(
            lat: a.lat + (b.lat - a.lat) * share,
            lng: (a.lng + east * share).remainder(dividingBy: 360),
            accuracyM: 5,
            speedMps: speedMps,
            bearingDeg: Self.bearing(a, b),
            timeMs: nowMs
        )
    }

    static func bearing(_ a: Point, _ b: Point) -> Double {
        let (lat1, lat2) = (a.lat * .pi / 180, b.lat * .pi / 180)
        let east = (b.lng - a.lng) * .pi / 180
        let y = sin(east) * cos(lat2)
        let x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(east)
        return (atan2(y, x) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
    }
}
