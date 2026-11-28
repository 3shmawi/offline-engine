// swift-tools-version:5.9
import PackageDescription

// Platform-independent probe logic for the iOS spike (spikes/PROTOCOL.md).
// Builds on Linux too, so `swift test` runs without Xcode.
let package = Package(
    name: "SpikeCore",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "SpikeCore", targets: ["SpikeCore"])],
    targets: [
        .target(name: "SpikeCore"),
        .testTarget(name: "SpikeCoreTests", dependencies: ["SpikeCore"]),
    ]
)
