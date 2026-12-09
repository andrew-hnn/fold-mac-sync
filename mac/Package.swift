// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "FoldSync",
    platforms: [.macOS(.v13)],
    targets: [
        // Protocol, crypto, chunking, dedup. Foundation + CryptoKit only, no AppKit.
        .target(name: "FoldSyncCore"),
        // Menu bar app (SwiftUI + AppKit + CoreBluetooth + IOBluetooth).
        // IOBluetooth: optional hands-free (HFP) call audio, HandsFree.swift only.
        // CoreWLAN + CoreLocation: joining the Fold's instant hotspot, HotspotController.swift only.
        .executableTarget(name: "FoldSync", dependencies: ["FoldSyncCore"],
                          linkerSettings: [.linkedFramework("IOBluetooth"),
                                           .linkedFramework("CoreWLAN"),
                                           .linkedFramework("CoreLocation")]),
        .testTarget(name: "FoldSyncCoreTests", dependencies: ["FoldSyncCore"]),
    ]
)
