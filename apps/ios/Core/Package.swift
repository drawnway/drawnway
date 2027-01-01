// swift-tools-version: 6.0
import PackageDescription

// What the iPhone app is made of, apart from its map and its shell, so that it builds and is tested
// on a Mac with no Xcode. Run apps/ios/tools/build_core.sh first: it makes the Rust library, the
// Swift that calls it and the shared texts, and none of them is committed.
let package = Package(
    name: "DrawnwayCore",
    defaultLocalization: "en",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "DrawnwayCore", targets: ["DrawnwayCore"]),
        .library(name: "DrawnwayKit", targets: ["DrawnwayKit"]),
        .library(name: "DrawnwayWidget", targets: ["DrawnwayWidget"]),
    ],
    targets: [
        .binaryTarget(name: "DrawnwayCoreFFI", path: "build/DrawnwayCoreFFI.xcframework"),
        .target(name: "DrawnwayCore", dependencies: ["DrawnwayCoreFFI"]),
        .target(
            name: "DrawnwayKit",
            dependencies: ["DrawnwayCore", "DrawnwayWidget"],
            resources: [
                .process("Shared/en.lproj"), .process("Shared/pt-BR.lproj"), .process("Shared/es.lproj"),
                .process("Shared/zh-Hans.lproj"), .copy("Shared/styles"), .copy("Shared/samples"),
                .copy("Shared/licenses"),
            ]
        ),
        // Apart from the rest: a widget may take little memory, and needs nothing of the core.
        .target(name: "DrawnwayWidget", resources: [.process("Shared")]),
        .testTarget(name: "DrawnwayCoreTests", dependencies: ["DrawnwayCore"]),
        .testTarget(name: "DrawnwayKitTests", dependencies: ["DrawnwayKit"], resources: [.copy("Files")]),
    ]
)
