import AppKit
import os

private let dockLog = Logger(subsystem: "io.github.andrewhnn.foldsync.mac", category: "dock")

/// FoldSync is a menu bar app (`.accessory`: no Dock icon, not in Cmd-Tab). It becomes a regular app
/// (`.regular`: Dock icon, Cmd-Tab, Window menu, minimize to Dock) while something needs it:
/// - a screen sharing window (mirror, or a Fold app opened from a notification), which wins the icon;
/// - the Handoff-style icon for the app open on the Fold (DockHandoff).
/// Both share this one switch so neither hides the other's Dock icon.
@MainActor
enum DockPresence {
    enum Reason: Hashable { case handoff, screenWindow }

    private static var icons: [Reason: NSImage?] = [:]

    static var isRegular: Bool { !icons.isEmpty }
    static func has(_ reason: Reason) -> Bool { icons[reason] != nil }

    /// Show the Dock icon for `reason`, with `icon` (nil = FoldSync's own icon).
    static func show(_ reason: Reason, icon: NSImage?) {
        let wasRegular = isRegular
        icons[reason] = .some(icon)
        applyIcon()
        guard !wasRegular else { return }
        NSApp.setActivationPolicy(.regular)
        // The Dock tile is created by the policy change and starts with the bundle icon: set ours again on it,
        // now and once the Dock has picked the app up, so it doesn't sit on FoldSync's icon for a moment.
        applyIcon()
        DispatchQueue.main.async { applyIcon() }
        dockLog.info("Dock icon shown (\(String(describing: reason), privacy: .public))")
    }

    static func hide(_ reason: Reason) {
        guard icons.removeValue(forKey: reason) != nil else { return }
        applyIcon()
        guard !isRegular else { return }
        NSApp.setActivationPolicy(.accessory)
        dockLog.info("Dock icon hidden (\(String(describing: reason), privacy: .public))")
    }

    private static func applyIcon() {
        let icon: NSImage?? = icons[.screenWindow] ?? icons[.handoff]
        NSApp.applicationIconImage = icon ?? nil
    }

    /// Switching from `.accessory` to `.regular` leaves the menu bar showing the previous app's menus
    /// until FoldSync is activated again; bouncing through the Dock makes macOS redraw it.
    static func activate() {
        if let dock = NSRunningApplication.runningApplications(withBundleIdentifier: "com.apple.dock").first,
           NSApp.isActive == false {
            dock.activate()
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) {
                NSApp.activate(ignoringOtherApps: true)
            }
        } else {
            NSApp.activate(ignoringOtherApps: true)
        }
    }
}
