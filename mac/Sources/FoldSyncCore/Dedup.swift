import Foundation

/// Keeps the last N message ids; the same message may arrive over two transports.
public struct RecentIds {
    public let capacity: Int
    private var set: Set<String> = []
    private var order: [String] = []

    public init(capacity: Int = FoldSyncProtocol.recentIdCapacity) {
        self.capacity = capacity
    }

    /// Returns true if the id is new (and records it), false if it is a repeat.
    public mutating func insert(_ id: String) -> Bool {
        guard !set.contains(id) else { return false }
        set.insert(id)
        order.append(id)
        if order.count > capacity {
            set.remove(order.removeFirst())
        }
        return true
    }

    public func contains(_ id: String) -> Bool { set.contains(id) }
}

/// Clipboard loop guard: after applying a received clip, do not send the same text back.
public struct LoopGuard {
    private var lastApplied: String?

    public init() {}

    public mutating func didApply(_ text: String) { lastApplied = text }

    public func shouldSend(_ text: String) -> Bool { text != lastApplied }
}
