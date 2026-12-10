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
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .center, spacing: 10) {
                Image(systemName: symbol(for: attrs, state: state))
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(accent(state))
                    .frame(width: 30, height: 30)
                    .background(Circle().fill(accent(state).opacity(0.18)))
                VStack(alignment: .leading, spacing: 1) {
                    if !compact {
                        Text(attrs.app).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Text(state.title).font(.headline).lineLimit(1)
                }
                Spacer(minLength: 8)
                ClockText(state: state)
                    .font(.system(size: 26, weight: .semibold).monospacedDigit())
                    .multilineTextAlignment(.trailing)
                    .lineLimit(1)
                    .frame(minWidth: 70, alignment: .trailing)
            }
            if let p = state.progress {
                ProgressView(value: p).tint(accent(state))
            } else if state.clock == "down", let from = state.clockFrom, let until = state.clockAt, until > from {
                ProgressView(timerInterval: from...until, countsDown: true) { EmptyView() } currentValueLabel: { EmptyView() }
                    .tint(accent(state))
            } else if state.indeterminate {
                ProgressView().progressViewStyle(.linear).tint(accent(state))
            }
            HStack(alignment: .center, spacing: 8) {
                StatusText(state: state)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                Spacer(minLength: 8)
                ForEach(Array(state.actions.enumerated()), id: \.offset) { i, title in
                    Link(destination: actionURL(key: attrs.key, index: i)) {
                        Text(title)
                            .font(.callout.weight(.semibold))
                            .foregroundStyle(i == 0 ? Color.primary : accent(state))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 5)
                            .background(Capsule().fill(Color.primary.opacity(0.12)))
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Detail line: "Ends 17:56" for a countdown, else the Fold's status text.
struct StatusText: View {
    let state: FoldLiveAttributes.ContentState

    var body: some View {
        if state.clock == "down", let until = state.clockAt {
            Text("Ends \(until, style: .time)")
        } else if state.clock == "paused" {
            Text("Paused")
        } else {
            Text(state.status)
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
