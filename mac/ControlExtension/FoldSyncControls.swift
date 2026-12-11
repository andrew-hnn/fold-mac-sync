// Control Centre controls (macOS 26): "Use Fold as display". A WidgetKit ControlWidget in an app extension,
// built by the Xcode project generated from project.yml (SwiftPM can't build extensions) and embedded in
// FoldSync.app/Contents/PlugIns/FoldSyncControls.appex by scripts/bundle.sh.
//
// The extension has no Bluetooth link, so the button only opens foldsync://display/toggle; FoldSync (launched
// if needed) starts "Use as display", or stops it if the Fold already is one.
import AppIntents
import AppKit
import SwiftUI
import WidgetKit

@main
struct FoldSyncControls: WidgetBundle {
    var body: some Widget {
        UseFoldAsDisplayControl()
    }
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

    @MainActor
    func perform() async throws -> some IntentResult {
        guard let url = URL(string: "foldsync://display/toggle"), NSWorkspace.shared.open(url) else {
            throw CocoaError(.fileNoSuchFile)
        }
        return .result()
    }
}
