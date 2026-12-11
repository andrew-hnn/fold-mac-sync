import AppKit
import FoldSyncCore
import SwiftUI

private enum SettingsSection: CaseIterable {
    case general, screen, calls, handoff

    var title: String {
        switch self {
        case .general: "General"
        case .screen: "Screen"
        case .calls: "Calls"
        case .handoff: "Handoff & Notifications"
        }
    }

    var icon: String {
        switch self {
        case .general: "gearshape"
        case .screen: "display"
        case .calls: "phone"
        case .handoff: "bell"
        }
    }
}

private final class SettingsNavigation: ObservableObject {
    @Published var section: SettingsSection = .general
}

private struct SettingsSidebar: View {
    @ObservedObject var navigation: SettingsNavigation

    var body: some View {
        List(selection: Binding<SettingsSection?>(
            get: { navigation.section },
            set: { if let section = $0 { navigation.section = section } }
        )) {
            ForEach(SettingsSection.allCases, id: \.self) { section in
                Label(section.title, systemImage: section.icon)
                    .tag(section)
            }
        }
        .listStyle(.sidebar)
        .accessibilityLabel("Settings sections")
    }
}

private struct SettingsView: View {
    @ObservedObject var navigation: SettingsNavigation

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(navigation.section.title)
                .font(.title2.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
                .padding(.horizontal, 24)
                .padding(.top, 16)
                .padding(.bottom, 4)
            content
        }
    }

    @ViewBuilder private var content: some View {
        switch navigation.section {
        case .general: GeneralSettings()
        case .screen: ScreenSettings()
        case .calls: CallsSettings()
        case .handoff: HandoffSettings()
        }
    }
}

// MARK: - General

private struct GeneralSettings: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        Form {
            Section("Connection") {
                LabeledContent("Pairing", value: state.pairingText)
                LabeledContent("Bluetooth", value: state.bleText)
                Button("Pair new phone…") { state.startPairing() }
                if case .paired = state.pairing {
                    Text("Pairing again replaces the current phone.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }

            Section("Sync") {
                Toggle("Pause sync", isOn: $state.paused)
                    .help("Stops sending and applying clipboard changes until turned back on.")
            }

            Section {
                HotspotRow()
            } header: {
                Text("Hotspot")
            } footer: {
                Text("Asks the Fold to turn its hotspot on and joins it. It turns off on the Fold by itself after 10 idle minutes or 2 minutes without the Bluetooth link.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
    }
}

/// Instant hotspot toggle + its live status (same wiring as before; just relocated).
private struct HotspotRow: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        Toggle("Fold hotspot", isOn: Binding(
            get: { state.hotspotWanted },
            set: { state.setHotspot($0) }
        ))
        LabeledContent("Status", value: state.hotspotText)
    }
}

// MARK: - Screen

private struct ScreenSettings: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        Form {
            ScreenControls(screen: state.screen, connected: state.ble == .connected, openPhone: state.openPhone)
            UniversalControlSection(control: state.control)
        }
        .formStyle(.grouped)
    }
}

/// Screen-sharing controls. Observes ScreenSharing directly so its state updates the window live.
private struct ScreenControls: View {
    @ObservedObject var screen: ScreenSharing
    let connected: Bool
    let openPhone: () -> Void

    var body: some View {
        Section("Screen sharing") {
            LabeledContent("Status", value: screen.statusText)
            if screen.isRunning {
                Button("Stop screen sharing") { screen.stop() }
            } else {
                HStack {
                    Button("Use as display") { screen.start(.extend) }
                    Button("Use my phone", action: openPhone)
                }
                .disabled(!connected)
                if !connected {
                    Text("Connect the Fold to start screen sharing.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }

        Section {
            Picker("Playback", selection: $screen.smooth) {
                Text("Low latency").tag(false)
                Text("Smooth").tag(true)
            }
            .pickerStyle(.segmented)
        } footer: {
            Text("Smooth shows frames \(ScreenSharing.smoothBufferMs) ms later, at an even pace, to hide short Wi-Fi hiccups.")
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }
}

// MARK: - Calls

private struct CallsSettings: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        Form {
            Section("Mirroring") {
                Toggle("Mirror calls", isOn: $state.mirrorCalls)
                    .help("Show the Fold's calls on the Mac (Answer / Decline / Hang up).")
            }

            Section {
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
            } header: {
                Text("Call audio over Wi-Fi")
            }

            Section {
                Toggle("Bluetooth hands-free (legacy)", isOn: $state.useMacForCallAudio)
                if state.useMacForCallAudio {
                    HandsFreeRow()
                }
            } header: {
                Text("Bluetooth hands-free")
            } footer: {
                Text("Routes call audio over classic Bluetooth (HFP) instead of Wi-Fi. macOS often refuses this; the Wi-Fi path above is preferred.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
    }
}

/// Picks the Fold among the Mac's paired classic-Bluetooth devices (pair it in System Settings first).
private struct HandsFreeRow: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        let devices = state.pairedBluetoothDevices()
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
        LabeledContent("Hands-free", value: state.handsFreeText)
    }
}

// MARK: - Handoff & Notifications

private struct HandoffSettings: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        Form {
            Section("Notifications") {
                Toggle("Mirror notifications", isOn: $state.mirrorNotifications)
                LabeledContent("Mirrored today", value: state.notifsTodayText)
            }

            Section {
                Toggle("Show Fold apps in the Dock", isOn: $state.handoffInDock)
                Toggle("Offer Mac apps on the Fold", isOn: $state.handoffToFold)
            } header: {
                Text("Handoff")
            } footer: {
                Text("“Show Fold apps in the Dock”: while an app is open on the Fold, its icon appears in the Dock; click it to continue on the Mac. “Offer Mac apps on the Fold”: continue from Mac opens supported apps and browser pages (browser pages use Fold Sync's Accessibility permission).")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
    }
}

// MARK: - Opening the window

/// Plain AppKit window hosting SettingsView. The SwiftUI Settings scene can't be opened reliably from
/// a menu bar app: macOS 14+ ignores the showSettingsWindow: action outside a SettingsLink, and an
/// accessory app's settings window can open behind other apps.
@MainActor
final class SettingsWindowController {
    private var window: NSWindow?

    func show(state: AppState) {
        if window == nil {
            let navigation = SettingsNavigation()
            let split = NSSplitViewController()
            split.splitView.isVertical = true
            let sidebar = NSSplitViewItem(sidebarWithViewController: NSHostingController(
                rootView: SettingsSidebar(navigation: navigation)
            ))
            sidebar.minimumThickness = 220
            sidebar.maximumThickness = 280
            sidebar.canCollapse = false
            split.addSplitViewItem(sidebar)
            let detail = NSSplitViewItem(viewController: NSHostingController(
                rootView: SettingsView(navigation: navigation).environmentObject(state)
            ))
            detail.minimumThickness = 420
            split.addSplitViewItem(detail)

            let size = NSSize(width: 740, height: 560)
            let w = NSWindow(contentRect: NSRect(origin: .zero, size: size),
                             styleMask: [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView],
                             backing: .buffered, defer: false)
            w.title = "FoldSync Settings"
            w.isReleasedWhenClosed = false
            w.titleVisibility = .hidden
            w.titlebarAppearsTransparent = true
            w.contentViewController = split
            w.contentMinSize = NSSize(width: 650, height: 400)
            w.setContentSize(size)
            w.center()
            window = w
        }
        NSApp.activate(ignoringOtherApps: true)
        window?.makeKeyAndOrderFront(nil)
    }
}
