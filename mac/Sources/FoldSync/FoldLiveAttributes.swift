// Shared by the app (FoldSync) and the Live Activity widget extension (mac/LiveExtension, built by
// scripts/bundle.sh with this same file), so both agree on the ActivityAttributes type.
#if FOLDSYNC_LIVE_ACTIVITIES
import ActivityKit
import Foundation

@available(macOS 27.3, *)
struct FoldLiveAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var title: String
        var status: String
        /// Determinate progress 0...1.
        var progress: Double?
        var indeterminate: Bool
        /// "up" (from clockAt), "down" (to clockAt, started at clockFrom), "paused" (clockText) or nil.
        var clock: String?
        var clockAt: Date?
        var clockFrom: Date?
        var clockText: String?
        /// "#RRGGBB" accent.
        var color: String?
        var actions: [String]
    }

    /// StatusBarNotification key on the Fold.
    var key: String
    var app: String
    var pkg: String
}
#endif
