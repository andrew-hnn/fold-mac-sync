// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "FoldSync",
    platforms: [.macOS(.v13)],
    targets: [
        // Protocol, crypto, chunking, dedup. Foundation + CryptoKit only, no AppKit.
        .target(name: "FoldSyncCore"),
        // Menu bar app (SwiftUI + AppKit + CoreBluetooth).
        .executableTarget(name: "FoldSync", dependencies: ["FoldSyncCore"]),
        .testTarget(name: "FoldSyncCoreTests", dependencies: ["FoldSyncCore"]),
    ]
)
