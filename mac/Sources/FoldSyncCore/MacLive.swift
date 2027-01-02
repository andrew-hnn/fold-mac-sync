import Foundation

/// This Mac's Live Activities for the Fold (docs/protocol.md, `mac_live`). Decides from what the menu bar shows, read every
/// couple of seconds, what has to be said: a running clock is sent once and counts on by itself on the Fold.
public struct MacLiveTracker {
    public static let messageType = "mac_live"
    public static let capability = "macLive"

    /// One Live Activity as the menu bar shows it.
    public struct Reading: Equatable {
        public let key: String
        public let app: String
        public let texts: [String]

        public init(key: String, app: String, texts: [String]) {
            self.key = key
            self.app = app
            self.texts = texts
        }
    }

    private enum Clock: Equatable {
        case none, stopped
        /// Counts down to, or up from, this time.
        case down(Date), up(Date)

        func isSame(as other: Clock) -> Bool {
            switch (self, other) {
            case (.down(let a), .down(let b)), (.up(let a), .up(let b)): abs(a.timeIntervalSince(b)) <= 2.5
            default: self == other
            }
        }
    }

    private struct Item {
        var seconds: Int?
        var readAt: Date
        var clock: Clock = .none
        var sent: (clock: Clock, text: String, at: Date)?
        var missed = 0
    }

    private static let maxItems = 5
    /// For texts that change all the time.
    private static let textPause: TimeInterval = 5
    private var items: [String: Item] = [:]

    public init() {}

    /// Everything is said again, after a new connection.
    public mutating func forgetSent() {
        for key in items.keys { items[key]?.sent = nil }
    }

    /// The bodies of the messages to send.
    public mutating func update(_ readings: [Reading], at now: Date) -> [[String: JSONValue]] {
        var messages: [[String: JSONValue]] = []
        for reading in readings.prefix(Self.maxItems) {
            if let body = update(reading, at: now) { messages.append(body) }
        }
        let keys = Set(readings.map(\.key))
        for (key, item) in items where !keys.contains(key) {
            // The menu bar is rebuilt now and then, so once isn't enough.
            guard item.missed >= 1 else { items[key]?.missed += 1; continue }
            items[key] = nil
            if item.sent != nil { messages.append(["key": .string(key), "end": .bool(true)]) }
        }
        return messages
    }

    private mutating func update(_ reading: Reading, at now: Date) -> [String: JSONValue]? {
        let seconds = reading.texts.lazy.compactMap(Self.seconds).first
        var text = reading.texts.filter { Self.seconds($0) == nil }.joined(separator: " · ")
        text = String(text.prefix(160))
        let known = items[reading.key]
        var item = known ?? Item(readAt: now)
        item.missed = 0
        if let seconds {
            guard let before = item.seconds else {
                // Whether it runs, and which way, shows at the next reading.
                item.seconds = seconds
                item.readAt = now
                items[reading.key] = item
                return nil
            }
            let passed = now.timeIntervalSince(item.readAt)
            guard passed >= 1.2 else { return nil }
            let change = seconds - before
            if change == 0 {
                item.clock = .stopped
            } else if Double(abs(change)) > passed * 2 + 1 {
                // Set to another time. The direction stays.
                switch item.clock {
                case .up: item.clock = .up(now.addingTimeInterval(-Double(seconds)))
                case .down: item.clock = .down(now.addingTimeInterval(Double(seconds)))
                case .none, .stopped: item.seconds = seconds; item.readAt = now; items[reading.key] = item; return nil
                }
            } else {
                item.clock = change < 0 ? .down(now.addingTimeInterval(Double(seconds))) : .up(now.addingTimeInterval(-Double(seconds)))
            }
        } else {
            item.clock = .none
        }
        item.seconds = seconds
        item.readAt = now
        defer { items[reading.key] = item }
        if let sent = item.sent, sent.clock.isSame(as: item.clock),
           sent.text == text || now.timeIntervalSince(sent.at) < Self.textPause { return nil }
        item.sent = (item.clock, text, now)

        var body: [String: JSONValue] = ["key": .string(reading.key), "app": .string(String(reading.app.prefix(80)))]
        if !text.isEmpty { body["text"] = .string(text) }
        // Seconds rather than a time: the two clocks needn't agree.
        if let seconds {
            switch item.clock {
            case .down: body["left"] = .int(Int64(seconds))
            case .up: body["passed"] = .int(Int64(seconds))
            case .stopped, .none: body["stopped"] = .int(Int64(seconds))
            }
        }
        return body
    }

    /// "8:31" or "1:08:31"; nil for anything else.
    static func seconds(_ text: String) -> Int? {
        let parts = text.trimmingCharacters(in: .whitespaces).split(separator: ":", omittingEmptySubsequences: false)
        guard (2...3).contains(parts.count), parts.allSatisfy({ (1...2).contains($0.count) && $0.allSatisfy(\.isASCII) }) else { return nil }
        let numbers = parts.compactMap { Int($0) }
        guard numbers.count == parts.count, parts.last!.count == 2, numbers.dropFirst().allSatisfy({ (0..<60).contains($0) }), numbers[0] >= 0 else { return nil }
        return numbers.reduce(0) { $0 * 60 + $1 }
    }
}
