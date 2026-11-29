// swift-tools-version:5.9
import PackageDescription

// The iOS (and macOS) SDK around the Kotlin Multiplatform core.
// Build the core first: `cd core && ./gradlew assembleOfflineEngineCoreReleaseXCFramework`, then copy
// core/build/XCFrameworks/release/OfflineEngineCore.xcframework into ios/OfflineEngine/Frameworks/
// (CI does this; see .github/workflows/spike.yml → core-apple).
let package = Package(
    name: "OfflineEngine",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [.library(name: "OfflineEngine", targets: ["OfflineEngine"])],
    targets: [
        .binaryTarget(name: "OfflineEngineCore", path: "Frameworks/OfflineEngineCore.xcframework"),
        .target(name: "OfflineEngine", dependencies: ["OfflineEngineCore"]),
        .testTarget(name: "OfflineEngineTests", dependencies: ["OfflineEngine"]),
    ]
)
