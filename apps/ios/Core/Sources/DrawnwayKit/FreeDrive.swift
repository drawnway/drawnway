import DrawnwayCore
import Foundation
import OSLog
import SwiftUI

/// A drive with no route: what it is for, and how its way becomes a route.
enum Freely: Equatable {
    case no, justDrive
    /// The way driven is kept as a route with this name.
    case recording(String)

    var on: Bool { self != .no }

    var text: String {
        switch self {
        case .no: ""
        case .justDrive: L("just_drive")
        case .recording: L("recording")
        }
    }

    var symbol: String { if case .recording = self { "record.circle" } else { "car.fill" } }
}

/// The cameras and the closed roads around a vehicle on no route, read as the core asks for them.
@MainActor
final class Surroundings {
    /// A square that could not be had is not asked for again this soon.
    private static let againAfterMs: UInt64 = 600_000
    private static let log = Logger(subsystem: "app.drawnway", category: "around")

    private let core: Core
    private let marks: Roadside
    private let closed: Roadside
    private let now: () -> UInt64
    private var reading: Task<Void, Never>?
    /// The squares that could not be had, and when.
    private var missed: [RoadTile: UInt64] = [:]

    init(core: Core, marks: Roadside, closed: Roadside, now: @escaping () -> UInt64) {
        (self.core, self.marks, self.closed, self.now) = (core, marks, closed, now)
    }

    /// Called at each position, one reading at a time.
    func look(options: RouteOptions, show: @escaping (RoadMarks) -> Void) {
        guard reading == nil else { return }
        let (points, roads) = (worthAsking(core.aroundDue()), worthAsking(core.closedDue()))
        guard points != nil || roads != nil else { return }
        reading = Task {
            if let points {
                let (files, complete) = await marks.files(points.tiles)
                if !complete { miss(points.tiles) }
                if !files.isEmpty, !Task.isCancelled {
                    do { show(try await marked(files, at: points.at)) } catch {
                        await unreadable(marks, points.tiles)
                        miss(points.tiles)
                    }
                }
            }
            if let roads, !Task.isCancelled {
                let (files, complete) = await closed.files(roads.tiles)
                if !complete { miss(roads.tiles) }
                if !files.isEmpty, !Task.isCancelled {
                    do { try await close(files, at: roads.at, options) } catch {
                        await unreadable(closed, roads.tiles)
                        miss(roads.tiles)
                    }
                }
            }
            if !Task.isCancelled { reading = nil }
        }
    }

    /// What is due, unless all of it was missed a moment ago.
    private func worthAsking(_ due: AroundDue?) -> AroundDue? {
        guard let due else { return nil }
        let recent = due.tiles.allSatisfy { tile in missed[tile].map { now() < $0 + Self.againAfterMs } ?? false }
        return recent ? nil : due
    }

    private func miss(_ tiles: [RoadTile]) {
        for tile in tiles { missed[tile] = now() }
    }

    func end() {
        reading?.cancel()
        reading = nil
        missed = [:]
    }

    /// Ends when what was asked for is read.
    func looked() async { await reading?.value }

    private func marked(_ files: [Data], at place: Point) async throws -> RoadMarks {
        let (core, nowMs) = (core, now())
        return try await Task.detached { try core.setAroundTiles(files: files, at: place, nowMs: nowMs) }.value
    }

    private func close(_ files: [Data], at place: Point, _ options: RouteOptions) async throws {
        let (core, nowMs) = (core, now())
        try await Task.detached {
            try core.setClosedAround(files: files, at: place, options: options, nowMs: nowMs)
        }.value
    }

    private func unreadable(_ files: Roadside, _ tiles: [RoadTile]) async {
        Self.log.error("A file of what is around could not be read")
        await files.forget(tiles)
    }
}

extension Drawing {
    /// The stretches driven as they were seen, with a road to be found from the end of each to the next.
    init(driven parts: [[Point]]) {
        self.init()
        for part in parts {
            // The first one starts the drawing. A road leads to where each other one begins.
            if !trace.spots.isEmpty, let start = part.first { add(start) }
            addByHand(part)
        }
    }
}

extension DriveModel {
    /// How often a drive being recorded is written, in case the system closes the app before its end.
    private static let keptEveryS = 60
    /// Less than this is no way to drive again. The core says the same of a whole one.
    private static let shortestM = 100.0

    /// Drives with no route: the cameras ahead are told and the speed is shown. Recorded, its way becomes a route.
    func driveFreely(recording: Bool = false) async {
        guard !driving, !busy, route == nil, drawer == nil else { return }
        // Its draft would be written over the one of a drawing that was not shown yet.
        if recording { await restoreDrawing() }
        guard drawer == nil, await mayLocate() else { return }
        guard !driving, !busy, route == nil, drawer == nil else { return }
        stopMarking()
        leaveRequest()
        let moment = Date().formatted(date: .abbreviated, time: .shortened)
        freely = recording ? .recording(L("record_name", moment)) : .justDrive
        begin(core.startFreeDrive(nowMs: now()), simulated: false)
        followPositions()
        if case .recording(let name) = freely { keepRecording(name) }
    }

    /// Reads what is around the vehicle, when the driver lets the app look things up.
    func lookAround() {
        guard freely.on, settings.lookups == true else { return }
        surroundings.look(options: settings.routeOptions) { [weak self] found in
            if let self, freely.on { marks = found }
        }
    }

    private func keepRecording(_ name: String) {
        recorder = Task { [weak self] in
            while !Task.isCancelled {
                guard let pause = self.map({ $0.second * Self.keptEveryS }) else { return }
                do { try await Task.sleep(for: pause) } catch { return }
                guard let self, !Task.isCancelled else { return }
                await keepDriven(core.drivenSoFar(), as: name)
            }
        }
    }

    /// Writes what was driven as a drawing under way, which is shown again should the app be closed.
    private func keepDriven(_ parts: [[Point]], as name: String) async {
        guard Self.tellsEnough(parts) else { return }
        do {
            let draft = try await Draft(Drawing(driven: parts), name: name, from: nil, incomplete: parts.count > 1)
            try await shelf.keepDraft(draft)
        } catch {
            Self.freeLog.error("The drive being recorded was not written")
        }
    }

    /// What the core has of a free drive, read before anything else is asked of it.
    func endFreely(_ drive: Freely, seen: [[Point]]) {
        let way = core.drivenRouteGpx()
        guard case .recording(let name) = drive else {
            drivenWay = way
            return
        }
        let writing = recorder
        writing?.cancel()
        recorder = Task { [weak self] in
            await writing?.value
            await self?.keepRecorded(name, way: way, seen: seen)
        }
    }

    private static func tellsEnough(_ parts: [[Point]]) -> Bool {
        parts.reduce(0) { sum, part in sum + zip(part, part.dropFirst()).reduce(0) { $0 + $1.0.meters(to: $1.1) } }
            >= shortestM
    }

    private func keepRecorded(_ name: String, way: Data?, seen: [[Point]]) async {
        // First of all where nothing that happens next can lose it.
        await keepDriven(seen, as: name)
        draftWaits = true
        if let way {
            guard let kept = await keepWay(way, name: name) else { return }
            draftWaits = false
            await shelf.forgetDraft()
            // What the driver went on to meanwhile comes first. The route is in the list.
            if !driving, !busy, drawer == nil, route == nil { await open(kept) } else { notice = L("driven_kept") }
        } else if await shelf.draft() == nil {
            draftWaits = false
            problem = L("record_nothing")
        } else {
            await showRecorded()
        }
    }

    /// Shows the recorded drive that has to be completed, or leaves it for when the screen is free.
    func showRecorded() async {
        recordedWaits = driving || busy || drawer != nil || route != nil
        if !recordedWaits { await showDraft() }
    }

    /// Puts a way driven in the list of routes. Nothing, and the driver is told, when it cannot be.
    private func keepWay(_ way: Data, name: String) async -> KeptRoute? {
        do {
            let info = try await Task.detached { try routeInfo(bytes: way) }.value
            let kept = try await shelf.keep(way, name: name, info: info)
            await refresh()
            return kept
        } catch {
            Self.freeLog.error("The way driven was not kept")
            problem = L("error_route_not_kept")
            return nil
        }
    }

    /// Ends when a recorded drive is a route, or shown to be completed.
    func recorded() async { await recorder?.value }

    /// Keeps the way just driven as a route, and opens it.
    func keepDrivenWay() async {
        guard !driving, !busy, let way = drivenWay else { return }
        let asked = request
        drivenWay = nil
        let moment = Date().formatted(date: .abbreviated, time: .shortened)
        guard let kept = await keepWay(way, name: L("record_name", moment)) else {
            // It can be tried again, unless another drive began.
            if !driving, drivenWay == nil { drivenWay = way }
            return
        }
        // What the driver went on to meanwhile comes first. The route is in the list.
        if asked == request, !driving, !busy, drawer == nil { await open(kept) } else { notice = L("driven_kept") }
    }

    private static let freeLog = Logger(subsystem: "app.drawnway", category: "free")
}

/// The ways to begin with no route at hand.
struct FreeWays: View {
    let model: DriveModel

    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 140), spacing: 10)], spacing: 10) {
            way(L("draw_route"), "scribble") { await model.startDrawing() }
            way(L("just_drive"), "car.fill") { await model.driveFreely() }
            way(L("record_route"), "record.circle") { await model.driveFreely(recording: true) }
        }
    }

    private func way(_ text: String, _ symbol: String, _ act: @escaping () async -> Void) -> some View {
        Button {
            Task { await act() }
        } label: {
            Label(text, systemImage: symbol)
        }
        .buttonStyle(SideButton())
    }
}

/// After a drive with no route: its way can be kept, to be followed line by line the next time.
struct KeepDrivenRow: View {
    let model: DriveModel

    var body: some View {
        HStack {
            Button {
                Task { await model.keepDrivenWay() }
            } label: {
                Label(L("keep_driven"), systemImage: "point.bottomleft.forward.to.point.topright.scurvepath")
            }
            .buttonStyle(SideButton())
            RoundButton(text: L("close"), symbol: "xmark") { model.drivenWay = nil }
        }
    }
}
