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

        // The in-app Settings window (⌘, and the menu's "Settings…"). Shares the same AppState
        // instance as the menu, so controls in either place drive identical state.
        Settings {
            SettingsView()
                .environmentObject(state)
        }
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        // LSUIElement covers the .app; this also hides the Dock icon for `swift run`.
        NSApplication.shared.setActivationPolicy(.accessory)
    }

    /// A Dock click while running. The Dock icon only exists while a screen window is open or the Fold
    /// has an app open (Handoff, v6).
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        Task { @MainActor in AppState.current?.dockClicked() }
        return false
    }

    /// Cmd-Q in a Fold screen window closes that window, like quitting the app it shows; FoldSync keeps
    /// running in the menu bar. Quit from FoldSync's menu (or Cmd-Q elsewhere) still quits.
    @MainActor
    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        guard let event = NSApp.currentEvent, event.type == .keyDown,
              event.modifierFlags.contains(.command), event.charactersIgnoringModifiers?.lowercased() == "q",
              let state = AppState.current, state.screen.windowIsKey else { return .terminateNow }
        state.screen.stop()
        return .terminateCancel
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
        if #available(macOS 14.4, *), args.count == 4, args[1] == TouchBarSimulator.argument,
           let display = UInt32(args[3]) {
            TouchBarSimulatorHelper.run(xcode: URL(fileURLWithPath: args[2]), display: display)
        }
        FoldSyncApp.main()
    }
}
