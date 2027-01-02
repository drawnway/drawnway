import Foundation

/// Where a touch of the widget leads. Only the name of it is in the link: the widget knows none of the driver's places.
public enum QuickLink: String, CaseIterable, Sendable {
    case search, home, work

    private static let (scheme, host) = ("drawnway", "go")

    public init?(_ url: URL) {
        guard url.scheme?.lowercased() == Self.scheme, url.host() == Self.host, url.pathComponents.count == 2 else {
            return nil
        }
        self.init(rawValue: url.lastPathComponent)
    }

    public var url: URL {
        var parts = URLComponents()
        (parts.scheme, parts.host, parts.path) = (Self.scheme, Self.host, "/\(rawValue)")
        guard let url = parts.url else { preconditionFailure("A link made of letters is an address") }
        return url
    }

    var text: String {
        switch self {
        case .search: L("search_where")
        case .home: L("place_home")
        case .work: L("place_work")
        }
    }

    var symbol: String {
        switch self {
        case .search: "magnifyingglass"
        case .home: "house.fill"
        case .work: "briefcase.fill"
        }
    }
}

/// A text of the app in the language of the phone.
// swift-format-ignore: AlwaysUseLowerCamelCase
func L(_ name: String) -> String { Bundle.module.localizedString(forKey: name, value: nil, table: nil) }
