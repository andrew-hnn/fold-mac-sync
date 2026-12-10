import AppKit
import FoldSyncCore
import SwiftUI

struct MenuView: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("FoldSync").font(.headline)

            row("Pairing", state.pairingText)
            row("Bluetooth", state.bleText)

            Divider()

            clipRow("Last sent", state.lastSent)
            clipRow("Last received", state.lastReceived)

            Divider()

            HStack {
                Toggle("Mirror notifications", isOn: $state.mirrorNotifications)
                Spacer()
                Text(state.notifsTodayText)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Divider()

            ScreenSection(screen: state.screen, connected: state.ble == .connected)

            Divider()

            Toggle("Pause sync", isOn: $state.paused)
            Button("Pair new phone…") { state.startPairing() }
            if case .paired = state.pairing {
                Text("Pairing again replaces the current phone.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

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
            Text(value)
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

/// Screen sharing controls. Observes ScreenSharing directly so its state updates the menu.
private struct ScreenSection: View {
    @ObservedObject var screen: ScreenSharing
    let connected: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text("Screen").foregroundStyle(.secondary)
                Spacer()
                Text(screen.statusText).lineLimit(1).truncationMode(.tail)
            }
            if screen.isRunning {
                Button("Stop screen sharing") { screen.stop() }
            } else {
                HStack {
                    Button("Use as display") { screen.start(.extend) }
                    Button("Mirror phone") { screen.start(.mirror) }
                }
                .disabled(!connected)
                Picker("Playback", selection: $screen.smooth) {
                    Text("Low latency").tag(false)
                    Text("Smooth").tag(true)
                }
                .pickerStyle(.segmented)
                .help("Smooth shows frames \(ScreenSharing.smoothBufferMs) ms later, at an even pace, to hide short Wi-Fi hiccups.")
            }
        }
    }
}
