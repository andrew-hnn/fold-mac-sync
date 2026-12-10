import AppKit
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
