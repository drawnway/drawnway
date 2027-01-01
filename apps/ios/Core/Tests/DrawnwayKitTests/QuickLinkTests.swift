import Foundation
import Testing

@testable import DrawnwayKit
@testable import DrawnwayWidget

struct QuickLinkTests {
    @Test(arguments: QuickLink.allCases) func aTouchOfTheWidgetIsUnderstood(_ link: QuickLink) {
        #expect(QuickLink(link.url) == link)
        // And is not taken for a route somebody sent.
        #expect(!RouteLinks.isOne(link.url))
        #expect(!link.text.contains("_"))
    }

    @Test(arguments: [
        "drawnway://go/", "drawnway://go/else", "drawnway://go/home/x", "drawnway://route/home", "https://go/home",
        "drawnway:home",
    ])
    func otherLinksAreNot(_ text: String) throws {
        #expect(QuickLink(try #require(URL(string: text))) == nil)
    }
}
