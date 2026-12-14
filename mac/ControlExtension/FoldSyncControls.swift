// Control Centre controls (macOS 26): "Fold Hotspot" and "Use Fold as display". WidgetKit ControlWidgets in an
// app extension, which scripts/bundle.sh compiles (SwiftPM can't build extensions) and embeds in
// FoldSync.app/Contents/PlugIns/FoldSyncControls.appex.
//
// The extension has no Bluetooth link, so controls only open foldsync:// URLs; FoldSync (launched if needed)
// does the work. The hotspot's state comes back through HotspotControlState.
import AppIntents
import AppKit
import SwiftUI
import WidgetKit

@main
struct FoldSyncControls: WidgetBundle {
    var body: some Widget {
        FoldHotspotControl()
        UseFoldAsDisplayControl()
    }
}

struct FoldHotspotControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: HotspotControlState.kind, provider: Provider()) { state in
            ControlWidgetToggle("Fold Hotspot", isOn: state.on, action: SetFoldHotspotIntent()) { isOn in
                Label(isOn ? (state.on ? state.status : "Turning on…") : "Off", systemImage: "personalhotspot")
            }
        }
        .displayName("Fold Hotspot")
        .description("Turns on your Fold's hotspot and joins it. AirDrop on the Fold is off meanwhile.")
    }

    struct Provider: ControlValueProvider {
        let previewValue = HotspotControlState.off
        func currentValue() async throws -> HotspotControlState { .load() }
    }
}

struct SetFoldHotspotIntent: SetValueIntent {
    static let title: LocalizedStringResource = "Set Fold Hotspot"
    static let description = IntentDescription("Turns your Fold's hotspot on or off.")

    @Parameter(title: "On")
    var value: Bool

    func perform() async throws -> some IntentResult {
        // Shown until FoldSync reports what really happened; the system re-reads the state right after this.
        (value ? HotspotControlState(on: true, status: "Turning on…") : .off).save()
        try await openInFoldSync(value ? "foldsync://hotspot/on" : "foldsync://hotspot/off")
        return .result()
    }
}

/// Hands a command to FoldSync without bringing it forward.
private func openInFoldSync(_ string: String) async throws {
    guard let url = URL(string: string) else { throw CocoaError(.fileNoSuchFile) }
    let configuration = NSWorkspace.OpenConfiguration()
    configuration.activates = false
    _ = try await NSWorkspace.shared.open(url, configuration: configuration)
}

struct UseFoldAsDisplayControl: ControlWidget {
    static let kind = "io.github.andrewhnn.foldsync.mac.controls.display"

    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: Self.kind) {
            ControlWidgetButton(action: ToggleFoldDisplayIntent()) {
                Label("Use Fold as display", systemImage: "rectangle.on.rectangle")
            }
        }
        .displayName("Use Fold as display")
        .description("Uses your Fold as a second display. Press again to stop.")
    }
}

struct ToggleFoldDisplayIntent: AppIntent {
    static let title: LocalizedStringResource = "Use Fold as display"
    static let description = IntentDescription("Starts or stops using your Fold as a second display.")

    func perform() async throws -> some IntentResult {
        try await openInFoldSync("foldsync://display/toggle")
        return .result()
    }
}
