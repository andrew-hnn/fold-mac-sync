import Foundation

/// Universal Control over Bluetooth (docs/protocol.md "Universal Control over Bluetooth"): helpers kept
/// free of CoreBluetooth so they can be unit tested.

/// Judges the Wi-Fi under a control session from PING round trips (one every 2 s). Bad enough means
/// the next session should go over Bluetooth instead.
public struct ControlLinkQuality: Sendable {
    /// A round trip this slow counts against the Wi-Fi; two in the last four make it bad.
    public static let slow: TimeInterval = 0.15
    /// One round trip this slow (or a ping unanswered this long) makes it bad at once.
    public static let verySlow: TimeInterval = 0.5

    private var recent: [Bool] = []

    public init() {}

    /// One round trip, or how long an unanswered ping has waited. True when the Wi-Fi is bad.
    public mutating func feed(rtt: TimeInterval) -> Bool {
        if rtt >= Self.verySlow { return true }
        recent.append(rtt >= Self.slow)
        if recent.count > 4 { recent.removeFirst() }
        return recent.filter { $0 }.count >= 2
    }
}

/// Frames waiting for the BLE link to take them. Consecutive pointer moves with the same buttons
/// collapse into the latest (POINTER is the whole pointer state), and consecutive scrolls add up, so a
/// slow link shows the newest position instead of replaying a backlog. Everything else keeps its order.
public struct ControlFrameQueue: Sendable {
    public private(set) var frames: [(type: ScreenProto.FrameType, payload: Data)] = []

    public init() {}

    public var isEmpty: Bool { frames.isEmpty }

    public mutating func push(_ type: ScreenProto.FrameType, _ payload: Data) {
        if let last = frames.last, last.type == type {
            switch type {
            case .pointer where last.payload.first == payload.first:
                frames[frames.count - 1].payload = payload
                return
            case .scroll:
                if let a = ScrollEvent(payload: last.payload), let b = ScrollEvent(payload: payload) {
                    frames[frames.count - 1].payload = ScrollEvent(x: b.x, y: b.y, dx: a.dx + b.dx, dy: a.dy + b.dy).payload
                    return
                }
            default:
                break
            }
        }
        frames.append((type, payload))
    }

    public mutating func pop() -> (type: ScreenProto.FrameType, payload: Data)? {
        frames.isEmpty ? nil : frames.removeFirst()
    }

    public mutating func removeAll() { frames.removeAll() }
}
