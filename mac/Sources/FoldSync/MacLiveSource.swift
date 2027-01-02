import AppKit
import ApplicationServices
import FoldSyncCore

/// Reads the Live Activities in this Mac's menu bar through Accessibility, as macOS has no API for other apps' ones,
/// and says what the Fold should show. Runs only while a Fold that shows them is connected.
/// Only the menu bar's Live Activities are read: other apps' items there lead into those apps' windows.
@MainActor
final class MacLiveSource {
    var send: (([String: JSONValue]) -> Void)?
    var enabled = true { didSet { update() } }
    var connected = false { didSet { update() } }

    private let reader = Reader()
    private var timer: Timer?
    private var tracker = MacLiveTracker()
    private static let interval: TimeInterval = 2
    /// Readings in a row that failed.
    private var failures = 0

    private func update() {
        if enabled, connected {
            // The Fold forgets everything when the link ends.
            tracker.forgetSent()
            guard timer == nil else { return }
            let t = Timer(timeInterval: Self.interval, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated { self?.read() }
            }
            t.tolerance = 0.3
            RunLoop.main.add(t, forMode: .common)
            timer = t
        } else if let t = timer {
            t.invalidate()
            timer = nil
            if connected { tell(tracker.update([], at: Date()) + tracker.update([], at: Date())) }
            tracker = MacLiveTracker()
        }
    }

    private func read() {
        // What runs, runs on. The lock screen has no menu bar to read.
        guard !LockScreen.isLocked else { return }
        reader.read { [weak self] readings in
            guard let self, self.timer != nil, !LockScreen.isLocked else { return }
            self.failures = readings == nil ? self.failures + 1 : 0
            // The menu bar restarts now and then. After that, nothing is better than something old.
            guard let readings = readings ?? (self.failures >= 5 ? [] : nil) else { return }
            self.tell(self.tracker.update(readings, at: Date()))
        }
    }

    private func tell(_ messages: [[String: JSONValue]]) { messages.forEach { send?($0) } }

    /// Off the main thread, as another process answers.
    private final class Reader: @unchecked Sendable {
        private let queue = DispatchQueue(label: "mac-live", qos: .utility)
        private static let prefix = "live-activity-pill-"
        /// Bridge's own show the Fold's cards.
        private static let own = "io.github.andrewhnn."

        /// nil when the menu bar can't be read.
        func read(_ done: @escaping @MainActor ([MacLiveTracker.Reading]?) -> Void) {
            queue.async {
                let readings = self.readings()
                DispatchQueue.main.async { MainActor.assumeIsolated { done(readings) } }
            }
        }

        private func readings() -> [MacLiveTracker.Reading]? {
            guard AXIsProcessTrusted(),
                  let agent = NSRunningApplication.runningApplications(withBundleIdentifier: "com.apple.MenuBarAgent").first else { return nil }
            let app = AXUIElementCreateApplication(agent.processIdentifier)
            AXUIElementSetMessagingTimeout(app, 0.5)
            guard let windows = value(app, kAXWindowsAttribute) as? [AXUIElement], !windows.isEmpty else { return nil }
            var found: [MacLiveTracker.Reading] = []
            // Every screen's menu bar has them all.
            for item in windows.flatMap(children) where string(item, kAXSubroleAttribute) == "AXLiveActivity" {
                let id = string(item, kAXIdentifierAttribute)
                guard id.hasPrefix(Self.prefix) else { continue }
                let key = String(id.dropFirst(Self.prefix.count).prefix(120))
                guard !key.isEmpty, !key.hasPrefix(Self.own), !found.contains(where: { $0.key == key }) else { continue }
                found.append(.init(key: key, app: string(item, kAXDescriptionAttribute), texts: texts(item, depth: 0)))
            }
            return found
        }

        private func texts(_ element: AXUIElement, depth: Int) -> [String] {
            if string(element, kAXRoleAttribute) == kAXStaticTextRole {
                let text = string(element, kAXValueAttribute).trimmingCharacters(in: .whitespacesAndNewlines)
                return text.isEmpty ? [] : [text]
            }
            return depth < 8 ? children(element).prefix(20).flatMap { texts($0, depth: depth + 1) } : []
        }

        private func children(_ element: AXUIElement) -> [AXUIElement] { value(element, kAXChildrenAttribute) as? [AXUIElement] ?? [] }
        private func string(_ element: AXUIElement, _ name: String) -> String { value(element, name) as? String ?? "" }
        private func value(_ element: AXUIElement, _ name: String) -> CFTypeRef? {
            var result: CFTypeRef?
            return AXUIElementCopyAttributeValue(element, name as CFString, &result) == .success ? result : nil
        }
    }
}
