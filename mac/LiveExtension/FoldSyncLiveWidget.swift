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
                .padding(12)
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
                Image(systemName: symbol(for: context.attributes, state: context.state))
                    .foregroundStyle(accent(context.state))
            } compactTrailing: {
                ClockText(state: context.state)
                    .font(.caption.monospacedDigit())
                    .frame(maxWidth: 64)
            } minimal: {
                Image(systemName: symbol(for: context.attributes, state: context.state))
                    .foregroundStyle(accent(context.state))
            }
        }
    }
}

struct LiveCardView: View {
    let attrs: FoldLiveAttributes
    let state: FoldLiveAttributes.ContentState
    var compact = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                Image(systemName: symbol(for: attrs, state: state)).foregroundStyle(accent(state))
                VStack(alignment: .leading, spacing: 1) {
                    if !compact { Text(attrs.app).font(.caption).foregroundStyle(.secondary) }
                    Text(state.title).font(.headline).lineLimit(1)
                }
                Spacer()
                ClockText(state: state).font(.title2.monospacedDigit())
            }
            if !state.status.isEmpty {
                Text(state.status).font(.callout).foregroundStyle(.secondary).lineLimit(2)
            }
            if let p = state.progress {
                ProgressView(value: p).tint(accent(state))
            } else if state.clock == "down", let from = state.clockFrom, let until = state.clockAt, until > from {
                ProgressView(timerInterval: from...until, countsDown: true) { EmptyView() } currentValueLabel: { EmptyView() }
                    .tint(accent(state))
            } else if state.indeterminate {
                ProgressView().progressViewStyle(.linear)
            }
            if !state.actions.isEmpty {
                HStack {
                    ForEach(Array(state.actions.enumerated()), id: \.offset) { i, title in
                        Link(destination: actionURL(key: attrs.key, index: i)) {
                            Text(title).font(.callout.weight(.medium))
                                .padding(.horizontal, 10).padding(.vertical, 4)
                                .background(Capsule().fill(accent(state).opacity(0.2)))
                        }
                    }
                }
            }
        }
    }
}

/// Running clock drawn by the system (no updates needed while it ticks).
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
            if let p = state.progress {
                Text("\(Int((p * 100).rounded()))%")
            }
        }
    }
}

func accent(_ s: FoldLiveAttributes.ContentState) -> Color {
    guard let hex = s.color, hex.count == 7, let v = UInt32(hex.dropFirst(), radix: 16) else { return .accentColor }
    return Color(red: Double((v >> 16) & 0xFF) / 255, green: Double((v >> 8) & 0xFF) / 255, blue: Double(v & 0xFF) / 255)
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
