import AppKit
import FoldSyncCore
import Foundation
#if FOLDSYNC_LIVE_ACTIVITIES
import ActivityKit
#endif

/// Mirrors the Fold's live cards (protocol v7) as macOS Live Activities (macOS 27.3+, needs the
/// FoldSyncLive.appex widget extension in the bundle), and always keeps them in `items` so the menu
/// (and the menu bar label, when Live Activities are unavailable) can show them. Main thread only.
@MainActor
final class LiveController: ObservableObject {
    /// Cards showing now, oldest first.
    @Published private(set) var items: [LivePayload] = []
    /// Why Live Activities are not used (nil while they work). Shown in the menu.
    @Published private(set) var activityProblem: String?

    /// Live Activity per Fold key (type-erased so this file builds on older SDKs).
    private var activities: [String: Any] = [:]

    /// Live Activities can be used at all (SDK, macOS version, extension present, not turned off).
    private var supportProblem: String?
    var usesLiveActivities: Bool { supportProblem == nil }

    /// Menu bar text for the newest card when Live Activities are unavailable (nil = icon only). A
    /// MenuBarExtra label is a static snapshot, so the clock is re-rendered here once a second.
    @Published private(set) var menuBarText: String?
    private var ticker: Timer?

    init() {
        supportProblem = Self.checkSupport()
        activityProblem = supportProblem
        // Opening FoldSync's menu makes the app active: the moment macOS allows starting Live Activities.
        NotificationCenter.default.addObserver(forName: NSApplication.didBecomeActiveNotification, object: nil,
                                               queue: .main) { [weak self] _ in
            Task { @MainActor in self?.promotePending() }
        }
        // FOLDSYNC_LIVE_DEMO=1: a fake 5-minute countdown, to check the UI without a phone.
        if ProcessInfo.processInfo.environment["FOLDSYNC_LIVE_DEMO"] == "1" {
            let now = Date()
            var p = LivePayload(key: "demo", app: "Tomato", title: "Focus", status: "",
                                clock: .down(until: now.addingTimeInterval(300), from: now),
                                color: "#3D8BFF", actions: ["Stop", "Exit", "Skip"])
            p.sub = "Focus"
            p.text = "Up next: Short break (05:00)"
            p.progress = 0.1
            p.segments = [.init(f: 0.3, color: "#3D8BFF"), .init(f: 0.06, color: "#8E8E93"),
                          .init(f: 0.3, color: "#3D8BFF"), .init(f: 0.06, color: "#8E8E93"),
                          .init(f: 0.28, color: "#3D8BFF")]
            p.points = [.init(f: 0.36, color: "#FFB020")]
            apply(.update(p))
        }
    }

    func apply(_ event: LivePayload.Event) {
        defer { refreshMenuBar() }
        switch event {
        case .update(var p):
            unconfirmed.remove(p.key)
            // The Fold sends each app's icon once per connection; keep it (downscaled for ActivityKit).
            if let png = p.icon { icons[p.pkg] = Self.smallIcon(png) ?? png }
            p.icon = icons[p.pkg]
            if let i = items.firstIndex(where: { $0.key == p.key }) { items[i] = p } else { items.append(p) }
            updateActivity(p)
        case .ended(let key):
            items.removeAll { $0.key == key }
            endActivity(key: key)
        }
    }

    /// Link lost or mirroring off: the cards can't be kept current, so end them all (the demo card stays).
    func clear() {
        for p in items where p.key != "demo" { endActivity(key: p.key) }
        items.removeAll { $0.key != "demo" }
        refreshMenuBar()
    }

    /// App icons by pkg, about 40 px PNG (ActivityKit payloads must stay small).
    private var icons: [String: Data] = [:]

    private static func smallIcon(_ png: Data) -> Data? {
        guard let src = NSImage(data: png) else { return nil }
        let side = 40
        guard let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: side, pixelsHigh: side,
                                         bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                                         colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)
        else { return nil }
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
        NSGraphicsContext.current?.imageInterpolation = .high
        src.draw(in: NSRect(x: 0, y: 0, width: side, height: side))
        NSGraphicsContext.restoreGraphicsState()
        return rep.representation(using: .png, properties: [:])
    }

    private var linkDownClear: DispatchWorkItem?
    /// Cards shown before the last reconnect that the Fold hasn't re-sent yet.
    private var unconfirmed = Set<String>()

    private func dropUnconfirmed() {
        for key in unconfirmed { apply(.ended(key: key)) }
        unconfirmed.removeAll()
    }

    /// Bluetooth link up/down. Cards are cleared only after the link stays down for 30 s, so a quick
    /// reconnect (the Fold re-sends its cards on every subscription) doesn't blank a running timer.
    func linkChanged(up: Bool) {
        linkDownClear?.cancel()
        linkDownClear = nil
        if up {
            // The Fold re-sends every running card on subscribe; drop the ones it doesn't (ended meanwhile).
            unconfirmed = Set(items.map(\.key)).subtracting(["demo"])
            guard !unconfirmed.isEmpty else { return }
            DispatchQueue.main.asyncAfter(deadline: .now() + 10) { [weak self] in
                Task { @MainActor in self?.dropUnconfirmed() }
            }
            return
        }
        guard !items.isEmpty else { return }
        let work = DispatchWorkItem { [weak self] in
            Task { @MainActor in self?.clear() }
        }
        linkDownClear = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 30, execute: work)
    }

    private func refreshMenuBar() {
        // Newest card without a Live Activity (all of them when Live Activities are unavailable).
        guard let p = items.last(where: { activities[$0.key] == nil }) else {
            ticker?.invalidate()
            ticker = nil
            menuBarText = nil
            return
        }
        menuBarText = Self.compactText(p, now: Date())
        if ticker == nil {
            let t = Timer(timeInterval: 1, repeats: true) { [weak self] _ in
                Task { @MainActor in self?.tick() }
            }
            RunLoop.main.add(t, forMode: .common)
            ticker = t
        }
    }

    private func tick() {
        guard let p = items.last(where: { activities[$0.key] == nil }) else { return refreshMenuBar() }
        menuBarText = Self.compactText(p, now: Date())
    }

    /// "9:41", "1:02:03", "42%", or the title, for the menu bar.
    static func compactText(_ p: LivePayload, now: Date) -> String {
        func fmt(_ seconds: TimeInterval) -> String {
            let s = max(0, Int(seconds.rounded(.down)))
            let h = s / 3600, m = (s % 3600) / 60, sec = s % 60
            return h > 0 ? String(format: "%d:%02d:%02d", h, m, sec) : String(format: "%d:%02d", m, sec)
        }
        switch p.clock {
        case .up(let since)?: return fmt(now.timeIntervalSince(since))
        case .down(let until, _)?: return fmt(until.timeIntervalSince(now).rounded(.up))
        case .paused(let text)?: return text ?? "Paused"
        case nil:
            if !p.chip.isEmpty { return String(p.chip.prefix(10)) }
            if let f = p.progress { return "\(Int((f * 100).rounded()))%" }
            return String(p.headline.prefix(18))
        }
    }

    // MARK: ActivityKit

    private static func checkSupport() -> String? {
        #if FOLDSYNC_LIVE_ACTIVITIES
        if #available(macOS 27.3, *) {
            guard Bundle.main.bundleURL.pathExtension == "app" else { return "Live Activities need FoldSync.app" }
            let appex = Bundle.main.builtInPlugInsURL?.appendingPathComponent("FoldSyncLive.appex")
            guard let appex, FileManager.default.fileExists(atPath: appex.path) else {
                return "Live Activities extension missing from this build"
            }
            guard ActivityAuthorizationInfo().areActivitiesEnabled else { return "Live Activities are turned off for FoldSync" }
            return nil
        }
        return "Live Activities need macOS 27.3"
        #else
        // The macOS SDK ships ActivityKit only for iOS/Catalyst: every API is macOS-unavailable, and
        // the Mac shows Live Activities only when mirrored from a paired iPhone. Menu bar it is.
        return "macOS doesn't let Mac apps start Live Activities; showing them in the menu bar"
        #endif
    }

    private func updateActivity(_ p: LivePayload) {
        #if FOLDSYNC_LIVE_ACTIVITIES
        guard usesLiveActivities else { return }
        if #available(macOS 27.3, *) {
            let state = Self.state(p)
            let content = ActivityContent(state: state, staleDate: nil)
            if let a = activities[p.key] as? Activity<FoldLiveAttributes> {
                Task { await a.update(content) }
                return
            }
            do {
                try request(p, content: content)
            } catch where String(describing: error).contains("visibility") {
                // macOS starts Live Activities only for an app in the foreground; activating a windowless
                // menu bar app isn't enough (tested). Briefly show an invisible window so the app really is
                // foreground, request, then hand focus back. If that is refused too, the card stays in the
                // menu bar label until the user opens FoldSync's menu (promotePending()).
                foregroundBriefly(key: p.key)
            } catch {
                requestFailed(error)
            }
        }
        #endif
    }

    #if FOLDSYNC_LIVE_ACTIVITIES
    @available(macOS 27.3, *)
    private func request(_ p: LivePayload, content: ActivityContent<FoldLiveAttributes.ContentState>) throws {
        do {
            let attrs = FoldLiveAttributes(key: p.key, app: p.app, pkg: p.pkg, icon: p.icon)
            activities[p.key] = try Activity.request(attributes: attrs, content: content, pushType: nil)
        } catch where p.icon != nil && !String(describing: error).contains("visibility") {
            // Perhaps too large with the icon: try once more without it.
            appLog.error("Live Activity with icon refused: \(String(describing: error), privacy: .public)")
            let attrs = FoldLiveAttributes(key: p.key, app: p.app, pkg: p.pkg, icon: nil)
            activities[p.key] = try Activity.request(attributes: attrs, content: content, pushType: nil)
        }
        activityProblem = nil
    }

    #endif

    /// The user opened FoldSync's menu, so the app is in front: start the Live Activities that macOS
    /// refused while it was in the background.
    func promotePending() {
        #if FOLDSYNC_LIVE_ACTIVITIES
        guard usesLiveActivities, #available(macOS 27.3, *) else { return }
        for p in items where activities[p.key] == nil {
            do {
                try request(p, content: ActivityContent(state: Self.state(p), staleDate: nil))
            } catch {
                requestFailed(error)
                break
            }
        }
        refreshMenuBar()
        #endif
    }

    #if FOLDSYNC_LIVE_ACTIVITIES
    private var flickWindow: NSWindow?

    private func foregroundBriefly(key: String) {
        guard flickWindow == nil else { return } // one at a time; the flick starts every pending card
        let previous = NSWorkspace.shared.frontmostApplication
        let w = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1, height: 1), styleMask: [.borderless],
                         backing: .buffered, defer: false)
        w.isOpaque = false
        w.backgroundColor = .clear
        w.alphaValue = 0.01
        w.ignoresMouseEvents = true
        w.isReleasedWhenClosed = false
        flickWindow = w
        NSApp.activate(ignoringOtherApps: true)
        w.makeKeyAndOrderFront(nil)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { [weak self] in
            Task { @MainActor in
                guard let self else { return }
                appLog.info("flick: active=\(NSApp.isActive, privacy: .public)")
                self.promotePending()
                self.flickWindow?.orderOut(nil)
                self.flickWindow = nil
                if let previous, previous != NSRunningApplication.current { previous.activate() }
            }
        }
    }
    #endif

    private func requestFailed(_ error: Error) {
        appLog.error("Live Activity request failed: \(String(describing: error), privacy: .public)")
        activityProblem = "Live Activity failed, shown here instead: \(error.localizedDescription)"
    }

    private func endActivity(key: String) {
        #if FOLDSYNC_LIVE_ACTIVITIES
        if #available(macOS 27.3, *) {
            guard let a = activities.removeValue(forKey: key) as? Activity<FoldLiveAttributes> else { return }
            Task { await a.end(nil, dismissalPolicy: .immediate) }
        }
        #endif
    }

    /// Ends activities left over from a previous run (their Fold keys are unknown to this run).
    func endStaleActivities() {
        #if FOLDSYNC_LIVE_ACTIVITIES
        if #available(macOS 27.3, *) {
            for a in Activity<FoldLiveAttributes>.activities where activities[a.attributes.key] == nil {
                Task { await a.end(nil, dismissalPolicy: .immediate) }
            }
        }
        #endif
    }

    #if FOLDSYNC_LIVE_ACTIVITIES
    @available(macOS 27.3, *)
    private static func state(_ p: LivePayload) -> FoldLiveAttributes.ContentState {
        var s = FoldLiveAttributes.ContentState(
            title: p.headline, status: p.status, progress: p.progress, indeterminate: p.indeterminate,
            clock: nil, clockAt: nil, clockFrom: nil, clockText: nil, color: p.color, actions: p.actions,
            sub: p.sub, text: p.detail, chip: p.chip, whenAt: p.whenAt,
            segments: p.segments.map { .init(f: $0.f, color: $0.color) },
            points: p.points.map { .init(f: $0.f, color: $0.color) },
            styledByProgress: p.styledByProgress,
            metrics: p.metrics.map { .init(label: $0.label, text: $0.text, unit: $0.unit, clock: $0.clock,
                                           at: $0.at, color: $0.color) },
            critical: p.critical)
        switch p.clock {
        case .up(let since)?: s.clock = "up"; s.clockAt = since
        case .down(let until, let from)?: s.clock = "down"; s.clockAt = until; s.clockFrom = from
        case .paused(let text)?: s.clock = "paused"; s.clockText = text
        case nil: break
        }
        return s
    }
    #endif
}
