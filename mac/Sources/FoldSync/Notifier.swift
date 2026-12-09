import FoldSyncCore
import Foundation
import UniformTypeIdentifiers
import UserNotifications

/// Mirrors the Fold's notifications into Notification Center (protocol v2).
///
/// UNUserNotificationCenter needs a real .app bundle (it throws/crashes for a bare executable),
/// so everything is skipped when not running from FoldSync.app.
///
/// Permission is requested the first time a `notif` arrives, never at launch, so the macOS
/// prompt only appears once the feature is actually used. Call from the main thread.
final class Notifier: NSObject, UNUserNotificationCenterDelegate {
    static let categoryId = "foldsync.notif"

    /// The user dismissed (closed / cleared) a mirrored notification on the Mac. Called on main.
    var onUserDismiss: ((String) -> Void)?

    let available: Bool = Bundle.main.bundleIdentifier != nil && Bundle.main.bundleURL.pathExtension == "app"

    private enum Auth { case notRequested, requesting, done }
    private var auth = Auth.notRequested
    /// Notifications that arrived while the permission prompt was up.
    private var pending: [NotifPayload] = []

    /// Icons by pkg (PNG data); backed by ~/Library/Caches/<bundle id>/icons/<pkg>.png.
    private var iconCache: [String: Data] = [:]
    private lazy var iconDir: URL? = {
        guard let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first else { return nil }
        let dir = caches.appendingPathComponent("io.github.andrewhnn.foldsync.mac/icons", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()
    private lazy var attachDir: URL = {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("foldsync-attachments", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()

    /// Sets the delegate and category at launch (no prompt) so dismissals of notifications
    /// still on screen from an earlier run reach us too.
    func setUp() {
        guard available else {
            appLog.info("Not running from a .app bundle: notifications disabled")
            return
        }
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        let category = UNNotificationCategory(identifier: Self.categoryId, actions: [], intentIdentifiers: [],
                                              options: [.customDismissAction])
        center.setNotificationCategories([category])
        let mode = IconMode.current
        appLog.info("iconMode: \(mode.rawValue, privacy: .public)")
        if mode == .ns { NSUserNotificationCenter.default.delegate = NSBannerDelegate.shared }
    }

    // MARK: Incoming from the Fold

    /// Posts or replaces (same key) the Mac notification for a Fold notification.
    func show(_ payload: NotifPayload) {
        if let icon = payload.icon { storeIcon(icon, pkg: payload.pkg) }
        guard available else { return }
        switch auth {
        case .done:
            post(payload)
        case .requesting:
            pending.append(payload)
        case .notRequested:
            auth = .requesting
            pending.append(payload)
            // Prompts only if the user hasn't decided yet; otherwise returns the current setting.
            UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { granted, error in
                DispatchQueue.main.async {
                    if let error {
                        appLog.error("Notification authorization error: \(String(describing: error), privacy: .public)")
                    } else if !granted {
                        appLog.info("Notifications not allowed; mirrored notifications won't show")
                    }
                    self.auth = .done
                    let queued = self.pending
                    self.pending = []
                    queued.forEach(self.post)
                }
            }
        }
    }

    /// The notification was removed on the Fold.
    func remove(key: String) {
        pending.removeAll { $0.key == key }
        guard available else { return }
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [key])
        if IconMode.current == .ns { PrivateIcon.removeNS(key: key) }
    }

    private func post(_ p: NotifPayload) {
        let mode = IconMode.current
        if mode == .ns, let png = icon(pkg: p.pkg),
           PrivateIcon.postNS(key: p.key, title: p.displayTitle, subtitle: p.sub, body: p.text, png: png) {
            return
        }
        let content = UNMutableNotificationContent()
        content.title = p.displayTitle
        if let sub = p.sub { content.subtitle = sub }
        content.body = p.text
        content.threadIdentifier = p.pkg
        content.categoryIdentifier = Self.categoryId
        // No sound: the phone already made one.
        if let attachment = iconAttachment(pkg: p.pkg) { content.attachments = [attachment] }
        if mode == .un, let path = iconPath(pkg: p.pkg) {
            _ = PrivateIcon.applyUN(to: content, path: path)
        }

        // Same identifier replaces the delivered notification (updates on the Fold).
        let request = UNNotificationRequest(identifier: p.key, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request) { error in
            if let error {
                appLog.error("Notification failed: \(String(describing: error), privacy: .public)")
            }
        }
    }

    // MARK: Icons

    private func storeIcon(_ png: Data, pkg: String) {
        guard let name = NotifPayload.iconFileName(pkg: pkg) else { return }
        guard iconCache[pkg] != png else { return }
        iconCache[pkg] = png
        if let dir = iconDir {
            do {
                try png.write(to: dir.appendingPathComponent(name), options: .atomic)
            } catch {
                appLog.error("Icon cache write failed: \(String(describing: error), privacy: .public)")
            }
        }
    }

    private func icon(pkg: String) -> Data? {
        if let d = iconCache[pkg] { return d }
        guard let name = NotifPayload.iconFileName(pkg: pkg), let dir = iconDir,
              let d = try? Data(contentsOf: dir.appendingPathComponent(name)) else { return nil }
        iconCache[pkg] = d
        return d
    }

    /// Path of the cached icon file for [pkg], written from memory if missing; nil if there is no icon.
    private func iconPath(pkg: String) -> String? {
        guard let png = icon(pkg: pkg), let name = NotifPayload.iconFileName(pkg: pkg), let dir = iconDir else { return nil }
        let url = dir.appendingPathComponent(name)
        if !FileManager.default.fileExists(atPath: url.path) {
            guard (try? png.write(to: url, options: .atomic)) != nil else { return nil }
        }
        return url.path
    }

    /// The system moves attachment files into its own store, so each notification gets a fresh copy.
    private func iconAttachment(pkg: String) -> UNNotificationAttachment? {
        guard let png = icon(pkg: pkg) else { return nil }
        let url = attachDir.appendingPathComponent(UUID().uuidString + ".png")
        do {
            try png.write(to: url)
            return try UNNotificationAttachment(identifier: "icon", url: url,
                                                options: [UNNotificationAttachmentOptionsTypeHintKey: UTType.png.identifier])
        } catch {
            try? FileManager.default.removeItem(at: url)
            appLog.error("Icon attachment failed: \(String(describing: error), privacy: .public)")
            return nil
        }
    }

    // MARK: UNUserNotificationCenterDelegate

    // Show banners even while the menu bar window is open (app is frontmost).
    func userNotificationCenter(_ center: UNUserNotificationCenter,
                                willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .list])
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter,
                                didReceive response: UNNotificationResponse,
                                withCompletionHandler completionHandler: @escaping () -> Void) {
        let key = response.notification.request.identifier
        if response.actionIdentifier == UNNotificationDismissActionIdentifier {
            DispatchQueue.main.async { self.onUserDismiss?(key) }
        }
        // Clicking the body (UNNotificationDefaultActionIdentifier): nothing for now.
        completionHandler()
    }
}
