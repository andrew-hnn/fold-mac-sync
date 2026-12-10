import Foundation

/// What an extend session shows on the Fold (docs/protocol.md, VIEW frame): the virtual display
/// ("extend") or the Mac's main display, letterboxed to the Fold's screen ("mirror").
public enum ExtendView: String, Sendable {
    case extend
    case mirror

    /// `{"view": "..."}` (VIEW frame or the HELLO's "view" field). Nil for anything else.
    public init?(payload: Data) {
        guard let o = try? JSONSerialization.jsonObject(with: payload) as? [String: Any] else { return nil }
        self.init(json: o)
    }

    public init?(json o: [String: Any]) {
        guard let v = o["view"] as? String, let view = ExtendView(rawValue: v) else { return nil }
        self = view
    }

    public var payload: Data { Data(#"{"view":"\#(rawValue)"}"#.utf8) }
}

/// Where a source of `source` aspect lands when scaled to fit (letterboxed) into `frame`, in
/// normalized frame coordinates, and the inverse mapping for touches.
public struct Letterbox: Equatable {
    public let x: Double, y: Double, w: Double, h: Double

    public init(source: (w: Double, h: Double), frame: (w: Double, h: Double)) {
        let s = min(frame.w / source.w, frame.h / source.h)
        let cw = source.w * s / frame.w, ch = source.h * s / frame.h
        x = (1 - cw) / 2
        y = (1 - ch) / 2
        w = cw
        h = ch
    }

    public static let full = Letterbox(source: (1, 1), frame: (1, 1))

    /// A point on the frame (0...1) -> on the source (0...1), clamped to the picture.
    public func toSource(_ fx: Double, _ fy: Double) -> (x: Double, y: Double) {
        (min(max((fx - x) / w, 0), 1), min(max((fy - y) / h, 0), 1))
    }
}
