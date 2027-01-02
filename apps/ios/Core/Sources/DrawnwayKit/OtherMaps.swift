import DrawnwayCore
import SwiftUI

/// Addresses that open in the app of Google Maps, or on its page. Nothing comes back from there.
enum OtherMaps {
    /// The page takes no more stops than this. Its app takes all that a trip can have.
    private static let stopsOnThePage = 3

    /// The very spot. Not by its name: that finds another one of the same chain, in another part of the city.
    static func at(_ point: Point) -> URL? { link("search/?api=1&query=\(pair(point))") }

    /// What the street looks like there.
    static func street(at point: Point) -> URL? { link("@?api=1&map_action=pano&viewpoint=\(pair(point))") }

    /// The way given between the ends of a route, through its stops, for the driver to compare by eye.
    static func route(from: Point, to: Point, stops: [Point]) -> URL? {
        let through = stops.isEmpty ? "" : "&waypoints=" + stops.map(pair).joined(separator: "%7C")
        return link("dir/?api=1&travelmode=driving&origin=\(pair(from))&destination=\(pair(to))\(through)")
    }

    static func fitsThePage(_ stops: [Point]) -> Bool { stops.count <= stopsOnThePage }

    private static func link(_ rest: String) -> URL? { URL(string: "https://www.google.com/maps/" + rest) }

    private static func pair(_ point: Point) -> String {
        String(format: "%.6f,%.6f", locale: Locale(identifier: "en_US_POSIX"), point.lat, point.lng)
    }

    /// Whether the app of Google Maps is there, and took it.
    @MainActor static func openInApp(_ url: URL) async -> Bool {
        #if os(iOS)
            await UIApplication.shared.open(url, options: [.universalLinksOnly: true])
        #else
            false
        #endif
    }
}

/// Shows a place in the other map.
struct OtherMapButtons: View {
    let point: Point
    @Environment(\.openURL) private var openURL

    var body: some View {
        if let url = OtherMaps.at(point) {
            Button(L("place_google_maps"), systemImage: "map") { openURL(url) }
        }
        if let url = OtherMaps.street(at: point) {
            Button(L("place_street_view"), systemImage: "binoculars") { openURL(url) }
        }
    }
}

/// Opens the same trip in the other map, which may know of a street that changed.
struct CheckOnGoogle: View {
    let model: DriveModel
    let line: [Point]
    let stops: [Point]
    @Environment(\.openURL) private var openURL

    var body: some View {
        if let from = line.first, let to = line.last, let url = OtherMaps.route(from: from, to: to, stops: stops) {
            Button {
                Task {
                    if await OtherMaps.openInApp(url) { return }
                    if OtherMaps.fitsThePage(stops) { openURL(url) } else { model.notice = L("google_needs_app") }
                }
            } label: {
                Label(L("parking_check_google"), systemImage: "map").frame(minHeight: 44)
            }
        }
    }
}
