// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "FoldSync",
    platforms: [.macOS(.v13)],
    targets: [
        // Protocol, crypto, chunking, dedup. Foundation + CryptoKit only, no AppKit.
        .target(name: "FoldSyncCore"),
        // Declarations of the private CGVirtualDisplay classes (screen sharing, extend mode).
        .target(
            name: "CGVirtualDisplayBridge",
            linkerSettings: [.linkedFramework("CoreGraphics")]
        ),
        // Menu bar app (SwiftUI + AppKit + CoreBluetooth; ScreenCaptureKit + VideoToolbox for screen sharing).
        .executableTarget(
            name: "FoldSync",
            dependencies: ["FoldSyncCore", "CGVirtualDisplayBridge"],
            linkerSettings: [
                .linkedFramework("ScreenCaptureKit"),
                .linkedFramework("VideoToolbox"),
                .linkedFramework("CoreMedia"),
                .linkedFramework("AVFoundation"),
            ]
        ),
        .testTarget(name: "FoldSyncCoreTests", dependencies: ["FoldSyncCore"]),
    ]
)
