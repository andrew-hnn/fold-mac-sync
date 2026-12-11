import AppKit

/// Fold Mirroring.app, the "Use my phone" app in the Dock (like iPhone Mirroring). It is a small separate
/// bundle (Sources/FoldMirroring) with its own icon, so it can be kept in the Dock and found in Launchpad and
/// Spotlight. It has no window of its own: it asks FoldSync (foldsync://phone/open) to show the Fold's screen,
/// and FoldSync tells it over a distributed notification when the window is up or gone.
///
/// Notification `io.github.andrewhnn.foldsync.phone`, object `shown` or `closed`, userInfo `reason`
/// (an error, only with `closed`). Carries no data from the phone.
enum PhoneApp {
    static let bundleId = "io.github.andrewhnn.foldsync.mac.mirroring"
    static let notification = Notification.Name("io.github.andrewhnn.foldsync.phone")

    enum Event: String { case shown, closed }

    static func post(_ event: Event, reason: String? = nil) {
        DistributedNotificationCenter.default().postNotificationName(
            notification, object: event.rawValue,
            userInfo: reason.map { ["reason": $0] }, deliverImmediately: true)
    }

    /// Fold Mirroring.app next to FoldSync.app (both in /Applications, or both in build/), else wherever
    /// Launch Services knows it from.
    static var url: URL? {
        let sibling = Bundle.main.bundleURL.deletingLastPathComponent()
            .appendingPathComponent("Fold Mirroring.app")
        if FileManager.default.fileExists(atPath: sibling.path) { return sibling }
        return NSWorkspace.shared.urlForApplication(withBundleIdentifier: bundleId)
    }

    /// Opens Fold Mirroring.app, which asks FoldSync for the window. False if it isn't installed.
    @MainActor
    static func open() -> Bool {
        guard let url else { return false }
        NSWorkspace.shared.openApplication(at: url, configuration: NSWorkspace.OpenConfiguration()) { _, error in
            if let error { appLog.error("could not open Fold Mirroring: \(error.localizedDescription, privacy: .public)") }
        }
        return true
    }
}
