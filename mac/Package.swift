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
        // Menu bar app (SwiftUI + AppKit + CoreBluetooth + IOBluetooth).
        // IOBluetooth: legacy hands-free (HFP), HandsFree.swift only.
        // AVFoundation + Network: call audio over Wi-Fi (protocol v5), CallAudio.swift only.
        // CoreWLAN + CoreLocation: joining the Fold's instant hotspot, HotspotController.swift only.
        // ScreenCaptureKit + VideoToolbox + CoreMedia (+ AVFoundation, Network): screen sharing.
        .executableTarget(
            name: "FoldSync",
            dependencies: ["FoldSyncCore", "CGVirtualDisplayBridge"],
            linkerSettings: [
                .linkedFramework("IOBluetooth"),
                .linkedFramework("AVFoundation"),
                .linkedFramework("Network"),
                .linkedFramework("CoreWLAN"),
                .linkedFramework("CoreLocation"),
                .linkedFramework("ScreenCaptureKit"),
                .linkedFramework("VideoToolbox"),
                .linkedFramework("CoreMedia"),
            ]
        ),
        // Fold Mirroring.app: "Use my phone" as its own Dock app. AppKit only; talks to FoldSync by URL and
        // distributed notifications (Sources/FoldSync/PhoneApp.swift).
        .executableTarget(name: "FoldMirroring"),
        .testTarget(name: "FoldSyncCoreTests", dependencies: ["FoldSyncCore"]),
    ]
)
