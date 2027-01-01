import DrawnwayCore
import Foundation

/// A route carried whole in a link, which no server sees.
enum RouteLinks {
    private static let scheme = "drawnway"
    private static let host = "route"

    static func isOne(_ address: URL) -> Bool { address.scheme?.lowercased() == scheme && address.host() == host }

    /// What a link that somebody sent could not be read for.
    static func text(of error: RouteLinkError) -> String {
        switch error {
        case .NewerVersion: L("error_link_newer")
        case .TooLong: L("link_too_long")
        case .Unreadable: L("error_link_unreadable")
        }
    }
}

/// A kept route as a link, ready to be handed on.
struct SharedLink: Identifiable {
    let id = UUID()
    let name: String
    let link: String
    /// The same link as a code another phone reads off this one.
    let code: QrSquares?
}

extension DriveModel {
    /// Opens a route link, which is then checked like any other file.
    func open(link: URL) async {
        let text = link.absoluteString
        let asked = leaveRequest()
        do {
            let shared = try await Task.detached { try readRouteLink(link: text) }.value
            // The driver went on to something else.
            guard asked == request else { return }
            await open(bytes: shared.gpx, name: shared.name ?? L("unnamed_route"))
        } catch {
            guard asked == request else { return }
            problem = (error as? RouteLinkError).map(RouteLinks.text(of:)) ?? L("error_link_unreadable")
        }
    }

    /// Nothing when the line does not fit in a link, which is then told.
    func link(to kept: KeptRoute, asCode: Bool) async -> SharedLink? {
        do {
            let bytes = try await inUse(kept)
            return try await Task.detached {
                let link = try routeLink(bytes: bytes, name: kept.name)
                let code = asCode ? qrSquares(text: link) : nil
                // A code too small to be read by a camera is none.
                if asCode, code == nil { throw RouteLinkError.TooLong }
                return SharedLink(name: kept.name, link: link, code: code)
            }.value
        } catch let error as RouteLinkError {
            problem = RouteLinks.text(of: error)
        } catch {
            problem = L("error_library")
        }
        return nil
    }

    /// The line as it is driven: with the ways around in it, when the driver chose those.
    func inUse(_ kept: KeptRoute) async throws -> Data {
        if let fixed = goodToday(await shelf.beside(kept.id, reversed: false)), fixed.chosen { return fixed.gpx }
        return try await shelf.file(of: kept.id)
    }
}
