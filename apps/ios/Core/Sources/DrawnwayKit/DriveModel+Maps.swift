import DrawnwayCore
import Foundation

/// How much of a route has its map on the phone.
enum KeptMap: Equatable {
    case none, whole
    /// So many meters of it.
    case part(Double)
}

extension DriveModel {
    /// The line as it is in the file: a route is cut into the same parts whichever way it is driven.
    private func line(of route: OpenRoute) -> [Point] {
        route.reversed ? route.info.geometry.reversed() : route.info.geometry
    }

    func keptMap(of route: OpenRoute) -> KeptMap {
        guard let maps, let kept = route.kept else { return .none }
        let covered = maps.covered(line(of: route), of: kept.id)
        // The two lengths are measured apart, so they differ by a little.
        if covered <= 0 { return .none }
        return covered >= route.info.lengthM * 0.999 ? .whole : .part(covered)
    }

    func keepMap(of route: OpenRoute) async {
        guard let maps, let kept = route.kept else { return }
        await telling { () throws(OfflineMaps.Trouble) in
            _ = try await maps.keep(line(of: route), name: kept.name, of: kept.id)
        }
    }

    func deleteMap(of route: OpenRoute) async {
        guard let maps, let kept = route.kept else { return }
        await maps.forget(kept.id)
    }

    func keepVisibleMap() async {
        guard let maps else { return }
        await telling { () throws(OfflineMaps.Trouble) in try await maps.keepVisible(name: L("offline_area")) }
    }

    func makeMapAgain(_ parts: [OfflineMaps.Kept]) async {
        guard let maps else { return }
        await telling { () throws(OfflineMaps.Trouble) in try await maps.again(parts) }
    }

    func deleteMap(_ parts: [OfflineMaps.Kept]) async {
        guard let maps else { return }
        await telling { () throws(OfflineMaps.Trouble) in try await maps.remove(parts.map(\.id)) }
    }

    private func telling(_ work: () async throws(OfflineMaps.Trouble) -> Void) async {
        do { try await work() } catch { problem = error.text }
    }
}
