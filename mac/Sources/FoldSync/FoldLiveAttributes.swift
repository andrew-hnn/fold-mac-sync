// Shared by the app (FoldSync) and the Live Activity widget extension (mac/LiveExtension, built by
// scripts/bundle.sh with this same file), so both agree on the ActivityAttributes type.
#if FOLDSYNC_LIVE_ACTIVITIES
import ActivityKit
import Foundation

@available(macOS 27.3, *)
struct FoldLiveAttributes: ActivityAttributes {
    /// A progress segment (f = length fraction) or point (f = position 0...1). The extension can't see
    /// FoldSyncCore, so these mirror LivePayload.Mark / LivePayload.Metric.
    struct Mark: Codable, Hashable {
        var f: Double
        var color: String?
    }

    struct Metric: Codable, Hashable {
        var label: String
        var text: String
        var unit: String?
        /// "up", "down", "paused" or nil (fixed value in text).
        var clock: String?
        var at: Date?
        var color: String?
    }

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
        /// Header sub-text, body line, header time (see LivePayload).
        var sub: String = ""
        var text: String = ""
        /// Status-chip text (shortCriticalText), shown in the pill when there is no clock.
        var chip: String = ""
        var whenAt: Date?
        var segments: [Mark] = []
        var points: [Mark] = []
        var styledByProgress = true
        var metrics: [Metric] = []
        var critical: Int?
    }

    /// StatusBarNotification key on the Fold.
    var key: String
    var app: String
    var pkg: String
    /// Small app icon PNG (about 40 px), if the Fold sent one.
    var icon: Data?
}
#endif
