import AppKit
import CoreGraphics
import Darwin
import FoldSyncCore
import Foundation

/// Universal Control's input side (docs/protocol.md "Universal Control"): one event tap, on a thread
/// of its own so a busy main thread never stalls the Mac's mouse. While the pointer is on the Mac it
/// only watches mouse moves for a push past the Fold's edge. While it is on the Fold it hides and
/// freezes the Mac pointer, swallows mouse, scroll and key events and sends them to the Fold.
///
/// All state below the public API belongs to the tap thread; the main thread reaches it with `perform`.
final class ControlInput {
    private typealias EdgeHit = (display: CGRect, fraction: Double, side: ControlSide)

    /// Tap thread: the session is wanted (a push completed while none was running).
    var onWantSession: (() -> Void)?
    /// Tap thread: the pointer entered (true) or left (false) the Fold.
    var onActiveChanged: ((Bool) -> Void)?
    var onEdgeCueChanged: ((ControlEdgeCue.State?) -> Void)?

    private var tap: CFMachPort?
    private var source: CFRunLoopSource?
    private var runLoop: CFRunLoop?
    private var thread: Thread?

    // MARK: Tap-thread state

    private var placement: ControlSide?
    private var sessionSide: ControlSide?
    private var speed = 1.0
    /// The running session: Fold display size and how to send frames. Nil = no session.
    private var fold: (w: Int, h: Int, dpi: Int)?
    private var send: ((ScreenProto.FrameType, Data) -> Void)?
    /// The Fold owns its arrow and says when the pointer comes back (POINTER_MOVE / POINTER_EXIT).
    private var foldExits = false
    private var push = EdgePush()
    private var pushSide: ControlSide?
    private var edgeCue: ControlEdgeCue.State?
    private var pendingEntry: ControlEdgeRequest?
    private var requestingSession = false
    private var lastSessionRequest = -Double.infinity

    private var tracker: ControlTracker?
    private var lastFoldPosition: CGPoint?
    /// The Mac display the pointer left from, and where it waits.
    private var entryDisplay = CGRect.zero
    private var buttons: UInt8 = 0
    private var mods: HidMods = []
    private var keys: [(code: UInt16, usage: UInt8)] = []
    private var cursorHidden = false
    /// Raw mouse counts while the pointer is on a Fold that owns its arrow (Input Monitoring).
    private let raw = RawMouse()
    /// When raw counts last came: the tap's (accelerated) deltas are skipped while they flow.
    private var lastRaw = -Double.infinity

    var isRunning: Bool { tap != nil }

    // MARK: Main thread API

    /// Creates the tap and its thread. False when macOS refuses it (no Accessibility permission).
    func start(placement: ControlSide?, speed: Double) -> Bool {
        if tap != nil { update(placement: placement, speed: speed); return true }
        self.placement = placement
        self.speed = speed
        lastSessionRequest = -Double.infinity
        let types: [CGEventType] = [
            .mouseMoved, .leftMouseDown, .leftMouseUp, .leftMouseDragged, .rightMouseDown, .rightMouseUp,
            .rightMouseDragged, .otherMouseDown, .otherMouseUp, .otherMouseDragged, .scrollWheel,
            .keyDown, .keyUp, .flagsChanged,
        ]
        let mask = types.reduce(CGEventMask(0)) { $0 | (CGEventMask(1) << $1.rawValue) }
        let callback: CGEventTapCallBack = { _, type, event, refcon in
            guard let refcon else { return Unmanaged.passUnretained(event) }
            return Unmanaged<ControlInput>.fromOpaque(refcon).takeUnretainedValue().handle(type, event)
        }
        guard let port = CGEvent.tapCreate(tap: .cghidEventTap, place: .headInsertEventTap, options: .defaultTap,
                                           eventsOfInterest: mask, callback: callback,
                                           userInfo: Unmanaged.passUnretained(self).toOpaque()) else {
            appLog.error("control: event tap refused (Accessibility not granted?)")
            return false
        }
        tap = port
        let src = CFMachPortCreateRunLoopSource(nil, port, 0)
        source = src
        let ready = DispatchSemaphore(value: 0)
        let t = Thread { [weak self] in
            guard let self else { return }
            self.runLoop = CFRunLoopGetCurrent()
            CFRunLoopAddSource(self.runLoop, src, .commonModes)
            CGEvent.tapEnable(tap: port, enable: true)
            ready.signal()
            CFRunLoopRun()
        }
        t.name = "foldsync.control-tap"
        t.qualityOfService = .userInteractive
        thread = t
        t.start()
        ready.wait()
        Self.allowCursorHidingInBackground()
        appLog.info("control: event tap on")
        return true
    }

    /// Gives the pointer back if needed, removes the tap and ends its thread.
    func stop() {
        guard let port = tap, let rl = runLoop else { return }
        let done = DispatchSemaphore(value: 0)
        perform { [self] in
            if tracker != nil { leave(fraction: nil) }
            lastFoldPosition = nil
            updateEdgeCue(nil)
            fold = nil
            sessionSide = nil
            send = nil
            pendingEntry = nil
            requestingSession = false
            push.reset()
            CGEvent.tapEnable(tap: port, enable: false)
            if let source { CFRunLoopRemoveSource(rl, source, .commonModes) }
            CFMachPortInvalidate(port)
            CFRunLoopStop(rl)
            done.signal()
        }
        done.wait()
        tap = nil
        source = nil
        runLoop = nil
        thread = nil
        appLog.info("control: event tap off")
    }

    func update(placement: ControlSide?, speed: Double) {
        perform { [self] in
            if placement != self.placement {
                if tracker != nil { leave(fraction: nil) }
                pendingEntry = nil
                sessionSide = nil
            }
            self.placement = placement
            self.speed = speed
            push.reset()
            updateEdgeCue(nil)
            tracker?.scale = ControlTracker.scale(dpi: fold?.dpi ?? 160, speed: speed)
        }
    }

    /// A session is ready (HELLO) or the Fold's display changed (SIZE).
    func sessionReady(width: Int, height: Int, dpi: Int, foldExits: Bool = false, send: @escaping (ScreenProto.FrameType, Data) -> Void) {
        perform { [self] in
            self.foldExits = foldExits
            if fold == nil { push.reset() }
            fold = (width, height, dpi)
            updateEdgeCue(nil)
            requestingSession = false
            self.send = send
            tracker?.resize(width: width, height: height)
            tracker?.scale = ControlTracker.scale(dpi: dpi, speed: speed)
            if let tracker {
                send(.pointer, tracker.pointer(buttons: buttons).payload)
            } else if let request = pendingEntry {
                pendingEntry = nil
                if let location = CGEvent(source: nil)?.location,
                   let hit = ControlGeometry.edgeHit(location, displays: Self.displays(), placement: placement ?? sessionSide),
                   request.matches(display: hit.display, side: hit.side, now: ProcessInfo.processInfo.systemUptime) {
                    enter(hit, flags: CGEventSource.flagsState(.combinedSessionState))
                }
            }
        }
    }

    /// The Fold pushed the pointer past its edge that faces the Mac, `fraction` along it.
    func foldExited(fraction: Double) {
        perform { [self] in
            if tracker != nil { leave(fraction: fraction) }
        }
    }

    /// The session ended: the Mac gets its pointer back at once.
    func sessionEnded() {
        perform { [self] in
            if tracker != nil { leave(fraction: nil) }
            fold = nil
            sessionSide = nil
            send = nil
            pendingEntry = nil
            requestingSession = false
            push.reset()
            lastFoldPosition = nil
            updateEdgeCue(nil)
        }
    }

    private func perform(_ block: @escaping () -> Void) {
        guard let rl = runLoop else { return }
        CFRunLoopPerformBlock(rl, CFRunLoopMode.commonModes.rawValue, block)
        CFRunLoopWakeUp(rl)
    }

    // MARK: Tap thread

    private func handle(_ type: CGEventType, _ event: CGEvent) -> Unmanaged<CGEvent>? {
        let pass = Unmanaged.passUnretained(event)
        switch type {
        case .tapDisabledByTimeout, .tapDisabledByUserInput:
            if let tap { CGEvent.tapEnable(tap: tap, enable: true) }
            return pass
        default: break
        }
        guard tracker != nil else {
            watchEdge(type, event)
            return pass
        }
        return onFold(type, event) ? nil : pass
    }

    /// Pointer on the Mac: entering needs a push past the Fold's edge.
    private func watchEdge(_ type: CGEventType, _ event: CGEvent) {
        switch type {
        case .leftMouseDown, .rightMouseDown, .otherMouseDown, .keyDown:
            pendingEntry = nil
            push.reset()
            updateEdgeCue(nil)
            return
        case .flagsChanged:
            if Self.mods(event.flags).isSuperset(of: [.control, .option, .command]) {
                pendingEntry = nil
                push.reset()
                updateEdgeCue(nil)
            }
            return
        case .mouseMoved, .leftMouseDragged, .rightMouseDragged, .otherMouseDragged:
            break
        default:
            return
        }

        let hit = ControlGeometry.edgeHit(event.location, displays: Self.displays(), placement: placement ?? sessionSide)
        let now = ProcessInfo.processInfo.systemUptime
        if let request = pendingEntry {
            if type == .mouseMoved, let hit, request.matches(display: hit.display, side: hit.side, now: now) { return }
            pendingEntry = nil
        }

        let dx = event.getDoubleValueField(.mouseEventDeltaX), dy = event.getDoubleValueField(.mouseEventDeltaY)
        let towards = hit?.side.towards(dx: dx, dy: dy) ?? 0
        if hit?.side != pushSide {
            push.reset()
            pushSide = hit?.side
        }
        if fold == nil {
            guard let hit, type == .mouseMoved, towards >= 0,
                  requestingSession || now - lastSessionRequest > 2 else {
                push.reset()
                updateEdgeCue(nil)
                return
            }
            // Contact with the edge arms the first push. A fast approach alone cannot connect.
            if edgeCue?.display != hit.display || edgeCue?.side != hit.side {
                push.reset()
                showEdgeCue(hit, progress: 0)
                return
            }
        }
        let completed = push.feed(atEdge: hit != nil, towards: towards, buttonHeld: type != .mouseMoved)
        guard let hit else { return }
        if fold == nil { showEdgeCue(hit, progress: completed ? 1 : push.pushed / push.threshold) }
        guard completed else { return }
        if fold != nil {
            enter(hit, flags: event.flags)
        } else {
            pendingEntry = ControlEdgeRequest(display: hit.display, side: hit.side, now: now)
            if !requestingSession {
                requestingSession = true
                lastSessionRequest = now
                onWantSession?()
            }
        }
    }

    private func showEdgeCue(_ hit: EdgeHit, progress: Double) {
        updateEdgeCue(.init(display: hit.display, side: hit.side, fraction: hit.fraction, progress: progress))
    }

    private func updateEdgeCue(_ cue: ControlEdgeCue.State?) {
        guard cue != edgeCue else { return }
        edgeCue = cue
        onEdgeCueChanged?(cue)
    }

    private func enter(_ hit: EdgeHit, flags: CGEventFlags) {
        guard let fold, let send else { return }
        let side = hit.side
        sessionSide = side
        var t = ControlTracker(side: side, width: fold.w, height: fold.h, scale: ControlTracker.scale(dpi: fold.dpi, speed: speed))
        if let lastFoldPosition {
            t.restore(position: lastFoldPosition)
        } else {
            t.enter(fraction: hit.fraction)
        }
        tracker = t
        entryDisplay = hit.display
        buttons = 0
        keys = []
        mods = Self.mods(flags)
        CGWarpMouseCursorPosition(ControlGeometry.edgePoint(display: hit.display, side: side, fraction: hit.fraction))
        CGAssociateMouseAndMouseCursorPosition(0)
        if !cursorHidden { CGDisplayHideCursor(CGMainDisplayID()); cursorHidden = true }
        send(.pointer, t.pointer(buttons: 0).payload)
        if foldExits, let runLoop {
            raw.onMove = { [weak self] dx, dy in self?.rawMove(dx: dx, dy: dy) }
            lastRaw = -Double.infinity
            raw.start(on: runLoop)
        }
        appLog.info("control: pointer entered the Fold (\(side.rawValue, privacy: .public) edge)\(self.raw.isRunning ? ", raw mouse" : "", privacy: .public)")
        onActiveChanged?(true)
    }

    /// Back to the Mac: at `fraction` along the edge it left from (nil: where it was waiting).
    private func leave(fraction: Double?) {
        guard let t = tracker else { return }
        raw.stop()
        lastFoldPosition = t.position
        if let send {
            if !keys.isEmpty || !mods.isEmpty { send(.hidReport, Data(count: 8)) }
            if buttons != 0 { send(.pointer, t.pointer(buttons: 0).payload) }
            send(.pointerLeave, Data())
        }
        tracker = nil
        buttons = 0
        keys = []
        push.reset()
        let side = t.side
        let f = fraction ?? Self.fraction(of: CGEvent(source: nil)?.location ?? .zero, along: entryDisplay, side: side)
        CGWarpMouseCursorPosition(ControlGeometry.edgePoint(display: entryDisplay, side: side, fraction: f, inset: 3))
        // Re-associating right after a warp also skips the short freeze macOS applies after warps.
        CGAssociateMouseAndMouseCursorPosition(1)
        if cursorHidden { CGDisplayShowCursor(CGMainDisplayID()); cursorHidden = false }
        appLog.info("control: pointer back on the Mac")
        onActiveChanged?(false)
    }

    /// Raw mouse counts (tap thread): sent as they are, in Fold pixels at Android's dpi/160 pixels per count,
    /// so the Fold's virtual mouse gets the same counts and only Android accelerates them.
    private func rawMove(dx: Int, dy: Int) {
        guard foldExits, var t = tracker, let send else { return }
        lastRaw = ProcessInfo.processInfo.systemUptime
        let d = t.track(dx: Double(dx), dy: Double(dy))
        tracker = t
        send(.pointerMove, ControlMove(buttons: buttons, dx: Float(d.dx), dy: Float(d.dy), side: t.side).payload)
    }

    /// Pointer on the Fold. True = the event is swallowed.
    private func onFold(_ type: CGEventType, _ event: CGEvent) -> Bool {
        guard var t = tracker, let send else {
            leave(fraction: nil)
            return false
        }
        switch type {
        case .mouseMoved, .leftMouseDragged, .rightMouseDragged, .otherMouseDragged:
            let dx = event.getDoubleValueField(.mouseEventDeltaX), dy = event.getDoubleValueField(.mouseEventDeltaY)
            if foldExits {
                // The Fold moves its own arrow and sends POINTER_EXIT at its edge. Raw mouse counts, when they
                // flow, replace these accelerated deltas (a trackpad, which has none, still comes this way).
                if raw.isRunning, ProcessInfo.processInfo.systemUptime - lastRaw < 0.25 { return true }
                let d = t.track(dx: dx, dy: dy)
                tracker = t
                guard d.dx != 0 || d.dy != 0 else { return true }
                send(.pointerMove, ControlMove(buttons: buttons, dx: Float(d.dx), dy: Float(d.dy), side: t.side).payload)
                return true
            }
            if let back = t.move(dx: dx, dy: dy) {
                leave(fraction: back)
                return true
            }
            tracker = t
            send(.pointer, t.pointer(buttons: buttons).payload)
        case .leftMouseDown, .leftMouseUp:
            buttons = type == .leftMouseDown ? buttons | ControlPointer.primary : buttons & ~ControlPointer.primary
            send(.pointer, t.pointer(buttons: buttons).payload)
        case .rightMouseDown, .rightMouseUp:
            send(.key, KeyPayload.make(down: type == .rightMouseDown, keycode: AndroidKey.back))
        case .otherMouseDown, .otherMouseUp:
            let n = event.getIntegerValueField(.mouseEventButtonNumber)
            send(.key, KeyPayload.make(down: type == .otherMouseDown, keycode: n == 2 ? AndroidKey.home : AndroidKey.back))
        case .scrollWheel:
            let continuous = event.getIntegerValueField(.scrollWheelEventIsContinuous) != 0
            // Same scale as the mirror window: trackpads report points, ~30 per notch; mice report lines.
            let dy = continuous ? event.getDoubleValueField(.scrollWheelEventPointDeltaAxis1) / 30
                : event.getDoubleValueField(.scrollWheelEventFixedPtDeltaAxis1)
            let dx = continuous ? event.getDoubleValueField(.scrollWheelEventPointDeltaAxis2) / 30
                : event.getDoubleValueField(.scrollWheelEventFixedPtDeltaAxis2)
            guard dx != 0 || dy != 0 else { return true }
            let p = t.pointer(buttons: buttons)
            send(.scroll, ScrollEvent(x: p.x, y: p.y, dx: Float(-dx), dy: Float(dy)).payload)
        case .keyDown:
            let code = UInt16(truncatingIfNeeded: event.getIntegerValueField(.keyboardEventKeycode))
            mods = Self.mods(event.flags)
            // Android repeats held keys itself.
            guard event.getIntegerValueField(.keyboardEventAutorepeat) == 0,
                  !keys.contains(where: { $0.code == code }) else { return true }
            guard let u = HidKeyboard.usageForMacKey[code], u <= HidKeyboard.maxUsage else { return true }
            keys.append((code, u))
            sendKeys()
        case .keyUp:
            let code = UInt16(truncatingIfNeeded: event.getIntegerValueField(.keyboardEventKeycode))
            mods = Self.mods(event.flags)
            // A key pressed before the pointer came over: let the Mac see it go up.
            guard let i = keys.firstIndex(where: { $0.code == code }) else { return false }
            keys.remove(at: i)
            sendKeys()
        case .flagsChanged:
            let m = Self.mods(event.flags)
            // Escape hatch: Control+Option+Command brings the pointer back whatever the Fold is doing.
            if m.isSuperset(of: [.control, .option, .command]) {
                mods = m
                leave(fraction: nil)
                return true
            }
            if m != mods { mods = m; sendKeys() }
        default:
            return false
        }
        return true
    }

    private func sendKeys() {
        send?(.hidReport, HidKeyboard.report(mods: mods, keys: keys.map(\.usage)))
    }

    // MARK: Helpers

    private enum AndroidKey {
        static let home: UInt32 = 3
        static let back: UInt32 = 4
    }

    static func mods(_ f: CGEventFlags) -> HidMods {
        var m: HidMods = []
        if f.contains(.maskShift) { m.insert(.shift) }
        if f.contains(.maskControl) { m.insert(.control) }
        if f.contains(.maskAlternate) { m.insert(.option) }
        if f.contains(.maskCommand) { m.insert(.command) }
        return m
    }

    static func displays() -> [CGRect] {
        var count: UInt32 = 0
        guard CGGetActiveDisplayList(0, nil, &count) == .success, count > 0 else { return [] }
        var ids = [CGDirectDisplayID](repeating: 0, count: Int(count))
        guard CGGetActiveDisplayList(count, &ids, &count) == .success else { return [] }
        return ids.prefix(Int(count)).map { CGDisplayBounds($0) }
    }

    private static func fraction(of p: CGPoint, along d: CGRect, side: ControlSide) -> Double {
        switch side {
        case .left, .right: return Double((p.y - d.minY) / max(1, d.height - 1))
        case .above, .below: return Double((p.x - d.minX) / max(1, d.width - 1))
        }
    }

    /// CGDisplayHideCursor only works for the active app unless the connection may set the cursor in
    /// the background (private CGS property, as used by Synergy-style tools). Without it the frozen Mac
    /// pointer stays visible at the edge, which is harmless.
    private static var askedForBackgroundCursor = false
    static func allowCursorHidingInBackground() {
        guard !askedForBackgroundCursor else { return }
        askedForBackgroundCursor = true
        typealias MainConnection = @convention(c) () -> Int32
        typealias SetProperty = @convention(c) (Int32, Int32, CFString, CFTypeRef) -> Int32
        let any = UnsafeMutableRawPointer(bitPattern: -2) // RTLD_DEFAULT
        guard let c = dlsym(any, "_CGSDefaultConnection") ?? dlsym(any, "CGSMainConnectionID"),
              let s = dlsym(any, "CGSSetConnectionProperty") else {
            appLog.info("control: cannot hide the pointer in the background")
            return
        }
        let conn = unsafeBitCast(c, to: MainConnection.self)()
        let err = unsafeBitCast(s, to: SetProperty.self)(conn, conn, "SetsCursorInBackground" as CFString, kCFBooleanTrue)
        if err != 0 { appLog.info("control: SetsCursorInBackground failed (\(err, privacy: .public))") }
    }
}
