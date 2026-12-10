import Foundation

/// Mirror/app mode keyboard (docs/protocol.md "Keyboard"): the Fold creates a virtual USB-style boot
/// keyboard (UHID) for the session, and the Mac sends 8-byte HID input reports, so Android treats the
/// Mac's keyboard as a real hardware keyboard (shortcuts, no on-screen keyboard). Text that the Mac's input
/// method composes (Vietnamese Telex, dead keys) is sent as TEXT instead: ASCII is typed as key taps,
/// anything else is pasted by the Fold. Foundation only, so it can be unit tested.
public struct HidMods: OptionSet, Sendable, Hashable {
    public let rawValue: UInt8
    public init(rawValue: UInt8) { self.rawValue = rawValue }
    public static let shift = HidMods(rawValue: 1 << 0)
    public static let control = HidMods(rawValue: 1 << 1)
    public static let option = HidMods(rawValue: 1 << 2)
    public static let command = HidMods(rawValue: 1 << 3)
}

public enum HidKeyboard {
    // HID modifier byte bits (left-hand keys).
    static let lCtrl: UInt8 = 0x01
    static let lShift: UInt8 = 0x02
    static let lAlt: UInt8 = 0x04

    static let left: UInt8 = 0x50, right: UInt8 = 0x4F, down: UInt8 = 0x51, up: UInt8 = 0x52
    static let backspace: UInt8 = 0x2A, forwardDelete: UInt8 = 0x4C
    static let home: UInt8 = 0x4A, end: UInt8 = 0x4D

    /// Usages the Fold's report descriptor allows (0..0x65).
    public static let maxUsage: UInt8 = 0x65

    /// macOS virtual key code (kVK_*, ANSI positions) -> HID keyboard usage (page 7).
    public static let usageForMacKey: [UInt16: UInt8] = [
        0x00: 0x04, 0x01: 0x16, 0x02: 0x07, 0x03: 0x09, 0x04: 0x0B, 0x05: 0x0A, 0x06: 0x1D, 0x07: 0x1B,
        0x08: 0x06, 0x09: 0x19, 0x0A: 0x64, 0x0B: 0x05, 0x0C: 0x14, 0x0D: 0x1A, 0x0E: 0x08, 0x0F: 0x15,
        0x10: 0x1C, 0x11: 0x17, 0x12: 0x1E, 0x13: 0x1F, 0x14: 0x20, 0x15: 0x21, 0x16: 0x23, 0x17: 0x22,
        0x18: 0x2E, 0x19: 0x26, 0x1A: 0x24, 0x1B: 0x2D, 0x1C: 0x25, 0x1D: 0x27, 0x1E: 0x30, 0x1F: 0x12,
        0x20: 0x18, 0x21: 0x2F, 0x22: 0x0C, 0x23: 0x13, 0x24: 0x28, 0x25: 0x0F, 0x26: 0x0D, 0x27: 0x34,
        0x28: 0x0E, 0x29: 0x33, 0x2A: 0x31, 0x2B: 0x36, 0x2C: 0x38, 0x2D: 0x11, 0x2E: 0x10, 0x2F: 0x37,
        0x30: 0x2B, 0x31: 0x2C, 0x32: 0x35, 0x33: 0x2A, 0x35: 0x29,
        // keypad
        0x41: 0x63, 0x43: 0x55, 0x45: 0x57, 0x47: 0x53, 0x4B: 0x54, 0x4C: 0x58, 0x4E: 0x56,
        0x52: 0x62, 0x53: 0x59, 0x54: 0x5A, 0x55: 0x5B, 0x56: 0x5C, 0x57: 0x5D, 0x58: 0x5E, 0x59: 0x5F,
        0x5B: 0x60, 0x5C: 0x61,
        // function keys
        0x7A: 0x3A, 0x78: 0x3B, 0x63: 0x3C, 0x76: 0x3D, 0x60: 0x3E, 0x61: 0x3F, 0x62: 0x40, 0x64: 0x41,
        0x65: 0x42, 0x6D: 0x43, 0x67: 0x44, 0x6F: 0x45,
        // navigation
        0x72: 0x49, 0x73: 0x4A, 0x74: 0x4B, 0x75: 0x4C, 0x77: 0x4D, 0x79: 0x4E,
        0x7B: 0x50, 0x7C: 0x4F, 0x7D: 0x51, 0x7E: 0x52,
    ]

    /// Keys that never produce text: sent as raw key presses (not through the Mac's input method) unless
    /// the input method is composing. Return, Tab, Delete, Esc, F-keys, arrows and the navigation block.
    public static func isRawKey(_ macKeyCode: UInt16) -> Bool {
        guard let u = usageForMacKey[macKeyCode] else { return false }
        return u == 0x28 || u == 0x58 || u == 0x2B || u == 0x2A || u == 0x29 || (0x3A...0x45).contains(u) || (0x49...0x52).contains(u)
    }

    /// US layout: printable ASCII (plus newline and tab) -> (usage, needs shift).
    public static func usage(for ch: Character) -> (usage: UInt8, shift: Bool)? {
        guard let a = ch.asciiValue else { return nil }
        switch a {
        case 0x61...0x7A: return (0x04 + (a - 0x61), false)
        case 0x41...0x5A: return (0x04 + (a - 0x41), true)
        case 0x31...0x39: return (0x1E + (a - 0x31), false)
        case 0x30: return (0x27, false)
        case 0x0A, 0x0D: return (0x28, false)
        case 0x09: return (0x2B, false)
        case 0x20: return (0x2C, false)
        default: break
        }
        let table: [Character: (UInt8, Bool)] = [
            "!": (0x1E, true), "@": (0x1F, true), "#": (0x20, true), "$": (0x21, true), "%": (0x22, true),
            "^": (0x23, true), "&": (0x24, true), "*": (0x25, true), "(": (0x26, true), ")": (0x27, true),
            "-": (0x2D, false), "_": (0x2D, true), "=": (0x2E, false), "+": (0x2E, true),
            "[": (0x2F, false), "{": (0x2F, true), "]": (0x30, false), "}": (0x30, true),
            "\\": (0x31, false), "|": (0x31, true), ";": (0x33, false), ":": (0x33, true),
            "'": (0x34, false), "\"": (0x34, true), "`": (0x35, false), "~": (0x35, true),
            ",": (0x36, false), "<": (0x36, true), ".": (0x37, false), ">": (0x37, true),
            "/": (0x38, false), "?": (0x38, true),
        ]
        return table[ch].map { ($0.0, $0.1) }
    }

    /// The 8-byte boot keyboard report `[mods][0][k1..k6]` for the Mac's modifiers and pressed usages.
    /// Mapping: Shift = Shift, Command and Control = Ctrl (Android's copy/paste/undo/tab shortcuts),
    /// Option = Alt. Mac text navigation is translated when one key is down: Option+arrow/Delete =
    /// Ctrl+arrow/Delete (by word), Command+Left/Right = Home/End, Command+Up/Down = Ctrl+Home/End.
    public static func report(mods: HidMods, keys: [UInt8]) -> Data {
        var bits: UInt8 = 0
        if mods.contains(.shift) { bits |= lShift }
        if mods.contains(.option) { bits |= lAlt }
        if mods.contains(.command) || mods.contains(.control) { bits |= lCtrl }
        var keys = keys
        if keys.count == 1 {
            let k = keys[0]
            let arrows: Set<UInt8> = [left, right, up, down]
            if mods.contains(.command) {
                switch k {
                case left, right:
                    keys[0] = k == left ? home : end
                    if !mods.contains(.control) { bits &= ~lCtrl }
                case up, down:
                    keys[0] = k == up ? home : end
                default: break
                }
            } else if mods.contains(.option), arrows.contains(k) || k == backspace || k == forwardDelete {
                bits = (bits & ~lAlt) | lCtrl
            }
        }
        var d = Data([bits, 0])
        for k in keys.prefix(6) { d.append(k) }
        while d.count < 8 { d.append(0) }
        return d
    }

    /// Reports that type [text] as key taps (press, release per character, Shift as needed), or nil when
    /// any character has no US key (send the text as TEXT then).
    public static func taps(for text: String) -> [Data]? {
        var out: [Data] = []
        for ch in text {
            guard let (u, shift) = usage(for: ch) else { return nil }
            out.append(Data([shift ? lShift : 0, 0, u, 0, 0, 0, 0, 0]))
            out.append(Data(repeating: 0, count: 8))
        }
        return out
    }
}
