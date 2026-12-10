// Live Activity UI for the Fold's live cards (protocol v7). Built into
// FoldSync.app/Contents/PlugIns/FoldSyncLive.appex by scripts/bundle.sh, together with
// ../Sources/FoldSync/FoldLiveAttributes.swift. The app starts/updates/ends the activities; this only draws them.
import ActivityKit
import SwiftUI
import WidgetKit

@main
struct FoldSyncLiveBundle: WidgetBundle {
    var body: some Widget {
        FoldSyncLiveWidget()
    }
}

struct FoldSyncLiveWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: FoldLiveAttributes.self) { context in
            LiveCardView(attrs: context.attributes, state: context.state)
                .padding(.horizontal, 16)
                .padding(.vertical, 14)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Text(context.state.title).font(.headline).lineLimit(1)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    ClockText(state: context.state).font(.headline.monospacedDigit())
                }
                DynamicIslandExpandedRegion(.bottom) {
                    LiveCardView(attrs: context.attributes, state: context.state, compact: true)
                }
            } compactLeading: {
                AppIcon(attrs: context.attributes, state: context.state, size: 16)
            } compactTrailing: {
                ClockText(state: context.state)
                    .font(.caption.monospacedDigit())
                    .frame(maxWidth: 64)
            } minimal: {
                AppIcon(attrs: context.attributes, state: context.state, size: 16)
            }
        }
    }
}

/// The card, laid out like Android's Live Update card: header (app icon, app, sub-text, header time),
/// title with the running clock, body line, MetricStyle metrics, the (segmented) progress bar, buttons.
struct LiveCardView: View {
    let attrs: FoldLiveAttributes
    let state: FoldLiveAttributes.ContentState
    var compact = false

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if !compact { header }
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(state.title).font(.headline).lineLimit(1)
                    if !detail.isEmpty {
                        Text(detail).font(.callout).foregroundStyle(.secondary).lineLimit(2)
                    }
                }
                Spacer(minLength: 8)
                if state.metrics.isEmpty {
                    ClockText(state: state)
                        .font(.system(size: 26, weight: .semibold).monospacedDigit())
                        .multilineTextAlignment(.trailing)
                        .lineLimit(1)
                        .frame(minWidth: 70, alignment: .trailing)
                }
            }
            if !state.metrics.isEmpty { MetricsRow(state: state) }
            LiveBar(state: state)
            if !state.actions.isEmpty { buttons }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var detail: String {
        if state.clock == "paused" { return state.text.isEmpty ? "Paused" : "Paused · \(state.text)" }
        return state.text
    }

    private var header: some View {
        HStack(spacing: 6) {
            AppIcon(attrs: attrs, state: state, size: 18)
            Text(headerText).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            Spacer(minLength: 6)
            if let t = headerTime {
                Text(t, style: .time).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            }
        }
    }

    private var headerText: String {
        state.sub.isEmpty || state.sub == attrs.app ? attrs.app : "\(attrs.app) · \(state.sub)"
    }

    /// The Fold's header time (an end/arrival time), else a countdown's end.
    private var headerTime: Date? {
        if let w = state.whenAt { return w }
        if state.clock == "down" { return state.clockAt }
        return nil
    }

    /// Text buttons sharing the row, like the Fold's (they run there).
    private var buttons: some View {
        HStack(spacing: 6) {
            ForEach(Array(state.actions.enumerated()), id: \.offset) { i, title in
                Link(destination: actionURL(key: attrs.key, index: i)) {
                    Text(title)
                        .font(.callout.weight(.semibold))
                        .foregroundStyle(accent(state))
                        .lineLimit(1)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 6)
                        .background(Capsule().fill(Color.primary.opacity(0.10)))
                }
            }
        }
    }
}

/// The Fold app's icon (sent by the phone), else a symbol in a tinted circle.
struct AppIcon: View {
    let attrs: FoldLiveAttributes
    let state: FoldLiveAttributes.ContentState
    var size: CGFloat

    var body: some View {
        if let data = attrs.icon, let image = NSImage(data: data) {
            Image(nsImage: image).resizable().interpolation(.high).frame(width: size, height: size)
        } else {
            Image(systemName: symbol(for: attrs, state: state))
                .font(.system(size: size * 0.55, weight: .semibold))
                .foregroundStyle(accent(state))
                .frame(width: size, height: size)
                .background(Circle().fill(accent(state).opacity(0.18)))
        }
    }
}

/// MetricStyle: up to three equal columns, label over value (timers tick by themselves).
struct MetricsRow: View {
    let state: FoldLiveAttributes.ContentState

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            ForEach(Array(state.metrics.enumerated()), id: \.offset) { i, m in
                VStack(alignment: .leading, spacing: 1) {
                    Text(m.unit.map { "\(m.label) (\($0))" } ?? m.label)
                        .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    MetricValueText(metric: m)
                        .font(.system(size: i == state.critical ? 22 : 18, weight: .semibold).monospacedDigit())
                        .foregroundStyle(m.color.flatMap(color(hex:)) ?? Color.primary)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }
}

struct MetricValueText: View {
    let metric: FoldLiveAttributes.Metric

    var body: some View {
        switch (metric.clock, metric.at) {
        case ("up", let at?): Text(at, style: .timer)
        case ("down", let at?): Text(timerInterval: Date()...max(at, Date()), countsDown: true)
        default: Text(metric.text)
        }
    }
}

/// Progress: ProgressStyle segments (gaps between them, the part ahead of the progress faded) and points,
/// else a plain bar, a countdown bar, or an indeterminate one.
struct LiveBar: View {
    let state: FoldLiveAttributes.ContentState

    var body: some View {
        if !state.segments.isEmpty || !state.points.isEmpty {
            segmented.frame(height: 10)
        } else if let p = state.progress {
            ProgressView(value: p).tint(accent(state))
        } else if state.clock == "down", let from = state.clockFrom, let until = state.clockAt, until > from {
            ProgressView(timerInterval: from...until, countsDown: true) { EmptyView() } currentValueLabel: { EmptyView() }
                .tint(accent(state))
        } else if state.indeterminate {
            ProgressView().progressViewStyle(.linear).tint(accent(state))
        }
    }

    private var segments: [FoldLiveAttributes.Mark] {
        state.segments.isEmpty ? [.init(f: 1, color: nil)] : state.segments
    }

    private var segmented: some View {
        GeometryReader { geo in
            let w = geo.size.width
            let gap: CGFloat = segments.count > 1 ? 3 : 0
            let usable = w - gap * CGFloat(segments.count - 1)
            let done = CGFloat(state.progress ?? 0) * w
            ZStack(alignment: .leading) {
                // Faded track (when styled by progress), then the done part on top, clipped to the progress.
                bar(usable: usable, gap: gap, opacity: state.styledByProgress ? 0.28 : 1)
                if state.styledByProgress {
                    bar(usable: usable, gap: gap, opacity: 1)
                        .mask(alignment: .leading) { Rectangle().frame(width: max(0, done)) }
                }
                ForEach(Array(state.points.enumerated()), id: \.offset) { _, p in
                    Circle()
                        .fill(p.color.flatMap(color(hex:)) ?? accent(state))
                        .overlay(Circle().stroke(Color.black.opacity(0.5), lineWidth: 1))
                        .frame(width: 10, height: 10)
                        .offset(x: min(max(CGFloat(p.f) * w - 5, 0), w - 10))
                }
            }
            .frame(height: 10)
        }
    }

    private func bar(usable: CGFloat, gap: CGFloat, opacity: Double) -> some View {
        HStack(spacing: gap) {
            ForEach(Array(segments.enumerated()), id: \.offset) { _, s in
                Capsule()
                    .fill((s.color.flatMap(color(hex:)) ?? accent(state)).opacity(opacity))
                    .frame(width: max(2, CGFloat(s.f) * usable), height: 6)
            }
        }
        .frame(height: 10)
    }
}

/// Running clock drawn by the system (no updates needed while it ticks). Without a clock: the critical
/// metric, the chip text, else the progress percent.
struct ClockText: View {
    let state: FoldLiveAttributes.ContentState

    var body: some View {
        switch state.clock {
        case "up":
            if let since = state.clockAt {
                Text(since, style: .timer)
            }
        case "down":
            if let until = state.clockAt {
                Text(timerInterval: Date()...max(until, Date()), countsDown: true)
            }
        case "paused":
            Text(state.clockText ?? "Paused")
        default:
            if let i = state.critical, state.metrics.indices.contains(i) {
                MetricValueText(metric: state.metrics[i])
            } else if !state.chip.isEmpty {
                Text(state.chip)
            } else if let p = state.progress {
                Text("\(Int((p * 100).rounded()))%")
            }
        }
    }
}

func color(hex: String) -> Color? {
    guard hex.count == 7, let v = UInt32(hex.dropFirst(), radix: 16) else { return nil }
    return Color(red: Double((v >> 16) & 0xFF) / 255, green: Double((v >> 8) & 0xFF) / 255, blue: Double(v & 0xFF) / 255)
}

/// The card's accent: the Fold's chip colour, brightened when it is too grey or dark to read on the
/// dark Live Activity background (Samsung Clock's chip is #998E8E), else orange.
func accent(_ s: FoldLiveAttributes.ContentState) -> Color {
    guard let hex = s.color, hex.count == 7, let v = UInt32(hex.dropFirst(), radix: 16) else { return .orange }
    let r = Double((v >> 16) & 0xFF) / 255, g = Double((v >> 8) & 0xFF) / 255, b = Double(v & 0xFF) / 255
    let maxC = max(r, g, b), minC = min(r, g, b)
    let saturation = maxC == 0 ? 0 : (maxC - minC) / maxC
    if saturation < 0.3 || maxC < 0.35 { return .orange }
    return Color(red: r, green: g, blue: b)
}

func symbol(for a: FoldLiveAttributes, state s: FoldLiveAttributes.ContentState) -> String {
    let t = (s.title + " " + a.app).lowercased()
    if t.contains("stopwatch") { return "stopwatch" }
    if t.contains("timer") { return "timer" }
    if t.contains("record") { return "record.circle" }
    if a.pkg.contains("maps") || t.contains("navigat") { return "location.north.fill" }
    if s.clock == "down" { return "timer" }
    if s.clock == "up" { return "stopwatch" }
    if s.progress != nil || s.indeterminate { return "arrow.down.circle" }
    return "iphone.gen3"
}

func actionURL(key: String, index: Int) -> URL {
    var c = URLComponents()
    c.scheme = "foldsync"
    c.host = "live"
    c.path = "/action"
    c.queryItems = [URLQueryItem(name: "key", value: key), URLQueryItem(name: "i", value: String(index))]
    return c.url!
}
