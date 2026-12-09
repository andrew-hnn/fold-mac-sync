import Foundation
import UserNotifications

/// Local notifications. UNUserNotificationCenter needs a real .app bundle (it throws/crashes
/// for a bare executable), so everything is skipped when not running from FoldSync.app.
final class Notifier: NSObject, UNUserNotificationCenterDelegate {
    private var available: Bool {
        Bundle.main.bundleIdentifier != nil && Bundle.main.bundleURL.pathExtension == "app"
    }

    func setUp() {
        guard available else {
            appLog.info("Not running from a .app bundle: notifications disabled")
            return
        }
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        center.requestAuthorization(options: [.alert, .sound]) { granted, error in
            if let error {
                appLog.error("Notification authorization error: \(String(describing: error), privacy: .public)")
            } else if !granted {
                appLog.info("Notifications not allowed")
            }
        }
    }

    func post(title: String, body: String) {
        guard available else { return }
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        let request = UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request) { error in
            if let error {
                appLog.error("Notification failed: \(String(describing: error), privacy: .public)")
            }
        }
    }

    // Show banners even while the menu bar window is open (app is frontmost).
    func userNotificationCenter(_ center: UNUserNotificationCenter,
                                willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner])
    }
}
