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
        /// Nothing that runs, or has run.
        case none
        /// Ran before, and stands at these seconds.
        case stopped(Int)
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
        /// The Fold has it, even if everything is to be said again.
        var isShown = false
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
            if item.isShown { messages.append(["key": .string(key), "end": .bool(true)]) }
        }
        return messages
    }

    private mutating func update(_ reading: Reading, at now: Date) -> [String: JSONValue]? {
        let seconds = reading.texts.lazy.compactMap(Self.seconds).first
        var item = items[reading.key] ?? Item(readAt: now)
        item.missed = 0
        if let seconds {
            if let before = item.seconds {
                let passed = now.timeIntervalSince(item.readAt)
                guard passed >= 1.2 else { return nil }
                item.clock = Self.clock(after: item.clock, from: before, to: seconds, passed: passed, now: now)
            } else {
                // Whether it runs, and which way, shows at the next reading.
                item.seconds = seconds
                item.readAt = now
                items[reading.key] = item
                return nil
            }
        } else {
            item.clock = .none
        }
        item.seconds = seconds
        item.readAt = now
        defer { items[reading.key] = item }
        // "14:30" that stands still may be a time of day, so it stays a text until it has run.
        let texts = item.clock == .none ? reading.texts : reading.texts.filter { Self.seconds($0) == nil }
        let text = String(texts.joined(separator: " · ").prefix(160))
        if let sent = item.sent, sent.clock.isSame(as: item.clock),
           sent.text == text || now.timeIntervalSince(sent.at) < Self.textPause { return nil }
        item.sent = (item.clock, text, now)
        item.isShown = true

        var body: [String: JSONValue] = ["key": .string(reading.key), "app": .string(String(reading.app.prefix(80)))]
        if !text.isEmpty { body["text"] = .string(text) }
        // Seconds rather than a time: the two clocks needn't agree.
        if let seconds {
            switch item.clock {
            case .down: body["left"] = .int(Int64(seconds))
            case .up: body["passed"] = .int(Int64(seconds))
            case .stopped: body["stopped"] = .int(Int64(seconds))
            case .none: break
            }
        }
        return body
    }

    private static func clock(after old: Clock, from before: Int, to seconds: Int, passed: TimeInterval, now: Date) -> Clock {
        let down = Clock.down(now.addingTimeInterval(Double(seconds))), up = Clock.up(now.addingTimeInterval(-Double(seconds)))
        let change = seconds - before
        if change == 0 { return old == .none ? .none : .stopped(seconds) }
        switch old {
        case .none, .stopped:
            // A second in two isn't a clock that runs: "14:30" became "14:31", or it was set to another time.
            guard (passed * 0.6...passed * 2 + 1).contains(Double(abs(change))) else { return old == .none ? .none : .stopped(seconds) }
            return change < 0 ? down : up
        case .down, .up:
            // Set to another time: the direction stays.
            if Double(abs(change)) > passed * 2 + 1 { if case .up = old { return up } else { return down } }
            return change < 0 ? down : up
        }
    }

    /// "8:31" or "1:08:31"; nil for anything else.
    static func seconds(_ text: String) -> Int? {
        let parts = text.trimmingCharacters(in: .whitespaces).split(separator: ":", omittingEmptySubsequences: false)
        guard (2...3).contains(parts.count), parts.allSatisfy({ (1...2).contains($0.count) && $0.allSatisfy { $0.isASCII && $0.isNumber } }) else { return nil }
        let numbers = parts.compactMap { Int($0) }
        guard numbers.count == parts.count, parts.last!.count == 2, numbers.dropFirst().allSatisfy({ (0..<60).contains($0) }), numbers[0] >= 0 else { return nil }
        return numbers.reduce(0) { $0 * 60 + $1 }
    }
}
