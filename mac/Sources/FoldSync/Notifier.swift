import FoldSyncCore
import Foundation
import Intents
import Security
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
    static let replyCategoryId = "foldsync.notif.reply"
    static let replyActionId = "foldsync.notif.reply.send"
    static let callRingingCategoryId = "foldsync.call"
    static let callActiveCategoryId = "foldsync.call.active"
    static let answerActionId = "foldsync.call.answer"
    static let declineActionId = "foldsync.call.decline"
    static let hangupActionId = "foldsync.call.hangup"
    static let moveAudioToMacActionId = "foldsync.call.audio.mac"

    /// The user dismissed (closed / cleared) a mirrored notification on the Mac. Called on main.
    var onUserDismiss: ((String) -> Void)?
    /// The user typed a quick reply (key, text) on a mirrored notification. Called on main.
    var onUserReply: ((String, String) -> Void)?
    /// Body clicked: (key, pkg, app name).
    var onOpenApp: ((String, String?, String?) -> Void)?
    /// The user pressed Answer / Decline / Hang up on a call notification (call id, action). Called on main.
    var onCallAction: ((String, CallActionKind) -> Void)?
    /// The user pressed "Move audio to Mac" on an active-call banner (call id). Called on main.
    var onMoveAudioToMac: ((String) -> Void)?

    let available: Bool = Bundle.main.bundleIdentifier != nil && Bundle.main.bundleURL.pathExtension == "app"

    private enum Auth { case notRequested, requesting, done }
    private var auth = Auth.notRequested
    private enum Pending {
        case notif(NotifPayload)
        case call(CallInfo)
    }
    /// Notifications and calls that arrived while the permission prompt was up.
    private var pending: [Pending] = []
    /// Latest state per call, posted after a short delay. Re-adding a request with the same identifier
    /// while usernoted is still processing the previous one cancels both (seen with two `ringing`
    /// messages 120 ms apart: no banner at all), so updates within the window collapse into one.
    private var callUpdates: [String: CallInfo] = [:]
    private static let callCoalesceDelay: TimeInterval = 0.4
    /// Calls that ended, so a queued update (e.g. waiting on the permission prompt) can't re-post them.
    private var endedCalls: Set<String> = []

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
        let replyAction = UNTextInputNotificationAction(identifier: Self.replyActionId, title: "Reply", options: [],
                                                        textInputButtonTitle: "Send",
                                                        textInputPlaceholder: "Message")
        let replyCategory = UNNotificationCategory(identifier: Self.replyCategoryId, actions: [replyAction],
                                                   intentIdentifiers: [], options: [.customDismissAction])
        // Calls: no customDismissAction, so closing a call banner doesn't send notif_dismiss to the Fold.
        let answer = UNNotificationAction(identifier: Self.answerActionId, title: "Answer", options: [])
        let decline = UNNotificationAction(identifier: Self.declineActionId, title: "Decline", options: [.destructive])
        let hangup = UNNotificationAction(identifier: Self.hangupActionId, title: "Hang up", options: [.destructive])
        let ringing = UNNotificationCategory(identifier: Self.callRingingCategoryId, actions: [answer, decline],
                                             intentIdentifiers: [], options: [])
        let moveAudio = UNNotificationAction(identifier: Self.moveAudioToMacActionId, title: "Move audio to Mac",
                                             options: [])
        let active = UNNotificationCategory(identifier: Self.callActiveCategoryId, actions: [moveAudio, hangup],
                                            intentIdentifiers: [], options: [])
        center.setNotificationCategories([category, replyCategory, ringing, active])
        // No call is known at launch, so any call banner on screen is from an earlier run.
        removeStaleCallNotifications()
    }

    // MARK: Incoming from the Fold

    /// Posts or replaces (same key) the Mac notification for a Fold notification.
    func show(_ payload: NotifPayload) {
        if let icon = payload.icon { storeIcon(icon, pkg: payload.pkg) }
        enqueue(.notif(payload))
    }

    /// Posts, replaces or removes (ended) the notification for a Fold call.
    func showCall(_ call: CallInfo) {
        guard available else { return }
        if call.state == .ended {
            pending.removeAll { if case .call(let c) = $0 { return c.id == call.id }; return false }
            callUpdates[call.id] = nil
            endedCalls.insert(call.id)
            removeCallNotification(call.id)
            // usernoted handles add/remove asynchronously: a post still in flight can land after the
            // removal and leave the banner up, so remove again once it has settled.
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in
                self?.removeCallNotification(call.id)
            }
            return
        }
        endedCalls.remove(call.id)
        let first = callUpdates[call.id] == nil
        callUpdates[call.id] = call
        guard first else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + Self.callCoalesceDelay) { [weak self] in
            guard let self, let latest = self.callUpdates.removeValue(forKey: call.id) else { return }
            self.enqueue(.call(latest))
        }
    }

    private func removeCallNotification(_ callId: String) {
        let nid = CallInfo.notificationId(callId)
        let center = UNUserNotificationCenter.current()
        center.removeDeliveredNotifications(withIdentifiers: [nid])
        center.removePendingNotificationRequests(withIdentifiers: [nid])
    }

    /// Removes every call notification except those for `keeping` (call ids). At launch, with nothing
    /// kept, this clears banners left by an earlier run that never got its `ended`.
    func removeStaleCallNotifications(keeping: Set<String> = []) {
        guard available else { return }
        let center = UNUserNotificationCenter.current()
        center.getDeliveredNotifications { delivered in
            let stale = delivered.map(\.request.identifier).filter { nid in
                guard let id = CallInfo.callId(fromNotificationId: nid) else { return false }
                return !keeping.contains(id)
            }
            guard !stale.isEmpty else { return }
            appLog.info("Removing \(stale.count, privacy: .public) stale call notification(s)")
            center.removeDeliveredNotifications(withIdentifiers: stale)
        }
    }

    private func enqueue(_ item: Pending) {
        guard available else { return }
        switch auth {
        case .done:
            post(item)
        case .requesting:
            pending.append(item)
        case .notRequested:
            auth = .requesting
            pending.append(item)
            // Prompts only if the user hasn't decided yet; otherwise returns the current setting.
            // Time-sensitive needs no extra option here; it is a per-notification interruption level.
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
                    queued.forEach { self.post($0) }
                }
            }
        }
    }

    /// The notification was removed on the Fold.
    func remove(key: String) {
        pending.removeAll { if case .notif(let p) = $0 { return p.key == key }; return false }
        guard available else { return }
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [key])
    }

    private func post(_ item: Pending) {
        switch item {
        case .notif(let p): post(p)
        case .call(let c): post(c)
        }
    }

    private func post(_ c: CallInfo) {
        guard !endedCalls.contains(c.id) else { return }
        let content = UNMutableNotificationContent()
        switch c.state {
        case .ringing:
            content.title = c.displayName
            content.body = "Incoming call"
            content.categoryIdentifier = Self.callRingingCategoryId
        case .active, .ended:
            content.title = c.displayName
            content.body = c.dir == .outgoing ? "Outgoing call" : "Call in progress"
            content.categoryIdentifier = Self.callActiveCategoryId
        }
        if c.name != nil, !c.number.isEmpty { content.subtitle = c.number }
        content.threadIdentifier = "foldsync.call"
        // No sound: the phone rings. Time-sensitive so it breaks through Focus (macOS 12+; may need the
        // time-sensitive entitlement to take effect, otherwise it is delivered as active).
        content.interruptionLevel = c.state == .ringing ? .timeSensitive : .active
        let request = UNNotificationRequest(identifier: CallInfo.notificationId(c.id), content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request) { error in
            if let error {
                appLog.error("Call notification failed: \(String(describing: error), privacy: .public)")
            }
        }
    }

    private func post(_ p: NotifPayload) {
        let content = UNMutableNotificationContent()
        content.title = p.displayTitle
        if let sub = p.sub { content.subtitle = sub }
        content.body = p.text
        content.threadIdentifier = p.pkg
        content.userInfo = ["pkg": p.pkg, "app": p.app]
        content.categoryIdentifier = p.reply ? Self.replyCategoryId : Self.categoryId
        // No sound: the phone already made one.
        // Communication notification: the Fold app's icon becomes the large picture and FoldSync's icon a
        // small badge. Without the communication entitlement macOS shows a plain notification, so the
        // icon also goes in as an attachment (thumbnail) in that case.
        let final: UNNotificationContent
        if let styled = communicationContent(content, p) {
            final = styled
        } else {
            if let attachment = iconAttachment(pkg: p.pkg) { content.attachments = [attachment] }
            final = content
        }

        // Same identifier replaces the delivered notification (updates on the Fold).
        let request = UNNotificationRequest(identifier: p.key, content: final, trigger: nil)
        UNUserNotificationCenter.current().add(request) { error in
            if let error {
                appLog.error("Notification failed: \(String(describing: error), privacy: .public)")
            }
        }
    }

    // MARK: Communication notifications

    /// Whether the signed bundle carries the communication-notifications entitlement. Without it
    /// `updating(from:)` may succeed but macOS still draws FoldSync's icon, so the attachment is kept.
    /// `defaults write io.github.andrewhnn.foldsync.mac forceCommunicationNotifications -bool YES` skips the check (testing).
    private lazy var hasCommunicationEntitlement: Bool = {
        if UserDefaults.standard.bool(forKey: "forceCommunicationNotifications") { return true }
        guard let task = SecTaskCreateFromSelf(nil),
              let v = SecTaskCopyValueForEntitlement(task, "com.apple.developer.usernotifications.communication" as CFString, nil)
        else { return false }
        return (v as? Bool) == true
    }()

    /// `content` restyled as an incoming message from "the app" (sender picture = the Fold app's icon),
    /// or nil when that isn't possible (no icon, no entitlement, or the system refused).
    private func communicationContent(_ content: UNMutableNotificationContent, _ p: NotifPayload) -> UNNotificationContent? {
        guard hasCommunicationEntitlement, let png = icon(pkg: p.pkg) else { return nil }
        let image = INImage(imageData: png)
        let name = p.displayTitle
        // One sender per app (stable handle = pkg) so Notification Center keeps one picture per app.
        let sender = INPerson(personHandle: INPersonHandle(value: p.pkg, type: .unknown),
                              nameComponents: nil, displayName: name, image: image,
                              contactIdentifier: nil, customIdentifier: p.pkg)
        let intent = INSendMessageIntent(recipients: nil, outgoingMessageType: .outgoingMessageText,
                                         content: p.text, speakableGroupName: nil,
                                         conversationIdentifier: p.pkg, serviceName: p.app.isEmpty ? nil : p.app,
                                         sender: sender, attachments: nil)
        // (INIntent.setImage(_:forParameterNamed:) is iOS/watchOS only; the sender's INPerson image is what macOS draws.)
        let interaction = INInteraction(intent: intent, response: nil)
        interaction.direction = .incoming
        interaction.donate { error in
            if let error { appLog.debug("Intent donation failed: \(String(describing: error), privacy: .public)") }
        }
        do {
            return try content.updating(from: intent)
        } catch {
            appLog.error("Communication notification failed: \(String(describing: error), privacy: .public)")
            return nil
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

    /// The Fold app's icon (PNG) from notifications, if one has arrived.
    func icon(pkg: String) -> Data? {
        if let d = iconCache[pkg] { return d }
        guard let name = NotifPayload.iconFileName(pkg: pkg), let dir = iconDir,
              let d = try? Data(contentsOf: dir.appendingPathComponent(name)) else { return nil }
        iconCache[pkg] = d
        return d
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
        if let callId = CallInfo.callId(fromNotificationId: key) {
            if response.actionIdentifier == Self.moveAudioToMacActionId {
                DispatchQueue.main.async { self.onMoveAudioToMac?(callId) }
                completionHandler()
                return
            }
            let action: CallActionKind?
            switch response.actionIdentifier {
            case Self.answerActionId: action = .answer
            case Self.declineActionId: action = .decline
            case Self.hangupActionId: action = .hangup
            default: action = nil // body click / dismiss: nothing
            }
            if let action { DispatchQueue.main.async { self.onCallAction?(callId, action) } }
            completionHandler()
            return
        }
        if response.actionIdentifier == UNNotificationDismissActionIdentifier {
            DispatchQueue.main.async { self.onUserDismiss?(key) }
        } else if response.actionIdentifier == Self.replyActionId,
                  let text = (response as? UNTextInputNotificationResponse)?.userText {
            DispatchQueue.main.async { self.onUserReply?(key, text) }
        } else if response.actionIdentifier == UNNotificationDefaultActionIdentifier {
            // Clicking the body: open the notification's app from the Fold in a Mac window.
            let info = response.notification.request.content.userInfo
            let pkg = info["pkg"] as? String, app = info["app"] as? String
            DispatchQueue.main.async { self.onOpenApp?(key, pkg, app) }
        }
        completionHandler()
    }
}
