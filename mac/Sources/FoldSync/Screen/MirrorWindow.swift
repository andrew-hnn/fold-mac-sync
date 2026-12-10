import AppKit
import AVFoundation
import CoreMedia
import FoldSyncCore

/// Mirror mode: a window showing the Fold's screen, decoding H.264 through
/// AVSampleBufferDisplayLayer, and sending mouse, wheel and keyboard input back.
/// Left button = touch, right button = Back, middle button = Home, Esc = Back.
@MainActor
final class MirrorWindowController: NSObject, NSWindowDelegate {
    /// Input to send to the Fold (frame type + payload). Called on main.
    var onInput: ((ScreenProto.FrameType, Data) -> Void)?
    /// The user closed the window.
    var onClose: (() -> Void)?

    private let window: NSWindow
    private let view: MirrorView
    private var closingFromCode = false
    /// Decoding/display layer, usable from the network queue.
    nonisolated let sink = VideoSink()

    /// Dock and Cmd-Tab icon while this window is open (nil = FoldSync's icon).
    private let dockIcon: NSImage?

    init(title: String, dockIcon: NSImage? = nil) {
        self.dockIcon = dockIcon
        view = MirrorView(frame: NSRect(x: 0, y: 0, width: 420, height: 380), displayLayer: sink.layer)
        window = NSWindow(contentRect: view.frame, styleMask: [.titled, .closable, .miniaturizable, .resizable],
                          backing: .buffered, defer: false)
        super.init()
        window.title = title
        // A real app window: listed in the Window menu, Mission Control and Cmd-` cycling, can go full screen.
        window.collectionBehavior = [.managed, .participatesInCycle, .fullScreenPrimary]
        window.tabbingMode = .disallowed
        window.isExcludedFromWindowsMenu = false
        if let dockIcon { window.miniwindowImage = dockIcon }
        window.contentView = view
        window.isReleasedWhenClosed = false
        window.delegate = self
        window.backgroundColor = .black
        view.onInput = { [weak self] t, p in self?.onInput?(t, p) }
    }

    func show() {
        // FoldSync turns into a regular app while the window is open, so Cmd-Tab and the Dock reach it.
        DockPresence.show(.screenWindow, icon: dockIcon)
        window.center()
        DockPresence.activate()
        window.makeKeyAndOrderFront(nil)
        window.makeFirstResponder(view)
    }

    /// Dock click or reopen: un-minimize and bring the window to the front.
    func bringToFront() {
        if window.isMiniaturized { window.deminiaturize(nil) }
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
        window.makeFirstResponder(view)
    }

    var isKeyWindow: Bool { window.isKeyWindow }

    func close() {
        closingFromCode = true
        window.close()
    }

    /// New stream size: keep the window's aspect, fit within 85% of the screen height.
    func setVideoSize(width: Int, height: Int) {
        guard width > 0, height > 0 else { return }
        view.videoSize = CGSize(width: width, height: height)
        window.contentAspectRatio = NSSize(width: width, height: height)
        let visible = (window.screen ?? NSScreen.main)?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1440, height: 900)
        let h = min(visible.height * 0.85, CGFloat(height) / 2)
        let w = h * CGFloat(width) / CGFloat(height)
        var frame = window.frameRect(forContentRect: NSRect(x: 0, y: 0, width: w, height: h))
        frame.origin = NSPoint(x: window.frame.midX - frame.width / 2, y: window.frame.maxY - frame.height)
        window.setFrame(frame, display: true, animate: false)
    }


    func windowWillClose(_ notification: Notification) {
        DockPresence.hide(.screenWindow)
        if !closingFromCode { onClose?() }
    }
}

/// Owns the AVSampleBufferDisplayLayer; enqueueing is thread-safe.
final class VideoSink: @unchecked Sendable {
    let layer = AVSampleBufferDisplayLayer()
    /// Set by `enablePacing()`: frames carry host-clock show times instead of "display immediately".
    private(set) var paced = false

    /// Smooth playback: the layer shows each frame at its presentation time on the host clock.
    /// Call before the first frame.
    func enablePacing() {
        var tb: CMTimebase?
        guard CMTimebaseCreateWithSourceClock(allocator: kCFAllocatorDefault, sourceClock: CMClockGetHostTimeClock(),
                                              timebaseOut: &tb) == noErr, let tb else { return }
        CMTimebaseSetTime(tb, time: CMClockGetTime(CMClockGetHostTimeClock()))
        CMTimebaseSetRate(tb, rate: 1)
        layer.controlTimebase = tb
        paced = true
    }

    /// Host clock, microseconds (the clock of the paced show times).
    static func hostNowUs() -> Int64 {
        let t = CMClockGetTime(CMClockGetHostTimeClock())
        return Int64(CMTimeGetSeconds(t) * 1_000_000)
    }

    /// Any thread. Returns false if the layer had failed and was reset (the caller asks for a key frame).
    func enqueue(_ sb: CMSampleBuffer) -> Bool {
        if layer.status == .failed {
            layer.flush()
            return false
        }
        layer.enqueue(sb)
        return true
    }
}

final class MirrorView: NSView {
    var onInput: ((ScreenProto.FrameType, Data) -> Void)?
    var videoSize = CGSize(width: 1, height: 1)
    private let displayLayer: AVSampleBufferDisplayLayer

    init(frame: NSRect, displayLayer: AVSampleBufferDisplayLayer) {
        self.displayLayer = displayLayer
        super.init(frame: frame)
        wantsLayer = true
        layer = CALayer()
        layer?.backgroundColor = NSColor.black.cgColor
        displayLayer.videoGravity = .resizeAspect
        displayLayer.frame = bounds
        layer?.addSublayer(displayLayer)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layout() {
        super.layout()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        displayLayer.frame = bounds
        CATransaction.commit()
    }

    override var acceptsFirstResponder: Bool { true }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }

    // MARK: Mouse

    private func normalized(_ event: NSEvent) -> (Float, Float) {
        let p = convert(event.locationInWindow, from: nil)
        let rect = AVMakeRect(aspectRatio: videoSize, insideRect: bounds)
        let x = (p.x - rect.minX) / max(rect.width, 1)
        let y = 1 - (p.y - rect.minY) / max(rect.height, 1) // NSView is not flipped
        return (Float(min(max(x, 0), 1)), Float(min(max(y, 0), 1)))
    }

    private func touch(_ a: ScreenProto.TouchAction, _ event: NSEvent) {
        let (x, y) = normalized(event)
        onInput?(.touch, TouchEvent(action: a, x: x, y: y).payload)
    }

    override func mouseDown(with event: NSEvent) { touch(.down, event) }
    override func mouseDragged(with event: NSEvent) { touch(.move, event) }
    override func mouseUp(with event: NSEvent) { touch(.up, event) }
    override func rightMouseDown(with event: NSEvent) { key(AndroidKey.back, down: true) }
    override func rightMouseUp(with event: NSEvent) { key(AndroidKey.back, down: false) }
    override func otherMouseDown(with event: NSEvent) { key(AndroidKey.home, down: true) }
    override func otherMouseUp(with event: NSEvent) { key(AndroidKey.home, down: false) }

    override func scrollWheel(with event: NSEvent) {
        let (x, y) = normalized(event)
        // Trackpads report pixels; a notch is ~30 px. Both deltas already follow "natural scrolling":
        // positive Y = content moves down = Android wheel up; positive X = content moves right = wheel left.
        let scale: CGFloat = event.hasPreciseScrollingDeltas ? 30 : 1
        let dy = Float(event.scrollingDeltaY / scale)
        let dx = Float(-event.scrollingDeltaX / scale)
        guard dx != 0 || dy != 0 else { return }
        onInput?(.scroll, ScrollEvent(x: x, y: y, dx: dx, dy: dy).payload)
    }

    // MARK: Keyboard

    private func key(_ code: UInt32, down: Bool, meta: UInt32 = 0) {
        onInput?(.key, KeyPayload.make(down: down, keycode: code, meta: meta))
    }

    override func keyDown(with event: NSEvent) { handleKey(event, down: true) }
    override func keyUp(with event: NSEvent) { handleKey(event, down: false) }

    override func performKeyEquivalent(with event: NSEvent) -> Bool {
        // Cmd+C/X/V/A go to the Fold (copy/cut/paste/select all) while this view has focus.
        guard window?.firstResponder === self, event.modifierFlags.contains(.command),
              let c = event.charactersIgnoringModifiers?.lowercased(), ["c", "x", "v", "a", "z"].contains(c),
              event.type == .keyDown else { return super.performKeyEquivalent(with: event) }
        handleKey(event, down: true)
        handleKey(event, down: false)
        return true
    }

    private func handleKey(_ event: NSEvent, down: Bool) {
        let flags = event.modifierFlags
        var meta: UInt32 = 0
        if flags.contains(.shift) { meta |= AndroidKey.metaShift }
        if flags.contains(.control) { meta |= AndroidKey.metaCtrl }
        if flags.contains(.option) { meta |= AndroidKey.metaAlt }

        if flags.contains(.command), let c = event.charactersIgnoringModifiers?.lowercased() {
            let code: UInt32?
            switch c {
            case "c": code = AndroidKey.copy
            case "x": code = AndroidKey.cut
            case "v": code = AndroidKey.paste
            case "a": code = AndroidKey.letter("a"); meta |= AndroidKey.metaCtrl
            case "z": code = AndroidKey.letter("z"); meta |= AndroidKey.metaCtrl
            default: code = nil
            }
            if let code { key(code, down: down, meta: meta) }
            return
        }
        if let code = AndroidKey.special[event.keyCode] {
            key(code, down: down, meta: meta)
            return
        }
        if flags.contains(.control), let c = event.charactersIgnoringModifiers?.lowercased(), let code = AndroidKey.letter(c) {
            key(code, down: down, meta: meta)
            return
        }
        // Printable text: typed on key down only.
        if down, let s = event.characters, !s.isEmpty, s.unicodeScalars.allSatisfy({ $0.value >= 0x20 && $0.value != 0x7F && !(0xF700...0xF8FF).contains($0.value) }) {
            onInput?(.text, Data(s.utf8))
        }
    }
}

/// Android KeyEvent constants used by mirror mode.
enum AndroidKey {
    static let home: UInt32 = 3
    static let back: UInt32 = 4
    static let cut: UInt32 = 277
    static let copy: UInt32 = 278
    static let paste: UInt32 = 279
    static let metaShift: UInt32 = 0x1 | 0x40
    static let metaAlt: UInt32 = 0x2 | 0x10
    static let metaCtrl: UInt32 = 0x1000 | 0x2000

    /// KEYCODE_A = 29 ... KEYCODE_Z = 54
    static func letter(_ s: String) -> UInt32? {
        guard s.count == 1, let v = s.unicodeScalars.first?.value, (97...122).contains(v) else { return nil }
        return 29 + (v - 97)
    }

    /// macOS virtual key code -> Android keycode.
    static let special: [UInt16: UInt32] = [
        36: 66,   // return -> ENTER
        76: 66,   // keypad enter
        51: 67,   // delete -> DEL
        117: 112, // forward delete -> FORWARD_DEL
        48: 61,   // tab
        53: 4,    // esc -> BACK
        123: 21, 124: 22, 125: 20, 126: 19, // arrows
        115: 122, 119: 123, // home, end -> MOVE_HOME, MOVE_END
        116: 92, 121: 93,   // page up/down
    ]
}
