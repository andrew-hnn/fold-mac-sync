import AppKit
import SwiftUI

struct FoldSyncApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @StateObject private var state = AppState()

    var body: some Scene {
        MenuBarExtra {
            MenuView()
                .environmentObject(state)
        } label: {
            MenuBarLabel(icon: state.menuIcon, live: state.live)
        }
        .menuBarExtraStyle(.window)
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        // LSUIElement covers the .app; this also hides the Dock icon for `swift run`.
        NSApplication.shared.setActivationPolicy(.accessory)
    }

    /// A Dock click while running. The Dock icon only exists while the Fold has an app open (Handoff, v6).
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        Task { @MainActor in AppState.current?.handoffDockClicked() }
        return false
    }

    /// foldsync://hotspot/toggle (also /on, /off): lets Shortcuts, and through a Shortcut Control Centre,
    /// switch the Fold's hotspot.
    func application(_ application: NSApplication, open urls: [URL]) {
        Task { @MainActor in
            for url in urls {
                if let state = AppState.current {
                    state.handleURL(url)
                } else {
                    AppState.pendingURLs.append(url)
                }
            }
        }
    }
}

/// Entry point: the same binary also runs extend mode's virtual display as a child process
/// (see VirtualDisplayHost), which must not start the menu bar app.
@main
enum Entry {
    static func main() {
        let args = CommandLine.arguments
        if let i = args.firstIndex(of: VirtualDisplayHost.argument) {
            VirtualDisplayHelper.run(Array(args[(i + 1)...]))
        }
        FoldSyncApp.main()
    }
}
