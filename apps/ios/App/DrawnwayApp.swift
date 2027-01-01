import DrawnwayKit
import SwiftUI

@main
struct DrawnwayApp: App {
    @State private var model = Self.makeModel()

    var body: some Scene {
        WindowGroup {
            RootView(model: model) { scene, following in
                MapView(scene: scene, following: following)
            }
        }
    }

    /// The core fails to start only when what it carries inside is broken, which no driver can mend.
    private static func makeModel() -> DriveModel {
        do {
            return try DriveModel(settings: Settings())
        } catch {
            fatalError("The core did not start: \(error)")
        }
    }
}
