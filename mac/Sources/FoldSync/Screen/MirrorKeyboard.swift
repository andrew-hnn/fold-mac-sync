import AppKit
import FoldSyncCore

/// Keyboard for mirror and app windows (docs/protocol.md "Keyboard").
///
/// With a Fold that offers a HID keyboard (`hid`), keys go as HID reports, so Android sees a real
/// hardware keyboard. Keys that make text go through the Mac's input method first (NSTextInputClient on
/// MirrorView), so Vietnamese Telex, dead keys and other input sources work: the committed text is typed
/// as key taps when it is plain ASCII, else sent as TEXT, which the Fold pastes. Without a HID keyboard
/// (older Fold build) keys go as Android KEY events, as before.
final class MirrorKeyboard {
    var hid = false
    var send: ((ScreenProto.FrameType, Data) -> Void)?

    private var mods: HidMods = []
    /// Raw keys held now: mac key code -> HID usage, in press order.
    private var pressed: [(code: UInt16, usage: UInt8)] = []
    /// Legacy: raw keys held now (mac key code -> Android keycode + meta) so key up matches key down.
    private var legacyPressed: [UInt16: (UInt32, UInt32)] = [:]

    /// The key event being passed through the input method, for doCommand(by:).
    var currentEvent: NSEvent?

    static func mods(_ flags: NSEvent.ModifierFlags) -> HidMods {
        var m: HidMods = []
        if flags.contains(.shift) { m.insert(.shift) }
        if flags.contains(.control) { m.insert(.control) }
        if flags.contains(.option) { m.insert(.option) }
        if flags.contains(.command) { m.insert(.command) }
        return m
    }

    // MARK: Raw keys

    func flagsChanged(_ event: NSEvent) {
        let m = Self.mods(event.modifierFlags)
        guard m != mods else { return }
        mods = m
        if hid { sendState() }
    }

    /// Key down for a key that doesn't go through the input method (Return, arrows, Ctrl+key...).
    func press(_ event: NSEvent) {
        mods = Self.mods(event.modifierFlags)
        if hid {
            guard let u = HidKeyboard.usageForMacKey[event.keyCode], u <= HidKeyboard.maxUsage else { return }
            // Android repeats held keys itself.
            if pressed.contains(where: { $0.code == event.keyCode }) { return }
            pressed.append((event.keyCode, u))
            sendState()
        } else {
            guard legacyPressed[event.keyCode] == nil || event.isARepeat, let (code, meta) = Self.legacy(event) else { return }
            legacyPressed[event.keyCode] = (code, meta)
            androidKey(code, down: true, meta: meta)
        }
    }

    /// Key up; ignored for keys that went through the input method.
    func release(_ event: NSEvent) {
        mods = Self.mods(event.modifierFlags)
        if hid {
            guard let i = pressed.firstIndex(where: { $0.code == event.keyCode }) else { return }
            pressed.remove(at: i)
            sendState()
        } else if let (code, meta) = legacyPressed.removeValue(forKey: event.keyCode) {
            androidKey(code, down: false, meta: meta)
        }
    }

    /// Press and release at once: Command shortcuts (macOS sends no key up while Command is held) and
    /// keys the input method passed back as commands.
    func tap(_ event: NSEvent) {
        mods = Self.mods(event.modifierFlags)
        if hid {
            guard let u = HidKeyboard.usageForMacKey[event.keyCode], u <= HidKeyboard.maxUsage else { return }
            send?(.hidReport, HidKeyboard.report(mods: mods, keys: pressed.map(\.usage) + [u]))
            sendState()
        } else if let (code, meta) = Self.legacy(event) {
            androidKey(code, down: true, meta: meta)
            androidKey(code, down: false, meta: meta)
        }
    }

    /// Lets go of everything (window lost focus, session ending).
    func releaseAll() {
        let had = !pressed.isEmpty || !mods.isEmpty
        pressed.removeAll()
        mods = []
        if hid && had { sendState() }
        for (_, (code, meta)) in legacyPressed { androidKey(code, down: false, meta: meta) }
        legacyPressed.removeAll()
    }

    private func sendState() {
        send?(.hidReport, HidKeyboard.report(mods: mods, keys: pressed.map(\.usage)))
    }

    // MARK: Text from the input method

    func insert(_ text: String) {
        guard !text.isEmpty else { return }
        if hid, let taps = HidKeyboard.taps(for: text) {
            for r in taps { send?(.hidReport, r) }
            sendState()
        } else {
            send?(.text, Data(text.utf8))
        }
    }

    /// Android key event (mouse buttons map to Back and Home; legacy keyboard).
    func androidKey(_ code: UInt32, down: Bool, meta: UInt32 = 0) {
        send?(.key, KeyPayload.make(down: down, keycode: code, meta: meta))
    }

    /// Legacy mapping (no HID keyboard on the Fold): Android keycode and meta state for a raw key.
    private static func legacy(_ event: NSEvent) -> (UInt32, UInt32)? {
        let flags = event.modifierFlags
        var meta: UInt32 = 0
        if flags.contains(.shift) { meta |= AndroidKey.metaShift }
        if flags.contains(.control) { meta |= AndroidKey.metaCtrl }
        if flags.contains(.option) { meta |= AndroidKey.metaAlt }
        if flags.contains(.command), let c = event.charactersIgnoringModifiers?.lowercased() {
            switch c {
            case "c": return (AndroidKey.copy, meta)
            case "x": return (AndroidKey.cut, meta)
            case "v": return (AndroidKey.paste, meta)
            case "a", "z": return AndroidKey.letter(c).map { ($0, meta | AndroidKey.metaCtrl) }
            default: return nil
            }
        }
        if let code = AndroidKey.special[event.keyCode] { return (code, meta) }
        if flags.contains(.control), let c = event.charactersIgnoringModifiers?.lowercased(), let code = AndroidKey.letter(c) {
            return (code, meta)
        }
        return nil
    }
}

// MARK: - MirrorView key handling and NSTextInputClient

extension MirrorView: NSTextInputClient {
    /// Command shortcuts that stay on the Mac (quit, hide, minimise, close window, cycle windows, settings).
    private static let macCommandKeys: Set<String> = ["q", "h", "m", "w", "`", ","]

    override func keyDown(with event: NSEvent) {
        let composing = hasMarkedText()
        if !composing, event.modifierFlags.contains(.control) || HidKeyboard.isRawKey(event.keyCode) {
            keyboard.press(event)
            return
        }
        keyboard.currentEvent = event
        interpretKeyEvents([event])
        keyboard.currentEvent = nil
    }

    override func keyUp(with event: NSEvent) { keyboard.release(event) }

    override func flagsChanged(with event: NSEvent) { keyboard.flagsChanged(event) }

    override func performKeyEquivalent(with event: NSEvent) -> Bool {
        guard window?.firstResponder === self, event.type == .keyDown, event.modifierFlags.contains(.command),
              let c = event.charactersIgnoringModifiers?.lowercased(), !Self.macCommandKeys.contains(c)
        else { return super.performKeyEquivalent(with: event) }
        if !keyboard.hid, !["c", "x", "v", "a", "z"].contains(c) { return super.performKeyEquivalent(with: event) }
        keyboard.tap(event)
        return true
    }

    override func viewDidMoveToWindow() {
        super.viewDidMoveToWindow()
        NotificationCenter.default.removeObserver(self, name: NSWindow.didResignKeyNotification, object: nil)
        guard let window else { return }
        NotificationCenter.default.addObserver(forName: NSWindow.didResignKeyNotification, object: window, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.keyboard.releaseAll()
                self?.unmarkText()
                self?.inputContext?.discardMarkedText()
            }
        }
    }

    // NSTextInputClient

    func insertText(_ string: Any, replacementRange: NSRange) {
        setMarked("")
        keyboard.insert(Self.plain(string))
    }

    override func doCommand(by selector: Selector) {
        // The input method didn't turn the key into text (e.g. Return after composing): send the key itself.
        if let e = keyboard.currentEvent { keyboard.tap(e) }
    }

    func setMarkedText(_ string: Any, selectedRange: NSRange, replacementRange: NSRange) {
        setMarked(Self.plain(string))
    }

    func unmarkText() { setMarked("") }

    func selectedRange() -> NSRange { NSRange(location: markedLabel.stringValue.utf16.count, length: 0) }

    func markedRange() -> NSRange {
        hasMarkedText() ? NSRange(location: 0, length: markedLabel.stringValue.utf16.count) : NSRange(location: NSNotFound, length: 0)
    }

    func hasMarkedText() -> Bool { !markedLabel.isHidden }

    func attributedSubstring(forProposedRange range: NSRange, actualRange: NSRangePointer?) -> NSAttributedString? { nil }

    func validAttributesForMarkedText() -> [NSAttributedString.Key] { [] }

    func firstRect(forCharacterRange range: NSRange, actualRange: NSRangePointer?) -> NSRect {
        // Candidate windows sit by the composing label (or the bottom centre of the window).
        let r = markedLabel.isHidden ? NSRect(x: bounds.midX, y: 16, width: 1, height: 20) : markedLabel.frame
        return window?.convertToScreen(convert(r, to: nil)) ?? .zero
    }

    func characterIndex(for point: NSPoint) -> Int { NSNotFound }

    private func setMarked(_ s: String) {
        markedLabel.stringValue = s.isEmpty ? "" : " \(s) "
        markedLabel.isHidden = s.isEmpty
    }

    private static func plain(_ string: Any) -> String {
        (string as? NSAttributedString)?.string ?? (string as? String) ?? ""
    }
}

/// Android KeyEvent constants (mouse buttons, and the keyboard for Folds without a HID keyboard).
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
