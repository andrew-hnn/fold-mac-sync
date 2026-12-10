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
            if let p = payload.progress {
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
            Divider()
            ForEach(live.items, id: \.key) { p in
                VStack(alignment: .leading, spacing: 3) {
                    HStack {
                        Text(p.headline).font(.callout.weight(.semibold)).lineLimit(1)
                        Spacer()
                        LiveClockText(payload: p).font(.callout.monospacedDigit())
                    }
                    if !p.status.isEmpty {
                        Text(p.status).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                    }
                    if let f = p.progress {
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
            }
            if let problem = live.activityProblem {
                Text(problem).font(.caption2).foregroundStyle(.tertiary).lineLimit(2)
            }
        }
    }

    private func color(_ p: LivePayload) -> Color {
        guard let (r, g, b) = p.rgb else { return .accentColor }
        return Color(red: r, green: g, blue: b)
    }
}
