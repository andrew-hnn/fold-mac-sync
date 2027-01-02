import AppKit
import FoldSyncCore
import SwiftUI

private enum SettingsSection: CaseIterable {
    case general, screen, calls, handoff, watch

    var title: String {
        switch self {
        case .general: "General"
        case .screen: "Screen"
        case .calls: "Calls"
        case .handoff: "Handoff & Notifications"
        case .watch: "Watch Unlock"
        }
    }

    var icon: String {
        switch self {
        case .general: "gearshape.fill"
        case .screen: "display"
        case .calls: "phone.fill"
        case .handoff: "bell.fill"
        case .watch: "lock.open.fill"
        }
    }

    var color: Color {
        switch self {
        case .general: .gray
        case .screen: .blue
        case .calls: .green
        case .handoff: .red
        case .watch: .indigo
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
                Label {
                    Text(section.title)
                } icon: {
                    Image(systemName: section.icon)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.white)
                        .frame(width: 20, height: 20)
                        .background(section.color.gradient, in: RoundedRectangle(cornerRadius: 5, style: .continuous))
                }
                .tag(section)
            }
        }
        .listStyle(.sidebar)
        .accessibilityLabel("Settings sections")
    }
}

private struct SettingsView: View {
    @ObservedObject var navigation: SettingsNavigation
    @EnvironmentObject private var state: AppState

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
        case .watch: WatchUnlockSettings(unlocker: state.watchUnlock)
        }
    }
}

// MARK: - General

private struct GeneralSettings: View {
    @EnvironmentObject private var state: AppState

    private var deviceName: String {
        if case .paired(let name) = state.pairing { return name }
        return state.pairingText
    }

    private var deviceStatus: String {
        state.ble == .connected ? "Connected" : "Bluetooth: \(state.bleText)"
    }

    var body: some View {
        Form {
            Section {
                DeviceRow(name: deviceName, status: deviceStatus, connected: state.ble == .connected) {
                    state.startPairing()
                }
            } footer: {
                if case .paired = state.pairing {
                    Text("Pairing a new phone replaces the current one.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }

            Section("Sync") {
                Toggle("Pause sync", isOn: $state.paused)
                    .help("Stops sending and applying clipboard changes until turned back on.")
            }

            if state.hasBattery {
                Section {
                    Toggle("Show this Mac's battery on the Fold", isOn: $state.batteryOnFold)
                    if state.batteryOnFold {
                        // With the call switch on, its picker on the Calls tab chooses for both.
                        if !state.useMacForCallAudio { HandsFreePhonePicker() }
                        LabeledContent("Hands-free", value: state.handsFreeText)
                        if let note = state.batteryNote {
                            Text(note)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                } footer: {
                    Text("Pair the phone in System Settings > Bluetooth first.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }

            Section {
                HotspotRow()
            } header: {
                Text("Hotspot")
            } footer: {
                Text("Also in Control Centre: choose Edit Controls and add Fold Hotspot. The Fold can’t use AirDrop while its hotspot is on. It turns off on the Fold by itself after 10 idle minutes or 2 minutes without the Bluetooth link.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
    }
}

/// The paired phone and its link, with the way to replace it.
struct DeviceRow: View {
    let name: String
    let status: String
    let connected: Bool
    let pair: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "iphone")
                .font(.system(size: 24))
                .foregroundStyle(.secondary)
                .frame(width: 36, height: 36)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(.headline)
                HStack(spacing: 5) {
                    Circle().fill(connected ? Color.green : Color.secondary).frame(width: 7, height: 7)
                        .accessibilityHidden(true)
                    Text(status).font(.callout).foregroundStyle(.secondary)
                }
            }
            Spacer()
            Button("Pair New Phone…", action: pair)
        }
        .padding(.vertical, 4)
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
        if state.hotspotPhase == .onPhone {
            Button("Join This Hotspot") { state.setHotspot(true) }
        }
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

private struct HandsFreeRow: View {
    @EnvironmentObject private var state: AppState

    var body: some View {
        HandsFreePhonePicker()
        LabeledContent("Hands-free", value: state.handsFreeText)
    }
}

/// Picks the Fold among the Mac's paired classic-Bluetooth devices (pair it in System Settings first).
private struct HandsFreePhonePicker: View {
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
                Text("“Show Fold apps in the Dock”: while an app is open on the Fold, its icon appears in the Dock; click it to continue on the Mac. “Offer Mac apps on the Fold”: continue from Mac opens supported apps and browser pages (browser pages use Bridge's Accessibility permission).")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Section {
                Toggle("Show this Mac in the Fold's Files app", isOn: $state.filesOnFold)
            } footer: {
                Text("The Fold can then open what is in your home folder, also while this Mac is locked. It can't change anything, and hidden files and the Library folder stay out. macOS asks once for Desktop, Documents and Downloads.")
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
    static let identifier = NSUserInterfaceItemIdentifier("settings")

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
            w.identifier = Self.identifier
            w.title = "Bridge Settings"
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
