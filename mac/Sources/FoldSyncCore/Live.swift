import Foundation

/// Body of a `live` message (Fold -> Mac, protocol v7): a Live Update / Now Bar card on the Fold
/// (timer, stopwatch, navigation, ride, download). See docs/protocol.md, "Live activities (v7)".
public struct LivePayload: Equatable {
    public enum Clock: Equatable {
        /// Counts up from `since`.
        case up(since: Date)
        /// Counts down to `until`; `from` is when it started (for the remaining fraction), if known.
        case down(until: Date, from: Date?)
        /// Stopped; `text` is the frozen value as shown on the Fold ("09:41").
        case paused(text: String?)
    }

    public var key: String
    public var pkg: String
    public var app: String
    public var title: String
    public var status: String
    /// Determinate progress 0...1.
    public var progress: Double?
    public var indeterminate: Bool
    public var clock: Clock?
    /// Accent colour "#RRGGBB".
    public var color: String?
    /// Button titles; the index is what `live_action` sends back.
    public var actions: [String]
    public var postedAt: Int64?

    // Richer fields (v7, optional; older Folds send only the ones above).
    /// Header sub-text (Notification.subText), e.g. "Focus".
    public var sub: String = ""
    /// Body line (contentText), e.g. "Up next: Short break (05:00)". Falls back to `status`.
    public var text: String = ""
    /// Status-chip text (shortCriticalText), e.g. "24m".
    public var chip: String = ""
    /// Header time (Notification.when, when shown and not a chronometer), e.g. an arrival or end time.
    public var whenAt: Date?
    /// ProgressStyle segments: fractions of the bar (summing to 1) and their colours.
    public var segments: [Mark] = []
    /// ProgressStyle points: positions 0...1 and their colours.
    public var points: [Mark] = []
    /// ProgressStyle.isStyledByProgress: the part after the progress is drawn faded.
    public var styledByProgress = true
    /// MetricStyle: up to 3 label/value pairs; `critical` is the one the chip shows.
    public var metrics: [Metric] = []
    public var critical: Int?
    /// App icon PNG (the Fold sends it once per app per connection).
    public var icon: Data?

    /// A ProgressStyle segment (`f` = its length as a fraction) or point (`f` = its position).
    public struct Mark: Equatable, Codable, Hashable {
        public var f: Double
        public var color: String?
        public init(f: Double, color: String? = nil) {
            self.f = f
            self.color = color
        }
    }

    /// A MetricStyle metric. `clock` is set for timers/stopwatches (`text` then holds the paused value).
    public struct Metric: Equatable, Codable, Hashable {
        public var label: String
        public var text: String
        public var unit: String?
        public var clock: String?
        public var at: Date?
        public var color: String?
        public init(label: String, text: String = "", unit: String? = nil, clock: String? = nil, at: Date? = nil,
                    color: String? = nil) {
            self.label = label
            self.text = text
            self.unit = unit
            self.clock = clock
            self.at = at
            self.color = color
        }
    }

    public init(key: String, pkg: String = "", app: String = "", title: String = "", status: String = "",
                progress: Double? = nil, indeterminate: Bool = false, clock: Clock? = nil,
                color: String? = nil, actions: [String] = [], postedAt: Int64? = nil) {
        self.key = key
        self.pkg = pkg
        self.app = app
        self.title = title
        self.status = status
        self.progress = progress
        self.indeterminate = indeterminate
        self.clock = clock
        self.color = color
        self.actions = actions
        self.postedAt = postedAt
    }

    /// What a `live` message means: show/update a card, or end one.
    public enum Event: Equatable {
        case update(LivePayload)
        case ended(key: String)
    }

    /// Parses a `live` message. Nil for other types or a missing/empty key.
    public static func event(from message: Message) -> Event? {
        guard message.t == MessageType.live, let key = message.string("key"), !key.isEmpty else { return nil }
        if case .bool(true)? = message.body["ended"] { return .ended(key: key) }
        return LivePayload(body: message.body).map { .update($0) }
    }

    public init?(body b: [String: JSONValue]) {
        guard let key = b["key"]?.stringValue, !key.isEmpty else { return nil }
        self.key = key
        pkg = b["pkg"]?.stringValue ?? ""
        app = b["app"]?.stringValue ?? ""
        title = b["title"]?.stringValue ?? ""
        status = b["status"]?.stringValue ?? ""
        switch b["progress"] {
        case .double(let d)?: progress = min(max(d, 0), 1)
        case .int(let i)?: progress = min(max(Double(i), 0), 1)
        default: progress = nil
        }
        if case .bool(let v)? = b["indeterminate"] { indeterminate = v } else { indeterminate = false }
        func date(_ k: String) -> Date? {
            b[k]?.intValue.map { Date(timeIntervalSince1970: Double($0) / 1000) }
        }
        switch b["clock"]?.stringValue {
        case "up": clock = date("clockAt").map { .up(since: $0) }
        case "down": clock = date("clockAt").map { .down(until: $0, from: date("clockFrom")) }
        case "paused": clock = .paused(text: b["clockText"]?.stringValue)
        default: clock = nil
        }
        if let c = b["color"]?.stringValue, c.count == 7, c.hasPrefix("#"), UInt32(c.dropFirst(), radix: 16) != nil {
            color = c
        } else {
            color = nil
        }
        if case .array(let a)? = b["actions"] {
            actions = Array(a.compactMap(\.stringValue).prefix(3))
        } else {
            actions = []
        }
        postedAt = b["postedAt"]?.intValue
        sub = b["sub"]?.stringValue ?? ""
        text = b["text"]?.stringValue ?? ""
        chip = b["chip"]?.stringValue ?? ""
        whenAt = date("whenAt")
        func hexColor(_ v: JSONValue?) -> String? {
            guard let c = v?.stringValue, c.count == 7, c.hasPrefix("#"), UInt32(c.dropFirst(), radix: 16) != nil
            else { return nil }
            return c
        }
        func marks(_ k: String, max n: Int) -> [Mark] {
            guard case .array(let a)? = b[k] else { return [] }
            return a.prefix(n).compactMap { v -> Mark? in
                guard case .object(let o) = v else { return nil }
                let f: Double
                switch o["f"] {
                case .double(let d)?: f = d
                case .int(let i)?: f = Double(i)
                default: return nil
                }
                return Mark(f: min(max(f, 0), 1), color: hexColor(o["color"]))
            }
        }
        segments = marks("segments", max: 24)
        points = marks("points", max: 12)
        if case .bool(let v)? = b["styled"] { styledByProgress = v }
        if case .array(let a)? = b["metrics"] {
            metrics = a.prefix(3).compactMap { v -> Metric? in
                guard case .object(let o) = v else { return nil }
                let m = Metric(label: o["label"]?.stringValue ?? "", text: o["text"]?.stringValue ?? "",
                               unit: o["unit"]?.stringValue, clock: o["clock"]?.stringValue,
                               at: o["at"]?.intValue.map { Date(timeIntervalSince1970: Double($0) / 1000) },
                               color: hexColor(o["color"]))
                return m.label.isEmpty && m.text.isEmpty && m.clock == nil ? nil : m
            }
        }
        if let i = b["critical"]?.intValue.map({ Int($0) }), i >= 0, i < metrics.count { critical = i }
        if let s = b["icon"]?.stringValue { icon = Data(base64Encoded: s) }
    }

    /// Body line: contentText, else the older `status`.
    public var detail: String { text.isEmpty ? status : text }

    /// Headline: title, else the app name.
    public var headline: String { title.isEmpty ? (app.isEmpty ? pkg : app) : title }

    /// Remaining fraction of a countdown at `now` (1 at the start, 0 at the end), if its start is known.
    public func remainingFraction(at now: Date = Date()) -> Double? {
        guard case .down(let until, let from?)? = clock, until > from else { return nil }
        return min(max(until.timeIntervalSince(now) / until.timeIntervalSince(from), 0), 1)
    }

    /// Colour as (r, g, b) 0...1, if any.
    public var rgb: (Double, Double, Double)? {
        guard let color, let v = UInt32(color.dropFirst(), radix: 16) else { return nil }
        return (Double((v >> 16) & 0xFF) / 255, Double((v >> 8) & 0xFF) / 255, Double(v & 0xFF) / 255)
    }
}

extension Message {
    /// A live card's button pressed on the Mac (Mac -> Fold, v7). Nil for an empty key or index outside 0...2.
    public static func liveAction(from: String, key: String, index: Int) -> Message? {
        guard !key.isEmpty, (0..<3).contains(index) else { return nil }
        return Message(t: MessageType.liveAction, from: from, body: ["key": .string(key), "i": .int(Int64(index))])
    }
}

/// foldsync://live/action?key=<sbn key>&i=<index>: a button on the Live Activity (which can only open URLs).
public struct LiveActionURL: Equatable {
    public var key: String
    public var index: Int

    public init(key: String, index: Int) {
        self.key = key
        self.index = index
    }

    public init?(url: URL) {
        guard url.scheme?.lowercased() == "foldsync", url.host?.lowercased() == "live",
              url.path.lowercased() == "/action",
              let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
              let key = items.first(where: { $0.name == "key" })?.value, !key.isEmpty,
              let i = items.first(where: { $0.name == "i" })?.value.flatMap(Int.init), (0..<3).contains(i)
        else { return nil }
        self.key = key
        index = i
    }

    public var url: URL {
        var c = URLComponents()
        c.scheme = "foldsync"
        c.host = "live"
        c.path = "/action"
        c.queryItems = [URLQueryItem(name: "key", value: key), URLQueryItem(name: "i", value: String(index))]
        return c.url!
    }
}
