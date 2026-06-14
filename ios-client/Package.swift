// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "P2PTransferCore",
    platforms: [
        .iOS(.v17),
        .macOS(.v14)
    ],
    products: [
        .library(
            name: "P2PTransferCore",
            targets: ["P2PTransferCore"]
        )
    ],
    targets: [
        .target(
            name: "P2PTransferCore",
            path: "Sources/P2PTransferCore"
        ),
        .testTarget(
            name: "P2PTransferCoreTests",
            dependencies: ["P2PTransferCore"],
            path: "Tests/P2PTransferCoreTests"
        )
    ]
)
