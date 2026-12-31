// swift-tools-version: 6.0
import PackageDescription

// The Rust core for Swift. Run apps/ios/tools/build_core.sh first: it makes the library and the
// Swift that calls it, and neither is committed.
let package = Package(
    name: "DrawnwayCore",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "DrawnwayCore", targets: ["DrawnwayCore"])],
    targets: [
        .binaryTarget(name: "DrawnwayCoreFFI", path: "build/DrawnwayCoreFFI.xcframework"),
        .target(name: "DrawnwayCore", dependencies: ["DrawnwayCoreFFI"]),
        .testTarget(name: "DrawnwayCoreTests", dependencies: ["DrawnwayCore"]),
    ]
)
