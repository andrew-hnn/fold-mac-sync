import FoldSyncCore
import SwiftUI

/// Displays live Universal Control settings and status in the Screen tab.
struct UniversalControlSection: View {
    @ObservedObject var control: UniversalControl

    var body: some View {
        Section("Universal Control") {
            Toggle("Enable Universal Control", isOn: $control.enabled)
                .help("Push the pointer past the screen edge to use this Mac's keyboard and mouse on the Fold.")
            if control.enabled {
                Picker("Fold position", selection: $control.placement) {
                    Text("Auto").tag(ControlSide?.none)
                    Text("Left").tag(ControlSide?.some(.left))
                    Text("Right").tag(ControlSide?.some(.right))
                    Text("Above").tag(ControlSide?.some(.above))
                    Text("Below").tag(ControlSide?.some(.below))
                }
                .pickerStyle(.segmented)
                Toggle("Use Bluetooth only", isOn: $control.bluetoothOnly)
                    .help("Off: Wi-Fi when it's good, Bluetooth when it's slow or missing. On: always Bluetooth (a little less smooth, but doesn't depend on the Wi-Fi). Applies from the next connection.")
                Text(control.statusText)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                if control.status == .needsPermission {
                    Button("Open Accessibility Settings…") { control.openAccessibilitySettings() }
                }
                if control.rawMouseDenied {
                    Text("Allow FoldSync in Input Monitoring so the mouse feels the same on the Fold (without it, macOS's pointer speed-up applies twice).")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                    Button("Open Input Monitoring Settings…") { control.openInputMonitoringSettings() }
                }
                if control.status == .connecting || control.status == .connected || control.status == .onFold {
                    Button("Disconnect") { control.disconnect() }
                }
            }
        }
    }
}
