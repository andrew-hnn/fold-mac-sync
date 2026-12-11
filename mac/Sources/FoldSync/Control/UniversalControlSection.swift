import FoldSyncCore
import SwiftUI

/// Menu controls for Universal Control. Observes UniversalControl directly so its state updates the menu.
struct UniversalControlSection: View {
    @ObservedObject var control: UniversalControl

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Toggle("Universal Control", isOn: $control.enabled)
                .help("Push the pointer past the screen edge to use this Mac's keyboard and mouse on the Fold.")
            if control.enabled {
                Picker("Fold is", selection: $control.side) {
                    Text("Left").tag(ControlSide.left)
                    Text("Right").tag(ControlSide.right)
                    Text("Above").tag(ControlSide.above)
                    Text("Below").tag(ControlSide.below)
                }
                .pickerStyle(.segmented)
                Text(control.statusText)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .lineLimit(2)
                if control.status == .needsPermission {
                    Button("Open Accessibility Settings…") { control.openAccessibilitySettings() }
                }
            }
        }
    }
}
