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
    /// Sends `handoff_icon_req` (pkg, hash); false if the link is down.
    var sendIconRequest: ((String, String) -> Bool)?
    /// A lower-resolution icon to show until the real one is known (the notification icon cache).
    var fallbackIcon: ((String) -> NSImage?)?

    var enabled = true {
        didSet { if !enabled { hide(reason: "setting off") } }
    }

    private(set) var current: HandoffInfo?
    /// App icons by pkg: the best one known (maybe an older version while the current one is on its way).
    private(set) var icons: [String: NSImage] = [:]
    /// Hash of the icon in `icons` per pkg, when it is the Fold's current one.
    private var iconHashes: [String: String] = [:]
    /// "pkg@hash" asked for on this connection, so a heartbeat doesn't ask again.
    private var requested: Set<String> = []
    /// Icons the Fold sent, by pkg and hash: ~/Library/Caches/io.github.andrewhnn.foldsync.mac/handoff-icons/.
    private lazy var iconDir: URL? = {
        guard let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first else { return nil }
        let dir = caches.appendingPathComponent("io.github.andrewhnn.foldsync.mac/handoff-icons", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }()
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
            if let hash = info.iconHash { resolveIcon(pkg: info.pkg, hash: hash) }
            current = info
            restartStaleTimer()
            if enabled { show(info) }
        }
    }

    /// BLE link down: the Fold can't be reached, so nothing is handed off.
    func linkDown() {
        requested.removeAll()
        hide(reason: "link down")
    }

    // MARK: Icon cache

    /// Memory, then disk; on a miss show what we have (an older icon of the app, else the fallback) and ask the Fold.
    private func resolveIcon(pkg: String, hash: String) {
        if iconHashes[pkg] == hash, icons[pkg] != nil { return }
        if let dir = iconDir, let name = HandoffIcon.fileName(pkg: pkg, hash: hash),
           let data = try? Data(contentsOf: dir.appendingPathComponent(name)), let image = NSImage(data: data) {
            icons[pkg] = image
            iconHashes[pkg] = hash
            return
        }
        if icons[pkg] == nil, let old = anyCachedIcon(pkg: pkg) { icons[pkg] = old }
        let key = "\(pkg)@\(hash)"
        guard !requested.contains(key) else { return }
        if sendIconRequest?(pkg, hash) == true {
            requested.insert(key)
            handoffLog.info("Icon not cached: asked the Fold")
        }
    }

    /// `handoff_icon`: keep it on disk (replacing older versions of that app's icon) and refresh the Dock tile.
    func iconArrived(_ icon: HandoffIcon) {
        guard let image = NSImage(data: icon.png) else {
            handoffLog.error("handoff_icon: not an image")
            return
        }
        icons[icon.pkg] = image
        iconHashes[icon.pkg] = icon.hash
        if let dir = iconDir, let name = HandoffIcon.fileName(pkg: icon.pkg, hash: icon.hash) {
            for old in cachedFiles(pkg: icon.pkg) where old.lastPathComponent != name {
                try? FileManager.default.removeItem(at: old)
            }
            do {
                try icon.png.write(to: dir.appendingPathComponent(name), options: .atomic)
            } catch {
                handoffLog.error("Icon cache write failed: \(String(describing: error), privacy: .public)")
            }
        }
        handoffLog.info("Icon received (\(icon.png.count, privacy: .public) bytes)")
        if showing, let info = current, info.pkg == icon.pkg, enabled { show(info) }
    }

    private func cachedFiles(pkg: String) -> [URL] {
        guard let dir = iconDir, let probe = HandoffIcon.fileName(pkg: pkg, hash: "00000000"),
              let prefix = probe.split(separator: "@").first.map({ String($0) + "@" }),
              let all = try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)
        else { return [] }
        return all.filter { $0.lastPathComponent.hasPrefix(prefix) }
    }

    private func anyCachedIcon(pkg: String) -> NSImage? {
        for url in cachedFiles(pkg: pkg) {
            if let data = try? Data(contentsOf: url), let image = NSImage(data: data) { return image }
        }
        return nil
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
        DockPresence.show(.handoff, icon: Self.dockImage(app: icons[info.pkg] ?? fallbackIcon?(info.pkg)))
        if !showing {
            showing = true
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
        DockPresence.hide(.handoff)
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
