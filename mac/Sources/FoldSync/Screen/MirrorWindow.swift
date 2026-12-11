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
    /// False when Fold Mirroring.app holds the Dock icon for this window (FoldSync stays a menu bar app).
    private let inDock: Bool

    init(title: String, dockIcon: NSImage? = nil, inDock: Bool = true) {
        self.dockIcon = dockIcon
        self.inDock = inDock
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
        window.center()
        if inDock {
            // FoldSync turns into a regular app while the window is open, so Cmd-Tab and the Dock reach it.
            DockPresence.show(.screenWindow, icon: dockIcon)
            DockPresence.activate()
        } else {
            // Fold Mirroring.app is in the Dock and Cmd-Tab and forwards its activation here.
            NSApp.activate(ignoringOtherApps: true)
        }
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
        view.keyboard.releaseAll()
        window.close()
    }

    /// The Fold offers a HID keyboard for this session (HELLO `"kbd":"hid"`).
    func setHidKeyboard(_ on: Bool) { view.keyboard.hid = on }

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
        addSubview(markedLabel)
        NSLayoutConstraint.activate([
            markedLabel.centerXAnchor.constraint(equalTo: centerXAnchor),
            markedLabel.bottomAnchor.constraint(equalTo: bottomAnchor, constant: -16),
        ])
        keyboard.send = { [weak self] t, p in self?.onInput?(t, p) }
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
    override func rightMouseDown(with event: NSEvent) { keyboard.androidKey(AndroidKey.back, down: true) }
    override func rightMouseUp(with event: NSEvent) { keyboard.androidKey(AndroidKey.back, down: false) }
    override func otherMouseDown(with event: NSEvent) { keyboard.androidKey(AndroidKey.home, down: true) }
    override func otherMouseUp(with event: NSEvent) { keyboard.androidKey(AndroidKey.home, down: false) }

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

    // MARK: Keyboard (MirrorKeyboard.swift)

    /// Keyboard state; `hid` is set from the Fold's HELLO.
    let keyboard = MirrorKeyboard()
    /// What the Mac's input method is composing (Telex, dead keys), shown over the bottom of the video.
    let markedLabel: NSTextField = {
        let l = NSTextField(labelWithString: "")
        l.font = .systemFont(ofSize: 15, weight: .medium)
        l.textColor = .white
        l.backgroundColor = NSColor.black.withAlphaComponent(0.65)
        l.drawsBackground = true
        l.isHidden = true
        l.translatesAutoresizingMaskIntoConstraints = false
        return l
    }()
}
