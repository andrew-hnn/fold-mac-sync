import AppKit
import FoldSyncCore
import SwiftUI

/// The menu bar panel: the things used day to day. Like the system's menu extras it says nothing about the
/// connection while it works; details and everything set once live in Settings, the hotspot in Control Centre.
struct MenuView: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            problem

            ScreenTiles(screen: state.screen, connected: state.ble == .connected)

            hotspot

            if state.activeCallId != nil {
                MenuCard(icon: "phone.fill", active: true, title: "Call audio") {
                    Picker("Call audio", selection: Binding(
                        get: { state.callAudioOnMac },
                        set: { $0 ? state.moveAudioToMac() : state.moveAudioToFold() }
                    )) {
                        Text("Fold").tag(false)
                        Text("Mac").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()
                    .fixedSize()
                }
            }

            LiveSection(live: state.live)

            TransferSection(transfers: state.transfers)

            VStack(spacing: 0) {
                Divider().padding(.horizontal, 8).padding(.bottom, 4)
                MenuRow(title: "Bridge Settings…", shortcut: "⌘,") { state.openSettings() }
                    .keyboardShortcut(",")
                MenuRow(title: "Quit Bridge", shortcut: "⌘Q") { NSApplication.shared.terminate(nil) }
                    .keyboardShortcut("q")
            }
        }
        .padding(10)
        .frame(width: 300)
    }

    /// Only when something needs attention: not paired, paused, or no link to the phone.
    @ViewBuilder private var problem: some View {
        switch state.pairing {
        case .unpaired:
            MenuCard(icon: "iphone.slash", title: "No phone paired") {
                Button("Pair…") { state.startPairing() }
            }
        case .waitingForPhone:
            MenuCard(icon: "qrcode", title: "Waiting for the phone", subtitle: "Scan the code with Bridge on the Fold.") {
                Button("New Code") { state.startPairing() }
            }
        case .paired(let name):
            if state.ble != .connected {
                HStack(alignment: .top, spacing: 10) {
                    MenuIcon(name: "iphone.slash", active: false)
                    VStack(alignment: .leading, spacing: 5) {
                        Text("\(name) isn’t connected").font(.system(size: 13, weight: .semibold))
                        Text(linkProblem).font(.system(size: 11)).foregroundStyle(.secondary)
                        Button("Pair New Phone…") { state.startPairing() }.controlSize(.small)
                        Text("Replaces the current phone.").font(.system(size: 11)).foregroundStyle(.secondary)
                    }
                    .fixedSize(horizontal: false, vertical: true)
                }
                .menuCard()
            }
            if state.paused {
                MenuCard(icon: "pause.fill", title: "Sync is paused") {
                    Button("Resume") { state.paused = false }
                }
            }
        }
    }

    private var linkProblem: String {
        switch state.ble {
        case .off: return "Bluetooth is off."
        case .unauthorized: return "Allow Bridge in System Settings > Privacy & Security > Bluetooth."
        default: return "Looking for it over Bluetooth…"
        }
    }

    /// Switched on from Control Centre; here only while it is on, or to say why it isn't.
    @ViewBuilder private var hotspot: some View {
        if state.hotspotWanted || state.hotspotPhase != .off {
            MenuCard(icon: "personalhotspot", active: state.hotspotWanted, title: "Fold hotspot", subtitle: state.hotspotText) {
                if state.hotspotPhase == .onPhone {
                    Button("Join") { state.setHotspot(true) }
                }
                Toggle("Fold hotspot", isOn: Binding(
                    get: { state.hotspotWanted },
                    set: { state.setHotspot($0) }
                ))
                .toggleStyle(.switch)
                .labelsHidden()
            }
        }
    }
}

/// "Use my phone" and "Use as display". Observes ScreenSharing directly so its state updates the panel.
private struct ScreenTiles: View {
    @ObservedObject var screen: ScreenSharing
    let connected: Bool

    var body: some View {
        HStack(spacing: 8) {
            tile("Use my phone", icon: "iphone", start: .mirror, showing: [.mirror, .app])
            tile("Use as display", icon: "display", start: .extend, showing: [.extend])
        }
        if let error = screen.lastError, !screen.isRunning {
            Text("Screen sharing stopped: \(error)")
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
                .lineLimit(3)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 8)
        }
    }

    private func tile(_ title: String, icon: String, start: ScreenProto.Mode, showing: [ScreenProto.Mode]) -> some View {
        var active = false
        var subtitle = "Off"
        switch screen.phase {
        case .waiting(let mode) where showing.contains(mode):
            active = true
            subtitle = "Connecting…"
        case .active(let mode) where showing.contains(mode):
            active = true
            subtitle = "On. Click to stop"
        default: break
        }
        return MenuTile(title: title, subtitle: subtitle, icon: icon, active: active) {
            if active { screen.stop() } else { screen.start(start) }
        }
        .disabled(!active && (!connected || screen.isRunning))
        .help(start == .mirror ? "Shows the Fold's screen in a Mac window." : "Makes the Fold a second display for this Mac.")
    }
}

private struct TransferSection: View {
    @ObservedObject var transfers: Transfers
    @State private var showFiles = false

    var body: some View {
        if transfers.status != nil || transfers.active || !transfers.received.isEmpty {
            MenuCard(icon: "arrow.up.arrow.down", active: transfers.active, title: "Files", subtitle: transfers.status) {
                if transfers.active {
                    Button("Cancel") { transfers.cancelAll() }
                } else if !transfers.received.isEmpty {
                    Button("Received") { showFiles.toggle() }
                        .popover(isPresented: $showFiles) { files }
                }
            }
        }
    }

    private var files: some View {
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
