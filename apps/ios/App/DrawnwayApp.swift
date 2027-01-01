import DrawnwayKit
import SwiftUI

@main
struct DrawnwayApp: App {
    /// One for the phone and the car, which may open without the phone.
    static let model = makeModel()

    /// Before the app has started: a notice that was touched is handed over only to who listens by then.
    init() { _ = Self.model }

    var body: some Scene {
        WindowGroup {
            RootView(model: Self.model) { scene, following in
                MapView(
                    scene: scene, following: following, pressed: Self.model.press, touched: Self.model.touch,
                    drew: Self.model.drew,
                    shown: { Self.model.maps?.visible = $0 }, aimed: { Self.model.middle = $0 })
            }
        }
    }

    /// The core fails to start only when what it carries inside is broken, which no driver can mend.
    private static func makeModel() -> DriveModel {
        do {
            return try DriveModel(settings: Settings(), store: MapLibrary())
        } catch {
            fatalError("The core did not start: \(error)")
        }
    }
}
