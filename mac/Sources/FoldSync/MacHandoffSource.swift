import AppKit
import ApplicationServices
import FoldSyncCore

@MainActor
final class MacHandoffSource {
    private struct Offer {
        let id = UUID()
        let pid: pid_t
        let name: String
        let bundleID: String
        let icon: String?
    }

    private static let browsers: Set<String> = [
        "com.apple.Safari", "com.apple.SafariTechnologyPreview",
        "com.google.Chrome", "com.google.Chrome.beta", "com.google.Chrome.canary",
        "org.mozilla.firefox", "org.mozilla.nightly", "org.mozilla.firefoxdeveloperedition",
        "com.microsoft.edgemac", "com.brave.Browser", "company.thebrowser.Browser",
        "com.operasoftware.Opera", "com.vivaldi.Vivaldi", "app.zen-browser.zen",
    ]

    var send: ((String, [String: JSONValue]) -> Void)?
    var enabled = true { didSet { refresh() } }
    var iconBytes = 3072
    var connected = false {
        didSet {
            if connected { refresh() }
            else { offer = nil }
        }
    }

    private var offer: Offer? {
        didSet {
            // macOS slows an app in the background down, and the Fold drops an offer it doesn't hear of for 70 s.
            if offer != nil, awake == nil {
                awake = ProcessInfo.processInfo.beginActivity(options: .userInitiatedAllowingIdleSystemSleep, reason: "Handoff to the Fold")
            } else if offer == nil, let token = awake {
                ProcessInfo.processInfo.endActivity(token)
                awake = nil
            }
        }
    }
    private var awake: NSObjectProtocol?
    private var locked = false
    private var sessionActive = true
    private var screenAwake = true
    private var observations: [(NotificationCenter, NSObjectProtocol)] = []
    private var lockObservations: [NSObjectProtocol] = []
    private var heartbeat: Timer?
    private var heartbeatsSinceIcon = 0

    init() {
        locked = Self.screenIsLocked()
        let center = NSWorkspace.shared.notificationCenter
        observe(center, NSWorkspace.didActivateApplicationNotification) { source in
            source.refresh()
            // In case the frontmost app isn't up to date yet.
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak source] in
                MainActor.assumeIsolated { source?.refresh() }
            }
        }
        observe(center, NSWorkspace.sessionDidResignActiveNotification) { $0.sessionActive = false; $0.refresh() }
        observe(center, NSWorkspace.sessionDidBecomeActiveNotification) { $0.sessionActive = true; $0.refresh() }
        observe(center, NSWorkspace.screensDidSleepNotification) { $0.screenAwake = false; $0.refresh() }
        observe(center, NSWorkspace.screensDidWakeNotification) { $0.screenAwake = true; $0.refresh() }

        let distributed = DistributedNotificationCenter.default()
        for (name, value) in [("com.apple.screenIsLocked", true), ("com.apple.screenIsUnlocked", false)] {
            let token = distributed.addObserver(forName: .init(name), object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.locked = value
                    self?.refresh()
                }
            }
            lockObservations.append(token)
        }
        let timer = Timer(timeInterval: 25, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.refresh(heartbeat: true) }
        }
        RunLoop.main.add(timer, forMode: .common)
        heartbeat = timer
    }

    deinit {
        heartbeat?.invalidate()
        for (center, token) in observations { center.removeObserver(token) }
        for token in lockObservations { DistributedNotificationCenter.default().removeObserver(token) }
    }

    private func observe(_ center: NotificationCenter, _ name: Notification.Name,
                         action: @escaping @MainActor (MacHandoffSource) -> Void) {
        let token = center.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { if let self { action(self) } }
        }
        observations.append((center, token))
    }

    private static func screenIsLocked() -> Bool {
        let session = CGSessionCopyCurrentDictionary() as? [String: Any]
        return session?["CGSSessionScreenIsLocked"] as? Bool == true
    }

    private var foreground: NSRunningApplication? {
        guard enabled, connected, !locked, sessionActive, screenAwake, !Self.screenIsLocked() else { return nil }
        return NSWorkspace.shared.frontmostApplication
    }

    private func refresh(heartbeat: Bool = false) {
        guard let app = foreground, let bundleID = app.bundleIdentifier,
              let name = app.localizedName, !name.isEmpty,
              Self.browsers.contains(bundleID) || MacHandoffProtocol.companion(for: bundleID) != nil
        else {
            if offer != nil { send?(MacHandoffProtocol.offer, [:]) }
            offer = nil
            return
        }
        let newOffer = offer?.pid != app.processIdentifier
        if newOffer {
            let sizes = iconBytes > 3072 ? [128, 112, 96, 80, 64, 48, 32] : [32]
            let icon = Self.encodeIcon(app.icon, sizes: sizes, maximumBytes: iconBytes)
            let next = Offer(pid: app.processIdentifier, name: name, bundleID: bundleID, icon: icon)
            offer = next
            heartbeatsSinceIcon = 0
            tell(next, icon: false)
            // The icon takes seconds over Bluetooth, so it goes after the offer, and not for an app that is only passed by.
            DispatchQueue.main.asyncAfter(deadline: .now() + 1) { [weak self] in
                MainActor.assumeIsolated {
                    guard let self, self.offer?.id == next.id, next.icon != nil else { return }
                    self.tell(next, icon: true)
                }
            }
        } else if heartbeat {
            heartbeatsSinceIcon += 1
            if let offer { tell(offer, icon: heartbeatsSinceIcon >= 3) }
            if heartbeatsSinceIcon >= 3 { heartbeatsSinceIcon = 0 }
        }
    }

    private func tell(_ offer: Offer, icon: Bool) {
        var body: [String: JSONValue] = ["offerId": .string(offer.id.uuidString), "app": .string(offer.name)]
        if Self.browsers.contains(offer.bundleID) { body["browser"] = .bool(true) }
        else if let app = MacHandoffProtocol.companion(for: offer.bundleID) { body["pkg"] = .string(app.package) }
        if icon, let data = offer.icon { body["icon"] = .string(data) }
        send?(MacHandoffProtocol.offer, body)
    }

    private static func encodeIcon(_ image: NSImage?, sizes: [Int], maximumBytes: Int) -> String? {
        guard let image, maximumBytes > 0 else { return nil }
        for size in sizes {
            if let png = image.foldSyncPNG(side: size), png.count <= maximumBytes {
                return png.base64EncodedString()
            }
        }
        return nil
    }

    func open(_ message: Message) {
        guard let request = message.string("requestId").flatMap(UUID.init(uuidString:)) else { return }
        var body: [String: JSONValue] = ["requestId": .string(request.uuidString)]
        if let offer, message.string("offerId").flatMap(UUID.init(uuidString:)) == offer.id,
           foreground?.processIdentifier == offer.pid {
            if Self.browsers.contains(offer.bundleID) {
                if let url = Self.browserURL(pid: offer.pid), foreground?.processIdentifier == offer.pid {
                    body["url"] = .string(url)
                }
            } else if let app = MacHandoffProtocol.companion(for: offer.bundleID) {
                body["pkg"] = .string(app.package)
                if let url = app.url { body["url"] = .string(url) }
            }
        }
        send?(MacHandoffProtocol.target, body)
    }

    private static func browserURL(pid: pid_t) -> String? {
        guard AXIsProcessTrusted() else { return nil }
        let app = AXUIElementCreateApplication(pid)
        AXUIElementSetMessagingTimeout(app, 0.15)
        guard let window = element(attribute(app, kAXFocusedWindowAttribute)) else { return nil }
        if let url = webAttribute(window, kAXDocumentAttribute) { return url }

        // The focused window can expose the document on its web area or the address field.
        let deadline = ProcessInfo.processInfo.systemUptime + 0.7
        var queue = [window]
        var index = 0
        var address: String?
        while index < min(queue.count, 80), ProcessInfo.processInfo.systemUptime < deadline {
            let node = queue[index]
            index += 1
            let role = attribute(node, kAXRoleAttribute) as? String
            if role == "AXWebArea" {
                if let url = webAttribute(node, kAXURLAttribute) { return url }
                continue
            }
            if role == kAXTextFieldRole, address == nil {
                let identifier = attribute(node, kAXIdentifierAttribute) as? String
                let description = attribute(node, kAXDescriptionAttribute) as? String
                if ["WEB_BROWSER_ADDRESS_AND_SEARCH_FIELD", "urlbar-input", "address-and-search-field"]
                    .contains(identifier ?? "") || description == "Address and search bar" {
                    address = webAttribute(node, kAXValueAttribute)
                }
            }
            if let children = attribute(node, kAXChildrenAttribute) as? [AXUIElement] {
                queue.append(contentsOf: children.prefix(max(0, 80 - queue.count)))
            }
        }
        return address
    }

    private static func attribute(_ element: AXUIElement, _ name: String) -> CFTypeRef? {
        var value: CFTypeRef?
        return AXUIElementCopyAttributeValue(element, name as CFString, &value) == .success ? value : nil
    }

    private static func element(_ value: CFTypeRef?) -> AXUIElement? {
        guard let value, CFGetTypeID(value) == AXUIElementGetTypeID() else { return nil }
        return (value as! AXUIElement)
    }

    private static func webAttribute(_ element: AXUIElement, _ name: String) -> String? {
        let value = attribute(element, name)
        return MacHandoffProtocol.webURL(value as? String ?? (value as? URL)?.absoluteString)
    }
}
