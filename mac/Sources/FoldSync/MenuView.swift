import AppKit
import FoldSyncCore
import SwiftUI

/// The menu-bar popover: a lightweight status + quick-actions menu. Everything configurable lives in the
/// Settings window now (⌘, / "Settings…"); this keeps only glanceable status and the most-used actions.
struct MenuView: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("FoldSync").font(.headline)

            row("Pairing", state.pairingText)
            row("Bluetooth", state.bleText)
            ScreenStatusRow(screen: state.screen)

            LiveSection(live: state.live)

            Divider()

            clipRow("Last sent", state.lastSent)
            clipRow("Last received", state.lastReceived)

            Divider()

            ScreenQuickActions(screen: state.screen, connected: state.ble == .connected)
            Toggle("Pause sync", isOn: $state.paused)

            Divider()

            Button("Settings…") { openAppSettings() }
                .keyboardShortcut(",", modifiers: .command)
            Button("Pair new phone…") { state.startPairing() }

            Divider()

            Button("Quit FoldSync") { NSApplication.shared.terminate(nil) }
        }
        .padding(12)
        .frame(width: 290)
    }

    private func row(_ title: String, _ value: String) -> some View {
        HStack {
            Text(title).foregroundStyle(.secondary)
            Spacer()
            Text(value).lineLimit(1).truncationMode(.tail)
        }
    }

    @ViewBuilder
    private func clipRow(_ title: String, _ clip: ClipInfo?) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack {
                Text(title).foregroundStyle(.secondary)
                Spacer()
                if let clip {
                    Text(clip.date, style: .relative).font(.caption).foregroundStyle(.secondary)
                }
            }
            Text(clip?.preview ?? "—")
                .lineLimit(2)
                .font(.callout)
        }
    }
}

/// Screen status line. Observes ScreenSharing directly so the live phase (waiting / active / stopped)
/// updates in the menu.
private struct ScreenStatusRow: View {
    @ObservedObject var screen: ScreenSharing

    var body: some View {
        HStack {
            Text("Screen").foregroundStyle(.secondary)
            Spacer()
            Text(screen.statusText).lineLimit(1).truncationMode(.tail)
        }
    }
}

/// The one screen control kept in the menu: start (when connected) or stop. Observes ScreenSharing
/// directly so the button reflects live state. Fuller controls (playback, display vs. mirror detail)
/// live in Settings → Screen.
private struct ScreenQuickActions: View {
    @ObservedObject var screen: ScreenSharing
    let connected: Bool

    var body: some View {
        if screen.isRunning {
            Button("Stop screen sharing") { screen.stop() }
        } else {
            HStack {
                Button("Use as display") { screen.start(.extend) }
                Button("Mirror phone") { screen.start(.mirror) }
            }
            .disabled(!connected)
        }
    }
}
