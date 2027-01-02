import Foundation

public enum MessageType {
    public static let hello = "hello"
    public static let clip = "clip"
    public static let ack = "ack"
    public static let ping = "ping"
    public static let notif = "notif"
    public static let notifDismiss = "notif_dismiss"
    public static let notifReply = "notif_reply"
    public static let call = "call"
    public static let callAction = "call_action"
    public static let hotspot = "hotspot"
    public static let hotspotState = "hotspot_state"
    public static let audioOffer = "audio_offer"
    /// Live Update / Now Bar card (Fold -> Mac, v7).
    public static let live = "live"
    /// Live card button (Mac -> Fold, v7).
    public static let liveAction = "live_action"
    /// This Mac's battery for the Fold's Battery widget (Mac -> Fold), and the Fold's answer.
    public static let macBattery = "mac_battery"
    public static let macBatteryState = "mac_battery_state"
}

/// Plaintext JSON message: {"id","t","ts","from","body"}.
public struct Message: Codable, Equatable {
    public var id: String
    public var t: String
    /// Sender wall clock, ms since epoch.
    public var ts: Int64
    public var from: String
    public var body: [String: JSONValue]

    public init(id: String = Message.newId(), t: String, ts: Int64 = Message.nowMs(), from: String, body: [String: JSONValue]) {
        self.id = id
        self.t = t
        self.ts = ts
        self.from = from
        self.body = body
    }

    public static func newId() -> String { UUID().uuidString.lowercased() }

    public static func nowMs(_ date: Date = Date()) -> Int64 {
        Int64((date.timeIntervalSince1970 * 1000).rounded())
    }

    public func string(_ key: String) -> String? { body[key]?.stringValue }

    /// Replay guard: false if the message is older than 10 minutes.
    public func isFresh(now: Date = Date()) -> Bool {
        Message.nowMs(now) - ts <= FoldSyncProtocol.maxMessageAgeMs
    }

    // MARK: Builders

    public static func hello(from: String, name: String) -> Message {
        Message(t: MessageType.hello, from: from, body: [
            "name": .string(name),
            "platform": .string("macos"),
            "app": .string(FoldSyncProtocol.appVersion),
            "proto": .int(Int64(FoldSyncProtocol.version)),
        ])
    }

    /// Returns nil if the text exceeds the 32 KiB UTF-8 limit (such clips are not sent).
    public static func clip(from: String, text: String, source: String = "watcher") -> Message? {
        guard text.utf8.count <= FoldSyncProtocol.maxClipBytes else { return nil }
        return Message(t: MessageType.clip, from: from, body: [
            "text": .string(text),
            "source": .string(source),
        ])
    }

    public static func ack(from: String, of messageId: String) -> Message {
        Message(t: MessageType.ack, from: from, body: ["of": .string(messageId)])
    }

    public static func ping(from: String) -> Message {
        Message(t: MessageType.ping, from: from, body: [:])
    }
}
