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
    private static let againAfterMs: UInt64 = 60_000
    private static let log = Logger(subsystem: "app.drawnway", category: "around")

    private let core: Core
    private let marks: Roadside
    private let closed: Roadside
    private let now: () -> UInt64
    private var reading: Task<Void, Never>?
    private var notBefore: UInt64 = 0

    init(core: Core, marks: Roadside, closed: Roadside, now: @escaping () -> UInt64) {
        (self.core, self.marks, self.closed, self.now) = (core, marks, closed, now)
    }

    /// Called at each position, one reading at a time.
    func look(options: RouteOptions, show: @escaping (RoadMarks) -> Void) {
        guard reading == nil, now() >= notBefore else { return }
        let (points, roads) = (core.aroundDue(), core.closedDue())
        guard points != nil || roads != nil else { return }
        reading = Task {
            var missed = false
            if let points {
                let (files, complete) = await marks.files(points.tiles)
                missed = !complete
                if !files.isEmpty, !Task.isCancelled {
                    do { show(try await marked(files, at: points.at)) } catch {
                        await unreadable(marks, points.tiles)
                        missed = true
                    }
                }
            }
            if let roads, !Task.isCancelled {
                let (files, complete) = await closed.files(roads.tiles)
                missed = missed || !complete
                if !files.isEmpty, !Task.isCancelled {
                    do { try await close(files, at: roads.at, options) } catch {
                        await unreadable(closed, roads.tiles)
                        missed = true
                    }
                }
            }
            guard !Task.isCancelled else { return }
            if missed { notBefore = now() + Self.againAfterMs }
            reading = nil
        }
    }

    func end() {
        reading?.cancel()
        reading = nil
        notBefore = 0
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
        let drawing = Drawing(driven: parts)
        guard drawing.trace.spots.count > 1 else { return }
        do {
            try await shelf.keepDraft(Draft(drawing, name: name, from: nil))
        } catch {
            Self.freeLog.error("The drive being recorded was not written")
        }
    }

    /// What the core has of a free drive, read before anything else is asked of it.
    func endFreely(_ drive: Freely, seen: [[Point]]) {
        let (way, parts) = (core.drivenRouteGpx(), core.drivenParts())
        guard case .recording(let name) = drive else {
            drivenWay = way
            return
        }
        let writing = recorder
        writing?.cancel()
        recorder = Task { [weak self] in
            await writing?.value
            await self?.keepRecorded(name, way: way, parts: parts, seen: seen)
        }
    }

    private func keepRecorded(_ name: String, way: Data?, parts: [[Point]], seen: [[Point]]) async {
        guard way != nil || !parts.isEmpty else {
            await shelf.forgetDraft()
            problem = L("record_nothing")
            return
        }
        // First of all where nothing that happens next can lose it.
        await keepDriven(seen, as: name)
        draftWaits = true
        // What the driver went on to meanwhile comes first.
        guard !driving, !busy, drawer == nil, route == nil else { return }
        if let way {
            guard await openDrawn(way, name: name) else { return }
            draftWaits = false
            await shelf.forgetDraft()
        } else {
            draftWaits = false
            drawer = makeDrawer(Drawing(driven: parts), name: name, restored: true, incomplete: true)
        }
    }

    /// Ends when a recorded drive is a route, or shown to be completed.
    func recorded() async { await recorder?.value }

    /// Keeps the way just driven as a route, and opens it.
    func keepDrivenWay() async {
        guard !driving, !busy, let way = drivenWay else { return }
        drivenWay = nil
        let moment = Date().formatted(date: .abbreviated, time: .shortened)
        if await !openDrawn(way, name: L("record_name", moment)), route == nil, !driving { drivenWay = way }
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
