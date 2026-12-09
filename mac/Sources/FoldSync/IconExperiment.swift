import AppKit
import Foundation
import UserNotifications

/// EXPERIMENT: show the Android app's icon in place of FoldSync's on mirrored notifications, via
/// private API. Picked with `defaults write io.github.andrewhnn.foldsync.mac iconMode <mode>`:
///   "un"  (default) private UNNotificationIcon set on UNMutableNotificationContent
///   "ns"  deprecated NSUserNotification with the private `_identityImage`
///   "off" public API only (the right-hand attachment thumbnail)
/// Every private call is checked at runtime first and skipped if missing, so it never crashes.
/// The attachment thumbnail stays on in every mode as the fallback.
enum IconMode: String {
    case un, ns, off

    static var current: IconMode {
        IconMode(rawValue: UserDefaults.standard.string(forKey: "iconMode") ?? "") ?? .un
    }
}

enum PrivateIcon {
    /// Sets a private UNNotificationIcon loaded from [path] on [content]. Returns true if it was set.
    static func applyUN(to content: UNMutableNotificationContent, path: String) -> Bool {
        guard let cls: AnyClass = NSClassFromString("UNNotificationIcon") else {
            appLog.info("iconMode un: UNNotificationIcon class missing")
            return false
        }
        let make = NSSelectorFromString("iconAtPath:")
        guard let method = class_getClassMethod(cls, make) else {
            appLog.info("iconMode un: +iconAtPath: missing")
            return false
        }
        let setter = NSSelectorFromString("setIcon:")
        guard content.responds(to: setter) else {
            appLog.info("iconMode un: -setIcon: missing")
            return false
        }
        typealias MakeIcon = @convention(c) (AnyClass, Selector, NSString) -> Unmanaged<AnyObject>?
        let makeIcon = unsafeBitCast(method_getImplementation(method), to: MakeIcon.self)
        guard let icon = makeIcon(cls, make, path as NSString)?.takeUnretainedValue() else {
            appLog.info("iconMode un: +iconAtPath: returned nil")
            return false
        }
        content.perform(setter, with: icon)
        appLog.info("iconMode un: icon set")
        return true
    }

    /// Posts [key] through NSUserNotificationCenter with the private identity image. Returns false
    /// (and posts nothing) if the private setter is missing, so the caller can fall back.
    @available(macOS, deprecated: 11.0)
    static func postNS(key: String, title: String, subtitle: String?, body: String, png: Data) -> Bool {
        let n = NSUserNotification()
        guard n.responds(to: NSSelectorFromString("set_identityImage:")), let image = NSImage(data: png) else {
            appLog.info("iconMode ns: _identityImage setter missing or icon unreadable")
            return false
        }
        n.identifier = key
        n.title = title
        n.subtitle = subtitle
        n.informativeText = body
        n.setValue(image, forKey: "_identityImage")
        if n.responds(to: NSSelectorFromString("set_identityImageHasBorder:")) {
            n.setValue(false, forKey: "_identityImageHasBorder")
        }
        let center = NSUserNotificationCenter.default
        center.removeDeliveredNotifications(matching: key) // replace, like the UN identifier does
        center.deliver(n)
        appLog.info("iconMode ns: delivered with identity image")
        return true
    }

    @available(macOS, deprecated: 11.0)
    static func removeNS(key: String) {
        NSUserNotificationCenter.default.removeDeliveredNotifications(matching: key)
    }
}

@available(macOS, deprecated: 11.0)
private extension NSUserNotificationCenter {
    func removeDeliveredNotifications(matching key: String) {
        for n in deliveredNotifications where n.identifier == key {
            removeDeliveredNotification(n)
        }
    }
}

/// Shows "ns"-mode banners even while FoldSync is frontmost.
@available(macOS, deprecated: 11.0)
final class NSBannerDelegate: NSObject, NSUserNotificationCenterDelegate {
    static let shared = NSBannerDelegate()

    func userNotificationCenter(_ center: NSUserNotificationCenter,
                                shouldPresent notification: NSUserNotification) -> Bool { true }
}
