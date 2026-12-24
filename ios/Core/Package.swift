// swift-tools-version:5.9
// The iPhone app's logic without any UI: prompts, answer chain, speech failover, voice
// detection and the interview flow. Ported from the Android domain module. `swift test` runs
// its tests on a Mac.
import PackageDescription

let package = Package(
    name: "HUCore",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [
        .library(name: "HUCore", targets: ["HUCore"])
    ],
    targets: [
        .target(name: "HUCore", path: "Sources/HUCore"),
        .testTarget(name: "HUCoreTests", dependencies: ["HUCore"], path: "Tests/HUCoreTests")
    ]
)
