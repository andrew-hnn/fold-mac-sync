import Foundation

/// Body of a `notif` message (Fold -> Mac, protocol v2). See docs/protocol.md, "Notifications (v2)".
public struct NotifPayload: Equatable {
    /// StatusBarNotification key: the identity on both sides.
    public var key: String
    public var pkg: String
    public var app: String
    public var title: String
    public var text: String
    /// Ms since epoch, as posted on the Fold.
    public var postedAt: Int64?
    /// subText, if any.
    public var sub: String?
    /// Messaging-style notification.
    public var conv: Bool
    /// Decoded app icon PNG (48x48), only sent the first time per `pkg` per connection.
    public var icon: Data?
    /// The notification has a quick-reply action on the Fold (`"reply":true`): offer a text field.
    public var reply: Bool

    public init(key: String, pkg: String, app: String, title: String, text: String,
                postedAt: Int64? = nil, sub: String? = nil, conv: Bool = false, icon: Data? = nil,
                reply: Bool = false) {
        self.key = key
        self.pkg = pkg
        self.app = app
        self.title = title
        self.text = text
        self.postedAt = postedAt
        self.sub = sub
        self.conv = conv
        self.icon = icon
        self.reply = reply
    }

    /// Parses a `notif` message. Nil if `t` is not `notif` or `key` is missing/empty.
    /// Missing optional strings become "" (pkg, app, title, text) so a partial body still shows.
    /// An `icon` that is not valid base64 is dropped (the notification still shows).
    public init?(message: Message) {
        guard message.t == MessageType.notif else { return nil }
        self.init(body: message.body)
    }

    public init?(body: [String: JSONValue]) {
        guard let key = body["key"]?.stringValue, !key.isEmpty else { return nil }
        self.key = key
        pkg = body["pkg"]?.stringValue ?? ""
        app = body["app"]?.stringValue ?? ""
        title = body["title"]?.stringValue ?? ""
        text = body["text"]?.stringValue ?? ""
        postedAt = body["postedAt"]?.intValue
        if let s = body["sub"]?.stringValue, !s.isEmpty { sub = s } else { sub = nil }
        if case .bool(let b)? = body["conv"] { conv = b } else { conv = false }
        if case .bool(let b)? = body["reply"] { reply = b } else { reply = false }
        if let b64 = body["icon"]?.stringValue, !b64.isEmpty {
            icon = Data(base64Encoded: b64, options: .ignoreUnknownCharacters)
        } else {
            icon = nil
        }
    }

    public var body: [String: JSONValue] {
        var b: [String: JSONValue] = [
            "key": .string(key),
            "pkg": .string(pkg),
            "app": .string(app),
            "title": .string(title),
            "text": .string(text),
        ]
        if let postedAt { b["postedAt"] = .int(postedAt) }
        if let sub { b["sub"] = .string(sub) }
        if conv { b["conv"] = .bool(true) }
        if reply { b["reply"] = .bool(true) }
        if let icon { b["icon"] = .string(icon.base64EncodedString()) }
        return b
    }

    /// Title for the Mac notification: "<app>: <title>"; falls back to whichever is non-empty.
    public var displayTitle: String {
        switch (app.isEmpty, title.isEmpty) {
        case (false, false): return "\(app): \(title)"
        case (false, true): return app
        case (true, false): return title
        case (true, true): return pkg
        }
    }

    /// File name for the cached icon of `pkg`. Android package names are [A-Za-z0-9_.];
    /// anything else (and a leading dot) is replaced so the name can't escape the cache dir.
    public static func iconFileName(pkg: String) -> String? {
        guard !pkg.isEmpty else { return nil }
        let allowed = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.-")
        var safe = String(pkg.map { allowed.contains($0) ? $0 : "_" })
        if safe.hasPrefix(".") { safe = "_" + String(safe.dropFirst()) }
        return String(safe.prefix(200)) + ".png"
    }
}

extension Message {
    public static func notif(from: String, _ payload: NotifPayload) -> Message {
        Message(t: MessageType.notif, from: from, body: payload.body)
    }

    public static func notifDismiss(from: String, key: String) -> Message {
        Message(t: MessageType.notifDismiss, from: from, body: ["key": .string(key)])
    }

    /// Max characters of a `notif_reply` text.
    public static let notifReplyMaxChars = 4000

    /// Quick reply (Mac -> Fold). Nil for an empty key or blank text; text is cut to 4000 characters.
    public static func notifReply(from: String, key: String, text: String) -> Message? {
        guard !key.isEmpty, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return Message(t: MessageType.notifReply, from: from, body: [
            "key": .string(key),
            "text": .string(String(text.prefix(notifReplyMaxChars))),
        ])
    }

    /// (key, text) of a `notif_reply` message; nil for other types, an empty key or blank text.
    public var notifReply: (key: String, text: String)? {
        guard t == MessageType.notifReply, let k = string("key"), !k.isEmpty,
              let text = string("text"), !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return (k, text)
    }

    /// Key of a `notif_dismiss` message, nil for other types or a missing/empty key.
    public var notifDismissKey: String? {
        guard t == MessageType.notifDismiss, let k = string("key"), !k.isEmpty else { return nil }
        return k
    }
}
