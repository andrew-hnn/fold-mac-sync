// swift-tools-version:5.9
import Foundation
import PackageDescription

// App Intents (Sources/FoldSync/Intents): the system finds them through metadata that appintentsmetadataprocessor
// builds from the compiler's constant values. scripts/bundle.sh sets FOLDSYNC_CONST_VALUES_DIR for its release
// (whole-module) build so FoldSync's constant values land there; plain `swift build` doesn't need them.
let constValuesDir = ProcessInfo.processInfo.environment["FOLDSYNC_CONST_VALUES_DIR"].flatMap { $0.isEmpty ? nil : $0 }
let appSwiftSettings: [SwiftSetting] = constValuesDir.map { dir in
    [.unsafeFlags([
        "-emit-const-values-path", "\(dir)/FoldSync.swiftconstvalues",
        "-Xfrontend", "-const-gather-protocols-file", "-Xfrontend", "\(dir)/protocols.json",
    ])]
} ?? []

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
        // IOBluetooth: hands-free (HFP: legacy call audio, the Mac's battery on the phone), HandsFree.swift only.
        // AVFoundation + Network: call audio over Wi-Fi (protocol v5), CallAudio.swift only.
        // CoreWLAN + CoreLocation: joining the Fold's instant hotspot, HotspotController.swift only.
        // ScreenCaptureKit + VideoToolbox + CoreMedia (+ AVFoundation, Network): screen sharing.
        .executableTarget(
            name: "FoldSync",
            dependencies: ["FoldSyncCore", "CGVirtualDisplayBridge"],
            swiftSettings: appSwiftSettings,
            linkerSettings: [
                // Siri, Shortcuts and Spotlight actions (Sources/FoldSync/Intents).
                .linkedFramework("AppIntents"),
                .linkedFramework("IOBluetooth"),
                .linkedFramework("AVFoundation"),
                .linkedFramework("Network"),
                .linkedFramework("CoreWLAN"),
                .linkedFramework("CoreLocation"),
                .linkedFramework("ScreenCaptureKit"),
                .linkedFramework("VideoToolbox"),
                .linkedFramework("CoreMedia"),
                // Checking the login password for watch unlock.
                .linkedFramework("OpenDirectory"),
                .linkedFramework("Carbon"),
            ]
        ),
        // Fold Mirroring.app: "Use my phone" as its own Dock app. AppKit only; talks to FoldSync by URL and
        // distributed notifications (Sources/FoldSync/PhoneApp.swift).
        .executableTarget(name: "FoldMirroring"),
        .testTarget(name: "FoldSyncCoreTests", dependencies: ["FoldSyncCore"]),
    ]
)
