import Foundation

/// Body of `hotspot_state` (Fold -> Mac, protocol v4). See docs/protocol.md, "Hotspot (v4)".
/// `pass` is a secret: never log it.
public struct HotspotState: Equatable {
    public var on: Bool
    public var ssid: String
    /// Only set while `on`; "" for an open network.
    public var pass: String
    /// Short reason from the Fold, nil if none.
    public var error: String?
    /// Turned on on the phone, not by this Mac: shown, but only joined when the user asks.
    public var byPhone: Bool

    public init(on: Bool, ssid: String = "", pass: String = "", error: String? = nil, byPhone: Bool = false) {
        self.byPhone = on && byPhone
        self.on = on
        self.ssid = ssid
        self.pass = on ? pass : ""
        self.error = error
    }

    /// Parses a `hotspot_state` message. Nil if `t` differs or `on` is missing / not a boolean.
    public init?(message: Message) {
        guard message.t == MessageType.hotspotState else { return nil }
        self.init(body: message.body)
    }

    public init?(body: [String: JSONValue]) {
        guard case .bool(let on)? = body["on"] else { return nil }
        self.on = on
        ssid = on ? (body["ssid"]?.stringValue ?? "") : ""
        pass = on ? (body["pass"]?.stringValue ?? "") : ""
        byPhone = on && body["by"]?.stringValue == "phone"
        if let e = body["error"]?.stringValue, !e.trimmingCharacters(in: .whitespaces).isEmpty {
            error = e
        } else {
            error = nil
        }
    }

    public var body: [String: JSONValue] {
        var b: [String: JSONValue] = [
            "on": .bool(on),
            "ssid": .string(on ? ssid : ""),
            "error": error.map(JSONValue.string) ?? .null,
        ]
        if on {
            b["pass"] = .string(pass)
            b["by"] = .string(byPhone ? "phone" : "mac")
        }
        return b
    }
}

extension Message {
    /// `hotspot` (Mac -> Fold).
    public static func hotspot(from: String, on: Bool) -> Message {
        Message(t: MessageType.hotspot, from: from, body: ["on": .bool(on)])
    }

    public static func hotspotState(from: String, _ state: HotspotState) -> Message {
        Message(t: MessageType.hotspotState, from: from, body: state.body)
    }

    /// `on` of a `hotspot` message; nil for other types or a missing / non-boolean `on`.
    public var hotspotRequest: Bool? {
        guard t == MessageType.hotspot, case .bool(let on)? = body["on"] else { return nil }
        return on
    }
}

/// `foldsync://hotspot/toggle|on|off`, for Shortcuts (and so Control Centre via a Shortcut).
public enum HotspotURLCommand: Equatable {
    case toggle, on, off

    public init?(url: URL) {
        guard url.scheme?.lowercased() == "foldsync", url.host?.lowercased() == "hotspot" else { return nil }
        let parts = url.path.split(separator: "/").map { $0.lowercased() }
        switch parts.first ?? "toggle" {
        case "toggle": self = .toggle
        case "on": self = .on
        case "off": self = .off
        default: return nil
        }
        guard parts.count <= 1 else { return nil }
    }

    /// The desired state given whether the hotspot is wanted now.
    public func resolve(current: Bool) -> Bool {
        switch self {
        case .toggle: return !current
        case .on: return true
        case .off: return false
        }
    }
}

/// `foldsync://display/toggle|on|off`: "Use as display" from Shortcuts, and so from a Control Centre button
/// made from a shortcut (macOS 26).
public enum DisplayURLCommand: Equatable {
    case toggle, on, off

    public init?(url: URL) {
        guard url.scheme?.lowercased() == "foldsync", url.host?.lowercased() == "display" else { return nil }
        let parts = url.path.split(separator: "/").map { $0.lowercased() }
        guard parts.count <= 1 else { return nil }
        switch parts.first ?? "toggle" {
        case "toggle": self = .toggle
        case "on": self = .on
        case "off": self = .off
        default: return nil
        }
    }

    /// Whether the Fold should be a display, given whether it is one (or is connecting) now.
    public func resolve(current: Bool) -> Bool {
        switch self {
        case .toggle: return !current
        case .on: return true
        case .off: return false
        }
    }
}
