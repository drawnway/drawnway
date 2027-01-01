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

    /// The widget opens the app and asks at once: it has to find all the app keeps, as the first screen does.
    @Test @MainActor func whoeverAsksForTheStartGetsAllOfIt() async throws {
        let corner = Corner()
        let before = try corner.model()
        await before.start()
        await before.open(file: try corner.file("Mill"))
        let model = try corner.model()
        func seen() async -> Int {
            await model.start()
            return model.routes.count
        }
        async let screen = seen()
        async let widget = seen()
        #expect(await [screen, widget] == [1, 1])
    }
}
