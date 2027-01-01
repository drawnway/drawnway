import DrawnwayCore
import Foundation
import UserNotifications

/// A drive the driver set a time for: to a place, or on a kept route.
struct PlannedDrive: Codable, Identifiable, Equatable, Sendable {
    enum Goal: Codable, Equatable, Sendable {
        case place(lat: Double, lng: Double)
        case route(UUID)
    }

    /// How long before the time to leave the driver is told.
    static let noticeLead: TimeInterval = 10 * 60
    /// No drive takes longer than two days of driving.
    static let longestDrive: TimeInterval = 48 * 60 * 60
    /// A plan is kept this long after its time to leave, then forgotten.
    private static let pastKept: TimeInterval = 24 * 60 * 60

    let id: UUID
    let title: String
    let goal: Goal
    /// When to be there, or when to leave.
    let time: Date
    let arrives: Bool
    /// How long the drive takes. Zero for a plan that says when to leave.
    let driveS: TimeInterval

    var leaveAt: Date { arrives ? time.addingTimeInterval(-driveS) : time }
    /// A notice whose time has passed comes at once.
    func noticeIn(from now: Date) -> TimeInterval { max(leaveAt.timeIntervalSince(now) - Self.noticeLead, 1) }

    /// The plans still worth keeping, the one to leave for first at the top.
    static func current(_ plans: [PlannedDrive], now: Date) -> [PlannedDrive] {
        plans.filter { $0.leaveAt >= now.addingTimeInterval(-pastKept) }.sorted { $0.leaveAt < $1.leaveAt }
    }
}

/// What tells the driver when to leave. The phone does it, also while the app is closed.
@MainActor
protocol Reminding: AnyObject {
    /// Called with the plan whose notice was touched.
    var opened: (UUID) -> Void { get set }
    /// Whether the driver lets the app tell them. Asks once.
    func ask() async -> Bool
    /// The same, without asking.
    func isAllowed() async -> Bool
    func set(_ plan: PlannedDrive, now: Date)
    func cancel(_ id: UUID)
}

enum PlanTrouble: Error {
    case passed, notKept
}

/// The drives planned, kept on this phone only, and the notice of each.
@MainActor @Observable
final class PlannedDrives {
    static let most = 50

    private(set) var all: [PlannedDrive] = []
    @ObservationIgnored private let file: PrivateFile
    @ObservationIgnored let reminders: any Reminding
    @ObservationIgnored var clock: () -> Date = { Date() }
    /// The plans made while notices were not allowed: the time of theirs may have come since.
    @ObservationIgnored private var untold: Set<UUID> = []

    init(folder: URL, reminders: any Reminding) {
        file = PrivateFile(folder: folder, name: "planned.json")
        self.reminders = reminders
    }

    /// False when what was kept cannot be read. It is put aside, and not written over.
    func load() -> Bool {
        switch file.read(as: { try JSONDecoder().decode([PlannedDrive].self, from: $0) }) {
        case .read(let plans):
            all = PlannedDrive.current(plans, now: clock())
            remind()
        case .none: break
        case .damaged: return false
        }
        return true
    }

    /// Sets the notices still to come once more: those asked for while they were not allowed were dropped.
    func remindAgain() async {
        guard await reminders.isAllowed() else { return }
        remind()
    }

    private func remind() {
        let now = clock()
        for plan in all where plan.leaveAt.addingTimeInterval(-PlannedDrive.noticeLead) > now {
            reminders.set(plan, now: now)
        }
        // One whose time has come was told already, unless it could not be.
        for plan in all where untold.contains(plan.id) && plan.leaveAt > now { reminders.set(plan, now: now) }
        untold = []
    }

    /// Keeps a plan and sets its notice.
    func add(_ plan: PlannedDrive, told: Bool = true) throws(PlanTrouble) {
        let now = clock()
        guard plan.leaveAt > now else { throw .passed }
        let others = PlannedDrive.current(all.filter { $0.id != plan.id }, now: now)
        guard others.count < Self.most else { throw .notKept }
        do { try write(PlannedDrive.current(others + [plan], now: now)) } catch { throw .notKept }
        if !told { untold.insert(plan.id) }
        reminders.set(plan, now: now)
    }

    func delete(_ id: UUID) throws {
        try write(all.filter { $0.id != id })
        reminders.cancel(id)
    }

    /// Drops the plans of a route that was deleted: their notice would open nothing.
    func forget(route id: UUID) throws {
        for plan in all where plan.goal == .route(id) { try delete(plan.id) }
    }

    private func write(_ plans: [PlannedDrive]) throws {
        try file.write(JSONEncoder().encode(plans))
        all = plans
    }
}

/// The notices of the phone.
final class PhoneReminders: NSObject, Reminding, UNUserNotificationCenterDelegate {
    var opened: (UUID) -> Void = { _ in }
    private let center = UNUserNotificationCenter.current()

    override init() {
        super.init()
        // Before the app has started, or the notice that opened it is not handed over.
        center.delegate = self
    }

    func isAllowed() async -> Bool { await center.notificationSettings().authorizationStatus == .authorized }

    func ask() async -> Bool { (try? await center.requestAuthorization(options: [.alert, .sound])) ?? false }

    func set(_ plan: PlannedDrive, now: Date) {
        let notice = UNMutableNotificationContent()
        notice.title = L("planned_leave_at", Shown.clock(plan.leaveAt))
        notice.body = plan.title
        notice.sound = .default
        let when = UNTimeIntervalNotificationTrigger(timeInterval: plan.noticeIn(from: now), repeats: false)
        center.add(UNNotificationRequest(identifier: plan.id.uuidString, content: notice, trigger: when))
    }

    func cancel(_ id: UUID) {
        center.removePendingNotificationRequests(withIdentifiers: [id.uuidString])
        center.removeDeliveredNotifications(withIdentifiers: [id.uuidString])
    }

    /// With the app open it is told all the same.
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, willPresent notification: UNNotification,
        withCompletionHandler show: @escaping (UNNotificationPresentationOptions) -> Void
    ) { show([.banner, .list, .sound]) }

    /// Not the `async` one: the system wants its answer on the main thread, and that one gives it on any.
    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
        withCompletionHandler done: @escaping () -> Void
    ) {
        let id = UUID(uuidString: response.notification.request.identifier)
        // Handed on once and called once, on the main thread.
        nonisolated(unsafe) let done = done
        Task { @MainActor in
            if let id { opened(id) }
            done()
        }
    }
}

/// What a drive can be planned to.
struct PlanTarget: Identifiable, Equatable {
    let id: String
    let title: String
    let goal: PlannedDrive.Goal
    /// How long the drive is thought to take, when that is known without asking anyone.
    let driveS: TimeInterval?
}

extension DriveModel {
    /// A guess for a route that does not say how long it takes, as on Android.
    private static let paceMps = 8.33

    /// The saved places, and the routes that were brought, drawn or named. A calculated one goes when another
    /// is calculated to the same place.
    var planTargets: [PlanTarget] {
        saved.all.map { place in
            PlanTarget(
                id: place.id.uuidString, title: place.title, goal: .place(lat: place.lat, lng: place.lng), driveS: nil)
        }
            + routes.filter { $0.searched == nil }.map { kept in
                PlanTarget(
                    id: kept.id.uuidString, title: kept.name, goal: .route(kept.id),
                    driveS: kept.lengthM / Self.paceMps)
            }
    }

    /// How long the drive from here to a place takes. Nothing when nobody tells: then the driver types it.
    func driveTime(to target: PlanTarget) async -> TimeInterval? {
        guard case .place(let lat, let lng) = target.goal else { return target.driveS }
        // With no location the driver types the time, and need not be told why.
        guard await positions.ask() == .allowed, !Task.isCancelled, let here = await positions.here() else {
            return nil
        }
        return await planner.time(from: here, to: Point(lat: lat, lng: lng), options: settings.routeOptions)
    }

    /// Opens the place or the route of a plan, ready to start.
    func open(_ plan: PlannedDrive) async {
        switch plan.goal {
        case .place(let lat, let lng):
            await routes(
                to: FoundPlace(
                    name: plan.title, detail: "", point: Point(lat: lat, lng: lng), awayM: nil, isStreet: false,
                    approximate: false))
        case .route(let id):
            guard let kept = routes.first(where: { $0.id == id }) else {
                problem = L("error_library")
                return
            }
            await open(kept)
        }
    }

    func deletePlan(_ id: UUID) {
        do { try planned.delete(id) } catch { problem = L("refused_list_not_saved") }
    }
}
