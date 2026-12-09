import AppKit

/// Polls NSPasteboard.general.changeCount every 0.5 s and reports new plain-text clips.
final class ClipboardWatcher: NSObject {
    /// Password managers mark items with these (see nspasteboard.org).
    static let ignoredTypes: Set<NSPasteboard.PasteboardType> = [
        NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType"),
        NSPasteboard.PasteboardType("org.nspasteboard.TransientType"),
    ]

    var onText: ((String) -> Void)?

    private var timer: Timer?
    private var lastChangeCount = NSPasteboard.general.changeCount

    func start() {
        guard timer == nil else { return }
        // Do not send whatever was already on the clipboard at launch.
        lastChangeCount = NSPasteboard.general.changeCount
        let t = Timer(timeInterval: 0.5, target: self, selector: #selector(tick), userInfo: nil, repeats: true)
        t.tolerance = 0.1
        RunLoop.main.add(t, forMode: .common)
        timer = t
    }

    func stop() {
        timer?.invalidate()
        timer = nil
    }

    @objc private func tick() {
        let pb = NSPasteboard.general
        let count = pb.changeCount
        guard count != lastChangeCount else { return }
        lastChangeCount = count

        let types = Set(pb.types ?? [])
        guard types.isDisjoint(with: Self.ignoredTypes) else { return }
        guard let text = pb.string(forType: .string), !text.isEmpty else { return }
        onText?(text)
    }
}
