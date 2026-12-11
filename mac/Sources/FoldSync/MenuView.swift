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

            LiveSection(live: state.live)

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
            Toggle("Show Fold apps in the Dock", isOn: $state.handoffInDock)
                .help("While an app is open on the Fold, its icon appears in the Dock; click it to continue on the Mac.")
            Toggle("Offer Mac apps on the Fold", isOn: $state.handoffToFold)
                .help("Continue from Mac opens supported apps and browser pages. Browser pages use Fold Sync’s Accessibility permission.")

            Divider()

            ScreenSection(screen: state.screen, connected: state.ble == .connected)
            UniversalControlSection(control: state.control)

            Divider()

            Toggle("Mirror calls", isOn: $state.mirrorCalls)
            Toggle("Hear calls on Mac", isOn: $state.hearCallsOnMac)
            Toggle("Use Mac mic in calls", isOn: $state.useMacMicInCalls)
                .disabled(!state.hearCallsOnMac)
            if state.hearCallsOnMac {
                Text(state.callAudioText)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
            }
            if state.activeCallId != nil {
                if state.callAudioOnMac {
                    Button("Move audio to Fold") { state.moveAudioToFold() }
                } else {
                    Button("Move audio to Mac") { state.moveAudioToMac() }
                }
            }
            Toggle("Bluetooth hands-free (legacy)", isOn: $state.useMacForCallAudio)
            if state.useMacForCallAudio {
                callAudioSection
            }

            Divider()

            hotspotSection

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

    /// Instant hotspot: asks the Fold to turn its hotspot on and joins it (off again on the Fold by itself
    /// after 10 idle minutes or 2 minutes without the Bluetooth link).
    private var hotspotSection: some View {
        VStack(alignment: .leading, spacing: 2) {
            Toggle("Hotspot", isOn: Binding(
                get: { state.hotspotWanted },
                set: { state.setHotspot($0) }
            ))
            Text(state.hotspotText)
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(2)
        }
    }

    /// Picks the Fold among the Mac's paired classic-Bluetooth devices (pair it in System Settings first).
    @ViewBuilder
    private var callAudioSection: some View {
        let devices = state.pairedBluetoothDevices()
        VStack(alignment: .leading, spacing: 4) {
            if devices.isEmpty {
                Text("Pair the Fold in System Settings > Bluetooth first.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                Picker("Phone", selection: $state.handsFreeAddress) {
                    Text("None").tag(String?.none)
                    ForEach(devices) { d in
                        Text(d.name).tag(String?.some(d.address))
                    }
                }
            }
            row("Hands-free", state.handsFreeText)
                .font(.caption)
        }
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
