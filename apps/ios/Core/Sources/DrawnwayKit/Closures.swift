import DrawnwayCore
import SwiftUI

extension DriveModel {
    /// With no way out before the place marked, it is tried this much further on: about a city block.
    private static let furtherM = 100.0
    private static let closureTries = 3

    /// The driver sees that the road ahead is closed. It is kept off for the rest of the trip. A calculated route
    /// is asked for again around it. A line the driver brought stays as it is: the way back to it, once they
    /// turn off, joins it past the closure.
    func closeRoadAhead() async {
        guard mayCloseRoad, !closing, let load = route?.info.load else { return }
        closing = true
        defer { closing = false }
        let before = avoided.closed
        guard let place = core.markRoadClosed(furtherM: 0) else {
            problem = L("closed_nothing_ahead")
            return
        }
        avoided.close(place, after: before)
        guard drive?.reroutes == true else {
            notice = L("closed_kept")
            return keepClosures()
        }
        notice = nil
        var trouble = await calculateAgain(offClosures: true)
        var tries = 1
        // The vehicle and the place can be on one block, which has no other way out of it.
        while trouble == .noWay, tries < Self.closureTries, isStill(on: load),
            let further = core.markRoadClosed(furtherM: Self.furtherM * Double(tries))
        {
            tries += 1
            avoided.close(further, after: before)
            trouble = await calculateAgain(offClosures: true)
        }
        // The trip may have ended meanwhile, and its closures with it.
        guard driving else { return }
        defer { keepClosures() }
        if trouble != nil, !isStill(on: load), let now = route?.info.geometry {
            // The driver was given another route meanwhile, which may have been asked for before this was marked.
            let isClear = await Avoided.entered(by: now, of: avoided.closures).isEmpty
            trouble = isClear ? nil : await calculateAgain(offClosures: true)
            guard driving else { return }
        }
        switch trouble {
        // What it still goes through is told as well.
        case nil: notice = [L("closed_around"), notice].compactMap(\.self).joined(separator: "\n")
        case .noWay:
            avoided.close(place, after: before)
            problem = L("closed_no_way")
        case .offline, .service:
            avoided.close(place, after: before)
            problem = L("error_road_service")
        }
    }

    /// A simulation goes on along the line it began with.
    var mayCloseRoad: Bool { driving && !simulated && !freely.on }

    private func isStill(on load: UInt64) -> Bool { driving && route?.info.load == load }

    /// For the trip to keep off them still, should the system close the app.
    private func keepClosures() {
        settings.underway?.closed = avoided.closed
    }
}

/// Tells that the road ahead is closed. It is asked once more, for a thumb may land on it.
struct RoadClosedButton: View {
    let model: DriveModel
    @State private var asks = false

    var body: some View {
        RoundButton(text: L("closed_ahead"), symbol: "nosign") { asks = true }
            .disabled(model.closing)
            .alert(L("closed_ask"), isPresented: $asks) {
                Button(L("closed_confirm")) { Task { await model.closeRoadAhead() } }
                Button(L("cancel"), role: .cancel) {}
            } message: {
                Text(model.drive?.reroutes == true ? L("closed_calculated") : L("closed_own_route"))
            }
    }
}
