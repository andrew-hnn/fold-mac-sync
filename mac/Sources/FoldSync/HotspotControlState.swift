import Foundation

/// The hotspot's state as Control Centre shows it. Written by FoldSync, read by the control extension
/// (ControlExtension/), through their app group; this file is compiled into both.
///
/// The group is "<team id>.foldsync", which macOS allows without a provisioning profile. scripts/bundle.sh
/// puts it in both Info.plists; without it (ad-hoc builds, which have no control) nothing is shared.
struct HotspotControlState: Equatable {
    static let kind = "io.github.andrewhnn.foldsync.mac.controls.hotspot"

    var on: Bool
    /// Short status while on, e.g. "Joining…" (never the network's name or passphrase).
    var status: String

    static let off = HotspotControlState(on: false, status: "Off")

    private static var store: UserDefaults? {
        guard let group = Bundle.main.object(forInfoDictionaryKey: "FoldSyncAppGroup") as? String, !group.isEmpty else { return nil }
        return UserDefaults(suiteName: group)
    }

    static func load() -> HotspotControlState {
        guard let store, store.bool(forKey: "hotspotOn") else { return .off }
        return HotspotControlState(on: true, status: store.string(forKey: "hotspotStatus") ?? "On")
    }

    /// False if nothing is shared.
    @discardableResult
    func save() -> Bool {
        guard let store = Self.store else { return false }
        store.set(on, forKey: "hotspotOn")
        store.set(status, forKey: "hotspotStatus")
        return true
    }
}
