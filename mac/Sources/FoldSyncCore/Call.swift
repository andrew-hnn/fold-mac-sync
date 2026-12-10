import Foundation

/// Body of a `call` message (Fold -> Mac, protocol v3). See docs/protocol.md, "Calls (v3)".
public struct CallInfo: Equatable {
    public enum State: String {
        case ringing, active, ended
    }

    public enum Direction: String {
        case incoming = "in"
        case outgoing = "out"
    }

    /// Call id assigned by the Fold; the identity on both sides.
    public var id: String
    public var state: State
    /// "" when unknown.
    public var number: String
    /// Contact name, nil if none.
    public var name: String?
    public var dir: Direction

    public init(id: String, state: State, number: String = "", name: String? = nil, dir: Direction = .incoming) {
        self.id = id
        self.state = state
        self.number = number
        self.name = name
        self.dir = dir
    }

    /// Parses a `call` message. Nil if `t` is not `call`, the id is empty or the state unknown.
    /// A missing/unknown `dir` means incoming; a missing number is "".
    public init?(message: Message) {
        guard message.t == MessageType.call else { return nil }
        self.init(body: message.body)
    }

    public init?(body: [String: JSONValue]) {
        guard let id = body["id"]?.stringValue, !id.isEmpty,
              let s = body["state"]?.stringValue, let state = State(rawValue: s) else { return nil }
        self.id = id
        self.state = state
        number = body["number"]?.stringValue ?? ""
        if let n = body["name"]?.stringValue, !n.trimmingCharacters(in: .whitespaces).isEmpty { name = n } else { name = nil }
        dir = body["dir"]?.stringValue.flatMap(Direction.init(rawValue:)) ?? .incoming
    }

    public var body: [String: JSONValue] {
        [
            "id": .string(id),
            "state": .string(state.rawValue),
            "number": .string(number),
            "name": name.map(JSONValue.string) ?? .null,
            "dir": .string(dir.rawValue),
        ]
    }

    /// Who is calling: the contact name, else the number, else "Unknown caller".
    public var displayName: String {
        if let name { return name }
        return number.isEmpty ? "Unknown caller" : number
    }

    /// Notification identifier on the Mac (kept apart from notification keys).
    public static func notificationId(_ callId: String) -> String { "call:" + callId }

    /// Call id of a notification identifier from `notificationId`, else nil.
    public static func callId(fromNotificationId nid: String) -> String? {
        guard nid.hasPrefix("call:") else { return nil }
        let id = String(nid.dropFirst(5))
        return id.isEmpty ? nil : id
    }
}

public enum CallActionKind: String {
    case answer, decline, hangup
}

extension Message {
    public static func call(from: String, _ info: CallInfo) -> Message {
        Message(t: MessageType.call, from: from, body: info.body)
    }

    /// `call_action` (Mac -> Fold). Nil for an empty id.
    public static func callAction(from: String, id: String, action: CallActionKind) -> Message? {
        guard !id.isEmpty else { return nil }
        return Message(t: MessageType.callAction, from: from, body: [
            "id": .string(id),
            "action": .string(action.rawValue),
        ])
    }

    /// (id, action) of a `call_action` message; nil for other types, an empty id or an unknown action.
    public var callAction: (id: String, action: CallActionKind)? {
        guard t == MessageType.callAction, let id = string("id"), !id.isEmpty,
              let a = string("action"), let action = CallActionKind(rawValue: a) else { return nil }
        return (id, action)
    }
}
