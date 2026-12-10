import Foundation

/// Which modes extend mode's virtual display gets. Pure logic, measured rules of macOS 27's private
/// CGVirtualDisplay (see VirtualDisplay.swift):
/// - Text is the Fold's normal size with a HiDPI mode of (w/2 x h/2) points at w x h pixels.
/// - macOS will not use a mode narrower than 528 points (484 x 1188 for the 968 x 2376 cover screen was
///   refused, so it fell back to 1x and tiny text). Such sizes get the smallest HiDPI mode with the
///   same aspect at least `minPoints` wide; the stream is scaled to the Fold's pixels.
/// - macOS only uses the modes that have the orientation of the first mode and are at least as long
///   for their width (a 928 x 1080 first mode allows 540 x 1326, not the other way round). Modes are
///   therefore listed squarest first. One display can then switch between every portrait size (inner
///   screen <-> cover screen) without being removed and re-added, which is what makes the Mac's own
///   screen redraw; a rotation needs a new display.
public struct VirtualDisplayPlan: Equatable {
    public static let minPoints = 540

    public struct Mode: Equatable {
        public let points: (w: Int, h: Int)
        public var pixels: (w: Int, h: Int) { (points.w * 2, points.h * 2) }
        public static func == (a: Mode, b: Mode) -> Bool { a.points == b.points }
    }

    /// The Fold's sizes in pixels, the current one first.
    public let sizes: [(w: Int, h: Int)]
    public let modes: [Mode]
    public let maxPixels: (w: Int, h: Int)
    /// Display identity (with a fixed vendor/product): one per orientation, so macOS remembers the
    /// display's arrangement (not mirrored, placed beside the Mac's screen) after the first time.
    public let serial: UInt32

    public static func == (a: Self, b: Self) -> Bool {
        a.modes == b.modes && a.maxPixels == b.maxPixels && a.serial == b.serial
            && a.sizes.map { [$0.w, $0.h] } == b.sizes.map { [$0.w, $0.h] }
    }

    public static func portrait(_ w: Int, _ h: Int) -> Bool { h >= w }

    /// HiDPI mode (points) for a Fold screen of w x h pixels.
    public static func mode(_ w: Int, _ h: Int) -> Mode {
        var pw = w / 2, ph = h / 2
        let short = min(pw, ph)
        if short < minPoints {
            let s = Double(minPoints) / Double(short)
            pw = Int((Double(pw) * s).rounded(.up))
            ph = Int((Double(ph) * s).rounded(.up))
        }
        return Mode(points: (pw, ph))
    }

    /// `current` is the size to show first; `others` (sizes seen before) are added when they have the same orientation.
    public init(current: (w: Int, h: Int), others: [(w: Int, h: Int)] = []) {
        let p = Self.portrait(current.w, current.h)
        var sizes = [current]
        for o in others where Self.portrait(o.w, o.h) == p && !sizes.contains(where: { $0 == o }) && sizes.count < 4 {
            sizes.append(o)
        }
        self.sizes = sizes
        var modes: [Mode] = []
        for s in sizes {
            let m = Self.mode(s.w, s.h)
            if !modes.contains(m) { modes.append(m) }
        }
        func elongation(_ m: Mode) -> Double { Double(max(m.points.w, m.points.h)) / Double(min(m.points.w, m.points.h)) }
        self.modes = modes.enumerated().sorted {
            elongation($0.element) != elongation($1.element) ? elongation($0.element) < elongation($1.element) : $0.offset < $1.offset
        }.map(\.element)
        maxPixels = (modes.map { $0.pixels.w }.max()!, modes.map { $0.pixels.h }.max()!)
        serial = p ? 0xF01D_0001 : 0xF01D_0002
    }

    /// The mode for a size, if this display has it.
    public func mode(for w: Int, _ h: Int) -> Mode? {
        guard sizes.contains(where: { $0 == (w, h) }) else { return nil }
        return Self.mode(w, h)
    }
}
