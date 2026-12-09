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
            Image(systemName: state.menuIcon)
        }
        .menuBarExtraStyle(.window)
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        // LSUIElement covers the .app; this also hides the Dock icon for `swift run`.
        NSApplication.shared.setActivationPolicy(.accessory)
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
