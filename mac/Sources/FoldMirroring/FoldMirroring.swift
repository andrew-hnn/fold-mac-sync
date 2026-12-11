import AppKit

// Fold Mirroring: "Use my phone" as its own app in the Dock, like iPhone Mirroring.
//
// A small regular app with its own icon. It has no window once connected: it asks FoldSync, which owns the
// Bluetooth link and the screen sharing session, to show the Fold's screen (foldsync://phone/open), and
// forwards Dock clicks and Cmd-Tab there. FoldSync posts `io.github.andrewhnn.foldsync.phone` with
// `shown` when the window is up and `closed` (+ userInfo "reason" on errors) when it is gone, and then
// this app quits. Quitting this app ends the session.

private let foldSyncBundleId = "io.github.andrewhnn.foldsync.mac"
private let phoneNotification = Notification.Name("io.github.andrewhnn.foldsync.phone")
private let screenNotification = Notification.Name("io.github.andrewhnn.foldsync.screen")
/// FoldSync gives up on the Fold after 15 s of listening plus up to 10 s waiting for Bluetooth.
private let connectTimeout: TimeInterval = 35

@MainActor
final class MirroringApp: NSObject, NSApplicationDelegate, NSWindowDelegate {
    private var connectingWindow: NSWindow?
    private var shown = false
    private var ended = false
    private var lastOpen = Date.distantPast

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.regular)
        NSApp.mainMenu = Self.makeMenu()
        DistributedNotificationCenter.default().addObserver(
            self, selector: #selector(phoneEvent(_:)), name: phoneNotification, object: nil,
            suspensionBehavior: .deliverImmediately)
        showConnecting()
        openInFoldSync()
        DispatchQueue.main.asyncAfter(deadline: .now() + connectTimeout) { [weak self] in
            guard let self, !self.shown, !self.ended else { return }
            self.end(error: "FoldSync didn't answer. Check that it is running and the Fold is nearby.")
        }
    }

    /// Dock click or Cmd-Tab: the window lives in FoldSync, so bring it forward there.
    func applicationDidBecomeActive(_ notification: Notification) {
        if shown { openInFoldSync() }
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if shown { openInFoldSync() }
        return false
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { false }

    /// Quit from the Dock or Cmd-Q: close the Fold's window too.
    func applicationWillTerminate(_ notification: Notification) {
        guard !ended else { return }
        DistributedNotificationCenter.default().postNotificationName(
            screenNotification, object: "phone-stop", userInfo: nil, deliverImmediately: true)
    }

    /// The connecting window was closed: give up.
    func windowWillClose(_ notification: Notification) {
        guard !shown, !ended else { return }
        NSApp.terminate(nil)
    }

    @objc private func phoneEvent(_ note: Notification) {
        switch note.object as? String {
        case "shown":
            shown = true
            connectingWindow?.delegate = nil
            connectingWindow?.close()
            connectingWindow = nil
        case "closed":
            end(error: note.userInfo?["reason"] as? String)
        default:
            break
        }
    }

    private func openInFoldSync() {
        // Dock click and becoming active arrive together; send one request.
        guard Date().timeIntervalSince(lastOpen) > 0.5 else { return }
        lastOpen = Date()
        guard let app = Self.foldSyncURL, let url = URL(string: "foldsync://phone/open") else {
            end(error: "FoldSync isn't installed. Put FoldSync.app next to Fold Mirroring.app, in Applications.")
            return
        }
        let config = NSWorkspace.OpenConfiguration()
        config.activates = false
        NSWorkspace.shared.open([url], withApplicationAt: app, configuration: config) { _, error in
            guard let error else { return }
            Task { @MainActor [weak self] in self?.end(error: "Couldn't open FoldSync: \(error.localizedDescription)") }
        }
    }

    private func end(error: String?) {
        guard !ended else { return }
        ended = true
        if let error {
            connectingWindow?.delegate = nil
            NSApp.activate(ignoringOtherApps: true)
            let alert = NSAlert()
            alert.messageText = "Can't show your Fold"
            alert.informativeText = error
            alert.runModal()
        }
        NSApp.terminate(nil)
    }

    private func showConnecting() {
        let w = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 300, height: 110),
                         styleMask: [.titled, .closable], backing: .buffered, defer: false)
        w.title = "Fold Mirroring"
        w.isReleasedWhenClosed = false
        w.delegate = self
        let spinner = NSProgressIndicator()
        spinner.style = .spinning
        spinner.controlSize = .regular
        spinner.startAnimation(nil)
        let label = NSTextField(labelWithString: "Connecting to your Fold…")
        let stack = NSStackView(views: [spinner, label])
        stack.orientation = .vertical
        stack.spacing = 10
        stack.translatesAutoresizingMaskIntoConstraints = false
        let content = NSView()
        content.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.centerXAnchor.constraint(equalTo: content.centerXAnchor),
            stack.centerYAnchor.constraint(equalTo: content.centerYAnchor),
        ])
        w.contentView = content
        w.center()
        connectingWindow = w
        NSApp.activate(ignoringOtherApps: true)
        w.makeKeyAndOrderFront(nil)
    }

    /// FoldSync.app next to this app (both in /Applications, or both in build/), else from Launch Services.
    private static var foldSyncURL: URL? {
        let sibling = Bundle.main.bundleURL.deletingLastPathComponent().appendingPathComponent("FoldSync.app")
        if FileManager.default.fileExists(atPath: sibling.path) { return sibling }
        return NSWorkspace.shared.urlForApplication(withBundleIdentifier: foldSyncBundleId)
    }

    private static func makeMenu() -> NSMenu {
        let main = NSMenu()
        let appItem = NSMenuItem()
        main.addItem(appItem)
        let appMenu = NSMenu()
        appMenu.addItem(withTitle: "Hide Fold Mirroring", action: #selector(NSApplication.hide(_:)), keyEquivalent: "h")
        appMenu.addItem(.separator())
        appMenu.addItem(withTitle: "Quit Fold Mirroring", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        appItem.submenu = appMenu
        return main
    }
}

@main
enum Main {
    @MainActor
    static func main() {
        let app = NSApplication.shared
        let delegate = MirroringApp()
        app.delegate = delegate
        app.run()
    }
}
