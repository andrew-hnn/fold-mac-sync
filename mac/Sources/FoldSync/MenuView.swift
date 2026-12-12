import AppKit
import FoldSyncCore
import SwiftUI

/// The menu bar menu: status and the things used day to day. Everything set once lives in Settings.
struct MenuView: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("FoldSync").font(.headline)
                Spacer()
                Text(statusText)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }

            LiveSection(live: state.live)

            Divider()

            ScreenSection(screen: state.screen, connected: state.ble == .connected)

            TransferSection(transfers: state.transfers)

            if state.activeCallId != nil {
                Divider()
                if state.callAudioOnMac {
                    Button("Move call audio to Fold") { state.moveAudioToFold() }
                } else {
                    Button("Move call audio to Mac") { state.moveAudioToMac() }
                }
            }

            Divider()

            hotspotSection

            Divider()

            Button("Settings…") { state.openSettings() }
                .keyboardShortcut(",")
            Button("Quit FoldSync") { NSApplication.shared.terminate(nil) }
                .keyboardShortcut("q")
        }
        .buttonStyle(.borderless)
        .padding(12)
        .frame(width: 260)
    }

    /// One line: who the Mac is paired with and whether the link is up (details in Settings > General).
    private var statusText: String {
        if state.paused { return "Paused" }
        guard case .paired(let name) = state.pairing else { return state.pairingText }
        return state.ble == .connected ? name : "\(name) · \(state.bleText)"
    }

    /// Instant hotspot: asks the Fold to turn its hotspot on and joins it (off again on the Fold by itself
    /// after 10 idle minutes or 2 minutes without the Bluetooth link).
    private var hotspotSection: some View {
        VStack(alignment: .leading, spacing: 2) {
            Toggle("Hotspot", isOn: Binding(
                get: { state.hotspotWanted },
                set: { state.setHotspot($0) }
            ))
            if state.hotspotWanted || state.hotspotText != "Off" {
                Text(state.hotspotText)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
        }
    }
}

/// Screen sharing controls. Observes ScreenSharing directly so its state updates the menu.
private struct ScreenSection: View {
    @ObservedObject var screen: ScreenSharing
    let connected: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if screen.isRunning {
                Text(screen.statusText).lineLimit(1).truncationMode(.tail)
                Button("Stop screen sharing") { screen.stop() }
            } else {
                Button("Use my phone") { screen.start(.mirror) }
                    .disabled(!connected)
                    .help("Shows the Fold's screen in a Mac window.")
                Button("Use as display") { screen.start(.extend) }
                    .disabled(!connected)
                if let error = screen.lastError {
                    Text("Stopped: \(error)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)
                }
            }
        }
    }
}


private struct TransferSection: View {
    @ObservedObject var transfers: Transfers
    @State private var showFiles = false

    var body: some View {
        if let status = transfers.status {
            Text(status).font(.caption).foregroundStyle(.secondary)
        }
        if transfers.active {
            Button("Cancel transfers") { transfers.cancelAll() }
        }
        if !transfers.received.isEmpty {
            Button("Received files") { showFiles.toggle() }
                .popover(isPresented: $showFiles) {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 10) {
                            ForEach(transfers.received, id: \.self) { url in
                                Text(url.lastPathComponent)
                                    .onDrag { NSItemProvider(object: url as NSURL) }
                                    .contextMenu {
                                        Button("Show in Finder") {
                                            NSWorkspace.shared.activateFileViewerSelecting([url])
                                        }
                                    }
                            }
                        }.padding()
                    }.frame(minWidth: 230, idealHeight: 160, maxHeight: 260)
                }
        }
    }
}
