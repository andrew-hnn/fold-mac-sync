import AppKit
import FoldSyncCore
import os

private let handoffLog = Logger(subsystem: "io.github.andrewhnn.foldsync.mac", category: "handoff")

/// Handoff (protocol v6): a temporary Dock icon for the app open on the Fold, like macOS's Handoff icon.
/// FoldSync turns `.regular` (Dock icon) while an app is open on the Fold and goes back to menu-bar-only
/// `.accessory` when nothing is, when the link drops, or 2 minutes after the last `handoff`.
/// A click asks the Fold for a deep read (`handoff_open`) and opens the best match on the Mac.
@MainActor
final class DockHandoff {
    /// Hide when no `handoff` (change or 30 s heartbeat) arrived for this long.
    private static let staleAfter: TimeInterval = 120
    /// Give the Fold this long to answer `handoff_open` before using what we have.
    private static let targetTimeout: TimeInterval = 8

    /// Sends `handoff_open` for a pkg; false if the link is down.
    var sendOpen: ((String) -> Bool)?

    var enabled = true {
        didSet { if !enabled { hide(reason: "setting off") } }
    }

    private(set) var current: HandoffInfo?
    /// App icons by pkg; the Fold sends each once per connection.
    private var icons: [String: NSImage] = [:]
    private var staleTask: Task<Void, Never>?
    private var pending: (pkg: String, gen: Int)?
    private var pendingGen = 0
    private var showing = false

    func update(_ update: HandoffUpdate) {
        switch update {
        case .nothingOpen:
            hide(reason: "nothing open")
        case .open(var info):
            if let data = info.icon, let image = NSImage(data: data) { icons[info.pkg] = image }
            info.icon = nil
            current = info
            restartStaleTimer()
            if enabled { show(info) }
        }
    }

    /// BLE link down: the Fold can't be reached, so nothing is handed off.
    func linkDown() {
        hide(reason: "link down")
    }

    /// The user clicked FoldSync's Dock icon.
    func clicked() {
        guard let info = current else { return }
        pendingGen += 1
        let gen = pendingGen
        pending = (info.pkg, gen)
        if sendOpen?(info.pkg) == true {
            handoffLog.info("Dock click: asked the Fold")
            Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(Self.targetTimeout * 1_000_000_000))
                guard let self, let p = self.pending, p.gen == gen else { return }
                handoffLog.info("No handoff_target in time; using the last handoff")
                self.pending = nil
                self.perform(info: info, target: nil)
            }
        } else {
            pending = nil
            perform(info: info, target: nil)
        }
    }

    func target(_ target: HandoffTarget) {
        guard let p = pending, p.pkg == target.pkg else { return }
        pending = nil
        let info = current?.pkg == target.pkg ? current! : HandoffInfo(pkg: target.pkg, app: target.pkg)
        perform(info: info, target: target)
    }

    // MARK: Opening

    private func perform(info: HandoffInfo, target: HandoffTarget?) {
        let action = HandoffResolver.resolve(info: info, target: target) { id in
            NSWorkspace.shared.urlForApplication(withBundleIdentifier: id) != nil
        }
        switch action {
        case .open(let url):
            handoffLog.info("Opening a \(url.scheme ?? "?", privacy: .public) URL")
            NSWorkspace.shared.open(url)
        case .launchApp(let id):
            handoffLog.info("Launching \(id, privacy: .public)")
            if let appURL = NSWorkspace.shared.urlForApplication(withBundleIdentifier: id) {
                NSWorkspace.shared.openApplication(at: appURL, configuration: NSWorkspace.OpenConfiguration())
            }
        case .nothing:
            handoffLog.info("Nothing to open for this app")
            NSSound.beep()
        }
    }

    // MARK: Dock icon

    private func show(_ info: HandoffInfo) {
        NSApp.applicationIconImage = Self.dockImage(app: icons[info.pkg])
        if !showing {
            showing = true
            NSApp.setActivationPolicy(.regular)
            handoffLog.info("Dock icon shown")
        }
    }

    private func hide(reason: String) {
        current = nil
        pending = nil
        staleTask?.cancel()
        staleTask = nil
        guard showing else { return }
        showing = false
        NSApp.setActivationPolicy(.accessory)
        NSApp.applicationIconImage = nil
        handoffLog.info("Dock icon hidden: \(reason, privacy: .public)")
    }

    private func restartStaleTimer() {
        staleTask?.cancel()
        staleTask = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(Self.staleAfter * 1_000_000_000))
            guard !Task.isCancelled else { return }
            self?.hide(reason: "no update for 2 min")
        }
    }

    /// The Android icon with a small phone badge in the bottom-right corner, like Handoff's device badge.
    nonisolated static func dockImage(app: NSImage?) -> NSImage {
        let side: CGFloat = 512
        return NSImage(size: NSSize(width: side, height: side), flipped: false) { _ in
            drawDockImage(app: app, side: side)
            return true
        }
    }

    private nonisolated static func drawDockImage(app: NSImage?, side: CGFloat) {
        let inset = side * 0.1
        let appRect = NSRect(x: inset, y: inset, width: side - 2 * inset, height: side - 2 * inset)
        if let app {
            NSGraphicsContext.current?.imageInterpolation = .high
            app.draw(in: appRect)
        } else if let generic = NSImage(systemSymbolName: "app.dashed", accessibilityDescription: nil) {
            generic.draw(in: appRect.insetBy(dx: side * 0.12, dy: side * 0.12))
        }
        let badgeSide = side * 0.34
        let badgeRect = NSRect(x: side - badgeSide - side * 0.02, y: side * 0.02, width: badgeSide, height: badgeSide)
        NSColor.white.setFill()
        NSBezierPath(ovalIn: badgeRect).fill()
        NSColor(white: 0, alpha: 0.15).setStroke()
        let ring = NSBezierPath(ovalIn: badgeRect.insetBy(dx: 2, dy: 2))
        ring.lineWidth = 4
        ring.stroke()
        let config = NSImage.SymbolConfiguration(pointSize: badgeSide * 0.5, weight: .semibold)
        let symbol = (NSImage(systemSymbolName: "smartphone", accessibilityDescription: "Fold")
            ?? NSImage(systemSymbolName: "iphone", accessibilityDescription: "Fold"))?
            .withSymbolConfiguration(config)
        if let symbol {
            let tinted = NSImage(size: symbol.size, flipped: false) { rect in
                symbol.draw(in: rect)
                NSColor.controlAccentColor.set()
                rect.fill(using: .sourceAtop)
                return true
            }
            let s = tinted.size
            let scale = min(badgeRect.width * 0.55 / s.width, badgeRect.height * 0.55 / s.height)
            let w = s.width * scale, h = s.height * scale
            tinted.draw(in: NSRect(x: badgeRect.midX - w / 2, y: badgeRect.midY - h / 2, width: w, height: h))
        }
    }
}
