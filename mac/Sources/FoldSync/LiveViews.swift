import AppKit
import FoldSyncCore
import SwiftUI

/// Menu bar icon; while a Fold live card runs and Live Activities are unavailable, also its clock or
/// progress (the fallback for the menu-bar Live Activity). A MenuBarExtra label keeps only one text or
/// image, so icon and clock are drawn into one template image.
struct MenuBarLabel: View {
    let icon: String
    @ObservedObject var live: LiveController

    var body: some View {
        if let text = live.menuBarText, let image = Self.render(icon: icon, text: text) {
            Image(nsImage: image)
        } else {
            Image(systemName: icon)
        }
    }

    @MainActor
    private static func render(icon: String, text: String) -> NSImage? {
        let content = HStack(spacing: 4) {
            Image(systemName: icon)
            Text(text).monospacedDigit()
        }
        .font(.system(size: 13, weight: .medium))
        .foregroundStyle(.black)
        .padding(.vertical, 1)
        let renderer = ImageRenderer(content: content)
        renderer.scale = NSScreen.main?.backingScaleFactor ?? 2
        guard let image = renderer.nsImage else { return nil }
        image.isTemplate = true // follows the menu bar's light/dark appearance
        return image
    }
}

/// The running clock (system-drawn, no per-second updates), else progress percent, else the title.
struct LiveClockText: View {
    let payload: LivePayload

    var body: some View {
        switch payload.clock {
        case .up(let since)?:
            Text(since, style: .timer)
        case .down(let until, _)?:
            Text(timerInterval: Date()...max(until, Date()), countsDown: true)
        case .paused(let text)?:
            Text(text ?? "Paused")
        case nil:
            if !payload.chip.isEmpty {
                Text(payload.chip)
            } else if let p = payload.progress {
                Text("\(Int((p * 100).rounded()))%")
            } else {
                Text(payload.headline).lineLimit(1)
            }
        }
    }
}

/// Live cards in the menu, with their buttons (they run on the Fold).
struct LiveSection: View {
    @EnvironmentObject private var state: AppState
    @ObservedObject var live: LiveController

    var body: some View {
        content.onAppear { live.promotePending() }
    }

    @ViewBuilder
    private var content: some View {
        if !live.items.isEmpty {
            ForEach(live.items, id: \.key) { p in
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 5) {
                        if let data = p.icon, let image = NSImage(data: data) {
                            Image(nsImage: image).resizable().frame(width: 14, height: 14)
                        }
                        Text(p.sub.isEmpty || p.sub == p.app ? p.app : "\(p.app) · \(p.sub)")
                            .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        Spacer()
                        if let t = headerTime(p) {
                            Text(t, style: .time).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                        }
                    }
                    HStack {
                        Text(p.headline).font(.callout.weight(.semibold)).lineLimit(1)
                        Spacer()
                        if p.metrics.isEmpty { LiveClockText(payload: p).font(.callout.monospacedDigit()) }
                    }
                    if !p.detail.isEmpty {
                        Text(p.detail).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                    }
                    if !p.metrics.isEmpty {
                        HStack(alignment: .top) {
                            ForEach(Array(p.metrics.enumerated()), id: \.offset) { _, m in
                                VStack(alignment: .leading, spacing: 0) {
                                    Text(m.unit.map { "\(m.label) (\($0))" } ?? m.label)
                                        .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                                    MetricText(metric: m).font(.callout.weight(.semibold).monospacedDigit())
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                    }
                    if !p.segments.isEmpty || !p.points.isEmpty {
                        SegmentBar(payload: p, accent: color(p)).frame(height: 8)
                    } else if let f = p.progress {
                        ProgressView(value: f).tint(color(p))
                    } else if case .down(let until, let from?)? = p.clock, until > from {
                        ProgressView(timerInterval: from...until, countsDown: true) { EmptyView() } currentValueLabel: { EmptyView() }
                            .tint(color(p))
                    }
                    if !p.actions.isEmpty {
                        HStack {
                            ForEach(Array(p.actions.enumerated()), id: \.offset) { i, title in
                                Button(title) { state.sendLiveAction(key: p.key, index: i) }
                                    .controlSize(.small)
                            }
                        }
                    }
                }
                .menuCard()
            }
            if let problem = live.activityProblem {
                Text(problem).font(.caption2).foregroundStyle(.tertiary).lineLimit(2)
            }
        }
    }

    private func headerTime(_ p: LivePayload) -> Date? {
        if let w = p.whenAt { return w }
        if case .down(let until, _)? = p.clock { return until }
        return nil
    }

    private func color(_ p: LivePayload) -> Color {
        guard let (r, g, b) = p.rgb else { return .accentColor }
        return Color(red: r, green: g, blue: b)
    }
}

/// A MetricStyle value: a ticking timer/stopwatch, else its fixed text.
struct MetricText: View {
    let metric: LivePayload.Metric

    var body: some View {
        switch (metric.clock, metric.at) {
        case ("up", let at?): Text(at, style: .timer)
        case ("down", let at?): Text(timerInterval: Date()...max(at, Date()), countsDown: true)
        default: Text(metric.text)
        }
    }
}

/// ProgressStyle segments and points (menu version of the Live Activity bar).
struct SegmentBar: View {
    let payload: LivePayload
    let accent: Color

    var body: some View {
        GeometryReader { geo in
            let segs = payload.segments.isEmpty ? [LivePayload.Mark(f: 1)] : payload.segments
            let gap: CGFloat = segs.count > 1 ? 2 : 0
            let usable = geo.size.width - gap * CGFloat(segs.count - 1)
            let done = CGFloat(payload.progress ?? 0) * geo.size.width
            ZStack(alignment: .leading) {
                bar(segs, usable: usable, gap: gap, opacity: payload.styledByProgress ? 0.3 : 1)
                if payload.styledByProgress {
                    bar(segs, usable: usable, gap: gap, opacity: 1)
                        .mask(alignment: .leading) { Rectangle().frame(width: max(0, done)) }
                }
                ForEach(Array(payload.points.enumerated()), id: \.offset) { _, p in
                    Circle().fill(hex(p.color) ?? accent).frame(width: 8, height: 8)
                        .offset(x: min(max(CGFloat(p.f) * geo.size.width - 4, 0), geo.size.width - 8))
                }
            }
        }
    }

    private func bar(_ segs: [LivePayload.Mark], usable: CGFloat, gap: CGFloat, opacity: Double) -> some View {
        HStack(spacing: gap) {
            ForEach(Array(segs.enumerated()), id: \.offset) { _, s in
                Capsule().fill((hex(s.color) ?? accent).opacity(opacity))
                    .frame(width: max(2, CGFloat(s.f) * usable), height: 5)
            }
        }
        .frame(height: 8)
    }

    private func hex(_ s: String?) -> Color? {
        guard let s, s.count == 7, let v = UInt32(s.dropFirst(), radix: 16) else { return nil }
        return Color(red: Double((v >> 16) & 0xFF) / 255, green: Double((v >> 8) & 0xFF) / 255, blue: Double(v & 0xFF) / 255)
    }
}
