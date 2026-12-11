// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "ConfluoCore",
    defaultLocalization: "it",
    platforms: [
        .iOS(.v17),
        .macOS(.v14),
    ],
    products: [
        .library(
            name: "ConfluoCore",
            targets: ["ConfluoCore"]
        ),
    ],
    targets: [
        .target(
            name: "ConfluoCore",
            path: "Sources/ConfluoCore"
        ),
        .testTarget(
            name: "ConfluoCoreTests",
            dependencies: ["ConfluoCore"],
            path: "Tests/ConfluoCoreTests"
        ),
    ]
)
