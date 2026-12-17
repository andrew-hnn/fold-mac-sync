import CoreGraphics
import Foundation

/// Universal Control (docs/protocol.md "Universal Control"): geometry and pointer state, kept free of
/// AppKit so it can be unit tested. Rects and points are in global display coordinates with y down
/// (CGDisplayBounds, CGEvent.location).

/// Which side of the Mac's screens the Fold sits on.
public enum ControlSide: String, CaseIterable, Sendable {
    case left, right, above, below

    /// How far a Mac mouse delta moves towards this side (positive = towards the Fold).
    public func towards(dx: Double, dy: Double) -> Double {
        switch self {
        case .right: return dx
        case .left: return -dx
        case .above: return -dy
        case .below: return dy
        }
    }
}

/// POINTER payload: `[buttons u8: bit0 primary][x f32][y f32]`, x and y in 0..1 of the Fold's display.
public struct ControlPointer: Equatable, Sendable {
    public static let primary: UInt8 = 1

    public var buttons: UInt8
    public var x: Float
    public var y: Float

    public init(buttons: UInt8, x: Float, y: Float) { self.buttons = buttons; self.x = x; self.y = y }

    public var payload: Data {
        var d = Data([buttons])
        d.appendBE(x.bitPattern); d.appendBE(y.bitPattern)
        return d
    }

    public init?(payload p: Data) {
        let b = [UInt8](p)
        guard b.count >= 9 else { return nil }
        buttons = b[0]
        x = Float(bitPattern: b.readBE32(1)); y = Float(bitPattern: b.readBE32(5))
        guard x.isFinite, y.isFinite else { return nil }
    }
}

/// A Mac mouse move for a Fold that decides when the pointer goes back (HELLO `"exit":"fold"`): Fold pixels
/// before Android's acceleration, and where the Fold sits next to the Mac (0 left, 1 right, 2 above, 3 below).
public struct ControlMove: Equatable, Sendable {
    public var buttons: UInt8
    public var dx: Float
    public var dy: Float
    public var side: ControlSide

    public init(buttons: UInt8, dx: Float, dy: Float, side: ControlSide) {
        self.buttons = buttons; self.dx = dx; self.dy = dy; self.side = side
    }

    public var payload: Data {
        var d = Data([buttons])
        d.appendBE(dx.bitPattern); d.appendBE(dy.bitPattern)
        d.append(UInt8(ControlSide.allCases.firstIndex(of: side) ?? 0))
        return d
    }

    /// POINTER_EXIT's fraction along the edge, or nil.
    public static func exitFraction(_ p: Data) -> Double? {
        let b = [UInt8](p)
        guard b.count >= 4 else { return nil }
        let f = Float(bitPattern: b.readBE32(0))
        return f.isFinite ? min(1, max(0, Double(f))) : nil
    }
}

public enum ControlGeometry {
    /// A fixed placement uses its configured edge. Automatic placement looks at the outer
    /// horizontal edges, including when the Mac has more than one display.
    public static func edgeHit(_ p: CGPoint, displays: [CGRect], placement: ControlSide?)
        -> (display: CGRect, fraction: Double, side: ControlSide)? {
        func hit(on side: ControlSide) -> (display: CGRect, fraction: Double, side: ControlSide)? {
            edgeHit(p, displays: displays, side: side).map { ($0.display, $0.fraction, side) }
        }
        if let placement { return hit(on: placement) }
        return hit(on: .left) ?? hit(on: .right)
    }

    /// Where the pointer touches the outer edge of the Mac's screens on `side`: the display it is on
    /// and how far along that edge (0..1, top-to-bottom or left-to-right). Nil when it isn't at that
    /// edge, or when another display continues past it (the pointer can just move on there).
    public static func edgeHit(_ p: CGPoint, displays: [CGRect], side: ControlSide) -> (display: CGRect, fraction: Double)? {
        guard let d = displays.first(where: { contains($0, p) }) else { return nil }
        let beyond: CGPoint
        let atEdge: Bool
        let fraction: Double
        switch side {
        case .right:
            atEdge = p.x >= d.maxX - 1
            beyond = CGPoint(x: d.maxX + 1, y: p.y)
            fraction = Double((p.y - d.minY) / max(1, d.height - 1))
        case .left:
            atEdge = p.x <= d.minX + 0.5
            beyond = CGPoint(x: d.minX - 1, y: p.y)
            fraction = Double((p.y - d.minY) / max(1, d.height - 1))
        case .above:
            atEdge = p.y <= d.minY + 0.5
            beyond = CGPoint(x: p.x, y: d.minY - 1)
            fraction = Double((p.x - d.minX) / max(1, d.width - 1))
        case .below:
            atEdge = p.y >= d.maxY - 1
            beyond = CGPoint(x: p.x, y: d.maxY + 1)
            fraction = Double((p.x - d.minX) / max(1, d.width - 1))
        }
        guard atEdge, !displays.contains(where: { contains($0, beyond) }) else { return nil }
        return (d, min(1, max(0, fraction)))
    }

    /// The point just inside `display`'s edge on `side`, `fraction` of the way along it: where the Mac
    /// pointer waits while it is on the Fold, and where it comes back.
    public static func edgePoint(display d: CGRect, side: ControlSide, fraction: Double, inset: CGFloat = 2) -> CGPoint {
        let t = CGFloat(min(1, max(0, fraction)))
        switch side {
        case .right: return CGPoint(x: d.maxX - inset, y: d.minY + t * (d.height - 1))
        case .left: return CGPoint(x: d.minX + inset, y: d.minY + t * (d.height - 1))
        case .above: return CGPoint(x: d.minX + t * (d.width - 1), y: d.minY + inset)
        case .below: return CGPoint(x: d.minX + t * (d.width - 1), y: d.maxY - inset)
        }
    }

    static func contains(_ r: CGRect, _ p: CGPoint) -> Bool {
        p.x >= r.minX && p.x < r.maxX && p.y >= r.minY && p.y < r.maxY
    }
}

/// Remembers the completed gesture while the Fold connects. Moving to another edge or waiting
/// past the connection deadline invalidates the request.
public struct ControlEdgeRequest: Sendable {
    private let display: CGRect
    private let side: ControlSide
    private let deadline: TimeInterval

    public init(display: CGRect, side: ControlSide, now: TimeInterval) {
        self.display = display
        self.side = side
        deadline = now + ScreenProto.listenTimeout
    }

    public func matches(display: CGRect?, side: ControlSide, now: TimeInterval) -> Bool {
        self.display == display && self.side == side && now < deadline
    }
}

/// Resistance at the edge: the pointer has to be pushed `threshold` points past it, with no button
/// held, before it goes to the Fold (so a scroll bar at the screen edge stays usable).
public struct EdgePush: Sendable {
    public var threshold: Double
    public private(set) var pushed: Double = 0

    public init(threshold: Double = 24) { self.threshold = threshold }

    /// One mouse move. `atEdge`: the pointer is at the Fold's edge; `towards`: the move's component
    /// towards the Fold. True when the push is complete (then it starts over).
    public mutating func feed(atEdge: Bool, towards: Double, buttonHeld: Bool) -> Bool {
        guard atEdge, !buttonHeld, towards > 0 else {
            if !atEdge || buttonHeld || towards < 0 { pushed = 0 }
            return false
        }
        pushed += towards
        if pushed >= threshold {
            pushed = 0
            return true
        }
        return false
    }

    public mutating func reset() { pushed = 0 }
}

/// The pointer while it is on the Fold, in Fold pixels.
public struct ControlTracker: Sendable {
    public let side: ControlSide
    public private(set) var width: Double
    public private(set) var height: Double
    /// Fold pixels per Mac point.
    public var scale: Double
    public private(set) var x: Double = 0
    public private(set) var y: Double = 0

    /// Fold pixels per Mac point for a Fold density: one point moves one Android dp, times `speed`.
    public static func scale(dpi: Int, speed: Double = 1) -> Double {
        Double(max(dpi, 120)) / 160 * speed
    }

    public init(side: ControlSide, width: Int, height: Int, scale: Double) {
        self.side = side
        self.width = Double(max(width, 1))
        self.height = Double(max(height, 1))
        self.scale = scale
    }

    /// Enters at the Fold's edge that faces the Mac, `fraction` of the way along it.
    public mutating func enter(fraction t: Double) {
        let t = min(1, max(0, t))
        switch side {
        case .right: x = 0; y = t * (height - 1)
        case .left: x = width - 1; y = t * (height - 1)
        case .above: y = height - 1; x = t * (width - 1)
        case .below: y = 0; x = t * (width - 1)
        }
    }

    /// Applies a Mac mouse delta (points). Returns the fraction along the Mac's edge when the move
    /// crosses the Fold's edge that faces the Mac (the pointer goes back), else nil.
    public mutating func move(dx: Double, dy: Double) -> Double? {
        let nx = x + dx * scale, ny = y + dy * scale
        switch side {
        case .right where nx < 0: return y / max(1, height - 1)
        case .left where nx > width - 1: return y / max(1, height - 1)
        case .above where ny > height - 1: return x / max(1, width - 1)
        case .below where ny < 0: return x / max(1, width - 1)
        default: break
        }
        x = min(width - 1, max(0, nx))
        y = min(height - 1, max(0, ny))
        return nil
    }

    /// Applies a Mac mouse delta (points) inside the Fold's screen, never leaving it (the Fold decides that).
    /// Returns the move in Fold pixels.
    public mutating func track(dx: Double, dy: Double) -> (dx: Double, dy: Double) {
        x = min(width - 1, max(0, x + dx * scale))
        y = min(height - 1, max(0, y + dy * scale))
        return (dx * scale, dy * scale)
    }

    /// The Fold's display changed size (folded, unfolded, rotated): keeps the same relative place.
    public mutating func resize(width w: Int, height h: Int) {
        let previousPosition = position
        width = Double(max(w, 1)); height = Double(max(h, 1))
        restore(position: previousPosition)
    }

    public var position: CGPoint {
        CGPoint(x: x / max(1, width - 1), y: y / max(1, height - 1))
    }

    public mutating func restore(position: CGPoint) {
        x = min(1, max(0, position.x)) * (width - 1)
        y = min(1, max(0, position.y)) * (height - 1)
    }

    public func pointer(buttons: UInt8) -> ControlPointer {
        ControlPointer(buttons: buttons, x: Float(position.x), y: Float(position.y))
    }
}
